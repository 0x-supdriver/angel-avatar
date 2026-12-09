#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""长稳进度观察器：只读跟读 run/soak_main_*.log，不改测试、不打断长稳。

为什么要单独一个脚本：长稳一跑就是 2~4 小时，直接 `tail -f` 原始日志会被
「▶ 开始行 / 逐条断言 / 日志错误计数」刷屏，也看不出整体进度。这里只认
`[soak]` 前缀的进度行，把每个场景收敛成一行，并每隔 --every 秒打一条状态带
（阶段、轮次、当前场景、PASS/CHECK/MANUAL、速度、预计结束）。

用法::

    python3 scripts/watch_soak.py                  # 跟读最新的 run/soak_main_*.log
    python3 scripts/watch_soak.py --from-start     # 先回放已跑完的用例，再跟读
    python3 scripts/watch_soak.py --summary        # 一次性快照后退出（CI/agent 用）
    python3 scripts/watch_soak.py --every 15 --verbose
    python3 scripts/watch_soak.py --log run/soak_main_20261209.log
    tail -f run/soak/watch_20261209.log            # 后台落盘时这么看

只读文件，不连 RCON、不碰容器、不写测试目录，所以随时 Ctrl+C、随时重开都
不影响正在跑的测试。日志被重写/轮转（服务端或长稳重启）会自动从头续读。
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import time
from datetime import datetime, timedelta
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
LOG_GLOB = "run/soak_main_*.log"


# ---------------------------------------------------------------- 终端配色
class Palette:
    """ANSI 着色；isatty 为假（重定向到文件）或 --no-color 时全部退化为纯文本。"""

    def __init__(self, enabled: bool):
        self.enabled = enabled

    def _wrap(self, code: str, text: str) -> str:
        return f"\033[{code}m{text}\033[0m" if self.enabled else text

    def dim(self, text: str) -> str:
        return self._wrap("90", text)

    def red(self, text: str) -> str:
        return self._wrap("91", text)

    def green(self, text: str) -> str:
        return self._wrap("92", text)

    def yellow(self, text: str) -> str:
        return self._wrap("93", text)

    def cyan(self, text: str) -> str:
        return self._wrap("96", text)


P = Palette(False)  # main() 里按 isatty 重新初始化


# ---------------------------------------------------------------- 行格式
# 阶段横幅：[soak] ===== 原语组：86 个场景，2.00h =====
RE_PHASE = re.compile(
    r"^\[soak\] ===== (?P<title>.+?)：(?P<planned>\d+) 个场景，(?P<hours>[\d.]+)h =====")
# 开跑行：[soak] 开跑：86 个场景轮换，时长 2.0h，结果 -> /path/xxx.jsonl
RE_START = re.compile(
    r"^\[soak\] 开跑：(?P<planned>\d+) 个场景轮换，时长 (?P<hours>[\d.]+)h，结果 -> (?P<path>\S+)")
# 场景开始：[soak] R9 ▶ ITRB interact_block 开门
RE_BEGIN = re.compile(r"^\[soak\] R(?P<round>\d+) ▶ (?P<key>\S+) ?(?P<title>.*)$")
# 场景结束：[soak] R9 ◀ [PASS] ITRB 回显=...（1.6s；日志错误=0）
RE_END = re.compile(
    r"^\[soak\] R(?P<round>\d+) ◀ \[(?P<label>PASS|CHECK|MANUAL)\] (?P<key>\S+) "
    r"(?P<detail>.*?)(?:（(?P<sec>[\d.]+)s；日志错误=(?P<err>\d+)）)?$")
# 告警：[soak] ⚠ 假人 angel_avatar_001 掉线，已自动重新上线
RE_WARN = re.compile(r"^\[soak\] ⚠ (?P<msg>.+)$")
# 收尾：[soak] AngelAvatar 长稳摘要 ...
RE_DONE = re.compile(r"^\[soak\] AngelAvatar 长稳摘要")

MARK = {"PASS": "✓", "CHECK": "✗", "MANUAL": "✋"}


def _fmt_dur(sec: float) -> str:
    """秒 -> 01:23:45 / 12:34 / 1d02:03。"""
    sec = int(max(sec, 0))
    days, rem = divmod(sec, 86400)
    hours, rem = divmod(rem, 3600)
    minutes, seconds = divmod(rem, 60)
    if days:
        return f"{days}d{hours:02d}:{minutes:02d}"
    if hours:
        return f"{hours:02d}:{minutes:02d}:{seconds:02d}"
    return f"{minutes:02d}:{seconds:02d}"


def _phase_start_from_results(path: str) -> float | None:
    """从结果 jsonl 的第一条记录反推阶段开始时间（日志行本身没有时间戳）。"""
    if not path:
        return None
    try:
        with open(path, "r", encoding="utf-8", errors="replace") as f:
            first = f.readline()
        rec = json.loads(first)
        return datetime.strptime(rec["time"], "%Y-%m-%d %H:%M:%S").timestamp()
    except (OSError, ValueError, KeyError, TypeError):
        return None


def newest_log() -> Path | None:
    """run/ 下最新的长稳日志；目录不存在或无文件时返回 None。"""
    candidates = list(ROOT.glob(LOG_GLOB))
    if not candidates:
        return None
    return max(candidates, key=lambda p: p.stat().st_mtime)


# ---------------------------------------------------------------- 进度状态
class Progress:
    """吃日志行，维护阶段/轮次/计数/当前场景，输出可打印行。"""

    def __init__(self, color: bool = False, verbose: bool = False):
        global P
        P = Palette(color)
        self.verbose = verbose
        self.phases: list[dict] = []          # {"title","planned","hours","start_ts","counts"}
        self.counts = {"PASS": 0, "CHECK": 0, "MANUAL": 0}
        self.total = 0
        self.round = 0
        self.current: tuple[int, str, str, float] | None = None
        self.errors_max = 0
        self.warnings: list[str] = []
        self.last_event = time.time()
        self.done = False

    # -- 内部 --
    def _phase(self) -> dict:
        if not self.phases:
            self.phases.append({"title": "长稳", "planned": 0, "hours": 0.0,
                                "start_ts": None,
                                "counts": {"PASS": 0, "CHECK": 0, "MANUAL": 0}})
        return self.phases[-1]

    def _stamp(self) -> str:
        return P.dim(f"[{datetime.now():%H:%M:%S}]")

    # -- 主入口 --
    def feed(self, line: str, emit: bool = True) -> list[str]:
        """解析一行；返回要打印的行（emit=False 时只更新状态）。"""
        now = time.time()

        m = RE_PHASE.match(line)
        if m:
            self.phases.append({
                "title": m.group("title"),
                "planned": int(m.group("planned")),
                "hours": float(m.group("hours")),
                "start_ts": None,
                "counts": {"PASS": 0, "CHECK": 0, "MANUAL": 0},
            })
            self.current = None
            self.done = False
            if not emit:
                return []
            return [P.cyan(f"== {m.group('title')}：{m.group('planned')} 个场景"
                           f"，{float(m.group('hours')):.2f}h ==")]

        m = RE_START.match(line)
        if m:
            ph = self._phase()
            ph["planned"] = int(m.group("planned"))
            ph["hours"] = float(m.group("hours"))
            if ph["start_ts"] is None:
                ph["start_ts"] = _phase_start_from_results(m.group("path")) or now
            self.last_event = now
            if not emit:
                return []
            return [P.dim(f"开始轮换 → {m.group('path')}")]

        m = RE_BEGIN.match(line)
        if m:
            rnd, key, title = int(m.group("round")), m.group("key"), m.group("title")
            self.round = max(self.round, rnd)
            self.current = (rnd, key, title, now)
            self.last_event = now
            if emit and self.verbose:
                return [f"{self._stamp()} {P.dim(f'R{rnd} ▶ {key} {title}')}"]
            return []

        m = RE_END.match(line)
        if m:
            label, key = m.group("label"), m.group("key")
            prev_err = self.errors_max
            self.counts[label] = self.counts.get(label, 0) + 1
            self._phase()["counts"][label] += 1
            self.total += 1
            self.round = max(self.round, int(m.group("round")))
            if m.group("err"):
                self.errors_max = max(self.errors_max, int(m.group("err")))
            title = ""
            if self.current and self.current[1] == key:
                title = self.current[2]
            self.current = None
            self.last_event = now
            if not emit:
                return []
            return [self._fmt_result(label, key, title, m.group("detail"),
                                     m.group("sec"), m.group("err"), prev_err)]

        m = RE_WARN.match(line)
        if m:
            msg = m.group("msg")
            self.warnings.append(msg)
            self.last_event = now
            if not emit:
                return []
            return [f"{self._stamp()} {P.yellow('⚠ ' + msg)}"]

        if RE_DONE.match(line):
            self.done = True
            if not emit:
                return []
            return [P.dim("--- 本阶段收尾摘要已输出（见 run/soak/summary_*.txt）---")]

        return []

    def _fmt_result(self, label: str, key: str, title: str, detail: str,
                    sec: str | None, err: str | None, prev_err: int = 0) -> str:
        head = f"{self._stamp()} R{self.round} "
        if label == "PASS":
            text = title or detail
            body = f"{P.green(MARK[label])} {key:<7} {P.dim(text)}"
        else:
            paint = P.red if label == "CHECK" else P.yellow
            body = paint(f"{MARK[label]} {key:<7} {detail}")
        tail = ""
        if sec:
            tail = " " + P.dim(f"{float(sec):5.1f}s")
        # 日志错误是累计值：只在本次真的新增时报，免得每条 PASS 都挂一个旧数字
        if err and int(err) > prev_err:
            tail += " " + P.red(f"日志错误 {int(err)}")
        return head + body + tail

    # -- 派生量 --
    def _phase_elapsed(self, now: float) -> float | None:
        start = self._phase()["start_ts"]
        return None if start is None else now - start

    def _rate(self, now: float) -> float | None:
        elapsed = self._phase_elapsed(now)
        if not elapsed or elapsed < 30:
            return None
        ph = self._phase()["counts"]
        done = sum(ph.values())
        return done / (elapsed / 60.0) if done else None

    def _expected_end(self) -> datetime | None:
        ph = self._phase()
        if not ph["start_ts"] or not ph["hours"]:
            return None
        return datetime.fromtimestamp(ph["start_ts"]) + timedelta(hours=ph["hours"])

    def status_line(self) -> str:
        now = time.time()
        ph = self._phase()
        counts = ph["counts"]
        parts: list[str] = []

        elapsed = self._phase_elapsed(now)
        if elapsed is not None:
            span = f"已跑 {_fmt_dur(elapsed)}"
            if ph["hours"]:
                span += f"/{ph['hours']:.2f}h"
            parts.append(span)
        if ph["planned"] and self.round:
            parts.append(f"第{self.round}轮")
        if self.current:
            rnd, key, title, since = self.current
            parts.append(f"当前 R{rnd}▸{key}（{now - since:.0f}s）")
        else:
            parts.append("空闲")
        parts.append(f"✓{counts['PASS']} ✗{counts['CHECK']} ✋{counts['MANUAL']}")
        rate = self._rate(now)
        if rate is not None:
            parts.append(f"{rate:.1f}/分")
        end = self._expected_end()
        if end is not None:
            remain = (end - datetime.now()).total_seconds()
            if remain > 0:
                fmt = "%H:%M" if end.date() == datetime.now().date() else "%m-%d %H:%M"
                parts.append(f"预计 {end.strftime(fmt)} 结束")
            else:
                parts.append(f"已超时 {_fmt_dur(-remain)}")
        if self.errors_max:
            parts.append(f"日志错误 {self.errors_max}")

        text = "  ".join(parts)
        return P.dim("── ") + (P.yellow(text) if counts["CHECK"] or self.errors_max
                               else text)

    def status_json(self) -> dict:
        now = time.time()
        ph = self._phase()
        cur = None
        if self.current:
            rnd, key, title, since = self.current
            cur = {"round": rnd, "key": key, "title": title, "seconds": round(now - since, 1)}
        elapsed = self._phase_elapsed(now)
        return {
            "updated": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
            "phase": ph["title"],
            "planned": ph["planned"],
            "hours": ph["hours"],
            "elapsed_s": None if elapsed is None else round(elapsed, 1),
            "round": self.round,
            "current": cur,
            "counts": dict(ph["counts"]),
            "total": sum(ph["counts"].values()),
            "rate_per_min": None if self._rate(now) is None else round(self._rate(now), 2),
            "expected_end": None if self._expected_end() is None
                             else self._expected_end().strftime("%Y-%m-%d %H:%M:%S"),
            "errors_max": self.errors_max,
            "warnings": self.warnings[-10:],
            "done": self.done,
        }

    def snapshot_block(self, path: Path) -> str:
        """--summary 用的多行快照。"""
        now = time.time()
        lines = [f"长稳进度快照  {datetime.now():%Y-%m-%d %H:%M:%S}", f"日志      {path}"]
        try:
            mt = path.stat().st_mtime
            lines.append(f"          最后写入 {datetime.fromtimestamp(mt):%H:%M:%S}"
                         f"（静默 {_fmt_dur(now - mt)}）")
        except OSError:
            pass

        for idx, ph in enumerate(self.phases):
            c = ph["counts"]
            head = f"阶段 {idx + 1}    {ph['title']}"
            if ph["planned"]:
                head += f"（{ph['planned']} 个场景 / {ph['hours']:.2f}h）"
            lines.append(head)
            lines.append(f"结果       ✓{c['PASS']}  ✗{c['CHECK']}  ✋{c['MANUAL']}"
                         f"   共 {sum(c.values())}")

        ph = self._phase()
        elapsed = self._phase_elapsed(now)
        if elapsed is not None:
            span = f"进度       {_fmt_dur(elapsed)}"
            if ph["hours"]:
                span += f" / {ph['hours']:.2f}h（{elapsed / (ph['hours'] * 3600) * 100:.0f}%）"
            end = self._expected_end()
            if end:
                span += f"   预计 {end:%H:%M} 结束"
            lines.append(span)
        if self.current:
            rnd, key, title, since = self.current
            lines.append(f"当前       R{rnd}▸{key} {title}（已 {now - since:.0f}s）")
        else:
            lines.append("当前       空闲（阶段切换或已收尾）")
        rate = self._rate(now)
        if rate is not None:
            lines.append(f"速度       {rate:.1f} 场景/分")
        lines.append(f"日志错误   {self.errors_max} 条；告警 {len(self.warnings)} 条")
        for msg in self.warnings[-5:]:
            lines.append(P.yellow(f"  ⚠ {msg}"))
        if self.done:
            lines.append("状态       已收尾（摘要见 run/soak/summary_*.txt）")
        return "\n".join(lines)


# ---------------------------------------------------------------- 跟读循环
def _open(path: Path):
    return path.open("r", encoding="utf-8", errors="replace")


def _write_status(path: Path | None, pr: Progress) -> None:
    if path is None:
        return
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(path.suffix + ".tmp")
        tmp.write_text(json.dumps(pr.status_json(), ensure_ascii=False, indent=2) + "\n",
                       encoding="utf-8")
        tmp.replace(path)
    except OSError:
        pass


def follow(path: Path, pr: Progress, args) -> int:
    print(P.dim(f"跟读 {path}（Ctrl+C 退出，不影响长稳）"), flush=True)
    print(P.dim("提示：结果行每条一个场景；── 开头的是进度带，默认 30s 一条"), flush=True)

    inode = path.stat().st_ino
    f = None
    last_status = time.time()
    stall_warned = False
    seen_total = 0

    try:
        while True:
            if f is None:
                f = _open(path)
                # 静默扫一遍历史，先把状态补齐；--from-start 才逐条回放
                for line in f:
                    for out in pr.feed(line, emit=args.from_start):
                        print(out, flush=True)
                inode = path.stat().st_ino
                print(pr.status_line(), flush=True)
                last_status, seen_total = time.time(), pr.total
                _write_status(args.status_file, pr)
                continue

            line = f.readline()
            if line:
                for out in pr.feed(line):
                    print(out, flush=True)
                if pr.total != seen_total:
                    seen_total = pr.total
                    stall_warned = False
                _write_status(args.status_file, pr)
                continue

            time.sleep(0.25)
            try:
                st = path.stat()
            except FileNotFoundError:
                continue
            if st.st_ino != inode or st.st_size < f.tell():
                # 日志被替换/重写：新的一次长稳，从头读
                f.close()
                f = None
                print(P.dim("--- 日志被替换/重写，从头跟读 ---"), flush=True)
                continue

            now = time.time()
            if args.every and now - last_status >= args.every:
                print(pr.status_line(), flush=True)
                last_status = now
                _write_status(args.status_file, pr)
            if args.stall and now - pr.last_event > args.stall and not stall_warned:
                print(P.yellow(f"⚠ 已 {_fmt_dur(now - pr.last_event)} 没有新结果："
                               f"可能卡在某个场景，或正在阶段切换/重启服务端"), flush=True)
                stall_warned = True
    finally:
        if f is not None:
            f.close()


# ---------------------------------------------------------------- 入口
def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    ap = argparse.ArgumentParser(
        description="只读跟读长稳日志并打印进度（不影响正在跑的测试）",
        epilog="示例：python3 scripts/watch_soak.py --summary",
        formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--log", type=Path, default=None,
                    help="长稳日志路径，默认取 run/soak_main_*.log 中最新的")
    ap.add_argument("--from-start", action="store_true", help="先回放历史用例再跟读")
    ap.add_argument("--summary", action="store_true", help="只打印一次快照后退出")
    ap.add_argument("--every", type=float, default=30.0,
                    help="进度带间隔秒数，0=关闭（默认 30）")
    ap.add_argument("--stall", type=float, default=300.0,
                    help="多少秒无新结果算疑似卡住，0=关闭（默认 300）")
    ap.add_argument("--verbose", action="store_true", help="同时打印场景开始行和 PASS 明细")
    ap.add_argument("--no-color", action="store_true", help="关闭 ANSI 颜色")
    ap.add_argument("--status-file", type=Path, default=None,
                    help="另把状态写成 JSON（如 run/soak/watch_status.json）")
    return ap.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    color = sys.stdout.isatty() and not args.no_color
    path = args.log or newest_log()
    if path is None:
        print(f"没找到长稳日志（{ROOT / LOG_GLOB}），先跑 scripts/soak_test.py",
              file=sys.stderr)
        return 1
    if not path.exists():
        print(f"日志不存在：{path}", file=sys.stderr)
        return 1

    pr = Progress(color=color, verbose=args.verbose)
    if args.summary:
        with _open(path) as f:
            for line in f:
                pr.feed(line, emit=False)
        print(pr.snapshot_block(path))
        _write_status(args.status_file, pr)
        return 0

    try:
        return follow(path, pr, args)
    except KeyboardInterrupt:
        print()
        return 0


if __name__ == "__main__":
    sys.exit(main())
