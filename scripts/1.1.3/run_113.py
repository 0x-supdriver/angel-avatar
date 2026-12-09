#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""1.1.3 修复验收套件入口。

覆盖 `docs/reports/产品缺陷修复清单-20261209.md` 的 N1–N19 + 伤害 source 语义 +
emote 补测备忘，以及 P02/P08/P12 补齐的 V23/V24/V08a/V08b，共 25 条验收项。每条都是"1.1.3 修复后应满足的行为"，判据
以外部可观测为准（坐标/血量/背包/方块/回显/桥接帧），不做源码断言。

验收口径：全部 PASS 才算这批修复项通过；FAIL 写清期望与实测；CHECK/MANUAL
是前置不足，不能计入通过。

常用：
    python3 scripts/1.1.3/run_113.py --list          # 看清单（不连服）
    python3 scripts/1.1.3/run_113.py --selftest      # 离线自检（不连服）
    python3 scripts/1.1.3/run_113.py                 # 跑全部（bridge 类自动跳过/记 MANUAL）
    python3 scripts/1.1.3/run_113.py --keys V02,V13,V22
    python3 scripts/1.1.3/run_113.py --safe-only     # 跳过会污染坐标/主线程的用例

桥接类用例（V01/V04/V06/V07/V10/V11/V12/V14/V17/V18/V21/V22-schema）需要
`bridge_mock.py` 模拟 AstrBot 服务端（模组是 WS 客户端，只能从服务端侧构造
验收输入）：先 `--prepare-bridge` 改 models.yml 指向 mock，起 mock，再重启
MC 服，最后跑套件。详见同目录 README。
"""
from __future__ import annotations

import argparse
import os
import re
import shutil
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import core                      # noqa: E402
import runner                    # noqa: E402
import venue                     # noqa: E402
from core import (MOCK_PORT_DEFAULT, MODELS_YML, mock_url,   # noqa: E402
                  models_point_to_mock, read_text)
from mockctl import MockCtl, MockUnavailable                 # noqa: E402

# 让 cases_* 在 import 时完成注册；顺序无关，重复 key 会直接抛错
import cases_param     # noqa: E402,F401
import cases_queue     # noqa: E402,F401
import cases_world     # noqa: E402,F401
import cases_bridge    # noqa: E402,F401
import cases_leak      # noqa: E402,F401
import cases_social    # noqa: E402,F401
import cases_pvp       # noqa: E402,F401

BACKUP = MODELS_YML + ".113bak"


def print_cases() -> None:
    print(f"共 {len(core.CASES)} 条用例：")
    print(f"  {'KEY':4} {'条目':8} {'前提':8} 标题")
    for c in core.CASES:
        needs = "+".join(c.needs)
        print(f"  {c.key:4} {c.item:8} {needs:8} {c.title}")
    print("\n前提说明：rcon=RCON；bridge=需要 bridge_mock + models.yml 指向它；"
          "player=需要真人玩家在线；config=会改 run 下的配置并还原。")
    print("MANUAL/CHECK 不是通过：前者要人看/缺插件，后者没测出结论。")


def prepare_bridge(port: int) -> int:
    if not os.path.isfile(MODELS_YML):
        print(f"[prepare] 找不到 {MODELS_YML}，先在游戏里生成过一次配置再试")
        return 2
    text = read_text(MODELS_YML)
    if not os.path.isfile(BACKUP):
        shutil.copy2(MODELS_YML, BACKUP)
        print(f"[prepare] 已备份原 models.yml → {os.path.basename(BACKUP)}")
    updated, n = re.subn(r'(^\s*astrbot_url\s*:\s*)[^\n]+',
                         rf'\g<1>"{mock_url(port)}"', text, flags=re.MULTILINE)
    if n == 0:
        print("[prepare] models.yml 里没有 astrbot_url，未改动")
        return 2
    with open(MODELS_YML, "w", encoding="utf-8", newline="\n") as f:
        f.write(updated)
    print(f"[prepare] 已把 {n} 条 astrbot_url 指向 {mock_url(port)}")
    print("[prepare] 下一步：")
    print(f"  1) python3 scripts/1.1.3/bridge_mock.py --port {port} "
          f"--frames run/1.1.3/bridge_frames.jsonl")
    print("  2) 重启 MC 服（./gradlew runServer --console=plain --offline）")
    print("  3) python3 scripts/1.1.3/run_113.py")
    print("  跑完：python3 scripts/1.1.3/run_113.py --restore-bridge 后重启服，恢复真 AstrBot")
    return 0


def restore_bridge() -> int:
    if not os.path.isfile(BACKUP):
        print("[restore] 没有备份文件，跳过（可能本来就没 prepare 过）")
        return 2
    shutil.copy2(BACKUP, MODELS_YML)
    print(f"[restore] 已恢复 models.yml（备份仍在 {os.path.basename(BACKUP)}）")
    print("[restore] 需要重启 MC 服才会重新连真 AstrBot")
    return 0


def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(
        description="AngelAvatar 1.1.3 修复验收（N1–N19 逐条可执行断言）",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=__doc__)
    ap.add_argument("--list", action="store_true", help="只打印用例清单")
    ap.add_argument("--selftest", action="store_true", help="离线自检（不连服）")
    ap.add_argument("--keys", default="", help="只跑指定 key（逗号分隔），如 V02,V13")
    ap.add_argument("--exclude", default="", help="排除 key（逗号分隔）")
    ap.add_argument("--item", default="", help="只跑某个验收条目，如 N2")
    ap.add_argument("--safe-only", action="store_true",
                    help="跳过 destructive 用例（NaN 污染/队列风暴/背压/窒息）")
    ap.add_argument("--no-bridge", action="store_true", help="跳过所有需要 bridge_mock 的用例")
    ap.add_argument("--rounds", type=int, default=1, help="重复轮数（默认 1）")
    ap.add_argument("--timeout", type=float, default=120.0, help="单条用例硬超时秒数")
    ap.add_argument("--verbose", action="store_true", help="打印每条 RCON 与全部明细")
    ap.add_argument("--jsonl", default="", help="结果 JSONL 路径（默认 run/1.1.3/results_*.jsonl）")
    ap.add_argument("--mock-host", default="127.0.0.1")
    ap.add_argument("--mock-port", type=int, default=MOCK_PORT_DEFAULT)
    ap.add_argument("--mock-ctl", type=int, default=0, help="mock 控制口（默认 WS 端口+1）")
    ap.add_argument("--prepare-bridge", nargs="?", const=MOCK_PORT_DEFAULT, type=int,
                    metavar="PORT", help="把 models.yml 指向 mock（会备份）")
    ap.add_argument("--restore-bridge", action="store_true", help="还原 models.yml")
    return ap


def main(argv=None) -> int:
    args = build_parser().parse_args(argv)

    if args.selftest:
        import selftest
        return selftest.main()
    if args.list:
        print_cases()
        return 0
    if args.prepare_bridge is not None:
        return prepare_bridge(args.prepare_bridge)
    if args.restore_bridge:
        return restore_bridge()

    try:
        cases = runner.select_cases(keys=args.keys, exclude=args.exclude,
                                    safe_only=args.safe_only, no_bridge=args.no_bridge,
                                    item=args.item)
    except SystemExit as exc:
        print(exc)
        return 2
    if not cases:
        print("没有选中任何用例。")
        return 0

    need_bridge = any("bridge" in c.needs for c in cases)
    ctl_port = args.mock_ctl or (args.mock_port + 1)
    mock = MockCtl(args.mock_host, ctl_port) if need_bridge else None
    h = core.Harness(mock=mock, verbose=args.verbose)
    info = runner.preflight(h, need_bridge=need_bridge, mock=mock)
    if not info["rcon"]:
        print("\n[预检] 连不上 RCON。先在仓库根目录后台起服：")
        print("  ./gradlew runServer --console=plain --offline")
        print("  并确认 run/server.properties 里 enable-rcon=true、rcon.port=25575")
        h.close()
        return 3
    runner.print_env(info, need_bridge=need_bridge)
    if need_bridge and info["mock"] and not info["models_to_mock"]:
        print("[预检] mock 在线，但 models.yml 没指向它：bridge 用例会记 MANUAL。"
              "先 --prepare-bridge 再重启服。", flush=True)

    rc = 0
    all_results = []
    last_runner = None
    t_start = time.time()
    try:
        for rnd in range(1, max(1, args.rounds) + 1):
            if args.rounds > 1:
                print(f"\n=== 第 {rnd}/{args.rounds} 轮 ===", flush=True)
            r = runner.Runner(h, cases, jsonl_path=args.jsonl,
                              timeout=args.timeout, verbose=args.verbose)
            last_runner = r
            try:
                all_results.extend(r.run())
            finally:
                r.close()
            runner.cleanup_bridge(h)
    except KeyboardInterrupt:
        print("\n[中断] 收到 Ctrl+C，输出已跑部分摘要", flush=True)
        rc = 130
    finally:
        h.close()

    if all_results and last_runner is not None:
        # 复用最后一个 Runner 出摘要：新建一个会再开一个空 JSONL 文件，
        # 还会把"用时"算成 0 秒（踩过）。
        last_runner.results = all_results
        last_runner.started = t_start
        print(last_runner.summary())
        if any(x["status"] == "FAIL" for x in all_results):
            return 1
    return rc


if __name__ == "__main__":
    sys.exit(main())
