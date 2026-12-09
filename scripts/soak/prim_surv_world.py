# -*- coding: utf-8 -*-
"""全量原语场景 · 第三块：生存 / 世界 / 背包（P34–P49）。

签名来源：SurvivalCapabilities / WorldCapabilities / InventoryCapabilities /
CraftingEngine（源码只读分析）。
要点：
- 挖/放/合成场景自带场地准备与复原，掉落物测完统一清理；
- HAND 通道冷却 5~20t，连续场景由 runner 间隔兜底；
- eat 受饱食度影响：金苹果（alwaysEat）做确定性路径，普通食物做尽力路径。
"""
from __future__ import annotations

import time

import acceptance_chat as ac

from . import primitives as P

A = (4.5, 201.0, 4.5)          # 基准站位
CHEST = (2, 201, 8)            # 容器/工作站公共点位（离基准 ~3.6 格，触及内）
FLOOR = 200                    # 地面方块层


def _base(h: "ac.Harness"):
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    h.cmd(f"kill @e[type=!minecraft:player,{P.kill_anchor()}]")
    h.cmd(f"kill @e[type=item,{P.kill_anchor()}]")
    P.tp_avatar(h, A[0], A[1], A[2])
    P.clear_inventory(h)
    P.heal(h)
    time.sleep(0.3)


def _clear_drops(h: "ac.Harness"):
    h.cmd(f"kill @e[type=item,{P.kill_anchor()}]")


# --- 生存：地形自保 --------------------------------------------------------
def p_bury_shelter(h: "ac.Harness"):
    """实机实测：从站立层向下挖 3 格（脚落到 GROUND-3），并在原地面层
    (GROUND-1) 放一块圆石封顶。断言这两点，而不是只看"没报 ERROR"。"""
    _base(h)
    P.give(h, "minecraft:iron_pickaxe", 1, 0)
    P.give(h, "minecraft:cobblestone", 8, 1)
    echo = P.fire(h, "bury_shelter")
    st = P.poll_state(h, "bury_shelter", 16.0)
    time.sleep(0.5)
    p = h.pos(P.AVATAR)
    cx, cz = int(A[0]), int(A[2])
    capped = not P.block_is(h, cx, P.FLOOR, cz, "minecraft:air")   # 封顶格已被填
    dug = p is not None and p[1] <= P.GROUND - 2.0                  # 已下到坑里
    # 复原：先把假人拉出坑（否则填坑时被埋），再填坑、清站位
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    P.tp_avatar(h, A[0], A[1], A[2])
    h.cmd(f"fill {cx} {P.GROUND - 3} {cz} {cx} {P.FLOOR} {cz} minecraft:stone")
    h.cmd(f"setblock {cx} {P.GROUND} {cz} minecraft:air")
    h.cmd(f"setblock {cx} {P.GROUND + 1} {cz} minecraft:air")
    _clear_drops(h)
    P.heal(h)
    ok = echo and st in ("IDLE", "COOLDOWN", "") and "ERROR" not in echo and dug and capped
    return ok, (f"回显={echo[:36]}，终态={st}，下挖到位={dug}（落点 y={p and p[1]}），"
                f"封顶={capped}（场地已复原）")


def p_bury_bad(h: "ac.Harness"):
    """bury_shelter 失败路径：背包无实心方块。"""
    _base(h)
    echo = P.fire(h, "bury_shelter")
    time.sleep(0.5)
    st = ac._state(ac._status(h, "bury_shelter"))
    ok = st == "ERROR" and "实心方块" in echo
    return ok, f"回显={echo[:50]}，状态={st}（期望 ERROR）"


def p_pillar_up(h: "ac.Harness"):
    _base(h)
    P.give(h, "minecraft:iron_pickaxe", 1, 0)
    P.give(h, "minecraft:cobblestone", 8, 1)
    echo = P.fire(h, "pillar_up", "height=2")
    st = P.poll_state(h, "pillar_up", 12.0)
    p = h.pos(P.AVATAR)
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    cx, cz = int(A[0]), int(A[2])
    # 关键：先把假人挪回站位，再拆柱子。反序会把站立层(201)/头部(202)一起
    # 填成石头，假人被封在方块里持续窒息（平台化后实机踩到）。
    P.tp_avatar(h, A[0], A[1], A[2])
    h.cmd(f"fill {cx} {P.GROUND} {cz} {cx} {P.GROUND + 2} {cz} minecraft:air")
    h.cmd(f"setblock {cx} {P.FLOOR} {cz} minecraft:stone")
    P.heal(h)
    rose = p is not None and p[1] >= P.GROUND + 1.5
    ok = echo and st != "ERROR" and rose
    return ok, f"回显={echo[:40]}，终态={st}，升高到 y={p and p[1]:.1f}（期望 ≥{P.GROUND + 1.5}）"


def p_seal_entrance(h: "ac.Harness"):
    # 造一面带 1x2 缺口的墙，seal_entrance 应封堵缺口
    _base(h)
    h.cmd("fill 6 201 3 6 202 5 minecraft:stone")
    h.cmd("setblock 6 201 4 minecraft:air")
    h.cmd("setblock 6 202 4 minecraft:air")
    P.give(h, "minecraft:iron_pickaxe", 1, 0)
    P.give(h, "minecraft:cobblestone", 8, 1)
    echo = P.fire(h, "seal_entrance", "max_range=4")
    st = P.poll_state(h, "seal_entrance", 10.0)
    blocked = not P.block_is(h, 6, 201, 4, "minecraft:air")
    h.cmd("fill 6 201 3 6 202 5 minecraft:air")
    _clear_drops(h)
    P.tp_avatar(h, A[0], A[1], A[2])
    ok = echo and st != "ERROR" and blocked
    return ok, f"回显={echo[:40]}，终态={st}，缺口被封={blocked}"


def p_seal_bad(h: "ac.Harness"):
    """seal_entrance 失败路径：附近无窄口。"""
    _base(h)
    P.give(h, "minecraft:cobblestone", 8, 1)
    echo = P.fire(h, "seal_entrance", "max_range=3")
    time.sleep(0.5)
    st = ac._state(ac._status(h, "seal_entrance"))
    ok = st == "ERROR" and "未发现" in echo
    return ok, f"回显={echo[:50]}，状态={st}（期望 ERROR）"


def p_shield_creeper(h: "ac.Harness"):
    _base(h)
    # 用 give 而非 item replace：模组的"身上有没有盾"检测扫背包，
    # item replace 塞进指定槽位可能不被检测到（冒烟实测）。
    P.give(h, "minecraft:shield", 2)
    # 苦力怕放到 7.0 格外：模组自带"苦力怕贴脸举盾反射"在 5.5 格内每 2t
    # 抢 HAND 通道（会打断/排队本场景的显式任务），放到反射半径外才测得准。
    # 7.0 仍在 shield_creeper 的 radius=8 有效范围内。
    h.cmd('summon minecraft:creeper 11.5 201 4.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,CustomName:\'"PCreep"\',Tags:["pcreep"],powered:0b}')
    time.sleep(0.3)
    # 先等 HAND 通道空下来，否则会收到"通道忙碌已入队"，任务体被推迟
    P.wait_idle(h, "shield_creeper", 10.0)
    echo = P.fire(h, "shield_creeper", "radius=8 max_ticks=100")
    # max_ticks=100（5s）应自然收盾；实测通道空闲时 5s 就到 COOLDOWN。
    # 仍给 25s 余量以覆盖排队情况，但要求终态必须是 IDLE/COOLDOWN。
    st = P.poll_state(h, "shield_creeper", 25.0)
    h.cmd("kill @e[type=minecraft:creeper,tag=pcreep,limit=1]")
    finished = st in ("IDLE", "COOLDOWN")
    # 冷却拒绝时状态也会是 COOLDOWN，必须同时确认回显是"受理"
    ok = P.accepted(echo) and st != "ERROR" and finished
    return ok, (f"回显={echo[:36]}，终态={st}，按 max_ticks 正常收盾={finished}")


# --- 世界：挖 / 放 / 钓 / 存 / 熔 / 合 -------------------------------------
def p_mine(h: "ac.Harness"):
    _base(h)
    P.give(h, "minecraft:iron_pickaxe", 1, 0)
    tx, ty, tz = 6, FLOOR, 4
    echo = P.fire(h, "mine", f"x={tx} y={ty} z={tz}")
    st = P.poll_state(h, "mine", 8.0)
    mined = P.block_is(h, tx, ty, tz, "minecraft:air")
    h.cmd(f"setblock {tx} {ty} {tz} minecraft:stone")
    _clear_drops(h)
    ok = echo and st != "ERROR" and mined
    return ok, f"回显={echo[:40]}，终态={st}，方块已挖={mined}"


def p_place(h: "ac.Harness"):
    _base(h)
    P.give(h, "minecraft:cobblestone", 4, 0)
    tx, ty, tz = 6, P.GROUND, 4
    echo = P.fire(h, "place", f"x={tx} y={ty} z={tz}")
    st = P.poll_state(h, "place", 8.0)
    placed = P.block_is(h, tx, ty, tz, "minecraft:cobblestone")
    h.cmd(f"setblock {tx} {ty} {tz} minecraft:air")
    _clear_drops(h)
    ok = echo and st != "ERROR" and placed
    return ok, f"回显={echo[:40]}，终态={st}，已放置={placed}"


def p_place_bad(h: "ac.Harness"):
    """place 失败路径：目标格已被占用。"""
    _base(h)
    P.give(h, "minecraft:cobblestone", 4, 0)
    echo = P.fire(h, "place", "x=6 y=200 z=4")   # 地面石头本身
    time.sleep(0.6)
    st = ac._state(ac._status(h, "place"))
    ok = st == "ERROR" and ("已有" in echo or "非可替换" in echo)
    return ok, f"回显={echo[:50]}，状态={st}（期望 ERROR）"


def p_fish(h: "ac.Harness"):
    _base(h)
    h.cmd("fill 8 200 12 10 200 14 minecraft:water")
    P.give(h, "minecraft:fishing_rod", 1, 0)
    echo = P.fire(h, "fish", "max_duration_ticks=200")
    st = P.poll_state(h, "fish", 14.0)
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    # 鱼塘复原成水（不是石头），下一轮/下一场景直接可用
    h.cmd("fill 8 200 12 10 200 14 minecraft:water")
    P.tp_avatar(h, A[0], A[1], A[2])
    ok = echo and st in ("IDLE", "COOLDOWN", "") and "未找到钓鱼竿" not in echo
    return ok, f"回显={echo[:40]}，终态={st}（咬钩或 200t 超时收杆均可）"


def p_store_items(h: "ac.Harness"):
    _base(h)
    h.cmd(f"setblock {CHEST[0]} {CHEST[1]} {CHEST[2]} minecraft:chest[facing=east]")
    P.give(h, "minecraft:dirt", 32, 0)
    echo = P.fire(h, "store_items",
                  f"x={CHEST[0]} y={CHEST[1]} z={CHEST[2]} item=dirt count=16")
    st = P.poll_state(h, "store_items", 5.0)
    chest = h.cmd(f"data get block {CHEST[0]} {CHEST[1]} {CHEST[2]} Items")
    stored = "dirt" in chest
    h.cmd(f"setblock {CHEST[0]} {CHEST[1]} {CHEST[2]} minecraft:air")
    _clear_drops(h)
    ok = echo and st != "ERROR" and stored
    return ok, f"回显={echo[:44]}，终态={st}，箱子内有 dirt={stored}"


def p_store_bad(h: "ac.Harness"):
    """store_items 失败路径：目标不是容器。"""
    _base(h)
    P.give(h, "minecraft:dirt", 8, 0)
    echo = P.fire(h, "store_items", f"x={CHEST[0]} y={CHEST[1]} z={CHEST[2]} item=dirt")
    time.sleep(0.6)
    st = ac._state(ac._status(h, "store_items"))
    ok = st == "ERROR" and ("不是" in echo or "箱子" in echo)
    return ok, f"回显={echo[:50]}，状态={st}（期望 ERROR）"


def p_use_furnace(h: "ac.Harness"):
    _base(h)
    fx, fy, fz = CHEST
    h.cmd(f"setblock {fx} {fy} {fz} minecraft:furnace[facing=east]")
    P.give(h, "minecraft:raw_iron", 8, 0)
    P.give(h, "minecraft:coal", 4, 1)
    r1 = P.fire(h, "use_furnace", f"x={fx} y={fy} z={fz} action=put_input item=raw_iron count=4")
    time.sleep(0.6)
    r2 = P.fire(h, "use_furnace", f"x={fx} y={fy} z={fz} action=put_fuel item=coal count=2")
    time.sleep(0.6)
    r3 = P.fire(h, "use_furnace", f"x={fx} y={fy} z={fz} action=inspect")
    time.sleep(0.6)
    ok = ("已往" in r1 or "原料槽" in r1) and ("燃料" in r2) and ("进度" in r3 or "燃烧" in r3)
    h.cmd(f"setblock {fx} {fy} {fz} minecraft:air")
    _clear_drops(h)
    return ok, f"put_input={r1[:30]}，put_fuel={r2[:24]}，inspect={r3[:40]}"


def p_craft(h: "ac.Harness"):
    _base(h)
    fx, fy, fz = CHEST
    h.cmd(f"setblock {fx} {fy} {fz} minecraft:crafting_table")
    # 实机调试：模组配方 = #wooden_tool_materials x3 + stick x2，
    # 只给木板会报"缺少材料 [minecraft:stick x2]"
    P.give(h, "minecraft:oak_planks", 12, 0)
    P.give(h, "minecraft:stick", 2, 1)
    echo = P.fire(h, "craft", "item=wooden_pickaxe station=crafting_table count=1")
    st = P.poll_state(h, "craft", 10.0)
    inv = h.cmd(f"data get entity {P.AVATAR} Inventory")
    crafted = "wooden_pickaxe" in inv
    h.cmd(f"setblock {fx} {fy} {fz} minecraft:air")
    _clear_drops(h)
    ok = echo and st != "ERROR" and crafted
    return ok, f"回显={echo[:44]}，终态={st}，背包有产物={crafted}"


def p_craft_bad(h: "ac.Harness"):
    """craft 失败路径：无此配方。"""
    _base(h)
    echo = P.fire(h, "craft", "item=nonexistent_block_xyz")
    time.sleep(0.6)
    st = ac._state(ac._status(h, "craft"))
    ok = st == "ERROR" and "配方" in echo
    return ok, f"回显={echo[:50]}，状态={st}（期望 ERROR）"


# --- 背包 ------------------------------------------------------------------
def p_select_slot(h: "ac.Harness"):
    _base(h)
    P.give(h, "minecraft:stick", 3, 5)
    echo = P.fire(h, "select_slot", "slot=5")
    st = P.poll_state(h, "select_slot", 6.0)
    inv = h.cmd(f"data get entity {P.AVATAR} Inventory")
    sel = h.cmd(f"data get entity {P.AVATAR} SelectedItem")
    in_hand = "stick" in sel
    ok = echo and st != "ERROR" and in_hand
    return ok, f"回显={echo[:40]}，终态={st}，槽位切换={in_hand}"


def p_equip_armor(h: "ac.Harness"):
    _base(h)
    P.give(h, "minecraft:iron_helmet", 1, 1)
    P.give(h, "minecraft:iron_chestplate", 1, 2)
    echo = P.fire(h, "equip", "mode=armor")
    st = P.poll_state(h, "equip", 10.0)
    time.sleep(0.8)
    # 实机调试：假人是 ServerPlayer，ArmorItems NBT 恒为空，盔甲要看
    # equipment 槽（head/chest）；穿后背包会清空属正常
    eq = h.cmd(f"data get entity {P.AVATAR} equipment")
    worn = "iron_helmet" in eq and "iron_chestplate" in eq
    ok = echo and st != "ERROR" and worn
    return ok, f"回显={echo[:40]}，终态={st}，护甲穿上={worn}"


def p_equip_offhand(h: "ac.Harness"):
    _base(h)
    P.give(h, "minecraft:torch", 4, 3)
    echo = P.fire(h, "equip", "mode=offhand slot=3")
    time.sleep(0.8)
    off = h.cmd(f"data get entity {P.AVATAR} equipment.offhand")
    ok = echo and ("torch" in off or "已将槽位" in echo)
    return ok, f"回显={echo[:40]}，副手={off.strip()[-40:] if 'entity data' in off else '空'}"


def p_drop_item(h: "ac.Harness"):
    _base(h)
    P.give(h, "minecraft:dirt", 8, 0)
    echo = P.fire(h, "drop_item", "item=dirt")
    st = P.poll_state(h, "drop_item", 5.0)
    drops = h.cmd("data get entity @e[type=item,nbt={Item:{id:\"minecraft:dirt\"}},limit=1] Item")
    found = "dirt" in drops
    _clear_drops(h)
    ok = echo and st != "ERROR" and found
    return ok, f"回显={echo[:40]}，终态={st}，地面有掉落物={found}"


def p_drop_bad(h: "ac.Harness"):
    """drop_item 失败路径：没这件物品。"""
    _base(h)
    echo = P.fire(h, "drop_item", "item=minecraft:nether_star")
    time.sleep(0.5)
    st = ac._state(ac._status(h, "drop_item"))
    ok = st == "ERROR" and "未找到" in echo
    return ok, f"回显={echo[:50]}，状态={st}（期望 ERROR）"


def p_pickup_item(h: "ac.Harness"):
    _base(h)
    P.tp_avatar(h, A[0], A[1], A[2])
    # 两轮冒烟实测：裸 summon 的 item（带 CustomName 也不行）mod 匹配不到，
    # 报"未找到匹配的掉落物"。改走模组自己的路径：先给钻石用 drop_item
    # 丢出（掉落物由模组生成，命名/格式必然匹配），再用 pickup_item 捡回。
    P.give(h, "minecraft:diamond", 1, 0)
    r_drop = P.fire(h, "drop_item", "item=diamond")
    time.sleep(1.2)
    echo = P.fire(h, "pickup_item", "item=diamond radius=6")
    st = P.poll_state(h, "pickup_item", 10.0)
    inv = h.cmd(f"data get entity {P.AVATAR} Inventory")
    got = "diamond" in inv
    _clear_drops(h)
    ok = r_drop and echo and st != "ERROR" and got
    return ok, f"丢出={r_drop[:24] if r_drop else '?'}，拾取={echo[:30]}，终态={st}，钻石回到背包={got}"


def p_pickup_bad(h: "ac.Harness"):
    """pickup_item 失败路径：半径内无匹配掉落物。"""
    _base(h)
    echo = P.fire(h, "pickup_item", "item=emerald radius=4")
    time.sleep(0.5)
    st = ac._state(ac._status(h, "pickup_item"))
    ok = st == "ERROR" and "未找到" in echo
    return ok, f"回显={echo[:50]}，状态={st}（期望 ERROR）"


def p_eat_slot(h: "ac.Harness"):
    """指定槽位进食。

    两个坑（实机实测）：
    - 只给 1 个，否则"物品是否消失"判不出（吃 1 剩 1 会被误判没吃）；
    - 假人饱食度满时 eat_slot 会空转不吃，必须先用饥饿效果压到 <20，
      且不能压太狠（amp=50/120t 会把假人饿死掉线）。
    """
    _base(h)
    lv = P.lower_food(h, target=10)
    P.give(h, "minecraft:golden_apple", 1, 2)
    echo = P.fire(h, "eat_slot", "slot=2")
    st = P.poll_state(h, "eat_slot", 8.0)
    time.sleep(0.5)
    inv = h.cmd(f"data get entity {P.AVATAR} Inventory")
    eaten = "golden_apple" not in inv
    ok = echo and st != "ERROR" and eaten
    return ok, (f"回显={echo[:36]}，终态={st}，金苹果已消耗={eaten}"
                f"（进食前 foodLevel={lv}）")


def p_eat(h: "ac.Harness"):
    """eat 安全食物：先用 hunger 把饱食度压到 <20（只给 1 个，便于判定）。"""
    _base(h)
    lv = P.lower_food(h, target=10)
    P.give(h, "minecraft:cooked_beef", 1, 1)
    echo = P.fire(h, "eat")
    st = P.poll_state(h, "eat", 12.0)
    time.sleep(0.5)
    inv = h.cmd(f"data get entity {P.AVATAR} Inventory")
    eaten = "cooked_beef" not in inv
    if not eaten and lv is None:
        return None, "读不到 foodLevel，无法确认进食条件，跳过"
    ok = echo and st != "ERROR" and eaten
    return ok, (f"回显={echo[:36]}，终态={st}，牛肉已消耗={eaten}"
                f"（进食前 foodLevel={lv}）")


# --- 注册表 ---------------------------------------------------------------
P_CASES = [
    P.case("BURY", "bury_shelter 挖三填一", "带镐挖 3 格封顶后完成，场地复原。", p_bury_shelter),
    P.case("BURYX", "bury_shelter 无方块失败路径", "空手应 ERROR「实心方块」。", p_bury_bad),
    P.case("PILLAR", "pillar_up 原地垫高", "height=2 应升高 ≥2 格，柱子复原。", p_pillar_up),
    P.case("SEAL", "seal_entrance 封堵窄口", "1x2 缺口应被封堵，测完拆墙。", p_seal_entrance),
    P.case("SEALX", "seal_entrance 无窄口失败路径", "附近无窄口应 ERROR。", p_seal_bad),
    P.case("SHLDC", "shield_creeper 苦力怕举盾", "有盾有苦力怕应举盾至超时收盾。", p_shield_creeper),
    P.case("MINE", "mine 拟真挖掘", "带镐挖脚下石块，挖完复原。", p_mine),
    P.case("PLACE", "place 放置方块", "空中目标格应放上圆石，测完拆除。", p_place),
    P.case("PLACEX", "place 占用格失败路径", "目标格已有方块应 ERROR。", p_place_bad),
    P.case("FISH", "fish 抛竿钓鱼", "有水有鱼竿，咬钩或超时正常收杆。", p_fish),
    P.case("STORE", "store_items 存箱", "16 个 dirt 应进箱子。", p_store_items),
    P.case("STOREX", "store_items 非容器失败路径", "目标是空气位应 ERROR。", p_store_bad),
    P.case("FURN", "use_furnace 三连操作", "放原料/放燃料/查看进度均成功。", p_use_furnace),
    P.case("CRAFT", "craft 工作台合成", "木板→木镐，产物进背包。", p_craft),
    P.case("CRAFTX", "craft 无配方失败路径", "未知物品应 ERROR「配方」。", p_craft_bad),
    P.case("SELSLT", "select_slot 切槽位", "槽 5 物品应切到主手。", p_select_slot),
    P.case("EQPA", "equip 穿戴护甲", "头盔+胸甲应穿上。", p_equip_armor),
    P.case("EQPO", "equip 副手装备", "槽 3 火把应进副手。", p_equip_offhand),
    P.case("DROP", "drop_item 丢弃", "丢弃 dirt 应产生掉落物。", p_drop_item),
    P.case("DROPX", "drop_item 无物品失败路径", "没有该物品应 ERROR。", p_drop_bad),
    P.case("PKUP", "pickup_item 拾取", "钻石掉落物应被捡进背包。", p_pickup_item),
    P.case("PKUPX", "pickup_item 无掉落物失败路径", "半径内无目标应 ERROR。", p_pickup_bad),
    P.case("EATSLT", "eat_slot 指定格进食", "金苹果应被吃掉。", p_eat_slot),
    P.case("EAT", "eat 安全食物进食", "降饱食度后吃牛肉；压不动饱食度则 MANUAL。", p_eat),
]
