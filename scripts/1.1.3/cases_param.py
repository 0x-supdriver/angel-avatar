#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""V02/V03/V13/V19：参数校验面（N2 NaN、N3 距离、N13 长度、N19 未知/调度参数）。

这几条都能纯 RCON 判：看回显 + 看实体状态，不需要桥接。共同点是"先看回显
挡没挡住，再看有没有副作用"——只判回显会被"已执行指令"式的谎报骗过去。
"""
from __future__ import annotations

import math
import time

import core
import venue
from core import AVATAR, DEBUG_LOG, TARGET, Case, bad, manual, ok, weak
from soak import primitives as P

# RCON 单包有上限（实测 ~1446 字节，超过会直接被服务端断开），所以长参数取
# 1200 字：既超过修复建议的 STRING 默认上限（1024），又不会把 RCON 连接打断。
# WS 侧 5000+ 字的等价场景由 V04（大帧）覆盖，不必在这里硬凑 5000。
LONG_TEXT = "A" * 1200
LONG_GOAL = "B" * 1200


def _finite(p) -> bool:
    return p is not None and all(isinstance(v, float) and math.isfinite(v) for v in p)


def run_v02(h):
    """N2：NaN/Infinity 不应绕过范围校验，更不该写进实体坐标/朝向/伤害。"""
    base = h.pos(AVATAR)
    rot = h.rotation(AVATAR)
    if base is None:
        return manual("读不到 001 坐标，跳过")
    leaks, echoes = [], []
    probes = (
        ("move", "x=NaN y=201 z=8.5", "move 目标 x=NaN"),
        ("look_dir", "yaw=0 pitch=NaN", "look_dir 俯仰 pitch=NaN"),
        ("kill_aura", "damage_scale=NaN duration_ticks=20", "kill_aura damage_scale=NaN"),
        ("move", "x=1e400 y=201 z=4.5", "move 目标 x=1e400(Infinity)"),
    )
    for prim, args, label in probes:
        echo = h.fire(prim, args)
        time.sleep(0.9)
        echoes.append(f"{label} -> {echo[:70] or '空回显'}")
        if not core.looks_rejected(echo):
            leaks.append(label)
        h.stop(prim)
        h.cmd(f"angela set {AVATAR} stop_all act")
        time.sleep(0.3)

    h.stop_all()
    time.sleep(0.5)
    p2 = h.pos(AVATAR)
    r2 = h.rotation(AVATAR)
    moved = venue.dist2d(base, p2) > 0.2
    pos_bad = not _finite(p2)
    rot_bad = r2 is None or not all(math.isfinite(v) for v in r2)
    ka = h.state("kill_aura")

    detail = (f"未被拒绝的参数={leaks or '无'}；位置变化={moved}"
              f"（{base}→{p2}），位置有限={not pos_bad}，朝向有限={not rot_bad}，"
              f"kill_aura 终态={ka or '?'}")
    if pos_bad or rot_bad:
        return bad("NaN/Infinity 已写进实体状态：" + detail, echoes)
    if leaks:
        return bad("参数校验被 NaN/Infinity 绕过（回显未拒绝）：" + detail, echoes)
    if moved:
        return bad("参数被拒绝了但实体仍被移动：" + detail, echoes)
    if ka == "RUNNING":
        return bad("kill_aura 接受 NaN 后仍在运行：" + detail, echoes)
    return ok("四条 NaN/Infinity 探测均被拒绝，位置/朝向/任务态无残留。" + detail, echoes)


def run_v03(h):
    """N3：move/wander/follow 的目标距离必须有上限，不能靠走过去无限加载区块。"""
    base = h.pos(AVATAR)
    if base is None:
        return manual("读不到 001 坐标，跳过")
    ev = []

    e1 = h.fire("move", "x=30000000 y=201 z=30000000")
    ok1 = core.looks_rejected(e1)
    time.sleep(2.5)
    p1 = h.pos(AVATAR)
    walked1 = venue.dist2d(base, p1) > 1.5
    h.stop("move")
    h.stop_all()
    ev.append(f"move 3e7: 拒绝={ok1}，2.5s 位移={venue.dist2d(base, p1):.2f} 回显={e1[:60]!r}")

    e2 = h.fire("wander", "center_x=30000000 center_z=30000000 duration_ticks=0")
    ok2 = core.looks_rejected(e2)
    time.sleep(2.5)
    p2 = h.pos(AVATAR)
    walked2 = venue.dist2d(p1 or base, p2) > 1.5
    h.stop("wander")
    h.stop_all()
    ev.append(f"wander 3e7: 拒绝={ok2}，2.5s 位移={venue.dist2d(p1 or base, p2):.2f} 回显={e2[:60]!r}")

    # 100 格外的真实目标：tp 002 过去（服务器侧，不动真人），follow 应被距离上限拒绝
    venue.reset(h, restore_blocks=False)
    h.tp(TARGET, 4.5, P.GROUND, 104.5)
    time.sleep(0.8)
    e3 = h.fire("follow", f"target={TARGET} duration_ticks=40")
    ok3 = core.looks_rejected(e3)
    time.sleep(2.0)
    p3 = h.pos(AVATAR)
    walked3 = venue.dist2d(base, p3) > 1.5
    h.stop("follow")
    ev.append(f"follow 100 格外: 拒绝={ok3}，位移={venue.dist2d(base, p3):.2f} 回显={e3[:60]!r}")
    h.tp(TARGET, 10.5, P.GROUND, 4.5)
    h.stop_all()

    far_loaded = h.is_loaded(1000, 64, 1000)
    ev.append(f"1000 格外区块是否被加载={far_loaded}")
    walked = [n for n, v in (("move", walked1), ("wander", walked2), ("follow", walked3)) if v]
    rejected = [n for n, v in (("move", ok1), ("wander", ok2), ("follow", ok3)) if v]
    detail = f"已拒绝={rejected or '无'}；仍在走向远目标={walked or '无'}；" + "；".join(ev)
    if walked:
        return bad("目标距离没有上限，假人真的在朝远目标走（会持续加载新区块）：" + detail, ev)
    if len(rejected) == 3:
        return ok("三条远目标请求都被回显拒绝，且没有位移。" + detail, ev)
    return weak("没有位移，但回显未表明拒绝（可能只是寻路失败，而非距离上限生效）：" + detail, ev)


def run_v13(h):
    """N13：`len:` 约束此前只有注释，超长字符串应被拒绝（或截断并写明）。"""
    ev, leaks = [], []
    echo = h.fire("say", f"text={LONG_TEXT}")
    say_ok = core.looks_rejected(echo)
    if not say_ok:
        leaks.append("say text=1200 字")
    h.stop("say")
    h.cmd(f"angela set {AVATAR} stop_all act")
    ev.append(f"say 1200 字: 拒绝={say_ok} 回显={echo[:70]!r}")

    echo = h.fire("coop", f"action=start goal={LONG_GOAL}")
    coop_ok = core.looks_rejected(echo)
    if not coop_ok:
        leaks.append("coop goal=1200 字")
    h.fire("coop", "action=end")
    ev.append(f"coop goal 1200 字: 拒绝={coop_ok} 回显={echo[:70]!r}")

    trunc = [e for e in ev if "截断" in e]
    detail = "；".join(ev) + "（若产品选择截断而不是拒绝，回显必须写明截断后长度）"
    if leaks:
        return bad(f"超长字符串被原样受理：{leaks}（配合 N4 可撑爆队列/AI 上下文）", ev)
    if trunc:
        return ok("超长字符串被截断：" + detail, ev)
    return ok("两条超长参数均被拒绝。" + detail, ev)


def run_v19(h):
    """N19：未声明字段 + 通用调度参数（timeout_ticks/queue）必须走白名单/强类型。"""
    ev, leaks = [], []
    probes = (
        ("未知字段 foo=bar", "x=5 y=201 z=5 foo=bar"),
        ("timeout_ticks 溢出", "x=5 y=201 z=5 timeout_ticks=9223372036854775807"),
        ("queue=maybe 非布尔", "x=5 y=201 z=5 queue=maybe"),
    )
    for label, args in probes:
        echo = h.fire("move", args)
        rejected = core.looks_rejected(echo)
        if not rejected:
            leaks.append(label)
        ev.append(f"{label}: 拒绝={rejected} 回显={echo[:70]!r}")
        h.stop("move")
        h.cmd(f"angela set {AVATAR} stop_all act")
        time.sleep(0.5)

    detail = "；".join(ev)
    if leaks:
        return bad(f"未声明/调度参数未被挡下：{leaks}（字段白名单失效）", ev)
    return ok("未知字段、timeout_ticks 溢出、非布尔 queue 都被拒绝。" + detail, ev)


def run_v23(h):
    """P02：compat 能力默认禁用，且 target/name 注入串必须被强校验拒绝。"""
    h.mark("v23")
    ev = []
    # 1) 默认禁用：即使装了 tpa_anywhere/warputils，也不能直接对 LLM 暴露
    echo0 = h.fire("tpa_request", 'target="@a"')
    default_off = core.looks_rejected(echo0)
    ev.append(f"未启用时 tpa_request 回显={echo0[:70]!r}，默认禁用={default_off}")
    if not default_off:
        return bad("compat 能力未默认禁用，装模组即可被 AI 调用（P02 未生效）。" + "；".join(ev), ev)

    # 2) 启用后逐条注入探测：@a / 空格追加参数 / 命令分隔符 / 超长串
    h.cmd(f"angela set {AVATAR} tpa_request enable")
    probes = (
        ("@a 选择器", 'target="@a"'),
        ("空格追加参数", 'target="a b"'),
        ("命令分隔符", 'target="x;op @a"'),
        ("超长 target", f'target={"A" * 40}'),
    )
    leaks, no_mod = [], False
    try:
        for label, args in probes:
            echo = h.fire("tpa_request", args)
            # 没装 tpa/warp 模组时 handler 会以"未检测到模组"提前失败，这也算被挡下
            rejected = core.looks_rejected(echo) or "未检测到" in (echo or "")
            if not rejected:
                leaks.append(label)
            if "未检测到" in (echo or ""):
                no_mod = True
            ev.append(f"{label}: 拒绝={rejected} 回显={echo[:70]!r}")
            time.sleep(0.2)
    finally:
        h.cmd(f"angela set {AVATAR} tpa_request disable")

    # 副作用检查：日志里不得出现被拼进去的 tpa 调用
    hits = h.grep(r"/tpa(here)? |/tpaccept |/tpdeny |/warp |Unknown or incomplete command",
                  "v23", DEBUG_LOG)
    ev.append(f"日志命中的 tpa/分隔符调用={len(hits)} 行")
    if leaks:
        return bad(f"注入串被拼进第三方指令通道：{leaks}", ev)
    if hits:
        return bad("注入串在日志里形成了实际指令调用。", ev)
    if no_mod:
        return weak("注入串全部被拒，但本机没装 tpa_anywhere/warputils，"
                    "命中的是'未检测到模组'而不是正则校验（装了模组再跑才能判 PASS）。" + "；".join(ev), ev)
    return ok("compat 默认禁用；@a/空格/分隔符/超长 target 全被拒且无实际指令调用。" + "；".join(ev), ev)


CASES = [
    Case("V02", "N2", "NaN/Infinity 参数绕过范围校验",
         ("rcon",),
         "move x=NaN/z=NaN、look_dir pitch=NaN、kill_aura damage_scale=NaN、move x=1e400："
         "回显应拒绝，实体坐标/朝向不得出现 NaN，任务不得启动。",
         run_v02,
         fix="ParamSchema 转换后 Double.isFinite；INT 溢出检查；kill_aura 等 clamp 前判有限值。",
         destructive=True),
    Case("V03", "N3", "move/wander/follow 目标距离无上限",
         ("rcon",),
         "move 到 3000 万格、wander 中心 3000 万格、follow 100 格外假人：应拒绝或钳制，"
         "且 2~2.5 秒内不产生朝远目标的实际位移/新区块加载。",
         run_v03,
         fix="统一钳 max_move_distance（建议 256）；follow 加 max_follow_distance；wander 圆心钳半径。",
         destructive=True),
    Case("V13", "N13", "len: 长度约束从未生效",
         ("rcon",),
         "say text=1200 字、coop goal=1200 字：应拒绝（或截断并在回显写明），"
         "不能原样进内存/聊天/其他假人的 AI 上下文。",
         run_v13,
         fix="ParamSchema 实现 len:min..max，STRING 默认上限（如 1024），toJsonSchema 输出 maxLength。"),
    Case("V19", "N19", "未知字段与通用调度参数无白名单",
         ("rcon",),
         "move 附带 foo=bar / timeout_ticks=Long.MAX / queue=maybe：应拒绝未知键、"
         "溢出调度值与非法布尔，而不是原样透传。",
         run_v19,
         fix="validateAndNormalize 拒绝未知键（或只放行 SCHEDULER_KEYS）；start/end/timeout 做范围与溢出检查。"),
    Case("V23", "P02", "compat 拼命令注入（tpa/warp 的 target/name）",
         ("rcon",),
         "compat 能力应默认禁用；启用后 target=@a、a b、x;op @a、超长串都必须被拒绝，"
         "且日志里不出现被拼进去的 tpa/tpaccept/;op 调用。",
         run_v23,
         fix="先解析在线玩家真实 username 再断言字符集；home/warp 名校验 ^[A-Za-z0-9_-]{1,32}$；"
             "defaultEnabled=false。"),
]

core.register(*CASES)
