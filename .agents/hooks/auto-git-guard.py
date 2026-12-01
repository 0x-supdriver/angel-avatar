#!/usr/bin/env python3
"""Antigravity Stop hook: 每次回合结束时检查工作区未提交改动并提醒自动维护 git。"""

import json
import os
import subprocess
import sys


def allow_stop() -> None:
    print(json.dumps({"decision": "allow"}, ensure_ascii=False))


def main() -> None:
    try:
        payload = json.load(sys.stdin)
    except Exception:
        allow_stop()
        return

    # 仅在正常完成回合、无后台任务、且非本钩子续跑回合时触发，防止死循环
    if payload.get("continuationActive"):
        allow_stop()
        return
    if payload.get("terminationReason") != "NO_TOOL_CALL":
        allow_stop()
        return
    if payload.get("fullyIdle") is False:
        allow_stop()
        return

    repo_dir = payload.get("cwd") or os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
    try:
        proc = subprocess.run(
            ["git", "-C", repo_dir, "status", "--porcelain"],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
    except Exception:
        allow_stop()
        return

    if proc.returncode != 0:
        allow_stop()
        return

    dirty = proc.stdout.strip()
    if not dirty:
        allow_stop()
        return

    lines = dirty.splitlines()
    preview = "\n".join(lines[:20])
    if len(lines) > 20:
        preview += f"\n... 共 {len(lines)} 处变更"

    reason = (
        "自动 git 维护钩子检测到工作区存在未提交改动：\n"
        f"{preview}\n"
        "请按本仓库提交规范（feat:/docs:/fix:/refactor:，简洁中文说明）整理并执行本地 "
        "git add 与 git commit（仅本地提交，不要自动 git push）。"
    )
    print(json.dumps({"decision": "continue", "reason": reason}, ensure_ascii=False))


if __name__ == "__main__":
    main()
