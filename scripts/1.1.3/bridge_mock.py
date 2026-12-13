#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""假 AstrBot：站在"插件侧"给模组喂帧，用来验证桥接入站安全（N1/N4/N7/N12/N14/N17/N21）。

模组是 WS 客户端（由 `models.yml` 的 `astrbot_url` 连出来），所以这套断言必须
有一个"我们自己的 AstrBot 服务端"。本脚本就是它：

- WS 端口默认 6299（真 AstrBot 容器占 6199，互不打扰）；
- 控制端口 = WS 端口 + 1，JSON 行协议，给 `run_113.py` / 人工调试用；
- 按 `player_id` 配策略：normal / preauth / reject / c2s / bigframe / silent / stall；
- 收帧落 JSONL（`--frames`），内存里保留最近 2000 条供断言。

单独启动（在起 MC 服之前）：
    python3 scripts/1.1.3/bridge_mock.py --port 6299 --ctl-port 6300 \
        --frames run/1.1.3/bridge_frames.jsonl

控制口示例：
    echo '{"op":"ping"}' | nc 127.0.0.1 6300
    echo '{"op":"policy","player":"angel_avatar_001","mode":"preauth"}' | nc 127.0.0.1 6300
    echo '{"op":"query","player":"angel_avatar_001","target":"runtime"}' | nc 127.0.0.1 6300

安全边界：这是测试桩，不校验 token（只记录），也不落盘任何凭据；它只监听
127.0.0.1，别改成 0.0.0.0 暴露到网络上。
"""
from __future__ import annotations

import argparse
import json
import os
import socket
import sys
import threading
import time
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

from ws import WsServer   # noqa: E402

MAX_MEM_FRAMES = 2000
ENV_V = 1


def envelope(type_: str, payload: dict, dir_: str = "s2c") -> dict:
    return {
        "v": ENV_V,
        "id": uuid.uuid4().hex,
        "dir": dir_,
        "type": type_,
        "ts": int(time.time() * 1000),
        "payload": payload,
    }


class Peer:
    def __init__(self, conn, addr):
        self.conn = conn
        self.addr = addr
        self.player_id = ""
        self.token = ""
        self.policy = "normal"
        self.stall_seconds = 0.0
        self.stall_until = 0.0
        self.authed = False
        self.connected_at = time.time()
        self.rx = 0
        self.tx = 0
        self.last_error = ""

    def key(self) -> str:
        return self.player_id or f"anon@{self.addr[1]}"


class MockBridge:
    def __init__(self, port: int, ctl_port: int, frames_path: str = "",
                 expect_token: str = "", default_policy: str = "normal",
                 big_frame_bytes: int = 10 * 1024 * 1024, rcvbuf: int = 32768):
        self.port = port
        self.ctl_port = ctl_port
        self.frames_path = frames_path
        self.expect_token = expect_token
        self.default_policy = default_policy
        self.big_frame_bytes = big_frame_bytes

        self.frames: list[dict] = []
        self.peers: dict[str, Peer] = {}
        self.policies: dict[str, str] = {}
        self.stalls: dict[str, float] = {}
        self.pending: dict[str, dict] = {}
        self._lock = threading.RLock()
        self._stop = threading.Event()
        self.recording = True
        self._frame_file = None
        if frames_path:
            os.makedirs(os.path.dirname(frames_path), exist_ok=True)
            self._frame_file = open(frames_path, "a", encoding="utf-8")

        self.ws = WsServer(port, self._on_conn, rcvbuf=rcvbuf)
        self._ctl_sock: socket.socket | None = None
        self._ctl_thread: threading.Thread | None = None

    # ------------------------------------------------------------------
    # 生命周期
    # ------------------------------------------------------------------
    def start(self) -> None:
        self.ws.start()
        s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind(("127.0.0.1", self.ctl_port))
        s.listen(8)
        s.settimeout(0.5)
        self._ctl_sock = s
        self._ctl_thread = threading.Thread(target=self._ctl_loop, name="mock-ctl", daemon=True)
        self._ctl_thread.start()
        self.log(f"WS  :{self.port}  控制口 :{self.ctl_port}")

    def stop(self) -> None:
        self._stop.set()
        try:
            self.ws.stop()
        except Exception:  # noqa: BLE001
            pass
        if self._ctl_sock:
            try:
                self._ctl_sock.close()
            except OSError:
                pass
        if self._frame_file:
            try:
                self._frame_file.close()
            except OSError:
                pass

    def log(self, msg: str) -> None:
        print(f"[mock {time.strftime('%H:%M:%S')}] {msg}", flush=True)

    # ------------------------------------------------------------------
    # 帧记录
    # ------------------------------------------------------------------
    def _record(self, peer: Peer, type_: str, payload: dict, raw: str, dir_: str = "c2s") -> None:
        if not self.recording:
            return
        item = {
            "ts": time.time(),
            "player": peer.key(),
            "type": type_,
            "dir": dir_,
            "payload": payload,
        }
        with self._lock:
            self.frames.append(item)
            if len(self.frames) > MAX_MEM_FRAMES:
                del self.frames[: len(self.frames) - MAX_MEM_FRAMES]
        if self._frame_file:
            try:
                self._frame_file.write(json.dumps(item, ensure_ascii=False) + "\n")
                self._frame_file.flush()
            except (OSError, ValueError):
                pass

    # ------------------------------------------------------------------
    # WS 连接
    # ------------------------------------------------------------------
    def _on_conn(self, conn) -> None:
        peer = Peer(conn, conn.addr)
        first = conn.recv_text(20)
        if not first:
            conn.close()
            return
        try:
            env = json.loads(first)
        except ValueError:
            self.log(f"非 JSON 首帧，关闭 {peer.addr}")
            conn.close()
            return
        if env.get("type") != "auth":
            self.log(f"首帧不是 auth（{env.get('type')}），按匿名连接记录")
        payload = env.get("payload") if isinstance(env.get("payload"), dict) else {}
        peer.player_id = str(payload.get("player_id") or "")
        peer.token = str(payload.get("token") or "")
        peer.policy = self.policies.get(peer.player_id, self.default_policy)
        peer.stall_seconds = self.stalls.get(peer.player_id, 0.0)
        self._record(peer, env.get("type", "?"), payload, first)
        with self._lock:
            if peer.player_id:
                old = self.peers.get(peer.player_id)
                if old and old.conn is not conn:
                    old.conn.close()
                self.peers[peer.player_id] = peer
            else:
                self.peers[peer.key()] = peer
        self.log(f"连接 {peer.key()} policy={peer.policy} token={'有' if peer.token else '空'}")

        threading.Thread(target=self._apply_policy, args=(peer,), name="mock-policy",
                         daemon=True).start()
        self._read_loop(peer)

    def _apply_policy(self, peer: Peer) -> None:
        mode = peer.policy
        try:
            if self.expect_token and peer.token != self.expect_token:
                self._send(peer, envelope("auth_result",
                                          {"ok": False, "error": "mock: token 不匹配"}))
                return
            if mode == "silent":
                return
            if mode == "preauth":
                time.sleep(0.25)
                self._send_tasks(peer, [{"action": "move",
                                         "args": {"x": 8.5, "y": 201, "z": 8.5,
                                                  "mode": "walk"}}], dir_="s2c")
                time.sleep(3.0)
                self._grant(peer)
                return
            if mode == "reject":
                self._send(peer, envelope("auth_result", {"ok": False,
                                                          "error": "mock: 鉴权拒绝"}))
                time.sleep(0.6)
                self._send_tasks(peer, [{"action": "move",
                                         "args": {"x": 8.5, "y": 201, "z": 8.5}}], dir_="s2c")
                return
            # 其余模式先正常接入
            self._grant(peer)
            if mode == "c2s":
                time.sleep(0.5)
                # 方向字段故意写 c2s：修好后应被丢弃
                self._send_tasks(peer, [{"action": "move",
                                         "args": {"x": 8.5, "y": 201, "z": 8.5}}], dir_="c2s")
            elif mode == "bigframe":
                time.sleep(0.6)
                junk = "x" * self.big_frame_bytes
                ok = peer.conn.send_text(json.dumps({"v": ENV_V, "id": uuid.uuid4().hex,
                                                     "dir": "s2c", "type": "action",
                                                     "ts": int(time.time() * 1000),
                                                     "payload": {"tasks": [], "junk": junk}}))
                self.log(f"大帧已发（{self.big_frame_bytes} 字节），send={ok}")
            elif mode == "stall":
                seconds = peer.stall_seconds or 10.0
                peer.stall_until = time.time() + seconds
                self.log(f"{peer.key()} 暂停读 {seconds:.0f}s（制造 TCP 背压）")
            elif mode == "flood":
                time.sleep(0.3)
                for _ in range(30):
                    self._send_tasks(peer, [{"action": "say",
                                             "args": {"text": "mock flood"}}])
        except Exception as exc:  # noqa: BLE001
            peer.last_error = repr(exc)
            self.log(f"策略 {mode} 异常: {exc!r}")

    def _grant(self, peer: Peer) -> None:
        ok = self._send(peer, envelope("auth_result", {"ok": True}))
        peer.authed = True
        self.log(f"{peer.key()} 鉴权通过（send={ok}）")

    def _send(self, peer: Peer, env: dict) -> bool:
        ok = peer.conn.send_text(json.dumps(env, ensure_ascii=False))
        if ok:
            peer.tx += 1
            self._record(peer, env.get("type", "?"), env.get("payload", {}), "", dir_="s2c")
        return ok

    def _send_tasks(self, peer: Peer, tasks: list, dir_: str = "s2c") -> None:
        self._send(peer, envelope("action", {"tasks": tasks}, dir_=dir_))

    def _read_loop(self, peer: Peer) -> None:
        while not self._stop.is_set():
            try:
                if peer.stall_until and time.time() < peer.stall_until:
                    time.sleep(0.2)          # 故意不读 socket：让发送端堵住
                    continue
                text = peer.conn.recv_text(0.5)
            except Exception:  # noqa: BLE001
                break
            if text is None:
                break
            if text == "":
                continue
            peer.rx += 1
            try:
                env = json.loads(text)
            except ValueError:
                self._record(peer, "?", {"raw_len": len(text)}, text[:200])
                continue
            self._record(peer, env.get("type", "?"), env.get("payload", {}) or {}, text[:4000])
            if env.get("type") == "batch":
                for item in env["payload"]["items"]:
                    self._record(peer, item["type"], item["payload"], "")
            self._handle_incoming(peer, env)
        with self._lock:
            if peer.player_id and self.peers.get(peer.player_id) is peer:
                del self.peers[peer.player_id]
        self.log(f"断开 {peer.key()}")

    def _handle_incoming(self, peer: Peer, env: dict) -> None:
        if env.get("type") != "query_result":
            return
        payload = env.get("payload") or {}
        rid = str(payload.get("request_id") or "")
        if not rid:
            return
        with self._lock:
            slot = self.pending.get(rid)
        if slot:
            slot["result"] = payload
            slot["event"].set()

    # ------------------------------------------------------------------
    # 控制口
    # ------------------------------------------------------------------
    def _ctl_loop(self) -> None:
        while not self._stop.is_set():
            try:
                conn, _ = self._ctl_sock.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            threading.Thread(target=self._ctl_client, args=(conn,), daemon=True).start()

    def _ctl_client(self, conn: socket.socket) -> None:
        try:
            conn.settimeout(15.0)
            buf = b""
            while b"\n" not in buf:
                chunk = conn.recv(65536)
                if not chunk:
                    return
                buf += chunk
                if len(buf) > 1_000_000:
                    return
            line = buf.split(b"\n", 1)[0].decode("utf-8", errors="replace").strip()
            req = json.loads(line) if line else {}
            resp = self._handle_ctl(req)
        except Exception as exc:  # noqa: BLE001
            resp = {"ok": False, "error": repr(exc)}
        try:
            conn.sendall((json.dumps(resp, ensure_ascii=False) + "\n").encode("utf-8"))
        except OSError:
            pass
        finally:
            try:
                conn.close()
            except OSError:
                pass

    def _handle_ctl(self, req: dict) -> dict:
        op = str(req.get("op") or "").strip()
        player = str(req.get("player") or "").strip()
        if op == "ping":
            with self._lock:
                peers = {p.player_id: {"policy": p.policy, "authed": p.authed,
                                       "rx": p.rx, "tx": p.tx}
                         for p in self.peers.values() if p.player_id}
            return {"ok": True, "port": self.port, "peers": peers,
                    "frames": len(self.frames)}
        if op == "policy":
            mode = str(req.get("mode") or "normal")
            with self._lock:
                self.policies[player] = mode
                if "stall_seconds" in req:
                    self.stalls[player] = float(req["stall_seconds"])
            return {"ok": True, "player": player, "mode": mode}
        if op == "stall":
            seconds = float(req.get("seconds") or 10.0)
            with self._lock:
                self.stalls[player] = seconds
                peer = self.peers.get(player)
            if peer:
                peer.stall_until = time.time() + seconds
            return {"ok": True, "seconds": seconds}
        if op == "send_action":
            peer = self._peer(player)
            if not peer:
                return {"ok": False, "error": "player_not_connected"}
            self._send_tasks(peer, req.get("tasks") or [], dir_=req.get("dir") or "s2c")
            return {"ok": True}
        if op == "query":
            peer = self._peer(player)
            if not peer:
                return {"ok": False, "error": "player_not_connected"}
            rid = uuid.uuid4().hex
            slot = {"event": threading.Event(), "result": None}
            with self._lock:
                self.pending[rid] = slot
            envelope_ = envelope("query", {
                "request_id": rid,
                "target": req.get("target") or "runtime",
                "params": req.get("params") or {},
            })
            self._send(peer, envelope_)
            got = slot["event"].wait(float(req.get("timeout") or 8.0))
            with self._lock:
                self.pending.pop(rid, None)
            if not got:
                return {"ok": False, "error": "query_timeout"}
            return {"ok": True, "result": slot["result"]}
        if op == "frames":
            since = float(req.get("since") or 0.0)
            type_ = req.get("type")
            event = req.get("event")
            with self._lock:
                items = [f for f in self.frames
                         if f["ts"] >= since
                         and (not player or f["player"] == player)
                         and (not type_ or f["type"] == type_)
                         and (not event or (f["payload"] or {}).get("event") == event)]
            limit = int(req.get("limit") or 200)
            return {"ok": True, "frames": items[-limit:]}
        if op == "record":
            self.recording = bool(req.get("enabled", True))
            return {"ok": True, "recording": self.recording}
        if op == "clear":
            with self._lock:
                n = len(self.frames)
                self.frames.clear()
            return {"ok": True, "cleared": n}
        if op == "stats":
            with self._lock:
                return {"ok": True, "frames": len(self.frames),
                        "peers": {p.player_id: {"authed": p.authed, "rx": p.rx,
                                                "tx": p.tx, "policy": p.policy,
                                                "last_error": p.last_error}
                                  for p in self.peers.values() if p.player_id}}
        if op == "disconnect":
            peer = self._peer(player)
            if peer:
                peer.conn.close()
            return {"ok": True}
        return {"ok": False, "error": f"unknown_op:{op}"}

    def _peer(self, player: str):
        with self._lock:
            return self.peers.get(player)


# ---------------------------------------------------------------------------
# 入口
# ---------------------------------------------------------------------------
def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="假 AstrBot WS 服务端（1.1.3 修复验收）")
    ap.add_argument("--port", type=int, default=6299, help="WS 端口（默认 6299）")
    ap.add_argument("--ctl-port", type=int, default=0, help="控制口（默认 WS+1）")
    ap.add_argument("--frames", default="", help="收到的帧落 JSONL 的路径")
    ap.add_argument("--expect-token", default="", help="非空则校验 token")
    ap.add_argument("--policy", default="normal",
                    choices=["normal", "preauth", "reject", "c2s", "bigframe",
                             "silent", "stall", "flood"])
    ap.add_argument("--big-frame-mb", type=float, default=10.0)
    ap.add_argument("--rcvbuf", type=int, default=32768,
                    help="WS 接收窗口（压小才能压出背压，0=用内核默认）")
    args = ap.parse_args(argv)
    ctl = args.ctl_port or (args.port + 1)
    frames = args.frames or os.path.join(
        os.path.dirname(HERE), "..", "run", "1.1.3", "bridge_frames.jsonl")
    mock = MockBridge(args.port, ctl, frames_path=frames,
                      expect_token=args.expect_token, default_policy=args.policy,
                      big_frame_bytes=int(args.big_frame_mb * 1024 * 1024),
                      rcvbuf=args.rcvbuf)
    mock.start()
    try:
        while True:
            time.sleep(1.0)
    except KeyboardInterrupt:
        print("\n[mock] 退出", flush=True)
    finally:
        mock.stop()
    return 0


if __name__ == "__main__":
    sys.exit(main())
