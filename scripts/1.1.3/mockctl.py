#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""`bridge_mock.py` 的控制口客户端：一行请求 / 一行响应。"""
from __future__ import annotations

import json
import socket


class MockUnavailable(RuntimeError):
    pass


class MockCtl:
    def __init__(self, host: str = "127.0.0.1", port: int = 6300, timeout: float = 12.0):
        self.host = host
        self.port = port
        self.timeout = timeout

    def call(self, op: str, **kwargs) -> dict:
        req = {"op": op}
        req.update(kwargs)
        try:
            sock = socket.create_connection((self.host, self.port), timeout=self.timeout)
        except OSError as exc:
            raise MockUnavailable(f"连不上 mock 控制口 {self.host}:{self.port}（{exc}）") from exc
        try:
            sock.settimeout(self.timeout)
            sock.sendall((json.dumps(req, ensure_ascii=False) + "\n").encode("utf-8"))
            buf = b""
            while b"\n" not in buf:
                chunk = sock.recv(1 << 20)
                if not chunk:
                    break
                buf += chunk
                if len(buf) > (1 << 22):
                    raise MockUnavailable("控制口响应超过 4MB")
        finally:
            try:
                sock.close()
            except OSError:
                pass
        if not buf.strip():
            raise MockUnavailable("控制口空响应")
        try:
            return json.loads(buf.split(b"\n", 1)[0].decode("utf-8", errors="replace"))
        except ValueError as exc:
            raise MockUnavailable(f"控制口响应不是 JSON: {buf[:120]!r}") from exc

    # ---- 便捷封装 ----
    def ping(self) -> dict:
        return self.call("ping")

    def alive(self) -> bool:
        try:
            return bool(self.ping().get("ok"))
        except MockUnavailable:
            return False

    def policy(self, player: str, mode: str, **kw) -> dict:
        return self.call("policy", player=player, mode=mode, **kw)

    def send_action(self, player: str, tasks: list, dir_: str = "s2c") -> dict:
        return self.call("send_action", player=player, tasks=tasks, dir=dir_)

    def stall(self, player: str, seconds: float) -> dict:
        return self.call("stall", player=player, seconds=seconds)

    def query(self, player: str, target: str = "runtime", params=None,
              timeout: float = 8.0) -> dict:
        resp = self.call("query", player=player, target=target,
                         params=params or {}, timeout=timeout)
        if not resp.get("ok"):
            return {"ok": False, "error": resp.get("error", "query_failed")}
        result = resp.get("result") or {}
        return {"ok": bool(result.get("ok")), "data": result.get("data"),
                "error": result.get("error", ""), "raw": result}

    def frames(self, player: str = "", type_: str = "", event: str = "",
               since: float = 0.0, limit: int = 200) -> list:
        resp = self.call("frames", player=player, type=type_, event=event,
                         since=since, limit=limit)
        return resp.get("frames") or []

    def record(self, enabled: bool = True) -> dict:
        return self.call("record", enabled=enabled)

    def clear(self) -> int:
        return int(self.call("clear").get("cleared") or 0)

    def stats(self) -> dict:
        return self.call("stats")

    def disconnect(self, player: str) -> dict:
        return self.call("disconnect", player=player)
