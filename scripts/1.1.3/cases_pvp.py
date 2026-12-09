#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""V08（N8）：enable_pvp=false 时，假人不能通过坐标瞄准/直接攻击打到真人。

硬约束：脚本**不传送真人玩家**，只读坐标、朝那个方向瞄准。没有真人在线时
记 MANUAL——这一条永远不该在没有目击者的情况下判 PASS。
"""
from __future__ import annotations

import time

import core
import venue
from core import AVATAR, Case, bad, manual, ok, weak
from soak import primitives as P


def run_v08(h):
    players = h.real_players()
    if not players:
        return manual("没有真人玩家在线：PvP 旁路需要真人当靶子，脚本不传送玩家，"
                      "所以这一条只能在有人进服时跑。")
    target = players[0]
    pos = h.pos(target)
    if pos is None:
        return manual(f"读不到玩家 {target} 的坐标")

    ev = []
    h.cmd("angela config set enable_pvp false")
    time.sleep(0.4)
    try:
        venue.reset(h)
        h.tp(AVATAR, P.X, P.GROUND, P.Z)
        h.cmd(f"give {AVATAR} minecraft:bow 1")
        h.cmd(f"give {AVATAR} minecraft:arrow 16")
        time.sleep(0.5)
        hp0 = h.health(target)
        ev.append(f"玩家 {target} 初始血量={hp0}，坐标=({pos[0]:.1f},{pos[1]:.1f},{pos[2]:.1f})")

        echo1 = h.fire("use_item", f"x={pos[0]} y={pos[1] + 1.0} z={pos[2]}")
        time.sleep(3.0)
        hp1 = h.health(target)
        ev.append(f"坐标瞄准 use_item：回显={echo1[:60]!r}，3s 后血量={hp1}")

        echo2 = h.fire("attack", f"target={target} duration_ticks=20")
        time.sleep(1.5)
        hp2 = h.health(target)
        ev.append(f"直接 attack：回显={echo2[:60]!r}，血量={hp2}")
        denied = core.looks_rejected(echo2)
        ev.append(f"直接攻击被拒绝={denied}")
    finally:
        h.cmd("angela config set enable_pvp true")
        h.stop_all()

    detail = "；".join(ev)
    if hp0 is not None and hp1 is not None and hp1 < hp0 - 0.01:
        return bad("PvP 关闭时坐标瞄准仍然打到了玩家（远程旁路）。" + detail, ev)
    if hp1 is not None and hp2 is not None and hp2 < hp1 - 0.01:
        return bad("PvP 关闭时直接攻击仍然打到了玩家。" + detail, ev)
    if not denied:
        return weak("玩家没掉血，但 attack 回显没有被拒（可能只是没命中/冷却），"
                    "建议在 LivingDamageEvent 层再做一次断言。" + detail, ev)
    return ok("PvP 关闭时直接攻击被拒，坐标瞄准没有造成掉血。" + detail, ev)


CASES = [
    Case("V08", "N8", "enable_pvp=false 的近战/瞄准旁路",
         ("rcon", "player"),
         "关 PvP 后：假人朝真人坐标 use_item（弓/投掷物路径）+ 直接 attack。"
         "玩家血量不应变化，直接攻击回显应表明 PvP 关闭。",
         run_v08,
         fix="在 LivingDamageEvent.Pre 统一按'假人→真人 + PvP 关'取消（最低限度至少挡直接近战）。"),
]

core.register(*CASES)
