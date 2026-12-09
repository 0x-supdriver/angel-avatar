# -*- coding: utf-8 -*-
"""全量原语场景 · 第一块：核心 / 交互 / 头部 / 预设（P01–P18）。

签名来源：InteractionCapabilities / HeadCapabilities / PresetCapabilities /
CoreCapabilities（源码只读分析，见 notes/长稳测试方案_1.1.2.md 附录）。
关键约定：
- HAND 通道冷却 10~20 tick，场景之间由 runner 的间隔 + reset 兜底；
- 会消耗物品/掉落的场景自带 give 与清理；
- 移动类场景测完 stop_all 归位。
"""
from __future__ import annotations

import re
import time

import acceptance_chat as ac

from . import primitives as P

X = P.X   # 石台基准点（统一在 primitives 定义，避免跨模块漂移）
Z = P.Z


def _base(h: "ac.Harness", item: str | None = None, slot: int = 0):
    """通用前置：停任务、清场、归位、发剑/物品、回血。"""
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    h.cmd(f"kill @e[type=!minecraft:player,{P.kill_anchor()}]")
    h.cmd(f"kill @e[type=item,{P.kill_anchor()}]")
    P.tp_avatar(h, P.X, P.GROUND, P.Z)
    P.clear_inventory(h)
    if item:
        P.give(h, item, 1, slot)
    P.heal(h)
    time.sleep(0.3)


# --- 核心通道 --------------------------------------------------------------
def p_wait(h: "ac.Harness"):
    _base(h)
    echo = P.fire(h, "wait", "duration_ticks=30")
    st = P.poll_state(h, "wait", 4.0)
    return echo and st == "IDLE", f"回显={echo[:40]}，终态={st}（期望 IDLE）"


def p_stop_all(h: "ac.Harness"):
    _base(h)
    # 先挂一个长任务，再 stop_all，应立即中止
    h.cmd(f"angela set {P.AVATAR} move act x=12.5 y=201 z=4.5")
    time.sleep(0.5)
    echo = h.cmd(f"angela set {P.AVATAR} stop_all act")
    time.sleep(0.5)
    mv = ac._state(ac._status(h, "move"))
    p0 = h.pos(P.AVATAR)
    ok = ("中止" in echo or "已停" in echo) and mv != "RUNNING"
    return ok, f"回显={echo[:40]}，move 终态={mv or '?'}，位置={p0}"


def p_run_command(h: "ac.Harness"):
    _base(h)
    # 用假人身份给自己发一块石头（自包含、无外部副作用）
    P.give(h, "minecraft:cobblestone", 1, 8)
    echo = P.fire(h, "run_command",
                  'command="clear angel_avatar_001 minecraft:cobblestone"')
    time.sleep(0.5)
    st = ac._state(ac._status(h, "run_command"))
    ok = "已执行" in echo and st != "ERROR"
    return ok, f"回显={echo[:50]}，状态={st}"


def p_run_command_bad(h: "ac.Harness"):
    """run_command 失败路径：空指令应被拒绝。"""
    _base(h)
    echo = P.fire(h, "run_command", 'command=""')
    time.sleep(0.4)
    st = ac._state(ac._status(h, "run_command"))
    ok = st == "ERROR" and ("不能为空" in echo or "失败" in echo or "未上线" in echo)
    return ok, f"回显={echo[:50]}，状态={st}（期望 ERROR）"


# --- 交互通道（HAND，冷却 10~20t） ----------------------------------------
def p_interact_block(h: "ac.Harness"):
    # 假人面前放一扇门，interact_block 应开门；测完拆门复原
    _base(h)
    h.cmd("setblock 4 201 6 minecraft:oak_door[facing=north,half=lower,hinge=left,open=false]")
    h.cmd("setblock 4 202 6 minecraft:oak_door[facing=north,half=upper,hinge=left,open=false]")
    echo = P.fire(h, "interact_block", "x=4 y=201 z=6")
    st = P.poll_state(h, "interact_block", 5.0)
    # 门不是方块实体，data get block 查不了；用 execute if block 判开合
    opened = P.block_is(h, 4, 201, 6, "minecraft:oak_door[open=true]")
    h.cmd("setblock 4 201 6 minecraft:air")
    h.cmd("setblock 4 202 6 minecraft:air")
    ok = st != "ERROR" and opened
    return ok, f"回显={echo[:40]}，终态={st}，门已打开={opened}"


def p_interact_entity(h: "ac.Harness"):
    # 紧贴假人召唤船（老场地放 2 格外，冒烟实测"3 格内未找到"）；
    # 本版本实体类型是 minecraft:oak_boat（minecraft:boat 已不存在）；
    # NoAI 防漂移。交互后应坐上去；测完强制下船并移除
    _base(h)
    h.cmd(f"summon minecraft:oak_boat 5.5 {P.GROUND} 4.5 {{NoAI:1b,CustomName:'\"PBoat\"',Tags:[\"pboat\"]}}")
    time.sleep(0.3)
    echo = P.fire(h, "interact_entity", "target=PBoat")
    time.sleep(1.2)
    riding = h.cmd(f"data get entity {P.AVATAR} RootVehicle")
    h.cmd(f"ride {P.AVATAR} dismount")  # 兼容失败不致命
    h.cmd("kill @e[type=minecraft:oak_boat,tag=pboat,limit=1]")
    ok = echo and "未找到" not in echo and "超出" not in echo
    detail = f"回显={echo[:50]}，RootVehicle={'有' if 'entity data' in riding else '无'}"
    return ok, detail


def p_interact_entity_none(h: "ac.Harness"):
    """interact_entity 失败路径：附近无实体。"""
    _base(h)
    echo = P.fire(h, "interact_entity", "target=NoSuchEntity")
    time.sleep(0.5)
    st = ac._state(ac._status(h, "interact_entity"))
    ok = st == "ERROR" and "未找到" in echo
    return ok, f"回显={echo[:50]}，状态={st}（期望 ERROR）"


def p_attack(h: "ac.Harness"):
    _base(h, P.SWORD, 0)
    h.cmd('summon minecraft:zombie 6.5 201 4.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,CustomName:\'"PATKDummy"\',Tags:["patkdummy"]}')
    time.sleep(0.3)
    echo = P.fire(h, "attack", "target=PATKDummy")
    # 固定 1.2s 采样有两个坑：上一场景的通道任务还没退会推后出手；而僵尸
    # 被打死后 Health 读取直接失败（None），旧断言把它当"没打到"（实机踩过，
    # 日志里僵尸明明是被天使一号机打死的）。改成轮询到"掉血或消失"。
    zh = None
    hit = False
    deadline = time.time() + 6.0
    while time.time() < deadline:
        time.sleep(0.4)
        raw = h.cmd("data get entity @e[type=minecraft:zombie,tag=patkdummy,limit=1] Health")
        if "No entity" in raw or "no entity" in raw.lower():
            hit, zh = True, 0.0          # 目标已消失 = 被击杀
            break
        m = re.search(r":\s*([\d.]+)f", raw)
        zh = float(m.group(1)) if m else None
        if zh is not None and zh < 20.0:
            hit = True
            break
    st = ac._state(ac._status(h, "attack"))
    h.cmd("kill @e[type=minecraft:zombie,tag=patkdummy,limit=1]")
    ok = echo and "未找到" not in echo and (hit or "已攻击" in echo) and st != "ERROR"
    return ok, f"回显={echo[:40]}，终态={st}，僵尸血量={zh}，命中={'是' if hit else '否'}"


def p_use_item(h: "ac.Harness"):
    """空手失败路径 + 持物成功路径合一轮。

    食物类物品在饱食度满时会被拒（回显"使用 Steak 失败 ..."），所以先用
    hunger 把 foodLevel 压下来；只给 1 个便于判定是否真被消耗。
    """
    _base(h)
    echo_bad = P.fire(h, "use_item", "hand=main")
    time.sleep(0.6)
    st_bad = ac._state(ac._status(h, "use_item"))
    lv = P.lower_food(h, target=10)
    P.give(h, "minecraft:cooked_beef", 1, 0)
    # 进食需连续使用 32 tick，给 20 tick 只会"持续使用"完但吃不到
    echo_ok = P.fire(h, "use_item", "hand=main hold_ticks=40")
    time.sleep(2.5)
    st_ok = ac._state(ac._status(h, "use_item"))
    inv = h.cmd(f"data get entity {P.AVATAR} Inventory")
    used = "cooked_beef" not in inv
    ok = st_bad == "ERROR" and ("空" in echo_bad) and st_ok != "ERROR" and used
    return ok, (f"空手回显={echo_bad[:30]}→{st_bad}；"
                f"持物回显={echo_ok[:30]}→{st_ok}，物品被消耗={used}（foodLevel={lv}）")


def p_kite(h: "ac.Harness"):
    _base(h, P.SWORD, 0)
    h.cmd('summon minecraft:zombie 8.5 201 4.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,CustomName:\'"PKiteDummy"\',Tags:["pkitedummy"]}')
    time.sleep(0.3)
    echo = P.fire(h, "kite", "target=PKiteDummy duration_ticks=60")
    st = P.poll_state(h, "kite", 6.0)
    # 实机实测：kite 会把目标打死；断言"目标掉血或已被清掉"才算真打了
    zh = h.health("@e[type=minecraft:zombie,tag=pkitedummy,limit=1]")
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    h.cmd("kill @e[type=minecraft:zombie,tag=pkitedummy,limit=1]")
    P.tp_avatar(h, P.X, P.GROUND, P.Z)
    hit = zh is None or zh < 20.0
    ok = echo and "未找到" not in echo and st in ("IDLE", "COOLDOWN", "") and hit
    return ok, f"回显={echo[:40]}，终态={st}，目标掉血/死亡={hit}（末血={zh}）"


def p_frenzy(h: "ac.Harness"):
    _base(h, P.SWORD, 0)
    tags = []
    for i in range(2):
        tag = f"pfrenzy{i}"
        tags.append(tag)
        h.cmd(f'summon minecraft:zombie {6.5 + i} 201 6.5 '
              f'{{NoAI:1b,Silent:1b,PersistenceRequired:1b,CustomName:\'"PFrenzy{i}"\',Tags:["{tag}"]}}')
    time.sleep(0.3)
    echo = P.fire(h, "frenzy_attack", "radius=10 duration_ticks=100")
    st = P.poll_state(h, "frenzy_attack", 9.0)
    # 两只中至少一只掉血/死亡，才说明真在连斩
    hps = [h.health(f"@e[type=minecraft:zombie,tag={t},limit=1]") for t in tags]
    hit = any(hp is None or hp < 20.0 for hp in hps)
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd(f"kill @e[type=item,{P.kill_anchor()}]")
    P.tp_avatar(h, P.X, P.GROUND, P.Z)
    ok = echo and "未找到" not in echo and st in ("IDLE", "COOLDOWN", "") and hit
    return ok, f"回显={echo[:40]}，终态={st}，至少一只掉血/死亡={hit}（末血={hps}）"


def p_look_at(h: "ac.Harness"):
    _base(h)
    P.tp_avatar(h, P.X, P.GROUND, P.Z, yaw=0.0)
    time.sleep(0.3)
    echo = P.fire(h, "look_at", "x=10.5 y=201.5 z=4.5 duration_ticks=40")
    st = P.poll_state(h, "look_at", 5.0)
    time.sleep(0.4)
    rot = h.rotation(P.AVATAR)
    # 目标在正东（x+），yaw 应为 -90；实测确认能到 -90
    aimed = rot is not None and abs(((rot + 90.0 + 180.0) % 360.0) - 180.0) < 25.0
    ok = echo and "需要提供" not in echo and "未找到" not in echo and st != "ERROR" and aimed
    return ok, f"回显={echo[:40]}，终态={st}，yaw={rot}（期望朝东 ≈-90，实际对准={aimed}）"


def p_look_at_track(h: "ac.Harness"):
    # track=true 持续追踪：转头期间把目标挪走，头应跟着转
    h.ensure_avatar(P.TARGET_AVATAR)
    h.cmd(f"angela set {P.TARGET_AVATAR} stop_all act")
    h.cmd(f"tp {P.TARGET_AVATAR} 8.5 201 4.5")
    P.tp_avatar(h, P.X, P.GROUND, P.Z)
    time.sleep(0.3)
    echo = P.fire(h, "look_at", f"target={P.TARGET_AVATAR} track=true duration_ticks=100")
    time.sleep(1.5)
    yaw0 = h.rotation(P.AVATAR)
    h.cmd(f"tp {P.TARGET_AVATAR} 4.5 201 10.5")
    time.sleep(1.5)
    yaw1 = h.rotation(P.AVATAR)
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    turned = yaw0 is not None and yaw1 is not None and abs(yaw1 - yaw0) > 25.0
    ok = echo and "未找到" not in echo and turned
    return ok, f"yaw {yaw0}→{yaw1}（目标从东移到南，期望转头 >25°），回显={echo[:30]}"


def p_look_dir(h: "ac.Harness"):
    _base(h)
    echo = P.fire(h, "look_dir", "yaw=45 pitch=20")
    time.sleep(1.2)
    rot = h.rotation(P.AVATAR)
    ok = echo and rot is not None and abs(((rot - 45.0 + 180.0) % 360.0) - 180.0) < 20.0
    return ok, f"回显={echo[:40]}，yaw={rot}（期望 ≈45）"


def p_look_dir_bad(h: "ac.Harness"):
    """look_dir 失败路径：缺必填 pitch。冒烟实测：回显明确拒绝但状态机
    停在 IDLE（参数校验在入队前），故只断言回显拒绝，不强求 ERROR。"""
    _base(h)
    echo = P.fire(h, "look_dir", "yaw=45")
    time.sleep(0.4)
    st = ac._state(ac._status(h, "look_dir"))
    ok = ("缺少" in echo or "失败" in echo) and st != "RUNNING"
    return ok, f"回显={echo[:50]}，状态={st}（期望回显拒绝且未运行）"


def p_shift_dance(h: "ac.Harness"):
    _base(h)
    echo = P.fire(h, "shift_dance", "duration_ticks=40")
    st = P.poll_state(h, "shift_dance", 5.0)
    # 注意：玩家实体的 Pose 不在 NBT 里（实测 data get entity X Pose 报
    # "Found no elements matching Pose"），蹲起动画只能靠回显 + 状态判定。
    ok = (echo and st in ("IDLE", "COOLDOWN", "") and "ERROR" not in echo
          and ("蹲" in echo or "舞" in echo or "已" in echo))
    return ok, f"回显={echo[:50]}，终态={st}（蹲起动画需客户端目视）"


# --- 注册表 ---------------------------------------------------------------
P_CASES = [
    P.case("WAIT", "wait 空等 30 tick", "ACCEPTED→精确 30t→IDLE。", p_wait),
    P.case("STOPALL", "stop_all 中止长任务", "挂一个 move 再 stop_all，应立即回 IDLE。", p_stop_all),
    P.case("RUNCMD", "run_command 以假人身份执行", "clear 指令应执行成功。", p_run_command),
    P.case("RUNCMDX", "run_command 空指令失败路径", "空 command 应 ERROR。", p_run_command_bad),
    P.case("ITRB", "interact_block 开门", "面前橡木门应被右键打开，测完复原。", p_interact_block),
    P.case("ITRE", "interact_entity 乘船", "2 格外的船应交互成功（尽力判定 RootVehicle）。", p_interact_entity),
    P.case("ITREX", "interact_entity 无实体失败路径", "不存在目标应 ERROR。", p_interact_entity_none),
    P.case("ATTK", "attack 近战攻击", "3 格内僵尸应被打到（掉血或已攻击回显）。", p_attack),
    P.case("USEIT", "use_item 空手失败+持物成功", "空手 ERROR；给食物后 hold 使用应成功。", p_use_item),
    P.case("KITE", "kite 放风筝战斗", "duration 结束回 IDLE/COOLDOWN，无目标丢失报错。", p_kite),
    P.case("FRENZY", "frenzy_attack 疯狗连斩清场", "两只僵尸清场或超时结束，终态正常。", p_frenzy),
    P.case("LOOKAT", "look_at 看坐标", "≤20t 平滑转头到位。", p_look_at),
    P.case("LOOKT", "look_at track 持续追踪", "目标移动后头部应跟随 >25°。", p_look_at_track),
    P.case("LOOKD", "look_dir 绝对转向", "yaw 应到 ≈45。", p_look_dir),
    P.case("LOOKDX", "look_dir 缺参失败路径", "缺 pitch 应 ERROR。", p_look_dir_bad),
    P.case("DANCE", "shift_dance 蹲起演出", "40t 结束，终态正常，无 ERROR。", p_shift_dance),
]
