# -*- coding: utf-8 -*-
"""全量原语压测：通用框架 + 场景注册表。

每个原语一个场景（P 键），统一走四段式：
  prep（RCON 准备场地/物品/实体）→ fire（发 act）→ poll（轮询状态到终态）
  → post（可选断言 + 清理）。
判定基线：终态达到预期集合（不卡 RUNNING、不误 ERROR）即 PASS；
需要目视/插件确认的返回 None（MANUAL），不阻塞长稳轮换。
"""
from __future__ import annotations

import re
import time
from typing import Callable, Optional

import acceptance_chat as ac
from acceptance_chat import Case

AVATAR = "angel_avatar_001"
TARGET_AVATAR = "angel_avatar_002"
SWORD = "minecraft:iron_sword"
# ---------------------------------------------------------------------------
# 场地常量（天空厚平台，由 scripts/build_venue.py 一次性搭建）
# 平台：y 191..200 共 10 层石台逐层生成；顶面方块层 y=200，站立层 y=201；
# 边缘一圈栅栏，南瓜灯点状嵌在顶面补光；世界重生点设在台面中心。
# 老场地（地表 y=80）已弃用，所有场景坐标一律引用这里的常量。
# ---------------------------------------------------------------------------
FLOOR = 200    # 平台顶层（地面方块层）
GROUND = 201   # 站立层
X = 4.5
Z = 4.5

# 清场锚点：老场地用 (0,70,0)，平台化后实体都在 y≈191~202，锚点同步抬升
def kill_anchor(radius: int = 30) -> str:
    return f"x=0,y={GROUND},z=0,distance=..{radius}"

POLL_STEP = 0.5


# ---------------------------------------------------------------------------
# 通用工具
# ---------------------------------------------------------------------------
def poll_state(h: "ac.Harness", primitive: str, timeout_s: float,
               ok_states: tuple = ("IDLE",), bad_states: tuple = ("ERROR",),
               cooldown_ok: bool = True) -> str:
    """轮询某原语状态直到进入终态或超时，返回最后一个 state。"""
    deadline = time.time() + timeout_s
    last = ""
    while time.time() < deadline:
        last = ac._state(ac._status(h, primitive))
        if last in ok_states or last in bad_states:
            return last
        if cooldown_ok and last == "COOLDOWN" and "IDLE" in ok_states:
            # COOLDOWN 视作任务已结束、等待回落
            pass
        time.sleep(POLL_STEP)
    return last


def wait_idle(h: "ac.Harness", primitive: str, timeout_s: float = 10.0) -> str:
    """等某原语从 RUNNING 退出来，避免紧接着 fire 时被"通道忙碌已入队"。

    HAND/LOCOMOTION 是独占通道：上一场景刚 stop_all 时通道可能还在收尾，
    此时发动新任务会排队，任务体时间被推后，容易被误判成"超时未结束"。
    """
    deadline = time.time() + timeout_s
    last = ""
    while time.time() < deadline:
        last = ac._state(ac._status(h, primitive))
        if last not in ("RUNNING", "ACCEPTED"):
            return last
        time.sleep(POLL_STEP)
    return last


MOVE_TERMINAL = ("IDLE", "ERROR", "COOLDOWN")


def wait_move_done(h: "ac.Harness", timeout_s: float = 30.0,
                   min_wait_s: float = 1.5) -> tuple:
    """等 move 走到终态再采样位置，返回 (state, 耗时秒)。

    固定 sleep 在长路径上会读到"还在走"的中间点：N6 从 (10.5,201,10.5)
    到 (5.5,201,4.5) 直线 7.8 格，实测移速约 1.5 格/秒，4s 时刚好走到拐角
    (10.47,201,4.50)，被断言当成"没落到目标"误报 CHECK。这里改成等到终态
    再采样，语义不变（仍是精确落点判定），只是不再拿半路位置当终点。

    短距离移动（2 格）可能整段都观察不到 RUNNING：min_wait_s 内若从未见到
    非 IDLE 状态，按"已结束"处理，返回当前状态，不白等满 timeout。
    """
    t0 = time.time()
    state = ""
    seen_running = False
    while True:
        state = ac._state(ac._status(h, "move")) or state
        if state and state != "IDLE":
            seen_running = True
        elapsed = time.time() - t0
        if seen_running and state in MOVE_TERMINAL:
            return state, elapsed
        if not seen_running and elapsed >= min_wait_s:
            return state or "IDLE", elapsed
        if elapsed >= timeout_s:
            return state or "?", elapsed
        time.sleep(POLL_STEP)


REJECT_MARKERS = ("冷却中", "通道", "失败", "不支持", "不可用", "未找到在线假人")


def accepted(echo: str) -> bool:
    """回显是否表示"任务被受理"而不是被冷却/通道/校验挡下。

    只写 `ok = echo and st != "ERROR"` 的断言有假通过风险：处于冷却时
    状态停在 COOLDOWN（不是 ERROR），任务根本没跑却判 PASS（实机踩过）。
    """
    return bool(echo) and not any(m in echo for m in REJECT_MARKERS)


def fire(h: "ac.Harness", primitive: str, args: str = "") -> str:
    """发一个 act，返回启动回显全文。

    自动跳过冷却/通道占用的拒绝：解析"剩余 N tick"或等待通道空闲后重试，
    最多 4 次，让场景真正跑到原语而不是被拒绝后空过。
    """
    suffix = f" {args}" if args else ""
    echo = ""
    for _ in range(4):
        echo = h.cmd(f"angela set {AVATAR} {primitive} act{suffix}")
        if "冷却中" in echo:
            m = re.search(r"剩余\s*(\d+)\s*tick", echo)
            time.sleep((int(m.group(1)) / 20.0 + 0.3) if m else 1.5)
            continue
        if "通道" in echo and "忙碌" in echo:
            wait_idle(h, primitive, 8.0)
            time.sleep(0.3)
            continue
        return echo
    return echo


def give(h: "ac.Harness", item: str, count: int = 1, slot: Optional[int] = None):
    if slot is None:
        h.cmd(f"give {AVATAR} {item} {count}")
    else:
        h.cmd(f"item replace entity {AVATAR} hotbar.{slot} with {item} {count}")


def tp_avatar(h: "ac.Harness", x: float, y: float, z: float, yaw: float = 0.0):
    h.cmd(f"tp {AVATAR} {x} {y} {z} {yaw} 0")


def clear_inventory(h: "ac.Harness"):
    h.cmd(f"clear {AVATAR}")


def heal(h: "ac.Harness"):
    h.cmd(f"effect give {AVATAR} minecraft:instant_health 1 10 true")


def no_errors_logged(h: "ac.Harness") -> bool:
    """动作周期内 debug.log 没出现新的 ERROR/Exception 行。"""
    log = h.log_since_mark()
    return "ERROR" not in log and "Exception" not in log


def block_is(h: "ac.Harness", x: int, y: int, z: int, spec: str) -> bool:
    """可靠方块探测：execute if block 走 RCON 的 Test passed/failed 回显。

    不要用 `data get block` 查普通方块——非方块实体（石头/空气/门等）会报
    “The target block is not a block entity”，永远判 False（冒烟实测坑）。
    """
    return (h.cmd(f"execute if block {x} {y} {z} {spec}") or "").strip() == "Test passed"


def food_level(h: "ac.Harness", avatar: str = AVATAR) -> Optional[int]:
    """读假人饱食度（玩家 NBT 可读不可写：data merge 会报无法修改玩家数据）。"""
    r = h.cmd(f"data get entity {avatar} foodLevel")
    m = re.search(r"entity data:\s*(\d+)", r)
    return int(m.group(1)) if m else None


def lower_food(h: "ac.Harness", target: int = 10, floor_level: int = 6,
               max_wait_s: float = 25.0) -> Optional[int]:
    """把假人饱食度压到 target 以下，用于进食类场景（eat / eat_slot / use_item）。

    为什么不用 data merge：假人是 ServerPlayer，改玩家 NBT 会被拒
    （"Unable to modify player data"）。只能靠 hunger 效果。

    为什么要闭环读值：hunger 强度给大了会把假人饿死——实测 amp=50 持续
    120 tick 直接把 20 血假人饿死、掉落物留在死亡点、假人掉线。所以这里
    小剂量反复施加 + 每轮读 foodLevel，一到目标值立刻清效果，且保底
    floor_level（低于它就停手并回血）。
    """
    cur = food_level(h)
    if cur is None:
        return None
    deadline = time.time() + max_wait_s
    while time.time() < deadline:
        if cur <= target:
            h.cmd(f"effect clear {AVATAR}")
            heal(h)
            return cur
        if cur <= floor_level:          # 危险线，停手
            break
        # 实测剂量：amp=20 半分钟都压不动；amp=40 约 27s；amp=80 约 7s。
        # 每 0.6s 读回一次 foodLevel 并回血，配合上面的 floor_level 保底，
        # 不会像"amp=50 挂 120 tick"那样把假人饿死。
        h.cmd(f"effect give {AVATAR} minecraft:hunger 2 80 true")
        time.sleep(0.6)
        heal(h)
        cur = food_level(h)
        if cur is None:
            return None
    h.cmd(f"effect clear {AVATAR}")
    heal(h)
    return cur


# ---------------------------------------------------------------------------
# 场景注册表：由各分块文件填充
# ---------------------------------------------------------------------------
P_CASES: list[Case] = []
P_CASE_BY_KEY: dict[str, Case] = {}


def register(case: Case):
    P_CASES.append(case)
    P_CASE_BY_KEY[case.key] = case


def _noop(h: "ac.Harness"):
    """合一场景（prep+run 在同一个函数里）的空前置。"""


def case(key: str, title: str, steps: str, func: Callable,
         block: str = "P") -> Case:
    """合一场景工厂：把 prep+run 合体的函数包装成 Case。"""
    return Case(key, block, title, steps, _noop, func)


def get_case(key: str):
    return P_CASE_BY_KEY.get(key)


# ---------------------------------------------------------------------------
# 场地复位
# ---------------------------------------------------------------------------
# 注意：不能复用 acceptance_chat.Harness.reset_common()——它把假人 tp 到旧
# 地表 y=81、清的是旧场地 y=80..110 的方块、杀怪锚点也在 y=70。在天空平台
# 上执行等于每场景前把假人扔下去坠落（长稳里会连锁引发摔伤/寻路异常），
# 且对平台上残留的测试实体完全无效。故长稳自己维护一套复位。
AVATARS = (AVATAR, TARGET_AVATAR, "angel_avatar_003")


def avatar_online(h: "ac.Harness", avatar: str) -> bool:
    """假人是否在线：按 id 读实体（显示名是中文，不能用 list 里的名字判）。"""
    return "entity data" in (h.cmd(f"data get entity {avatar} Pos") or "")


def ensure_online(h: "ac.Harness") -> list[str]:
    """确保三个假人在线，返回本次被重新拉起的 id 列表。

    实机遇到过：三个假人同时 left the game（日志无 ERROR），之后 bridge 下发
    任务全部报"当前不在线"，RCON 动作也无法生效。长稳里若不自动恢复，后续
    场景会静默假失败；所以每场景前探活并补上线，同时把事件记进摘要。
    """
    revived = []
    for a in AVATARS:
        if not avatar_online(h, a):
            h.cmd(f"angela set {a} online")
            revived.append(a)
            time.sleep(1.5)
    return revived


def reset_avatar(h: "ac.Harness"):
    """每场景前的轻量复位：停任务、清实体、归位、清背包、回血。"""
    for a in (AVATAR, TARGET_AVATAR, "angel_avatar_003"):
        h.cmd(f"angela set {a} stop_all act")
    h.cmd(f"kill @e[type=!minecraft:player,{kill_anchor(40)}]")
    h.cmd(f"kill @e[type=item,{kill_anchor(40)}]")
    # 游商/羊驼是唯一会绕过 40 格清场范围的"自然来客"（锚点外的商队清不到），
    # 羊驼会朝假人吐口水掉血，商人也可能挡路。全局清掉，不设距离限制。
    h.cmd("kill @e[type=minecraft:wandering_trader]")
    h.cmd("kill @e[type=minecraft:trader_llama]")
    # 站位格与头部格强制清空：任何场景复原失误都不能把假人封在方块里
    # （pillar_up 早期复原把 y=201/202 填成石头，假人持续窒息直到死亡）
    hx, hz = int(X), int(Z)
    h.cmd(f"fill {hx} {GROUND} {hz} {hx} {GROUND + 1} {hz} minecraft:air")
    h.cmd(f"setblock {hx} {FLOOR} {hz} minecraft:stone")
    # 从 B4 的 y=319 顶层场地落地时，tp 不会清 fall_distance，落地那一个 tick
    # 会按累计落差结算一次致命摔伤（R13 实测掉下来时 fall_distance 已攒到 138）。
    # 所以搬运期间开全局无敌，并且**跨过落地 tick 再撤**：以前 tp 和撤无敌在
    # 同一 tick，摔伤正好落在撤掉之后，假人当场死亡 → 实体重建 → 复活风暴。
    p = h.pos(ac.AVATAR)
    high_drop = p is not None and p[1] > GROUND + 8
    if high_drop:
        h.cmd("angela config set invulnerable true")
    tp_avatar(h, X, GROUND, Z)
    if high_drop:
        time.sleep(0.25)   # ≥5 tick：让落地结算在无敌期内完成并清掉 fall_distance
    clear_inventory(h)
    h.cmd(f"effect clear {AVATAR}")
    heal(h)
    if high_drop:
        heal(h)            # 万一摔伤仍漏过去，撤离前再补一口
        h.cmd("angela config set invulnerable false")
    time.sleep(0.3)


# 场景会改动平台表面的格子：每轮开始统一复原（逐个 setblock 比大范围 fill
# 安全，不会误伤南瓜灯和鱼塘）。
_VENUE_PATCHES = [
    # (x, y, z, block)   —— 基准台/台阶/半砖/农田/地毯
    (4, FLOOR, 4, "minecraft:stone"), (4, GROUND, 4, "minecraft:air"),
    (5, FLOOR, 4, "minecraft:stone"), (5, GROUND, 4, "minecraft:air"),
    (6, FLOOR, 4, "minecraft:stone"), (6, GROUND, 4, "minecraft:air"),
    # 门（interact_block）
    (4, GROUND, 6, "minecraft:air"), (4, GROUND + 1, 6, "minecraft:air"),
    # 箱子/熔炉/工作台公共点位
    (2, GROUND, 8, "minecraft:air"),
    # seal_entrance 的墙
    (6, GROUND, 3, "minecraft:air"), (6, GROUND, 4, "minecraft:air"),
    (6, GROUND, 5, "minecraft:air"), (6, GROUND + 1, 3, "minecraft:air"),
    (6, GROUND + 1, 4, "minecraft:air"), (6, GROUND + 1, 5, "minecraft:air"),
]


def restore_venue(h: "ac.Harness"):
    """每轮开始复原被场景改过的平台格（B2 墙、C1/N7 盒子、JUMPD 台、JUMPP 沟）。"""
    for x, y, z, b in _VENUE_PATCHES:
        h.cmd(f"setblock {x} {y} {z} {b}")
    # B2：3 格高墙（x=5, z=0..9）
    h.cmd(f"fill 5 {GROUND} 0 5 {GROUND + 2} 9 minecraft:air")
    # C1：密闭石盒（1..3, 201..202, 3..5）
    h.cmd(f"fill 1 {GROUND} 3 3 {GROUND + 1} 5 minecraft:air")
    # N7：8 格高密闭空腔（1..3, 201..208, 3..5）
    h.cmd(f"fill 1 {GROUND} 3 3 {GROUND + 7} 5 minecraft:air")
    # JUMPD：2 格高台（12..13, 201..202, 12..13）
    h.cmd(f"fill 12 {GROUND} 12 13 {GROUND + 1} 13 minecraft:air")
    # JUMPP：2 格宽沟（8..9, 200, 12..13）回填石头
    h.cmd(f"fill 8 {FLOOR} 12 9 {FLOOR} 13 minecraft:stone")
    # 鱼塘复原（FISH 场景自带，这里兜底）
    h.cmd(f"fill 8 {FLOOR} 12 10 {FLOOR} 14 minecraft:water")
    # 重生水池（东北角，单格水源被石头包住=不扩散）：复活落地免摔伤。
    # 见 build_venue.py 的 SPAWN_X/SPAWN_Z；注意无源流动水(level=7)会蒸发，不能用。
    h.cmd("setblock 44 200 44 minecraft:water")
