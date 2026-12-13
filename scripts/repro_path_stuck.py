#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""寻路卡死复现（回放 2026-12-11 11:55 现场）。

场景见 docs/reports/产品缺陷修复清单-20261211.md §3：
S1 贴南围栏横移 / S2 西南角脱困 / S3 缺口外侧目标 / S4 贴墙斜穿 /
S5 失败后重试 / S6 低血逃跑撞栏。

只做复现和取证，不判 PASS/FAIL，结果写 run/soak/repro_path_<ts>.jsonl。

用法（测试服在跑、假人在线时）：
  ANGELA_LOG_DIR=$PWD/scripts/testenv/run/logs \
  python3 scripts/repro_path_stuck.py --keys S1,S2,S3,S4,S5,S6
"""

from __future__ import annotations

import argparse
import json
import math
import os
import sys
import time
from datetime import datetime

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "scripts"))
from acceptance_chat import RconClient  # noqa: E402

HOST, PORT, PASS = "127.0.0.1", 25575, "angelavatar_test"
OUT_DIR = os.path.join(ROOT, "run", "soak")
AVATAR = "angel_avatar_001"
POLL = 0.5
STUCK_WINDOW = 3.0      # 连续这么久位移 < 0.1 格就算卡死
MAX_WAIT = 20.0         # 单场景观察上限


class Repro:
    def __init__(self):
        self.r = RconClient(HOST, PORT, PASS)
        self.r.connect()
        self.ts = datetime.now().strftime("%Y%m%d_%H%M%S")
        os.makedirs(OUT_DIR, exist_ok=True)
        self.path = os.path.join(OUT_DIR, f"repro_path_{self.ts}.jsonl")

    def cmd(self, command: str) -> str:
        try:
            return self.r.command(command) or ""
        except Exception:  # noqa: BLE001
            try:
                self.r.close()
                self.r.connect()
                return self.r.command(command) or ""
            except Exception:  # noqa: BLE001
                return ""

    def pos(self) -> tuple | None:
        import re
        out = self.cmd(f"data get entity {AVATAR} Pos")
        m = re.search(r"\[(-?[\d.]+)d,\s*(-?[\d.]+)d,\s*(-?[\d.]+)d\]", out)
        return tuple(float(x) for x in m.groups()) if m else None

    def online(self) -> bool:
        return self.pos() is not None

    def move_state(self) -> str:
        import re
        out = self.cmd(f"angela set {AVATAR} move status")
        m = re.search(r"state=(\w+)", out)
        return m.group(1) if m else "?"

    def reset(self, x: float, y: float, z: float, heal: bool = True) -> None:
        self.cmd(f"angela set {AVATAR} stop_all act")
        time.sleep(0.6)
        if not self.online():
            self.cmd(f"angela set {AVATAR} online")
            time.sleep(1.5)
        if heal:
            self.cmd(f"effect give {AVATAR} minecraft:instant_health 1 10 true")
        self.cmd(f"tp {AVATAR} {x} {y} {z} 0 0")
        time.sleep(0.8)

    def run_move(self, name: str, sx, sy, sz, tx, ty, tz,
                 low_hp: bool = False) -> dict:
        self.reset(sx, sy, sz, heal=not low_hp)
        if low_hp:
            # 压到 4 点血再强制 move，看低血/疾跑下是否更容易卡死
            self.cmd(f"data merge entity {AVATAR} {{Health:4.0f}}")
            time.sleep(0.3)
        start = self.pos()
        t0 = time.time()
        self.cmd(f"angela set {AVATAR} move act x={tx} y={ty} z={tz}")
        last = start
        still = 0.0
        moved = 0.0
        peak = start
        while time.time() - t0 < MAX_WAIT:
            time.sleep(POLL)
            p = self.pos()
            if p is None:
                break
            d = math.dist(p, last or p)
            moved += d
            if d < 0.1:
                still += POLL
            else:
                still = 0.0
            last, peak = p, p
            if still >= STUCK_WINDOW:
                break
        elapsed = time.time() - t0
        end = self.pos()
        reached = end is not None and math.dist(end, (tx, ty, tz)) <= 3.0
        result = {
            "scene": name,
            "start": start,
            "target": [tx, ty, tz],
            "end": end,
            "elapsed_s": round(elapsed, 1),
            "moved_blocks": round(moved, 2),
            # 到达目标后本来就会停，不算卡死
            "stuck": still >= STUCK_WINDOW and not reached,
            "reached": reached,
            "move_state": self.move_state(),
            "time": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
        }
        self.cmd(f"angela set {AVATAR} stop_all act")
        print(json.dumps(result, ensure_ascii=False), flush=True)
        with open(self.path, "a", encoding="utf-8") as f:
            f.write(json.dumps(result, ensure_ascii=False) + "\n")
        return result

    # ---------- 场景 ----------
    def s1(self):
        return self.run_move("S1 贴南围栏横移", 15.5, 201, -7.1, 23.5, 201, -7.1)

    def s2(self):
        return self.run_move("S2 西南角脱困", -7.1, 201, -7.1, 8.5, 201, 8.5)

    def s3(self):
        return self.run_move("S3 缺口外侧目标", 23.5, 201, -6.1, 23.5, 201, -10)

    def s4(self):
        return self.run_move("S4 贴墙斜穿", 15.5, 201, -7.1, 7.5, 201, 5.5)

    def s5(self):
        # 先复现 S1 的卡死，再原地原样重发一次
        first = self.s1()
        start = self.pos()
        t0 = time.time()
        self.cmd(f"angela set {AVATAR} move act x=23.5 y=201 z=-7.1")
        time.sleep(2.0)
        second_state = self.move_state()
        retry = {"scene": "S5 失败后重试",
                 "after_s1_stuck": first.get("stuck"),
                 "move_state_before_retry": first.get("move_state"),
                 "move_state_after_retry": second_state,
                 "retry_accepted": second_state in ("RUNNING", "IDLE"),
                 "start": start, "time": datetime.now().strftime("%Y-%m-%d %H:%M:%S")}
        self.cmd(f"angela set {AVATAR} stop_all act")
        print(json.dumps(retry, ensure_ascii=False), flush=True)
        with open(self.path, "a", encoding="utf-8") as f:
            f.write(json.dumps(retry, ensure_ascii=False) + "\n")
        return retry

    def s6(self):
        # 不靠 AI 逃跑，直接压到 4 血后强制发 move，沿南围栏横移
        r = self.run_move("S6 低血强制沿栏横移", 15.5, 201, -7.1,
                          30.5, 201, -7.1, low_hp=True)
        self.cmd(f"effect give {AVATAR} minecraft:instant_health 1 10 true")
        return r


def main() -> int:
    ap = argparse.ArgumentParser(description="寻路卡死复现")
    ap.add_argument("--keys", default="S1,S2,S3,S4,S5,S6")
    args = ap.parse_args()
    r = Repro()
    mapping = {"S1": r.s1, "S2": r.s2, "S3": r.s3,
               "S4": r.s4, "S5": r.s5, "S6": r.s6}
    for key in [k.strip().upper() for k in args.keys.split(",") if k.strip()]:
        if key not in mapping:
            print(f"跳过未知场景 {key}", flush=True)
            continue
        print(f"=== {key} ===", flush=True)
        try:
            mapping[key]()
        except Exception as e:  # noqa: BLE001
            print(f"{key} 异常：{e}", flush=True)
        time.sleep(1.0)
    print(f"结果 {r.path}", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
