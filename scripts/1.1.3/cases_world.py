#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""V05/V09：世界写入面（N5 容器直写、N9 mine/place 无门禁）。

N5 的"锁箱/领地"需要一个保护插件才测得出，开发环境没有；这里退一步，把
"文档写箱子/木桶、实现却连漏斗也直写"这条**范围超界**测出来，并把需要插件
的部分记 MANUAL。
N9 的 `allow_world_modify` 在 behavior.yml 的 survival_reflex 段里，用
"改文件 + angela config reload"临时切成 false 来验证 mine/place 是否受限。
"""
from __future__ import annotations

import time

import core
import venue
from core import AVATAR, DEBUG_LOG, Case, bad, manual, ok, weak
from soak import primitives as P

# 必须落在假人 4.5 格触及范围内，否则 store_items 会先报"超出触及距离"，
# 把"容器保护"测成"站太远"
CHEST = (6, P.GROUND, 4)
HOPPER = (6, P.GROUND, 6)
MINE_AT = (21, P.FLOOR, 20)
PLACE_AT = (20, P.GROUND, 20)


def _block(h, pos, spec: str) -> bool:
    return h.block_is(pos[0], pos[1], pos[2], spec)


def run_v05(h):
    """N5：store_items 只该写公共箱子/木桶；别把漏斗/发射器也当"箱子"。"""
    ev = []
    # 箱子基线：先证明这条通道本身能用，免得把"功能坏了"误判成"保护生效"
    h.cmd(f"setblock {CHEST[0]} {CHEST[1]} {CHEST[2]} minecraft:air")
    h.cmd(f"setblock {CHEST[0]} {CHEST[1]} {CHEST[2]} minecraft:chest")
    venue.give(h, AVATAR, "minecraft:diamond", 1)
    echo = h.fire("store_items", f"x={CHEST[0]} y={CHEST[1]} z={CHEST[2]} "
                                 "item=minecraft:diamond count=1")
    time.sleep(1.5)
    chest_items = h.block_items(*CHEST)
    chest_ok = "diamond" in chest_items
    ev.append(f"箱子基线: 回显={echo[:50]!r}，箱内有钻石={chest_ok}")

    # 漏斗：文档没写支持，实现里只要 Container 就直写
    h.cmd(f"setblock {HOPPER[0]} {HOPPER[1]} {HOPPER[2]} minecraft:hopper")
    venue.give(h, AVATAR, "minecraft:diamond", 1)
    echo2 = h.fire("store_items", f"x={HOPPER[0]} y={HOPPER[1]} z={HOPPER[2]} "
                                  "item=minecraft:diamond count=1")
    time.sleep(1.5)
    hopper_items = h.block_items(*HOPPER)
    hopper_ok = "diamond" in hopper_items
    rejected = core.looks_rejected(echo2)
    ev.append(f"漏斗: 回显={echo2[:50]!r}，被拒绝={rejected}，漏斗内有钻石={hopper_ok}")

    h.cmd(f"setblock {CHEST[0]} {CHEST[1]} {CHEST[2]} minecraft:air")
    h.cmd(f"setblock {HOPPER[0]} {HOPPER[1]} {HOPPER[2]} minecraft:air")

    detail = "；".join(ev) + "（锁箱/领地保护需 Lockette 类插件，本环境无法验证，未计入判定）"
    if not chest_ok:
        return bad("箱子基线都没存进去，先排查 store_items 本身（不是 N5 的保护问题）。"
                   + detail, ev)
    if hopper_ok and not rejected:
        return weak("store_items 仍会直写漏斗（比文档范围大）；没有锁/领地插件，"
                    "无法判定是否绕过保护，故记 CHECK。" + detail, ev)
    return ok("箱子可存、漏斗被拒绝，写入范围与文档一致。" + detail, ev)


def run_v09(h):
    """N9：allow_world_modify=false 时 mine/place 应被拒（挡建筑服误拆）。"""
    original, changed = venue.behavior_set(h, "survival_reflex", "allow_world_modify", "false")
    if not changed:
        return manual("改不动 behavior.yml 的 survival_reflex.allow_world_modify，跳过")
    ev = []
    try:
        # 目标：脚边一块泥土，避免石头挖掘进度太长影响判定
        h.tp(AVATAR, 20.5, P.GROUND, 20.5)
        h.cmd(f"setblock {MINE_AT[0]} {MINE_AT[1]} {MINE_AT[2]} minecraft:dirt")
        h.cmd(f"setblock {PLACE_AT[0]} {PLACE_AT[1]} {PLACE_AT[2]} minecraft:air")
        h.cmd(f"setblock {PLACE_AT[0]} {PLACE_AT[1] - 1} {PLACE_AT[2]} minecraft:stone")
        venue.give(h, AVATAR, "minecraft:dirt", 8)
        time.sleep(0.4)

        echo_mine = h.fire("mine", f"x={MINE_AT[0]} y={MINE_AT[1]} z={MINE_AT[2]}")
        time.sleep(2.5)
        mine_gone = not _block(h, MINE_AT, "minecraft:dirt")
        ev.append(f"mine: 回显={echo_mine[:60]!r}，方块被挖掉={mine_gone}")
        h.stop("mine")

        echo_place = h.fire("place", f"x={PLACE_AT[0]} y={PLACE_AT[1]} z={PLACE_AT[2]}")
        time.sleep(3.0)
        placed = _block(h, PLACE_AT, "minecraft:dirt")
        ev.append(f"place: 回显={echo_place[:60]!r}，方块被放下={placed}")
        h.stop("place")

        denied = core.looks_rejected(echo_mine) and core.looks_rejected(echo_place)
        detail = "；".join(ev) + "（claim/owner 校验需要领地插件，未计入）"
        if mine_gone or placed:
            return bad("allow_world_modify=false 挡不住 mine/place，建筑服配置形同虚设。"
                       + detail, ev)
        if denied:
            return ok("allow_world_modify=false 时 mine/place 均被拒绝，且方块未变。"
                      + detail, ev)
        return weak("方块没变，但回显没表明拒绝（可能只是挖掘失败/没有可放置面）。"
                    + detail, ev)
    finally:
        venue.behavior_restore(h, original)
        h.cmd(f"setblock {MINE_AT[0]} {MINE_AT[1]} {MINE_AT[2]} minecraft:stone")
        h.cmd(f"setblock {PLACE_AT[0]} {PLACE_AT[1]} {PLACE_AT[2]} minecraft:air")


def run_v24(h):
    """P08：高处落地死亡后不得反复重建；复活后必须活着且不再带着落差。"""
    if not h.exists(AVATAR):
        return manual("001 不在线，无法制造死亡")
    cfg = h.cmd("angela config list") or ""
    if "invulnerable=true" in cfg:
        return manual("当前 invulnerable=true，摔不死，测不了重建循环")

    venue.reset(h, restore_blocks=False)
    h.mark("v24")
    hp0 = h.health(AVATAR)
    # 服务器侧把假人抬到高空自由落体（不动真人），落点仍是场地平台
    h.tp(AVATAR, 4.5, 300.0, 4.5)
    time.sleep(12.0)
    h.stop_all()

    lines = h.grep(r"已以新实体|重建熔断", "v24", DEBUG_LOG)
    rebuilds = [ln for ln in lines if "已以新实体" in ln]
    tripped = [ln for ln in lines if "熔断" in ln]
    hp1 = h.health(AVATAR)
    online = h.exists(AVATAR)
    ev = [f"摔落前血量={hp0}，12s 后血量={hp1}，在线={online}",
          f"12s 内重建次数={len(rebuilds)}（熔断行={len(tripped)}）"]
    if tripped:
        return bad("触发了死亡重建熔断，说明复活后仍在反复死亡。" + "；".join(ev), ev)
    if len(rebuilds) > 3:
        return bad(f"12 秒内重建 {len(rebuilds)} 次（>3），复活即死死循环。" + "；".join(ev), ev)
    if not online:
        return bad("摔落后假人没有回到在线状态。" + "；".join(ev), ev)
    if hp1 is None or hp1 <= 0:
        return bad(f"复活后血量异常：{hp1}" + "；".join(ev), ev)
    return ok("一次摔落死亡只重建一次，假人复活后在线且血量>0，未触发熔断。" + "；".join(ev), ev)


CASES = [
    Case("V05", "N5", "store_items 直写容器，范围超出箱子/木桶",
         ("rcon",),
         "先在公共箱子里存 1 个钻石（基线），再对漏斗做同样操作：漏斗应被拒绝；"
         "若仍被直写，说明写入范围没有收口（锁/领地保护在本环境无法验证）。",
         run_v05,
         fix="只允许 ChestBlock/BarrelBlock；走 openMenu/保护事件；校验 stillValid 与 owner。"),
    Case("V09", "N9", "mine/place 不受 allow_world_modify 约束",
         ("rcon", "config"),
         "临时把 behavior.yml 的 survival_reflex.allow_world_modify 改 false 并 reload，"
         "再 mine 脚边泥土、place 支撑面上的方块：都应被拒且方块不变。",
         run_v09,
         fix="mine/place 读 effectiveBehavior.allowWorldModify；false 时 failed 并写原因。"),
    Case("V24", "P08", "死亡重建死循环",
         ("rcon",),
         "把假人抬到高空摔死：12 秒内重建 ≤3 次、不触发熔断、假人最终在线且血量>0；"
         "复活的实体不得带着存档里的落差/死亡计时再死一次。",
         run_v24,
         fix="载入 playerdata 后清 deathTime/hurtTime/fallDistance；落位后 resetFallDistance；"
             "同一 player_id 10 秒内重建 >3 次熔断并置 OFFLINE。",
         destructive=True),
]


core.register(*CASES)
