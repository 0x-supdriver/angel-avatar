#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""1.1.3 套件 · 场地操作：复位、修复、装备、改配置、窒息框。

场地坐标全部来自 `soak.primitives`（天空平台 y=200 地面层 / 201 站立层），
复位也复用它的 `reset_avatar` / `restore_venue`，避免和长稳各写一套。
"""
from __future__ import annotations

import math
import os
import re
import time

from core import (
    AVATAR, AVATARS, BEHAVIOR_YML, HOME, MODELS_YML, TARGET, read_text,
)
from soak import primitives as P

SWORD = "minecraft:iron_sword"
ARMOR = (
    ("armor.head", "minecraft:iron_helmet"),
    ("armor.chest", "minecraft:iron_chestplate"),
    ("armor.legs", "minecraft:iron_leggings"),
    ("armor.feet", "minecraft:iron_boots"),
)


# ---------------------------------------------------------------------------
# 复位 / 修复
# ---------------------------------------------------------------------------
def reset(h, restore_blocks: bool = True) -> None:
    """每用例前置：复原被改过的平台格 → 停任务/清实体/归位/清背包/回血。"""
    if restore_blocks:
        P.restore_venue(h)
    P.reset_avatar(h)
    # 002/003 也拉回各自基准点，避免上一用例把它们留在远处
    h.tp(TARGET, 10.5, P.GROUND, 4.5)
    h.tp("angel_avatar_003", 4.5, P.GROUND, 10.5)
    time.sleep(0.2)


def _finite(p) -> bool:
    return p is not None and all(isinstance(v, float) and math.isfinite(v) for v in p)


def repair(h) -> list:
    """兜底修复：坐标变成 NaN/Infinity、假人掉线、卡在方块里。

    返回做过的修复动作，方便在摘要里留证据。NaN 一旦写进实体，普通 tp 修不
    回来（tp 到有限坐标后速度分量仍是 NaN），只能下线重建实体。
    """
    actions = []
    for av in AVATARS:
        if not h.exists(av):
            h.cmd(f"angela set {av} online")
            actions.append(f"{av}:重新上线")
            time.sleep(1.6)
        p = h.pos(av)
        if not _finite(p):
            h.cmd(f"angela set {av} offline")
            time.sleep(1.0)
            h.cmd(f"angela set {av} online")
            time.sleep(2.0)
            actions.append(f"{av}:坐标非有限值({p})，已下线重建")
    h.stop_all()
    P.reset_avatar(h)
    return actions


# ---------------------------------------------------------------------------
# 装备 / 物品
# ---------------------------------------------------------------------------
def gear(h, avatar: str = AVATAR, sword: bool = True, armor: bool = True,
         shield: bool = False) -> None:
    """用 `item replace entity` 直接穿装备（give 只进背包，空手打不动）。"""
    if sword:
        h.cmd(f"item replace entity {avatar} weapon.mainhand with {SWORD} 1")
    if armor:
        for slot, item in ARMOR:
            h.cmd(f"item replace entity {avatar} {slot} with {item} 1")
    if shield:
        h.cmd(f"item replace entity {avatar} weapon.offhand with minecraft:shield 1")


def give(h, avatar: str, item: str, count: int = 1, slot: str = "") -> None:
    if slot:
        h.cmd(f"item replace entity {avatar} {slot} with {item} {count}")
    else:
        h.cmd(f"give {avatar} {item} {count}")


def clear_inv(h, avatar: str = AVATAR) -> None:
    h.cmd(f"clear {avatar}")


# ---------------------------------------------------------------------------
# 窒息框（N17 伤害 source / 环境伤害路径）
# ---------------------------------------------------------------------------
BOX = ((3, P.GROUND, 3), (5, P.GROUND + 1, 5))   # 含站立 + 头部两格


def _fill(h, a, b, block: str) -> None:
    h.cmd(f"fill {a[0]} {a[1]} {a[2]} {b[0]} {b[1]} {b[2]} {block}")


def suffocate(h, avatar: str = AVATAR, seconds: float = 2.5) -> None:
    """把假人封死在两格石头里制造 inWall 窒息伤害，结束后一定拆框+回血。

    注意：`fill` 会把玩家所在格直接换成石头，伤害立刻开始；这里只封 2~3 秒，
    并在 finally 里拆掉，避免像长稳早期那样把假人封死到死亡。
    """
    try:
        _fill(h, *BOX, "minecraft:stone")
        time.sleep(seconds)
    finally:
        _fill(h, *BOX, "minecraft:air")
        h.heal(avatar)


# ---------------------------------------------------------------------------
# 配置改值（目前只有 behavior.yml 需要临时改）
# ---------------------------------------------------------------------------
def read_file(path: str) -> str:
    return read_text(path)


def write_file(path: str, text: str) -> None:
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def behavior_set(h, section: str, key: str, value: str) -> tuple[str, bool]:
    """临时改 behavior.yml 的 `section.key` 并 reload，返回 (原文, 是否成功)。

    为什么要改文件而不是命令：`/angela config set` 只认 common.yml 那 6 个键，
    `allow_world_modify` 在 behavior.yml 的 `survival_reflex` 段里，只能改文件
    + `angela config reload`（reload 会走 AvatarConfig.load，读 behavior.yml）。
    """
    original = read_file(BEHAVIOR_YML)
    if not original:
        return "", False
    # 定位段：从 `section:` 开始到下一个顶格键之前
    sec = re.search(rf"^{re.escape(section)}:[ \t]*\n(.*?)(?=^\S|\Z)", original,
                    re.MULTILINE | re.DOTALL)
    if not sec:
        return original, False
    body = sec.group(1)
    new_body, n = re.subn(rf"^([ \t]*{re.escape(key)}:[ \t]*)\S+", rf"\g<1>{value}",
                          body, count=1, flags=re.MULTILINE)
    if n == 0:
        return original, False
    updated = original[:sec.start(1)] + new_body + original[sec.end(1):]
    write_file(BEHAVIOR_YML, updated)
    h.cmd("angela config reload")
    time.sleep(0.4)
    return original, True


def behavior_restore(h, original: str) -> None:
    if original:
        write_file(BEHAVIOR_YML, original)
        h.cmd("angela config reload")
        time.sleep(0.3)


# ---------------------------------------------------------------------------
# 小工具
# ---------------------------------------------------------------------------
def dist2d(a, b) -> float:
    if not a or not b:
        return float("inf")
    return math.hypot(a[0] - b[0], a[2] - b[2])


def wait_until(fn, timeout: float, step: float = 0.3) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        if fn():
            return True
        time.sleep(step)
    return False
