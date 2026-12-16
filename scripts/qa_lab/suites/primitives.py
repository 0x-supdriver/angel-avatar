"""All original primitive cases plus 1.2.0 failure-path regressions."""
from __future__ import annotations

from contextlib import contextmanager
import json
from pathlib import Path
import re
import stat
import tempfile
import time
from ..core import MARKER
from ._legacy import ACTORS, connected, harness, load, run_list, select

ADDED = {
    "USEMILK": "喝奶正常完成：中毒消失，副手变空桶",
    "USECUT": "喝奶确认开始后移走副手，必须 ERROR 且中毒保留",
    "USEEARLY": "10 tick 提前松手，必须 ERROR 且中毒保留",
    "USESHOT": "只有一颗雪球要求连发两次，第二发缺料必须 ERROR",
    "CRAFTP": "两把石镐备料齐，全批受理后移走第二把圆石；首把保留并 ERROR",
    "COOPAUTH": "非队长不得解散/移交，队长移交后才可结束",
    "SAYID": "显示名不冒充真实 ID；同队协作中真实 ID 可私聊",
    "ROOMARGS": "聊天室参数与空状态回归；全链路见 R15",
}
UPDATED = {"COOPF": "定向互听围栏：公屏不计数、单人触发、队长放行、真人插话重置",
           "COOPX": "重复建队：非队长不可改目标，原队长可更新目标"}
REVISED = {
    "C1": "允许改地形：挖开石盒两格并到站",
    "N7": "允许改地形但无路：增强重试必须有终点",
    "JUMPP": "干燥跑道：实跳跨两格空沟，到第一块落脚砖",
    "RUNCMD": "旧编号保留：改测 query_blocks 的合法半径与可见统计",
    "RUNCMDX": "旧编号保留：query_blocks 拒绝越界半径",
    "X4": "桥接断开时 BOT_TO_MOD WAITING，三假人正常在线",
    "X6": "确认已移除任意指令原语，不发出实际指令",
}
QUICK = {"JUMPP", "COOPF", "COOPX", "WAIT", "ITRB", "USEMILK", "USECUT", "USEEARLY", "USESHOT", "CRAFTP", "COOPAUTH", "SAYID", "ROOMARGS"}


def cases(ctx):
    _, config, extras, _, _ = load(ctx)
    return list(ADDED.items()) + [(k, REVISED.get(k, UPDATED.get(k, extras.get_case(k).title))) for k in config.DEFAULT_KEYS] + [("C1PURE", "禁改地形：密闭石盒快速失败且不破墙"),
                  ("N7BLOCKS", "密闭高腔：带12块圆石，记录垫高、挖掘和终态")]


def _state(h, a, cap):
    m = re.search(r"\bstate=(\w+)", h.cmd(f"angela set {a} {cap} status") or "")
    return m.group(1) if m else ""


def _poll(predicate, seconds, interval=.06):
    end = time.monotonic() + seconds
    while True:
        val = predicate()
        if val or time.monotonic() >= end:
            return val
        time.sleep(interval)


def _poison(h):
    return "minecraft:poison" in (h.cmd(f"data get entity {ACTORS[0]} active_effects") or "")


def _milk(h, profile):
    a = ACTORS[0]
    h.cmd(f"effect clear {a}")
    h.cmd(f"effect give {a} minecraft:poison 20 0 true")
    h.cmd(f"item replace entity {a} weapon.offhand with minecraft:milk_bucket")
    if not _poison(h):
        return False, "前置失败：未在假人的 active_effects 读到中毒"
    hold = " hold_ticks=10" if profile == "early" else " hold_ticks=60" if profile == "cut" else ""
    _poll(lambda: _state(h, a, "use_item") not in {"COOLDOWN","RUNNING"}, 2)
    echo = h.cmd(f"angela set {a} use_item act hand=off{hold}")
    running = _poll(lambda: _state(h, a, "use_item") == "RUNNING", .32)
    if running and profile == "cut":
        time.sleep(.22)
        h.cmd(f"item replace entity {a} weapon.offhand with minecraft:air")
    expect = {"ERROR"} if profile in ("early", "cut") else {"IDLE", "COOLDOWN"}
    _poll(lambda: _state(h, a, "use_item") in (expect | {"ERROR"}) and
          (profile != "normal" or not _poison(h)), 4)
    state = _state(h, a, "use_item")
    poison = _poison(h)
    off = h.cmd(f"data get entity {a} equipment.offhand")
    is_bucket = '"minecraft:bucket"' in off
    passed = running and state in expect and poison == (profile != "normal")
    if profile == "normal":
        passed = passed and is_bucket
    elif profile == "cut":
        passed = passed and "milk_bucket" not in off
    return bool(passed), f"接受={echo}; 目睹RUNNING={running}; 终态={state}; 中毒保留={poison}; 空桶={is_bucket}"


def _shots(h):
    a = ACTORS[0]
    h.cmd(f"item replace entity {a} weapon.offhand with minecraft:snowball")
    _poll(lambda: _state(h, a, "use_item") not in {"COOLDOWN","RUNNING"}, 2)
    echo = h.cmd(f"angela set {a} use_item act hand=off shots=2 x=10.5 y=201 z=4.5")
    _poll(lambda: _state(h, a, "use_item") == "ERROR", 5)
    state = _state(h, a, "use_item")
    inv = h.cmd(f"data get entity {a} Inventory")
    return (state == "ERROR" and "snowball" not in inv and "已发射 1 发" in echo), \
        f"启动={echo}; 终态={state}; 剩余雪球={'snowball' in inv}"


def _craft_partial(h):
    a = ACTORS[0]
    bench = "4 201 7"
    h.cmd(f"setblock {bench} minecraft:crafting_table")
    h.cmd(f"item replace entity {a} hotbar.0 with minecraft:cobblestone 6")
    h.cmd(f"item replace entity {a} hotbar.1 with minecraft:stick 4")
    try:
        echo = h.cmd(f"angela set {a} craft act item=stone_pickaxe station=crafting_table count=2 x=4 y=201 z=7")
        running = _poll(lambda: _state(h, a, "craft") == "RUNNING", .6)
        stolen = h.cmd(f"clear {a} minecraft:cobblestone 3") if running else ""
        _poll(lambda: _state(h, a, "craft") == "ERROR", 7)
        state = _state(h, a, "craft")
        inv = h.cmd(f"data get entity {a} Inventory")
        produced = h.cmd(f"clear {a} minecraft:stone_pickaxe 0")
        sticks = h.cmd(f"clear {a} minecraft:stick 0")
        m = re.search(r'\{[^{}]*(?:id:\s*"minecraft:stick"[^{}]*count:\s*2\b|count:\s*2\b[^{}]*id:\s*"minecraft:stick")[^{}]*\}', inv)
        ok = running and bool(re.search(r"\b3\b", stolen)) and state == "ERROR" and inv.count('"minecraft:stone_pickaxe"') == 1 and bool(m) and (
            bool(re.search(r"\b1\b", produced)) and bool(re.search(r"\b2\b", sticks)))
        return ok, f"回显={echo}; 目睹RUNNING={running}; 撤料={stolen}; 终态={state}; 产物计数={produced}; 剩余木棍={sticks}; 背包={inv[:480]}"
    finally:
        h.cmd(f"setblock {bench} minecraft:air")


def _coop(h, a, text):
    return h.cmd(f"angela set {a} coop act {text}")


def _park_for_social(h):
    for a, x in zip(ACTORS, (4, 8, 12)):
        h.cmd(f"tp {a} {x}.5 201 4.5")
        _coop(h, a, "action=end")
    h.cmd("angela debug chat QATester 重置本测试轮互听围栏")


def _coop_auth(h):
    a,b,c = ACTORS
    _park_for_social(h)
    try:
        start = _coop(h, a, "action=start goal=QA-coop-authority")
        denied_end = _coop(h, b, "action=end")
        denied_handoff = _coop(h, c, f"action=transfer_leader target={b}")
        still_a = _coop(h, b, "action=status")
        transfer = _coop(h, a, f"action=transfer_leader target={b}")
        now_b = _coop(h, a, "action=status")
        ended = _coop(h, b, "action=end")
        final = _coop(h, a, "action=status")
        return all(("已发起" in start, "仅队长" in denied_end, "仅当前队长" in denied_handoff,
                    a in still_a, "已将" in transfer, b in now_b, "已结束" in ended, "无活跃" in final)), \
            " | ".join((start,denied_end,denied_handoff,still_a,transfer,now_b,ended,final))
    finally:
        for actor in ACTORS:
            _coop(h,actor,"action=end")


def _fence(h):
    a,b,c = ACTORS
    _park_for_social(h)
    try:
        _coop(h,a,"action=start goal=QA-fence")
        def state():
            out = _coop(h,a,"action=status")
            m = re.search(r"围栏计数:\s*(\d+)/(\d+)",out)
            return tuple(map(int,m.groups())) if m else None
        cap = state()
        if not cap or not 2 <= cap[1] <= 64:
            return None, f"本用例要求合理围栏上限 2..64，当前状态={cap}"
        h.cmd(f"angela set {a} say act text=QA_public_outside_room")
        public = state()
        for n in range(cap[1]):
            reply = h.cmd(f"angela set {a} say act target_player={b} text=QA_private_{n}")
            if "已发送消息" not in reply:
                return False, f"初次围栏触发前的定向消息 {n+1} 被拒绝：{reply}"
        tripped = state()
        blocked = h.cmd(f"angela set {a} say act target_player={b} text=QA_private_blocked")
        other = h.cmd(f"angela set {b} say act target_player={c} text=QA_other_sender")
        reset = _coop(h,a,"action=reset_fence reason=QA")
        resumed = h.cmd(f"angela set {a} say act target_player={b} text=QA_private_resumed")
        h.cmd("angela debug chat QATester 重置本测试轮互听围栏")
        human = state()
        return all((public==cap, tripped==(cap[1],cap[1]), "围栏" in blocked,
                    "已发送消息" in other, "已清除" in reset, "已发送消息" in resumed,
                    human==cap)), f"初始={cap}, 公屏后={public}, 私聊后={tripped}, 拦截={blocked}, 其他发送方={other}, 放行={reset}, 恢复={resumed}, 真人插话后={human}"
    finally:
        for actor in ACTORS:
            _coop(h,actor,"action=end")


def _repeat_coop(h):
    a,b,_ = ACTORS
    _park_for_social(h)
    try:
        start = _coop(h,a,"action=start goal=qa-original-goal")
        denied = _coop(h,b,"action=start goal=qa-nonleader-goal")
        retained = _coop(h,a,"action=status")
        same = _coop(h,a,"action=start goal=qa-leader-goal")
        updated = _coop(h,b,"action=status")
        return all(("已发起" in start, "仅队长" in denied, "qa-original-goal" in retained,
                    "已有协作队长" in same, "qa-leader-goal" in updated, a in updated)), \
            " | ".join((start,denied,retained,same,updated))
    finally:
        for actor in ACTORS:
            _coop(h,actor,"action=end")

def _say_id(h):
    a,b,_ = ACTORS
    _park_for_social(h)
    try:
        before = h.cmd(f"angela set {a} say act target_player={b} text=QA_no_coop")
        _coop(h,a,"action=start goal=QA-whisper-id")
        typo = h.cmd(f"angela set {a} say act target_player=QAMissingDisplay text=QA_wrong_id")
        after = h.cmd(f"angela set {a} say act target_player={b} text=QA_real_id")
        return ("同队" in before and "未找到在线私聊目标玩家" in typo and "已发送消息" in after), \
            f"未组队={before}; 不存在目标={typo}; 真实 ID={after}；此项仅验服务端门禁，不断言接收端回调"
    finally:
        for actor in ACTORS:
            _coop(h,actor,"action=end")


def _room_args(h):
    a = ACTORS[0]
    status = h.cmd(f"angela set {a} chatroom act action=status")
    invalid_status = h.cmd(f"angela set {a} chatroom act action=status topic=QA")
    invalid_time = h.cmd(f"angela set {a} chatroom act action=create duration_seconds=0")
    bad_members = h.cmd(f"angela set {a} chatroom act action=create duration_seconds=30 members={ACTORS[1]}")
    return all(("未加入" in status, "仅 create" in invalid_status, ("范围" in invalid_time or "不能小于" in invalid_time),
                "字符串数组" in bad_members)), \
        f"状态={status}; 非法附带参数={invalid_status}; 非法时长={invalid_time}; 非法 members={bad_members}"


def _query_blocks(h, invalid=False):
    a=ACTORS[0]
    radius=9 if invalid else 2
    out=h.cmd(f"angela set {a} query_blocks act radius={radius}")
    if "冷却中" in out and not invalid:
        time.sleep(1.2)
        out=h.cmd(f"angela set {a} query_blocks act radius={radius}")
    if invalid:
        return "参数校验失败" in out and "radius" in out, out
    hit = re.search(r"半径 2 内可见 (\d+) 个非空气方块[，,](\d+) 种",out)
    return bool(hit and int(hit[1]) >= int(hit[2]) >= 1), out


def _write_atomic(path, data, mode=None):
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as handle:
        temp = Path(handle.name)
        handle.write(data)
    try:
        if mode is not None:
            temp.chmod(mode)
        temp.replace(path)
    finally:
        temp.unlink(missing_ok=True)


@contextmanager
def _terrain_mode(ctx, h, actor, allowed):
    # Edit only the disposable QA server, never the source repo or live config.
    root = Path(ctx.log).resolve().parent.parent
    marker = root / ".angelavatar-qa-lab"
    if not marker.is_file() or marker.read_text().strip() != MARKER:
        raise RuntimeError("非 QA 隔离服，不写配置")
    path = root / "config" / "angelavatar" / "overrides.json"
    if path.is_symlink() or not path.resolve().is_relative_to(root):
        raise RuntimeError("覆盖配置链接指向非 QA 路径")
    previous = path.read_bytes() if path.exists() else None
    original_mode = stat.S_IMODE(path.stat().st_mode) if previous is not None else None
    old = json.loads(previous) if previous is not None else {}
    if not isinstance(old, dict) or not isinstance(old.get(actor, {}),dict):
        raise RuntimeError("覆盖配置不是有效对象")
    updated = {**old, actor:{**old.get(actor,{}),"allowWorldModify":allowed}}
    _write_atomic(path,json.dumps(updated,ensure_ascii=False,indent=2).encode(),original_mode)
    try:
        ack=h.cmd("angela config reload")
        if "已重新加载" not in ack:
            raise RuntimeError("未确认重载覆盖配置: "+ack)
        yield
    finally:
        if previous is None:
            path.unlink(missing_ok=True)
        else:
            _write_atomic(path,previous,original_mode)
        ack=h.cmd("angela config reload")
        if "已重新加载" not in ack:
            raise RuntimeError("未确认恢复原覆盖配置: "+ack)


def _block(h,x,y,z,name):
    return "Test passed" in h.cmd(f"execute if block {x} {y} {z} minecraft:{name}")


def _closed_move(ctx,h,variant):
    a=ACTORS[0]
    vertical=variant in {"unreachable","materials"}
    materials=variant=="materials"
    allow=variant!="pure"
    expect_arrival=variant=="dig"
    top=208 if vertical else 202
    limit=65 if vertical else (35 if expect_arrival else 6)
    with _terrain_mode(ctx,h,a,allow):
        # TerrainSnapshot protects all digging within 3 blocks of light blocks.
        # The hub's lamp touches this fixture. Temporarily replace only this
        # known QA lamp, so pure vs digging compares the exact same stone box.
        is_lamp = _block(h,2,200,5,"jack_o_lantern")
        if not is_lamp and not _block(h,2,200,5,"stone"):
            return False,"石盒旁的布置不符合 QA 场地"
        try:
            if is_lamp:
                h.cmd("setblock 2 200 5 minecraft:stone")
                if not _block(h,2,200,5,"stone"):
                    return False,"未能临时移除会保护石墙的场地地灯"
            h.cmd(f"fill 1 201 3 3 {top} 5 minecraft:stone")
            h.cmd("fill 2 201 4 2 202 4 minecraft:air")
            if not all(_block(h,3,y,4,"stone") for y in (201,202)) or not _block(h,2,201,4,"air"):
                return False,"测试夹具没有正确封闭"
            h.cmd(f"clear {a}")
            if materials:
                h.cmd(f"item replace entity {a} hotbar.0 with minecraft:cobblestone 12")
            def block_count():
                r=h.cmd(f"clear {a} minecraft:cobblestone 0")
                m=re.search(r"Found (\d+) matching",r)
                if m:
                    return int(m[1])
                if "No items were found" in r:
                    return 0
                raise RuntimeError(f"无法读取垫块数量：{r}")
            initial_blocks=block_count() if vertical else 0
            if vertical and initial_blocks!=(12 if materials else 0):
                return False,f"垫块夹具异常：{initial_blocks}"
            h.cmd(f"tp {a} 2.5 201 4.5 0 0")
            time.sleep(.3)
            started=time.monotonic()
            goal="x=2.5 y=207 z=4.5" if vertical else "x=8.5 y=201 z=4.5"
            echo=h.cmd(f"angela set {a} move act {goal}")
            if "开始" not in echo or not _poll(lambda:_state(h,a,"move")=="RUNNING",1,.10):
                return False,f"未确认动作启动：{echo}"
            terminal=""
            peak=201.0
            def stop_condition():
                nonlocal terminal,peak
                if vertical and (point:=h.pos(a)) is not None:
                    peak=max(peak,point[1])
                terminal=_state(h,a,"move")
                return terminal in {"ERROR","IDLE","COOLDOWN","ABORTED"}
            _poll(stop_condition,limit,.25)
            pos=h.pos(a)
            counted_terrain=all(_block(h,3,y,4,"air" if expect_arrival else "stone") for y in (201,202))
            if expect_arrival:
                yes=pos is not None and abs(pos[0]-8.5)<.45 and abs(pos[1]-201)<.25 and abs(pos[2]-4.5)<.45
                passed=terminal in {"IDLE","COOLDOWN"} and yes and counted_terrain
            elif materials:
                # The roof is closed: either a real completed escape or a timely
                # failure is acceptable, but a silent IDLE or endless retry is not.
                at_target=pos is not None and 2<=pos[0]<3 and 4<=pos[2]<5 and pos[1]>=207.8
                passed=terminal=="ERROR" or (terminal in {"IDLE","COOLDOWN"} and at_target)
            else:
                inside=pos is not None and 2<=pos[0]<3 and 4<=pos[2]<5 and abs(pos[1]-201)<.25
                passed=terminal=="ERROR" and inside and counted_terrain
            elapsed=time.monotonic()-started
            metrics=""
            if vertical:
                left=block_count()
                stem=[y for y in range(201,209) if _block(h,2,y,4,"cobblestone")]
                roof=_block(h,2,203,4,"stone")
                openings=[f"{x},{y},{z}" for x,z in ((1,4),(3,4),(2,3),(2,5))
                          for y in (201,202) if _block(h,x,y,z,"air")]
                metrics=f"; 圆石库存={initial_blocks}→{left}; 柱内圆石Y={stem}; 采样最高Y={peak:.3f}; 原顶完整={roof}; 四侧挖空格={openings}"
            return bool(passed),f"改地形={allow}; 动作={echo}; 末态={terminal}; 坐标={pos}; 东墙符合预期={counted_terrain}; {elapsed:.2f}s（{limit}秒上限）{metrics}"
        finally:
            h.cmd(f"angela set {a} stop_all act")
            h.cmd(f"fill 1 201 3 3 {top} 5 minecraft:air")
            if is_lamp:
                h.cmd("setblock 2 200 5 minecraft:jack_o_lantern")


def _follow_loss(h, cross_dimension):
    a,b,_=ACTORS
    h.cmd(f"tp {a} 4.5 201 4.5")
    h.cmd(f"tp {b} 10.5 201 10.5")
    echo=h.cmd(f"angela set {a} follow act target={b} duration_ticks=0 min_dist=1 max_dist=2.5")
    began = _poll(lambda:_state(h,a,"follow")=="RUNNING",1.4,.08)
    if not began:
        return False, f"未观察到 follow RUNNING: {echo}, {_state(h,a,'follow')}"
    try:
        if cross_dimension:
            h.cmd(f"execute in minecraft:the_nether run tp {b} 0.5 150 0.5")
            observed="Test passed" in h.cmd(f"execute in minecraft:the_nether positioned 0 150 0 if entity @a[name={b},distance=..8]")
        else:
            h.cmd(f"angela set {b} offline")
            observed="Test failed" in h.cmd(f"execute if entity {b}") or b not in h.cmd("list")
        errored = _poll(lambda: _state(h,a,"follow")=="ERROR",14,.25)
        # move in an empty lateral strip, not through the former target's position.
        h.cmd(f"tp {a} 4.5 201 6.5")
        move = h.cmd(f"angela set {a} move act x=7.5 y=201 z=6.5")
        def arrived():
            point = h.pos(a)
            return point is not None and abs(point[0]-7.5)<.45 and abs(point[2]-6.5)<.45
        released=_poll(arrived,7,.2)
        return bool(observed and errored and released),f"观察目标离开={observed}; follow ERROR={errored}; 后续 move 到站={released}; 回显={move}"
    finally:
        h.cmd(f"angela set {b} online")
        h.cmd(f"execute in minecraft:overworld run tp {b} 10.5 201 10.5")


def _jump_two(h):
    a=ACTORS[0]
    # The old z=12 setup was inside the venue's permanent fishing pond.
    # Use a dry lane and target the first possible landing column.
    z=18
    if not all(_block(h,x,200,z,"stone") for x in (7,8,9,10)):
        return False,"干跑道地面不是完整石块，没有修改任何方块"
    peak=0.0
    try:
        h.cmd(f"fill 8 200 {z} 9 200 {z} minecraft:air")
        if not all(_block(h,x,200,z,"air") for x in (8,9)) or not _block(h,10,200,z,"stone"):
            return False,"两格空沟/石头落脚格布置失败"
        h.cmd(f"effect clear {a}")
        h.cmd(f"tp {a} 7.5 201 {z+.5}")
        time.sleep(.35)
        echo=h.cmd(f"angela set {a} jump act mode=parkour x=10.5 y=201 z={z+.5}")
        def done():
            nonlocal peak
            point=h.pos(a)
            if point is not None:
                peak=max(peak,point[1])
            return point is not None and 10<=point[0]<11 and z<=point[2]<z+1 and abs(point[1]-201)<.16 and _state(h,a,"jump") in {"IDLE","COOLDOWN"}
        landed=_poll(done,6,.05)
        ok="开始执行" in echo and landed and peak>201.2
        return bool(ok),f"z={z}; 沟 x8..9; 落脚格 x10 石头；回显={echo}; 落点={h.pos(a)}; 采样最高Y={peak:.3f}; 状态={_state(h,a,'jump')}"
    finally:
        h.cmd(f"angela set {a} stop_all act")
        h.cmd(f"fill 8 200 {z} 9 200 {z} minecraft:stone")


def _waiting_bridge(h):
    states = [h.cmd(f"angela set {a} bridge status") for a in ACTORS]
    players = h.cmd("list")
    return all("WAITING" in x and "BOT_TO_MOD" in x for x in states) and all(a in players for a in ACTORS), f"{states}; {players}"


def _no_arbitrary_command(h):
    raw=h.cmd(f"angela set {ACTORS[0]} run_command status")
    return "未注册" in raw and "run_command" in raw,raw


HANDLERS = {
    "X4": _waiting_bridge, "X6": _no_arbitrary_command,
    "C2": lambda h: _follow_loss(h, False), "C3": lambda h: _follow_loss(h, True),
    "JUMPP": _jump_two,
    "RUNCMD": _query_blocks, "RUNCMDX": lambda h: _query_blocks(h, True),
    "USEMILK": lambda h: _milk(h,"normal"), "USECUT": lambda h: _milk(h,"cut"),
    "USEEARLY": lambda h: _milk(h,"early"), "USESHOT": _shots, "CRAFTP": _craft_partial,
    "COOPAUTH": _coop_auth, "SAYID": _say_id, "ROOMARGS": _room_args,
    "COOPF":_fence, "COOPX":_repeat_coop,
}


def run(ctx):
    ac, _, registry, p, _ = load(ctx)
    chosen = select(cases(ctx), ctx.options, QUICK)
    # An attached autonomous model can overwrite the same capabilities.
    if any(connected(ctx.cmd(f"angela set {a} bridge status")) for a in ctx.actors):
        return {"status":"SKIP", "detail":"桥接在线；在隔离配置关闭 AI 连接后再跑原语，避免自发动作干扰。"}
    handlers = dict(HANDLERS)
    handlers.update({key: (lambda h, mode=mode: _closed_move(ctx,h,mode))
                     for key,mode in {"C1":"dig","C1PURE":"pure","N7":"unreachable","N7BLOCKS":"materials"}.items()})
    def legacy(case):
        def call(h):
            case.prepare(h)
            return case.action(h)
        return call
    for key, _ in chosen:
        if key not in handlers:
            handlers[key] = legacy(registry.get_case(key))
    with harness(ctx, ac, p) as h:
        return run_list(ctx, "primitives", chosen, handlers, h, p)
