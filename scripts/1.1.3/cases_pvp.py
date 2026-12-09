#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""V08a/V08b（N8）：enable_pvp=false 时，假人不能对真人造成伤害。

口径按缺陷清单 §8.3 拆开：
- V08a（必修）：直接近战攻击必须被拒绝且不掉血；
- V08b（可选）：坐标瞄准（弓/投掷物）与横扫路径，属于"统一 LivingDamageEvent 闸门"才覆盖的部分。
  没做统一闸门时 V08b 记 CHECK 而不是 FAIL，避免把"决定不做"误报成"修复失败"。

硬约束：脚本**不传送真人玩家**，只读坐标、朝那个方向瞄准。没有真人在线时
记 MANUAL——这两条永远不该在没有目击者的情况下判 PASS。
"""
from __future__ import annotations

import time

import core
import venue
from core import AVATAR, Case, bad, manual, ok, weak
from soak import primitives as P


def _player_target(h):
    players = h.real_players()
    if not players:
        return None, manual("没有真人玩家在线：PvP 旁路需要真人当靶子，脚本不传送玩家，"
                            "所以这一条只能在有人进服时跑。")
    target = players[0]
    pos = h.pos(target)
    if pos is None:
        return None, manual(f"读不到玩家 {target} 的坐标")
    return (target, pos), None


def _with_pvp_off(h, fn):
    h.cmd("angela config set enable_pvp false")
    time.sleep(0.4)
    try:
        return fn()
    finally:
        h.cmd("angela config set enable_pvp true")
        h.stop_all()


def run_v08a(h):
    """V08a（必修）：PvP 关闭时直接 attack 真人应被拒且不掉血。"""
    resolved, aborted = _player_target(h)
    if aborted:
        return aborted
    target, _pos = resolved

    def body():
        ev = []
        venue.reset(h)
        h.tp(AVATAR, P.X, P.GROUND, P.Z)
        time.sleep(0.5)
        hp0 = h.health(target)
        echo = h.fire("attack", f"target={target} duration_ticks=20")
        time.sleep(1.5)
        hp1 = h.health(target)
        denied = core.looks_rejected(echo)
        ev.append(f"玩家 {target} 血量 {hp0}→{hp1}")
        ev.append(f"直接 attack 回显={echo[:70]!r}，拒绝={denied}")
        detail = "；".join(ev)
        if hp0 is not None and hp1 is not None and hp1 < hp0 - 0.01:
            return bad("PvP 关闭时直接近战仍然打到了玩家。" + detail, ev)
        if not denied:
            return weak("玩家没掉血，但 attack 回显没有被拒（可能只是没命中/冷却）。" + detail, ev)
        return ok("PvP 关闭时直接攻击被拒，玩家血量未变化。" + detail, ev)

    return _with_pvp_off(h, body)


def run_v08b(h):
    """V08b（可选）：PvP 关闭时坐标瞄准的远程攻击不能打到真人。"""
    resolved, aborted = _player_target(h)
    if aborted:
        return aborted
    target, pos = resolved

    def body():
        ev = []
        venue.reset(h)
        h.tp(AVATAR, P.X, P.GROUND, P.Z)
        h.cmd(f"give {AVATAR} minecraft:bow 1")
        h.cmd(f"give {AVATAR} minecraft:arrow 16")
        time.sleep(0.5)
        hp0 = h.health(target)
        echo = h.fire("use_item", f"x={pos[0]} y={pos[1] + 1.0} z={pos[2]}")
        time.sleep(3.0)
        hp1 = h.health(target)
        ev.append(f"玩家 {target} 血量 {hp0}→{hp1}，坐标=({pos[0]:.1f},{pos[1]:.1f},{pos[2]:.1f})")
        ev.append(f"坐标瞄准 use_item 回显={echo[:60]!r}")
        detail = "；".join(ev)
        if hp0 is not None and hp1 is not None and hp1 < hp0 - 0.01:
            # 按 owner 口径这是"可选不修"的远程旁路，记 CHECK 而不是 FAIL
            return weak("坐标瞄准的远程攻击仍造成掉血（该分支按 owner §7 属可选；"
                        "修了统一闸门则应当不红）。" + detail, ev)
        return ok("PvP 关闭时坐标瞄准没有造成掉血。" + detail, ev)

    return _with_pvp_off(h, body)


CASES = [
    Case("V08a", "N8", "PvP 关闭：直接近战旁路（必修）",
         ("rcon", "player"),
         "关 PvP 后假人直接 attack 真人：玩家血量不应变化，回显应表明 PvP 关闭/目标不可攻击。",
         run_v08a,
         fix="在 LivingDamageEvent.Pre 统一按'假人→真人 + PvP 关'取消伤害（最低限度至少挡直接近战）。"),
    Case("V08b", "N8", "PvP 关闭：坐标瞄准远程旁路（可选）",
         ("rcon", "player"),
         "关 PvP 后假人用 use_item 朝真人坐标（弓/投掷物路径）射击：玩家血量不应变化。"
         "按 owner 口径这项是可选，没做统一伤害闸门时记 CHECK。",
         run_v08b,
         fix="LivingDamageEvent.Pre 统一直挡：项目类型不限，箭/药水/横扫都走同一闸门。"),
]

core.register(*CASES)
