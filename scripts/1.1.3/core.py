#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""1.1.3 修复验收套件 · 公共基建。

这是一套**验收脚本**，不是发现问题用的扫描器：`docs/reports/产品缺陷修复清单-20261209.md`
里 N1–N19 是 1.1.3-beta 的修复项，本套件把每一项写成一句"修复后应满足的
行为"，按验收口径构造输入、观察外部结果。

- 全部 PASS：这批修复项在 1.1.3-beta 上验收通过；
- FAIL：对应修复没生效/回归，详情里写明期望与实测；
- CHECK/MANUAL：前置不足（缺真人、缺模型加载器），不下结论。

它不替代长稳（`scripts/soak_test.py`）：长稳压"照做/不崩/轮换"，本套件压
"修复项逐条对得上"。也不重复 `acceptance_chat.py` 的玩法验收（走位/战斗/交互）。

设计约定：
- 只通过 RCON 操作；不传送真人玩家、不自动输入聊天热键；不改 `src/`。
- 判据优先"外部可观测"：实体坐标/血量/背包、方块状态、能力回显、桥接帧。
- 判定四态沿用长稳：PASS / FAIL / CHECK / MANUAL。
- 每条用例自带 cleanup；NaN/窒息/主线程冻结这类"可能把服搞脏"的用例，
  跑完统一走 `repair()`（坐标非有限值 → 下线重上线）。

复用：RCON 协议实现、验收基础常量借 `scripts/acceptance_chat.py` 的
`RconClient`，场地复位借 `scripts/soak/primitives.py`（保持和长稳同一套
场地/复位语义，避免两套坐标漂移）。
"""
from __future__ import annotations

import json
import math
import os
import re
import signal
import sys
import time
import traceback
from dataclasses import dataclass, field
from typing import Callable, Optional

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPTS_DIR = os.path.dirname(HERE)
ROOT = os.path.dirname(SCRIPTS_DIR)

for _p in (SCRIPTS_DIR, HERE):
    if _p not in sys.path:
        sys.path.insert(0, _p)

import acceptance_chat as ac            # noqa: E402  (RconClient / 日志解析)
from soak import primitives as P        # noqa: E402  (场地常量与复位)

RUN_DIR = os.path.join(ROOT, "run")
# 日志目录默认 run/logs；测试服从快照启动时用 ANGELA_LOG_DIR 指到快照的 logs。
LOG_DIR = os.environ.get("ANGELA_LOG_DIR") or os.path.join(RUN_DIR, "logs")
DEBUG_LOG = os.path.join(LOG_DIR, "debug.log")
LATEST_LOG = os.path.join(LOG_DIR, "latest.log")
SERVER_PROPERTIES = os.path.join(RUN_DIR, "server.properties")
OUT_DIR = os.path.join(RUN_DIR, "1.1.3")
MODELS_YML = os.path.join(RUN_DIR, "config", "angelavatar", "models.yml")
COMMON_YML = os.path.join(RUN_DIR, "config", "angelavatar", "common.yml")
BEHAVIOR_YML = os.path.join(RUN_DIR, "config", "angelavatar", "behavior.yml")

AVATAR = P.AVATAR                    # angel_avatar_001
TARGET = P.TARGET_AVATAR             # angel_avatar_002
THIRD = "angel_avatar_003"
AVATARS = (AVATAR, TARGET, THIRD)
HOME = (P.X, P.GROUND, P.Z)          # (4.5, 201, 4.5)

MOCK_PORT_DEFAULT = 6299             # 假 AstrBot 的 WS 端口（避开真插件 6199）
MOCK_CTL_OFFSET = 1                  # 控制口 = WS 端口 + 1

# 判定用词：这些回显说明"参数/能力层把请求挡下了"
REJECT_MARKERS = (
    "参数校验失败", "未知参数", "不支持", "不可用", "非法", "无效", "越界",
    "超出", "不能", "必须", "failed", "失败", "拒绝", "未找到", "已移除",
    "已禁用", "禁用", "未注册", "不存在", "仅支持", "不在允许", "冷却中",
)
# 回显里出现这些说明"请求被受理了"
ACCEPT_MARKERS = ("已受理", "已开始", "已触发", "已发起", "已派发", "RUNNING",
                  "在走", "正在", "入队", "accepted")


def looks_rejected(echo: str) -> bool:
    """回显像不像"被挡下了"。空回显（RCON 断线）不算拒绝。"""
    e = (echo or "").strip()
    return bool(e) and any(m in e for m in REJECT_MARKERS)


def looks_accepted(echo: str) -> bool:
    e = (echo or "").strip()
    return bool(e) and not looks_rejected(e)


def read_rcon_conf() -> tuple[str, int, str]:
    """从 run/server.properties 取 RCON 配置，环境变量可覆盖（CI/远程用）。"""
    host = os.environ.get("AV_RCON_HOST", "127.0.0.1")
    port = int(os.environ.get("AV_RCON_PORT", "0") or 0)
    password = os.environ.get("AV_RCON_PASS", "")
    if not port or not password:
        try:
            with open(SERVER_PROPERTIES, "r", encoding="utf-8", errors="replace") as f:
                for line in f:
                    line = line.strip()
                    if line.startswith("rcon.port="):
                        port = port or int(line.split("=", 1)[1].strip())
                    elif line.startswith("rcon.password="):
                        password = password or line.split("=", 1)[1].strip()
        except OSError:
            pass
    return host, port or 25575, password or "angelavatar_test"


def read_text(path: str) -> str:
    try:
        with open(path, "r", encoding="utf-8", errors="replace") as f:
            return f.read()
    except OSError:
        return ""


def yaml_scalar(text: str, key: str) -> str:
    """从 yml 里取一个 `key: value` 的裸值（够用即可，不引第三方 yaml）。"""
    m = re.search(rf"^\s*{re.escape(key)}\s*:\s*(.+?)\s*$", text, re.MULTILINE)
    if not m:
        return ""
    v = m.group(1).strip()
    if len(v) >= 2 and v[0] == v[-1] and v[0] in "\"'":
        v = v[1:-1]
    return v


def mock_url(port: int = MOCK_PORT_DEFAULT) -> str:
    return f"ws://127.0.0.1:{port}/"


def models_point_to_mock(port: int = MOCK_PORT_DEFAULT) -> bool:
    text = read_text(MODELS_YML)
    if not text:
        return False
    urls = re.findall(r"^\s*(?:-\s*)?astrbot_url\s*:\s*[\"']?([^\"'\s]+)", text, re.MULTILINE)
    return bool(urls) and all(u.rstrip("/") == mock_url(port).rstrip("/") for u in urls)


def tokens_from_config() -> list[str]:
    """收集可能出现在日志里的 token（models.yml 实例级 + common.yml 全局）。"""
    out = []
    for text in (read_text(MODELS_YML), read_text(COMMON_YML)):
        for m in re.finditer(r"^\s*(?:-\s*)?astrbot_token\s*:\s*[\"']?([^\"'\s]+)", text, re.MULTILINE):
            tok = m.group(1).strip()
            if len(tok) >= 8 and tok not in out:
                out.append(tok)
    return out


# ---------------------------------------------------------------------------
# 结果与用例
# ---------------------------------------------------------------------------
STATUSES = ("PASS", "FAIL", "CHECK", "MANUAL")


@dataclass
class Outcome:
    status: str
    detail: str
    evidence: list = field(default_factory=list)

    def __post_init__(self):
        if self.status not in STATUSES:
            raise ValueError(f"非法判定: {self.status}")


def ok(detail: str, evidence: Optional[list] = None) -> Outcome:
    return Outcome("PASS", detail, evidence or [])


def bad(detail: str, evidence: Optional[list] = None) -> Outcome:
    return Outcome("FAIL", detail, evidence or [])


def weak(detail: str, evidence: Optional[list] = None) -> Outcome:
    return Outcome("CHECK", detail, evidence or [])


def manual(detail: str, evidence: Optional[list] = None) -> Outcome:
    return Outcome("MANUAL", detail, evidence or [])


@dataclass
class Case:
    key: str
    item: str                 # 对应验收条目（N1..N19 / E 备忘 / X 决策）
    title: str
    needs: tuple              # ("rcon",) ("rcon","bridge") ("rcon","player")
    steps: str
    func: Callable[["Harness"], Outcome]
    fix: str = ""             # 期望的修复后行为，失败时打印
    destructive: bool = False  # 可能污染世界/主线程，--safe-only 时跳过


CASES: list[Case] = []
BY_KEY: dict[str, Case] = {}


def register(*cases: Case) -> None:
    for c in cases:
        if c.key in BY_KEY:
            raise RuntimeError(f"用例 key 重复: {c.key}")
        BY_KEY[c.key] = c
        CASES.append(c)


# ---------------------------------------------------------------------------
# Harness：RCON + 日志探针 + 环境探活
# ---------------------------------------------------------------------------
class Harness:
    def __init__(self, mock=None, verbose: bool = False):
        host, port, password = read_rcon_conf()
        self.rcon = ac.RconClient(host, port, password)
        self.mock = mock                  # mockctl.MockCtl | None
        self.verbose = verbose
        self._marks: dict[str, int] = {}
        self.connected = False

    # ---- RCON ----
    def connect(self) -> None:
        self.rcon.connect()
        self.connected = True

    def cmd(self, command: str) -> str:
        if self.verbose:
            print(f"    [rcon] {command}", flush=True)
        for attempt in (0, 1):
            try:
                return self.rcon.command(command)
            except Exception as exc:      # noqa: BLE001 —— RCON 断线要能自愈
                if attempt == 0:
                    time.sleep(0.3)
                    try:
                        self.rcon.close()
                        self.rcon.connect()
                        continue
                    except Exception:     # noqa: BLE001
                        pass
                print(f"    [rcon-err] {command[:90]} -> {exc}", flush=True)
                return ""
        return ""

    def reconnect(self) -> None:
        """重建 RCON 连接：主线程被卡时会留下迟到的响应，重连才能避免串包。"""
        try:
            self.rcon.close()
        except Exception:                 # noqa: BLE001
            pass
        time.sleep(0.3)
        self.rcon.connect()
        self.connected = True

    def close(self) -> None:
        try:
            self.rcon.close()
        except Exception:                 # noqa: BLE001
            pass

    # ---- 日志探针 ----
    def mark(self, name: str = "default", path: str = DEBUG_LOG) -> int:
        try:
            self._marks[name] = os.path.getsize(path)
        except OSError:
            self._marks[name] = 0
        return self._marks[name]

    def since(self, name: str = "default", path: str = DEBUG_LOG) -> str:
        start = self._marks.get(name, 0)
        try:
            size = os.path.getsize(path)
        except OSError:
            return ""
        if size < start:                  # 日志被轮转/重写
            start = 0
        try:
            with open(path, "r", encoding="utf-8", errors="replace") as f:
                f.seek(start)
                return f.read()
        except OSError:
            return ""

    def grep(self, pattern: str, name: str = "default", path: str = DEBUG_LOG) -> list:
        rx = re.compile(pattern)
        return [ln for ln in self.since(name, path).splitlines() if rx.search(ln)]

    # ---- 实体探针 ----
    def exists(self, avatar: str) -> bool:
        return "entity data" in (self.cmd(f"data get entity {avatar} Pos") or "")

    def pos(self, avatar: str = AVATAR):
        """读坐标；读不到返回 None，读到 NaN/Infinity 原样返回（由 repair 处理）。"""
        r = self.cmd(f"data get entity {avatar} Pos") or ""
        m = re.search(r"\[([-\w.+]+)d,\s*([-\w.+]+)d,\s*([-\w.+]+)d\]", r)
        if not m:
            return None
        try:
            return tuple(float(v) for v in m.groups())
        except ValueError:
            return None

    def rotation(self, avatar: str = AVATAR):
        r = self.cmd(f"data get entity {avatar} Rotation") or ""
        m = re.search(r"\[([-\w.+]+)f,\s*([-\w.+]+)f\]", r)
        if not m:
            return None
        try:
            return tuple(float(v) for v in m.groups())
        except ValueError:
            return None

    def health(self, avatar: str = AVATAR) -> Optional[float]:
        r = self.cmd(f"data get entity {avatar} Health") or ""
        m = re.search(r"entity data:\s*([-\d.]+)f", r)
        return float(m.group(1)) if m else None

    def inventory(self, avatar: str = AVATAR) -> str:
        return self.cmd(f"data get entity {avatar} Inventory") or ""

    def block_items(self, x: int, y: int, z: int) -> str:
        return self.cmd(f"data get block {x} {y} {z} Items") or ""

    def block_is(self, x: int, y: int, z: int, spec: str) -> bool:
        return (self.cmd(f"execute if block {x} {y} {z} {spec}") or "").strip() == "Test passed"

    def is_loaded(self, x: int, y: int, z: int) -> bool:
        return (self.cmd(f"execute if loaded {x} {y} {z}") or "").strip() == "Test passed"

    def real_players(self) -> list:
        """RCON `list` 里排除假人。

        假人的游戏内显示名是中文（天使一号机…），不是实体 id，也没有 CustomName
        标签可读；只能从 models.yml 的 display_name 反查，再叠加 id 前缀兜底。
        """
        fake_names = set()
        for m in re.finditer(r"^\s*(?:-\s*)?display_name\s*:\s*[\"']?([^\"'\n]+)",
                             read_text(MODELS_YML), re.MULTILINE):
            name = m.group(1).strip()
            if name:
                fake_names.add(name)
        for av in AVATARS:
            r = self.cmd(f"data get entity {av} CustomName") or ""
            m = re.search(r'"(.*)"', r)
            if m:
                fake_names.add(m.group(1))
        out = []
        for name in self.online_players():
            if name in fake_names or name.startswith("angel_avatar_"):
                continue
            out.append(name)
        return out

    def online_players(self) -> list:
        r = self.cmd("list") or ""
        m = re.search(r"players online:\s*(.*)$", r)
        if not m:
            return []
        return [x.strip() for x in m.group(1).split(",") if x.strip()]

    def ensure_avatars(self) -> list:
        revived = []
        for av in AVATARS:
            if not self.exists(av):
                self.cmd(f"angela set {av} online")
                revived.append(av)
                time.sleep(1.6)
        return revived

    # ---- 常用动作 ----
    def status_text(self, primitive: str, avatar: str = AVATAR) -> str:
        return self.cmd(f"angela set {avatar} {primitive} status") or ""

    def state(self, primitive: str, avatar: str = AVATAR) -> str:
        m = re.search(r"state=([A-Z_]+)", self.status_text(primitive, avatar))
        return m.group(1) if m else ""

    def fire(self, primitive: str, args: str = "", avatar: str = AVATAR) -> str:
        suffix = f" {args}" if args else ""
        return self.cmd(f"angela set {avatar} {primitive} act{suffix}")

    def stop_all(self) -> None:
        for av in AVATARS:
            self.cmd(f"angela set {av} stop_all act")

    def stop(self, primitive: str, avatar: str = AVATAR) -> None:
        self.cmd(f"angela set {avatar} {primitive} stop")

    def tp(self, avatar: str, x: float, y: float, z: float, yaw: float = 0.0) -> None:
        self.cmd(f"tp {avatar} {x} {y} {z} {yaw} 0")

    def heal(self, avatar: str = AVATAR) -> None:
        self.cmd(f"effect give {avatar} minecraft:instant_health 1 10 true")
