#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""V04/V07：任务队列/帧上限（N4）与主线程同步 join（N7）。都需要假桥接。

为什么必须站在插件侧：这两条的被测输入是 WS 下行帧，RCON 里没有等价入口。
`bridge_mock.py` 已经能配对，脚本只通过它的控制口下发/查询，不碰模组源码。
"""
from __future__ import annotations

import time

import core
from soak import primitives as P
from core import AVATAR, AVATARS, TARGET, THIRD, Case, bad, manual, ok, weak

MAX_QUEUE_EXPECTED = 64      # 验收口径的队列上限
MAX_PER_FRAME_EXPECTED = 16  # 验收口径的单帧 tasks 上限


def _connected(h, avatar: str = AVATAR) -> bool:
    return "WS 状态: CONNECTED" in (h.cmd(f"angela set {avatar} bridge status") or "")


def _wait_connected(h, avatar: str = AVATAR, timeout: float = 20.0) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        if _connected(h, avatar):
            return True
        time.sleep(0.6)
    return False


def _reconnect(h, avatar: str = AVATAR) -> None:
    h.cmd(f"angela set {avatar} bridge reconnect")


def _queued(h):
    """读 runtime 查询里的 queued 长度；失败返回 (None, 原因)。"""
    if h.mock is None:
        return None, "mock 未接入"
    last_error = "query_failed"
    # 刚重连时 mock 侧可能还没登记新连接：重试几次再下结论
    for _ in range(3):
        r = h.mock.query(AVATAR, "runtime", timeout=8.0)
        if r.get("ok"):
            data = r.get("data") or {}
            return len(data.get("queued") or []), data
        last_error = str(r.get("error") or "query_failed")
        time.sleep(1.0)
    return None, last_error


def _rebuild(h, avatar: str = AVATAR) -> None:
    """下线重上线：把 RuntimeContext 里残留的队列彻底清掉（stop_all 清不掉队列）。"""
    h.cmd(f"angela set {avatar} offline")
    time.sleep(1.0)
    h.cmd(f"angela set {avatar} online")
    time.sleep(2.0)


def run_v04(h):
    """N4：单帧 tasks 数 / 队列长度 / 单帧字节数都应有三道上限。"""
    if h.mock is None:
        return manual("未接入 bridge_mock，无法下发畸形帧")
    _reconnect(h)
    if not _wait_connected(h):
        return manual("001 未接入 mock（先按 README 把 models.yml 指到 mock 再起服）")

    ev, notes = [], []
    h.mock.clear()
    _rebuild(h)
    _reconnect(h)
    _wait_connected(h)
    base, base_error = _queued(h)
    ev.append(f"基线 queued={base}（{base_error or 'ok'}）")

    # --- 单帧 200 个 queue=true 的 move ---
    tasks = [{"action": "move",
              "args": {"x": 8.5 + (i % 8), "y": P.GROUND, "z": 8.5 + (i % 8) % 4,
                       "mode": "walk", "queue": True}}
             for i in range(200)]
    h.mock.send_action(AVATAR, tasks)
    time.sleep(1.5)
    q1, data1 = _queued(h)
    ev.append(f"单帧 200 task 后 queued={q1}"
              + (f"，running={len((data1 or {}).get('running') or [])}" if data1 else ""))

    # --- 5 帧 × 16 个，压队列总量（单帧上限若已生效，仍可能堆到 80）---
    for _ in range(5):
        h.mock.send_action(AVATAR, tasks[:MAX_PER_FRAME_EXPECTED])
        time.sleep(0.2)
    time.sleep(1.2)
    q2, data2 = _queued(h)
    ev.append(f"再 5 帧×16 后 queued={q2}"
              + (f"，running={len((data2 or {}).get('running') or [])}" if data2 else ""))

    # --- 10MB 单帧 ---
    h.mock.policy(AVATAR, "bigframe")
    _reconnect(h)
    time.sleep(4.0)
    still = _connected(h)
    stats = {}
    try:
        stats = h.mock.stats()
    except Exception:            # noqa: BLE001
        pass
    big_logs = h.grep(r"WS|信封|帧|buffer|Buffer|解析|断开|非法", "v04")
    ev.append(f"10MB 帧后仍 CONNECTED={still}；相关日志 {len(big_logs)} 行")
    if big_logs:
        ev.append("日志样例：" + big_logs[-1][:160])

    # 恢复：正常策略 + 重连
    h.reconnect()      # 大帧/断连后 RCON 可能已失步
    h.mock.policy(AVATAR, "normal")
    _reconnect(h)
    recovered = _wait_connected(h, timeout=25.0)
    ev.append(f"恢复后 CONNECTED={recovered}")
    _rebuild(h)
    h.cmd(f"angela set {AVATAR} bridge reconnect")

    detail = "；".join(ev)
    if q1 is not None and q1 > MAX_QUEUE_EXPECTED:
        return bad(f"单帧 200 个任务没有数量上限（queued={q1}，阈值 {MAX_QUEUE_EXPECTED}）："
                   "主线程每 tick 会线性扫全队列，可被一帧打满。" + detail, ev)
    if q2 is not None and q2 > MAX_QUEUE_EXPECTED:
        return bad(f"跨帧入队没有总量上限（queued={q2}）：只有单帧限、没有队列限。" + detail, ev)
    if still and not big_logs:
        return bad("10MB 单帧既没断开连接、也没有任何限帧日志，textBuffer 仍是无界的。" + detail, ev)
    if not recovered:
        return weak("畸形帧之后没能自动恢复连接（可能是一直在重连风暴里）。" + detail, ev)
    if base is None and q1 is None:
        return weak("拿不到 runtime 基线，队列上限无法判定。" + detail, ev)
    return ok("单帧任务数、队列总量、10MB 大帧都被挡下/断开，且能自动恢复。" + detail, ev)


def run_v07(h):
    """N7：WS 发送在主线程 join()；对端不读时主线程不应被拖住。

    做法：把 mock 的接收窗口压到 32KB，三路客户端同时"暂停读"8 秒，然后用
    RCON 连续制造主线程 chat 事件（`angela debug chat` 走的就是
    GameEventForwarder → sendGameEvent → sendEnvelope），量 RCON 往返延迟。
    延迟尖峰/超时 = 主线程被 join 卡住。
    """
    if h.mock is None:
        return manual("未接入 bridge_mock，无法制造不读的对端")
    for av in AVATARS:
        _reconnect(h, av)
    for av in AVATARS:
        if not _wait_connected(h, av, timeout=15.0):
            return manual(f"{av} 未接入 mock，无法制造背压")

    h.mock.clear()
    h.mark("v07")
    for av in AVATARS:
        h.mock.policy(av, "stall", stall_seconds=8.0)
        _reconnect(h, av)
    time.sleep(3.5)     # 等重新鉴权 + 进入暂停读

    lat, errors, sent, aborted = [], 0, 0, False
    # RCON 单包上限约 1446 字节：消息体 1200 字（含命令头约 1230 字节）刚好不撑断。
    # 单条 chat 事件约 1.3KB，×1500 条 ×3 路 ≈ 5.8MB，足够顶穿客户端发送缓冲。
    payload = "V7" + ("x" * 1200)
    try:
        h.mock.record(False)      # 这一轮帧没有分析价值，别把 JSONL 灌满
    except Exception:             # noqa: BLE001
        pass
    t_all = time.time()
    for i in range(1500):
        t0 = time.time()
        echo = h.cmd(f"angela debug chat V7 {payload}{i:03d}")
        dt = time.time() - t0
        sent += 1
        lat.append(dt)
        if not echo:
            errors += 1
        if dt > 2.0:
            aborted = True
            break
        if time.time() - t_all > 20.0:
            aborted = True
            break

    try:
        h.mock.record(True)
    except Exception:             # noqa: BLE001
        pass
    h.reconnect()      # 迟到的 RCON 响应会和下一条命令串包，重连最省事
    peak = max(lat) if lat else 0.0
    p95 = sorted(lat)[int(len(lat) * 0.95) - 1] if len(lat) >= 20 else peak
    tail = h.grep(r"发送 WS 消息|join|卡住|Can't keep up|tick", "v07")
    ev = [f"发送 {sent} 条 chat 事件，RCON 峰值延迟 {peak:.2f}s，p95 {p95:.2f}s，"
          f"空回显 {errors} 次，提前中止={aborted}"]
    if tail:
        ev.append("日志样例：" + tail[-1][:160])

    # 等暂停读结束，确认连接自愈
    time.sleep(max(0.0, 8.0 - (time.time() - t_all)) + 1.0)
    recovered = all(_wait_connected(h, av, timeout=15.0) for av in AVATARS)
    ev.append(f"背压解除后三路连接恢复={recovered}")

    detail = "；".join(ev)
    if peak >= 2.0 or aborted:
        return bad("对端不读时主线程被 WS 发送拖住（sendEnvelope 里 sendText().join()）："
                   + detail, ev)
    if peak >= 1.0:
        return weak("延迟有尖峰但没到 2s，可能压得不够（rcvbuf/帧数可调）。" + detail, ev)
    if sent < 400:
        return weak("没发够量，背压没压出来，结论不可靠。" + detail, ev)
    return ok("对端暂停读 8 秒期间 RCON 往返正常，主线程没有被 join 拖住。"
              "注意：JDK 自身会吸收一部分背压，'有界队列'本身仍需代码评审确认；"
              "本项只证主线程没有被拖住。" + detail, ev)


CASES = [
    Case("V04", "N4", "任务队列/单帧数量/大帧上限",
         ("rcon", "bridge"),
         "一帧下发 200 个 queue=true 任务、再补 5 帧×16；随后下发 10MB 单帧。"
         "队列长度应 ≤64、单帧 ≤16，大帧应被拒/断开，且能自动恢复。",
         run_v04,
         fix="handleActionPayload 限每帧 tasks≤16、单帧≤256KB；RuntimeContext.enqueue 限队列；"
             "textBuffer 超限断开。",
         destructive=True),
    Case("V07", "N7", "WS 发送主线程 join，慢对端卡 tick",
         ("rcon", "bridge"),
         "把 mock 接收窗口压到 32KB 并暂停读 8 秒，期间用 RCON 连续制造 chat 事件："
         "RCON 往返不应出现秒级尖峰/超时。",
         run_v07,
         fix="sendEnvelope 改有界异步队列，禁止主线程 join；队列满时丢弃并计数。",
         destructive=True),
]

core.register(*CASES)
