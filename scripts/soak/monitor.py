# -*- coding: utf-8 -*-
"""长稳监控线程：服务器日志错误扫描 + JVM 资源 + TPS 采样（尽力而为）。

异常样本去重计数，明细写入 run/soak/anomalies_<ts>.jsonl，摘要留在内存
供 runner 结束时汇总。监控线程持有独立 RCON 连接，不与主循环共享。
"""
from __future__ import annotations

import json
import os
import re
import subprocess
import threading
import time
from collections import Counter
from typing import Optional

import acceptance_chat as ac

# 服务端日志里的异常行；忽略我们已知的噪音模式。
RESPAWN_MARK = "实体重建复活"
RESPAWN_ID_RE = re.compile(r"假人 (\S+) 已死亡")

ERROR_RE = re.compile(r"\[(?:Server thread|WorkerMain|modlog)[^\]]*/(?:ERROR|FATAL)\]|Exception|FATAL")
IGNORE_RE = re.compile(
    r"RCON|Accepting RCON|jline|Terminal|com\.mojang\.brigundy|"
    r"Failed to save.*(session\.lock)|"
    # 原语组会主动停掉 AI 插件容器（隔离），桥接客户端每 20s 重连一次并以
    # WARN 记一条 ConnectException；这是测试自造的预期噪音，不是服务器异常。
    r"AvatarBridgeClient[^\n]*(?:ConnectException|连接 ws://)",
    re.IGNORECASE,
)

# TPS 探测命令，按平台挨个试，找到一个能用的就固定下来。
TPS_CANDIDATES = ("neoforge tps", "forge tps", "tps")


class SoakMonitor(threading.Thread):
    def __init__(self, log_path: str, out_path: str, interval: float = 30.0):
        super().__init__(name="soak-monitor", daemon=True)
        self.log_path = log_path
        self.out_path = out_path
        self.interval = interval
        self.stop_event = threading.Event()

        self.error_samples: dict[str, int] = {}   # 去重后的异常行样本 -> 次数
        self.rss_history: list[float] = []        # JVM RSS (MB)
        self.tps: Optional[str] = None
        self.tps_cmd: Optional[str] = None
        self._log_offset = 0
        self.respawn_hits = 0        # "实体重建复活"累计出现次数（复活风暴检测用）
        self.respawn_ids: Counter = Counter()   # 各假人在窗口内的重建次数
        self._rcon: Optional[ac.RconClient] = None
        self._lock = threading.Lock()

    def take_respawn_burst(self) -> int:
        """取走自上次调用以来的复活次数，用于识别"死亡→重建→再死"循环。"""
        with self._lock:
            n = self.respawn_hits
            self.respawn_hits = 0
            return n

    def drain_respawn_ids(self) -> dict[str, int]:
        """取走窗口内每个假人的重建次数（用于定位是哪个假人在循环）。"""
        with self._lock:
            ids = dict(self.respawn_ids)
            self.respawn_ids.clear()
            return ids

    # ---- 对外只读快照 ----
    def snapshot(self) -> dict:
        with self._lock:
            rss = list(self.rss_history)
            first = rss[0] if rss else None
            last = rss[-1] if rss else None
            growth = None
            if first and last and first > 0:
                growth = round((last - first) / first * 100.0, 1)
            return {
                "errors_total": sum(self.error_samples.values()),
                "error_unique": len(self.error_samples),
                "error_samples": dict(self.error_samples),
                "rss_mb_now": last,
                "rss_mb_max": max(rss) if rss else None,
                "rss_mb_first": first,
                "rss_samples": len(rss),
                "rss_growth_pct": growth,
                "tps": self.tps,
            }

    def stop(self):
        self.stop_event.set()

    # ---- 内部实现 ----
    def _rcon_cmd(self, cmd: str) -> str:
        try:
            if self._rcon is None:
                self._rcon = ac.RconClient(ac.RCON_HOST, ac.RCON_PORT, ac.RCON_PASS)
                self._rcon.connect()
            return self._rcon.command(cmd)
        except Exception:
            try:
                if self._rcon:
                    self._rcon.close()
            except Exception:
                pass
            self._rcon = None
            return ""

    def _scan_log(self):
        """增量读取 latest.log，抽取异常行并去重计数。"""
        try:
            size = os.path.getsize(self.log_path)
            if size < self._log_offset:      # 日志轮转，从头再来
                self._log_offset = 0
            with open(self.log_path, "r", encoding="utf-8", errors="replace") as f:
                f.seek(self._log_offset)
                chunk = f.read()
                self._log_offset = f.tell()
        except (OSError, ValueError):
            return
        for line in chunk.splitlines():
            # 复活风暴计数：假人死亡会走实体重建复活，正常一次就够；
            # 连续出现几十次说明进了"死亡→重建→再死"的循环（实机踩过，
            # 见 notes/复活死循环）。这里独立计数，不依赖 ERROR 级别。
            if RESPAWN_MARK in line:
                m = RESPAWN_ID_RE.search(line)
                with self._lock:
                    self.respawn_hits += 1
                    if m:
                        self.respawn_ids[m.group(1)] += 1
            if not ERROR_RE.search(line) or IGNORE_RE.search(line):
                continue
            key = re.sub(r"^\[[^\]]*\]\s*", "", line.strip())[:200]
            with self._lock:
                first = key not in self.error_samples
                self.error_samples[key] = self.error_samples.get(key, 0) + 1
            if first:
                self._write_anomaly({"time": time.strftime("%H:%M:%S"), "line": key})

    def _write_anomaly(self, record: dict):
        try:
            with open(self.out_path, "a", encoding="utf-8") as f:
                f.write(json.dumps(record, ensure_ascii=False) + "\n")
        except OSError:
            pass

    def _server_pids(self) -> list[int]:
        """找出服务端 JVM 的 pid：读 /proc/<pid>/cmdline，按关键字匹配。

        不能像早期那样把所有 java 进程的 RSS 相加——同一台机器上 gradle
        daemon、IDE、其它项目的 JVM 都会算进去，RSS 曲线会完全失真。
        """
        pids: list[int] = []
        try:
            for entry in os.listdir("/proc"):
                if not entry.isdigit():
                    continue
                try:
                    with open(f"/proc/{entry}/cmdline", "rb") as f:
                        cmdline = f.read().replace(b"\x00", b" ").decode(
                            "utf-8", errors="replace")
                except (OSError, ValueError):
                    continue
                if not cmdline.strip():
                    continue
                low = cmdline.lower()
                if "java" not in low:
                    continue
                # 排除 Gradle wrapper 启动器（它只是转发 runServer，128MB 常驻，
                # 计入会污染 RSS 基线）；真正的服务端 JVM 由 -Dfml.modFolders
                # / net.minecraft.server 等特征识别。
                if "gradle-wrapper.jar" in low:
                    continue
                # runServer 是开发态最可靠的特征；再看 neoforge/服务端主类
                if ("runserver" in low or "net.minecraft.server" in low
                        or "neoforge" in low):
                    pids.append(int(entry))
        except OSError:
            pass
        return pids

    def _sample_resources(self):
        total_kb = 0
        pids = self._server_pids()
        for pid in pids:
            try:
                with open(f"/proc/{pid}/status", encoding="utf-8") as f:
                    for line in f:
                        if line.startswith("VmRSS:"):
                            total_kb += int(line.split()[1])
                            break
            except (OSError, ValueError, IndexError):
                continue
        if not total_kb:
            # 非 Linux / 无权限：退回按进程名汇总，但只认 java
            try:
                out = subprocess.run(["ps", "-eo", "rss=,comm="],
                                     stdout=subprocess.PIPE, timeout=10
                                     ).stdout.decode("utf-8", errors="replace")
                for ln in out.splitlines():
                    parts = ln.split()
                    if len(parts) >= 2 and parts[1] in ("java", "java-jdk") and parts[0].isdigit():
                        total_kb += int(parts[0])
            except Exception:  # noqa: BLE001
                return
        if total_kb:
            with self._lock:
                self.rss_history.append(round(total_kb / 1024.0, 1))

    def _probe_tps(self):
        if self.tps_cmd is None:
            for c in TPS_CANDIDATES:
                reply = self._rcon_cmd(c)
                if reply and "Unknown" not in reply and "incorrect argument" not in reply.lower():
                    self.tps_cmd = c
                    break
            else:
                self.tps_cmd = ""      # 都不可用，不再探测
        if self.tps_cmd:
            reply = self._rcon_cmd(self.tps_cmd)
            if reply:
                with self._lock:
                    self.tps = " ".join(reply.split())[:120]

    def run(self):
        # 只统计本次长稳开跑之后的日志：latest.log 里可能还留着上一次的异常/风暴行，
        # 从 offset=0 扫会把几百上千条历史行当成本次事件（R13 复跑时熔断误触发就是这么来的）。
        try:
            self._log_offset = os.path.getsize(self.log_path)
        except OSError:
            self._log_offset = 0
        while not self.stop_event.is_set():
            self._scan_log()
            self._sample_resources()
            self._probe_tps()
            self.stop_event.wait(self.interval)

    def close(self):
        self.stop()
        try:
            if self._rcon:
                self._rcon.close()
        except Exception:
            pass
