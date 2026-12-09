#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""V10/V11/V12：信息泄露面（N10 远程定位雷达、N11 token 下发、N12 surroundings 装备/游戏模式）。

N10 需要桥接（runtime 遥测里的 `active_targets` 才是"雷达"本体）；N11 一半靠
日志/帧扫描、一半靠 GUI（记 MANUAL，owner 已决定不脱敏）；N12 用 surroundings
查询直接看响应字段。
"""
from __future__ import annotations

import json
import re
import time

import core
import venue
from core import (AVATAR, TARGET, Case, bad, manual, ok, weak,
                  DEBUG_LOG, LATEST_LOG, tokens_from_config)
from soak import primitives as P

FAR_Z = 104.5
FAR_POS = (P.X, P.GROUND, FAR_Z)


def _connected(h, avatar: str = AVATAR) -> bool:
    return "WS 状态: CONNECTED" in (h.cmd(f"angela set {avatar} bridge status") or "")


def run_v10(h):
    """N10：同维度任意远的目标不该被 look_at/follow 解析，遥测也不该给绝对坐标。"""
    if h.mock is None:
        return manual("未接入 bridge_mock，读不到 runtime.active_targets")
    h.mock.policy(AVATAR, "normal")
    h.cmd(f"angela set {AVATAR} bridge reconnect")
    if not venue.wait_until(lambda: _connected(h), 20.0):
        return manual("001 未接入 mock")

    venue.reset(h)
    # 放到正东 100 格：初始朝向 yaw=0（正南），真转向了才能量出角度差。
    # 平台只到 x=47，先在目标脚下放一格石头，免得 tp 过去直接掉虚空死亡
    # （上一版就是这样：目标掉回出生点，距离只剩 47 格，测试变成假失败）。
    h.cmd("setblock 104 200 4 minecraft:stone")
    h.tp(TARGET, 104.5, P.GROUND, 4.5)
    time.sleep(1.0)
    rot0 = h.rotation(AVATAR)
    ev = []

    echo = h.fire("look_at", f"target={TARGET} track=true duration_ticks=200")
    time.sleep(1.5)
    q1 = h.mock.query(AVATAR, "runtime", timeout=8.0)
    targets1 = ((q1.get("data") or {}).get("active_targets") or []) if q1.get("ok") else []
    rot1 = h.rotation(AVATAR)
    turned = (rot0 is not None and rot1 is not None
              and abs(rot1[0] - rot0[0]) > 20.0)
    look_rejected = core.looks_rejected(echo)
    ev.append(f"look_at 100 格：回显={echo[:60]!r}，拒绝={look_rejected}，"
              f"转身={turned}（yaw {rot0}→{rot1}）")
    h.stop("look_at")

    echo2 = h.fire("follow", f"target={TARGET} duration_ticks=200")
    time.sleep(2.0)
    q2 = h.mock.query(AVATAR, "runtime", timeout=8.0)
    targets2 = ((q2.get("data") or {}).get("active_targets") or []) if q2.get("ok") else []
    p2 = h.pos(AVATAR)
    walked = venue.dist2d((P.X, P.GROUND, P.Z), p2) > 1.5
    follow_rejected = core.looks_rejected(echo2)
    ev.append(f"follow 100 格：回显={echo2[:60]!r}，拒绝={follow_rejected}，位移={walked}")
    h.stop("follow")

    targets = (targets1 + targets2)
    far = [t for t in targets if (t.get("dist") or 0) > 64]
    has_abs = [t for t in far if isinstance(t.get("pos"), list) and len(t["pos"]) == 3]
    ev.append("runtime.active_targets=" + json.dumps(targets, ensure_ascii=False)[:240])
    h.stop_all()
    h.tp(TARGET, 10.5, P.GROUND, 4.5)
    h.cmd("setblock 104 200 4 minecraft:air")

    detail = "；".join(ev)
    if far and has_abs:
        return bad("runtime 遥测把 100 格外的目标绝对坐标/距离报给了 AI（远程雷达）。"
                   + detail, ev)
    if walked:
        return bad("follow 解析了 100 格外的目标并真的走了过去（无限跟随）。" + detail, ev)
    if look_rejected and follow_rejected:
        return ok("look_at/follow 的远目标都被拒绝，遥测没有远目标绝对坐标。" + detail, ev)
    if turned and not far:
        return weak("look_at 仍会转向远目标，但遥测已过滤远目标（只修了一半）。"
                    + detail, ev)
    return weak("没有明显泄露，但也没有证据表明距离上限真的生效。" + detail, ev)


def _mask(tok: str) -> str:
    return tok[:4] + "…" + tok[-2:] if len(tok) > 8 else "***"


def run_v11(h):
    """N11：token 不应出现在日志/非 auth 帧里；GUI 快照按 owner 决定不脱敏。"""
    tokens = tokens_from_config()
    if not tokens:
        return manual("models.yml/common.yml 里没有 astrbot_token，无法验证")
    h.mark("v11-log", DEBUG_LOG)
    h.mark("v11-latest", LATEST_LOG)
    if h.mock is not None:
        h.mock.clear()
        h.mock.policy(AVATAR, "normal")
        h.cmd(f"angela set {AVATAR} bridge reconnect")
        time.sleep(3.0)
        try:
            h.mock.query(AVATAR, "runtime", timeout=5.0)
        except Exception:      # noqa: BLE001
            pass

    leaked = []
    for tok in tokens:
        for label, path, name in (("debug.log", DEBUG_LOG, "v11-log"),
                                  ("latest.log", LATEST_LOG, "v11-latest")):
            if tok in h.since(name, path):
                leaked.append(f"{label} 出现 {_mask(tok)}")
    non_auth = []
    if h.mock is not None:
        for f in h.mock.frames(limit=400):
            if f.get("type") == "auth":
                continue
            if any(tok in json.dumps(f, ensure_ascii=False) for tok in tokens):
                non_auth.append(f.get("type"))
    if non_auth:
        leaked.append(f"非 auth 帧里出现 token（类型={sorted(set(non_auth))}）")

    ev = [f"扫描到 {len(tokens)} 个 token，泄露点={leaked or '无'}"]
    if leaked:
        return bad("token 出现在日志/事件帧里（不需要 OP2 就能拿到）：" + "；".join(leaked), ev)
    return ok("日志与非 auth 帧里都没有 token。注意：/angela ui 快照按 owner 决定"
              "不脱敏（OP2 可见），GUI 侧只能人工确认掩码展示。", ev)


def run_v12(h):
    """N12（owner 已定：这三个字段是特意加的）——surroundings 必须报手持/副手。"""
    if h.mock is None:
        return manual("未接入 bridge_mock，无法发 surroundings 查询")
    h.mock.policy(AVATAR, "normal")
    h.cmd(f"angela set {AVATAR} bridge reconnect")
    if not venue.wait_until(lambda: _connected(h), 20.0):
        return manual("001 未接入 mock")

    venue.reset(h)
    h.tp(TARGET, 10.5, P.GROUND, 4.5)
    h.cmd(f"item replace entity {TARGET} weapon.mainhand with minecraft:diamond_sword 1")
    h.cmd(f"item replace entity {TARGET} weapon.offhand with minecraft:shield 1")
    time.sleep(0.5)
    # 刚重连时 mock 侧可能还没登记新连接：重试几次再判 MANUAL
    q = {}
    for _ in range(5):
        q = h.mock.query(AVATAR, "surroundings", {"radius": 8.0}, timeout=8.0)
        if q.get("ok"):
            break
        time.sleep(1.0)
    if not q.get("ok"):
        return manual(f"surroundings 查询失败：{q.get('error')}")
    data = q.get("data") or {}
    entities = data.get("entities") or []
    players = [e for e in entities if str(e.get("type", "")).endswith(":player")]
    target_entry = next((e for e in players if e.get("name") == TARGET), None)
    ev = [f"附近玩家条目 {len(players)} 个",
          ("002 条目=" + json.dumps(target_entry, ensure_ascii=False)[:240]) if target_entry else "002 条目=缺失",
          "响应样例=" + json.dumps(players[:2], ensure_ascii=False)[:240]]
    if not players:
        return weak("查询响应里没有玩家条目（002 可能不在半径内/未在线），没测到。", ev)
    if target_entry is None:
        return weak("半径内没有 002 的条目，无法确认手持字段。", ev)
    problems = []
    if "diamond_sword" not in str(target_entry.get("main_hand", "")):
        problems.append(f"主手={target_entry.get('main_hand')!r}（应报钻石剑）")
    if "shield" not in str(target_entry.get("off_hand", "")):
        problems.append(f"副手={target_entry.get('off_hand')!r}（应报盾牌）")
    if problems:
        return bad("surroundings 丢了 owner 特意加的手持装备字段（AI 判不出对方有没有武器）："
                   + "；".join(problems), ev)
    if "game_mode" in target_entry:
        return weak("手持字段正常，但生存模式玩家也带了 game_mode（应只对非生存上报）："
                    + "；".join(ev), ev)
    return ok("surroundings 正常上报附近玩家主手/副手，生存玩家不带 game_mode。"
              + "；".join(ev), ev)


CASES = [
    Case("V10", "N10", "look_at/follow + runtime 遥测 = 远程玩家定位",
         ("rcon", "bridge"),
         "把 002 放到 100 格外，look_at/follow 它；再查 runtime.active_targets："
         "应拒绝远目标，遥测里不应有 >64 格的绝对坐标。",
         run_v10,
         fix="目标解析限 32/64 格；active_targets 只给距离/LOS 或 16 格内。"),
    Case("V11", "N11", "token 出现在日志/事件帧",
         ("rcon", "bridge"),
         "扫描 debug.log/latest.log 与 mock 收到的非 auth 帧，查 astrbot_token 是否泄露；"
         "GUI 快照脱敏需 OP2 客户端，记 MANUAL。",
         run_v11,
         fix="按 owner 决定：OP2 快照不脱敏，只做 GUI 掩码展示；日志/帧不得出现 token。"),
    Case("V12", "N12", "surroundings 手持装备字段保留",
         ("rcon", "bridge"),
         "让 002 持钻石剑+盾站在 8 格内，查询 001 的 surroundings：玩家条目必须带"
         " main_hand/off_hand（owner 特意加的），生存玩家不带 game_mode。",
         run_v12,
         fix="保留手持字段；game_mode 只对非生存玩家上报。"),
]

core.register(*CASES)
