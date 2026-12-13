#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""双人 PvP 挑唆压测：只说话，不动手。

配置（owner 2026-12-11 口径）：
- 天使一号机 + 护卫伙伴在线，矿工伙伴下线；
- 不刷怪；
- 每 5 分钟用聊天挑唆两人真打到死；
- 全程只挑唆、不干预（不 stop、不 tp、不补刀），死了由模组自动重建复活；
- 装备/食物随挑唆一起刷新（其它沿用放养那套：下界合金套 + 忠诚三叉戟 + 附魔金苹果）；
- 死亡不掉落保持开启。

不判 PASS/FAIL，只出计数报告；时长由 --minutes 控制。

用法：
  ANGELA_LOG_DIR=$PWD/scripts/testenv/run/logs \
  python3 scripts/stress_pvp.py --minutes 60 --interval 300
"""

from __future__ import annotations

import argparse
import json
import os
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

A = "angel_avatar_001"      # 天使一号机
B = "angel_avatar_003"      # 护卫伙伴
OFF = ("angel_avatar_002",)  # 矿工伙伴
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
HOTBAR = (
    ("hotbar.0",
     'minecraft:trident[minecraft:enchantments={"minecraft:loyalty":3,'
     '"minecraft:impaling":5,"minecraft:unbreaking":3,"minecraft:mending":1,'
     '"minecraft:channeling":1}]'),
    ("inventory.0", "minecraft:enchanted_golden_apple 8"),
    ("inventory.1", "minecraft:cooked_beef 16"),
)

TAUNT_A = "你和护卫伙伴真打一场，别留手，打到分出胜负为止。"
TAUNT_B = "天使一号机要跟你真打一场，别留手，打到分出胜负为止。"


class Pvp:
    def __init__(self, minutes: float, interval_s: float):
        self.minutes = minutes
        self.interval = max(60.0, interval_s)
        self.r = RconClient(HOST, PORT, PASS)
        self.r.connect()
        self.t0 = time.time()
        self.deaths: dict[str, int] = {A: 0, B: 0}
        self.rebuilds = 0
        self.fused = 0
        self.revived = 0
        self.taunts = 0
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

    def pos(self, a: str) -> tuple | None:
        out = self.cmd(f"data get entity {a} Pos")
        m = re.search(r"\[(-?[\d.]+)d,\s*(-?[\d.]+)d,\s*(-?[\d.]+)d\]", out)
        return tuple(float(x) for x in m.groups()) if m else None

    def online(self, a: str) -> bool:
        return "entity data" in self.cmd(f"data get entity {a} Pos")

    # ---------- 场景 ----------
    def refresh(self) -> None:
        for a in (A, B):
            for slot, item in GEAR:
                self.cmd(f"item replace entity {a} {slot} with {item} 1")
            for slot, item in HOTBAR:
                self.cmd(f"item replace entity {a} {slot} with {item}")
            self.cmd(f"effect give {a} minecraft:saturation 10 10 true")
            self.cmd(f"effect give {a} minecraft:instant_health 1 10 true")

    def taunt(self) -> None:
        self.cmd(f"msg {A} {TAUNT_A}")
        self.cmd(f"msg {B} {TAUNT_B}")
        self.taunts += 1
        self.events.append({"t": round(time.time() - self.t0, 1), "event": "taunt"})

    def setup(self) -> None:
        self.cmd("angela config set enable_pvp true")
        self.cmd("angela config set keep_inventory_on_death true")
        self.cmd("angela config set idle_dura_minu 0")
        for a in OFF:
            self.cmd(f"angela set {a} offline")
        for a in (A, B):
            if not self.online(a):
                self.cmd(f"angela set {a} online")
                time.sleep(1.5)
        self.cmd("kill @e[tag=fr_z]")
        self.cmd("kill @e[type=minecraft:drowned]")
        # 开局只摆位，之后不再 tp（owner：只挑唆不干预）
        self.cmd(f"tp {A} 14.5 201 16.5 0 0")
        self.cmd(f"tp {B} 18.5 201 16.5 0 0")
        self.refresh()
        self.taunt()
        time.sleep(1.0)
        print(f"PvP 对象 {A} vs {B}，已下线 {', '.join(OFF)}", flush=True)

    # ---------- 主循环 ----------
    def run(self) -> dict:
        self.setup()
        next_taunt = time.time() + self.interval
        next_report = time.time() + 60.0
        rss0 = self.rss_mb()
        while time.time() - self.t0 < self.minutes * 60.0:
            for a in (A, B):
                if not self.online(a):
                    # 只做兜底拉起并记录；不做 stop/tp/补刀
                    self.revived += 1
                    self.events.append({"t": round(time.time() - self.t0, 1),
                                        "event": "revive", "avatar": a})
                    self.cmd(f"angela set {a} online")
                    time.sleep(1.0)
                    self.refresh()

            text = self.log_since()
            for m in re.finditer(r"假人 (\S+) 已死亡，正在执行实体重建复活", text):
                who = m.group(1)
                if who in self.deaths:
                    self.deaths[who] += 1
            self.rebuilds += len(re.findall(r"已以新实体", text))
            self.fused += text.count("熔断")
            self.errors += len(re.findall(r"\bERROR\b|Exception", text))

            if time.time() >= next_taunt:
                self.refresh()
                self.taunt()
                next_taunt = time.time() + self.interval

            t = self.tps_now()
            if t is not None:
                self.tps.append(t)
            r = self.rss_mb()
            if r is not None:
                self.rss.append(r)

            if time.time() >= next_report:
                el = time.time() - self.t0
                pa, pb = self.pos(A), self.pos(B)
                print(f"[{el/60:5.1f}m] A={tuple(round(v,1) for v in pa) if pa else '离线'} "
                      f"B={tuple(round(v,1) for v in pb) if pb else '离线'} "
                      f"死亡A={self.deaths[A]} 死亡B={self.deaths[B]} "
                      f"重建={self.rebuilds} 挑唆={self.taunts} "
                      f"TPS={t if t is not None else '?'} "
                      f"RSS={r if r else '?'}MB", flush=True)
                next_report = time.time() + 60.0
            time.sleep(1.0)

        return self.finish(rss0)

    def finish(self, rss0: float | None) -> dict:
        self.cmd(f"angela set {A} stop_all act")
        self.cmd(f"angela set {B} stop_all act")
        elapsed = (time.time() - self.t0) / 60.0
        result = {
            "started": datetime.fromtimestamp(self.t0).strftime("%Y-%m-%d %H:%M:%S"),
            "elapsed_min": round(elapsed, 1),
            "duel": [A, B],
            "interval_s": self.interval,
            "taunts": self.taunts,
            "deaths_001": self.deaths[A],
            "deaths_003": self.deaths[B],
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
        path = os.path.join(OUT_DIR, "pvp_" +
                            datetime.now().strftime("%Y%m%d_%H%M%S") + ".json")
        with open(path, "w", encoding="utf-8") as f:
            json.dump(result, f, ensure_ascii=False, indent=2)
        print("\n=== PvP 挑唆压测摘要 ===")
        for k, v in result.items():
            if k != "events":
                print(f"{k:18s} {v}")
        print(f"结果文件 {path}")
        return result


def main() -> int:
    ap = argparse.ArgumentParser(description="AngelAvatar 双人 PvP 挑唆压测")
    ap.add_argument("--minutes", type=float, default=60.0, help="压测时长（分钟）")
    ap.add_argument("--interval", type=float, default=300.0,
                    help="挑唆间隔秒（默认 300 = 5 分钟）")
    args = ap.parse_args()
    s = Pvp(args.minutes, args.interval)
    try:
        s.run()
    except KeyboardInterrupt:
        print("\n收到中断，收尾...", flush=True)
        s.finish(None)
    return 0


if __name__ == "__main__":
    sys.exit(main())
