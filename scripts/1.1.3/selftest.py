#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""离线自检：不连 MC 服、不需要 RCON，验证套件本身的正确性。

覆盖：
- 用例注册表完整（N1–N19 至少各一条、key 唯一、needs 合法）；
- 选例参数（--keys/--exclude/--safe-only/--no-bridge）；
- 判定词与配置解析小工具；
- WS 编解码（握手/掩码/大帧/关闭）与假 AstrBot 的鉴权、策略、查询回路；
- behavior.yml 的定位-替换-还原。

改完脚本先跑这个：
    python3 scripts/1.1.3/run_113.py --selftest
"""
from __future__ import annotations

import json
import os
import socket
import sys
import tempfile
import threading
import time
import traceback

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import core          # noqa: E402
import runner        # noqa: E402
import venue         # noqa: E402
import ws            # noqa: E402
from bridge_mock import MockBridge, envelope   # noqa: E402
from mockctl import MockCtl                    # noqa: E402

RESULTS = []


def check(name: str, fn) -> None:
    try:
        fn()
    except Exception as exc:            # noqa: BLE001
        RESULTS.append((name, False, f"{exc!r}\n{traceback.format_exc(limit=3)}"))
        print(f"  ✘ {name}: {exc!r}", flush=True)
    else:
        RESULTS.append((name, True, ""))
        print(f"  ✔ {name}", flush=True)


def free_port() -> int:
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


# ---------------------------------------------------------------------------
def test_registry() -> None:
    assert len(core.CASES) >= 20, f"用例太少：{len(core.CASES)}"
    keys = [c.key for c in core.CASES]
    assert len(keys) == len(set(keys)), "key 重复"
    allowed = {"rcon", "bridge", "player", "config"}
    for c in core.CASES:
        assert set(c.needs) <= allowed, f"{c.key} needs 非法: {c.needs}"
        assert callable(c.func), f"{c.key} func 不可调用"
        assert c.title and c.steps, f"{c.key} 缺标题/步骤"
    items = {c.item for c in core.CASES}
    missing = [f"N{i}" for i in range(1, 20) if f"N{i}" not in items]
    assert not missing, f"验收条目未覆盖：{missing}"


def test_selection() -> None:
    picked = runner.select_cases(keys="V02,V13")
    assert [c.key for c in picked] == ["V02", "V13"]
    picked = runner.select_cases(safe_only=True)
    assert picked and all(not c.destructive for c in picked)
    picked = runner.select_cases(no_bridge=True)
    assert picked and all("bridge" not in c.needs for c in picked)
    picked = runner.select_cases(item="N2")
    assert [c.key for c in picked] == ["V02"]
    picked = runner.select_cases(exclude="V02,V13")
    assert "V02" not in [c.key for c in picked]
    try:
        runner.select_cases(keys="NOPE")
    except SystemExit:
        pass
    else:
        raise AssertionError("未知 key 没有报错")


def test_verdict_words() -> None:
    assert core.looks_rejected("参数校验失败: 参数 x 需要数值")
    assert core.looks_rejected("能力 mine 已禁用。")
    assert not core.looks_rejected("")
    assert core.looks_accepted("已开始移动到 (8.5,201,8.5)")
    assert not core.looks_accepted("冷却中，剩余 10 tick")


def test_yaml_helpers() -> None:
    assert core.yaml_scalar('astrbot_token: "abc"', "astrbot_token") == "abc"
    tmp = tempfile.mkdtemp(prefix="av113-")
    core.MODELS_YML = os.path.join(tmp, "models.yml")
    core.COMMON_YML = os.path.join(tmp, "common.yml")
    with open(core.MODELS_YML, "w", encoding="utf-8") as f:
        f.write('models:\n  - astrbot_url: "ws://127.0.0.1:6299/"\n'
                '    astrbot_token: "tok_1234567890"\n')
    with open(core.COMMON_YML, "w", encoding="utf-8") as f:
        f.write("astrbot_token: tok_1234567890\n")
    toks = core.tokens_from_config()
    assert toks == ["tok_1234567890"], toks
    assert core.models_point_to_mock(6299)


def test_behavior_edit() -> None:
    text = ("survival_reflex:\n"
            "  enabled: true\n"
            "  allow_world_modify: true\n"
            "\n"
            "pathfinding:\n"
            "  allow_world_modify: true\n")
    tmp = tempfile.mkdtemp(prefix="av113-bh-")
    path = os.path.join(tmp, "behavior.yml")
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    old = venue.BEHAVIOR_YML
    venue.BEHAVIOR_YML = path

    class _H:
        def __init__(self):
            self.calls = []

        def cmd(self, c):
            self.calls.append(c)
            return "ok"

    try:
        h = _H()
        original, changed = venue.behavior_set(h, "survival_reflex", "allow_world_modify", "false")
        assert changed
        body = open(path, encoding="utf-8").read()
        lines = body.splitlines()
        assert "  allow_world_modify: false" in lines
        assert body.count("allow_world_modify: false") == 1, body
        assert "angela config reload" in h.calls
        venue.behavior_restore(h, original)
        assert open(path, encoding="utf-8").read() == text
    finally:
        venue.BEHAVIOR_YML = old


# ---------------------------------------------------------------------------
def test_ws_roundtrip() -> None:
    got = {}

    def handler(conn):
        while True:
            text = conn.recv_text(5.0)
            if not text:
                return
            got["echo"] = text
            conn.send_text("echo:" + text)
            if text == "bye":
                conn.close()
                return

    port = free_port()
    srv = ws.WsServer(port, handler, rcvbuf=32768)
    srv.start()
    try:
        c = ws.WsClient("127.0.0.1", port)
        try:
            c.send_masked_text("hello")
            assert c.recv_text(3.0) == "echo:hello"
            big = "x" * (1 << 20)
            c.send_masked_text(big)
            assert c.recv_text(5.0) == "echo:" + big
            c.send_masked_text("bye")
            assert c.recv_text(3.0) == "echo:bye"
        finally:
            c.close()
        time.sleep(0.1)
        assert got.get("echo") == "bye"
    finally:
        srv.stop()


def test_ws_accept_key() -> None:
    # RFC6455 1.3 的经典样例
    assert ws.accept_key("dGhlIHNhbXBsZSBub25jZQ==") == "s3pPLMBiTxaQ9kYGzzhZRbK+xOo="


# ---------------------------------------------------------------------------
def test_mock_bridge() -> None:
    port = free_port()
    ctlport = free_port()
    tmp = tempfile.mkdtemp(prefix="av113-mock-")
    mock = MockBridge(port, ctlport, frames_path=os.path.join(tmp, "frames.jsonl"),
                      default_policy="normal", big_frame_bytes=1 << 20)
    mock.start()
    ctl = MockCtl("127.0.0.1", ctlport, timeout=5.0)
    try:
        assert ctl.alive()
        client = ws.WsClient("127.0.0.1", port)
        got = {}

        def reader():
            while True:
                text = client.recv_text(3.0)
                if not text:
                    return
                env = json.loads(text)
                got[env["type"]] = env
                if env["type"] == "query":
                    rid = env["payload"]["request_id"]
                    client.send_masked_text(json.dumps(envelope(
                        "query_result", {"ok": True, "request_id": rid,
                                         "target": env["payload"]["target"],
                                         "data": {"hello": 1}})))
                if env["type"] == "action":
                    got["action_seen"] = True

        t = threading.Thread(target=reader, daemon=True)
        t.start()
        pid = "angel_avatar_001"
        client.send_masked_text(json.dumps(envelope(
            "auth", {"player_id": pid, "token": "tok", "astrbot_id": "ava1"}, dir_="c2s")))
        deadline = time.time() + 5
        while "auth_result" not in got and time.time() < deadline:
            time.sleep(0.05)
        assert got.get("auth_result", {}).get("payload", {}).get("ok") is True

        q = ctl.query(pid, "runtime", {})
        assert q.get("ok") and q.get("data") == {"hello": 1}, q
        assert any(f["type"] == "auth" for f in ctl.frames(limit=20))

        ctl.policy(pid, "preauth")
        client2 = ws.WsClient("127.0.0.1", port)
        try:
            client2.send_masked_text(json.dumps(envelope(
                "auth", {"player_id": pid, "token": "tok"}, dir_="c2s")))
            first = client2.recv_text(3.0)
            first_env = json.loads(first)
            assert first_env["type"] == "action", first_env["type"]
        finally:
            client2.close()
        client.close()
        ctl.policy(pid, "normal")
        assert ctl.clear() >= 1
        assert ctl.stats().get("ok")
    finally:
        mock.stop()


def test_mock_unavailable() -> None:
    ctl = MockCtl("127.0.0.1", free_port(), timeout=0.5)
    try:
        ctl.ping()
    except Exception:                   # noqa: BLE001
        return
    raise AssertionError("连不上的控制口没有抛异常")


# ---------------------------------------------------------------------------
def main() -> int:
    print("1.1.3 套件离线自检")
    for name, fn in (
        ("用例注册表", test_registry),
        ("选例参数", test_selection),
        ("判定词", test_verdict_words),
        ("yml/token 解析", test_yaml_helpers),
        ("behavior.yml 定位替换", test_behavior_edit),
        ("WS 握手常量", test_ws_accept_key),
        ("WS 收发/大帧", test_ws_roundtrip),
        ("假 AstrBot 鉴权/查询/策略", test_mock_bridge),
        ("mock 未启动时正确报错", test_mock_unavailable),
    ):
        check(name, fn)
    bad = [r for r in RESULTS if not r[1]]
    print(f"\n自检 {len(RESULTS)} 项：PASS {len(RESULTS) - len(bad)}，FAIL {len(bad)}")
    for name, _, err in bad:
        print(f"  ✘ {name}: {err}")
    return 0 if not bad else 1


if __name__ == "__main__":
    sys.exit(main())
