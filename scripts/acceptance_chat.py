#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
AngelAvatar 1.1.2-beta 客户端验收编排器（RCON + 聊天栏热键）

玩家在游戏聊天栏输入：
  1      运行当前批次的下一个测试项
  2      重测当前测试项
  #n     跳到当前批次第 n 项并运行（n 从 1 开始）
  0/list 重新显示列表
  skip   跳过当前项（不运行，直接下一项）
  stop   中断当前批次（停止假人全部任务）
  help   帮助

用法：
  python3 scripts/acceptance_chat.py --player supdriver
  python3 scripts/acceptance_chat.py --player supdriver --block A,B,C
  python3 scripts/acceptance_chat.py --list
  python3 scripts/acceptance_chat.py --run B2 --player supdriver --allow-offline

说明：
- 只通过 RCON 下发命令，不修改模组源码。
- 聊天检测读取 run/logs/latest.log，兼容 [Not Secure]、队伍/称号前缀、
  <玩家名> 与 [前缀] <玩家名> 等常见格式。
- 默认批次 A/B/C 是当前可验收项；D 组是“正在修/待合并”项，默认不跑，
  加 --include-held 才加入。
"""

from __future__ import annotations

import argparse
import json
import os
import queue
import re
import socket
import struct
import subprocess
import sys
import threading
import time
import traceback
from dataclasses import dataclass, field
from typing import Callable, Optional

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
# 日志目录默认 run/logs；测试服从快照启动时用 ANGELA_LOG_DIR 指到快照的 logs。
LOG_DIR = os.environ.get("ANGELA_LOG_DIR") or os.path.join(ROOT, "run", "logs")
LOG_PATH = os.path.join(LOG_DIR, "latest.log")
DEBUG_LOG_PATH = os.path.join(LOG_DIR, "debug.log")
RESULT_PATH = os.path.join(ROOT, "run", "acceptance_results.jsonl")

AVATAR = "angel_avatar_001"
TARGET_AVATAR = "angel_avatar_002"
RCON_HOST = "127.0.0.1"
RCON_PORT = 25575
RCON_PASS = "angelavatar_test"

# 主测试台：地面方块 y=80，站立脚位 y=81，范围 x/z 0..15。
FLOOR_Y = 80
FEET_Y = 81
VIEWER = (7.5, 81.5, 23.5, 180.0, 18.0)   # x,y,z,yaw,pitch；z=23 是观看台
TOP_VIEWER = (7.5, 319.0, 23.5, 180.0, 18.0)

FAKE_NAMES = {
    "angel_avatar_001", "angel_avatar_002", "angel_avatar_003",
    "天使一号机", "矿工伙伴", "护卫伙伴",
}


# ---------------------------------------------------------------------------
# RCON
# ---------------------------------------------------------------------------
class RconClient:
    def __init__(self, host: str, port: int, password: str):
        self.host, self.port, self.password = host, port, password
        self.sock: Optional[socket.socket] = None
        self.req_id = 0

    def connect(self):
        self.close()
        self.sock = socket.create_connection((self.host, self.port), timeout=5.0)
        self.sock.settimeout(8.0)
        self._send_packet(3, self.password)
        rid, _, _ = self._recv_packet()
        if rid == -1:
            raise RuntimeError("RCON 认证失败，检查 run/server.properties 的 rcon.password")

    def close(self):
        if self.sock:
            try:
                self.sock.close()
            except OSError:
                pass
            self.sock = None

    def command(self, cmd: str) -> str:
        if not self.sock:
            self.connect()
        self._send_packet(2, cmd)
        _, _, body = self._recv_packet()
        return body.strip("\x00").strip()

    def _send_packet(self, ptype: int, body: str):
        self.req_id = (self.req_id + 1) & 0x7FFFFFFF
        data = body.encode("utf-8") + b"\x00\x00"
        self.sock.sendall(struct.pack("<iii", len(data) + 8, self.req_id, ptype) + data)

    def _recv_packet(self):
        raw_len = self._recv_exact(4)
        length = struct.unpack("<i", raw_len)[0]
        payload = self._recv_exact(length)
        rid, ptype = struct.unpack("<ii", payload[:8])
        return rid, ptype, payload[8:-2].decode("utf-8", errors="replace")

    def _recv_exact(self, n: int) -> bytes:
        buf = bytearray()
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise ConnectionError("RCON 连接已断开")
            buf.extend(chunk)
        return bytes(buf)


# ---------------------------------------------------------------------------
# 聊天日志解析
# ---------------------------------------------------------------------------
# 行首： [08Dec2026 20:21:01.686] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: ...
_LINE_A = re.compile(r"^\[[^\]]+\]\s+\[([^\]]+)\]\s+\[[^\]]*\]:\s?(.*)$")
_LINE_B = re.compile(r"^\[[^\]]+\]\s+\[([^\]]+)\]:\s?(.*)$")
# 正文： [Not Secure] [VIP] <玩家名> 消息；允许前缀括号注入，也允许 <[VIP] 名字>
_CHAT = re.compile(r"^(?:\[[^\]]{0,48}\]\s*)*<([^<>]{1,64})>\s?(.*)$")


def parse_chat_line(line: str) -> Optional[tuple[str, str]]:
    m = _LINE_A.match(line) or _LINE_B.match(line)
    if not m:
        return None
    tag, rest = m.group(1), m.group(2)
    if "Server thread" not in tag or "INFO" not in tag:
        return None
    cm = _CHAT.match(rest)
    if not cm:
        return None
    sender = cm.group(1).strip()
    # 名字里带 [VIP] / [称号] 时剥掉前缀，保留真正的玩家名
    sender = re.sub(r"^(?:\[[^\]]+\]\s*)+", "", sender).strip()
    msg = cm.group(2).strip()
    if not sender or not msg:
        return None
    return sender, msg


# ---------------------------------------------------------------------------
# 测试用例
# ---------------------------------------------------------------------------
@dataclass
class Case:
    key: str
    block: str
    title: str
    steps: str
    prepare: Callable[["Harness"], None]
    action: Callable[["Harness"], tuple[Optional[bool], str]]
    viewer: tuple = VIEWER
    hold: bool = False
    note: str = ""


def _cmd(h: "Harness", cmd: str) -> str:
    return h.cmd(cmd)


def _status(h: "Harness", action: str, avatar: str = AVATAR) -> str:
    return h.cmd(f"angela set {avatar} {action} status")


def _state(status_text: str) -> str:
    m = re.search(r"state=([A-Z_]+)", status_text)
    return m.group(1) if m else ""


def _move(h: "Harness", x: float, y: float, z: float, fuzzy: bool = False,
          tolerance: float = 2.0, mode: str = "walk") -> str:
    args = f"x={x} y={y} z={z} mode={mode}"
    if fuzzy:
        args += f" coord_mode=fuzzy tolerance={tolerance}"
    return h.cmd(f"angela set {AVATAR} move act {args}")


def _follow(h: "Harness", target: str, duration: int = 0, min_dist: float = 1.0,
            max_dist: float = 2.5) -> str:
    args = f"target={target} min_dist={min_dist} max_dist={max_dist}"
    if duration > 0:
        args += f" duration_ticks={duration}"
    return h.cmd(f"angela set {AVATAR} follow act {args}")


# --- A 组：战斗整活 -------------------------------------------------------
A1_ZOMBIE = "@e[type=minecraft:zombie,tag=a1dummy,limit=1]"
N1_ZOMBIE = "@e[type=minecraft:zombie,tag=n1dummy,limit=1]"


def prep_a1(h: "Harness"):
    h.cmd("kill @e[type=minecraft:zombie,x=0,y=70,z=0,distance=..30]")
    h.cmd('summon minecraft:zombie 6.5 81 4.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,CustomName:\'"A1Dummy"\',Tags:["a1dummy"]}')
    h.cmd(f"tp {AVATAR} 4.5 81 4.5 0 0")
    h.cmd(f"item replace entity {AVATAR} hotbar.0 with minecraft:iron_sword 1")
    h.cmd(f"effect give {AVATAR} minecraft:instant_health 1 10 true")
    time.sleep(0.4)


def run_a1(h: "Harness"):
    yaw0 = h.rotation(AVATAR)
    h.mark_log()
    h.cmd(f"angela set {AVATAR} kill_aura act duration_ticks=80 spin_speed=90 click_interval_ticks=2")
    time.sleep(5.6)
    yaw1 = h.rotation(AVATAR)
    zp = h.pos(A1_ZOMBIE)
    zh = h.health(A1_ZOMBIE)
    spun = yaw0 is not None and yaw1 is not None and abs(((yaw1 - yaw0 + 180.0) % 360.0) - 180.0) > 15.0
    hit = zp is None or (zh is not None and zh < 20.0)
    st = _state(_status(h, "kill_aura"))
    ok = spun and hit and st != "ERROR"
    detail = f"旋转={spun} 僵尸受击/死亡={hit} 状态={st or '?'} 僵尸位置={zp}"
    return ok, detail


# --- B 组：寻路稳健性 -----------------------------------------------------
def prep_b1(h: "Harness"):
    h.cmd(f"tp {AVATAR} 3.5 81 4.5 0 0")
    h.cmd("setblock 5 81 4 minecraft:stone")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_b1(h: "Harness"):
    _move(h, 7.5, 81, 4.5)
    time.sleep(6.0)
    p = h.pos(AVATAR)
    ok = p is not None and p[0] > 6.2 and abs(p[1] - 81.0) < 0.8
    return ok, f"终点={h.fmt(p)}（期望 x>6.2，翻过 1 格台阶）"


def prep_b2(h: "Harness"):
    # 3 格高、z=0..9 的整墙，目标在墙后同一高度；无垫脚方块，只能绕行。
    h.cmd("fill 5 81 0 5 83 9 minecraft:stone")
    h.cmd(f"tp {AVATAR} 2.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.4)


def run_b2(h: "Harness"):
    _move(h, 9.5, 81, 4.5)
    time.sleep(10.0)
    p = h.pos(AVATAR)
    ok = p is not None and p[0] > 8.2
    st = _state(_status(h, "move"))
    return ok, f"终点={h.fmt(p)}，状态={st or '?'}（期望绕过 z=10 一侧，x>8.2）"


def prep_b3(h: "Harness"):
    h.cmd("setblock 4 80 4 minecraft:sand")
    h.cmd("setblock 4 81 4 minecraft:cactus")
    h.cmd(f"tp {AVATAR} 3.5 81 3.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_b3(h: "Harness"):
    _move(h, 5.5, 81, 5.5)
    time.sleep(5.0)
    p = h.pos(AVATAR)
    hp = h.health(AVATAR)
    ok = (p is not None and p[0] > 5.0 and p[2] > 5.0
          and hp is not None and hp >= 19.5)
    return ok, f"终点={h.fmt(p)}，血量={hp}（期望绕过仙人掌，血量仍为 20）"


def prep_b4(h: "Harness"):
    # 顶层：方块 y=318，脚位 y=319（getMaxY()=319）。
    h.cmd("fill 0 319 0 15 330 15 minecraft:air")
    h.cmd("fill 0 318 0 15 318 15 minecraft:stone")
    h.cmd("fill 0 318 20 15 318 24 minecraft:stone")
    h.cmd("fill 0 319 20 15 330 24 minecraft:air")
    h.cmd(f"tp {AVATAR} 4.5 319 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.8)


def run_b4(h: "Harness"):
    _move(h, 10.5, 319, 4.5)
    time.sleep(6.0)
    p = h.pos(AVATAR)
    ok = p is not None and p[0] > 9.5 and abs(p[1] - 319.0) < 0.7
    st = _state(_status(h, "move"))
    return ok, f"终点={h.fmt(p)}，状态={st or '?'}（期望顶层 x>9.5、y≈319）"


def prep_b5(h: "Harness"):
    h.cmd(f"tp {AVATAR} 3.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_b5(h: "Harness"):
    # fuzzy 半径 4：应停在距目标约 4 格处，而不是走到目标脚下。
    _move(h, 11.5, 81, 4.5, fuzzy=True, tolerance=4.0)
    time.sleep(5.0)
    p = h.pos(AVATAR)
    dist = abs(11.5 - p[0]) if p else 99.0
    st = _state(_status(h, "move"))
    ok = p is not None and 3.3 <= dist <= 4.8 and st != "ERROR"
    return ok, f"停点={h.fmt(p)}，距目标={dist:.2f}（fuzzy=4，期望 3.3~4.8）"


# --- C 组：失败上报 / 跨维度 / 通知 --------------------------------------
def prep_c1(h: "Harness"):
    # 1x1x2 的密闭石盒，目标在盒外同一高度 -> 水平卡死 40 tick 后应 FAILED。
    h.cmd("fill 1 81 3 3 82 5 minecraft:stone")
    h.cmd("fill 2 81 4 2 82 4 minecraft:air")
    h.cmd(f"tp {AVATAR} 2.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_c1(h: "Harness"):
    h.mark_log()
    _move(h, 8.5, 81, 4.5)
    time.sleep(4.2)
    st = _status(h, "move")
    log = h.log_since_mark()
    h.cmd("fill 1 81 3 3 82 5 minecraft:air")
    h.cmd(f"tp {AVATAR} 4.5 81 4.5 0 0")
    ok = "state=ERROR" in st and ("移动卡死" in log or "失败结束" in log)
    return ok, f"状态={_state(st) or '?'}，日志含卡死/失败={('移动卡死' in log or '失败结束' in log)}"


def prep_c2(h: "Harness"):
    h.ensure_avatar(TARGET_AVATAR)
    h.cmd(f"angela set {TARGET_AVATAR} stop_all act")
    h.cmd(f"tp {TARGET_AVATAR} 10.5 81 10.5 0 0")
    h.cmd(f"tp {AVATAR} 4.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.5)


def run_c2(h: "Harness"):
    h.mark_log()
    _follow(h, TARGET_AVATAR, duration=0, min_dist=1.0, max_dist=2.5)
    time.sleep(2.0)
    h.cmd(f"angela set {TARGET_AVATAR} offline")
    time.sleep(11.5)
    st = _status(h, "follow")
    log = h.log_since_mark()
    failed = "state=ERROR" in st and ("跟随目标已离线" in log or "离开当前维度" in log)
    # 失败后 LOCOMOTION 通道应释放：再发一个短 move 不应被旧任务卡住。
    _move(h, 6.5, 81, 4.5)
    time.sleep(0.8)
    st2 = _status(h, "move")
    released = "未找到" not in st2 and _state(st2) in ("RUNNING", "IDLE", "COOLDOWN")
    h.cmd(f"angela set {TARGET_AVATAR} online")
    return failed and released, f"follow→{_state(st) or '?'}，通道释放={released}，move→{_state(st2) or '?'}"


def prep_c3(h: "Harness"):
    h.ensure_avatar(TARGET_AVATAR)
    h.cmd(f"angela set {TARGET_AVATAR} stop_all act")
    h.cmd(f"tp {TARGET_AVATAR} 10.5 81 10.5 0 0")
    h.cmd(f"tp {AVATAR} 4.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.5)


def run_c3(h: "Harness"):
    h.mark_log()
    _follow(h, TARGET_AVATAR, duration=0, min_dist=1.0, max_dist=2.5)
    time.sleep(1.5)
    h.cmd(f"execute in minecraft:the_nether run tp {TARGET_AVATAR} 0 64 0")
    # 同维度不匹配也走 MAX_MISSING_TICKS=200（10s）超时，必须等满再断言。
    time.sleep(11.5)
    st = _status(h, "follow")
    log = h.log_since_mark()
    ok = "state=ERROR" in st and ("离开当前维度" in log or "已离线" in log or "跟随目标" in log)
    h.cmd(f"execute in minecraft:overworld run tp {TARGET_AVATAR} 10.5 81 10.5 0 0")
    return ok, f"状态={_state(st) or '?'}（期望跨维度后 ERROR 并释放通道）"


def prep_c4(h: "Harness"):
    h.ensure_avatar(TARGET_AVATAR)
    h.cmd(f"angela set {TARGET_AVATAR} stop_all act")
    h.cmd(f"tp {TARGET_AVATAR} 8.5 81 4.5 0 0")
    h.cmd(f"tp {AVATAR} 4.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.5)


def run_c4(h: "Harness"):
    bridge = h.cmd(f"angela set {AVATAR} bridge status")
    h.mark_log()
    if "CONNECTED" not in bridge:
        return None, f"WS 未连接（{bridge[:80]}），本项需真实插件在线后重测"
    _follow(h, TARGET_AVATAR, duration=60, min_dist=1.0, max_dist=2.5)
    time.sleep(5.0)
    st = _state(_status(h, "follow"))
    plugin_log = h.docker_log_contains(["任务结束", "task_finished", "finish_cause"], seconds=20)
    if plugin_log is True:
        return True, f"follow 自然超时→{st or '?'}，插件日志收到 task_finished/任务结束"
    if plugin_log is False:
        return None, f"follow 自然超时→{st or '?'}；模组侧已结束，但插件日志未记录，需看 AI 是否自行决定继续跟随"
    return None, f"follow 自然超时→{st or '?'}；docker 不可用，无法自动确认 task_finished，需看 AI 反应"


# --- D 组：正在修/待合并（默认不跑） -------------------------------------
def prep_d1(h: "Harness"):
    h.cmd("setblock 5 80 4 minecraft:stone")
    h.cmd("setblock 5 81 4 minecraft:stone_slab[type=bottom]")
    h.cmd(f"tp {AVATAR} 3.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_d1(h: "Harness"):
    _move(h, 5.5, 81, 4.5)
    time.sleep(4.0)
    p = h.pos(AVATAR)
    ok = p is not None and abs(p[0] - 5.5) < 0.45 and abs(p[1] - 81.5) < 0.3
    return ok, f"终点={h.fmt(p)}（期望站在半砖顶 y=81.5）"


def prep_d2(h: "Harness"):
    h.cmd("setblock 5 80 4 minecraft:dirt")
    h.cmd("setblock 5 81 4 minecraft:farmland[moisture=7]")
    h.cmd(f"tp {AVATAR} 3.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_d2(h: "Harness"):
    _move(h, 5.5, 81, 4.5)
    time.sleep(4.0)
    p = h.pos(AVATAR)
    ok = p is not None and abs(p[0] - 5.5) < 0.45 and abs(p[1] - 81.9375) < 0.3
    return ok, f"终点={h.fmt(p)}（期望站在农田顶 y=81.9375）"


def prep_d3(h: "Harness"):
    h.cmd("setblock 5 80 4 minecraft:stone")
    h.cmd("setblock 5 81 4 minecraft:oak_fence")
    h.cmd(f"tp {AVATAR} 3.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_d3(h: "Harness"):
    _move(h, 5.5, 81, 4.5)
    time.sleep(4.0)
    p = h.pos(AVATAR)
    ok = p is not None and abs(p[0] - 5.5) < 0.45 and abs(p[1] - 82.5) < 0.35
    return ok, f"终点={h.fmt(p)}（期望站在栅栏顶 y=82.5）"


def prep_d4(h: "Harness"):
    # 旧 G2：目标高 6 格且水平距离 <1.6 的密闭空腔；修复后应 40 tick 失败，不再原地蹦迪。
    h.cmd("fill 1 81 3 3 88 5 minecraft:stone")
    h.cmd("fill 2 81 4 2 82 4 minecraft:air")
    h.cmd(f"tp {AVATAR} 2.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_d4(h: "Harness"):
    h.mark_log()
    _move(h, 2.5, 87, 4.5)
    time.sleep(4.2)
    st = _status(h, "move")
    log = h.log_since_mark()
    ok = "state=ERROR" in st and ("移动卡死" in log or "失败结束" in log)
    h.cmd("fill 1 81 3 3 88 5 minecraft:air")
    return ok, f"状态={_state(st) or '?'}（期望 ERROR，不再无限盲跳）"


def prep_d5(h: "Harness"):
    h.cmd(f"tp {AVATAR} 10.5 81 10.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_d5(h: "Harness"):
    # 传脚部空气坐标 y=82：应落到下方方块顶 y=81，且整数 x/z 居中到 +0.5。
    _move(h, 5.0, 81.0, 4.0)
    time.sleep(4.0)
    p = h.pos(AVATAR)
    ok = p is not None and abs(p[0] - 5.5) < 0.35 and abs(p[2] - 4.5) < 0.35 and abs(p[1] - 81.0) < 0.3
    return ok, f"终点={h.fmt(p)}（期望脚部空气坐标落到 (5.5,81,4.5)）"



# --- N 组：下一批（changelog 新变化） ------------------------------------
def _dist(a, b) -> float:
    return ((a[0]-b[0])**2 + (a[1]-b[1])**2 + (a[2]-b[2])**2) ** 0.5


def prep_n1(h: "Harness"):
    # 目标在 10 格外、16 格追击半径内，逼出 PathFollower 追击；NoAI 防止目标乱跑。
    # 临时关闭 PvP，避免在线玩家成为 kill_aura 的追击目标，测完恢复。
    h.cmd("angela config set enable_pvp false")
    h.cmd(f"tp {TARGET_AVATAR} 100.5 81 100.5 0 0")
    h.cmd("kill @e[type=!minecraft:player,x=0,y=70,z=0,distance=..20]")
    h.cmd("kill @e[type=minecraft:zombie,x=0,y=70,z=0,distance=..40]")
    h.cmd('summon minecraft:zombie 12.5 81 4.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,CustomName:\'"N1Dummy"\',Tags:["n1dummy"]}')
    h.cmd(f"tp {AVATAR} 2.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    h.cmd(f"item replace entity {AVATAR} hotbar.0 with minecraft:iron_sword 1")
    time.sleep(0.5)


def run_n1(h: "Harness"):
    p0 = h.pos(AVATAR)
    z0 = h.pos(N1_ZOMBIE)
    if not p0 or not z0:
        return False, "测试前置失败：假人或 N1Dummy 不在场"
    d0 = _dist(p0, z0)
    yaw0 = h.rotation(AVATAR)
    h.mark_log()
    h.cmd(f"angela set {AVATAR} kill_aura act duration_ticks=240 spin_speed=90 click_interval_ticks=2")
    min_d = d0
    hit = False
    for _ in range(26):
        time.sleep(0.5)
        p = h.pos(AVATAR)
        z = h.pos(N1_ZOMBIE)
        zh = h.health(N1_ZOMBIE)
        if z is None or (zh is not None and zh < 20.0):
            hit = True
        if p and z:
            min_d = min(min_d, _dist(p, z))
        if hit and d0 - min_d > 2.0:
            break
    yaw1 = h.rotation(AVATAR)
    spun = yaw0 is not None and yaw1 is not None and abs(((yaw1 - yaw0 + 180.0) % 360.0) - 180.0) > 15.0
    chased = d0 - min_d > 2.0
    ok = hit and chased and spun
    h.cmd("angela config set enable_pvp true")
    return ok, (f"起始距离={d0:.1f}，最近距离={min_d:.1f}，追击={chased}，"
                f"命中/死亡={hit}，旋转={spun}；头身同步与 0.2 格悬浮需客户端目视")


def prep_n2(h: "Harness"):
    # 无目标测试：临时关闭 PvP，确保在线玩家不会被当作追击目标。
    h.cmd("angela config set enable_pvp false")
    h.cmd(f"tp {TARGET_AVATAR} 100.5 81 100.5 0 0")
    h.cmd("kill @e[type=!minecraft:player,x=0,y=70,z=0,distance=..20]")
    h.cmd("kill @e[type=minecraft:zombie,x=0,y=70,z=0,distance=..40]")
    h.cmd(f"tp {AVATAR} 4.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.4)


def run_n2(h: "Harness"):
    p0 = h.pos(AVATAR)
    yaw0 = h.rotation(AVATAR)
    h.cmd(f"angela set {AVATAR} kill_aura act duration_ticks=80 spin_speed=90 click_interval_ticks=2")
    time.sleep(5.2)
    p1 = h.pos(AVATAR)
    yaw1 = h.rotation(AVATAR)
    moved = _dist(p0, p1) if p0 and p1 else 99.0
    spun = yaw0 is not None and yaw1 is not None and abs(((yaw1 - yaw0 + 180.0) % 360.0) - 180.0) > 15.0
    ok = moved < 0.8 and spun
    h.cmd("angela config set enable_pvp true")
    return ok, f"位移={moved:.2f}（无目标应 <0.8），旋转={spun}"


def prep_n5(h: "Harness"):
    h.cmd("setblock 5 80 4 minecraft:stone")
    h.cmd("setblock 5 81 4 minecraft:white_carpet")
    h.cmd(f"tp {AVATAR} 3.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_n5(h: "Harness"):
    _move(h, 5.5, 81, 4.5)
    time.sleep(4.0)
    p = h.pos(AVATAR)
    ok = p is not None and abs(p[0] - 5.5) < 0.35 and abs(p[1] - 81.0625) < 0.25
    return ok, f"终点={h.fmt(p)}（期望地毯顶 y=81.0625、x≈5.5）"


def prep_n8(h: "Harness"):
    h.cmd(f"tp {AVATAR} 4.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    time.sleep(0.3)


def run_n8(h: "Harness"):
    bridge = h.cmd(f"angela set {AVATAR} bridge status")
    if "CONNECTED" not in bridge:
        return None, f"WS 未连接（{bridge[:80]}），需插件在线后重测 /msg"
    tag = f"N8PING{int(time.time())}"
    h.cmd(f"msg {AVATAR} {tag}")
    time.sleep(3.0)
    plugin = h.docker_log_contains([tag, "whisper", "私聊"], seconds=20)
    if plugin is True:
        return True, f"已发送 /msg {tag}，插件侧日志出现该消息/whisper"
    if plugin is False:
        return None, f"已发送 /msg {tag}；模组侧已转发，但插件日志未记录，需看 AI 是否收到私聊并回应"
    return None, f"已发送 /msg {tag}；docker 不可用，无法自动确认，需看 AI 是否收到私聊"


# --- S/K 组：1.1.2-beta 增量（举盾、杀戮光环配置） -----------------------
def _mainhand_sword(h: "Harness"):
    h.cmd(f"item replace entity {AVATAR} weapon.mainhand with minecraft:netherite_sword")
    h.cmd(f"effect give {AVATAR} minecraft:instant_health 1 10")


def _shield_count(h: "Harness") -> int:
    inv = h.cmd(f"data get entity {AVATAR} Inventory")
    return inv.count('id: "minecraft:shield"')


def prep_s1(h: "Harness"):
    h.cmd(f"angela set {AVATAR} stop_all act")
    h.cmd("kill @e[type=!minecraft:player,x=0,y=70,z=0,distance=..20]")
    h.cmd(f"tp {AVATAR} 2.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR} minecraft:shield")
    h.cmd(f"give {AVATAR} minecraft:shield 3")
    _mainhand_sword(h)
    time.sleep(0.4)


def run_s1(h: "Harness"):
    before = _shield_count(h)
    h.cmd(f"angela set {AVATAR} shield_block act duration_ticks=120")
    time.sleep(0.8)
    st = _state(_status(h, "shield_block"))
    after = _shield_count(h)
    time.sleep(7.0)
    st_end = _state(_status(h, "shield_block"))
    equipped = before - after == 1
    ok = st == "RUNNING" and equipped and st_end == "IDLE"
    return ok, (f"举盾中={st}，主背包盾牌 {before}→{after}（应少 1 面，自动进副手），"
                f"6 秒后={st_end}；副手举盾动作需客户端目视")


def prep_s2(h: "Harness"):
    h.cmd(f"angela set {AVATAR} stop_all act")
    h.cmd("kill @e[type=!minecraft:player,x=0,y=70,z=0,distance=..20]")
    h.cmd(f"tp {AVATAR} 2.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR} minecraft:shield")
    h.cmd(f"give {AVATAR} minecraft:shield 3")
    _mainhand_sword(h)
    h.cmd('summon minecraft:husk 8.5 81 4.5 {Tags:["sbdummy"],CustomName:\'"SBDummy"\','
          'CustomNameVisible:1b,NoAI:1b,Silent:1b,PersistenceRequired:1b}')
    time.sleep(0.4)


def run_s2(h: "Harness"):
    st0 = h.cmd(f"angela set {AVATAR} shield_block act target=SBDummy duration_ticks=200 stop_on_hit=true")
    time.sleep(0.9)
    st = _state(_status(h, "shield_block"))
    yaw_east = h.rotation(AVATAR)
    h.cmd("tp @e[type=minecraft:husk,tag=sbdummy,limit=1] 2.5 81 10.5")
    time.sleep(1.0)
    yaw_south = h.rotation(AVATAR)
    hp0 = h.health(AVATAR)
    dmg = h.cmd(f"damage {AVATAR} 5 minecraft:mob_attack by "
                f"@e[type=minecraft:husk,tag=sbdummy,limit=1]")
    time.sleep(0.3)
    st_hit = _state(_status(h, "shield_block"))
    for _ in range(4):
        time.sleep(0.25)
        st_hit = _state(_status(h, "shield_block"))
        if st_hit == "IDLE":
            break
    hp1 = h.health(AVATAR)
    h.cmd(f"angela set {AVATAR} stop_all act")
    aimed_east = yaw_east is not None and abs(((yaw_east + 90.0 + 180.0) % 360.0) - 180.0) < 25.0
    aimed_south = yaw_south is not None and abs(((yaw_south + 180.0) % 360.0) - 180.0) < 25.0
    blocked = hp0 is not None and hp1 is not None and abs(hp0 - hp1) < 0.01
    ended = st_hit in ("IDLE", "COOLDOWN")
    ok = ("已举盾" in st0) and st == "RUNNING" and aimed_east and aimed_south and blocked and ended
    return ok, (f"举盾={st}，面向东 yaw={yaw_east}，目标南移后 yaw={yaw_south}，"
                f"格挡后 HP {hp0}→{hp1}（应不变），stop_on_hit 结束态={st_hit}；"
                f"盾牌举起/平滑转身需客户端目视")


def prep_k1(h: "Harness"):
    h.cmd("angela config set enable_pvp false")
    h.cmd(f"angela set {AVATAR} stop_all act")
    h.cmd(f"tp {TARGET_AVATAR} 100.5 81 100.5 0 0")
    h.cmd("kill @e[type=!minecraft:player,x=0,y=70,z=0,distance=..20]")
    h.cmd(f"tp {AVATAR} 2.5 81 4.5 0 0")
    h.cmd(f"clear {AVATAR}")
    _mainhand_sword(h)
    h.cmd('summon minecraft:husk 4.0 81 4.5 {Tags:["kadummy"],CustomName:\'"KADummy"\','
          'CustomNameVisible:1b,NoAI:1b,Silent:1b,PersistenceRequired:1b}')
    h.cmd("attribute @e[type=minecraft:husk,tag=kadummy,limit=1] minecraft:max_health base set 500")
    h.cmd("data merge entity @e[type=minecraft:husk,tag=kadummy,limit=1] {Health:500f}")
    time.sleep(0.5)


def _ka_damage(h: "Harness") -> tuple:
    hp = h.health("@e[type=minecraft:husk,tag=kadummy,limit=1]")
    if hp is None:
        # health() 只认具名实体；直接读选择器
        r = h.cmd("data get entity @e[type=minecraft:husk,tag=kadummy,limit=1] Health")
        m = re.search(r":\s*([\d.]+)f", r)
        hp = float(m.group(1)) if m else None
    dmg = 500.0 - hp if hp is not None else None
    return hp, dmg


def run_k1(h: "Harness"):
    yaw0 = h.rotation(AVATAR)
    start = h.cmd(f"angela set {AVATAR} kill_aura act duration_ticks=100")
    for _ in range(13):
        time.sleep(0.5)
    yaw1 = h.rotation(AVATAR)
    st = _state(_status(h, "kill_aura"))
    hp, dmg = _ka_damage(h)
    h.cmd("angela config set enable_pvp true")
    spun = yaw0 is not None and yaw1 is not None and abs(((yaw1 - yaw0 + 180.0) % 360.0) - 180.0) > 15.0
    ok = ("转速 75" in start and "间隔 1" in start and "伤害 50%" in start
          and dmg is not None and dmg > 3.0 and spun and st == "IDLE")
    return ok, (f"启动参数={start.split('（', 1)[-1].rstrip('）...') if '（' in start else start}；"
                f"KADummy 掉血={0 if dmg is None else round(dmg, 2)}，旋转={spun}，终态={st}；"
                f"75°/t 转速与低伤害需客户端目视")


def run_k2(h: "Harness"):
    time.sleep(1.2)
    h.cmd("data merge entity @e[type=minecraft:husk,tag=kadummy,limit=1] {Health:500f}")
    time.sleep(0.3)
    yaw0 = h.rotation(AVATAR)
    start = h.cmd(f"angela set {AVATAR} kill_aura act duration_ticks=100 "
                  f"spin_speed=165 click_interval_ticks=3 damage_scale=0.1")
    for _ in range(13):
        time.sleep(0.5)
    yaw1 = h.rotation(AVATAR)
    st = _state(_status(h, "kill_aura"))
    hp, dmg = _ka_damage(h)
    h.cmd("angela config set enable_pvp true")
    spun = yaw0 is not None and yaw1 is not None and abs(((yaw1 - yaw0 + 180.0) % 360.0) - 180.0) > 15.0
    ok = ("转速 165" in start and "间隔 3" in start and "伤害 10%" in start
          and dmg is not None and 0.2 < dmg < 6.0 and spun and st == "IDLE")
    return ok, (f"启动参数={start.split('（', 1)[-1].rstrip('）...') if '（' in start else start}；"
                f"KADummy 掉血={0 if dmg is None else round(dmg, 2)}（应远低于默认 50%），"
                f"旋转={spun}，终态={st}；高转速/慢连点需客户端目视")


def prep_k3(h: "Harness"):
    h.cmd(f"angela set {AVATAR} stop_all act")


def run_k3(h: "Harness"):
    h.title("配置 GUI", "打开 AngelAvatar 配置 → 战斗")
    h.tell("检查新增三行：杀戮光环转速 / 攻击间隔 / 伤害倍率；调值保存后重进确认保留。", "yellow")
    h.tell("AV-102 已修复：改值保存后可按 #3 重跑 K1，看启动回显是否随 GUI 改变。", "yellow")
    return None, "MANUAL：GUI 三个新滑块是否显示、可调、保存后保留；配置生效问题见 AV-102"


CASES: list[Case] = [
    Case("A1", "A", "杀戮光环：喊话、转圈、命中僵尸",
         "看假人是否公屏喊 rua～杀～戮～光～环～，原地快速转圈，并砍到面前的僵尸。",
         prep_a1, run_a1),
    Case("B1", "B", "1 格台阶自动起跳",
         "假人从 x=3.5 越过 x=5 的 1 格石台阶走到 x=7.5。",
         prep_b1, run_b1),
    Case("B2", "B", "3 格高墙自动绕行",
         "假人从 x=2.5 走到墙后 x=9.5，墙在 x=5、z=0..9，应绕到 z=10 一侧。",
         prep_b2, run_b2),
    Case("B3", "B", "对角仙人掌不切角",
         "假人从 (3.5,3.5) 斜走到 (5.5,5.5)，(4,4) 是仙人掌；应绕开且不掉血。",
         prep_b3, run_b3),
    Case("B4", "B", "世界顶层（y=319）行走",
         "假人在 y=318 石台顶行走 x=4.5→10.5，头顶即建筑上限。",
         prep_b4, run_b4, viewer=TOP_VIEWER),
    Case("B5", "B", "fuzzy 半径 4 提前停",
         "目标 x=11.5，fuzzy=4；假人应停在距目标约 4 格处，而不是走到脚下。",
         prep_b5, run_b5),
    Case("C1", "C", "密闭石盒水平卡死 → FAILED",
         "假人被关在 1x1x2 石盒里，目标在盒外同一高度；40 tick 后应报错而不是 completed。",
         prep_c1, run_c1),
    Case("C2", "C", "跟随目标下线 → FAILED 并释放通道",
         "假人跟随 002，随后把 002 下线；约 10 秒后 follow 应 ERROR，之后还能接新 move。",
         prep_c2, run_c2),
    Case("C3", "C", "跟随目标跨维度 → FAILED",
         "假人跟随 002，随后把 002 传去下界；同维度校验应立刻结束 follow。",
         prep_c3, run_c3),
    Case("C4", "C", "follow 自然超时 → task_finished 通知",
         "follow duration_ticks=60，超时后应静默结束并给插件发 task_finished；看 AI 是否自行决定继续跟随。",
         prep_c4, run_c4, note="需要真实插件在线；插件日志无记录时按 MANUAL 处理"),
    Case("D1", "D", "半砖精准落脚（待合并）",
         "目标格是下半砖，期望脚位 y=81.5；当前工作区正在修，默认不跑。",
         prep_d1, run_d1, hold=True),
    Case("D2", "D", "农田精准落脚（待合并）",
         "目标格是农田，期望脚位 y=81.9375；默认不跑。",
         prep_d2, run_d2, hold=True),
    Case("D3", "D", "栅栏顶精准落脚（待合并）",
         "目标格是栅栏，期望脚位 y=82.5；默认不跑。",
         prep_d3, run_d3, hold=True),
    Case("D4", "D", "封闭空腔垂直盲跳（G2，待合并）",
         "目标高 6 格、水平距离 <1.6；修复后应 40 tick 失败，默认不跑。",
         prep_d4, run_d4, hold=True),
    Case("D5", "D", "脚部空气坐标居中（待合并）",
         "传脚部空气坐标，应落到 y=81 并把 x/z 居中到 5.5/4.5；默认不跑。",
         prep_d5, run_d5, hold=True),
    Case("N1", "N", "杀戮光环：有目标追击",
         "10 格外放 N1Dummy，kill_aura 应追击并命中；注意看头身同步和 0.2 格悬浮。",
         prep_n1, run_n1),
    Case("N2", "N", "杀戮光环：无目标原地转",
         "清空近处目标后 kill_aura 应原地旋转，水平位移 <0.8。",
         prep_n2, run_n2),
    Case("N3", "N", "半砖精准落脚（新）",
         "目标格是下半砖，期望脚位 y=81.5，水平到 5.5。",
         prep_d1, run_d1),
    Case("N4", "N", "农田精准落脚（新）",
         "目标格是农田，期望脚位 y=81.9375，水平到 5.5。",
         prep_d2, run_d2),
    Case("N5", "N", "地毯精准落脚（新）",
         "目标格是地毯，期望脚位 y=81.0625，水平到 5.5。",
         prep_n5, run_n5),
    Case("N6", "N", "脚部空气坐标居中（新）",
         "传脚部空气坐标，应落到 y=81 并把 x/z 居中到 5.5/4.5。",
         prep_d5, run_d5),
    Case("N7", "N", "封闭空腔垂直盲跳（新）",
         "目标高 6 格、水平 <1.6；应 40 tick 失败，不再无限盲跳。",
         prep_d4, run_d4),
    Case("N8", "N", "/msg 私聊接收（新）",
         "控制台向假人发 /msg；模组应转发 whisper chat 事件，插件/AI 应收到。",
         prep_n8, run_n8),
    Case("N9", "N", "仙人掌缓冲：绕行不掉血（新）",
         "B3 场景复测；新代码应绕开且不被仙人掌擦伤。",
         prep_b3, run_b3),
    Case("S1", "S", "举盾基础：自动切盾并持续格挡",
         "背包放 3 面盾，发动 shield_block 后应自动把 1 面切到副手并持续举盾约 6 秒，结束时收盾。",
         prep_s1, run_s1),
    Case("S2", "S", "举盾锁敌：平滑转身 + 格挡 + stop_on_hit",
         "目标 SBDummy 先在东侧、再移到南侧；假人应持续面向目标，挡住一次攻击后（stop_on_hit）立即收盾。",
         prep_s2, run_s2),
    Case("K1", "K", "杀戮光环：新默认 75°/t / 1 tick / 50% 伤害",
         "KADummy 在近战范围；看高速旋转、连点与低伤害，确认默认参数为 75°/t、间隔 1 tick、伤害 50%。",
         prep_k1, run_k1),
    Case("K2", "K", "杀戮光环：单次覆盖 165°/t / 3 tick / 10% 伤害",
         "单次调用覆盖转速 165、间隔 3 tick、伤害 10%；看转得更快、点击更慢、掉血明显更少。",
         prep_k1, run_k2),
    Case("K3", "K", "配置 GUI：杀戮光环三行新滑块",
         "打开 AngelAvatar 配置界面的战斗区，检查转速/攻击间隔/伤害倍率三行是否显示、可调、保存后保留。",
         prep_k3, run_k3, note="MANUAL；AV-102 已修复，可改值后重跑 K1 验证"),
]

CASE_BY_KEY = {c.key: c for c in CASES}


# ---------------------------------------------------------------------------
# 编排器
# ---------------------------------------------------------------------------
class Harness:
    def __init__(self, player: str, avatar: str, tp: bool, allow_offline: bool,
                 active_blocks: set[str], include_held: bool):
        self.player = player
        self.avatar = avatar
        self.tp = tp
        self.allow_offline = allow_offline
        self.active = [c for c in CASES if c.block in active_blocks and (include_held or not c.hold)]
        self.include_held = include_held
        self.rcon = RconClient(RCON_HOST, RCON_PORT, RCON_PASS)
        self.chat_q: "queue.Queue[tuple[str, str]]" = queue.Queue()
        self.stop_event = threading.Event()
        self.tail_proc: Optional[subprocess.Popen] = None
        self.current = -1
        self.results: list[dict] = []
        self._log_mark = 0

    # ---- 基础 ----
    def cmd(self, command: str) -> str:
        try:
            return self.rcon.command(command)
        except Exception as e:
            print(f"[RCON-ERR] {command} -> {e}", flush=True)
            return ""

    def tell(self, text: str, color: str = "white"):
        if not self.player:
            return
        payload = {"text": text, "color": color}
        self.cmd(f"tellraw {self.player} {json.dumps(payload, ensure_ascii=False)}")

    def title(self, title: str, subtitle: str):
        if not self.player:
            return
        self.cmd(f"title {self.player} times 5 50 10")
        self.cmd(f"title {self.player} subtitle {json.dumps({'text': subtitle}, ensure_ascii=False)}")
        self.cmd(f"title {self.player} title {json.dumps({'text': title}, ensure_ascii=False)}")

    def fmt(self, p) -> str:
        return "无" if p is None else f"({p[0]:.2f},{p[1]:.2f},{p[2]:.2f})"

    def mark_log(self) -> int:
        try:
            self._log_mark = os.path.getsize(DEBUG_LOG_PATH)
        except OSError:
            self._log_mark = 0
        return self._log_mark

    def log_since_mark(self) -> str:
        try:
            size = os.path.getsize(DEBUG_LOG_PATH)
            start = 0 if size < self._log_mark else self._log_mark
            with open(DEBUG_LOG_PATH, "r", encoding="utf-8", errors="replace") as f:
                f.seek(start)
                return f.read()
        except OSError:
            return ""

    def docker_log_contains(self, needles: list[str], seconds: int = 20) -> Optional[bool]:
        try:
            out = subprocess.run(
                ["docker", "logs", "--since", f"{seconds}s", "astrbot-dev"],
                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=12,
            ).stdout.decode("utf-8", errors="replace")
            return any(n in out for n in needles)
        except Exception:
            return None

    # ---- 游戏状态 ----
    def pos(self, name: str):
        r = self.cmd(f"data get entity {name} Pos")
        m = re.search(r"\[([-\d.]+)d,\s*([-\d.]+)d,\s*([-\d.]+)d\]", r)
        if not m:
            return None
        return tuple(float(x) for x in m.groups())

    def health(self, name: str):
        r = self.cmd(f"data get entity {name} Health")
        m = re.search(r"entity data:\s*([-\d.]+)f", r)
        return float(m.group(1)) if m else None

    def rotation(self, name: str):
        r = self.cmd(f"data get entity {name} Rotation")
        m = re.search(r"\[([-\d.]+)f,\s*([-\d.]+)f\]", r)
        return float(m.group(1)) if m else None

    def exists(self, name: str) -> bool:
        return "entity data" in self.cmd(f"data get entity {name} Pos")

    def online_players(self) -> list[str]:
        r = self.cmd("list")
        m = re.search(r"players online:\s*(.*)$", r)
        if not m:
            return []
        return [x.strip() for x in m.group(1).split(",") if x.strip()]

    def ensure_avatar(self, avatar: str):
        if not self.exists(avatar):
            self.cmd(f"angela set {avatar} online")
            time.sleep(1.5)

    # ---- 初始化 ----
    def startup(self):
        self.rcon.connect()
        for c in (
            "gamerule doMobSpawning false",
            "gamerule doFireTick false",
            "gamerule mobGriefing false",
            "gamerule keepInventory true",
            "gamerule doDaylightCycle false",
            "gamerule doImmediateRespawn true",
            "time set day",
            "weather clear",
            "difficulty normal",
        ):
            self.cmd(c)
        self.ensure_avatar(self.avatar)
        self.ensure_avatar(TARGET_AVATAR)
        self._start_chat_tail()

    def wait_for_player(self):
        while not self.stop_event.is_set():
            online = self.online_players()
            if self.player and self.player in online:
                return True
            if not self.player:
                real = [n for n in online if n not in FAKE_NAMES and not n.startswith("angel_avatar_")]
                if real:
                    self.player = real[0]
                    return True
            print(f"[等待] 玩家 {self.player!r} 尚未上线；上线后自动开始。当前在线: {online}", flush=True)
            time.sleep(5)
        return False

    def _start_chat_tail(self):
        if not os.path.isfile(LOG_PATH):
            print(f"[警告] 日志不存在: {LOG_PATH}", flush=True)
            return
        # -n 0 从当前末尾开始，避免把历史聊天当成本轮输入
        self.tail_proc = subprocess.Popen(
            ["tail", "-F", "-n", "0", LOG_PATH],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
        )

        def reader():
            assert self.tail_proc and self.tail_proc.stdout
            for raw in iter(self.tail_proc.stdout.readline, b""):
                if self.stop_event.is_set():
                    break
                try:
                    line = raw.decode("utf-8", errors="replace").rstrip("\r\n")
                    parsed = parse_chat_line(line)
                    if not parsed:
                        continue
                    sender, msg = parsed
                    if sender.lower().startswith("angel_avatar_") or sender in FAKE_NAMES:
                        continue
                    if self.player and sender.lower() != self.player.lower():
                        continue
                    self.chat_q.put((sender, msg))
                except Exception:
                    traceback.print_exc()

        threading.Thread(target=reader, name="chat-tail", daemon=True).start()

    # ---- 重置与运行 ----
    def reset_common(self):
        for a in (AVATAR, TARGET_AVATAR, "angel_avatar_003"):
            if self.exists(a):
                self.cmd(f"angela set {a} stop_all act")
        self.cmd("fill 0 81 0 15 110 15 minecraft:air")
        self.cmd("fill 0 80 0 15 80 15 minecraft:stone")
        self.cmd("fill 0 80 20 15 80 24 minecraft:stone")
        self.cmd("fill 0 81 20 15 90 24 minecraft:air")
        self.cmd("kill @e[type=minecraft:zombie,x=0,y=70,z=0,distance=..40]")
        self.cmd("kill @e[type=minecraft:armor_stand,x=0,y=70,z=0,distance=..40]")
        self.cmd(f"tp {AVATAR} 4.5 81 4.5 0 0")
        self.cmd(f"clear {AVATAR}")
        self.cmd(f"effect clear {AVATAR}")
        self.cmd(f"effect give {AVATAR} minecraft:instant_health 1 10 true")
        self.cmd(f"item replace entity {AVATAR} hotbar.0 with minecraft:iron_sword 1")
        time.sleep(0.6)

    def tp_viewer(self, viewer):
        if not self.tp or not self.player:
            return
        x, y, z, yaw, pitch = viewer
        self.cmd(f"tp {self.player} {x} {y} {z} {yaw} {pitch}")
        self.cmd(f"effect give {self.player} minecraft:resistance 30 4 true")

    def run_case(self, case: Case):
        self.cmd(f"angela set {AVATAR} stop_all act")
        self.reset_common()
        try:
            case.prepare(self)
            self.title(f"第 {self.current + 1}/{len(self.active)} 项 · {case.key}", case.title)
            self.tell(f"【{case.key}】{case.title}\n{case.steps}\n（1=下一项  2=重测  #n=跳转）", "gold")
            t0 = time.time()
            ok, detail = case.action(self)
            elapsed = time.time() - t0
        except Exception as e:
            ok, detail, elapsed = False, f"脚本异常: {e}", 0.0
            traceback.print_exc()
        # action 可以返回 True（PASS）/ False（CHECK）/ None（MANUAL），
        # 也可以直接返回 "PASS"/"FAIL"/"CHECK"/"MANUAL" 四种标签之一。
        if isinstance(ok, str):
            label = ok.upper()
        elif ok is True:
            label = "PASS"
        elif ok is False:
            label = "CHECK"
        else:
            label = "MANUAL"
        color = {"PASS": "green", "FAIL": "red",
                 "CHECK": "red", "MANUAL": "yellow"}[label]
        msg = f"[{label}] {case.key} · {detail}（{elapsed:.1f}s）"
        self.tell(msg, color)
        print(msg, flush=True)
        record = {
            "time": time.strftime("%Y-%m-%d %H:%M:%S"),
            "key": case.key, "block": case.block, "title": case.title,
            "result": label, "detail": detail, "elapsed": round(elapsed, 2),
            "note": case.note,
        }
        self.results.append(record)
        try:
            with open(RESULT_PATH, "a", encoding="utf-8") as f:
                f.write(json.dumps(record, ensure_ascii=False) + "\n")
        except OSError:
            pass

    def menu(self):
        if not self.player:
            return
        active_keys = ",".join(c.key for c in self.active)
        lines = [
            "AngelAvatar 1.1.2-beta 客户端验收",
            f"批次: {active_keys}",
            "1=下一项 | 2=重测当前 | #n=跳到第n项",
            "0=列表 | skip=跳过 | stop=停止 | help=帮助",
            "当前项: " + (self.active[self.current].key if 0 <= self.current < len(self.active) else "未开始"),
        ]
        self.tell("\n".join(lines), "aqua")

    def list_cases(self):
        lines = ["当前批次："]
        for i, c in enumerate(self.active, 1):
            lines.append(f"{i}. [{c.key}] {c.title}" + ("（待合并）" if c.hold else ""))
        lines.append("聊天栏：1=下一项 2=重测 #n=跳转")
        self.tell("\n".join(lines), "aqua")
        for line in lines:
            print(line, flush=True)

    def goto(self, idx: int):
        if idx < 0 or idx >= len(self.active):
            self.tell(f"没有第 {idx + 1} 项；当前批次共 {len(self.active)} 项。", "red")
            return
        self.current = idx
        self.run_case(self.active[idx])

    def next_case(self):
        if self.current + 1 >= len(self.active):
            self.tell("本批次已跑完。可以换 --block 开新批次，或输入 #n 重跑某一项。", "green")
            return
        self.current += 1
        self.run_case(self.active[self.current])

    def retest(self):
        if self.current < 0:
            self.next_case()
        else:
            self.run_case(self.active[self.current])

    # ---- 聊天主循环 ----
    def chat_loop(self):
        self.menu()
        while not self.stop_event.is_set():
            try:
                _, msg = self.chat_q.get(timeout=0.5)
            except queue.Empty:
                continue
            m = msg.strip()
            low = m.lower()
            print(f"[CHAT] {m!r}", flush=True)
            if low in ("1", "next", "n"):
                self.next_case()
            elif low in ("2", "retest", "r"):
                self.retest()
            elif m == "0" or low in ("list", "menu", "?"):
                self.list_cases()
            elif low == "help":
                self.tell("1=下一项 2=重测 #n=第n项 0=列表 skip=跳过 stop=停止", "aqua")
            elif low == "skip":
                self.current = min(self.current + 1, len(self.active) - 1)
                self.tell(f"已跳过，当前第 {self.current + 1} 项：{self.active[self.current].key}", "yellow")
            elif low == "stop":
                self.cmd(f"angela set {AVATAR} stop_all act")
                self.tell("已停止假人全部任务。", "yellow")
            elif m.startswith("#"):
                num = m[1:].strip()
                if num.isdigit():
                    self.goto(int(num) - 1)
                else:
                    self.tell("用法：#3", "red")
            else:
                self.tell("未知指令；输入 0 看列表，help 看帮助。", "gray")

    def close(self):
        self.stop_event.set()
        if self.tail_proc:
            try:
                self.tail_proc.terminate()
            except Exception:
                pass
        self.rcon.close()


# ---------------------------------------------------------------------------
# main
# ---------------------------------------------------------------------------
def main():
    global AVATAR
    ap = argparse.ArgumentParser(description="AngelAvatar 1.1.2 客户端验收聊天编排器")
    ap.add_argument("--player", default="supdriver", help="你的游戏名（默认 supdriver）")
    ap.add_argument("--avatar", default=AVATAR, help="被测假人 player_id")
    ap.add_argument("--block", default="A,B,C", help="批次，逗号分隔：A,B,C,D；默认 A,B,C")
    ap.add_argument("--include-held", action="store_true", help="把 D 组待合并项也加入")
    ap.add_argument("--no-tp", action="store_true", help="已废弃：脚本永远不会自动传送玩家，保留仅为兼容旧命令")
    ap.add_argument("--allow-offline", action="store_true", help="玩家不在线也启动（用于自测）")
    ap.add_argument("--list", action="store_true", help="只打印用例列表")
    ap.add_argument("--run", default="", help="直接运行某个 key（如 B2），不进入聊天循环")
    ap.add_argument("--keys", default="", help="按 key 列表组成批次，如 N1,N2,N3,C2,C3")
    args = ap.parse_args()

    blocks = {b.strip().upper() for b in args.block.split(",") if b.strip()}
    if args.include_held:
        blocks.add("D")
    AVATAR = args.avatar

    if args.list:
        for c in CASES:
            mark = "HOLD" if c.hold else "READY"
            print(f"{c.key:3} [{c.block}] {mark:5} {c.title}")
        return 0

    # 绝不自动 tp 玩家：玩家自己到旁边观看。tp 参数仅为历史接口保留。
    h = Harness(args.player, args.avatar, False, args.allow_offline, blocks, args.include_held)
    if args.keys:
        keys = [k.strip().upper() for k in args.keys.split(",") if k.strip()]
        missing = [k for k in keys if k not in CASE_BY_KEY]
        if missing:
            print(f"未知用例: {','.join(missing)}", file=sys.stderr)
            return 2
        h.active = [CASE_BY_KEY[k] for k in keys]
    try:
        h.startup()
        if args.run:
            key = args.run.strip().upper()
            case = CASE_BY_KEY.get(key)
            if not case:
                print(f"未知用例 {key}", file=sys.stderr)
                return 2
            # 直接运行模式也走完整重置；若不在 active 中则临时加入
            if case not in h.active:
                h.active.append(case)
            h.current = h.active.index(case)
            h.run_case(case)
            return 0 if h.results and h.results[-1]["result"] == "PASS" else 1
        if not args.allow_offline:
            if not h.wait_for_player():
                return 0
            print(f"[就绪] 玩家 {h.player} 在线；在聊天栏输入 1 开始。", flush=True)
        h.chat_loop()
        return 0
    except KeyboardInterrupt:
        return 130
    finally:
        h.close()


if __name__ == "__main__":
    raise SystemExit(main())
