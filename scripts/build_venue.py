#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""天空厚测试场搭建脚本（一次性维护工具，可重复执行）。

场地规格（与 scripts/soak/primitives.py 的 VENUE 常量保持一致）：
- 平台：x/z ∈ [-8, 47]，y 191..200 共 10 层石头，逐层 fill 生成、层间停顿，
  避免一次性 3 万方块变更卡死服务端（用户要求 ≥10 格厚）；
- 边缘：y=201 一圈橡木围栏防怪/防坠；
- 补光：南瓜灯按 7 格网格嵌进顶面（避开鱼塘、工作点位等排除区），点状分布；
- 鱼塘：3x3 水源在 (8..10, 200, 12..14)，与 FISH 场景坐标一致；
- 世界重生点：setworldspawn 到东北角 (44, 201, 44)；
- 复活水池：在重生点正下方 (44, 200, 44) 挖一格灌水源，被周围石头包住不会扩散，
  用于吸收复活瞬间的坠落伤害（假人死亡重建时若带残留落差，落水即免伤）。

用法：python3 scripts/build_venue.py [--dry-run]
仅通过 RCON 操作；重复执行幂等（fill 相同方块为无操作代价）。
"""
from __future__ import annotations

import argparse
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # scripts/ 目录
import acceptance_chat as ac                      # noqa: E402

# ---- 场地参数（与 soak.primitives 对齐） -----------------------------------
X0, X1 = -8, 47
Z0, Z1 = -8, 47
Y_BOTTOM = 191
Y_TOP = 200          # 顶层（地面方块层）= soak.primitives.FLOOR
GROUND = 201         # 站立层 = soak.primitives.GROUND
LAYER_PAUSE_S = 1.5  # 每层之间的停顿，防 tick 尖峰
# 重生点放在东北角，避开全部测试点位（测试区 x<=21, z<=15；停靠位 40.5,40.5）
SPAWN_X, SPAWN_Z = 44, 44
# 重生点正下方那一格灌水：被石头四面+底下包住，是"静态"水源（不会扩散）。
# 注意 water[level=7] 那种无源流动水几秒后会自己蒸发，不能用。
RESPAWN_WATER_Y = Y_TOP

# 南瓜灯 7 格网格：x ≡ 2 (mod 7)，z ≡ 5 (mod 7)，避开边缘栅栏，
# 再避开：鱼塘(8..10,12..14)、工作点位与场景道具区
LANTERN_XS = [x for x in range(X0, X1) if x % 7 == 2]          # -5, 2, 9 ... 44
LANTERN_ZS = [z for z in range(Z0, Z1) if z % 7 == 5]          # -2, 5, 12 ... 40
LANTERN_EXCLUDE = {
    (x, z) for x in range(8, 11) for z in range(12, 15)   # 鱼塘
} | {
    (4, 4), (5, 4), (4, 6), (7, 4),                        # 基准站/台阶/门/半砖农田位
    (2, 8), (6, 4),                                        # 箱子/工作台常用位
    (12, 12), (13, 13),                                    # JUMPD 高台区
}


def main() -> int:
    ap = argparse.ArgumentParser(description="搭建天空厚测试场")
    ap.add_argument("--dry-run", action="store_true", help="只打印将执行的命令")
    args = ap.parse_args()

    h = ac.Harness("", ac.AVATAR, False, True, set(), False)
    if not args.dry_run:
        if not h.cmd("list"):
            print("服务器不可达，放弃", file=sys.stderr)
            return 1

    def run(cmd: str, pause: float = 0.0) -> str:
        print(f"[venue] {cmd}")
        if args.dry_run:
            return ""
        r = h.cmd(cmd)
        if r and ("Could not" in r or "Incorrect" in r or "Wrong" in r):
            print(f"        !! {r[:100]}")
        if pause:
            time.sleep(pause)
        return r

    # 0. 台面上空清障预检（只探不清，避免误删高空结构）
    for (px, pz) in [(4, 4), (20, 20), (40, 40), (0, 40)]:
        run(f"execute if block {px} 230 {pz} minecraft:air")

    # 1. 平台主体：y 191..200 逐层 fill（≥10 格厚）
    for y in range(Y_BOTTOM, Y_TOP + 1):
        run(f"fill {X0} {y} {Z0} {X1} {y} {Z1} minecraft:stone", LAYER_PAUSE_S)

    # 2. 顶面上空清出净空（y 201..230），保证寻路/跳跃不被浮空物干扰
    run(f"fill {X0} {GROUND} {Z0} {X1} 230 {Z1} minecraft:air", LAYER_PAUSE_S)

    # 3. 边缘护墙：两格高基岩（y=201..202 一圈），防止假人/怪掉进虚空
    for wy in (GROUND, GROUND + 1):
        run(f"fill {X0} {wy} {Z0} {X1} {wy} {Z0} minecraft:bedrock")
        run(f"fill {X0} {wy} {Z1} {X1} {wy} {Z1} minecraft:bedrock")
        run(f"fill {X0} {wy} {Z0} {X0} {wy} {Z1} minecraft:bedrock")
        run(f"fill {X1} {wy} {Z0} {X1} {wy} {Z1} minecraft:bedrock")

    # 4. 南瓜灯点状嵌顶面
    n = 0
    for lx in LANTERN_XS:
        for lz in LANTERN_ZS:
            if (lx, lz) in LANTERN_EXCLUDE:
                continue
            run(f"setblock {lx} {Y_TOP} {lz} minecraft:jack_o_lantern")
            n += 1
    print(f"[venue] 南瓜灯 {n} 盏")

    # 5. 鱼塘（FISH 场景用的 3x3 水源）
    run("fill 8 200 12 10 200 14 minecraft:water")

    # 6. 重生点：世界重生点 + 每个假人的个体重生点都要设。
    # 只设世界重生点不够——ServerPlayer 死亡后用的是自己 playerdata 里存的
    # spawn point，假人实测会重生到 (200,121,200) 这种野地里（还可能卡进
    # 地形持续窒息）。所以逐个 spawnpoint 覆盖。
    # 复活水池：把重生点脚下方块换成水，落地时吸收坠落伤害。
    run(f"setblock {SPAWN_X} {RESPAWN_WATER_Y} {SPAWN_Z} minecraft:water")
    run(f"setworldspawn {SPAWN_X} {GROUND} {SPAWN_Z}")
    for a in ("angel_avatar_001", "angel_avatar_002", "angel_avatar_003"):
        run(f"spawnpoint {a} {SPAWN_X} {GROUND} {SPAWN_Z}")
    # 关掉自然刷怪：平台本来靠照明+围栏防怪，但游商不受光照限制，实测刷到过
    # (38,201,28)，羊驼还会吐口水打假人。26.1 的 gamerule 改成 snake_case，
    # 老版本是 CamelCase，两种都试，失败仅提示（summon 出来的测试怪不受影响）。
    for rule, val in (("spawn_mobs", "false"), ("spawn_monsters", "false"),
                      ("spawn_wandering_traders", "false"),
                      ("doMobSpawning", "false"), ("spawnRadius", "0")):
        run(f"gamerule {rule} {val}")

    # 7. 模组侧配置：假人死亡不掉落。
    # 假人死亡会走实体重建，掉落物散在平台上既可能被别的假人捡走，也会干扰
    # 后续场景的物品断言（S1 盾牌 2→1、USEIT 食物消耗之类）。这是模组自带
    # 开关（不是原版 keepInventory）：die() 先保存并清空背包，重建后原样还原。
    run("angela config set keep_inventory_on_death true")

    # 8. 验证
    if not args.dry_run:
        checks = [
            ("顶层中心", f"execute if block 4 {Y_TOP} 4 minecraft:stone"),
            ("底层中心", f"execute if block 4 {Y_BOTTOM} 4 minecraft:stone"),
            ("站立层空气", f"execute if block 4 {GROUND} 4 minecraft:air"),
            ("围栏东南角", f"execute if block {X1} {GROUND} {Z1} minecraft:oak_fence"),
            ("鱼塘水源", "execute if block 9 200 13 minecraft:water"),
            # 重生水池必须是水源，且不能扩散到旁边（旁边仍是石头才叫"静态"）
            ("重生水池", f"execute if block {SPAWN_X} {RESPAWN_WATER_Y} {SPAWN_Z} minecraft:water"),
            ("水池左壁", f"execute if block {SPAWN_X - 1} {RESPAWN_WATER_Y} {SPAWN_Z} minecraft:stone"),
            ("水池右壁", f"execute if block {SPAWN_X + 1} {RESPAWN_WATER_Y} {SPAWN_Z} minecraft:stone"),
        ]
        ok_all = True
        for name, cmd in checks:
            r = h.cmd(cmd)
            ok = (r or "").strip() == "Test passed"
            ok_all &= ok
            print(f"[verify] {name}: {'OK' if ok else 'FAIL ' + (r or '')[:60]}")
        print(f"[venue] 完成，重生点已设为 ({SPAWN_X}, {GROUND}, {SPAWN_Z})，"
              f"平台 x/z ∈ [{X0},{X1}]，厚 {Y_TOP - Y_BOTTOM + 1} 层")
        return 0 if ok_all else 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
