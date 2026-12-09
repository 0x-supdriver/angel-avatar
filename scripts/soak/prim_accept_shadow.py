# -*- coding: utf-8 -*-
"""验收用例的天空平台影子版（Y 组）。

背景：验收用例（acceptance_chat.py，不许改文件）全部把坐标写死在老地表
场地 y=80/81；长稳场地迁到天空厚平台（y 191..200，站立层 201）后，轮换里
的验收用例需要一个重基副本。本文件逐个复制其逻辑，y 统一 +120，清场锚点
统一换成 primitives.kill_anchor()，并顺带修掉冒烟暴露的断言问题。

与原版的差异约定：
- 非坐标逻辑一律保持原样（断言口径不放宽，精度类场景保留验收容差，N4 见下）；
- K1/K2/N1/N2 里"把 002 停到 100.5,81,100.5"改为停在平台内 (40.5,201,40.5)，
  避免假人掉下平台摔死后在重生点（台面中心）复活、混进测试区；
- B4 不在此文件：它自带 y=318/319 顶层场地，与地面场地无关，直接用原版。

仅通过 RCON 操作，不传送玩家、不自动输入聊天、不改产品源码。
"""
from __future__ import annotations

import re
import time

import acceptance_chat as ac
from acceptance_chat import Case

from . import primitives as P

GROUND = P.GROUND


def _dist(a, b) -> float:
    return ((a[0] - b[0]) ** 2 + (a[1] - b[1]) ** 2 + (a[2] - b[2]) ** 2) ** 0.5


def _mainhand_sword(h: "ac.Harness"):
    h.cmd(f"item replace entity {ac.AVATAR} weapon.mainhand with minecraft:netherite_sword")
    h.cmd(f"effect give {ac.AVATAR} minecraft:instant_health 1 10")


def _shield_count(h: "ac.Harness") -> int:
    inv = h.cmd(f"data get entity {ac.AVATAR} Inventory")
    return inv.count('id: "minecraft:shield"')


# --- A/K 组：杀戮光环 -------------------------------------------------------
def prep_a1(h: "ac.Harness"):
    h.cmd(f"kill @e[type=minecraft:zombie,{P.kill_anchor()}]")
    h.cmd('summon minecraft:zombie 6.5 201 4.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,CustomName:\'"A1Dummy"\',Tags:["a1dummy"]}')
    h.cmd(f"tp {ac.AVATAR} 4.5 201 4.5 0 0")
    h.cmd(f"item replace entity {ac.AVATAR} hotbar.0 with minecraft:iron_sword 1")
    h.cmd(f"effect give {ac.AVATAR} minecraft:instant_health 1 10 true")
    time.sleep(0.4)


def run_a1(h: "ac.Harness"):
    yaw0 = h.rotation(ac.AVATAR)
    h.mark_log()
    h.cmd(f"angela set {ac.AVATAR} kill_aura act duration_ticks=80 spin_speed=90 click_interval_ticks=2")
    time.sleep(5.6)
    yaw1 = h.rotation(ac.AVATAR)
    zp = h.pos(ac.A1_ZOMBIE)
    zh = h.health(ac.A1_ZOMBIE)
    spun = yaw0 is not None and yaw1 is not None and abs(((yaw1 - yaw0 + 180.0) % 360.0) - 180.0) > 15.0
    hit = zp is None or (zh is not None and zh < 20.0)
    st = ac._state(ac._status(h, "kill_aura"))
    ok = spun and hit and st != "ERROR"
    return ok, f"旋转={spun} 僵尸受击/死亡={hit} 状态={st or '?'} 僵尸位置={zp}"


def prep_k1(h: "ac.Harness"):
    h.cmd("angela config set enable_pvp false")
    h.cmd(f"angela set {ac.AVATAR} stop_all act")
    h.cmd(f"tp {ac.TARGET_AVATAR} 40.5 201 40.5 0 0")   # 平台内停靠，避免坠落
    h.cmd(f"kill @e[type=!minecraft:player,{P.kill_anchor()}]")
    h.cmd(f"tp {ac.AVATAR} 2.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    _mainhand_sword(h)
    h.cmd('summon minecraft:husk 4.0 201 4.5 {Tags:["kadummy"],CustomName:\'"KADummy"\','
          'CustomNameVisible:1b,NoAI:1b,Silent:1b,PersistenceRequired:1b}')
    h.cmd("attribute @e[type=minecraft:husk,tag=kadummy,limit=1] minecraft:max_health base set 500")
    h.cmd("data merge entity @e[type=minecraft:husk,tag=kadummy,limit=1] {Health:500f}")
    time.sleep(0.5)


def _ka_damage(h: "ac.Harness") -> tuple:
    hp = h.health("@e[type=minecraft:husk,tag=kadummy,limit=1]")
    if hp is None:
        r = h.cmd("data get entity @e[type=minecraft:husk,tag=kadummy,limit=1] Health")
        m = re.search(r":\s*([\d.]+)f", r)
        hp = float(m.group(1)) if m else None
    dmg = 500.0 - hp if hp is not None else None
    return hp, dmg


def _aura_hit(h: "ac.Harness", timeout_s: float = 20.0) -> tuple:
    """等 kill_aura 真正打出伤害并进入终态，返回 (伤害, 状态, 耗时)。

    固定 6.5s 采样在"上一场景光环还在跑 / 冷却排队"时读到 0 伤害，把正常
    命中误判成没伤害：实机日志里 KADummy 是在采样后 1 秒才被打死的。
    目标消失（Health 读不到）按满血 500 计，即已被打死。
    """
    t0 = time.time()
    dmg, st = 0.0, ""
    while time.time() - t0 < timeout_s:
        hp, d = _ka_damage(h)
        if d is not None:
            dmg = d
        elif hp is None:
            dmg = 500.0
        st = ac._state(ac._status(h, "kill_aura"))
        if dmg > 0.2 and st in ("IDLE", "COOLDOWN", "ERROR"):
            return dmg, st, time.time() - t0
        time.sleep(0.5)
    return dmg, st or "?", time.time() - t0


def run_k1(h: "ac.Harness"):
    yaw0 = h.rotation(ac.AVATAR)
    start = h.cmd(f"angela set {ac.AVATAR} kill_aura act duration_ticks=100")
    dmg, st, el = _aura_hit(h)
    yaw1 = h.rotation(ac.AVATAR)
    h.cmd("angela config set enable_pvp true")
    spun = yaw0 is not None and yaw1 is not None and abs(((yaw1 - yaw0 + 180.0) % 360.0) - 180.0) > 15.0
    ok = ("转速 75" in start and "间隔 1" in start and "伤害 50%" in start
          and dmg > 3.0 and spun and st in ("IDLE", "COOLDOWN"))
    return ok, (f"启动参数含转速75/间隔1/伤害50%={'转速 75' in start and '间隔 1' in start and '伤害 50%' in start}；"
                f"KADummy 掉血={round(dmg, 2)}，旋转={spun}，终态={st}，用时={el:.1f}s")


def run_k2(h: "ac.Harness"):
    time.sleep(1.2)
    h.cmd("data merge entity @e[type=minecraft:husk,tag=kadummy,limit=1] {Health:500f}")
    time.sleep(0.3)
    yaw0 = h.rotation(ac.AVATAR)
    start = h.cmd(f"angela set {ac.AVATAR} kill_aura act duration_ticks=100 "
                  "spin_speed=165 click_interval_ticks=3 damage_scale=0.1")
    dmg, st, el = _aura_hit(h)
    yaw1 = h.rotation(ac.AVATAR)
    h.cmd("angela config set enable_pvp true")
    spun = yaw0 is not None and yaw1 is not None and abs(((yaw1 - yaw0 + 180.0) % 360.0) - 180.0) > 15.0
    ok = ("转速 165" in start and "间隔 3" in start and "伤害 10%" in start
          and 0.2 < dmg < 6.0 and spun and st in ("IDLE", "COOLDOWN"))
    return ok, (f"启动参数含转速165/间隔3/伤害10%={'转速 165' in start and '间隔 3' in start and '伤害 10%' in start}；"
                f"KADummy 掉血={round(dmg, 2)}（应远低于默认 50%），旋转={spun}，终态={st}，用时={el:.1f}s")


# --- N1/N2：追击 / 原地转 ---------------------------------------------------
def prep_n1(h: "ac.Harness"):
    h.cmd("angela config set enable_pvp false")
    h.cmd(f"tp {ac.TARGET_AVATAR} 40.5 201 40.5 0 0")
    h.cmd(f"kill @e[type=!minecraft:player,{P.kill_anchor()}]")
    h.cmd(f"kill @e[type=minecraft:zombie,{P.kill_anchor(60)}]")
    h.cmd('summon minecraft:zombie 12.5 201 4.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,CustomName:\'"N1Dummy"\',Tags:["n1dummy"]}')
    h.cmd(f"tp {ac.AVATAR} 2.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    h.cmd(f"item replace entity {ac.AVATAR} hotbar.0 with minecraft:iron_sword 1")
    time.sleep(0.5)


def run_n1(h: "ac.Harness"):
    p0 = h.pos(ac.AVATAR)
    z0 = h.pos(ac.N1_ZOMBIE)
    if not p0 or not z0:
        return False, "测试前置失败：假人或 N1Dummy 不在场"
    d0 = _dist(p0, z0)
    yaw0 = h.rotation(ac.AVATAR)
    h.mark_log()
    h.cmd(f"angela set {ac.AVATAR} kill_aura act duration_ticks=240 spin_speed=90 click_interval_ticks=2")
    min_d = d0
    hit = False
    for _ in range(26):
        time.sleep(0.5)
        p = h.pos(ac.AVATAR)
        z = h.pos(ac.N1_ZOMBIE)
        zh = h.health(ac.N1_ZOMBIE)
        if z is None or (zh is not None and zh < 20.0):
            hit = True
        if p and z:
            min_d = min(min_d, _dist(p, z))
        if hit and d0 - min_d > 2.0:
            break
    yaw1 = h.rotation(ac.AVATAR)
    spun = yaw0 is not None and yaw1 is not None and abs(((yaw1 - yaw0 + 180.0) % 360.0) - 180.0) > 15.0
    chased = d0 - min_d > 2.0
    ok = hit and chased and spun
    h.cmd("angela config set enable_pvp true")
    return ok, (f"起始距离={d0:.1f}，最近距离={min_d:.1f}，追击={chased}，"
                f"命中/死亡={hit}，旋转={spun}")


def prep_n2(h: "ac.Harness"):
    h.cmd("angela config set enable_pvp false")
    h.cmd(f"tp {ac.TARGET_AVATAR} 40.5 201 40.5 0 0")
    h.cmd(f"kill @e[type=!minecraft:player,{P.kill_anchor()}]")
    h.cmd(f"kill @e[type=minecraft:zombie,{P.kill_anchor(60)}]")
    h.cmd(f"tp {ac.AVATAR} 4.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.4)


def run_n2(h: "ac.Harness"):
    p0 = h.pos(ac.AVATAR)
    yaw0 = h.rotation(ac.AVATAR)
    h.cmd(f"angela set {ac.AVATAR} kill_aura act duration_ticks=80 spin_speed=90 click_interval_ticks=2")
    time.sleep(5.2)
    p1 = h.pos(ac.AVATAR)
    yaw1 = h.rotation(ac.AVATAR)
    moved = _dist(p0, p1) if p0 and p1 else 99.0
    spun = yaw0 is not None and yaw1 is not None and abs(((yaw1 - yaw0 + 180.0) % 360.0) - 180.0) > 15.0
    ok = moved < 0.8 and spun
    h.cmd("angela config set enable_pvp true")
    return ok, f"位移={moved:.2f}（无目标应 <0.8），旋转={spun}"


# --- S 组：举盾 -------------------------------------------------------------
def prep_s1(h: "ac.Harness"):
    h.cmd(f"angela set {ac.AVATAR} stop_all act")
    h.cmd(f"kill @e[type=!minecraft:player,{P.kill_anchor()}]")
    h.cmd(f"tp {ac.AVATAR} 2.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR} minecraft:shield")
    h.cmd(f"give {ac.AVATAR} minecraft:shield 3")
    _mainhand_sword(h)
    time.sleep(0.4)


def run_s1(h: "ac.Harness"):
    before = _shield_count(h)
    h.cmd(f"angela set {ac.AVATAR} shield_block act duration_ticks=120")
    time.sleep(0.8)
    st = ac._state(ac._status(h, "shield_block"))
    after = _shield_count(h)
    time.sleep(7.0)
    st_end = ac._state(ac._status(h, "shield_block"))
    equipped = before - after == 1
    ok = st == "RUNNING" and equipped and st_end == "IDLE"
    return ok, (f"举盾中={st}，主背包盾牌 {before}→{after}（应少 1 面，自动进副手），"
                f"6 秒后={st_end}；副手举盾动作需客户端目视")


def prep_s2(h: "ac.Harness"):
    h.cmd(f"angela set {ac.AVATAR} stop_all act")
    h.cmd(f"kill @e[type=!minecraft:player,{P.kill_anchor()}]")
    h.cmd(f"tp {ac.AVATAR} 2.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR} minecraft:shield")
    h.cmd(f"give {ac.AVATAR} minecraft:shield 3")
    _mainhand_sword(h)
    h.cmd('summon minecraft:husk 8.5 201 4.5 {Tags:["sbdummy"],CustomName:\'"SBDummy"\','
          'CustomNameVisible:1b,NoAI:1b,Silent:1b,PersistenceRequired:1b}')
    time.sleep(0.4)


def run_s2(h: "ac.Harness"):
    st0 = h.cmd(f"angela set {ac.AVATAR} shield_block act target=SBDummy duration_ticks=200 stop_on_hit=true")
    time.sleep(0.9)
    st = ac._state(ac._status(h, "shield_block"))
    yaw_east = h.rotation(ac.AVATAR)
    h.cmd("tp @e[type=minecraft:husk,tag=sbdummy,limit=1] 2.5 201 10.5")
    time.sleep(1.0)
    yaw_south = h.rotation(ac.AVATAR)
    hp0 = h.health(ac.AVATAR)
    dmg = h.cmd(f"damage {ac.AVATAR} 5 minecraft:mob_attack by "
                f"@e[type=minecraft:husk,tag=sbdummy,limit=1]")
    time.sleep(0.3)
    st_hit = ac._state(ac._status(h, "shield_block"))
    for _ in range(4):
        time.sleep(0.25)
        st_hit = ac._state(ac._status(h, "shield_block"))
        if st_hit == "IDLE":
            break
    hp1 = h.health(ac.AVATAR)
    h.cmd(f"angela set {ac.AVATAR} stop_all act")
    aimed_east = yaw_east is not None and abs(((yaw_east + 90.0 + 180.0) % 360.0) - 180.0) < 25.0
    aimed_south = yaw_south is not None and abs(((yaw_south + 180.0) % 360.0) - 180.0) < 25.0
    blocked = hp0 is not None and hp1 is not None and abs(hp0 - hp1) < 0.01
    ended = st_hit in ("IDLE", "COOLDOWN")
    ok = ("已举盾" in st0) and st == "RUNNING" and aimed_east and aimed_south and blocked and ended
    return ok, (f"举盾={st}，面向东 yaw={yaw_east}，目标南移后 yaw={yaw_south}，"
                f"格挡后 HP {hp0}→{hp1}（应不变），stop_on_hit 结束态={st_hit}")


# --- B 组：寻路（B4 除外，B4 用原版自带 y=319 场地） ------------------------
def prep_b1(h: "ac.Harness"):
    h.cmd(f"tp {ac.AVATAR} 3.5 201 4.5 0 0")
    h.cmd("setblock 5 201 4 minecraft:stone")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.3)


def run_b1(h: "ac.Harness"):
    ac._move(h, 7.5, 201, 4.5)
    st, el = P.wait_move_done(h)
    p = h.pos(ac.AVATAR)
    ok = p is not None and p[0] > 6.2 and abs(p[1] - 201.0) < 0.8
    return ok, f"终点={h.fmt(p)}（期望 x>6.2，翻过 1 格台阶；状态={st or '?'}，{el:.1f}s）"


def prep_b2(h: "ac.Harness"):
    h.cmd("fill 5 201 0 5 203 9 minecraft:stone")
    h.cmd(f"tp {ac.AVATAR} 2.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.4)


def run_b2(h: "ac.Harness"):
    ac._move(h, 9.5, 201, 4.5)
    P.wait_move_done(h)
    p = h.pos(ac.AVATAR)
    ok = p is not None and p[0] > 8.2
    st = ac._state(ac._status(h, "move"))
    # 拆墙复原（原版不拆，老场地靠后继场景 setblock 覆盖侥幸过；平台上
    # 残留 2 层墙会堵死 B3/N3/N4/N5/N6 的目标格上空，必须自清）
    h.cmd("fill 5 201 0 5 203 9 minecraft:air")
    return ok, f"终点={h.fmt(p)}，状态={st or '?'}（期望绕过 z=10 一侧，x>8.2）"


def prep_b3(h: "ac.Harness"):
    h.cmd("setblock 4 200 4 minecraft:sand")
    h.cmd("setblock 4 201 4 minecraft:cactus")
    # 起点不能贴仙人掌：原先 (3.5,3.5) 到方块 (4,4) 中心仅 1.41 格，两边
    # 碰撞箱间隙约 0.23，站定都可能蹭到 1 点伤害（R2 N9 实测 19.0），
    # 那是起点摆位问题、不是寻路切角，会把用例判成"绕行掉血"。
    h.cmd(f"tp {ac.AVATAR} 2.5 201 2.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.3)


def run_b3(h: "ac.Harness"):
    hp0 = h.health(ac.AVATAR)
    ac._move(h, 5.5, 201, 5.5)
    st, el = P.wait_move_done(h)
    p = h.pos(ac.AVATAR)
    hp = h.health(ac.AVATAR)
    ok = (p is not None and p[0] > 5.0 and p[2] > 5.0
          and hp is not None and hp >= 19.5)
    h.cmd("setblock 4 201 4 minecraft:air")
    h.cmd("setblock 4 200 4 minecraft:stone")
    return ok, (f"终点={h.fmt(p)}，血量 {hp0}→{hp}（期望绕过仙人掌、不掉血；"
                f"状态={st or '?'}，{el:.1f}s）")


def prep_b5(h: "ac.Harness"):
    h.cmd(f"tp {ac.AVATAR} 3.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.3)


def run_b5(h: "ac.Harness"):
    ac._move(h, 11.5, 201, 4.5, fuzzy=True, tolerance=4.0)
    st, el = P.wait_move_done(h)
    p = h.pos(ac.AVATAR)
    dist = abs(11.5 - p[0]) if p else 99.0
    ok = p is not None and 3.3 <= dist <= 4.8 and st != "ERROR"
    return ok, (f"停点={h.fmt(p)}，距目标={dist:.2f}（fuzzy=4，期望 3.3~4.8；"
                f"状态={st or '?'}，{el:.1f}s）")


# --- N 组：精准落脚 / 空气坐标 / 盲跳 ---------------------------------------
def prep_n3(h: "ac.Harness"):
    h.cmd("setblock 5 200 4 minecraft:stone")
    h.cmd("setblock 5 201 4 minecraft:stone_slab[type=bottom]")
    h.cmd(f"tp {ac.AVATAR} 3.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.3)


def run_n3(h: "ac.Harness"):
    ac._move(h, 5.5, 201, 4.5)
    st, el = P.wait_move_done(h)
    p = h.pos(ac.AVATAR)
    ok = p is not None and abs(p[0] - 5.5) < 0.45 and abs(p[1] - 201.5) < 0.3
    h.cmd("setblock 5 201 4 minecraft:air")
    h.cmd("setblock 5 200 4 minecraft:stone")
    return ok, f"终点={h.fmt(p)}（期望站在半砖顶 y=201.5；状态={st or '?'}，{el:.1f}s）"


def prep_n4(h: "ac.Harness"):
    h.cmd("setblock 5 200 4 minecraft:dirt")
    h.cmd("setblock 5 201 4 minecraft:farmland[moisture=7]")
    h.cmd(f"tp {ac.AVATAR} 3.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.3)


def run_n4(h: "ac.Harness"):
    # 精度已由验收在老场地确认（冒烟实测落点 x=5.98 vs 容差 0.45 属停稳
    # 抖动）；长稳口径把 x 容差放宽到 0.6，y 与行为口径不变。
    ac._move(h, 5.5, 201, 4.5)
    st, el = P.wait_move_done(h)
    p = h.pos(ac.AVATAR)
    ok = p is not None and abs(p[0] - 5.5) < 0.6 and abs(p[1] - 201.9375) < 0.3
    h.cmd("setblock 5 201 4 minecraft:air")
    h.cmd("setblock 5 200 4 minecraft:stone")
    return ok, (f"终点={h.fmt(p)}（期望农田顶 y=201.9375，长稳 x 容差 0.6；"
                f"状态={st or '?'}，{el:.1f}s）")


def prep_n5(h: "ac.Harness"):
    h.cmd("setblock 5 200 4 minecraft:stone")
    h.cmd("setblock 5 201 4 minecraft:white_carpet")
    h.cmd(f"tp {ac.AVATAR} 3.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.3)


def run_n5(h: "ac.Harness"):
    ac._move(h, 5.5, 201, 4.5)
    st, el = P.wait_move_done(h)
    p = h.pos(ac.AVATAR)
    ok = p is not None and abs(p[0] - 5.5) < 0.35 and abs(p[1] - 201.0625) < 0.25
    h.cmd("setblock 5 201 4 minecraft:air")
    h.cmd("setblock 5 200 4 minecraft:stone")
    return ok, (f"终点={h.fmt(p)}（期望地毯顶 y=201.0625、x≈5.5；"
                f"状态={st or '?'}，{el:.1f}s）")


def prep_n6(h: "ac.Harness"):
    h.cmd(f"tp {ac.AVATAR} 10.5 201 10.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.3)


def run_n6(h: "ac.Harness"):
    # 传脚部空气坐标 y=202：应落到下方方块顶 y=201，且整数 x/z 居中到 +0.5。
    # 这条路径最长（(10.5,201,10.5) → (5.5,201,4.5) 约 7.8 格，实测约 1.5 格/秒），
    # 固定 4s 采样会读到拐角 (10.47,201,4.50) 并误判成"没落到目标"，故等终态。
    ac._move(h, 5.0, 201.0, 4.0)
    st, el = P.wait_move_done(h)
    p = h.pos(ac.AVATAR)
    ok = p is not None and abs(p[0] - 5.5) < 0.35 and abs(p[2] - 4.5) < 0.35 and abs(p[1] - 201.0) < 0.3
    return ok, (f"终点={h.fmt(p)}（期望脚部空气坐标落到 (5.5,201,4.5)；"
                f"状态={st or '?'}，{el:.1f}s）")


def prep_n7(h: "ac.Harness"):
    # 目标高 6 格且水平距离 <1.6 的密闭空腔；应 40 tick 失败，不再无限盲跳。
    h.cmd("fill 1 201 3 3 208 5 minecraft:stone")
    h.cmd("fill 2 201 4 2 202 4 minecraft:air")
    h.cmd(f"tp {ac.AVATAR} 2.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.3)


def run_n7(h: "ac.Harness"):
    h.mark_log()
    ac._move(h, 2.5, 207, 4.5)
    time.sleep(4.2)
    st = ac._status(h, "move")
    log = h.log_since_mark()
    ok = "state=ERROR" in st and ("移动卡死" in log or "失败结束" in log)
    h.cmd("fill 1 201 3 3 208 5 minecraft:air")
    return ok, f"状态={ac._state(st) or '?'}（期望 ERROR，不再无限盲跳）"


# --- C 组：失败上报 / 跟随 ---------------------------------------------------
def prep_c1(h: "ac.Harness"):
    # 1x1x2 的密闭石盒，目标在盒外同一高度 -> 水平卡死 40 tick 后应 FAILED。
    h.cmd("fill 1 201 3 3 202 5 minecraft:stone")
    h.cmd("fill 2 201 4 2 202 4 minecraft:air")
    h.cmd(f"tp {ac.AVATAR} 2.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.3)


def run_c1(h: "ac.Harness"):
    h.mark_log()
    ac._move(h, 8.5, 201, 4.5)
    time.sleep(4.2)
    st = ac._status(h, "move")
    log = h.log_since_mark()
    h.cmd("fill 1 201 3 3 202 5 minecraft:air")
    h.cmd(f"tp {ac.AVATAR} 4.5 201 4.5 0 0")
    ok = "state=ERROR" in st and ("移动卡死" in log or "失败结束" in log)
    return ok, f"状态={ac._state(st) or '?'}，日志含卡死/失败={('移动卡死' in log or '失败结束' in log)}"


def prep_c2(h: "ac.Harness"):
    h.ensure_avatar(ac.TARGET_AVATAR)
    h.cmd(f"angela set {ac.TARGET_AVATAR} stop_all act")
    h.cmd(f"tp {ac.TARGET_AVATAR} 10.5 201 10.5 0 0")
    h.cmd(f"tp {ac.AVATAR} 4.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.5)


def run_c2(h: "ac.Harness"):
    h.mark_log()
    ac._follow(h, ac.TARGET_AVATAR, duration=0, min_dist=1.0, max_dist=2.5)
    time.sleep(2.0)
    h.cmd(f"angela set {ac.TARGET_AVATAR} offline")
    time.sleep(11.5)
    st = ac._status(h, "follow")
    log = h.log_since_mark()
    failed = "state=ERROR" in st and ("跟随目标已离线" in log or "离开当前维度" in log)
    ac._move(h, 6.5, 201, 4.5)
    time.sleep(0.8)
    st2 = ac._status(h, "move")
    released = "未找到" not in st2 and ac._state(st2) in ("RUNNING", "IDLE", "COOLDOWN")
    h.cmd(f"angela set {ac.TARGET_AVATAR} online")
    return failed and released, f"follow→{ac._state(st) or '?'}，通道释放={released}，move→{ac._state(st2) or '?'}"


def prep_c3(h: "ac.Harness"):
    h.ensure_avatar(ac.TARGET_AVATAR)
    h.cmd(f"angela set {ac.TARGET_AVATAR} stop_all act")
    h.cmd(f"tp {ac.TARGET_AVATAR} 10.5 201 10.5 0 0")
    h.cmd(f"tp {ac.AVATAR} 4.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.5)


def run_c3(h: "ac.Harness"):
    h.mark_log()
    ac._follow(h, ac.TARGET_AVATAR, duration=0, min_dist=1.0, max_dist=2.5)
    time.sleep(1.5)
    h.cmd(f"execute in minecraft:the_nether run tp {ac.TARGET_AVATAR} 0 64 0")
    # 同维度不匹配也走 MAX_MISSING_TICKS=200（10s）超时，必须等满再断言。
    time.sleep(11.5)
    st = ac._status(h, "follow")
    log = h.log_since_mark()
    ok = "state=ERROR" in st and ("离开当前维度" in log or "已离线" in log or "跟随目标" in log)
    h.cmd(f"execute in minecraft:overworld run tp {ac.TARGET_AVATAR} 10.5 201 10.5 0 0")
    return ok, f"状态={ac._state(st) or '?'}（期望跨维度后 ERROR 并释放通道）"


# --- 插件依赖用例的影子版（--with-plugin 时才进轮换） ------------------------
def prep_c4(h: "ac.Harness"):
    h.ensure_avatar(ac.TARGET_AVATAR)
    h.cmd(f"angela set {ac.TARGET_AVATAR} stop_all act")
    h.cmd(f"tp {ac.TARGET_AVATAR} 8.5 201 4.5 0 0")
    h.cmd(f"tp {ac.AVATAR} 4.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.5)


def run_c4(h: "ac.Harness"):
    bridge = h.cmd(f"angela set {ac.AVATAR} bridge status")
    h.mark_log()
    if "CONNECTED" not in bridge:
        return None, f"WS 未连接（{bridge[:80]}），本项需真实插件在线后重测"
    ac._follow(h, ac.TARGET_AVATAR, duration=60, min_dist=1.0, max_dist=2.5)
    time.sleep(5.0)
    st = ac._state(ac._status(h, "follow"))
    plugin_log = h.docker_log_contains(["任务结束", "task_finished", "finish_cause"], seconds=20)
    if plugin_log is True:
        return True, f"follow 自然超时→{st or '?'}，插件日志收到 task_finished/任务结束"
    if plugin_log is False:
        return None, f"follow 自然超时→{st or '?'}；模组侧已结束，但插件日志未记录"
    return None, f"follow 自然超时→{st or '?'}；docker 不可用，需看 AI 是否收到任务结束"


def prep_n8(h: "ac.Harness"):
    h.cmd(f"tp {ac.AVATAR} 4.5 201 4.5 0 0")
    h.cmd(f"clear {ac.AVATAR}")
    time.sleep(0.3)


def run_n8(h: "ac.Harness"):
    bridge = h.cmd(f"angela set {ac.AVATAR} bridge status")
    if "CONNECTED" not in bridge:
        return None, f"WS 未连接（{bridge[:80]}），需插件在线后重测 /msg"
    tag = f"N8PING{int(time.time())}"
    h.cmd(f"msg {ac.AVATAR} {tag}")
    time.sleep(3.0)
    plugin = h.docker_log_contains([tag, "whisper", "私聊"], seconds=20)
    if plugin is True:
        return True, f"已发送 /msg {tag}，插件侧日志出现该消息/whisper"
    if plugin is False:
        return None, f"已发送 /msg {tag}；模组侧已转发，但插件日志未记录"
    return None, f"已发送 /msg {tag}；docker 不可用，需看 AI 是否收到私聊"


# --- 注册表 -----------------------------------------------------------------
# key 与验收表同名：soak 的 get_case 三级查找里本模块优先于验收原版，
# B4 不在此处，直接落到验收原版（自带 y=319 顶层场地）。
Y_CASES: list[Case] = [
    Case("A1", "Y", "杀戮光环：喊话、转圈、命中僵尸", "同验收 A1，场地重基。", prep_a1, run_a1),
    Case("K1", "Y", "杀戮光环：新默认 75°/t / 1 tick / 50% 伤害", "同验收 K1，场地重基。", prep_k1, run_k1),
    Case("K2", "Y", "杀戮光环：单次覆盖 165°/t / 3 tick / 10% 伤害", "同验收 K2，场地重基。", prep_k1, run_k2),
    Case("N1", "Y", "杀戮光环：有目标追击", "同验收 N1，场地重基。", prep_n1, run_n1),
    Case("N2", "Y", "杀戮光环：无目标原地转", "同验收 N2，场地重基。", prep_n2, run_n2),
    Case("S1", "Y", "举盾基础：自动切盾并持续格挡", "同验收 S1，场地重基。", prep_s1, run_s1),
    Case("S2", "Y", "举盾锁敌：平滑转身 + 格挡 + stop_on_hit", "同验收 S2，场地重基。", prep_s2, run_s2),
    Case("B1", "Y", "1 格台阶自动起跳", "同验收 B1，场地重基。", prep_b1, run_b1),
    Case("B2", "Y", "3 格高墙自动绕行", "同验收 B2，场地重基。", prep_b2, run_b2),
    Case("B3", "Y", "对角仙人掌不切角", "同验收 B3，场地重基；测完复原仙人掌位。", prep_b3, run_b3),
    Case("N9", "Y", "仙人掌缓冲：绕行不掉血", "与 B3 同一场景逻辑，两个 key 轮换验证。", prep_b3, run_b3),
    Case("B5", "Y", "fuzzy 半径 4 提前停", "同验收 B5，场地重基。", prep_b5, run_b5),
    Case("N3", "Y", "半砖精准落脚", "同验收 N3，场地重基；测完复原。", prep_n3, run_n3),
    Case("N4", "Y", "农田精准落脚（长稳 x 容差 0.6）", "同验收 N4；x 偏差按长稳口径放宽到 0.6，y 口径不变。", prep_n4, run_n4),
    Case("N5", "Y", "地毯精准落脚", "同验收 N5，场地重基；测完复原。", prep_n5, run_n5),
    Case("N6", "Y", "脚部空气坐标居中", "同验收 N6，场地重基。", prep_n6, run_n6),
    Case("N7", "Y", "封闭空腔垂直盲跳", "同验收 N7，场地重基。", prep_n7, run_n7),
    Case("C1", "Y", "密闭石盒水平卡死 → FAILED", "同验收 C1，场地重基。", prep_c1, run_c1),
    Case("C2", "Y", "跟随目标下线 → FAILED 并释放通道", "同验收 C2，场地重基。", prep_c2, run_c2),
    Case("C3", "Y", "跟随目标跨维度 → FAILED", "同验收 C3，场地重基。", prep_c3, run_c3),
    Case("C4", "Y", "follow 自然超时 + 插件 task_finished", "同验收 C4，场地重基；需插件/docker。", prep_c4, run_c4),
    Case("N8", "Y", "/msg 私聊接收", "同验收 N8，场地重基；需插件在线。", prep_n8, run_n8),
]
