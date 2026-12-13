#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""放养压测（free-range soak）：只留天使一号机在线，任其自走自打，定时补装备和刷怪。

和 stress_combat 的区别：
- 只放养一个假人（其余走模组内置下线命令下线）；
- 不维持怪的数量，固定每 `--interval` 秒刷一只，看它自己处理；
- 每 `--interval` 秒刷新一次装备、食物、回血。

不判 PASS/FAIL，只出计数报告；时长由 `--minutes` 控制。

用法：
  ANGELA_LOG_DIR=$PWD/scripts/testenv/run/logs \
  python3 scripts/stress_freerange.py --minutes 60 --interval 300
"""

from __future__ import annotations

import argparse
import json
import math
import os
import random
import re
import subprocess
import sys
import time
from datetime import datetime

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "scripts"))
from acceptance_chat import RconClient  # noqa: E402

HOST, PORT, PASS = "127.0.0.1", 25575, "angelavatar_test"
LOG_DIR = os.environ.get("ANGELA_LOG_DIR") or os.path.join(ROOT, "run", "logs")
DEBUG_LOG = os.path.join(LOG_DIR, "debug.log")
OUT_DIR = os.path.join(ROOT, "run", "soak")
PID_FILE = os.path.join(ROOT, "scripts", "testenv", "server.pid")

KEEP = "angel_avatar_001"
OFFLINE = ("angel_avatar_002",)
TAG = "fr_z"
# 满配：下界合金套 + 忠诚三叉戟；附魔金苹果单独在 refresh 里发
GEAR = (
    ("armor.head",
     'minecraft:netherite_helmet[minecraft:enchantments={"minecraft:protection":4,'
     '"minecraft:unbreaking":3,"minecraft:mending":1,"minecraft:respiration":3}]'),
    ("armor.chest",
     'minecraft:netherite_chestplate[minecraft:enchantments={"minecraft:protection":4,'
     '"minecraft:unbreaking":3,"minecraft:mending":1,"minecraft:thorns":3}]'),
    ("armor.legs",
     'minecraft:netherite_leggings[minecraft:enchantments={"minecraft:protection":4,'
     '"minecraft:unbreaking":3,"minecraft:mending":1}]'),
    ("armor.feet",
     'minecraft:netherite_boots[minecraft:enchantments={"minecraft:protection":4,'
     '"minecraft:unbreaking":3,"minecraft:mending":1,'
     '"minecraft:feather_falling":4}]'),
)

# 模组把假人主手锁死在快捷栏第 0 格（HandItemSwitcher，selectedSlot=0），
# 所以武器必须放 hotbar.0，放 weapon.mainhand 不生效。
HOTBAR = (
    ("hotbar.0",
     'minecraft:trident[minecraft:enchantments={"minecraft:loyalty":3,'
     '"minecraft:impaling":5,"minecraft:unbreaking":3,"minecraft:mending":1,'
     '"minecraft:channeling":1}]'),
    # 食物放背包格：假人进食时会把主手物品换到食物格，若食物在手部
    # 槽位，下一次刷新会把它顶掉（实测三叉戟 12 秒就没了）
    ("inventory.0", "minecraft:enchanted_golden_apple 8"),
    ("inventory.1", "minecraft:cooked_beef 16"),
)
# 平台范围（与 build_venue 一致），刷怪别掉出去
X_MIN, X_MAX, Z_MIN, Z_MAX = -6.0, 45.0, -6.0, 45.0

# 随机刷怪池：MC 非 boss 敌对生物，剔除飞行怪（幻翼/恶魂/恼鬼/旋风人/烈焰人）
HOSTILES = [
    "minecraft:zombie", "minecraft:skeleton", "minecraft:creeper",
    "minecraft:spider", "minecraft:cave_spider", "minecraft:husk",
    "minecraft:stray", "minecraft:bogged", "minecraft:drowned",
    "minecraft:zombie_villager", "minecraft:pillager", "minecraft:vindicator",
    "minecraft:evoker", "minecraft:witch", "minecraft:slime",
    "minecraft:magma_cube", "minecraft:wither_skeleton", "minecraft:piglin",
    "minecraft:zombified_piglin", "minecraft:zoglin", "minecraft:hoglin",
    "minecraft:silverfish", "minecraft:endermite", "minecraft:guardian",
    "minecraft:shulker", "minecraft:ravager",
]


class FreeRange:
    def __init__(self, minutes: float, interval_s: float, per_cycle: int = 2):
        self.minutes = minutes
        self.interval = max(30.0, interval_s)
        self.per_cycle = max(1, per_cycle)
        self.r = RconClient(HOST, PORT, PASS)
        self.r.connect()
        self.t0 = time.time()
        self.deaths = 0
        self.rebuilds = 0
        self.fused = 0
        self.revived = 0
        self.monsters = 0
        self.tps: list[float] = []
        self.rss: list[float] = []
        self.errors = 0
        self.events: list[dict] = []
        self._mark = self._log_size()

    # ---------- 基础 ----------
    def cmd(self, command: str) -> str:
        try:
            return self.r.command(command) or ""
        except Exception:  # noqa: BLE001
            try:
                self.r.close()
            except Exception:  # noqa: BLE001
                pass
            try:
                self.r.connect()
                return self.r.command(command) or ""
            except Exception:  # noqa: BLE001
                return ""

    def _log_size(self) -> int:
        try:
            return os.path.getsize(DEBUG_LOG)
        except OSError:
            return 0

    def log_since(self) -> str:
        try:
            size = os.path.getsize(DEBUG_LOG)
        except OSError:
            return ""
        if size < self._mark:
            self._mark = 0
        with open(DEBUG_LOG, "r", encoding="utf-8", errors="replace") as f:
            f.seek(self._mark)
            text = f.read()
        self._mark = size
        return text

    def tps_now(self) -> float | None:
        m = re.search(r"Overworld:\s*([\d.]+)\s*TPS", self.cmd("neoforge tps"))
        return float(m.group(1)) if m else None

    def rss_mb(self) -> float | None:
        try:
            pid = int(open(PID_FILE).read().strip())
            out = subprocess.run(["ps", "-o", "rss=", "-p", str(pid)],
                                 capture_output=True, text=True, timeout=5).stdout
            return round(int(out.strip()) / 1024.0, 1) if out.strip() else None
        except Exception:  # noqa: BLE001
            return None

    def online(self, a: str) -> bool:
        return "entity data" in self.cmd(f"data get entity {a} Pos")

    def pos(self, a: str) -> tuple | None:
        out = self.cmd(f"data get entity {a} Pos")
        m = re.search(r"\[(-?[\d.]+)d,\s*(-?[\d.]+)d,\s*(-?[\d.]+)d\]", out)
        return tuple(float(x) for x in m.groups()) if m else None

    # ---------- 场景 ----------
    def setup(self) -> None:
        self.cmd("angela config set enable_pvp false")
        self.cmd("angela config set keep_inventory_on_death true")
        self.cmd("angela config set idle_dura_minu 0")
        for a in OFFLINE:
            self.cmd(f"angela set {a} offline")
        if not self.online(KEEP):
            self.cmd(f"angela set {KEEP} online")
            time.sleep(1.5)
        self.cmd(f"kill @e[tag={TAG}]")
        self.refresh()
        self.spawn_monsters(self.per_cycle)   # 开局先放一批，之后每 interval 一批
        time.sleep(1.0)
        print(f"放养对象 {KEEP}，已下线 {', '.join(OFFLINE)}", flush=True)

    def refresh(self) -> None:
        for slot, item in GEAR:
            self.cmd(f"item replace entity {KEEP} {slot} with {item} 1")
        for slot, item in HOTBAR:
            self.cmd(f"item replace entity {KEEP} {slot} with {item}")
        self.cmd(f"effect give {KEEP} minecraft:saturation 10 10 true")
        self.cmd(f"effect give {KEEP} minecraft:instant_health 1 10 true")

    def spawn_monsters(self, n: int) -> None:
        for _ in range(max(0, n)):
            self.spawn_monster()

    def spawn_monster(self) -> None:
        p = self.pos(KEEP) or (16.0, 201.0, 16.0)
        ang = random.uniform(0, math.tau)
        rad = random.uniform(5.0, 9.0)
        x = min(max(p[0] + rad * math.cos(ang), X_MIN), X_MAX)
        z = min(max(p[2] + rad * math.sin(ang), Z_MIN), Z_MAX)
        mob = random.choice(HOSTILES)
        self.cmd(f"summon {mob} {x:.1f} 201 {z:.1f} "
                 f'{{Tags:["{TAG}"],PersistenceRequired:1b}}')
        self.monsters += 1
        self.events.append({"t": round(time.time() - self.t0, 1),
                            "event": "spawn", "mob": mob.split(":")[1],
                            "at": [round(x, 1), round(z, 1)]})

    def monster_count(self) -> int:
        self.cmd("scoreboard objectives add frcount dummy")
        self.cmd("scoreboard players set #m frcount 0")
        self.cmd(f"execute as @e[tag={TAG}] run scoreboard players add #m frcount 1")
        m = re.search(r"has (\d+)", self.cmd("scoreboard players get #m frcount"))
        return int(m.group(1)) if m else 0

    # ---------- 主循环 ----------
    def run(self) -> dict:
        self.setup()
        next_refresh = time.time() + self.interval
        next_report = time.time() + 60.0
        rss0 = self.rss_mb()
        while time.time() - self.t0 < self.minutes * 60.0:
            if not self.online(KEEP):
                self.revived += 1
                self.events.append({"t": round(time.time() - self.t0, 1),
                                    "event": "revive"})
                self.cmd(f"angela set {KEEP} online")
                time.sleep(1.5)
                self.refresh()

            text = self.log_since()
            self.deaths += len(re.findall(
                r"假人 \S+ 已死亡，正在执行实体重建复活", text))
            self.rebuilds += len(re.findall(r"已以新实体", text))
            self.fused += text.count("熔断")
            self.errors += len(re.findall(r"\bERROR\b|Exception", text))

            if time.time() >= next_refresh:
                self.refresh()
                self.spawn_monsters(self.per_cycle)
                next_refresh = time.time() + self.interval

            t = self.tps_now()
            if t is not None:
                self.tps.append(t)
            r = self.rss_mb()
            if r is not None:
                self.rss.append(r)

            if time.time() >= next_report:
                el = time.time() - self.t0
                p = self.pos(KEEP)
                print(f"[{el/60:5.1f}m] 在线={self.online(KEEP)} "
                      f"位置={tuple(round(v,1) for v in p) if p else '?'} "
                      f"死亡={self.deaths} 重建={self.rebuilds} 刷怪={self.monsters} "
                      f"TPS={t if t is not None else '?'} "
                      f"RSS={r if r else '?'}MB", flush=True)
                next_report = time.time() + 60.0
            time.sleep(1.0)

        return self.finish(rss0)

    def finish(self, rss0: float | None) -> dict:
        self.cmd(f"kill @e[tag={TAG}]")
        self.cmd(f"angela set {KEEP} stop_all act")
        self.cmd(f"effect give {KEEP} minecraft:instant_health 1 10 true")
        elapsed = (time.time() - self.t0) / 60.0
        result = {
            "started": datetime.fromtimestamp(self.t0).strftime("%Y-%m-%d %H:%M:%S"),
            "elapsed_min": round(elapsed, 1),
            "avatar": KEEP,
            "interval_s": self.interval,
            "mob": "random_nonboss",
            "per_cycle": self.per_cycle,
            "monsters_spawned": self.monsters,
            "deaths": self.deaths,
            "rebuilds": self.rebuilds,
            "fused": self.fused,
            "revived_offline": self.revived,
            "log_errors": self.errors,
            "tps_min": min(self.tps) if self.tps else None,
            "tps_avg": round(sum(self.tps) / len(self.tps), 2) if self.tps else None,
            "rss_mb_start": rss0,
            "rss_mb_end": self.rss[-1] if self.rss else None,
            "rss_mb_max": max(self.rss) if self.rss else None,
            "events": self.events[:80],
        }
        os.makedirs(OUT_DIR, exist_ok=True)
        path = os.path.join(OUT_DIR, "freerange_" +
                            datetime.now().strftime("%Y%m%d_%H%M%S") + ".json")
        with open(path, "w", encoding="utf-8") as f:
            json.dump(result, f, ensure_ascii=False, indent=2)
        print("\n=== 放养压测摘要 ===")
        for k, v in result.items():
            if k != "events":
                print(f"{k:18s} {v}")
        print(f"结果文件 {path}")
        return result


def main() -> int:
    ap = argparse.ArgumentParser(description="AngelAvatar 放养压测")
    ap.add_argument("--minutes", type=float, default=60.0, help="压测时长（分钟）")
    ap.add_argument("--interval", type=float, default=300.0,
                    help="补给+刷怪间隔秒（默认 300 = 5 分钟）")
    ap.add_argument("--per-cycle", type=int, default=2,
                    help="每 5 分钟刷几只怪（默认 2）")
    args = ap.parse_args()
    s = FreeRange(args.minutes, args.interval, args.per_cycle)
    try:
        s.run()
    except KeyboardInterrupt:
        print("\n收到中断，收尾...", flush=True)
        s.finish(None)
    return 0


if __name__ == "__main__":
    sys.exit(main())
