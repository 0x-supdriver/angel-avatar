#!/usr/bin/env python3
"""
AngelAvatar 真实 AstrBot 插件稳态压测（Soak）脚本。

设计依据：docs/服务端自动化测试指南.md 第二部分（中程稳态档 30–60m）。
前提（脚本自身会做 preflight 校验）：
  - 服务端已通过 `./gradlew runServer --offline` 启动，假人 angel_avatar_001 已鉴权接入真实插件；
  - 真实 AstrBot 插件监听 ws://127.0.0.1:6199；
  - RCON 127.0.0.1:25575 / angelavatar_test。
用法：
  python3 scripts/soak_real_plugin.py --duration 3600
  python3 scripts/soak_real_plugin.py --duration 3600 --stop-at-end
输出：
  - run/soak_results/soak_<时间戳>.json（每轮增量落盘，进程崩溃不丢已完成轮次）
  - stdout 每轮一行摘要，结束时打印 Markdown 汇总

延迟测量口径：全部取自 run/logs/latest.log 的毫秒级日志时间戳之差
（注入锚点 `<supdriver> ...` / `[Rcon: Applied ... damage ...]` → 首条回复 `<天使一号机> ...`），
不依赖本机时钟与日志时钟的对齐。
"""

import argparse
import json
import os
import random
import re
import socket
import struct
import sys
import threading
import time
from datetime import datetime

HOST = "127.0.0.1"
RCON_PORT = 25575
RCON_PASS = "angelavatar_test"
PLAYER_ID = "angel_avatar_001"
SENDER = "supdriver"

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LOG_PATH = os.path.join(ROOT, "run", "logs", "latest.log")
OUT_DIR = os.path.join(ROOT, "run", "soak_results")

REPLY_TIMEOUT = 150.0       # 单轮等待假人首条回复上限（长程档：1h 档实测最慢补达 135.7s）
SETTLE_QUIET = 5.0          # 分块发言静默判定窗口
SETTLE_MAX = 30.0           # 分块发言收敛总上限
ANCHOR_TIMEOUT = 6.0        # 注入行/受击行出现在日志里的上限
WS_AUTH_TIMEOUT = 30.0      # offline→online 后等待 WS 鉴权锚点上限
RESPAWN_TIMEOUT = 30.0      # 死亡→原地复活锚点上限
IDLE_WINDOW_SEC = 120.0     # 每 25 轮插入的纯静默空闲窗（验证退避）
STATUS_INTERVAL = 300.0     # 周期性 bridge status 健康检查间隔
MIN_ROUND_BUDGET = 400.0    # 剩余时间不足以跑完一整轮（含 150s×2 超时路径）时收尾

MONTHS = {"Jan": 1, "Feb": 2, "Mar": 3, "Apr": 4, "May": 5, "Jun": 6,
          "Jul": 7, "Aug": 8, "Sep": 9, "Oct": 10, "Nov": 11, "Dec": 12}
TS_RE = re.compile(r"^\[(\d{2})([A-Za-z]{3})(\d{4}) (\d{2}):(\d{2}):(\d{2})\.(\d{3})\]")

# 场景话术池（轮转使用，避免完全相同 prompt）
GREET_MSGS = [
    "你好呀，跟我打个招呼就行！",
    "在吗？回我一句话就好。",
    "嗨，今天感觉怎么样？",
    "跟我问个好吧，简短点就行。",
    "喊我一声，我看看你在不在。",
    "打个招呼，顺便报下你现在的心情。",
    "哈喽！随便聊两句。",
    "在忙吗？应我一声。",
    "你好，简单自我介绍一下自己？",
    "来，跟我说句早安。",
]
ACTION_MSGS = [
    "跳一下或者做个蹲起舞给我看看",
    "原地转个圈看看",
    "看向我这边，朝我打个招呼",
    "在附近随便走两步活动一下",
    "做个开心的动作庆祝一下",
    "挥挥手再跳一下",
    "蹲下再起来，做两次",
    "朝着天上看三秒再看我",
    "一边跳一边挥手的组合动作来一个",
    "原地小碎步跑起来给我看看",
]
QUERY_MSGS = [
    "查一下你现在背包里有什么物品，报给我听",
    "看看你周围 8 格内都有什么实体，说一下",
    "报一下你现在的血量和饱食度",
    "你现在主手和副手分别拿着什么？",
    "看看附近有没有危险的怪物，报个平安",
    "你身上穿着什么护甲？防御值多少？",
    "数一下你快捷栏每一格都是什么物品",
    "你现在站在什么方块上？周围地形什么样？",
    "报一下你的坐标和朝向",
    "你现在饥饿值多少？需要吃东西吗？",
]
DAMAGE_PREEMPT_MSGS = [
    "喂！先别管被打的事，直接回我一句收到！",
    "别管挨打了，先回答我：收到没？",
    "打断一下，先回我一个“在”字！",
    "先别分析伤害了，直接应我一声！",
    "停一下手里的反应，先回我句“收到”！",
]
LIVENESS_MSGS = [
    "刚才断线重连了？回我一句话确认你恢复了",
    "重新上线了吧？应我一声",
    "复活感觉如何？回我一句",
    "确认一下你现在状态正常，回我一句",
]

SCENARIO_ORDER = ["greet", "action", "query", "damage", "lifecycle"]

# 日志错误扫描模式（命中即收集，最终人工/汇总过滤）
ERROR_PATTERNS = (
    "ERROR", "Exception", "4003", "watchdog", "server_thread_timeout",
    "看门狗", "未捕获",
)


# ---------------- RCON 客户端（纯标准库，带自动重连） ----------------
class RconClient:
    def __init__(self, host, port, password):
        self.host = host
        self.port = port
        self.password = password
        self.sock = None
        self.req_id = 0
        self.lock = threading.Lock()

    def connect(self):
        self.sock = socket.create_connection((self.host, self.port), timeout=10.0)
        self._send_packet(3, self.password)
        rid, _, _ = self._recv_packet()
        if rid == -1:
            raise RuntimeError("RCON 认证失败")

    def command(self, cmd):
        with self.lock:
            for attempt in (1, 2):
                try:
                    if not self.sock:
                        self.connect()
                    self._send_packet(2, cmd)
                    _, _, body = self._recv_packet()
                    return body
                except (ConnectionError, OSError, RuntimeError) as e:
                    self.close()
                    if attempt == 2:
                        raise
                    time.sleep(0.5)

    def close(self):
        if self.sock:
            try:
                self.sock.close()
            except OSError:
                pass
        self.sock = None

    def _send_packet(self, ptype, body):
        self.req_id += 1
        data = body.encode("utf-8") + b"\x00\x00"
        pkt = struct.pack("<iii", len(data) + 8, self.req_id, ptype) + data
        self.sock.sendall(pkt)

    def _recv_packet(self):
        raw_len = self._recv_exact(4)
        length = struct.unpack("<i", raw_len)[0]
        payload = self._recv_exact(length)
        rid, ptype = struct.unpack("<ii", payload[:8])
        body = payload[8:-2].decode("utf-8", errors="replace")
        return rid, ptype, body

    def _recv_exact(self, n):
        buf = bytearray()
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise ConnectionError("RCON 连接已断开")
            buf.extend(chunk)
        return bytes(buf)


# ---------------- 日志尾部追踪线程 ----------------
class LogTail:
    """持续 tail latest.log，解析时间戳并分类事件，追加到线程安全列表。"""

    def __init__(self, path):
        self.path = path
        self.events = []          # [{idx, ts_ms, kind, text}]
        self.error_lines = []     # [{ts, text}]
        self.lock = threading.Lock()
        self.stop_flag = False
        self._thread = None

    @staticmethod
    def parse_ts(line):
        m = TS_RE.match(line)
        if not m:
            return None
        d, mon, y, hh, mm, ss, ms = m.groups()
        try:
            # 仅用于事件间差值，时区偏移不影响结果
            epoch = datetime(int(y), MONTHS[mon], int(d), int(hh), int(mm), int(ss)).timestamp()
            return int(epoch * 1000) + int(ms)
        except (KeyError, ValueError):
            return None

    @staticmethod
    def classify(text):
        if "<supdriver>" in text:
            return "chat_out"
        if "<天使一号机>" in text:
            return "chat_in"
        if "[Rcon: Applied" in text and "damage to" in text:
            return "rcon_damage"
        if "[Telemetry-Debug] query" in text:
            return "query"
        if "[Telemetry-Debug] report" in text:
            return "report"
        if "WS 鉴权接入成功" in text:
            return "ws_auth"
        if "已下线。" in text:
            return "avatar_offline"
        if "已死亡，正在执行实体重建复活" in text:
            return "avatar_death"
        if "在出生点复活" in text:
            return "avatar_respawn"
        if "已生成假人" in text:
            return "avatar_spawn"
        return None

    def start(self):
        # 从当前文件末尾开始追踪（服务端已就绪，历史行由结束时的全量扫描兜底）
        self._fh = open(self.path, "r", encoding="utf-8", errors="replace")
        self._fh.seek(0, os.SEEK_END)
        self._offset = self._fh.tell()
        self._thread = threading.Thread(target=self._run, daemon=True)
        self._thread.start()

    def _run(self):
        poll = 0.2
        quiet_rounds = 0
        while not self.stop_flag:
            try:
                self._fh.flush()
                size = os.path.getsize(self.path)
                if size < self._offset:  # 文件被截断/轮转
                    self._fh.close()
                    self._fh = open(self.path, "r", encoding="utf-8", errors="replace")
                    self._offset = 0
                self._fh.seek(self._offset)
                for line in self._fh:
                    self._handle_line(line.rstrip("\n"))
                self._offset = self._fh.tell()
                # 空闲时降低轮询频率（10s 无新行 → 1s 轮询）
                quiet_rounds = quiet_rounds + 1 if self._offset == size else 0
                poll = 1.0 if quiet_rounds > 50 else 0.2
                time.sleep(poll)
            except FileNotFoundError:
                time.sleep(1.0)
            except Exception as e:  # tail 线程绝不能死
                print(f"[LogTail] 内部错误（已忽略并继续）: {e}", flush=True)
                time.sleep(1.0)

    def _handle_line(self, line):
        ts = self.parse_ts(line)
        kind = self.classify(line)
        if ts is not None and (kind or any(p in line for p in ERROR_PATTERNS)):
            with self.lock:
                if kind:
                    self.events.append({"idx": len(self.events), "ts": ts, "kind": kind, "text": line})
                if any(p in line for p in ERROR_PATTERNS):
                    self.error_lines.append({"ts": ts, "text": line})

    def snapshot_len(self):
        with self.lock:
            return len(self.events)

    def wait_event(self, kind, from_idx, timeout, pred=None):
        """等待索引 >= from_idx 且类型匹配的首个事件；返回 (idx, event) 或 (None, None)。"""
        deadline = time.monotonic() + timeout
        while True:
            with self.lock:
                for i in range(from_idx, len(self.events)):
                    e = self.events[i]
                    if e["kind"] == kind and (pred is None or pred(e)):
                        return i, e
            if time.monotonic() >= deadline:
                return None, None
            time.sleep(0.15)

    def events_between(self, lo, hi):
        with self.lock:
            return self.events[lo:max(lo, hi)]

    def collect_reply_text(self, idx):
        return [e["text"].split("]: ", 1)[-1] for e in self.events_between(idx, self.snapshot_len())
                if e["kind"] == "chat_in"]

    def stop(self):
        self.stop_flag = True
        if self._thread:
            self._thread.join(timeout=3.0)


# ---------------- 压测主逻辑 ----------------
class SoakRunner:
    def __init__(self, rcon, tail, duration, stop_at_end, idle_dura=120):
        self.rcon = rcon
        self.tail = tail
        self.duration = duration
        self.stop_at_end = stop_at_end
        self.idle_dura = idle_dura
        self.results = {
            "meta": {
                "start_wall": datetime.now().isoformat(timespec="seconds"),
                "duration_target_sec": duration,
                "player_id": PLAYER_ID,
                "log_path": LOG_PATH,
                "reply_timeout_s": REPLY_TIMEOUT,
                "idle_dura_minu": idle_dura,
                "stop_at_end": stop_at_end,
            },
            "rounds": [],
            "idle_windows": [],
            "status_checks": [],
            "maintenance": [],
            "errors": [],
        }
        self.out_path = os.path.join(
            OUT_DIR, f"soak_{datetime.now().strftime('%Y%m%d_%H%M%S')}.json")

    # ---- 基础工具 ----
    def rcon_cmd(self, cmd):
        return self.rcon.command(cmd).strip()

    def dump(self):
        os.makedirs(OUT_DIR, exist_ok=True)
        tmp = self.out_path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(self.results, f, ensure_ascii=False, indent=1)
        os.replace(tmp, self.out_path)

    def bridge_status(self):
        try:
            resp = self.rcon_cmd(f"angela set {PLAYER_ID} bridge status")
        except Exception as e:
            resp = f"RCON_FAIL: {e}"
        ok = "CONNECTED" in resp
        rec = {"t": round(time.monotonic(), 1), "resp": resp, "ok": ok}
        self.results["status_checks"].append(rec)
        return rec

    def wait_settle(self, last_idx):
        """等待分块发言收敛：静默 SETTLE_QUIET 或总长 SETTLE_MAX。返回 (last_idx, texts)。"""
        texts = []
        hard_deadline = time.monotonic() + SETTLE_MAX
        while time.monotonic() < hard_deadline:
            i, ev = self.tail.wait_event("chat_in", last_idx + 1, SETTLE_QUIET)
            if i is None:
                break
            last_idx = i
            texts.append(ev["text"].split("]: ", 1)[-1])
        return last_idx, texts

    def send_chat(self, msg):
        """注入对话并等待回复；返回 result dict（供各场景复用）。"""
        base = self.tail.snapshot_len()
        t_send = time.monotonic()
        try:
            self.rcon_cmd(f"angela debug chat {SENDER} {msg}")
        except Exception as e:
            return {"ok": False, "stage": "rcon", "error": str(e), "msg": msg}
        i, anchor = self.tail.wait_event("chat_out", base, ANCHOR_TIMEOUT)
        if i is None:
            return {"ok": False, "stage": "anchor", "error": "注入行未出现", "msg": msg,
                    "wall": round(time.monotonic() - t_send, 2)}
        j, reply = self.tail.wait_event("chat_in", i + 1, REPLY_TIMEOUT)
        if j is None:
            return {"ok": False, "stage": "reply_timeout", "error": f"{REPLY_TIMEOUT}s 内无回复",
                    "msg": msg, "anchor_ts": anchor["ts"], "latency": None}
        latency_ms = reply["ts"] - anchor["ts"]
        j2, texts = self.wait_settle(j)
        queries = [e["text"] for e in self.tail.events_between(i, self.tail.snapshot_len())
                   if e["kind"] == "query"]
        return {"ok": True, "msg": msg, "latency_ms": latency_ms,
                "reply_first": reply["text"].split("]: ", 1)[-1],
                "reply_chunks": len(texts), "reply_all": texts, "queries": queries,
                "anchor_ts": anchor["ts"]}

    # ---- 五类场景 ----
    def scen_greet(self, n):
        msg = GREET_MSGS[n % len(GREET_MSGS)]
        r = self.send_chat(msg)
        r["scenario"] = "greet"
        return r

    def scen_action(self, n):
        msg = ACTION_MSGS[n % len(ACTION_MSGS)]
        r = self.send_chat(msg)
        r["scenario"] = "action"
        return r

    def scen_query(self, n):
        msg = QUERY_MSGS[n % len(QUERY_MSGS)]
        r = self.send_chat(msg)
        r["scenario"] = "query"
        return r

    def scen_damage(self, n):
        base = self.tail.snapshot_len()
        try:
            self.rcon_cmd(f"damage {PLAYER_ID} 2 minecraft:generic")
            time.sleep(0.5)
            self.rcon_cmd(f"damage {PLAYER_ID} 2 minecraft:generic")
        except Exception as e:
            return {"ok": False, "scenario": "damage", "stage": "rcon", "error": str(e)}
        i, dmg = self.tail.wait_event("rcon_damage", base, ANCHOR_TIMEOUT)
        if i is None:
            return {"ok": False, "scenario": "damage", "stage": "anchor", "error": "受击行未出现"}
        time.sleep(1.0)  # 指南：两次受击后 1s 插话，验证 chat > damage 抢占
        pre = DAMAGE_PREEMPT_MSGS[n % len(DAMAGE_PREEMPT_MSGS)]
        base2 = self.tail.snapshot_len()
        try:
            self.rcon_cmd(f"angela debug chat {SENDER} {pre}")
        except Exception as e:
            return {"ok": False, "scenario": "damage", "stage": "rcon_chat", "error": str(e)}
        ic, chat = self.tail.wait_event("chat_out", base2, ANCHOR_TIMEOUT)
        # jd/jc 为事件索引，reply_d/reply_c 为事件本体
        jd, reply_d = self.tail.wait_event("chat_in", i + 1, REPLY_TIMEOUT)
        jc, reply_c = None, None
        if ic is not None:
            jc, reply_c = self.tail.wait_event("chat_in", ic + 1, REPLY_TIMEOUT)
        settle_from = i
        for idx in (jd, jc):
            if idx is not None:
                settle_from = max(settle_from, idx)
        _, texts = self.wait_settle(settle_from)
        queries = [e["text"] for e in self.tail.events_between(i, self.tail.snapshot_len())
                   if e["kind"] == "query"]
        r = {
            "scenario": "damage",
            "ok": reply_d is not None or reply_c is not None,
            "dmg_latency_ms": (reply_d["ts"] - dmg["ts"]) if reply_d else None,
            "preempt_msg": pre,
            "preempt_latency_ms": (reply_c["ts"] - chat["ts"]) if (reply_c and chat) else None,
            "reply_all": texts, "queries": queries,
            "anchor_ts": dmg["ts"],
        }
        if not r["ok"]:
            r["stage"] = "reply_timeout"
            r["error"] = f"{REPLY_TIMEOUT}s 内无任何回复"
        return r

    def scen_lifecycle(self, n, variant):
        t0 = time.monotonic()
        if variant == "kill":
            base = self.tail.snapshot_len()
            try:
                self.rcon_cmd(f"damage {PLAYER_ID} 50 minecraft:out_of_world")
            except Exception as e:
                return {"ok": False, "scenario": "lifecycle_kill", "stage": "rcon", "error": str(e)}
            i, death = self.tail.wait_event("avatar_death", base, ANCHOR_TIMEOUT + 4)
            if i is None:
                return {"ok": False, "scenario": "lifecycle_kill", "stage": "death_anchor",
                        "error": "死亡锚点未出现"}
            j, resp = self.tail.wait_event("avatar_respawn", i + 1, RESPAWN_TIMEOUT)
            respawn_ms = (resp["ts"] - death["ts"]) if resp else None
            st = self.bridge_status()
            greet = self.send_chat(LIVENESS_MSGS[n % len(LIVENESS_MSGS)])
            return {
                "ok": bool(resp and st["ok"] and greet.get("ok")),
                "scenario": "lifecycle_kill",
                "respawn_ms": respawn_ms,
                "bridge_ok": st["ok"], "bridge_resp": st["resp"],
                "liveness": greet, "wall": round(time.monotonic() - t0, 1),
            }
        # offline → 3s → online
        base = self.tail.snapshot_len()
        try:
            self.rcon_cmd(f"angela set {PLAYER_ID} offline")
        except Exception as e:
            return {"ok": False, "scenario": "lifecycle_offline", "stage": "rcon", "error": str(e)}
        i, off = self.tail.wait_event("avatar_offline", base, 10.0)
        if i is None:
            return {"ok": False, "scenario": "lifecycle_offline", "stage": "offline_anchor",
                    "error": "已下线锚点未出现"}
        time.sleep(3.0)
        base2 = self.tail.snapshot_len()
        try:
            self.rcon_cmd(f"angela set {PLAYER_ID} online")
        except Exception as e:
            return {"ok": False, "scenario": "lifecycle_offline", "stage": "rcon_online", "error": str(e)}
        # 设计行为：offline/online 仅操作实体层，WS 桥接保持连接（WS 级重连走 bridge reconnect），
        # 故不等待 ws_auth，仅事后记录是否发生了真实 WS 断连重连。
        isp, spawn = self.tail.wait_event("avatar_spawn", base2, 15.0)
        respawn_ms = (spawn["ts"] - off["ts"]) if spawn else None
        end_idx = self.tail.snapshot_len()
        ws_reauth = any(e["kind"] == "ws_auth" for e in self.tail.events_between(base2, end_idx))
        st = self.bridge_status()
        greet = self.send_chat(LIVENESS_MSGS[n % len(LIVENESS_MSGS)])
        return {
            "ok": bool(spawn and st["ok"] and greet.get("ok")),
            "scenario": "lifecycle_offline",
            "offline_anchor_seen": True,
            "respawn_ms": respawn_ms,
            "ws_reauth_seen": ws_reauth,
            "spawn_seen": isp is not None,
            "bridge_ok": st["ok"], "bridge_resp": st["resp"],
            "liveness": greet, "wall": round(time.monotonic() - t0, 1),
        }

    # ---- 维护与空闲窗 ----
    def maintenance(self, round_no):
        acts = []
        for cmd in (
            "kill @e[type=minecraft:zombie]",
            "kill @e[type=minecraft:item]",
            f"effect give {PLAYER_ID} minecraft:instant_health 1 5",
            f"give {PLAYER_ID} minecraft:cooked_beef 8",
        ):
            try:
                acts.append({cmd.split(" ", 1)[0] + "…": self.rcon_cmd(cmd)})
            except Exception as e:
                acts.append({cmd: f"RCON_FAIL: {e}"})
        self.results["maintenance"].append({"round": round_no, "actions": acts})

    def idle_window(self, round_no):
        start_idx = self.tail.snapshot_len()
        t0 = time.monotonic()
        print(f"  [idle] 第 {round_no} 轮后进入 {IDLE_WINDOW_SEC:.0f}s 纯静默空闲窗…", flush=True)
        time.sleep(IDLE_WINDOW_SEC)
        end_idx = self.tail.snapshot_len()
        evs = self.tail.events_between(start_idx, end_idx)
        runtime_ts = [e["ts"] for e in evs
                      if e["kind"] == "report" and "target=runtime" in e["text"] and "reason=periodic" in e["text"]]
        diffs = [round((b - a) / 1000.0, 2) for a, b in zip(runtime_ts, runtime_ts[1:])]
        rec = {
            "round": round_no,
            "wall_sec": round(time.monotonic() - t0, 1),
            "runtime_intervals": diffs,
            "runtime_reports": len(runtime_ts),
            "report_total": sum(1 for e in evs if e["kind"] == "report"),
            "spontaneous_chat": [e["text"] for e in evs if e["kind"] == "chat_in"],
            "queries": [e["text"] for e in evs if e["kind"] == "query"],
        }
        self.results["idle_windows"].append(rec)
        print(f"  [idle] 退避间隔序列: {diffs}", flush=True)

    # ---- 主循环 ----
    def run(self):
        # preflight
        print("== Preflight ==", flush=True)
        st = self.bridge_status()
        print(f"  bridge status: {st['resp']}", flush=True)
        if not st["ok"]:
            print("  ✗ 假人未处于 CONNECTED，终止。请先确认服务端已启动且 WS 鉴权成功。", flush=True)
            return 2
        try:
            resp = self.rcon_cmd(f"angela config set idle_dura_minu {self.idle_dura}")
            print(f"  idle_dura_minu → {self.idle_dura}: {resp}", flush=True)
        except Exception as e:
            print(f"  ! 配置调整失败（将继续，风险自负）: {e}", flush=True)
        # 顺手清一次场
        self.maintenance(0)

        start = time.monotonic()
        round_no = 0
        cycle_n = 0
        lifecycle_n = 0
        last_status = start
        errors_synced = 0
        print(f"== Soak 开始：目标 {self.duration}s ==", flush=True)
        while True:
            elapsed = time.monotonic() - start
            remaining = self.duration - elapsed
            if remaining <= MIN_ROUND_BUDGET:
                print(f"  剩余 {remaining:.0f}s 不足以开始新整轮，收尾。", flush=True)
                break
            # 周期性健康检查
            if time.monotonic() - last_status > STATUS_INTERVAL:
                st = self.bridge_status()
                last_status = time.monotonic()
                flag = "✓" if st["ok"] else "✗✗✗ WS 状态异常！"
                print(f"  [health @ {elapsed/60:.1f}m] {flag} {st['resp']}", flush=True)

            # 每 25 轮：清场 + 空闲退避窗
            if round_no > 0 and round_no % 25 == 0:
                self.maintenance(round_no)
                self.idle_window(round_no)

            scen = SCENARIO_ORDER[cycle_n % len(SCENARIO_ORDER)]
            t_round = time.monotonic()
            if scen == "lifecycle":
                lifecycle_n += 1
                variant = "kill" if lifecycle_n % 3 == 0 else "offline"
                r = self.scen_lifecycle(cycle_n, variant)
            elif scen == "greet":
                r = self.scen_greet(cycle_n)
            elif scen == "action":
                r = self.scen_action(cycle_n)
            elif scen == "query":
                r = self.scen_query(cycle_n)
            else:
                r = self.scen_damage(cycle_n)
            r["round"] = round_no
            r["t_min"] = round((time.monotonic() - start) / 60.0, 2)
            self.results["rounds"].append(r)
            self.dump()

            ok = r.get("ok")
            lat = r.get("latency_ms")
            summary = ""
            if lat is not None:
                summary = f" 首字 {lat/1000:.2f}s"
            if r["scenario"] == "damage":
                d = r.get("dmg_latency_ms")
                p = r.get("preempt_latency_ms")
                summary = (f" 受击→首字 {d/1000:.2f}s" if d else " 受击→无回复") + \
                          (f" | 插话→首字 {p/1000:.2f}s" if p else " | 插话→无回复")
            if r["scenario"].startswith("lifecycle"):
                rm = r.get("respawn_ms")
                summary = f" 恢复 {rm/1000:.2f}s" if rm else " 恢复锚点缺失"
                if r.get("ws_reauth_seen"):
                    summary += " | WS重鉴权"
                lv = r.get("liveness") or {}
                if lv.get("latency_ms"):
                    summary += f" | 存活应答 {lv['latency_ms']/1000:.2f}s"
                summary += f" | bridge {'OK' if r.get('bridge_ok') else 'FAIL'}"
            nq = len(r.get("queries") or [])
            err = r.get("error", "")
            print(f"  #{round_no:03d} [{scen:<17}] {'✓' if ok else '✗'}{summary}"
                  f" query={nq} ({time.monotonic()-t_round:.1f}s){' ' + err if err else ''}", flush=True)

            # 增量同步日志错误
            with self.tail.lock:
                new_err = self.tail.error_lines[errors_synced:]
                errors_synced = len(self.tail.error_lines)
            for e in new_err:
                self.results["errors"].append(e)
            if new_err:
                print(f"  ⚠ 日志新增疑似错误 {len(new_err)} 行（已记录）", flush=True)

            round_no += 1
            cycle_n += 1
            time.sleep(random.uniform(5.0, 10.0))  # 轮间冷却

        # 收尾
        elapsed = time.monotonic() - start
        print(f"== 压测循环结束：实际 {elapsed/60:.2f} 分钟，共 {round_no} 轮 ==", flush=True)
        # 终局健康检查 + 清场 + 回血
        st = self.bridge_status()
        print(f"  终局 bridge status: {st['resp']}", flush=True)
        self.maintenance(9999)
        # 全量扫描整份 latest.log（含启动阶段）的疑似错误行
        full_errors = self.full_log_error_scan()
        self.results["errors"] = full_errors
        self.results["meta"]["end_wall"] = datetime.now().isoformat(timespec="seconds")
        self.results["meta"]["actual_duration_sec"] = round(elapsed, 1)
        self.results["meta"]["total_rounds"] = round_no
        self.dump()
        self.print_summary()
        if self.stop_at_end:
            try:
                print("  通过 RCON 下发 stop …", flush=True)
                self.rcon_cmd("stop")
            except Exception as e:
                print(f"  ! stop 失败: {e}", flush=True)
        return 0

    def full_log_error_scan(self):
        out = []
        try:
            with open(self.path(), "r", encoding="utf-8", errors="replace") as f:
                for line in f:
                    if any(p in line for p in ERROR_PATTERNS):
                        out.append(line.rstrip("\n"))
        except OSError as e:
            out.append(f"<full scan failed: {e}>")
        return out

    def path(self):
        return LOG_PATH

    def print_summary(self):
        rounds = self.results["rounds"]
        chat_lat = sorted(r["latency_ms"] for r in rounds if r.get("latency_ms") is not None)
        dmg_lat = sorted(r["dmg_latency_ms"] for r in rounds
                         if r["scenario"] == "damage" and r.get("dmg_latency_ms") is not None)
        pre_lat = sorted(r["preempt_latency_ms"] for r in rounds
                         if r["scenario"] == "damage" and r.get("preempt_latency_ms") is not None)
        timeouts = [r for r in rounds if not r.get("ok")]

        def stats(xs):
            if not xs:
                return "n=0"
            n = len(xs)
            return (f"n={n} avg={sum(xs)/n/1000:.2f}s p50={xs[n//2]/1000:.2f}s "
                    f"p90={xs[int(n*0.9)]/1000:.2f}s max={xs[-1]/1000:.2f}s")

        lines = ["", "========== Soak 汇总 =========="]
        lines.append(f"对话首字延迟:   {stats(chat_lat)}")
        lines.append(f"受击→首字:      {stats(dmg_lat)}")
        lines.append(f"洪峰插话→首字:  {stats(pre_lat)}")
        lines.append(f"总轮次: {len(rounds)} | 失败/超时轮: {len(timeouts)}")
        sc = self.results["status_checks"]
        lines.append(f"bridge status 检查: {len(sc)} 次, 全部 CONNECTED: {all(c['ok'] for c in sc)}")
        fails = [c for c in sc if not c["ok"]]
        if fails:
            lines.append(f"  非 CONNECTED 记录: {fails}")
        for w in self.results["idle_windows"]:
            lines.append(f"空闲窗@轮{w['round']}: runtime 退避间隔 {w['runtime_intervals']}")
        lc = [r for r in rounds if r["scenario"].startswith("lifecycle")]
        lc_ok = [r for r in lc if r.get("ok")]
        lines.append(f"offline/online 与死亡复活: {len(lc_ok)}/{len(lc)} 成功")
        for r in lc:
            if not r.get("ok"):
                lines.append(f"  失败轮: #{r['round']} {r.get('scenario')} {r.get('stage')} {r.get('error')}")
        nq = sum(len(r.get("queries") or []) for r in rounds)
        lines.append(f"主动 query 总数: {nq}")
        lines.append(f"日志疑似错误行: {len(self.results['errors'])}（见 JSON）")
        lines.append(f"结果文件: {self.out_path}")
        for line in lines:
            print(line, flush=True)
        # 汇总同步落盘，供无人值守场景直接查看（无需解析 stdout/JSON）
        try:
            summary_path = self.out_path.replace(".json", "_SUMMARY.md")
            with open(summary_path, "w", encoding="utf-8") as f:
                f.write(f"# AngelAvatar 稳态压测汇总（自动生成）\n\n"
                        f"- 开始: {self.results['meta'].get('start_wall')}"
                        f" / 结束: {self.results['meta'].get('end_wall', '未完成')}\n"
                        f"- 目标时长: {self.results['meta']['duration_target_sec']}s"
                        f" / 实际: {self.results['meta'].get('actual_duration_sec', '—')}s\n\n```\n"
                        + "\n".join(l for l in lines if l.strip()) + "\n```\n")
            print(f"汇总文件: {summary_path}", flush=True)
        except OSError as e:
            print(f"! 汇总文件写入失败: {e}", flush=True)


def main():
    ap = argparse.ArgumentParser(description="AngelAvatar 真实插件稳态压测")
    ap.add_argument("--duration", type=float, default=3600.0, help="压测总时长（秒），默认 3600")
    ap.add_argument("--idle-dura", type=int, default=120,
                    help="压测期间 idle_dura_minu（RCON 运行时生效不落盘；长程档建议 0 关闭自动下线）")
    ap.add_argument("--stop-at-end", action="store_true", help="结束时通过 RCON 下发 stop 关服")
    args = ap.parse_args()

    if not os.path.exists(LOG_PATH):
        print(f"找不到日志文件 {LOG_PATH}，请先启动服务端。", flush=True)
        return 2

    rcon = RconClient(HOST, RCON_PORT, RCON_PASS)
    try:
        rcon.connect()
    except Exception as e:
        print(f"RCON 连接失败（服务端未启动?）: {e}", flush=True)
        return 2

    tail = LogTail(LOG_PATH)
    tail.start()
    runner = SoakRunner(rcon, tail, args.duration, args.stop_at_end, idle_dura=args.idle_dura)
    try:
        code = runner.run()
    except Exception:
        # 无人值守场景：脚本自身异常也必须落盘数据并（按需）关服，避免服务端悬挂 8h
        import traceback
        traceback.print_exc()
        code = 1
    finally:
        tail.stop()
        try:
            runner.dump()
        except Exception:
            pass
        if code != 0 and args.stop_at_end:
            try:
                print("异常退出，尝试通过 RCON stop 关服…", flush=True)
                rcon.command("stop")
            except Exception as e:
                print(f"! 异常退出时关服失败（需手动处理）: {e}", flush=True)
        rcon.close()
    return code


if __name__ == "__main__":
    sys.exit(main())
