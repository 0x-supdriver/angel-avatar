"""One real move per course; RCON observes but never steers."""
from __future__ import annotations

import argparse
from dataclasses import replace
import math
import re
import time
from collections import deque
from ..venue import GROUND, QUICK_IDS, ROUTES, TILE_NAMES, loaded, validate_lane

NUMBER=r"[-+]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][-+]?\d+)?"
POS = re.compile(r"\[\s*("+NUMBER+r")[dDfF]?\s*,\s*("+NUMBER+r")[dDfF]?\s*,\s*("+NUMBER+r")[dDfF]?\s*\]")
STATE = re.compile(r"state\s*=\s*([A-Z_]+)",re.I)
SAFE_NAME = re.compile(r"[A-Za-z0-9_]{1,16}\Z")


SHORT_KEYS = ("B1","N3","B2","N4","B3","N5","B5","N6","B4","N7","N7BLOCKS","N9",
              "SNKMOVE","JUMPV","JUMPD","JUMPP","C1","C1PURE","C2","C3")
SHORT_QUICK=("JUMPP",)


def cases(ctx):
    from . import primitives
    names=dict(primitives.cases(ctx))
    routes=[(r.id, f"{r.length} 格｜"+ " → ".join(TILE_NAMES[n] for n in r.modules)) for r in ROUTES]
    return routes+[(key,"短途｜"+names[key]) for key in SHORT_KEYS]


def _cmd(ctx,cmd):
    return (ctx.cmd(cmd) or "").strip()


def _position(ctx, a):
    m=POS.search(_cmd(ctx,f"data get entity {a} Pos"))
    return tuple(map(float,m.groups())) if m else None


def _state(ctx, a):
    answer=_cmd(ctx,f"angela set {a} move status")
    m=STATE.search(answer)
    return (m.group(1).upper() if m else "UNKNOWN"),answer


def _mark_seams(route,seams,prev,p):
    if not prev or p[0]<=prev[0]:
        return
    for j in range(1,len(route.modules)):
        x = route.x + j*16 + .5
        if prev[0] <= x <= p[0]:
            t=(x-prev[0])/(p[0]-prev[0])
            y=prev[1] + (p[1]-prev[1])*t
            z=prev[2] + (p[2]-prev[2])*t
            if GROUND-.22 <= y <= GROUND+.32 and route.z+14.9 <= z <= route.z+18.1:
                seams.add(j)


def _drive(ctx, route, avatar, timeout):
    x,y,z=route.start
    gx,gy,gz=route.goal
    checkpoints=set()
    trace=[]
    start=time.monotonic()
    terminal="UNKNOWN"
    p=None
    diamond=False

    def result(status,reason):
        furthest=max((r[1] for r in trace),default=x)
        j=max(0,min(len(route.modules)-1,int((furthest-x)//16)))
        return {"case":route.id,"status":status,"reason":reason,"length":route.length,
                "modules":list(route.modules),"module_at_farthest":TILE_NAMES[route.modules[j]],
                "start":route.start,"goal":route.goal,"final_pos":p,"state":terminal,
                "seams":sorted(checkpoints),"seams_expected":len(route.modules)-1,
                "farthest_column":min(route.length,int(furthest-x)+1),
                "diamond":diamond,"elapsed_s":round(time.monotonic()-start,2),"trace":trace}

    missing=validate_lane(ctx,route)
    if missing:
        return result("FAIL","场地不完整（请在专用 QA 世界重建）："+", ".join(missing))
    _cmd(ctx,f"angela set {avatar} online")
    _cmd(ctx,f"angela set {avatar} stop_all act")
    _cmd(ctx,f"clear {avatar}")
    _cmd(ctx,f"effect clear {avatar}")
    _cmd(ctx,f"gamemode survival {avatar}")
    _cmd(ctx,f"tp {avatar} {x+.5} {y+1} {z+.5} -90 0")
    p = _position(ctx, avatar)
    if not p or math.dist(p,(x+.5,y+1,z+.5))>.24:
        return result("FAIL","无法把专用假人放在起点")
    # Exactly one move per course. No automatic retries, teleports, or midpoints.
    start=time.monotonic()
    last_reply=_cmd(ctx,f"angela set {avatar} move act x={gx} y={gy} z={gz} mode=walk coord_mode=ground")
    points=deque()
    prior=p
    try:
        if not any(s in last_reply for s in ("开始步行移动","已提交","已入队")):
            return result("FAIL",f"唯一的 move 未确认受理：{last_reply!r}")
        while (elapsed := time.monotonic()-start)<timeout:
            p = _position(ctx,avatar)
            if p is None:
                return result("FAIL","假人离线或 RCON 无法读取位置")
            terminal,last_reply = _state(ctx,avatar)
            trace.append([round(elapsed,2),*(round(v,3) for v in p)])
            points.append((elapsed,p))
            while points and elapsed-points[0][0]>24:
                points.popleft()
            if not route.x-.35 <= p[0] <= route.x+route.length+.35 or not route.z+.30 <= p[2] <= route.z+31.70:
                return result("FAIL","脱离赛道边界")
            if p[1] < 191 or p[1] > 213.8:
                return result("FAIL","跌入深渊或越过侧墙")
            elapsed_between=trace[-1][0]-(trace[-2][0] if len(trace)>1 else 0)
            if math.dist(prior,p)>max(8,elapsed_between*14):
                return result("FAIL","采样到异常跳变（疑似传送/重建；不计步行通过）")
            _mark_seams(route,checkpoints,prior,p)
            prior=p
            if gx<=p[0]<gx+1 and gz<=p[2]<gz+1 and abs(p[1]-gy-1)<.18:
                diamond="Test passed" in _cmd(ctx,f"execute as {avatar} at @s if block ~ ~-1 ~ minecraft:diamond_block")
                if diamond and terminal=="IDLE":
                    if len(checkpoints)!=len(route.modules)-1:
                        return result("FAIL","到达终点但未通过全部段口；检查轨迹和采样")
                    return result("PASS","一次 move，全部段口，脚下钻石且 IDLE")
            if elapsed>=2.8 and terminal in {"ERROR","ABORTED","DISABLED","IDLE"}:
                return result("FAIL",f"未到终点即 {terminal}：{last_reply}")
            if len(points)>4 and elapsed-points[0][0]>=22:
                xs=[v[0] for _,v in points]
                zs=[v[2] for _,v in points]
                if max(xs)-min(xs)<.85 and max(zs)-min(zs)<.85:
                    return result("FAIL","约 24 秒无有效水平进展")
            time.sleep(.15)
        return result("FAIL",f"到达测试时限 ({timeout:g}s)")
    finally:
        _cmd(ctx,f"angela set {avatar} stop_all act")
        _cmd(ctx,f"tp {avatar} 43.5 201 44.5")


def run(ctx):
    options=ctx.options
    by_id={r.id:r for r in ROUTES}
    case=getattr(options,"case",None)
    if case:
        keys=list(dict.fromkeys(k.strip().upper() for k in case.split(",") if k.strip()))
        unknown=[k for k in keys if k not in by_id and k not in SHORT_KEYS]
        if not keys or unknown:
            raise ValueError(f"未知寻路用例: {unknown or case}")
        selected=[by_id[k] for k in keys if k in by_id]
        short=[k for k in keys if k in SHORT_KEYS]
    elif getattr(options,"quick",False):
        selected=[by_id[id_] for id_ in QUICK_IDS]
        short=list(SHORT_QUICK)
    else:
        selected=ROUTES
        short=list(SHORT_KEYS)
    if not case and getattr(options,"nav_long_only",False):
        short=[]
    local=None
    if short:
        from . import primitives
        local=primitives.run(replace(ctx,options=argparse.Namespace(**{**vars(options),"case":",".join(short)})))
    avatar=ctx.actors[0]
    if not SAFE_NAME.fullmatch(avatar):
        raise ValueError("unsafe Minecraft fake-player ID")
    reports=[]
    for route in selected:
        with loaded(ctx, route.bounds):
            timeout=200 if route.length==128 else 260
            report=_drive(ctx,route,avatar,timeout)
            reports.append(report)
            if callable(getattr(ctx,"emit",None)):
                ctx.emit({"kind":"route",**report})
            print(f"[导航] {route.id} {report['status']} {report['elapsed_s']}s：{report['reason']}",flush=True)
    status = ("FAIL" if (local and local["status"]=="FAIL") or any(r["status"]=="FAIL" for r in reports)
              else "SKIP" if local and local["status"]=="SKIP"
              else "PASS")
    return {"status":status,
            "passed":sum(r["status"]=="PASS" for r in reports),"total":len(reports),"routes":reports,
            "short":local}
