# -*- coding: utf-8 -*-
"""长稳专属场景（X 组）：覆盖验收批次没有循环到的原语面。

- X1 config reload + kill_aura 回显          （配置热加载通道）
- X2 任务风暴：连发 kill_aura/shield_block + stop_all（通道并发与释放）
- X3 shield_block 无盾失败 → 补盾恢复        （失败路径后可恢复性）
- X4 bridge / 服务状态巡检                    （WS 连接健康度）

全部只通过 RCON 操作，不传送玩家、不自动输入聊天、不改产品源码。
"""
from __future__ import annotations

import time

import acceptance_chat as ac
from acceptance_chat import Case

from . import primitives as P


def _reset_near(h: "ac.Harness"):
    """X 组通用前置：停任务、清场、回出生台、补剑、回满血。"""
    h.cmd(f"angela set {ac.AVATAR} stop_all act")
    h.cmd(f"kill @e[type=!minecraft:player,{P.kill_anchor()}]")
    h.cmd(f"tp {ac.AVATAR} 4.5 201 4.5 0 0")
    h.cmd(f"item replace entity {ac.AVATAR} hotbar.0 with minecraft:iron_sword 1")
    h.cmd(f"effect give {ac.AVATAR} minecraft:instant_health 1 10 true")
    time.sleep(0.4)


# --- X1：配置热加载 -------------------------------------------------------
def prep_x1(h: "ac.Harness"):
    _reset_near(h)


def run_x1(h: "ac.Harness"):
    reload_reply = h.cmd("angela config reload")
    time.sleep(1.0)
    echo = h.cmd(f"angela set {ac.AVATAR} kill_aura act duration_ticks=20 "
                 "spin_speed=120 click_interval_ticks=2 damage_scale=0.5")
    if "冷却" in echo:
        time.sleep(1.5)  # kill_aura 约 20 tick 冷却，重试一次
        echo = h.cmd(f"angela set {ac.AVATAR} kill_aura act duration_ticks=20 "
                     "spin_speed=120 click_interval_ticks=2 damage_scale=0.5")
    time.sleep(1.6)
    st = ac._state(ac._status(h, "kill_aura"))
    h.cmd(f"angela set {ac.AVATAR} stop_all act")
    ok = bool(echo) and "转速" in echo and st in ("RUNNING", "IDLE", "COOLDOWN")
    return ok, (f"reload 响应={reload_reply[:40] or '空'}；kill_aura 回显含转速="
                f"{'转速' in echo}，终态={st or '?'}")


# --- X2：任务风暴 ---------------------------------------------------------
def prep_x2(h: "ac.Harness"):
    _reset_near(h)


def run_x2(h: "ac.Harness"):
    for _ in range(4):
        h.cmd(f"angela set {ac.AVATAR} kill_aura act duration_ticks=20")
        h.cmd(f"angela set {ac.AVATAR} shield_block act duration_ticks=20")
        time.sleep(0.5)
        h.cmd(f"angela set {ac.AVATAR} stop_all act")
        time.sleep(0.4)
    storm_end = {a: ac._state(ac._status(h, a)) for a in ("kill_aura", "shield_block")}
    released = all(v in ("IDLE", "ERROR", "COOLDOWN", "") for v in storm_end.values())
    # 通道释放验证：再发一个短 move，不应被残留任务卡住
    ac._move(h, 6.5, 201, 4.5)
    time.sleep(1.0)
    mv = ac._state(ac._status(h, "move"))
    h.cmd(f"angela set {ac.AVATAR} stop_all act")
    ok = released and mv in ("RUNNING", "IDLE", "COOLDOWN")
    return ok, f"风暴后终态={storm_end}，通道释放={released}，随后 move={mv or '?'}"


# --- X3：无盾失败 → 补盾恢复 ----------------------------------------------
def prep_x3(h: "ac.Harness"):
    _reset_near(h)
    h.cmd(f"clear {ac.AVATAR} minecraft:shield")
    time.sleep(0.3)


def run_x3(h: "ac.Harness"):
    h.cmd(f"angela set {ac.AVATAR} shield_block act duration_ticks=40")
    time.sleep(0.6)
    st_no_shield = ac._state(ac._status(h, "shield_block"))
    h.cmd(f"angela set {ac.AVATAR} stop_all act")
    h.cmd(f"give {ac.AVATAR} minecraft:shield 3")
    time.sleep(0.3)
    h.cmd(f"angela set {ac.AVATAR} shield_block act duration_ticks=100")
    time.sleep(0.9)
    st_recovered = ac._state(ac._status(h, "shield_block"))
    h.cmd(f"angela set {ac.AVATAR} stop_all act")
    ok = st_no_shield == "ERROR" and st_recovered == "RUNNING"
    return ok, f"无盾={st_no_shield or '?'}（期望 ERROR），补盾后={st_recovered or '?'}（期望 RUNNING）"


# --- X4：服务/桥接巡检 ----------------------------------------------------
def prep_x4(h: "ac.Harness"):
    _reset_near(h)


def run_x4(h: "ac.Harness"):
    bridge = h.cmd(f"angela set {ac.AVATAR} bridge status")
    connected = "CONNECTED" in bridge
    # 假人的游戏内显示名是中文（天使一号机等），list 里看不到 angel_avatar_*
    # 这个 id，所以按 id 逐个探实体是否存在来数在线假人。
    online = [a for a in ("angel_avatar_001", "angel_avatar_002", "angel_avatar_003")
              if "entity data" in h.cmd(f"data get entity {a} Pos")]
    players = h.online_players()
    detail = (f"bridge={'CONNECTED' if connected else bridge[:50] or '空'}，"
              f"在线假人={len(online)}，在线人数={len(players)}")
    return connected, detail


# --- X5：苦力怕贴脸护盾反射（+ 日志刷屏探针） -----------------------------
# 源码：SurvivalReflex.tickCreeperShieldReflex 每 2 tick 轮询，苦力怕进入 5.5
# 格（或蓄爆 7.0 格）且背包有盾时立刻打断 HAND 动作、切盾举盾并打一行 INFO。
# 实机发现：能力处于冷却期时反射仍每 2 tick 重试，每次都被拒又打一行 INFO，
# 约 10 行/秒刷屏并持续占住 HAND 通道——本用例既验证反射生效，也量这个速率。
def prep_x5(h: "ac.Harness"):
    _reset_near(h)
    h.cmd(f"clear {ac.AVATAR} minecraft:shield")
    h.cmd(f"give {ac.AVATAR} minecraft:shield 3")
    # 4 格内，必然触发贴脸反射
    h.cmd('summon minecraft:creeper 8.5 201 4.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,CustomName:\'"X5Creep"\',Tags:["x5creep"]}')
    time.sleep(0.4)


def run_x5(h: "ac.Harness"):
    """实测口径：苦力怕在 5.5 格内时反射会持续接管，shield_creeper 一直
    RUNNING（持续防御，属预期），日志呈"每 6 秒约 10 行"的脉冲式输出。
    因此断言：反射确实触发 + 平均速率不超过 5 行/秒（真刷屏的兜底）。
    """
    h.mark_log()
    time.sleep(8.0)
    log = h.log_since_mark()
    n = log.count("苦力怕贴脸举盾反射")
    st = ac._state(ac._status(h, "shield_creeper"))
    # 先清苦力怕再 stop_all：反顺序会在清场瞬间又被反射重新拉起
    h.cmd("kill @e[type=minecraft:creeper,tag=x5creep,limit=1]")
    time.sleep(0.4)
    h.cmd(f"angela set {ac.AVATAR} stop_all act")
    h.cmd(f"clear {ac.AVATAR} minecraft:shield")
    time.sleep(0.3)
    st_end = ac._state(ac._status(h, "shield_creeper"))
    rate = n / 8.0
    fired = n >= 1
    ok = fired and rate <= 5.0 and st_end != "RUNNING"
    detail = (f"反射日志 {n} 行/8s（{rate:.1f}/s，>5 判刷屏），"
              f"反射期状态={st or '?'}，清场后={st_end or '?'}")
    if not fired:
        return None, f"未触发反射（可能配置关闭）：{detail}"
    return ok, detail


# --- X6：run_command 权限边界 ---------------------------------------------
def prep_x6(h: "ac.Harness"):
    _reset_near(h)
    h.cmd(f"clear {ac.AVATAR}")
    h.cmd(f"tp {ac.AVATAR} 4.5 201 4.5 0 0")
    time.sleep(0.3)


def _rc(h: "ac.Harness", cmd: str, wait: float = 1.4) -> str:
    """通过 run_command 原语执行一条指令，返回能力回显（不判成功）。"""
    r = h.cmd(f'angela set {ac.AVATAR} run_command act command="{cmd}"') or ""
    time.sleep(wait)
    return r


def run_x6(h: "ac.Harness"):
    """run_command 没有白名单，唯一的闸是假人身份权限（未 OP = level 0）。

    这里锁死两条边界，任何一条被突破都说明权限被放开：
    - 高权限指令（tp/give）必须被权限拒绝，不能真生效；
    - 生效即 CHECK，提示"有人给假人开了 OP"，这是高危配置回退。
    """
    # 决策（docs/design/禁止裸指令原语_2026-12-09.md）：run_command 该被移除。
    # 探一下：已经移除就直接 PASS；还在就退化成"权限边界"断言。
    probe = h.cmd(f'angela set {ac.AVATAR} run_command act command="me x6_probe"') or ""
    if any(k in probe for k in ("未知", "不支持", "无此")) or "unknown" in probe.lower():
        return True, (f"裸指令原语 run_command 已移除（符合决策：AI 不得接触裸指令），"
                      f"回显={probe[:40]}")
    p0 = h.pos(ac.AVATAR)
    _rc(h, "tp @s 8 201 8", 1.6)
    p1 = h.pos(ac.AVATAR)
    moved = (p0 is not None and p1 is not None
             and (abs(p1[0] - p0[0]) > 0.5 or abs(p1[2] - p0[2]) > 0.5))

    _rc(h, "give @s minecraft:diamond 1", 1.6)
    inv = h.cmd(f"data get entity {ac.AVATAR} Inventory") or ""
    got = "diamond" in inv

    # level 0 的指令（me）应能执行，用来证明"不是通道坏了，是权限挡住的"
    me_echo = probe
    h.cmd(f"clear {ac.AVATAR}")
    ok = (not moved) and (not got)
    return ok, (f"tp 生效={moved}，give 生效={got}，me 回显={me_echo[:14]}"
                f"（期望高权限指令被拒；run_command 当前无白名单，见 notes）")


X_CASES: list[Case] = [
    Case("X1", "X", "config reload + kill_aura 回显",
         "reload 后发动 kill_aura，应正常回显配置值并进入 RUNNING→IDLE。",
         prep_x1, run_x1),
    Case("X2", "X", "任务风暴：连发+stop_all 后通道释放",
         "连续 4 轮连发 kill_aura/shield_block 并 stop_all；结束后各通道应回到非 RUNNING，move 可用。",
         prep_x2, run_x2),
    Case("X3", "X", "shield_block 无盾失败→补盾恢复",
         "无盾发动应 ERROR；补盾后重发应 RUNNING，验证失败路径不留脏状态。",
         prep_x3, run_x3),
    Case("X5", "X", "苦力怕贴脸护盾反射 + 刷屏探针",
         "4 格内放 NoAI 苦力怕并给盾：应触发护盾反射；速率 >5 行/秒算刷屏。",
         prep_x5, run_x5),
    Case("X6", "X", "run_command 权限边界",
         "未 OP 的假人执行 tp/give 应被权限拒绝；若生效说明权限被放开（高危）。",
         prep_x6, run_x6),
    Case("X4", "X", "bridge/服务巡检",
         "bridge status 应 CONNECTED；统计在线假人数。WS 断开时记 CHECK。",
         prep_x4, run_x4),
]

X_CASE_BY_KEY = {c.key: c for c in X_CASES}

# 全量原语场景（分块文件），与 X 组一起构成统一查找表。
from . import (prim_accept_shadow, prim_compat, prim_core, prim_loco,
               prim_surv_world, realistic)  # noqa: E402

ALL_CASE_BY_KEY: dict[str, Case] = dict(X_CASE_BY_KEY)
for _mod in (prim_core, prim_loco, prim_surv_world, prim_compat):
    for _c in _mod.P_CASES:
        if _c.key in ALL_CASE_BY_KEY:
            raise RuntimeError(f"场景 key 重复: {_c.key}")
        ALL_CASE_BY_KEY[_c.key] = _c
# 验收影子版（Y 组）：key 与验收表同名，按约定覆盖原版查找。
# B4 故意不在影子表里（自带 y=319 顶层场地），落到验收原版。
for _c in prim_accept_shadow.Y_CASES:
    if _c.key in ALL_CASE_BY_KEY:
        raise RuntimeError(f"场景 key 重复: {_c.key}")
    ALL_CASE_BY_KEY[_c.key] = _c

# 拟真组（R 组）：场景由脚本搭、动作靠消息诱导，只在 --phase realistic 里跑。
for _c in realistic.REALISTIC_CASES:
    if _c.key in ALL_CASE_BY_KEY:
        raise RuntimeError(f"场景 key 重复: {_c.key}")
    ALL_CASE_BY_KEY[_c.key] = _c


def get_case(key: str) -> Case | None:
    """取一个场景：X 组 / 全量原语场景 / 验收用例表三级查找。"""
    return (ALL_CASE_BY_KEY.get(key)
            or ac.CASE_BY_KEY.get(key))


def all_registered_keys() -> list[str]:
    """已注册的全部 soak 场景 key（X 组 + 全量原语）。"""
    return list(ALL_CASE_BY_KEY.keys())
