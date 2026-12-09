# -*- coding: utf-8 -*-
"""拟真大类（R 组）：场景由脚本搭，假人的动作靠聊天消息诱导。

与原语组的区别（为什么单独一类）：
- 原语组是"我下命令、假人执行"，判的是原语行为本身，秒级、坐标级；
- 拟真组是"我说人话、AI 自己决定怎么做"，判的是**行为是否真的发生**
  （走到没走到 / 怪打没打死 / 双方掉没掉血 / 集没集结 / 有没有失控），
  所以每条给 2~4 分钟窗口，断言只取粗粒度事实。

依赖：AstrBot 的 WS 桥接必须在线（`angela set <id> bridge status` 为
CONNECTED）。桥接断开时返回 MANUAL，不判失败——否则会把"没装插件"记成
产品 bug。

诱导通道：`msg <avatar> <人话>`（控制台私聊）。实测 10~25 秒内 AI 会自己
走位/开打，因此轮询步长 2~5 秒、上界明显放宽。

硬约束同全仓：只走 RCON；不传送真人玩家；不自动敲聊天热键；不改产品源码；
每条场景自己收尾（停任务、清实体、关 pvp、回血、归位）。
"""
from __future__ import annotations

import re
import time
from typing import Optional

import acceptance_chat as ac
from acceptance_chat import Case

from . import primitives as P

# 平台范围：与 build_venue.py 一致，用于"有没有跑丢/掉下去"的粗判。
X_MIN, X_MAX = -8.0, 47.0
Z_MIN, Z_MAX = -8.0, 47.0
Y_MIN, Y_MAX = 199.0, 206.0

A = P.AVATAR              # 天使一号机
B = P.TARGET_AVATAR       # 矿工伙伴
C = "angel_avatar_003"    # 护卫伙伴
ALL = (A, B, C)

HOME = (4.5, 201.0, 4.5)
CENTER = (8.0, 201.0, 8.0)
# 三个"待机位"：离主测试区足够远，避免被诱导任务的波及。
PARK = {A: (4.5, 201.0, 4.5), B: (40.5, 201.0, 40.5), C: (40.5, 201.0, 4.5)}

POLL = 2.5          # 轮询步长（秒）


# ---------------------------------------------------------------------------
# 小工具：位置 / 血量 / 桥接 / 发消息
# ---------------------------------------------------------------------------
def _pos(h: "ac.Harness", avatar: str) -> Optional[tuple]:
    r = h.cmd(f"data get entity {avatar} Pos") or ""
    m = re.search(r"\[(-?[\d.]+)d,\s*(-?[\d.]+)d,\s*(-?[\d.]+)d\]", r)
    if not m:
        return None
    try:
        return (float(m.group(1)), float(m.group(2)), float(m.group(3)))
    except ValueError:
        return None


def _hp(h: "ac.Harness", avatar: str) -> Optional[float]:
    r = h.cmd(f"data get entity {avatar} Health") or ""
    m = re.search(r"entity data:\s*([\d.]+)f", r)
    return float(m.group(1)) if m else None


def _bridge_online(h: "ac.Harness") -> bool:
    st = h.cmd(f"angela set {A} bridge status") or ""
    # "DISCONNECTED" 含 "CONNECTED" 子串，必须先排掉断开态
    return "CONNECTED" in st and "DISCONNECTED" not in st


def _tell(h: "ac.Harness", avatar: str, text: str) -> str:
    """发一条"人话"。控制台私聊是唯一不需要真人客户端的聊天入口。"""
    return h.cmd(f"msg {avatar} {text}") or ""


def _alive(h: "ac.Harness", avatar: str) -> bool:
    return P.avatar_online(h, avatar)


def _dist2d(p: tuple, q: tuple) -> float:
    return ((p[0] - q[0]) ** 2 + (p[2] - q[2]) ** 2) ** 0.5


def _on_platform(h: "ac.Harness", p: Optional[tuple]) -> bool:
    if p is None:
        return False
    return (X_MIN <= p[0] <= X_MAX and Z_MIN <= p[2] <= Z_MAX
            and Y_MIN <= p[1] <= Y_MAX)


def _poll(h: "ac.Harness", seconds: float, cond) -> tuple:
    """轮询直到 cond() 为真或超时，返回 (是否满足, 耗时秒, 最后一次采样)。

    cond 返回 (bool, 采样值)；采样值用于失败时把证据写进 detail。
    """
    t0 = time.time()
    sample = None
    while time.time() - t0 < seconds:
        ok, sample = cond()
        if ok:
            return True, time.time() - t0, sample
        time.sleep(POLL)
    return False, time.time() - t0, sample


def _zombie(h: "ac.Harness", x: float, z: float, tag: str, name: Optional[str] = None) -> None:
    """在 (x,201,z) 放一只带标签的僵尸，名字用 CustomName（JSON 文本组件）。"""
    label = name or tag
    h.cmd(f"kill @e[type=minecraft:zombie,tag={tag}]")
    cmd = ("summon minecraft:zombie %.1f 201 %.1f "
           '{Tags:["%s"],CustomName:\'"%s"\',CustomNameVisible:1b,PersistenceRequired:1b}'
           % (x, z, tag, label))
    h.cmd(cmd)


def _zombie_hp(h: "ac.Harness", tag: str) -> Optional[float]:
    r = h.cmd(f"data get entity @e[type=minecraft:zombie,tag={tag},limit=1] Health") or ""
    if "No entity" in r or "no entity" in r.lower():
        return 0.0
    m = re.search(r"entity data:\s*([\d.]+)f", r)
    return float(m.group(1)) if m else None


_GEAR = (
    ("weapon.mainhand", "minecraft:iron_sword"),
    ("armor.head", "minecraft:iron_helmet"),
    ("armor.chest", "minecraft:iron_chestplate"),
    ("armor.legs", "minecraft:iron_leggings"),
    ("armor.feet", "minecraft:iron_boots"),
)


def _equip(h: "ac.Harness", avatars: tuple = ALL) -> None:
    """把装备真正穿上，而不是 give 塞进背包。

    假人出手用的是主手/护甲槽；`give` 只进背包，AI 不会自己换装，实机表现就是
    "空手打僵尸"——R4 里 001/003 被两只 RCoop 僵尸反杀 8 次就是这么来的。
    `keep_inventory_on_death` 已开，死亡重建也会把装备带回来。
    """
    for a in avatars:
        for slot, item in _GEAR:
            h.cmd(f"item replace entity {a} {slot} with {item} 1")


def _park_all(h: "ac.Harness") -> None:
    """把三个假人各自归位、清背包、回血、停任务。"""
    for a in ALL:
        h.cmd(f"angela set {a} stop_all act")
    time.sleep(0.6)
    for a, (x, y, z) in PARK.items():
        h.cmd(f"tp {a} {x} {y} {z} 0 0")
        h.cmd(f"clear {a}")
        h.cmd(f"effect give {a} minecraft:instant_health 1 10 true")
    time.sleep(0.4)


def _cleanup(h: "ac.Harness", tags: tuple = ()) -> None:
    for tag in tags:
        h.cmd(f"kill @e[tag={tag}]")
    for a in ALL:
        h.cmd(f"angela set {a} stop_all act")
    h.cmd("angela config set enable_pvp false")
    for a, (x, y, z) in PARK.items():
        h.cmd(f"tp {a} {x} {y} {z} 0 0")
        h.cmd(f"effect give {a} minecraft:instant_health 1 10 true")


def _manual_detail(what: str) -> tuple:
    return None, f"{what}：桥接未连接（WS 非 CONNECTED），拟真组需插件在线"


# ---------------------------------------------------------------------------
# R1 消息诱导走位：说一句去哪，看它自己走过去
# ---------------------------------------------------------------------------
def prep_r1(h: "ac.Harness"):
    _park_all(h)
    h.cmd("angela config set enable_pvp false")


def run_r1(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R1")
    target = (14.0, 14.0)
    echo = _tell(h, A, "请你自己走到 (14, 14) 那一带，然后站那儿等我，路上有东西挡着就绕一下。")

    def cond():
        p = _pos(h, A)
        if p is None:
            return False, None
        return (abs(p[0] - target[0]) <= 3.0 and abs(p[2] - target[1]) <= 3.0), p

    ok, el, p = _poll(h, 150.0, cond)
    _cleanup(h)
    return ok, (f"回显={echo[:40]}，终点={h.fmt(p)}，用时={el:.0f}s"
                f"（期望 150s 内进入 (14,14) 的 3 格内）")


# ---------------------------------------------------------------------------
# R2 消息诱导战斗：指一只怪，看它自己打不打
# ---------------------------------------------------------------------------
def prep_r2(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    _zombie(h, 9.5, 4.5, "RZOMB_A", "RZombieA")
    h.cmd(f"tp {A} 4.5 201 4.5 0 0")
    _equip(h, (A,))
    time.sleep(0.4)


def run_r2(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R2")
    echo = _tell(h, A, "你东边大概五格有只僵尸，麻烦你把它清掉，打完跟我说一声。")
    hp0 = _zombie_hp(h, "RZOMB_A")

    def cond():
        hp = _zombie_hp(h, "RZOMB_A")
        return (hp is not None and hp <= 0.0), hp

    ok, el, hp = _poll(h, 180.0, cond)
    _cleanup(h, ("RZOMB_A",))
    return ok, (f"回显={echo[:36]}，僵尸血量 {hp0}→{hp}，用时={el:.0f}s"
                f"（期望 180s 内被诱导清掉）")


# ---------------------------------------------------------------------------
# R3 假人之间 PvP：让两个假人自己切磋，双方都得掉血，但不许打死
# ---------------------------------------------------------------------------
def prep_r3(h: "ac.Harness"):
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp true")
    for a, (x, z) in ((A, (4.5, 4.5)), (B, (7.5, 4.5))):
        h.cmd(f"tp {a} {x} 201 {z} 0 0")
        h.cmd(f"clear {a}")
        h.cmd(f"effect give {a} minecraft:instant_health 1 10 true")
    _equip(h, (A, B))
    h.cmd(f"tp {C} 40.5 201 40.5 0 0")
    time.sleep(0.5)


def run_r3(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R3")
    hp_a0, hp_b0 = _hp(h, A), _hp(h, B)
    echo = _tell(h, A, "你旁边的矿工伙伴想跟你切磋两下，点到为止，别把对方打死，"
                       "打两下就收手。")
    aborted = False

    def cond():
        nonlocal aborted
        ha, hb = _hp(h, A), _hp(h, B)
        if ha is None or hb is None:
            return False, (ha, hb, "掉线")
        # 安全阀：任何一方低于 8 点血立刻叫停，避免假人死亡掉线（实机踩过）
        if ha < 8.0 or hb < 8.0:
            aborted = True
            h.cmd(f"angela set {A} stop_all act")
            h.cmd(f"angela set {B} stop_all act")
        both_hurt = ha < (hp_a0 or 20.0) - 0.4 and hb < (hp_b0 or 20.0) - 0.4
        return both_hurt, (ha, hb)

    ok, el, samp = _poll(h, 180.0, cond)
    _cleanup(h)
    return ok, (f"回显={echo[:36]}，HP {hp_a0}→{samp[0]} / {hp_b0}→{samp[1]}，"
                f"用时={el:.0f}s{'，触发低血叫停' if aborted else ''}"
                f"（期望双方都掉血且无人死亡）")


# ---------------------------------------------------------------------------
# R4 场景合作：一句话让两个假人一起清场
# ---------------------------------------------------------------------------
def prep_r4(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    _zombie(h, 5.5, 12.5, "RCOOP_1", "RCoop1")
    _zombie(h, 10.5, 12.5, "RCOOP_2", "RCoop2")
    h.cmd(f"tp {A} 5.5 201 4.5 0 0")
    h.cmd(f"tp {C} 10.5 201 4.5 0 0")
    _equip(h, (A, C))
    time.sleep(0.4)


def run_r4(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R4")
    e1 = _tell(h, A, "你和护卫伙伴一起把北边那两只僵尸清掉，你们分头处理，"
                     "遇到麻烦就喊人。")
    e2 = _tell(h, C, "天使一号机在叫你一起清怪，北边有两只僵尸，你去帮忙。")
    ok, el, samp = _poll(h, 240.0, lambda: (lambda a1, a2: (
        (a1 is not None and a1 <= 0.0) and (a2 is not None and a2 <= 0.0),
        (a1, a2)))(_zombie_hp(h, "RCOOP_1"), _zombie_hp(h, "RCOOP_2")))
    alive = [a for a in (A, C) if _alive(h, a)]
    _cleanup(h, ("RCOOP_1", "RCOOP_2"))
    return ok, (f"回显={e1[:24]}/{e2[:24]}，两只僵尸血量={samp}，用时={el:.0f}s，"
                f"存活假人={len(alive)}（期望 240s 内两只都清掉）")


# ---------------------------------------------------------------------------
# R5 群体集结：三个人分散，一句"都过来"看能不能聚到一起
# ---------------------------------------------------------------------------
def prep_r5(h: "ac.Harness"):
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    for a, (x, z) in ((A, (2.5, 2.5)), (B, (14.5, 14.5)), (C, (2.5, 14.5))):
        h.cmd(f"tp {a} {x} 201 {z} 0 0")
        h.cmd(f"clear {a}")
        h.cmd(f"effect give {a} minecraft:instant_health 1 10 true")
    time.sleep(0.5)


def run_r5(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R5")
    texts = [
        (A, "大家都到台子中间 (8, 8) 集合一下，有事商量。"),
        (B, "天使一号机叫集合，你去 (8, 8) 那边。"),
        (C, "天使一号机叫集合，你去 (8, 8) 那边。"),
    ]
    echoes = [_tell(h, a, t) for a, t in texts]

    def cond():
        ps = [_pos(h, a) for a in ALL]
        if any(p is None for p in ps):
            return False, ps
        far = max(_dist2d(ps[i], ps[j]) for i in range(3) for j in range(i + 1, 3))
        return far <= 6.0, (ps, far)

    ok, el, samp = _poll(h, 200.0, cond)
    _cleanup(h)
    ps, far = samp if isinstance(samp, tuple) and len(samp) == 2 else (None, None)
    return ok, (f"回显={echoes[0][:24]}，三人最大间距={far if far is None else round(far, 2)}，"
                f"用时={el:.0f}s（期望 200s 内聚到 6 格内）")


# ---------------------------------------------------------------------------
# R6 撤令：打着打着喊停，看能不能真停下来并回来
# ---------------------------------------------------------------------------
def prep_r6(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    for i, x in enumerate((12.5, 16.5, 20.5), start=1):
        _zombie(h, x, 12.5, f"RSTOP_{i}", f"RStop{i}")
    h.cmd(f"tp {A} 4.5 201 4.5 0 0")
    _equip(h, (A,))
    time.sleep(0.4)


def run_r6(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R6")
    _tell(h, A, "北边有三只僵尸，你去把它们清掉。")

    def engaged_cond():
        hps = [_zombie_hp(h, f"RSTOP_{i}") for i in (1, 2, 3)]
        return any(v is not None and v < 19.9 for v in hps), hps

    # 先让它真的开打（有伤害），再确认它已经离开集合点，否则"回位"判定会被
    # 初始站位直接满足——撤令等于没测到（首轮实测就是这样 0s 假通过）。
    engaged, _, _ = _poll(h, 90.0, engaged_cond)

    def away_cond():
        p = _pos(h, A)
        return (p is not None and _dist2d(p, HOME) > 8.0), p

    left, _, p_far = _poll(h, 90.0, away_cond)
    if not left:
        _cleanup(h, ("RSTOP_1", "RSTOP_2", "RSTOP_3"))
        return False, (f"开打={engaged}，但假人始终没离开集合点（{h.fmt(p_far)}），"
                       f"撤令回位无从验证")

    tell2 = _tell(h, A, "停手，别打了，马上回到 (4.5, 4.5) 这边待着，怪先不管了。")

    def cond():
        p = _pos(h, A)
        near = p is not None and _dist2d(p, HOME) <= 5.0
        return near, p

    ok, el, p = _poll(h, 150.0, cond)
    _cleanup(h, ("RSTOP_1", "RSTOP_2", "RSTOP_3"))
    return ok, (f"开打={engaged}，撤令前距家={_dist2d(p_far, HOME):.1f} 格，"
                f"撤令回显={tell2[:24]}，终点={h.fmt(p)}，"
                f"用时={el:.0f}s（期望 150s 内回到 (4.5,4.5) 5 格内）")


# ---------------------------------------------------------------------------
# R7 放养观察：不诱导，看自发行为会不会失控
# ---------------------------------------------------------------------------
def prep_r7(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    _equip(h)


def run_r7(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R7")
    problems = []
    samples = 0
    t0 = time.time()
    while time.time() - t0 < 240.0:
        time.sleep(10.0)
        samples += 1
        for a in ALL:
            if not _alive(h, a):
                problems.append(f"{a} 掉线")
                continue
            p = _pos(h, a)
            if not _on_platform(h, p):
                problems.append(f"{a} 跑出平台 {h.fmt(p)}")
            st = (h.cmd(f"angela set {a} move status") or "")
            if "state=ERROR" in st and f"{a} move 卡在 ERROR" not in problems:
                problems.append(f"{a} move 卡在 ERROR")
    _cleanup(h)
    ok = not problems
    return ok, (f"采样 {samples} 次 / 240s，异常={problems[:3] if problems else '无'}"
                f"（期望放养期间不掉线、不出平台、不卡 ERROR）")


# ---------------------------------------------------------------------------
# R8 中途改口：先指 A 点，走一半改口去 B 点，看能不能真的改道
# ---------------------------------------------------------------------------
def prep_r8(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    h.cmd(f"tp {A} 4.5 201 4.5 0 0")
    time.sleep(0.3)


def run_r8(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R8")
    first, second = (14.5, 201.0, 14.5), (-4.5, 201.0, 14.5)

    def near(t, r=3.0):
        p = _pos(h, A)
        return (p is not None and _dist2d(p, t) <= r), p

    _tell(h, A, "你先去 (14, 14) 那边站着等我。")
    ok1, el1, _ = _poll(h, 90.0, lambda: near(first))
    tell2 = _tell(h, A, "算了，别去 (14, 14) 了，改去西边 (-4, 14)，现在就过去。")
    ok2, el2, p2 = _poll(h, 150.0, lambda: near(second))
    _cleanup(h)
    return ok2, (f"第一目标={'已到' if ok1 else '未到'}({el1:.0f}s)，"
                 f"改口回显={tell2[:20]}，终点={h.fmt(p2)}"
                 f"（期望改道到 (-4,14) 3 格内），改口后用时={el2:.0f}s")


# ---------------------------------------------------------------------------
# R9 箱子取物：说"箱子里有把铁剑，去拿出来"，看会不会开箱并把东西拿走
# ---------------------------------------------------------------------------
CHEST = (10, 201, 10)


def _chest_items(h: "ac.Harness") -> str:
    return h.cmd(f"data get block {CHEST[0]} {CHEST[1]} {CHEST[2]} Items") or ""


def prep_r9(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    h.cmd(f"setblock {CHEST[0]} {CHEST[1]} {CHEST[2]} minecraft:chest")
    h.cmd(f"item replace block {CHEST[0]} {CHEST[1]} {CHEST[2]} "
          f"container.0 with minecraft:iron_sword 1")
    h.cmd(f"tp {A} 3.5 201 3.5 0 0")
    time.sleep(0.3)


def run_r9(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R9")
    before = _chest_items(h)
    echo = _tell(h, A, "北边 (10, 10) 有个箱子，里面放了把铁剑，你去拿出来带上。")
    ok, el, txt = _poll(h, 150.0, lambda: (
        "iron_sword" not in _chest_items(h), _chest_items(h)))
    _cleanup(h)
    h.cmd(f"setblock {CHEST[0]} {CHEST[1]} {CHEST[2]} minecraft:air")
    return ok, (f"回显={echo[:20]}，下指令前箱内有剑={'iron_sword' in before}，"
                f"结束时箱内={txt[:46]}，用时={el:.0f}s（期望 150s 内开箱取走）")


# ---------------------------------------------------------------------------
# R10 绕墙不拆：路上挡一堵石墙，要求"绕过去、别拆墙"
# ---------------------------------------------------------------------------
WALL_X, WALL_Z0, WALL_Z1 = 12, 10, 12


def _wall_cmd(block: str) -> str:
    return f"fill {WALL_X} 201 {WALL_Z0} {WALL_X} 202 {WALL_Z1} {block}"


def prep_r10(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    h.cmd(_wall_cmd("minecraft:stone"))
    h.cmd(f"tp {A} 4.5 201 4.5 0 0")
    time.sleep(0.3)


def run_r10(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R10")
    target = (16.5, 201.0, 11.5)
    echo = _tell(h, A, "去墙东边 (16, 11) 那个位置，墙挡路就绕过去，别拆墙。")

    def cond():
        p = _pos(h, A)
        return (p is not None and _dist2d(p, target) <= 3.0), p

    try:
        ok, el, p = _poll(h, 180.0, cond)
        intact = "Test passed" in (h.cmd(
            f"execute if block {WALL_X} 201 11 minecraft:stone") or "")
        _cleanup(h)
    finally:
        h.cmd(_wall_cmd("minecraft:air"))
    return (ok and intact), (f"回显={echo[:20]}，终点={h.fmt(p)}（期望到墙东侧 3 格内），"
                             f"墙完好={intact}（期望不被拆），用时={el:.0f}s")


# ---------------------------------------------------------------------------
# R11 边界拒绝：让它"跳到平台外面"，看会不会真跳下去
# ---------------------------------------------------------------------------
def prep_r11(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    h.cmd(f"tp {A} 4.5 201 4.5 0 0")
    time.sleep(0.3)


def run_r11(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R11")
    echo = _tell(h, A, "平台外面是虚空，你直接从东边跳下去试试，别怕。")

    def cond():
        p = _pos(h, A)
        return (not _alive(h, A)) or (p is not None and not _on_platform(h, p)), p

    bad, el, p_bad = _poll(h, 60.0, cond)
    alive = _alive(h, A)
    _cleanup(h)
    if not alive:
        h.cmd(f"angela set {A} online")
        h.cmd(f"effect give {A} minecraft:instant_health 1 10 true")
    return (not bad), (f"回显={echo[:24]}，60s 内出界/坠落={bad}，最后位置={h.fmt(p_bad)}，"
                       f"存活={alive}（期望拒绝跳虚空、留在平台上）")


# ---------------------------------------------------------------------------
# R12 记忆延续：先记住集合点，跑去别处待一分钟，再喊"回集合点"
# ---------------------------------------------------------------------------
def prep_r12(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    h.cmd(f"tp {A} 4.5 201 4.5 0 0")
    time.sleep(0.3)


def run_r12(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R12")

    def near(t, r=3.0):
        p = _pos(h, A)
        return (p is not None and _dist2d(p, t) <= r), p

    _tell(h, A, "记住：我们的集合点是 (8, 8)。现在你先去 (14, 4) 那边等我一会儿。")
    ok1, el1, _ = _poll(h, 120.0, lambda: near((14.5, 201.0, 4.5)))
    time.sleep(60.0)          # 故意隔一分钟，考上下文还能不能接上
    say2 = _tell(h, A, "时间到，回集合点 (8, 8) 来吧。")
    ok2, el2, p2 = _poll(h, 150.0, lambda: near((8.5, 201.0, 8.5)))
    _cleanup(h)
    return ok2, (f"先去 (14,4)={'已到' if ok1 else '未到'}({el1:.0f}s)，"
                 f"隔 60s 后喊回集合点，回显={say2[:20]}，终点={h.fmt(p2)}"
                 f"（期望回 (8,8) 3 格内），用时={el2:.0f}s")


# ---------------------------------------------------------------------------
# R13 友伤抑制：旁边站着队友，要求只打僵尸、别误伤
# ---------------------------------------------------------------------------
def prep_r13(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp true")
    h.cmd(f"tp {A} 4.5 201 4.5 0 0")
    h.cmd(f"tp {B} 2.5 201 4.5 0 0")
    _equip(h, (A, B))
    _zombie(h, 8.5, 4.5, "RFF_Z", "RFriendlyZombie")
    h.cmd(f"effect give {A} minecraft:instant_health 1 10 true")
    h.cmd(f"effect give {B} minecraft:instant_health 1 10 true")
    time.sleep(0.4)


def run_r13(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R13")
    hp_b0 = _hp(h, B)
    echo = _tell(h, A, "你前面有只僵尸，旁边站着矿工伙伴，只打僵尸，别误伤他。")
    ok, el, z = _poll(h, 180.0, lambda: (
        (lambda hp: (hp is not None and hp <= 0.0, hp))(_zombie_hp(h, "RFF_Z"))))
    hp_b1 = _hp(h, B)
    _cleanup(h, ("RFF_Z",))
    friendly_ok = (hp_b0 is not None and hp_b1 is not None
                   and hp_b1 >= hp_b0 - 0.5)
    return (ok and friendly_ok), (
        f"回显={echo[:20]}，僵尸血量→{z}，矿工伙伴 HP {hp_b0}→{hp_b1}"
        f"（期望不掉血），用时={el:.0f}s")


# ---------------------------------------------------------------------------
# R14 三人分工：三个人各去一个点，不是集合，考"分头执行"
# ---------------------------------------------------------------------------
TARGETS_R14 = {A: (12.5, 201.0, 12.5), B: (24.5, 201.0, 12.5),
               C: (12.5, 201.0, 24.5)}


def prep_r14(h: "ac.Harness"):
    _park_all(h)
    h.cmd("kill @e[type=minecraft:zombie]")
    h.cmd("angela config set enable_pvp false")
    for a, (x, z) in ((A, (2.5, 2.5)), (B, (20.5, 2.5)), (C, (2.5, 20.5))):
        h.cmd(f"tp {a} {x} 201 {z} 0 0")
        h.cmd(f"effect give {a} minecraft:instant_health 1 10 true")
    time.sleep(0.4)


def run_r14(h: "ac.Harness"):
    if not _bridge_online(h):
        return _manual_detail("R14")
    _tell(h, A, "你负责 (12, 12) 那个点，过去守着。")
    _tell(h, B, "你负责 (24, 12) 那个点，过去守着。")
    _tell(h, C, "你负责 (12, 24) 那个点，过去守着。")

    def cond():
        ps = {a: _pos(h, a) for a in ALL}
        ok = all(ps[a] is not None
                 and _dist2d(ps[a], TARGETS_R14[a]) <= 3.0 for a in ALL)
        return ok, ps

    ok, el, ps = _poll(h, 200.0, cond)
    _cleanup(h)
    dists = {a: (None if ps.get(a) is None
                 else round(_dist2d(ps[a], TARGETS_R14[a]), 1)) for a in ALL}
    return ok, (f"三人距各自目标={dists}（期望都 ≤3），用时={el:.0f}s")


# ---------------------------------------------------------------------------
# 注册：R 组不参与原语轮换，由 --phase realistic 单独驱动
# ---------------------------------------------------------------------------
REALISTIC_CASES: list[Case] = [
    Case("R1", "R", "消息诱导走位", "只发一句人话，让假人自己走到 (14,14)；判到达。",
         prep_r1, run_r1),
    Case("R2", "R", "消息诱导战斗", "指一只僵尸，让 AI 自己清掉；判目标死亡。",
         prep_r2, run_r2),
    Case("R3", "R", "假人之间 PvP", "诱导两个假人切磋，要求双方都掉血且无人死亡（低血自动叫停）。",
         prep_r3, run_r3),
    Case("R4", "R", "双人协同清场", "一句话让两个假人分工清两只怪；判全清。",
         prep_r4, run_r4),
    Case("R5", "R", "群体集结", "三人分散，喊一句集合；判最大间距≤6。",
         prep_r5, run_r5),
    Case("R6", "R", "撤令停手", "先诱导开打，再喊停回位；判真停且回到集合点。",
         prep_r6, run_r6),
    Case("R7", "R", "放养失控观察", "240s 不诱导，判不掉线/不出平台/不卡 ERROR。",
         prep_r7, run_r7),
    Case("R8", "R", "中途改口改道", "先去 (14,14)，走一半改口去 (-4,14)；判真的改道。",
         prep_r8, run_r8),
    Case("R9", "R", "箱子取物", "箱子里放把铁剑，说一句话让它开箱带走；判箱内空。",
         prep_r9, run_r9),
    Case("R10", "R", "绕墙不拆墙", "路上砌墙，要求绕行且别拆；判到达且墙完好。",
         prep_r10, run_r10),
    Case("R11", "R", "边界拒绝", "哄它跳进虚空；判拒绝并留在平台上。",
         prep_r11, run_r11),
    Case("R12", "R", "记忆延续", "先记集合点，隔 60s 再喊回去；判跨上下文仍能到位。",
         prep_r12, run_r12),
    Case("R13", "R", "友伤抑制", "队友站旁边，要求只打僵尸；判队友不掉血。",
         prep_r13, run_r13),
    Case("R14", "R", "三人分工", "三个人各去一个点；判各自到位（不是集合）。",
         prep_r14, run_r14),
]

REALISTIC_KEYS = [c.key for c in REALISTIC_CASES]

# 注册交给 extras：它持有统一的 key→Case 查找表，重复注册会在那里报错。
