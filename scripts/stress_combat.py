#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""战斗压测（combat soak）：让三个假人一直打怪，固定墙钟时长，死了自动重建。

和拟真组/验收的区别：
- 不判 PASS/FAIL，也不依赖 AI 对话；只维持"持续战斗"这一负载，跑完给计数报告；
- 时间可控：`--minutes N`，到点收工；
- 三个假人同时承压，怪物死了补、假人死了拉起来、装备和食物定时刷新。

前置：
- 测试服已启动（RCON 127.0.0.1:25575 / angelavatar_test），场地已用
  `scripts/build_venue.py` 搭好；
- 日志目录默认 run/logs，测试服从快照启动时用 ANGELA_LOG_DIR 指过去；
- 死亡不掉落会被强制打开（keep_inventory_on_death=true）。

用法：
  ANGELA_LOG_DIR=$PWD/scripts/testenv/run/logs \
  python3 scripts/stress_combat.py --minutes 20 --husks 8
"""

from __future__ import annotations

import argparse
import json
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

AVATARS = ("angel_avatar_001", "angel_avatar_002", "angel_avatar_003")
CENTER = (16.0, 201.0, 16.0)
HUSK_TAG = "stress_z"
GEAR = (
    ("weapon.mainhand", "minecraft:iron_sword"),
    ("armor.head", "minecraft:iron_helmet"),
    ("armor.chest", "minecraft:iron_chestplate"),
    ("armor.legs", "minecraft:iron_leggings"),
    ("armor.feet", "minecraft:iron_boots"),
)


class Stress:
    def __init__(self, minutes: float, husks: int, refresh_s: float = 30.0):
        self.minutes = minutes
        self.husks = husks
        self.refresh_s = refresh_s
        self.r = RconClient(HOST, PORT, PASS)
        self.r.connect()
        self.t0 = time.time()
        self.events: list[dict] = []
        self.deaths = 0
        self.rebuilds = 0
        self.fused = 0
        self.revived = 0
        self.spawned = 0
        self.husk_samples: list[int] = []
        self.tps_samples: list[float] = []
        self.rss_kb: list[int] = []
        self.errors = 0
        self._log_mark = self._log_size()

    # ---------- 基础 ----------
    def cmd(self, command: str) -> str:
        try:
            return self.r.command(command) or ""
        except Exception:  # noqa: BLE001
            # RCON 断链后不自愈，重连一次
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
        if size < self._log_mark:
            self._log_mark = 0
        with open(DEBUG_LOG, "r", encoding="utf-8", errors="replace") as f:
            f.seek(self._log_mark)
            text = f.read()
        self._log_mark = size
        return text

    def tps(self) -> float | None:
        out = self.cmd("neoforge tps")
        m = re.search(r"Overworld:\s*([\d.]+)\s*TPS", out)
        return float(m.group(1)) if m else None

    def rss_mb(self) -> float | None:
        try:
            pid = int(open(PID_FILE).read().strip())
            out = subprocess.run(["ps", "-o", "rss=", "-p", str(pid)],
                                 capture_output=True, text=True, timeout=5).stdout
            return round(int(out.strip()) / 1024.0, 1) if out.strip() else None
        except Exception:  # noqa: BLE001
            return None

    def husk_count(self) -> int:
        self.cmd("scoreboard objectives add stress dummy")
        self.cmd("scoreboard players set #z stress 0")
        self.cmd(f"execute as @e[tag={HUSK_TAG}] run scoreboard players add #z stress 1")
        out = self.cmd("scoreboard players get #z stress")
        m = re.search(r"has (\d+)", out)
        return int(m.group(1)) if m else 0

    # ---------- 场景 ----------
    def setup(self) -> None:
        self.cmd("angela config set enable_pvp false")
        self.cmd("angela config set keep_inventory_on_death true")
        self.cmd("angela config set idle_dura_minu 0")
        self.cmd(f"kill @e[tag={HUSK_TAG}]")
        self.cmd("kill @e[type=minecraft:zombie]")
        for i, a in enumerate(AVATARS):
            self.cmd(f"tp {a} {CENTER[0] - 4 + i * 4} {CENTER[1]} {CENTER[2]} 0 0")
            self.cmd(f"angela set {a} online")
            self.refresh_avatar(a)
        time.sleep(1.0)

    def refresh_avatar(self, a: str) -> None:
        for slot, item in GEAR:
            self.cmd(f"item replace entity {a} {slot} with {item} 1")
        self.cmd(f"item replace entity {a} hotbar.8 with minecraft:cooked_beef 16")
        self.cmd(f"effect give {a} minecraft:saturation 10 10 true")
        self.cmd(f"effect give {a} minecraft:instant_health 1 10 true")

    def spawn_husks(self, n: int) -> None:
        for _ in range(max(0, n)):
            ang = random.uniform(0, 6.283)
            rad = random.uniform(7.0, 11.0)
            x = CENTER[0] + rad * __import__("math").cos(ang)
            z = CENTER[2] + rad * __import__("math").sin(ang)
            self.cmd(
                f"summon minecraft:husk {x:.1f} {CENTER[1]} {z:.1f} "
                f'{{Tags:["{HUSK_TAG}"],PersistenceRequired:1b,'
                f'HandItems:[{{id:"minecraft:iron_sword",Count:1b}},{{}}],'
                f'HandDropChances:[0.0f,0.0f]}}')
            self.spawned += 1

    def ensure_online(self) -> None:
        for a in AVATARS:
            if "entity data" not in self.cmd(f"data get entity {a} Pos"):
                self.revived += 1
                self.events.append({"t": round(time.time() - self.t0, 1),
                                    "event": "revive", "avatar": a})
                self.cmd(f"angela set {a} online")
                time.sleep(0.5)
                self.refresh_avatar(a)

    # ---------- 主循环 ----------
    def run(self) -> dict:
        self.setup()
        next_refresh = time.time() + self.refresh_s
        next_report = time.time() + 60.0
        rss0 = self.rss_mb()
        while time.time() - self.t0 < self.minutes * 60.0:
            self.ensure_online()
            count = self.husk_count()
            self.husk_samples.append(count)
            if count < self.husks:
                self.spawn_husks(min(self.husks - count, 3))

            text = self.log_since()
            # 只数假人死亡，别把任务失败日志里的“目标已死亡、消失”算进去
            self.deaths += len(re.findall(
                r"假人 \S+ 已死亡，正在执行实体重建复活", text))
            self.rebuilds += len(re.findall(r"已以新实体", text))
            if "熔断" in text:
                self.fused += text.count("熔断")
            self.errors += len(re.findall(r"\bERROR\b|Exception", text))

            if time.time() >= next_refresh:
                for a in AVATARS:
                    self.refresh_avatar(a)
                next_refresh = time.time() + self.refresh_s

            t = self.tps()
            if t is not None:
                self.tps_samples.append(t)
            r = self.rss_mb()
            if r is not None:
                self.rss_kb.append(r)

            if time.time() >= next_report:
                el = time.time() - self.t0
                print(f"[{el/60:5.1f}m] 怪={count:2d} 死亡={self.deaths} "
                      f"重建={self.rebuilds} 拉起={self.revived} "
                      f"TPS={t if t is not None else '?'} "
                      f"RSS={r if r else '?'}MB", flush=True)
                next_report = time.time() + 60.0
            time.sleep(1.0)

        return self.finish(rss0)

    def finish(self, rss0: float | None) -> dict:
        self.cmd(f"kill @e[tag={HUSK_TAG}]")
        for a in AVATARS:
            self.cmd(f"angela set {a} stop_all act")
            self.cmd(f"effect give {a} minecraft:instant_health 1 10 true")
        elapsed = time.time() - self.t0
        result = {
            "started": datetime.fromtimestamp(self.t0).strftime("%Y-%m-%d %H:%M:%S"),
            "elapsed_min": round(elapsed / 60.0, 1),
            "husks_target": self.husks,
            "husk_samples_avg": round(sum(self.husk_samples) / max(1, len(self.husk_samples)), 2),
            "spawned": self.spawned,
            "deaths": self.deaths,
            "rebuilds": self.rebuilds,
            "fused": self.fused,
            "revived_offline": self.revived,
            "log_errors": self.errors,
            "tps_min": min(self.tps_samples) if self.tps_samples else None,
            "tps_avg": round(sum(self.tps_samples) / len(self.tps_samples), 2) if self.tps_samples else None,
            "rss_mb_start": rss0,
            "rss_mb_end": self.rss_kb[-1] if self.rss_kb else None,
            "rss_mb_max": max(self.rss_kb) if self.rss_kb else None,
            "events": self.events[:50],
        }
        os.makedirs(OUT_DIR, exist_ok=True)
        path = os.path.join(OUT_DIR, "combat_" + datetime.now().strftime("%Y%m%d_%H%M%S") + ".json")
        with open(path, "w", encoding="utf-8") as f:
            json.dump(result, f, ensure_ascii=False, indent=2)
        print("\n=== 战斗压测摘要 ===")
        for k, v in result.items():
            if k != "events":
                print(f"{k:18s} {v}")
        print(f"结果文件 {path}")
        return result


def main() -> int:
    ap = argparse.ArgumentParser(description="AngelAvatar 战斗压测")
    ap.add_argument("--minutes", type=float, default=20.0, help="压测时长（分钟）")
    ap.add_argument("--husks", type=int, default=2, help="同时维持的怪数量（默认 2，三个假人打两个怪）")
    ap.add_argument("--refresh", type=float, default=30.0, help="装备/食物刷新间隔秒")
    args = ap.parse_args()
    s = Stress(args.minutes, args.husks, args.refresh)
    try:
        s.run()
    except KeyboardInterrupt:
        print("\n收到中断，收尾...", flush=True)
        s.finish(None)
    return 0


if __name__ == "__main__":
    sys.exit(main())
