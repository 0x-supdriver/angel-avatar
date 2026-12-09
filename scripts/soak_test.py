#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""AngelAvatar 长稳（soak）测试入口。

把 44 个动作原语对应的 85 个场景按固定顺序轮换循环压测（含失败路径），
场地是 scripts/build_venue.py 搭的天空厚平台（y 191..200，站立层 201）。

约束：只通过 RCON 操作；不传送玩家；不自动输入聊天热键；不改产品源码。

自检（不连服务器，验证参数名/命令/坐标/运行时异常）：
  python3 -m soak.selftest        # 在 scripts/ 目录下执行

用法（先按交接文档 6.1 后台起服，等日志出现 Done）：
  python3 scripts/soak_test.py                        # 默认 2 小时全场景轮换
  python3 scripts/soak_test.py --duration 4           # 4 小时
  python3 scripts/soak_test.py --keys S1,S2,K1,K2     # 只跑指定场景
  python3 scripts/soak_test.py --exclude C2,C3        # 排除某些场景
  python3 scripts/soak_test.py --with-plugin          # 加入依赖插件的 C4/N8
  python3 scripts/soak_test.py --list                 # 只打印场景清单

中途 Ctrl+C / kill -TERM 可优雅停止，结束时打印并落盘摘要。
"""
from __future__ import annotations

import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import acceptance_chat as ac  # noqa: E402  (复用用例与 RCON 基建)
from soak import config, extras  # noqa: E402
from soak.runner import SoakRunner  # noqa: E402


def list_scenarios():
    print(f"默认轮换顺序（{len(config.DEFAULT_KEYS)} 个）：")
    for k in config.DEFAULT_KEYS:
        case = extras.get_case(k)
        title = case.title if case else "<未知>"
        print(f"  {k:4} {title}")
    print(f"依赖插件（--with-plugin）：{','.join(config.PLUGIN_KEYS)}")
    print(f"手动目视项（始终排除）：{','.join(config.MANUAL_KEYS)}")


def main() -> int:
    ap = argparse.ArgumentParser(description="AngelAvatar 1.1.2 长稳轮换压测")
    ap.add_argument("--duration", type=float, default=config.DEFAULT_DURATION_HOURS,
                    help="时长（小时），默认 %.0f" % config.DEFAULT_DURATION_HOURS)
    ap.add_argument("--interval", type=float, default=config.DEFAULT_INTERVAL_S,
                    help="场景间冷却秒数，默认 %.0f" % config.DEFAULT_INTERVAL_S)
    ap.add_argument("--keys", default="", help="只跑这些场景，逗号分隔，如 S1,S2,K1")
    ap.add_argument("--exclude", default="", help="排除这些场景，逗号分隔")
    ap.add_argument("--with-plugin", action="store_true",
                    help="加入依赖插件的用例（C4/N8，需要 AstrBot WS 在线）")
    ap.add_argument("--max-rounds", type=int, default=0,
                    help="最多跑几轮（0=不限制，按时长结束）")
    ap.add_argument("--list", action="store_true", help="只打印场景清单")
    args = ap.parse_args()

    if args.list:
        list_scenarios()
        return 0

    keys = config.resolve_keys(args.keys, args.exclude, args.with_plugin)
    if not keys:
        print("没有可运行的场景", file=sys.stderr)
        return 2
    runner = SoakRunner(args.duration, args.interval, keys, args.max_rounds)
    try:
        code = runner.run()
    except KeyboardInterrupt:
        print("\n[soak] Ctrl+C，收尾中…", flush=True)
        runner.finish(runner.round_no)
        code = 130
    finally:
        runner.close()
    return code


if __name__ == "__main__":
    raise SystemExit(main())
