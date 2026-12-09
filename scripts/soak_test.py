#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""AngelAvatar 长稳（soak）测试入口。

两个大类，可分开跑也可一次跑完：
- 原语组：44 个动作原语对应的 86 个场景轮换压测（含失败路径），判"照做"；
- 拟真组：场景由脚本搭、动作靠聊天消息诱导（AI 自己决策），判"行为是否
  发生"——走位、清怪、双人协同、假人 PvP、群体集结、撤令、放养失控观察。

场地是 scripts/build_venue.py 搭的天空厚平台（y 191..200，站立层 201）。
约束：只通过 RCON 操作；不传送玩家；不自动输入聊天热键；不改产品源码。

为什么两组要分开 + 为什么原语组要把 AI 停掉：
实测 AI 插件会自发响应受伤事件（例如被仙人掌扎到后自己 `move` 到别处），
把正在跑的原语命令顶掉，N6 已踩过（终点 (10.47,201,4.50) 正是 AI 的下发
目标）。所以 --ai off 会在原语组期间停掉容器，拟真组再拉起来。

自检（不连服务器，验证参数名/命令/坐标/运行时异常）：
  python3 -m soak.selftest        # 在 scripts/ 目录下执行

用法（先按交接文档 6.1 后台起服，等日志出现 Done）：
  python3 scripts/soak_test.py                        # 默认 2 小时纯原语组
  python3 scripts/soak_test.py --phase all --ai auto  # 原语 2h + 拟真 45min
  python3 scripts/soak_test.py --phase realistic --ai on   # 只跑拟真组
  python3 scripts/soak_test.py --keys S1,S2,K1,K2     # 只跑指定场景
  python3 scripts/soak_test.py --exclude C2,C3        # 排除某些场景
  python3 scripts/soak_test.py --with-plugin          # 加入 C4/N8（需 WS 在线）
  python3 scripts/soak_test.py --list                 # 只打印场景清单

中途 Ctrl+C / kill -TERM 可优雅停止，结束时打印并落盘摘要。
"""
from __future__ import annotations

import argparse
import os
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import acceptance_chat as ac  # noqa: E402  (复用用例与 RCON 基建)
from soak import config, extras  # noqa: E402
from soak.runner import SoakRunner  # noqa: E402

AI_CONTAINER = "astrbot-dev"   # 提供 ws://127.0.0.1:6199 的 AstrBot 实例
AI_WAIT_S = 150.0              # 起停后等桥接就绪/断开的耐心


def list_scenarios():
    print(f"原语组（{len(config.DEFAULT_KEYS)} 个，--phase primitives 默认）：")
    for k in config.DEFAULT_KEYS:
        case = extras.get_case(k)
        title = case.title if case else "<未知>"
        print(f"  {k:4} {title}")
    print(f"\n拟真组（{len(config.REALISTIC_KEYS)} 个，--phase realistic，需桥接在线）：")
    for k in config.REALISTIC_KEYS:
        case = extras.get_case(k)
        title = case.title if case else "<未知>"
        print(f"  {k:4} {title}")
    print(f"\n依赖插件（--with-plugin）：{','.join(config.PLUGIN_KEYS)}")
    print(f"手动目视项（始终排除）：{','.join(config.MANUAL_KEYS)}")


# ---------------------------------------------------------------------------
# AI 插件容器起停：原语组要干净环境，拟真组要 AI 在线
# ---------------------------------------------------------------------------
def _docker(action: str) -> bool:
    try:
        r = subprocess.run(["docker", action, AI_CONTAINER],
                           capture_output=True, text=True, timeout=180)
    except (OSError, subprocess.SubprocessError) as exc:
        print(f"[soak] docker 不可用（{exc}），跳过 AI 容器控制", flush=True)
        return False
    if r.returncode != 0:
        msg = (r.stderr or r.stdout or "").strip()[:200]
        print(f"[soak] docker {action} {AI_CONTAINER} 失败：{msg}", flush=True)
        return False
    print(f"[soak] docker {action} {AI_CONTAINER} 完成", flush=True)
    return True


def _bridge_state() -> str:
    try:
        c = ac.RconClient(ac.RCON_HOST, ac.RCON_PORT, ac.RCON_PASS)
        c.connect()
        try:
            return (c.command(f"angela set {ac.AVATAR} bridge status") or "").strip()
        finally:
            c.close()
    except (OSError, RuntimeError) as exc:
        return f"<探测失败: {exc}>"


def _is_connected(st: str) -> bool:
    """桥接是否在线。注意 "DISCONNECTED" 里也含 "CONNECTED" 子串，
    用裸 `in` 会把断开误判成在线（实机踩过：隔离判断直接失效）。"""
    return "CONNECTED" in st and "DISCONNECTED" not in st


def _ensure_ai(on: bool) -> bool:
    """起停 AI 插件容器并等桥接到位，返回是否达到目标状态。"""
    if not _docker("start" if on else "stop"):
        return False
    want = "就绪" if on else "断开"
    deadline = time.time() + AI_WAIT_S
    while time.time() < deadline:
        st = _bridge_state()
        if _is_connected(st) == on:
            print(f"[soak] 桥接已{want}：{st[:80]}", flush=True)
            return True
        time.sleep(5.0)
    print(f"[soak] 桥接未在 {AI_WAIT_S:.0f}s 内{want}：{_bridge_state()[:120]}", flush=True)
    return False


# ---------------------------------------------------------------------------
# 单阶段执行
# ---------------------------------------------------------------------------
def _run_phase(title: str, keys: list, duration: float, interval: float,
               max_rounds: int) -> tuple:
    """跑一个阶段，返回 (退出码, 是否被停止信号中断)。

    第二个返回值是必要的：runner 收到 SIGTERM 会优雅收尾并正常返回，
    主流程若只看到退出码就会继续跑下一阶段（实机踩过：Ctrl+C 停原语组，
    结果它自己 docker start 起了 AI 去跑拟真组）。
    """
    if not keys:
        print(f"[soak] {title} 没有可运行的场景，跳过", file=sys.stderr)
        return 2, False
    print(f"\n[soak] ===== {title}：{len(keys)} 个场景，{duration:.2f}h =====", flush=True)
    runner = SoakRunner(duration, interval, keys, max_rounds)
    interrupted = False
    try:
        code = runner.run()
    except KeyboardInterrupt:
        print("\n[soak] Ctrl+C，收尾中…", flush=True)
        runner.finish(runner.round_no)
        code, interrupted = 130, True
    finally:
        runner.close()
    return code, (interrupted or getattr(runner, "stop_flag", False))


def main() -> int:
    ap = argparse.ArgumentParser(description="AngelAvatar 1.1.2 长稳轮换压测")
    ap.add_argument("--duration", type=float, default=config.DEFAULT_DURATION_HOURS,
                    help="原语组时长（小时），默认 %.0f" % config.DEFAULT_DURATION_HOURS)
    ap.add_argument("--realistic-duration", type=float, default=config.DEFAULT_REALISTIC_HOURS,
                    help="拟真组时长（小时），默认 %.2f" % config.DEFAULT_REALISTIC_HOURS)
    ap.add_argument("--interval", type=float, default=config.DEFAULT_INTERVAL_S,
                    help="场景间冷却秒数，默认 %.0f" % config.DEFAULT_INTERVAL_S)
    ap.add_argument("--keys", default="", help="只跑这些场景，逗号分隔，如 S1,S2,K1")
    ap.add_argument("--exclude", default="", help="排除这些场景，逗号分隔")
    ap.add_argument("--with-plugin", action="store_true",
                    help="原语组加入依赖插件的用例（C4/N8，需要 AstrBot WS 在线）")
    ap.add_argument("--max-rounds", type=int, default=0,
                    help="每阶段最多跑几轮（0=不限制，按时长结束）")
    ap.add_argument("--phase", choices=("primitives", "realistic", "all"),
                    default="primitives",
                    help="primitives=只跑原语组；realistic=只跑拟真组；all=先原语后拟真")
    ap.add_argument("--ai", choices=("keep", "on", "off", "auto"), default="keep",
                    help="keep=不动插件容器；on/off=强制在线/离线；"
                         "auto=原语组前停、拟真组前起")
    ap.add_argument("--list", action="store_true", help="只打印场景清单")
    args = ap.parse_args()

    if args.list:
        list_scenarios()
        return 0

    prim_keys = config.resolve_keys(args.keys, args.exclude, args.with_plugin)
    real_keys = list(config.REALISTIC_KEYS)

    # ---- 只跑原语组 ----
    if args.phase == "primitives":
        stopped_ai = False
        if args.ai in ("off", "auto"):
            stopped_ai = _ensure_ai(False)
            if not stopped_ai:
                print("[soak] ⚠ AI 容器未能停掉，原语结果可能被自发动作污染", flush=True)
        elif args.ai == "keep" and _is_connected(_bridge_state()):
            print("[soak] ⚠ 桥接在线：AI 自发动作可能顶掉原语命令（N6 已实证），"
                  "建议 --ai off", flush=True)
        code, stopped = _run_phase("原语组", prim_keys, args.duration,
                                   args.interval, args.max_rounds)
        if stopped and stopped_ai:
            _ensure_ai(True)    # 还原环境：AI 在我们接手前是开着的
        return code

    # ---- 只跑拟真组 ----
    if args.phase == "realistic":
        if args.keys:  # 允许 --keys R1,R3 单独挑拟真场景复现
            want = {k.strip().upper() for k in args.keys.split(",") if k.strip()}
            real_keys = [k for k in real_keys if k in want]
        if args.exclude:
            drop = {k.strip().upper() for k in args.exclude.split(",") if k.strip()}
            real_keys = [k for k in real_keys if k not in drop]
        if args.ai in ("on", "auto") and not _ensure_ai(True):
            print("[soak] ⚠ 桥接未就绪，拟真场景会记 MANUAL", flush=True)
        code, _ = _run_phase("拟真组", real_keys, args.realistic_duration,
                             args.interval, args.max_rounds)
        return code

    # ---- all：先原语、后拟真 ----
    code = 0
    ai_was_stopped = False
    if args.ai in ("off", "auto"):
        ai_was_stopped = _ensure_ai(False)
        if not ai_was_stopped:
            print("[soak] ⚠ AI 容器未能停掉，原语结果可能被自发动作污染", flush=True)
    elif _is_connected(_bridge_state()):
        print("[soak] ⚠ 桥接在线：AI 自发动作可能顶掉原语命令（N6 已实证），"
              "建议 --ai auto", flush=True)
    phase_code, stopped = _run_phase("原语组", prim_keys, args.duration,
                                     args.interval, args.max_rounds)
    code |= phase_code
    if stopped:
        print("[soak] 已收到停止信号，不再进入拟真组", flush=True)
        if ai_was_stopped:      # 把环境还原成跑之前的样子（AI 本来是开着的）
            _ensure_ai(True)
        return code

    if args.ai in ("on", "auto"):
        if not _ensure_ai(True):
            print("[soak] ⚠ 桥接未就绪，拟真场景会记 MANUAL", flush=True)
    phase_code, _ = _run_phase("拟真组", real_keys, args.realistic_duration,
                               args.interval, args.max_rounds)
    code |= phase_code
    return code


if __name__ == "__main__":
    raise SystemExit(main())
