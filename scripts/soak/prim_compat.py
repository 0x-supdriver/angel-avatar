# -*- coding: utf-8 -*-
"""全量原语场景 · 第四块：第三方兼容（P50–P52）。

签名来源：CompatCapabilities（源码只读分析）。
tpa_request / tpa_respond 依赖 tpa_anywhere 或 warputils，warp_teleport 依赖
warputils。模组未装时 handler 回显「未检测到 ... 模组。」——此类环境缺失一律
判 MANUAL，不算长稳失败；模组在装时才做真实断言。
"""
from __future__ import annotations

import time

import acceptance_chat as ac

from . import primitives as P


def _base(h: "ac.Harness"):
    h.cmd(f"angela set {P.AVATAR} stop_all act")
    h.cmd(f"angela set {P.TARGET_AVATAR} stop_all act")
    h.cmd(f"kill @e[type=!minecraft:player,{P.kill_anchor()}]")
    P.tp_avatar(h, 4.5, 201.0, 4.5)
    h.cmd(f"tp {P.TARGET_AVATAR} 10.5 201 4.5")
    time.sleep(0.3)


def _ensure_target(h: "ac.Harness"):
    h.ensure_avatar(P.TARGET_AVATAR)
    h.cmd(f"angela set {P.TARGET_AVATAR} stop_all act")


def _missing_mod(reply: str) -> bool:
    # 「未检测到 xx 模组」= 模组缺失；「已禁用」= 能力被配置关闭。
    # 两者都是环境问题而非被测行为，一律 MANUAL。
    return "未检测到" in reply or "已禁用" in reply


def p_tpa_request(h: "ac.Harness"):
    """001 → 002 发 tpa 请求：模组在装验证派发回显；未装 MANUAL。"""
    _base(h)
    _ensure_target(h)
    echo = P.fire(h, "tpa_request", f"target={P.TARGET_AVATAR} mode=tpa")
    time.sleep(0.5)
    if _missing_mod(echo):
        return None, f"环境无 tpa_anywhere/warputils（回显={echo[:50]}），装模组后重测"
    ok = "已发送" in echo or "已派发" in echo
    return ok, f"回显={echo[:60]}"


def p_tpa_respond(h: "ac.Harness"):
    """002 → 001 发请求，001 响应拒绝（避免真实传送）；未装 MANUAL。"""
    _base(h)
    _ensure_target(h)
    r_req = h.cmd(f"angela set {P.TARGET_AVATAR} tpa_request act target={P.AVATAR} mode=tpa")
    time.sleep(0.5)
    echo = P.fire(h, "tpa_respond", "accept=false")
    time.sleep(0.5)
    if _missing_mod(echo) or _missing_mod(r_req):
        return None, f"环境无 tpa 模组（req={r_req[:40]}，resp={echo[:40]}），装模组后重测"
    ok = "已响应" in echo or "已派发" in echo
    return ok, f"req={r_req[:40]}，respond={echo[:50]}（选拒绝，避免真实传送）"


def p_warp_teleport(h: "ac.Harness"):
    """sethome → warp 列表两连：验证指令派发链路；无 warputils MANUAL。"""
    _base(h)
    r1 = P.fire(h, "warp_teleport", "mode=sethome name=soakhome")
    time.sleep(0.5)
    r2 = P.fire(h, "warp_teleport", "mode=spawn")
    time.sleep(0.5)
    if _missing_mod(r1) or _missing_mod(r2):
        return None, f"环境无 warputils（sethome={r1[:40]}，spawn={r2[:40]}），装模组后重测"
    # sethome 后把假人拉回基准点，避免残留位置漂移
    P.tp_avatar(h, 4.5, 201.0, 4.5)
    ok = ("已执行" in r1 or "已派发" in r1) and ("已执行" in r2 or "已派发" in r2)
    return ok, f"sethome={r1[:44]}，spawn={r2[:44]}"


P_CASES = [
    P.case("TPAREQ", "tpa_request 发送传送请求", "依赖 tpa 模组；在装验证派发，未装 MANUAL。", p_tpa_request),
    P.case("TPARES", "tpa_respond 响应传送请求", "002 发请求、001 拒绝，避免真实传送；未装 MANUAL。", p_tpa_respond),
    P.case("WARP", "warp_teleport sethome/spawn", "依赖 warputils；在装验证两条指令派发，未装 MANUAL。", p_warp_teleport),
]
