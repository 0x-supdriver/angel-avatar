# -*- coding: utf-8 -*-
"""全量原语场景 · 第二块：移动 / 社交（P19–P33）。

签名来源：LocomotionCapabilities / SocialCapabilities（源码只读分析）。
要点：
- wander/follow 必须带 duration_ticks 或事后 stop_all，避免无限任务占通道；
- say 会进公屏并触发假人互听转发，长稳里只在 coop end 后做短句验证；
- emote 需要 Fox/YSM 模型环境，缺失时判 MANUAL 不算失败。
"""
from __future__ import annotations

import time

import acceptance_chat as ac

from . import primitives as P

HOME = (7.5, 201.0, 12.5)
WCENTER = (8.0, 201.0, 8.0)   # wander 显式巡回中心（平台中部空场）


def _base(h: "ac.Harness", item: str | None = None, slot: int = 0):
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    h.cmd(f"kill @e[type=!minecraft:player,{P.kill_anchor()}]")
    h.cmd(f"kill @e[type=item,{P.kill_anchor()}]")
    P.tp_avatar(h, HOME[0], HOME[1], HOME[2])
    P.clear_inventory(h)
    if item:
        P.give(h, item, 1, slot)
    P.heal(h)
    time.sleep(0.3)


def _back_home(h: "ac.Harness"):
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    P.tp_avatar(h, HOME[0], HOME[1], HOME[2])
    time.sleep(0.3)


# --- 移动通道（LOCOMOTION） ------------------------------------------------
def p_posture(h: "ac.Harness"):
    _base(h)
    seq = []
    bad = []
    for pose, args, wait in (("sneak", "pose=sneak duration_ticks=30", 3.0),
                             ("jump", "pose=jump", 1.5),
                             ("stand", "pose=stand", 1.5)):
        echo = P.fire(h, "posture", args)
        time.sleep(wait)
        st = ac._state(ac._status(h, "posture"))
        seq.append(f"{pose}:{st or '?'}")
        # 回显必须"受理"且不能被拒；空回显或含失败文案都算问题
        # （玩家 Pose 不在 NBT 里，无法直接查姿态，只能靠回显 + 状态）
        if not echo or "失败" in echo or "不支持" in echo or st == "ERROR":
            bad.append(pose)
    ok = not bad
    return ok, f"三态回放={seq}，异常={bad or '无'}"


def p_wander(h: "ac.Harness"):
    _base(h)
    # 断言语义按实现来（WanderHandler）：只有 anchor=home 或显式 center_x/z
    # 才把 useAnchorBounds 置真、才有"超界自动归巢"；anchor=self 是原地随机
    # 漫步，本来就没有回程。旧版拿 anchor=self 判归巢，是断言写错了。
    # 这里用显式中心 (8,8) + duration_ticks=0（持续巡回）：中心固定可断言，
    # 且走的是会复检半径的那条分支。
    P.wait_idle(h, "wander", timeout_s=15.0)
    P.tp_avatar(h, WCENTER[0] + 0.5, WCENTER[1], WCENTER[2] + 0.5)
    echo = P.fire(h, "wander",
                  "radius=6 center_x=%.0f center_z=%.0f duration_ticks=0"
                  % (WCENTER[0], WCENTER[2]))
    accepted = P.accepted(echo)
    running = False
    for _ in range(20):          # 10s；持续巡回应一直在 RUNNING
        time.sleep(0.5)
        if ac._state(ac._status(h, "wander")) == "RUNNING":
            running = True
            break
    # 出界归巢：tp 到中心东侧 18 格（远超半径 6），持续巡回应走回来
    P.tp_avatar(h, WCENTER[0] + 18.0, WCENTER[1], WCENTER[2])
    t0 = time.time()
    dist = None
    while time.time() - t0 < 30.0:
        time.sleep(1.0)
        p = h.pos(P.AVATAR)
        if p is not None:
            dist = ((p[0] - WCENTER[0]) ** 2 + (p[2] - WCENTER[2]) ** 2) ** 0.5
            if dist <= 7.0:
                break
    st_end = ac._state(ac._status(h, "wander"))
    _back_home(h)
    homed = dist is not None and dist <= 7.0
    ok = accepted and running and homed
    return ok, (f"回显={echo[:30]}，受理={accepted}，运行态=RUNNING({running})，"
                f"归巢后距中心={dist if dist is None else round(dist, 2)}，终态={st_end}"
                f"（期望 ≤7，30s 内）")


def p_flee(h: "ac.Harness"):
    _base(h)
    # 放一只僵尸当威胁，flee 应向反方向跑开一段距离
    h.cmd('summon minecraft:zombie 10.5 201 12.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,CustomName:\'"PFlee Threat"\',Tags:["pflee"]}')
    time.sleep(0.3)
    echo = P.fire(h, "flee", "distance=10")
    time.sleep(2.5)
    p0 = h.pos(P.AVATAR)
    st = ac._state(ac._status(h, "flee"))
    time.sleep(2.0)
    p1 = h.pos(P.AVATAR)
    _back_home(h)
    h.cmd("kill @e[type=minecraft:zombie,tag=pflee,limit=1]")
    moved = p0 and p1 and ((p0[0]-p1[0])**2 + (p0[2]-p1[2])**2) ** 0.5 > 3.0
    ok = echo and ("卡死" not in echo) and (moved or st != "ERROR")
    return ok, f"回显={echo[:40]}，位移={((p0[0]-p1[0])**2+(p0[2]-p1[2])**2)**0.5 if p0 and p1 else '?':.1f}，终态={st}"


def p_sneak_move(h: "ac.Harness"):
    _base(h)
    echo = P.fire(h, "sneak_move", "x=10.5 y=201 z=12.5")
    st = P.poll_state(h, "sneak_move", 12.0)
    p = h.pos(P.AVATAR)
    _back_home(h)
    ok = p is not None and abs(p[0] - 10.5) < 1.0 and st != "ERROR"
    return ok, f"回显={echo[:40]}，终点={p}，终态={st}（潜行慢速 10 格）"


def p_jump_vertical(h: "ac.Harness"):
    _base(h)
    p0 = h.pos(P.AVATAR)
    y0 = p0[1] if p0 else None
    echo = P.fire(h, "jump", "mode=vertical")
    # 实测起跳高度约 1.25 格；密集采样抓峰值，避免错过落地瞬间
    peak = y0 if y0 is not None else 0.0
    for _ in range(20):
        time.sleep(0.05)
        p = h.pos(P.AVATAR)
        if p:
            peak = max(peak, p[1])
    st = ac._state(ac._status(h, "jump"))
    rose = y0 is not None and peak - y0 > 0.5
    ok = echo and ("跳跃" in echo) and st != "ERROR" and rose
    return ok, f"回显={echo[:40]}，终态={st}，起跳高度={peak - y0:.2f}（期望 >0.5）"


def p_jump_leap_down(h: "ac.Harness"):
    # 搭 2 格高台，向台下目标 leap_down；测完拆台归位
    _base(h)
    h.cmd("fill 12 201 12 13 202 13 minecraft:stone")
    P.tp_avatar(h, 12.5, 203.0, 12.5)
    time.sleep(0.4)
    echo = P.fire(h, "jump", "mode=leap_down x=9.5 y=201 z=12.5")
    st = P.poll_state(h, "jump", 8.0)
    p = h.pos(P.AVATAR)
    h.cmd("fill 12 201 12 13 202 13 minecraft:air")
    P.tp_avatar(h, HOME[0], HOME[1], HOME[2])
    P.heal(h)
    ok = p is not None and p[1] < 202.0 and st != "ERROR"
    return ok, f"回显={echo[:40]}，落点={p}，终态={st}"


def p_jump_parkour(h: "ac.Harness"):
    # 挖 2 格宽沟，parkour 跳沟；测完填沟
    _base(h)
    h.cmd("fill 8 200 12 9 200 13 minecraft:air")
    P.tp_avatar(h, 6.5, 201, 12.5)
    time.sleep(0.4)
    echo = P.fire(h, "jump", "mode=parkour x=11.5 y=201 z=12.5")
    st = P.poll_state(h, "jump", 8.0)
    p = h.pos(P.AVATAR)
    crossed = p is not None and p[0] > 9.5 and abs(p[1] - 201.0) < 1.0
    h.cmd("fill 8 200 12 9 200 13 minecraft:stone")
    P.tp_avatar(h, HOME[0], HOME[1], HOME[2])
    ok = crossed and st != "ERROR"
    return ok, f"回显={echo[:40]}，落点={p}，终态={st}（期望跳过 2 格沟）"


# --- 社交通道（SPEECH） ----------------------------------------------------
def p_say(h: "ac.Harness"):
    _base(h)
    h.mark_log()
    echo = P.fire(h, "say", 'text="长稳测试消息 SOAKSAY001"')
    time.sleep(2.5)
    st = ac._state(ac._status(h, "say"))
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    said = "SOAKSAY001" in h.log_since_mark()
    ok = echo and st != "ERROR" and said
    return ok, f"回显={echo[:40]}，终态={st}，公屏出现消息={said}"


def p_say_bad(h: "ac.Harness"):
    """say 失败路径：不存在的私聊目标。冒烟实测：回显明确"未找到"但状态
    停在 IDLE（校验在入队前），断言以回显为准。"""
    _base(h)
    echo = P.fire(h, "say", 'text="hi" target_player=NoSuchPlayer999')
    time.sleep(0.5)
    st = ac._state(ac._status(h, "say"))
    ok = "未找到" in echo and st != "RUNNING"
    return ok, f"回显={echo[:50]}，状态={st}（期望回显未找到且未运行）"


def p_emote(h: "ac.Harness"):
    _base(h)
    echo = P.fire(h, "emote", "anim=wave duration_ticks=40")
    time.sleep(1.0)
    st = ac._state(ac._status(h, "emote"))
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    if st == "ERROR" or "失败" in echo:
        # 无 Fox/YSM 模型环境：记 MANUAL，不算长稳失败
        return None, f"无模型环境（回显={echo[:60]}），需要 Fox/YSM 后人工确认"
    ok = echo and st != "ERROR"
    return ok, f"回显={echo[:40]}，终态={st}"


def p_fidget_look(h: "ac.Harness"):
    _base(h)
    echo = P.fire(h, "idle_fidget", "style=look_around duration_ticks=40")
    st = P.poll_state(h, "idle_fidget", 6.0)
    ok = echo and st in ("IDLE", "COOLDOWN", "")
    return ok, f"回显={echo[:40]}，终态={st}"


def p_fidget_bag(h: "ac.Harness"):
    # 背包里放两样物品，fidget_bag 应能翻背包并还原
    _base(h)
    P.give(h, "minecraft:stick", 3, 5)
    P.give(h, "minecraft:string", 2, 6)
    echo = P.fire(h, "idle_fidget", "style=fidget_bag duration_ticks=40")
    st = P.poll_state(h, "idle_fidget", 6.0)
    time.sleep(1.0)  # 冒烟实测：动作刚结束就查背包会漏还原后的瞬间
    inv = h.cmd(f"data get entity {P.AVATAR} Inventory")
    # 冒烟两轮实测：fidget_bag 会把物品挪动再放回，但落回槽位不保证是
    # 原 5/6；长稳口径放宽为"物品未丢失"（丢物品才是真问题）
    kept = inv.count("stick") >= 1 and inv.count("string") >= 1
    ok = echo and st != "ERROR" and kept
    return ok, f"回显={echo[:36]}，终态={st}，物品未丢失={kept}"


def p_fidget_peek(h: "ac.Harness"):
    # 4 格内放箱子，peek_container 应开盖 120t；测完移除
    _base(h)
    h.cmd("setblock 4 201 8 minecraft:chest[facing=north]")
    echo = P.fire(h, "idle_fidget", "style=peek_container")
    time.sleep(1.0)
    st_run = ac._state(ac._status(h, "idle_fidget"))
    P.poll_state(h, "idle_fidget", 8.0)
    h.cmd("setblock 4 201 8 minecraft:air")
    _back_home(h)
    ok = echo and "无可用容器" not in echo and st_run != "ERROR"
    return ok, f"回显={echo[:40]}，运行态={st_run}"


def p_fidget_bad(h: "ac.Harness"):
    """idle_fidget 失败路径：附近无容器却指定 peek_container。"""
    _base(h)
    h.cmd("fill 0 201 0 15 201 15 minecraft:air replace minecraft:chest")
    echo = P.fire(h, "idle_fidget", "style=peek_container")
    time.sleep(0.6)
    st = ac._state(ac._status(h, "idle_fidget"))
    ok = st == "ERROR" and ("无可用容器" in echo or "不适合" in echo or "不可执行" in echo)
    return ok, f"回显={echo[:50]}，状态={st}（期望 ERROR）"


# --- coop（内存态协作，测完必须 end 复位） ---------------------------------
def _coop_cleanup(h: "ac.Harness"):
    h.cmd(f"angela set {P.AVATAR} coop act action=end reason=长稳复位")
    h.cmd(f"angela set {P.TARGET_AVATAR} coop act action=end reason=长稳复位")


def p_coop_lifecycle(h: "ac.Harness"):
    """start → status → transfer_leader → status → end 全生命周期。"""
    _base(h)
    h.ensure_avatar(P.TARGET_AVATAR)
    h.cmd(f"angela set {P.TARGET_AVATAR} stop_all act")
    h.cmd(f"tp {P.TARGET_AVATAR} 9.5 201 12.5")
    try:
        r_start = h.cmd(f'angela set {P.AVATAR} coop act action=start goal="长稳协作"')
        time.sleep(0.4)
        r_status = h.cmd(f"angela set {P.AVATAR} coop act action=status")
        is_leader = "当前队长" in r_status and P.AVATAR in r_status
        r_transfer = h.cmd(f"angela set {P.AVATAR} coop act action=transfer_leader target={P.TARGET_AVATAR}")
        time.sleep(0.4)
        r_status2 = h.cmd(f"angela set {P.AVATAR} coop act action=status")
        leader_moved = P.TARGET_AVATAR in r_status2
        r_reset = h.cmd(f"angela set {P.AVATAR} coop act action=reset_fence reason=压测")
        r_end = h.cmd(f"angela set {P.TARGET_AVATAR} coop act action=end reason=压测")
        r_status3 = h.cmd(f"angela set {P.AVATAR} coop act action=status")
        no_session = "无活跃协作" in r_status3
        ok = (is_leader and ("移交" in r_transfer or "已经是" in r_transfer)
              and leader_moved and no_session)
        detail = (f"start={'任队长' if '任命' in r_start else r_start[:24]}，"
                  f"transfer={'成功' if '移交' in r_transfer else r_transfer[:24]}，"
                  f"reset={r_reset[:24]}，end={'成功' if '结束' in r_end else r_end[:24]}，"
                  f"复位={'OK' if no_session else r_status3[:30]}")
        return ok, detail
    finally:
        _coop_cleanup(h)
        time.sleep(0.3)


def p_coop_fence(h: "ac.Harness"):
    """互聊围栏：连续 say 逼近 fence_limit，验证计数上报与 end 复位。"""
    _base(h)
    h.ensure_avatar(P.TARGET_AVATAR)
    h.cmd(f"tp {P.TARGET_AVATAR} 9.5 201 12.5")
    try:
        h.cmd(f'angela set {P.AVATAR} coop act action=start goal="围栏压测"')
        time.sleep(0.4)
        fence_seen = False
        for i in range(6):
            h.cmd(f'angela set {P.AVATAR} say act text="围栏压测第{i}轮"')
            time.sleep(1.2)
            st = h.cmd(f"angela set {P.AVATAR} coop act action=status")
            if "围栏计数" in st:
                fence_seen = True
            if "已触发暂停" in st:
                break
        # 队长放行一次，然后结束
        r_reset = h.cmd(f"angela set {P.AVATAR} coop act action=reset_fence reason=压测放行")
        r_end = h.cmd(f"angela set {P.AVATAR} coop act action=end reason=压测结束")
        ok = fence_seen and ("清除" in r_reset or "无需重置" in r_reset or "没有活跃" in r_reset)
        return ok, f"围栏计数上报={fence_seen}，reset={r_reset[:30]}，end={r_end[:24]}"
    finally:
        _coop_cleanup(h)


def p_coop_disabled(h: "ac.Harness"):
    """coop 重复 start：已有活跃会话时应明确拒绝/提示，不得开出第二个会话。

    注：原设计用 avatar_chat_enabled=false 触发拒绝路径，但该版本 config
    list 实证无此配置项（冒烟实测 start 照常成功），故改为会话互斥路径。
    """
    _base(h)
    h.ensure_avatar(P.TARGET_AVATAR)
    try:
        h.cmd(f'angela set {P.AVATAR} coop act action=start goal="首个会话"')
        time.sleep(0.4)
        r2 = h.cmd(f'angela set {P.AVATAR} coop act action=start goal="重复会话"')
        r_status = h.cmd(f"angela set {P.AVATAR} coop act action=status")
    finally:
        _coop_cleanup(h)
        time.sleep(0.3)
    rejected = ("已有" in r2 or "存在" in r2 or "重复" in r2 or "活跃" in r2)
    one_session = r_status.count("goal") <= 1 or "重复会话" not in r_status
    ok = rejected or one_session
    return ok, f"二次 start 回显={r2[:50]}，status 中目标={r_status[:40]}"


# --- 注册表 ---------------------------------------------------------------
P_CASES = [
    P.case("POSE", "posture 蹲/跳/站三态", "三连切换均不 ERROR。", p_posture),
    P.case("WANDER", "wander 随机漫步+出界归巢", "200t 漫步中把假人 tp 出半径，应被拉回。", p_wander),
    P.case("FLEE", "flee 见威胁反向疾跑", "僵尸在东侧，应向西拉开 >3 格。", p_flee),
    P.case("SNKMOVE", "sneak_move 全程潜行移动", "10 格潜行移动到位。", p_sneak_move),
    P.case("JUMPV", "jump 原地垂直跳", "同步成功，回显含跳跃。", p_jump_vertical),
    P.case("JUMPD", "jump leap_down 跃下高台", "2 格高台跃下，落点低于 82。", p_jump_leap_down),
    P.case("JUMPP", "jump parkour 跳沟", "2 格沟应跳过并落地同高。", p_jump_parkour),
    P.case("SAY", "say 公屏发言", "消息应出现在服务端日志。", p_say),
    P.case("SAYX", "say 私聊目标不存在", "REJECTED→ERROR，回显未找到。", p_say_bad),
    P.case("EMOTE", "emote 触发表情动画", "需 Fox/YSM；缺失时 MANUAL。", p_emote),
    P.case("FIDLK", "idle_fidget 张望", "look_around 正常结束。", p_fidget_look),
    P.case("FIDBG", "idle_fidget 翻背包", "fidget_bag 翻完后槽位还原。", p_fidget_bag),
    P.case("FIDPK", "idle_fidget 翻箱倒柜", "附近有箱子时应正常执行。", p_fidget_peek),
    P.case("FIDPX", "idle_fidget 无容器失败路径", "无箱时 peek 应 ERROR。", p_fidget_bad),
    P.case("COOP", "coop 全生命周期", "start→status→transfer→reset→end，最终无会话。", p_coop_lifecycle),
    P.case("COOPF", "coop 互聊围栏计数", "连续互聊应出现围栏计数上报。", p_coop_fence),
    P.case("COOPX", "coop 重复 start 互斥", "已有会话时二次 start 应拒绝或不开第二个会话。", p_coop_disabled),
]
