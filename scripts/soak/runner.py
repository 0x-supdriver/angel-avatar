# -*- coding: utf-8 -*-
"""长稳轮换执行器。

把场景表按固定顺序反复轮换，每个场景走「stop_all → reset_avatar → prep →
action → 收尾」，每轮开头 restore_venue 复原平台；结果逐条写
run/soak/soak_results_<ts>.jsonl，结束输出摘要。
同一场景连续失败超过阈值会被隔离，其余场景继续跑，避免单个坏场景污染整轮。
"""
from __future__ import annotations

import json
import os
import signal
import sys
import time
from typing import Optional

import acceptance_chat as ac
from acceptance_chat import Case

from . import config, extras
from .monitor import SoakMonitor
from .primitives import ensure_online, kill_anchor, reset_avatar, restore_venue

# action 可返回 True/False/None，也可直接返回 "PASS"/"FAIL"/"CHECK"/"MANUAL"。
# R 组的硬失败（如死亡重建循环）用 "FAIL"，不再混进 CHECK。
RESULT_LABEL = {True: "PASS", False: "CHECK", None: "MANUAL",
                "PASS": "PASS", "FAIL": "FAIL", "CHECK": "CHECK", "MANUAL": "MANUAL"}
HARD_FAIL = "FAIL"


class SoakRunner:
    def __init__(self, duration_hours: float, interval_s: float, keys: list[str],
                 max_rounds: int = 0):
        self.duration_s = duration_hours * 3600.0
        self.interval_s = interval_s
        self.keys = keys
        self.max_rounds = max_rounds

        self.h = ac.Harness("", ac.AVATAR, False, True,
                            {"A", "B", "C", "D", "N", "S", "K", "X"}, False)
        os.makedirs(config.SOAK_DIR, exist_ok=True)
        ts = time.strftime("%Y%m%d_%H%M%S")
        self.result_path = os.path.join(config.SOAK_DIR, f"soak_results_{ts}.jsonl")
        self.summary_path = os.path.join(config.SOAK_DIR, f"summary_{ts}.txt")
        self.monitor = SoakMonitor(
            ac.LOG_PATH, os.path.join(config.SOAK_DIR, f"anomalies_{ts}.jsonl"))
        self.stats: dict[str, dict[str, int]] = {}
        self.fail_details: list[str] = []
        self.quarantined: set[str] = set()
        self.consecutive_fail: dict[str, int] = {}
        self.revived_avatars: dict[str, int] = {}   # 假人掉线被自动拉起的次数
        self.start_time = 0.0
        self.round_no = 0
        self.stop_flag = False
        signal.signal(signal.SIGTERM, self._on_term)

    def _on_term(self, *_):
        print("[soak] 收到 SIGTERM，准备优雅收尾", flush=True)
        self.stop_flag = True

    # ---- 基础 ----
    def _probe_server(self) -> bool:
        """RCON 探活；连不上按固定节奏重试，期间日志扫描照常。"""
        for _ in range(config.PROBE_RETRIES):
            reply = self.h.cmd("list")
            if reply:
                return True
            # Harness.cmd 会吞掉异常，但底层 socket 断链后不会自愈（sock 非
            # None 就不会重连），表现为后续所有命令永久静默失败。这里主动
            # 关闭，让下一次 cmd 走 RconClient.connect() 重建连接。
            try:
                self.h.rcon.close()
            except Exception:  # noqa: BLE001
                pass
            print(f"[soak] RCON 无响应，{config.PROBE_RETRY_WAIT_S:.0f}s 后重试", flush=True)
            time.sleep(config.PROBE_RETRY_WAIT_S)
            if self.stop_flag:
                return False
        return False

    def _record(self, round_no: int, case: Case, ok,
                detail: str, elapsed: float):
        label = RESULT_LABEL[ok]
        stat = self.stats.setdefault(
            case.key, {"PASS": 0, "FAIL": 0, "CHECK": 0, "MANUAL": 0})
        stat[label] += 1
        record = {
            "time": time.strftime("%Y-%m-%d %H:%M:%S"),
            "round": round_no, "key": case.key, "result": label,
            "detail": detail, "elapsed": round(elapsed, 2),
        }
        try:
            with open(self.result_path, "a", encoding="utf-8") as f:
                f.write(json.dumps(record, ensure_ascii=False) + "\n")
        except OSError:
            pass
        if ok is False or ok == HARD_FAIL:
            self.fail_details.append(f"R{round_no} {case.key}: {detail}")
            self.consecutive_fail[case.key] = self.consecutive_fail.get(case.key, 0) + 1
            if self.consecutive_fail[case.key] >= config.QUARANTINE_AFTER:
                self.quarantined.add(case.key)
                print(f"[soak] {case.key} 连续失败 "
                      f"{self.consecutive_fail[case.key]} 次，本轮隔离", flush=True)
        else:
            self.consecutive_fail[case.key] = 0

    def _run_one(self, round_no: int, case: Case):
        """完整跑一个场景：重置 → 前置 → 动作 → 收尾（恢复 PvP、停任务）。"""
        print(f"[soak] R{round_no} ▶ {case.key} {case.title}", flush=True)
        t0 = time.time()
        try:
            self.h.cmd(f"angela set {ac.AVATAR} stop_all act")
            # 假人掉线兜底：掉线后所有 RCON 动作都不生效，必须自动拉起，
            # 否则后续场景会静默误判（实机遇到过一次全部下线）。
            for a in ensure_online(self.h):
                self.revived_avatars[a] = self.revived_avatars.get(a, 0) + 1
                print(f"[soak] ⚠ 假人 {a} 掉线，已自动重新上线", flush=True)
            # 用长稳自己的平台复位，取代 acceptance_chat 里会 tp 到旧地表
            # y=81 的 reset_common（详见 primitives.reset_avatar 注释）。
            reset_avatar(self.h)
            case.prepare(self.h)
            ok, detail = case.action(self.h)
        except Exception as e:  # 脚本自身异常也记 CHECK，不中断长稳
            ok, detail = False, f"脚本异常: {type(e).__name__}: {e}"
        finally:
            # 用例可能临时关过 PvP（N1/N2/K1/K2），这里兜底恢复。
            self.h.cmd("angela config set enable_pvp true")
            self.h.cmd(f"angela set {ac.AVATAR} stop_all act")
            # 场景异常退出时（如脚本异常跳过了自带清理），兜底清残留测试
            # 实体，防止污染后续场景（如 N2 的"无目标原地转"会被残留僵尸
            # 骗去追击）。正常路径下场景已自行清理，这里只是幂等补刀。
            self.h.cmd(f"kill @e[type=!minecraft:player,{kill_anchor()}]")
        elapsed = time.time() - t0
        # 复活风暴熔断：正常死亡一次就重建一次，短窗口内几十次说明进了
        # "死亡→重建→再死"循环。继续跑只会刷日志、漏实体，直接停下等人。
        burst = self.monitor.take_respawn_burst()
        if burst >= 20:
            # 先把在循环的假人下线止血：不停的话每秒重建 6~7 次，几秒钟就能刷出
            # 几千个实体 id（实机踩过），日志与实体表都会被冲烂，人工也来不及救。
            looping = [a for a, n in self.monitor.drain_respawn_ids().items() if n >= 10]
            for a in looping:
                self.h.cmd(f"angela set {a} offline")
            msg = (f"检测到复活风暴：{case.key} 之后短窗口内出现 {burst} 次实体重建，"
                   f"疑似假人死亡复活死循环，已主动停止长稳"
                   f"（{'，'.join(looping) or '假人'} 已下线止血，详见 notes 与日志）")
            print(f"[soak] ⚠ {msg}", flush=True)
            self.fail_details.append(msg)
            self.stop_flag = True
        self._record(round_no, case, ok, detail, elapsed)
        snap = self.monitor.snapshot()
        print(f"[soak] R{round_no} ◀ [{RESULT_LABEL[ok]}] {case.key} "
              f"{detail}（{elapsed:.1f}s；日志错误={snap['errors_total']}）",
              flush=True)

    # ---- 主循环 ----
    def run(self) -> int:
        self.start_time = time.time()
        deadline = self.start_time + self.duration_s
        cases = [extras.get_case(k) for k in self.keys]
        missing = [k for k, c in zip(self.keys, cases) if c is None]
        if missing:
            print(f"[soak] 未知场景: {','.join(missing)}", file=sys.stderr)
            return 2
        cases = [c for c in cases if c is not None]

        if not self._probe_server():
            print("[soak] 服务器不可达，放弃本次长稳", flush=True)
            return 1
        self.h.startup()
        self.monitor.start()
        print(f"[soak] 开跑：{len(cases)} 个场景轮换，时长 "
              f"{self.duration_s/3600:.1f}h，结果 -> {self.result_path}", flush=True)

        round_no = 0
        self.round_no = 0
        while not self.stop_flag:
            round_no += 1
            self.round_no = round_no
            if self.max_rounds and round_no > self.max_rounds:
                break
            # 每轮开始复原被上一轮场景改过的平台格（墙/盒子/沟/台）
            restore_venue(self.h)
            for case in cases:
                if self.stop_flag or time.time() >= deadline:
                    break
                if case.key in self.quarantined:
                    continue
                if not self._probe_server():
                    self.stop_flag = True
                    break
                self._run_one(round_no, case)
                time.sleep(self.interval_s)
            if time.time() >= deadline or (self.max_rounds and round_no >= self.max_rounds):
                break

        self.finish(round_no)
        return 0 if not self.fail_details else 1

    # ---- 收尾 ----
    def finish(self, round_no: int):
        self.monitor.close()
        elapsed = time.time() - self.start_time
        snap = self.monitor.snapshot()
        lines = [
            "=" * 62,
            f"AngelAvatar 长稳摘要  {time.strftime('%Y-%m-%d %H:%M:%S')}",
            f"实际时长 {elapsed/3600:.2f}h，完成 {round_no} 轮，场景 {len(self.keys)} 个",
            f"结果文件 {self.result_path}",
            "-" * 62,
            f"{'场景':6} {'PASS':>6} {'FAIL':>6} {'CHECK':>6} {'MANUAL':>7}  备注",
        ]
        for key in self.keys:
            st = self.stats.get(key, {"PASS": 0, "FAIL": 0, "CHECK": 0, "MANUAL": 0})
            note = "已隔离" if key in self.quarantined else ""
            lines.append(
                f"{key:6} {st['PASS']:>6} {st['FAIL']:>6} {st['CHECK']:>6} "
                f"{st['MANUAL']:>7}  {note}")
        lines += [
            "-" * 62,
            f"日志异常：{snap['errors_total']} 条 / 去重 {snap['error_unique']} 种",
        ]
        growth = snap.get("rss_growth_pct")
        if growth is None:
            lines.append("JVM RSS：样本不足（监控未采到数据）")
        else:
            lines.append(
                f"JVM RSS：起 {snap['rss_mb_first']} MB → 终 {snap['rss_mb_now']} MB"
                f"（峰值 {snap['rss_mb_max']} MB，{snap['rss_samples']} 个样本，"
                f"增长 {growth:+.1f}%）")
            if growth is not None and growth > 10.0:
                lines.append("  ⚠ RSS 增长超过 10%，需结合轮次数判断是否存在泄漏")
        lines.append(f"TPS：{snap['tps'] or '未采集到'}")
        if self.revived_avatars:
            lines.append("假人掉线自动拉起：" + "，".join(
                f"{k} x{v}" for k, v in sorted(self.revived_avatars.items())))
            lines.append("  ⚠ 出现掉线说明模组存在假人意外离线，需单独复现排查")
        if snap["error_samples"]:
            lines.append("异常样本 TOP：")
            for line, n in sorted(snap["error_samples"].items(),
                                  key=lambda kv: -kv[1])[:8]:
                lines.append(f"  x{n}  {line[:120]}")
        if self.fail_details:
            lines.append("FAIL/CHECK 明细（首 20 条）：")
            lines.extend(f"  {d}" for d in self.fail_details[:20])
        text = "\n".join(lines)
        print(text, flush=True)
        try:
            with open(self.summary_path, "w", encoding="utf-8") as f:
                f.write(text + "\n")
        except OSError:
            pass

    def close(self):
        self.monitor.close()
        self.h.close()
