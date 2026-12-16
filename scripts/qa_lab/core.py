"""Local-only RCON and shared regression context (stdlib)."""
from __future__ import annotations
import json
import re
import socket
import struct
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

MARKER = "angelavatar-qa-lab-v1"
ACTORS = tuple(f"angel_avatar_{i:03d}" for i in range(1, 4))
PLAYER = re.compile(r"^[A-Za-z0-9_]{1,16}$")


class Rcon:
    def __init__(self, port: int, password: str, timeout: float = 20):
        if not (1 <= port <= 65535) or not password:
            raise ValueError("invalid RCON port or empty password")
        self.port, self.password, self.timeout = port, password, timeout
        self.sock = None
        self.seq = 0

    def _send(self, kind, text):
        self.seq = self.seq % 2147483645 + 1
        data = struct.pack('<ii', self.seq, kind) + text.encode("utf-8") + b'\0\0'
        self.sock.sendall(struct.pack('<i', len(data)) + data)
        return self.seq

    def _read(self, n):
        data = bytearray()
        while len(data) < n:
            piece = self.sock.recv(n - len(data))
            if not piece:
                raise ConnectionError("RCON disconnected")
            data.extend(piece)
        return bytes(data)

    def _recv(self):
        size, = struct.unpack('<i', self._read(4))
        if not 10 <= size <= 4 * 1024 * 1024:
            raise ConnectionError(f"invalid RCON packet length: {size}")
        data = self._read(size)
        rid, kind = struct.unpack('<ii', data[:8])
        return rid, kind, data[8:-2]

    def connect(self):
        if self.sock:
            return
        self.sock = socket.create_connection(("127.0.0.1", self.port), self.timeout)
        try:
            tag = self._send(3, self.password)
            while True:
                rid, kind, _ = self._recv()
                if rid == -1:
                    raise PermissionError("RCON authentication refused")
                if rid == tag and kind == 2:
                    return
        except Exception:
            self.close()
            raise

    def cmd(self, command):
        if not isinstance(command, str) or any(c in command for c in ("\0", "\r", "\n")):
            raise ValueError("one RCON command per call")
        self.connect()
        try:
            tag = self._send(2, command.removeprefix('/'))
            # Wait for the first packet before another request: vanilla's read
            # loop can discard coalesced requests. Then delimit continuations.
            rid, _, data = self._recv()
            if rid != tag:
                raise ConnectionError("unexpected RCON response id")
            parts = [data]
            fence = self._send(2, "list")
            while True:
                rid, _, data = self._recv()
                if rid == tag:
                    parts.append(data)
                if rid == fence:
                    return b"".join(parts).decode("utf-8", "replace").strip()
        except Exception:
            self.close()
            # Never retry a mutating command whose outcome is unknown.
            raise

    def close(self):
        if self.sock:
            self.sock.close()
            self.sock = None


@dataclass
class Context:
    rcon: Rcon
    options: Any
    repo: Path
    log: Path
    report: Path
    actors: tuple[str, ...] = ACTORS
    suite: str = ""

    @property
    def avatar(self):
        return self.actors[0]

    def cmd(self, command):
        return self.rcon.cmd(command)

    def emit(self, record):
        row = {"time": time.time(), "suite": self.suite, **record}
        self.report.parent.mkdir(parents=True, exist_ok=True)
        with self.report.open("a", encoding="utf-8") as f:
            f.write(json.dumps(row, ensure_ascii=False, default=str) + "\n")


def score_ok(response):
    return "Test passed" in response


def read_properties(path):
    props = {}
    for line in path.read_text(encoding='iso-8859-1').splitlines():
        if line.strip() and not line.lstrip().startswith(('#','!')) and '=' in line:
            key, value = line.split('=', 1)
            props[key.strip()] = value.strip()
    return props


def checked_server(root):
    if not (root / '.angelavatar-qa-lab').is_file() or (root / '.angelavatar-qa-lab').read_text().strip() != MARKER:
        raise SystemExit("不是专门建好的 QA 沙箱，拒绝连接。先用 server prepare。")
    p = read_properties(root / "server.properties")
    if p.get("server-ip") != "127.0.0.1" or p.get("enable-rcon") != "true":
        raise SystemExit("QA 专服必须绑定 127.0.0.1 并启用 RCON。")
    return Rcon(int(p['rcon.port']), p['rcon.password'])
