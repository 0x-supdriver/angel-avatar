#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""最小 RFC6455 实现（纯标准库）：只做文本帧 + ping/pong/close。

为什么自己写：开发环境没有 `websockets` 包，而 1.1.3 套件里 N1/N4/N7/N12/
N14/N17/N21 必须站在"AstrBot 服务端"这一侧才能验证（模组是 WS 客户端，
由它连出来）。这里只实现服务端 + 一个自检用客户端，不支持扩展/压缩/分片
发送——Java 的 WebSocket 客户端默认两者都不启用，够用。

刻意保留的边界行为：
- 单帧不设上限（`max_frame` 传 0 时），这样才能给模组喂 10MB 帧测它的限帧；
  自己的缓冲区在自检里限制到 16MB，避免误吃内存。
"""
from __future__ import annotations

import base64
import hashlib
import os
import socket
import struct
import threading

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

OP_CONT, OP_TEXT, OP_BIN, OP_CLOSE, OP_PING, OP_PONG = 0x0, 0x1, 0x2, 0x8, 0x9, 0xA


def accept_key(client_key: str) -> str:
    sha1 = hashlib.sha1((client_key + GUID).encode("ascii")).digest()
    return base64.b64encode(sha1).decode("ascii")


class _Frames:
    """按需从 socket 取字节，解析成帧；缓冲区随用随弃。"""

    def __init__(self, sock: socket.socket):
        self.sock = sock
        self.buf = bytearray()

    def _need(self, n: int) -> bytes:
        while len(self.buf) < n:
            chunk = self.sock.recv(max(65536, n - len(self.buf)))
            if not chunk:
                raise ConnectionError("对端关闭")
            self.buf.extend(chunk)
        out = bytes(self.buf[:n])
        del self.buf[:n]
        return out

    def read(self):
        b = self._need(2)
        fin = bool(b[0] & 0x80)
        opcode = b[0] & 0x0F
        masked = bool(b[1] & 0x80)
        length = b[1] & 0x7F
        if length == 126:
            length = struct.unpack(">H", self._need(2))[0]
        elif length == 127:
            length = struct.unpack(">Q", self._need(8))[0]
        mask = self._need(4) if masked else b""
        payload = self._need(length) if length else b""
        if masked:
            payload = bytes(c ^ mask[i & 3] for i, c in enumerate(payload))
        return fin, opcode, payload


def _send_frame(sock: socket.socket, opcode: int, payload: bytes) -> None:
    head = bytearray([0x80 | opcode])
    n = len(payload)
    if n < 126:
        head.append(n)
    elif n < 65536:
        head.append(126)
        head.extend(struct.pack(">H", n))
    else:
        head.append(127)
        head.extend(struct.pack(">Q", n))
    sock.sendall(bytes(head) + payload)


class WsConn:
    """一条已握手的连接；读是阻塞的，调用方自己控制节奏（暂停读＝背压）。"""

    def __init__(self, sock: socket.socket, addr):
        self.sock = sock
        self.addr = addr
        self.frames = _Frames(sock)
        self._send_lock = threading.Lock()
        self._closed = False

    @property
    def closed(self) -> bool:
        return self._closed

    def send_text(self, text: str) -> bool:
        if self._closed:
            return False
        data = text.encode("utf-8")
        try:
            with self._send_lock:
                _send_frame(self.sock, OP_TEXT, data)
            return True
        except OSError:
            self._closed = True
            return False

    def recv_text(self, timeout: float | None = None):
        """读一条完整文本消息；超时返回 ""，对端关闭返回 None。"""
        if self._closed:
            return None
        self.sock.settimeout(timeout)
        parts: list[bytes] = []
        try:
            while True:
                fin, opcode, payload = self.frames.read()
                if opcode == OP_PING:
                    with self._send_lock:
                        _send_frame(self.sock, OP_PONG, payload)
                    continue
                if opcode == OP_PONG:
                    continue
                if opcode == OP_CLOSE:
                    self.close()
                    return None
                if opcode in (OP_TEXT, OP_BIN, OP_CONT):
                    parts.append(payload)
                    if fin:
                        return b"".join(parts).decode("utf-8", errors="replace")
                    continue
                # 其它 opcode 忽略
        except socket.timeout:
            return ""
        except (ConnectionError, OSError):
            self._closed = True
            return None

    def close(self) -> None:
        if self._closed:
            return
        self._closed = True
        try:
            with self._send_lock:
                _send_frame(self.sock, OP_CLOSE, b"")
        except OSError:
            pass
        try:
            self.sock.close()
        except OSError:
            pass


class WsServer:
    """极简 WS 服务端：握手后把连接交给 handler(conn) 线程。"""

    def __init__(self, port: int, handler, host: str = "127.0.0.1", rcvbuf: int = 0):
        self.port = port
        self.rcvbuf = rcvbuf
        self.host = host
        self.handler = handler
        self._sock: socket.socket | None = None
        self._stop = threading.Event()
        self._threads: list[threading.Thread] = []
        self._conns: list[WsConn] = []
        self._lock = threading.Lock()

    # ---- 生命周期 ----
    def start(self) -> None:
        s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind((self.host, self.port))
        s.listen(16)
        s.settimeout(0.5)
        self._sock = s
        t = threading.Thread(target=self._accept_loop, name="ws-accept", daemon=True)
        t.start()
        self._threads.append(t)

    def stop(self) -> None:
        self._stop.set()
        if self._sock:
            try:
                self._sock.close()
            except OSError:
                pass
        with self._lock:
            conns = list(self._conns)
        for c in conns:
            c.close()

    def _accept_loop(self) -> None:
        while not self._stop.is_set():
            try:
                sock, addr = self._sock.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            t = threading.Thread(target=self._serve, args=(sock, addr),
                                 name="ws-conn", daemon=True)
            t.start()
            self._threads.append(t)

    def _serve(self, sock: socket.socket, addr) -> None:
        conn = None
        try:
            if self.rcvbuf:
                # 故意压小接收窗口：N7 要验证"发送端慢/不读时主线程会不会被 join 卡住"，
                # 默认内核窗口太大，几百 KB 根本压不出背压。
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, self.rcvbuf)
            sock.settimeout(10.0)
            raw = b""
            while b"\r\n\r\n" not in raw:
                chunk = sock.recv(4096)
                if not chunk:
                    sock.close()
                    return
                raw += chunk
                if len(raw) > 65536:
                    sock.close()
                    return
            head = raw.split(b"\r\n\r\n", 1)[0].decode("latin-1")
            headers = {}
            for line in head.split("\r\n")[1:]:
                if ":" in line:
                    k, v = line.split(":", 1)
                    headers[k.strip().lower()] = v.strip()
            key = headers.get("sec-websocket-key")
            if not key:
                sock.close()
                return
            resp = (
                "HTTP/1.1 101 Switching Protocols\r\n"
                "Upgrade: websocket\r\n"
                "Connection: Upgrade\r\n"
                f"Sec-WebSocket-Accept: {accept_key(key)}\r\n\r\n"
            )
            sock.sendall(resp.encode("latin-1"))
            sock.settimeout(None)
            conn = WsConn(sock, addr)
            with self._lock:
                self._conns.append(conn)
            self.handler(conn)
        except (OSError, ConnectionError):
            pass
        finally:
            if conn is not None:
                conn.close()


# ---------------------------------------------------------------------------
# 自检用客户端（不是套件运行必需，只给 selftest 验握手/帧编解码）
# ---------------------------------------------------------------------------
class WsClient(WsConn):
    def __init__(self, host: str, port: int, timeout: float = 5.0):
        sock = socket.create_connection((host, port), timeout=timeout)
        key = base64.b64encode(os.urandom(16)).decode("ascii")
        req = (
            f"GET / HTTP/1.1\r\nHost: {host}:{port}\r\n"
            "Upgrade: websocket\r\nConnection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n"
        )
        sock.sendall(req.encode("latin-1"))
        raw = b""
        while b"\r\n\r\n" not in raw:
            chunk = sock.recv(4096)
            if not chunk:
                raise ConnectionError("握手被关闭")
            raw += chunk
        head = raw.split(b"\r\n\r\n", 1)[0].decode("latin-1")
        if "101" not in head.split("\r\n")[0]:
            raise ConnectionError(f"握手失败: {head.splitlines()[0]}")
        expect = ""
        for line in head.split("\r\n")[1:]:
            if line.lower().startswith("sec-websocket-accept:"):
                expect = line.split(":", 1)[1].strip()
        if expect != accept_key(key):
            raise ConnectionError("Sec-WebSocket-Accept 不匹配")
        sock.settimeout(None)
        super().__init__(sock, (host, port))

    def send_masked_text(self, text: str) -> None:
        """客户端→服务端必须掩码，这里单独实现，顺便验证服务端能解掩码。"""
        payload = text.encode("utf-8")
        mask = os.urandom(4)
        head = bytearray([0x80 | OP_TEXT])
        n = len(payload)
        if n < 126:
            head.append(0x80 | n)
        elif n < 65536:
            head.append(0x80 | 126)
            head.extend(struct.pack(">H", n))
        else:
            head.append(0x80 | 127)
            head.extend(struct.pack(">Q", n))
        masked = bytes(c ^ mask[i & 3] for i, c in enumerate(payload))
        self.sock.sendall(bytes(head) + mask + masked)
