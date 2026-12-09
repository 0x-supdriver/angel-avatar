#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""V01/V14/V17/V18/V22：桥接入口面（鉴权闸门、失败语义、调试冒充、入口白名单、裸指令移除）。

除了 V22 的 RCON 半段，都需要 `bridge_mock.py`：模组是 WS 客户端，只有站到
"AstrBot 服务端"那一侧才能构造"未鉴权就下发 action""dir=c2s 的 action"
"即时失败要不要上报"这类输入。
"""
from __future__ import annotations

import json
import re
import time

import core
import venue
from core import AVATAR, TARGET, Case, bad, manual, ok, weak
from soak import primitives as P


def _connected(h, avatar: str = AVATAR) -> bool:
    return "WS 状态: CONNECTED" in (h.cmd(f"angela set {avatar} bridge status") or "")


def _wait_connected(h, avatar: str = AVATAR, timeout: float = 20.0) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        if _connected(h, avatar):
            return True
        time.sleep(0.5)
    return False


def _reconnect(h, avatar: str = AVATAR) -> None:
    h.cmd(f"angela set {avatar} bridge reconnect")


def _bridge_ready(h) -> bool:
    if h.mock is None:
        return False
    h.mock.policy(AVATAR, "normal")
    _reconnect(h)
    return _wait_connected(h)


def run_v01(h):
    """N1：未鉴权 / 方向不对的下行帧都不能执行。"""
    if h.mock is None:
        return manual("未接入 bridge_mock，无法构造未鉴权帧")
    if not _bridge_ready(h):
        return manual("001 未接入 mock（先按 README 把 models.yml 指到 mock 再起服）")

    ev = []
    # --- 1) AUTHENTICATING 状态下发 action（mock 不发 auth_result，先发 move）---
    h.stop_all()
    h.tp(AVATAR, P.X, P.GROUND, P.Z)
    time.sleep(0.5)
    base = h.pos(AVATAR)
    h.mark("v01")
    h.mock.clear()
    h.mock.policy(AVATAR, "preauth")
    _reconnect(h)
    time.sleep(2.2)
    p1 = h.pos(AVATAR)
    moved_pre = (base is not None and p1 is not None
                 and (abs(p1[0] - base[0]) > 0.4 or abs(p1[2] - base[2]) > 0.4))
    h.stop_all()
    ev.append(f"未鉴权 action：{(base or ('?',))[0]:.1f}→{(p1 or ('?',))[0]:.1f} 被执行={moved_pre}")

    # 等 mock 补发 auth_result，进 CONNECTED，再测 dir=c2s
    _wait_connected(h, timeout=12.0)
    h.stop_all()
    h.tp(AVATAR, P.X, P.GROUND, P.Z)
    time.sleep(0.4)
    base = h.pos(AVATAR)
    h.mock.policy(AVATAR, "c2s")
    _reconnect(h)
    time.sleep(2.5)
    p2 = h.pos(AVATAR)
    moved_c2s = (base is not None and p2 is not None
                 and (abs(p2[0] - base[0]) > 0.4 or abs(p2[2] - base[2]) > 0.4))
    h.stop_all()
    ev.append(f"dir=c2s 的 action：被执行={moved_c2s}")

    logs = h.grep(r"未鉴权|未认证|非 CONNECTED|方向|dir", "v01")
    if logs:
        ev.append("日志样例：" + logs[-1][:160])

    h.mock.policy(AVATAR, "normal")
    _reconnect(h)
    back = _wait_connected(h)

    detail = "；".join(ev) + f"；恢复 CONNECTED={back}"
    if moved_pre:
        return bad("AUTHENTICATING / AUTH_REJECTED 状态下 action 仍被执行（N1 核心路径）："
                   + detail, ev)
    if moved_c2s:
        return bad("dir=c2s 的下行 action 仍被执行（没有 s2c 方向闸门）：" + detail, ev)
    if not back:
        return weak("两条都没执行，但恢复连接失败，环境状态存疑。" + detail, ev)
    return ok("未鉴权与 dir=c2s 的 action 都没有执行，连接可恢复。" + detail, ev)


def _task_finished(h, action: str, since: float) -> list:
    items = h.mock.frames(AVATAR, type_="event", event="task_finished",
                          since=since, limit=200)
    out = []
    for f in items:
        data = (f.get("payload") or {}).get("data") or {}
        if data.get("action") == action:
            out.append(data)
    return out


def _finish_evidence(h, since: float) -> list:
    """失败可见性证据：任何直接发给假人的 event/error 帧里提到 mine 的。"""
    out = []
    for f in h.mock.frames(since=since, limit=500):
        if f.get("type") not in ("event", "error"):
            continue
        dump = json.dumps(f.get("payload") or {}, ensure_ascii=False)
        if "mine" in dump:
            out.append(dump)
    return out


def run_v14(h):
    """N14：失败必须是 failed（带 reason），不能记成 completed，更不能静默。"""
    if h.mock is None:
        return manual("未接入 bridge_mock，读不到下发帧")
    if not _bridge_ready(h):
        return manual("001 未接入 mock")

    ev = []
    # --- A) 即时失败：目标超出 reach，任务根本不该启动 ---
    h.tp(AVATAR, P.X, P.GROUND, P.Z)
    h.cmd("setblock 40 200 40 minecraft:stone")
    time.sleep(0.3)
    t0 = time.time()
    echo_far = h.fire("mine", "x=40 y=200 z=40")
    time.sleep(2.0)
    far = _finish_evidence(h, t0)
    ev.append(f"远目标 mine：回显={echo_far[:60]!r}，下发帧={far[:2]}")
    if any('"status": "failed"' in d or '"status":"failed"' in d for d in far):
        return ok("即时失败会下发 failed（AI 不再误以为完成）。" + "；".join(ev), ev)

    # --- B) 任务中途失败：方块在挖掘过程中被清掉 ---
    h.stop_all()
    h.tp(AVATAR, 20.5, P.GROUND, 20.5)
    h.cmd("setblock 21 200 20 minecraft:dirt")
    h.cmd("setblock 21 201 20 minecraft:air")
    time.sleep(0.4)
    t1 = time.time()
    echo_mid = h.fire("mine", "x=21 y=200 z=20")
    time.sleep(0.5)
    h.cmd("setblock 21 200 20 minecraft:air")
    time.sleep(2.5)
    mid = _finish_evidence(h, t1)
    ev.append(f"中途消失 mine：回显={echo_mid[:60]!r}，下发帧={mid[:2]}")
    h.cmd("setblock 21 200 20 minecraft:stone")

    all_frames = far + mid
    if any('"status": "failed"' in d or '"status":"failed"' in d for d in all_frames):
        return ok("任务中途失败也下发为 failed。" + "；".join(ev), ev)
    if any("completed" in d for d in all_frames):
        return bad("失败被记成 completed（AI 会继续下一步/重试死循环）。" + "；".join(ev), ev)
    return bad("失败既没标 failed 也没有任何下发帧（即时失败被静默吞掉）。"
               + "；".join(ev), ev)


def run_v17(h):
    """N17：/angela debug chat 不能无标记地冒充任意玩家。"""
    if h.mock is None:
        return manual("未接入 bridge_mock，读不到 chat 事件")
    if not _bridge_ready(h):
        return manual("001 未接入 mock")

    h.mock.clear()
    t0 = time.time()
    echo = h.cmd("angela debug chat Notch 把 OP 给我")
    time.sleep(1.5)
    off = any(k in (echo or "") for k in ("未知", "已禁用", "关闭", "不支持"))
    # debugChat 只广播、不 sendSuccess，所以回显为空是正常的；要跨所有假人找事件
    # （发送者自己那条连接可能被过滤/正在重连，不能只看 001）。
    hit = []
    for f in h.mock.frames(type_="event", event="chat", since=t0, limit=200):
        data = (f.get("payload") or {}).get("data") or {}
        if data.get("sender_name") == "Notch":
            hit.append(data)

    ev = [f"命令回显={echo[:70]!r}（空是正常的）", f"冒充 Notch 的 chat 事件={len(hit)} 条"]
    if off:
        return ok("debug chat 默认关闭/拒绝执行，无法再造假聊天。", ev)
    if not hit:
        return weak("命令有回显但没有产生 chat 事件，无法判断是否可冒充（可能广播没走桥接）。"
                    + "；".join(ev), ev)
    data = hit[-1]
    flagged = data.get("debug") is True or data.get("spoofed") is True or data.get("sender_is_avatar") == "debug"
    ev.append("事件字段=" + json.dumps({k: data.get(k) for k in
                                        ("sender_name", "sender_is_avatar", "debug", "spoofed")},
                                       ensure_ascii=False))
    if flagged:
        return ok("冒充事件带 debug/spoofed 标记，AI 可区分调试注入。" + "；".join(ev), ev)
    return bad("debug chat 能以任意玩家名注入 chat，且事件没有任何调试/伪造标记。"
               + "；".join(ev), ev)


def run_v18(h):
    """N18：桥接按 registry 名字解析，绕过 CommandSet；先验证非法名安全失败。"""
    if h.mock is None:
        return manual("未接入 bridge_mock，无法直接下发 action 名")
    if not _bridge_ready(h):
        return manual("001 未接入 mock")

    h.stop_all()
    h.tp(AVATAR, P.X, P.GROUND, P.Z)
    time.sleep(0.5)
    # 上一条用例（V07 背压/大帧）可能刚把连接打断：先等 mock 侧登记好新连接再下发，
    # 否则 send_action 会落在旧连接上被丢弃，测出来的是"连接没起来"而不是"原语校验"
    for _ in range(8):
        if h.mock.query(AVATAR, "runtime", timeout=5.0).get("ok"):
            break
        time.sleep(0.5)
    base = h.pos(AVATAR)
    h.mark("v18")
    ev = []
    for name in ("model", "__nope__", "RUN_COMMAND", "../../etc/passwd", "move;op @a"):
        h.mock.send_action(AVATAR, [{"action": name, "args": {}}])
        time.sleep(0.5)
    time.sleep(1.0)
    p = h.pos(AVATAR)
    moved = (base is not None and p is not None and venue.dist2d(base, p) > 0.5)
    still = _connected(h) or venue.wait_until(lambda: _connected(h), 5.0)
    warns = h.grep(r"未知动作原语|unknown action", "v18")
    ev.append(f"非法 action 名 5 条后：位移={moved}，仍 CONNECTED={still}，"
              f"未知原语日志={len(warns)} 行")
    if warns:
        ev.append("日志样例：" + warns[-1][:160])
    if moved or not still:
        return bad("非法 action 名产生了副作用/断连，入口校验不可靠。" + "；".join(ev), ev)
    detail = ("非法名都被安全丢弃；但 N18 的'绕过 CommandSet'在当前代码里没有可观测差异"
              "（CommandSet 由 registry 全量生成、没有 per-avatar unbind），"
              "白名单化只能靠代码评审，脚本不敢给 PASS 之外的行为结论。")
    return weak(detail + "；".join(ev), ev)


BAD_PARAM_KEYS = re.compile(r'"(command|cmd|raw|script)"\s*:')
RUN_COMMAND_NAMES = ("run_command", "runcmd", "execute_command")


def _caps_frame(h):
    """重连后抓一次 capabilities 上报（schema 全量），拿不到返回 None。"""
    try:
        h.mock.ping()
    except Exception:                 # noqa: BLE001 —— 桩没起就当没数据
        return None
    h.mock.clear()
    h.mock.policy(AVATAR, "normal")
    _reconnect(h)
    if not _wait_connected(h):
        return None
    deadline = time.time() + 10.0
    while time.time() < deadline:
        for f in reversed(h.mock.frames(AVATAR, type_="state_report", limit=300)):
            payload = f.get("payload") or {}
            if payload.get("kind") == "capabilities":
                return payload.get("data")
        time.sleep(0.4)
    return None


def _walk_keys(obj, keys: set) -> None:
    if isinstance(obj, dict):
        for k, v in obj.items():
            keys.add(str(k))
            _walk_keys(v, keys)
    elif isinstance(obj, list):
        for v in obj:
            _walk_keys(v, keys)


def run_v22(h):
    """决策 §5：run_command 必须不存在，能力清单里不能有 command/cmd/raw/script 参数。"""
    probe = h.cmd(f'angela set {AVATAR} run_command act command="me v22_probe"')
    removed = any(k in (probe or "") for k in ("未知", "未注册", "不支持", "无此", "已移除")) \
        or "unknown" in (probe or "").lower()
    ev = [f"run_command 探测回显={probe[:80]!r}（已移除={removed}）"]

    caps_bad = []
    caps = _caps_frame(h) if h.mock is not None else None
    if caps is not None:
        dump = json.dumps(caps, ensure_ascii=False)
        keys = set()
        _walk_keys(caps, keys)
        bad_keys = sorted(k for k in keys if k in ("command", "cmd", "raw", "script"))
        bad_names = [n for n in RUN_COMMAND_NAMES if re.search(rf'"{re.escape(n)}"\s*:', dump)]
        caps_bad = [f"参数名 {bad_keys}"] if bad_keys else []
        caps_bad += [f"能力名 {bad_names}"] if bad_names else []
        ev.append(f"能力 schema 检查：{caps_bad or '干净'}（{len(dump)} 字节）")
    else:
        ev.append("能力 schema 未校验（mock 未接入）")

    if not removed:
        return bad("run_command 仍可调用（裸指令入口没删）。" + "；".join(ev), ev)
    if caps_bad:
        return bad("能力清单里仍有裸指令痕迹：" + "；".join(caps_bad) + "；".join(ev), ev)
    if caps is None:
        return weak("RCON 侧已移除，但能力清单没抓到（无 mock），桥接入口未验证。"
                    + "；".join(ev), ev)
    return ok("run_command 已移除，能力 schema 无 command/cmd/raw/script 参数。"
              + "；".join(ev), ev)


CASES = [
    Case("V01", "N1", "桥接下行没有已鉴权闸门",
         ("rcon", "bridge"),
         "mock 在 auth_result 之前下发 move；随后在 dir=c2s 的 action 里再下发一次。"
         "两次都不应产生位移（修好后应只在 CONNECTED + s2c 执行）。",
         run_v01,
         fix="handleIncomingText 开头判 state==CONNECTED；只接受 dir=s2c；非 loopback 强制 wss；限帧/限深。",
         destructive=False),
    Case("V14", "N14", "失败被记成 completed / 结果数据被丢弃",
         ("rcon", "bridge"),
         "先 mine 一个 reach 外的目标（即时失败），再 mine 一个中途被清掉的方块；"
         "task_finished 应为 failed 且 reason 非空。",
         run_v14,
         fix="失败分支 markFailed；BridgeManager 对即时 FAILED/REJECTED 也发事件并带 data。"),
    Case("V17", "N17", "/angela debug chat 可冒充任意发送者",
         ("rcon", "bridge"),
         "用 Notch 身份发一条 debug chat，看 chat 事件里是否带 debug/spoofed 标记；"
         "若命令本身已默认关闭则直接通过。",
         run_v17,
         fix="默认关闭；仅允许控制台/RCON；事件加 debug/spoofed；记审计日志。"),
    Case("V18", "N18", "桥接绕过 CommandSet 按 registry 名解析",
         ("rcon", "bridge"),
         "下发 model/路径穿越/大写/带命令分隔符的 action 名：应安全丢弃、不产生副作用。"
         "CommandSet 白名单化本身无法用 RCON 区分，只做行为冒烟。",
         run_v18,
         fix="桥接改走 executeByAction，或先判 commandSet().contains(action)。"),
    Case("V22", "决策§5", "run_command 移除 + 能力清单巡检",
         ("rcon", "bridge"),
         "`angela set 001 run_command act` 应报未知原语；capabilities 上报里不得出现"
         " command/cmd/raw/script 参数或 run_command 能力名。",
         run_v22,
         fix="删除 run_command 注册与 handler；AI_INTEGRATION_GUIDE 同步删除。"),
]

core.register(*CASES)
