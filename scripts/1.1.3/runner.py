#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""1.1.3 套件 · 执行器：选例、超时、清场、汇总、JSONL。"""
from __future__ import annotations

import json
import os
import signal
import time
import traceback
from typing import Optional

import core
import venue
from core import (AVATAR, AVATARS, CASES, BY_KEY, Outcome, bad, manual, weak,
                  MOCK_PORT_DEFAULT, mock_url, models_point_to_mock, OUT_DIR)

STATUS_ORDER = ("PASS", "FAIL", "CHECK", "MANUAL")


class CaseTimeout(Exception):
    pass


class Runner:
    def __init__(self, harness, cases: list, jsonl_path: str = "",
                 timeout: float = 120.0, verbose: bool = False):
        self.h = harness
        self.cases = cases
        self.timeout = timeout
        self.verbose = verbose
        self.results: list[dict] = []
        self.started = time.time()
        self.jsonl_path = jsonl_path or os.path.join(
            OUT_DIR, f"results_{time.strftime('%Y%m%d_%H%M%S')}.jsonl")
        os.makedirs(os.path.dirname(self.jsonl_path), exist_ok=True)
        self._jsonl = open(self.jsonl_path, "a", encoding="utf-8")

    # ------------------------------------------------------------------
    def close(self) -> None:
        try:
            self._jsonl.close()
        except OSError:
            pass

    def _run_one(self, case) -> Outcome:
        """带硬超时执行一条用例；超时按 CHECK 记（不判 FAIL，避免卡死时误报漏）。"""
        def _alarm(signum, frame):      # noqa: ARG001
            raise CaseTimeout(f"用例 {case.key} 超过 {self.timeout:.0f}s")

        old = signal.signal(signal.SIGALRM, _alarm)
        signal.setitimer(signal.ITIMER_REAL, self.timeout)
        try:
            out = case.func(self.h)
        except CaseTimeout as exc:
            return weak(f"超时：{exc}（先看日志/桥接帧再决定是脚本卡住还是被测行为卡住）")
        except Exception as exc:        # noqa: BLE001
            tb = traceback.format_exc(limit=4)
            return bad(f"脚本异常：{exc!r}", [tb.strip().splitlines()[-1]])
        finally:
            signal.setitimer(signal.ITIMER_REAL, 0)
            signal.signal(signal.SIGALRM, old)
        if not isinstance(out, Outcome):
            return bad(f"用例返回了非 Outcome 值：{out!r}")
        return out

    def _cleanup(self, case) -> list:
        notes = []
        try:
            self.h.stop_all()
        except Exception:               # noqa: BLE001
            pass
        try:
            notes = venue.repair(self.h)
        except Exception as exc:        # noqa: BLE001
            notes.append(f"repair 失败: {exc!r}")
        if case.needs and "bridge" in case.needs and self.h.mock is not None:
            try:
                self.h.mock.policy(AVATAR, "normal")
            except Exception:           # noqa: BLE001
                pass
        return notes

    def run(self) -> list:
        total = len(self.cases)
        for idx, case in enumerate(self.cases, 1):
            venue.reset(self.h)
            t0 = time.time()
            out = self._run_one(case)
            elapsed = time.time() - t0
            repairs = self._cleanup(case)
            rec = {
                "key": case.key,
                "item": case.item,
                "title": case.title,
                "status": out.status,
                "detail": out.detail,
                "evidence": out.evidence[:8],
                "repairs": repairs,
                "seconds": round(elapsed, 2),
                "ts": time.strftime("%Y-%m-%dT%H:%M:%S"),
            }
            self.results.append(rec)
            try:
                self._jsonl.write(json.dumps(rec, ensure_ascii=False) + "\n")
                self._jsonl.flush()
            except OSError:
                pass
            self._print_case(idx, total, rec)
        return self.results

    # ------------------------------------------------------------------
    def _print_case(self, idx: int, total: int, rec: dict) -> None:
        mark = {"PASS": "✔", "FAIL": "✘", "CHECK": "?", "MANUAL": "-"}[rec["status"]]
        print(f"[{idx:02d}/{total}] {mark} {rec['key']:4} {rec['status']:6} "
              f"{rec['title']}  ({rec['seconds']:.1f}s)", flush=True)
        if rec["status"] != "PASS" or self.verbose:
            print(f"        {rec['detail']}", flush=True)
            for ev in rec["evidence"][:4]:
                print(f"        · {ev}", flush=True)
        if rec["repairs"]:
            print(f"        [修复] {'; '.join(rec['repairs'])}", flush=True)

    def summary(self) -> str:
        counts = {s: 0 for s in STATUS_ORDER}
        for r in self.results:
            counts[r["status"]] = counts.get(r["status"], 0) + 1
        lines = ["", "=" * 72, "1.1.3 修复验收摘要", "-" * 72]
        lines.append(f"用例 {len(self.results)} 条，用时 {time.time() - self.started:.0f}s："
                     + "  ".join(f"{s}={counts[s]}" for s in STATUS_ORDER))
        fails = [r for r in self.results if r["status"] == "FAIL"]
        checks = [r for r in self.results if r["status"] == "CHECK"]
        manuals = [r for r in self.results if r["status"] == "MANUAL"]
        if fails:
            lines.append("")
            lines.append("FAIL（对应修复项的验收未通过）：")
            for r in fails:
                lines.append(f"  ✘ {r['key']} [{r['item']}] {r['title']}")
                lines.append(f"      {r['detail']}")
        if checks:
            lines.append("")
            lines.append("CHECK（没测出问题或前置不足，结论不可靠）：")
            for r in checks:
                lines.append(f"  ? {r['key']} [{r['item']}] {r['detail']}")
        if manuals:
            lines.append("")
            lines.append("MANUAL（需真人/插件/目视，脚本不下结论）：")
            for r in manuals:
                lines.append(f"  - {r['key']} [{r['item']}] {r['detail']}")
        lines.append("")
        lines.append(f"JSONL: {self.jsonl_path}")
        lines.append("=" * 72)
        return "\n".join(lines)


# ---------------------------------------------------------------------------
# 选例 / 预检
# ---------------------------------------------------------------------------
def select_cases(keys: str = "", exclude: str = "", safe_only: bool = False,
                 no_bridge: bool = False, item: str = "") -> list:
    chosen = list(CASES)
    if keys:
        want = [k.strip().upper() for k in keys.split(",") if k.strip()]
        unknown = [k for k in want if k not in BY_KEY]
        if unknown:
            raise SystemExit(f"未知用例 key: {','.join(unknown)}（--list 看清单）")
        chosen = [BY_KEY[k] for k in want]
    if item:
        chosen = [c for c in chosen if c.item.upper() == item.strip().upper()]
    if exclude:
        drop = {k.strip().upper() for k in exclude.split(",") if k.strip()}
        chosen = [c for c in chosen if c.key not in drop]
    if safe_only:
        chosen = [c for c in chosen if not c.destructive]
    if no_bridge:
        chosen = [c for c in chosen if "bridge" not in c.needs]
    return chosen


def preflight(h, need_bridge: bool, mock) -> dict:
    """连 RCON、拉起假人、确认 mock/桥接接线；返回环境事实供用例和摘要用。"""
    info = {"rcon": False, "avatars": [], "real_players": [], "mock": False,
            "models_to_mock": models_point_to_mock(), "mock_port": MOCK_PORT_DEFAULT}
    for attempt in (1, 2, 3):
        try:
            h.connect()
            info["rcon"] = True
            break
        except Exception as exc:        # noqa: BLE001
            print(f"[预检] RCON 连接失败（第 {attempt}/3 次）：{exc}", flush=True)
            time.sleep(3.0)
    if not info["rcon"]:
        return info
    info["avatars"] = h.ensure_avatars()
    info["real_players"] = h.real_players()
    if need_bridge and mock is not None:
        info["mock"] = mock.alive()
        # Harness 构造时先挂了 mock 对象；桩没起来时必须清掉，否则用例会直接
        # 调控制口抛 MockUnavailable（V22 踩过）。
        h.mock = mock if info["mock"] else None
    return info


def print_env(info: dict, need_bridge: bool = False) -> None:
    print("[预检] RCON 已连；假人：" + ("全部在线" if not info["avatars"]
                                     else f"本次补上线 {','.join(info['avatars'])}"),
          flush=True)
    print(f"[预检] 真人玩家：{info['real_players'] or '无（V08 PvP 用例会记 MANUAL）'}",
          flush=True)
    if info["mock"]:
        print(f"[预检] 假 AstrBot 控制口在线（WS :{info['mock_port']}）", flush=True)
    elif not need_bridge:
        print("[预检] 本轮没有桥接类用例，不需要 mock。", flush=True)
    elif info["models_to_mock"]:
        print("[预检] models.yml 已指向 mock，但控制口未响应——bridge_mock.py 没起？",
              flush=True)
    else:
        print("[预检] 未接入 mock：models.yml 的 astrbot_url 不是 "
              f"{mock_url(info['mock_port'])}；bridge 类用例会记 MANUAL。"
              "接入方法见 README「桥接类用例怎么跑」。", flush=True)


def cleanup_bridge(h) -> None:
    """跑完把策略恢复 normal 并让桥接重连，别把假人留在异常鉴权状态。"""
    if h.mock is None:
        return
    for av in AVATARS:
        try:
            h.mock.policy(av, "normal")
        except Exception:               # noqa: BLE001
            pass
    try:
        h.cmd(f"angela set {AVATAR} bridge reconnect")
    except Exception:                   # noqa: BLE001
        pass
