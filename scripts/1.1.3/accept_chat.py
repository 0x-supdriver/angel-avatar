#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""1.1.3 客户端验收 · 聊天栏驱动版（进度由玩家控制）

和 `scripts/acceptance_chat.py` 同一套交互，只是底层跑的是 1.1.3 的
N1–N19 验收用例（`scripts/1.1.3/cases_*.py`）：

玩家在游戏聊天栏输入：
  1      运行下一项
  2      重测当前项
  #n     跳到第 n 项并运行（n 从 1 开始）
  0/list 重新显示列表
  skip   跳过当前项
  stop   停止假人全部任务（不退出脚本）
  help   帮助
  quit   退出（打印本次汇总）

用法：
  python3 scripts/1.1.3/accept_chat.py --player Dev
  python3 scripts/1.1.3/accept_chat.py --player Dev --keys V16,V20
  python3 scripts/1.1.3/accept_chat.py --player Dev --safe-only
  python3 scripts/1.1.3/accept_chat.py --list
  python3 scripts/1.1.3/accept_chat.py --run V13 --player Dev

说明：
- 默认只收「纯 RCON」用例；桥接类（V01/V04/V06/V07/V10/V11/V12/V14/V17/
  V18/V21/V22）要 `--include-bridge`，且必须先按 README §3.3 把服接到
  bridge_mock 并重启，否则它们会自己记 MANUAL。
- 脚本只走 RCON：不传送玩家、不自动输入聊天热键、不改产品源码。
- 每条用例跑前自动复位场地；跑完走 `repair()`；结果同时写
  `run/1.1.3/results_interactive_<时间>.jsonl`。
- `1` 永远是「跑下一项」，第一项之前 current=-1；中途想重跑用 `2` 或 `#n`。
"""
from __future__ import annotations

import argparse
import json
import os
import queue
import re
import sys
import threading
import time

import core
import runner as R
import venue
from acceptance_chat import parse_chat_line

# 让 cases_* 在 import 时完成注册（与 run_113.py 一致）
import cases_param     # noqa: E402,F401
import cases_queue     # noqa: E402,F401
import cases_world     # noqa: E402,F401
import cases_bridge    # noqa: E402,F401
import cases_leak      # noqa: E402,F401
import cases_social    # noqa: E402,F401
import cases_pvp       # noqa: E402,F401

AVATAR = core.AVATAR
ROOT = core.ROOT
LATEST_LOG = core.LATEST_LOG
COLORS = {"PASS": "green", "FAIL": "red", "CHECK": "gold", "MANUAL": "yellow"}


# ---------------------------------------------------------------------------
# 聊天驱动
# ---------------------------------------------------------------------------
class ChatAccept:
    def __init__(self, h: core.Harness, cases: list, player: str, timeout: float):
        self.h = h
        self.cases = cases
        self.player = player
        self.idx = -1
        self.results: list[dict] = []
        self.stop_event = threading.Event()
        self.q: "queue.Queue[tuple[str, str]]" = queue.Queue()
        self.tail_proc = None
        self.started = time.time()
        os.makedirs(core.OUT_DIR, exist_ok=True)
        self.jsonl = os.path.join(
            core.OUT_DIR, f"results_interactive_{time.strftime('%Y%m%d_%H%M%S')}.jsonl")
        self.runner = R.Runner(h, cases, jsonl_path=self.jsonl, timeout=timeout)

    # ---- 聊天输出 ----
    def tell(self, msg: str, color: str = "white") -> None:
        if not self.player:
            return
        payload = json.dumps({"text": msg, "color": color}, ensure_ascii=False)
        self.h.cmd(f"tellraw {self.player} {payload}")

    def title(self, text: str, sub: str = "") -> None:
        if not self.player:
            return
        payload = json.dumps({"text": text, "color": "aqua"}, ensure_ascii=False)
        subp = json.dumps({"text": sub, "color": "gray"}, ensure_ascii=False)
        self.h.cmd(f"title {self.player} title {payload}")
        if sub:
            self.h.cmd(f"title {self.player} subtitle {subp}")

    # ---- 聊天监听 ----
    def start_tail(self) -> None:
        if not os.path.isfile(LATEST_LOG):
            print(f"[警告] 找不到日志 {LATEST_LOG}；聊天指令将不可用。", flush=True)
            return
        self.tail_proc = __import__("subprocess").Popen(
            ["tail", "-F", "-n", "0", LATEST_LOG],
            stdout=__import__("subprocess").PIPE,
            stderr=__import__("subprocess").DEVNULL,
        )

        def reader():
            assert self.tail_proc and self.tail_proc.stdout
            for raw in iter(self.tail_proc.stdout.readline, b""):
                if self.stop_event.is_set():
                    break
                line = raw.decode("utf-8", errors="replace").rstrip("\r\n")
                parsed = parse_chat_line(line)
                if not parsed:
                    continue
                sender, msg = parsed
                if sender.lower().startswith("angel_avatar_") or sender in core.AVATARS:
                    continue
                if self.player and sender.lower() != self.player.lower():
                    continue
                self.q.put((sender, msg))

        threading.Thread(target=reader, name="accept-chat-tail", daemon=True).start()

    def wait_player(self) -> bool:
        while not self.stop_event.is_set():
            real = self.h.real_players()
            if real:
                if not self.player:
                    self.player = real[0]
                if self.player in real:
                    print(f"[就绪] 玩家 {self.player} 在线。", flush=True)
                    return True
            print(f"[等待] 玩家 {self.player or '(自动检测)'} 未在线；上线后自动开始。", flush=True)
            time.sleep(5)
        return False

    # ---- 展示 ----
    def menu(self) -> None:
        cur = (self.cases[self.idx].key if 0 <= self.idx < len(self.cases) else "未开始")
        self.tell("\n".join([
            "AngelAvatar 1.1.3 修复验收",
            f"共 {len(self.cases)} 项，当前: {cur}",
            "1=下一项 | 2=重测当前 | #n=跳到第n项",
            "0=列表 | skip=跳过 | stop=停任务 | help=帮助 | quit=退出",
        ]), "aqua")

    def list_cases(self) -> None:
        lines = ["当前批次："]
        for i, c in enumerate(self.cases, 1):
            lines.append(f"{i}. {c.key} {c.title}")
        lines.append("1=下一项 2=重测 #n=跳转")
        msg = "\n".join(lines)
        self.tell(msg, "aqua")
        for line in lines:
            print(line, flush=True)

    # ---- 执行 ----
    def run_case(self, pos: int) -> None:
        if pos < 0 or pos >= len(self.cases):
            self.tell(f"没有第 {pos + 1} 项；当前批次共 {len(self.cases)} 项。", "red")
            return
        self.idx = pos
        case = self.cases[pos]
        self.tell(f"【{case.key}】{case.title}\n{case.steps}\n"
                  "看客户端效果；1=下一项 2=重测 #n=跳转", "yellow")
        print(f"\n=== [{pos + 1}/{len(self.cases)}] {case.key} {case.title} ===", flush=True)
        print(f"    {case.steps}", flush=True)
        t0 = time.time()
        try:
            venue.reset(self.h)
            out = self.runner._run_one(case)
            elapsed = time.time() - t0
            repairs = self.runner._cleanup(case)
        except Exception as exc:            # noqa: BLE001
            out = core.bad(f"脚本异常：{exc!r}")
            elapsed = time.time() - t0
            repairs = []
        label = out.status
        detail = out.detail
        rec = {
            "time": time.strftime("%Y-%m-%dT%H:%M:%S"),
            "key": case.key, "item": case.item, "title": case.title,
            "status": label, "detail": detail, "evidence": out.evidence[:8],
            "repairs": repairs, "seconds": round(elapsed, 2),
        }
        self.results.append(rec)
        try:
            with open(self.jsonl, "a", encoding="utf-8") as f:
                f.write(json.dumps(rec, ensure_ascii=False) + "\n")
        except OSError:
            pass
        msg = f"[{label}] {case.key} · {detail}（{elapsed:.1f}s）"
        self.tell(msg, COLORS.get(label, "white"))
        print(msg, flush=True)
        if label in ("FAIL", "CHECK") and case.fix:
            print(f"    期望：{case.fix}", flush=True)
            self.tell(f"期望：{case.fix}"[:400], "gray")

    def next_case(self) -> None:
        if self.idx + 1 >= len(self.cases):
            self.tell("本批次已跑完。输入 #n 可重跑某一项，或 quit 退出看汇总。", "green")
            return
        self.run_case(self.idx + 1)

    def retest(self) -> None:
        if self.idx < 0:
            self.next_case()
        else:
            self.run_case(self.idx)

    def skip(self) -> None:
        if self.idx + 1 >= len(self.cases):
            self.tell("已经是最后一项。", "yellow")
            return
        self.idx += 1
        self.tell(f"已跳过，当前第 {self.idx + 1} 项：{self.cases[self.idx].key}", "yellow")

    # ---- 主循环 ----
    def loop(self) -> None:
        self.menu()
        while not self.stop_event.is_set():
            try:
                _, msg = self.q.get(timeout=0.5)
            except queue.Empty:
                continue
            text = msg.strip()
            low = text.lower()
            print(f"[CHAT] {text!r}", flush=True)
            if low in ("1", "next", "n"):
                self.next_case()
            elif low in ("2", "retest", "r"):
                self.retest()
            elif text == "0" or low in ("list", "menu", "?"):
                self.list_cases()
            elif low == "help":
                self.tell("1=下一项 2=重测 #n=第n项 0=列表 skip=跳过 stop=停任务 quit=退出", "aqua")
            elif low == "skip":
                self.skip()
            elif low == "stop":
                self.h.cmd(f"angela set {AVATAR} stop_all act")
                self.tell("已停止假人全部任务。", "yellow")
            elif low in ("quit", "exit", "q"):
                self.tell("退出验收，汇总见控制台。", "aqua")
                break
            elif text.startswith("#"):
                num = text[1:].strip()
                if num.isdigit():
                    self.run_case(int(num) - 1)
                else:
                    self.tell("用法：#3", "red")
            else:
                self.tell("未知指令；输入 0 看列表，help 看帮助。", "gray")
        self.summary()

    def summary(self) -> None:
        counts = {}
        for r in self.results:
            counts[r["status"]] = counts.get(r["status"], 0) + 1
        order = [k for k in ("PASS", "FAIL", "CHECK", "MANUAL") if counts.get(k)]
        parts = [f"{k}={counts[k]}" for k in order]
        line = f"本次验收 {len(self.results)} 项：" + ("，".join(parts) if parts else "未跑任何项")
        print("\n" + "=" * 60, flush=True)
        print(line, flush=True)
        print(f"JSONL: {self.jsonl}", flush=True)
        print("=" * 60, flush=True)
        self.tell(line, "aqua")
        self.tell(f"明细已写 {os.path.basename(self.jsonl)}", "gray")

    def close(self) -> None:
        self.stop_event.set()
        if self.tail_proc is not None:
            try:
                self.tail_proc.terminate()
            except Exception:               # noqa: BLE001
                pass
        self.runner.close()
        self.h.close()


# ---------------------------------------------------------------------------
# 选例
# ---------------------------------------------------------------------------
def pick_cases(args) -> list:
    if args.keys:
        want = [k.strip().upper() for k in args.keys.split(",") if k.strip()]
        unknown = [k for k in want if k not in core.BY_KEY]
        if unknown:
            raise SystemExit(f"未知用例 key: {','.join(unknown)}（--list 看清单）")
        chosen = [core.BY_KEY[k] for k in want]
    else:
        chosen = list(core.CASES)
    if not args.include_bridge:
        chosen = [c for c in chosen if "bridge" not in c.needs]
    if args.safe_only:
        chosen = [c for c in chosen if not c.destructive]
    return chosen


def main() -> int:
    ap = argparse.ArgumentParser(
        description="AngelAvatar 1.1.3 客户端验收（聊天栏控进度）",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=__doc__)
    ap.add_argument("--player", default="", help="你的游戏名；留空自动检测在线真人")
    ap.add_argument("--keys", default="", help="只跑这些项，逗号分隔，如 V16,V20")
    ap.add_argument("--include-bridge", action="store_true",
                    help="把桥接类也加入（需要先接 bridge_mock 并重启服）")
    ap.add_argument("--safe-only", action="store_true", help="跳过 destructive 用例")
    ap.add_argument("--timeout", type=float, default=120.0, help="单条硬超时秒数")
    ap.add_argument("--list", action="store_true", help="只打印清单，不连服")
    ap.add_argument("--run", default="", help="直接跑某一项后退出，如 V13")
    ap.add_argument("--no-wait", action="store_true", help="玩家不在线也启动（自测用）")
    args = ap.parse_args()

    cases = pick_cases(args)
    if args.list:
        for c in core.CASES:
            need = "/".join(c.needs)
            print(f"{c.key:5} [{c.item:6}] {need:12} {c.title}")
        print(f"\n默认批次（不含 bridge）：{[c.key for c in cases]}")
        return 0
    if not cases:
        print("没有选中任何用例。", file=sys.stderr)
        return 2

    h = core.Harness()
    try:
        h.connect()
    except Exception as exc:                # noqa: BLE001
        print(f"连不上 RCON：{exc}", file=sys.stderr)
        return 3
    h.ensure_avatars()

    if args.run:
        key = args.run.strip().upper()
        case = core.BY_KEY.get(key)
        if not case:
            print(f"未知用例 {key}", file=sys.stderr)
            return 2
        venue.reset(h)
        out = R.Runner(h, [case], timeout=args.timeout)._run_one(case)
        print(f"[{out.status}] {case.key} · {out.detail}")
        h.close()
        return 0 if out.status == "PASS" else 1

    app = ChatAccept(h, cases, args.player, args.timeout)
    try:
        if not args.no_wait:
            app.start_tail()
            if not app.wait_player():
                return 0
        else:
            app.start_tail()
        print(f"[就绪] 批次 {len(cases)} 项；在聊天栏输入 1 开始，0 看列表。", flush=True)
        app.loop()
    except KeyboardInterrupt:
        print("\n[中断] Ctrl+C", flush=True)
        app.summary()
        return 130
    finally:
        app.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
