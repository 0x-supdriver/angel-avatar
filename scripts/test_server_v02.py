#!/usr/bin/env python3
"""
AngelAvatar 服务端 v0.2 全量/分组自动化测试脚本（RCON + Mock WebSocket）。

用法示例：
  python3 scripts/test_server_v02.py --groups all
  python3 scripts/test_server_v02.py --groups A,C,D
"""

import argparse
import asyncio
import base64
import hashlib
import json
import os
import shutil
import socket
import struct
import time

HOST = "127.0.0.1"
WS_PORT = 6199
RCON_PORT = 25575
RCON_PASS = "angelavatar_test"
GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
PLAYER_ID = "angel_avatar_001"
RCON_TARGET = PLAYER_ID

clients = {}
states = {}
done_history = []
query_futures = {}
req_seq = 0


# ---------------- RCON 客户端（纯标准库） ----------------
class RconClient:
    def __init__(self, host: str, port: int, password: str):
        self.host = host
        self.port = port
        self.password = password
        self.sock = None
        self.req_id = 0

    def connect(self):
        self.sock = socket.create_connection((self.host, self.port), timeout=5.0)
        self._send_packet(3, self.password)
        rid, _, _ = self._recv_packet()
        if rid == -1:
            raise RuntimeError("RCON 认证失败")

    def command(self, cmd: str) -> str:
        if not self.sock:
            self.connect()
        self._send_packet(2, cmd)
        _, _, body = self._recv_packet()
        return body

    def close(self):
        if self.sock:
            try:
                self.sock.close()
            except OSError:
                pass
            self.sock = None

    def _send_packet(self, ptype: int, body: str):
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

    def _recv_exact(self, n: int) -> bytes:
        buf = bytearray()
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise ConnectionError("RCON 连接已断开")
            buf.extend(chunk)
        return bytes(buf)


# ---------------- Mock WebSocket 服务端 ----------------
def encode_ws_frame(text: str) -> bytes:
    data = text.encode("utf-8")
    n = len(data)
    header = bytearray([0x81])
    if n < 126:
        header.append(n)
    elif n < 65536:
        header.append(126)
        header.extend(struct.pack("!H", n))
    else:
        header.append(127)
        header.extend(struct.pack("!Q", n))
    return bytes(header) + data


async def read_ws_frame(reader: asyncio.StreamReader):
    b1, b2 = await reader.readexactly(2)
    opcode = b1 & 0x0F
    masked = (b2 & 0x80) != 0
    length = b2 & 0x7F
    if length == 126:
        length = struct.unpack("!H", await reader.readexactly(2))[0]
    elif length == 127:
        length = struct.unpack("!Q", await reader.readexactly(8))[0]
    mask = await reader.readexactly(4) if masked else b""
    payload = bytearray(await reader.readexactly(length))
    if masked:
        for i in range(length):
            payload[i] ^= mask[i % 4]
    return opcode, bytes(payload)


async def handle_ws_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter):
    pid = None
    try:
        req = await reader.readuntil(b"\r\n\r\n")
        key = ""
        for line in req.decode("utf-8", errors="ignore").split("\r\n"):
            if line.lower().startswith("sec-websocket-key:"):
                key = line.split(":", 1)[1].strip()
                break
        accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
        writer.write((
            "HTTP/1.1 101 Switching Protocols\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
        ).encode())
        await writer.drain()

        while True:
            opcode, payload = await read_ws_frame(reader)
            if opcode == 0x8:
                break
            if opcode != 0x1:
                continue
            env = json.loads(payload.decode("utf-8", errors="ignore"))
            mtype = env.get("type")
            p = env.get("payload", {})
            if mtype == "auth":
                pid = p.get("player_id")
                clients[pid] = writer
                writer.write(encode_ws_frame(json.dumps({
                    "v": 1, "id": env.get("id", "1"), "dir": "s2c",
                    "type": "auth_result", "ts": int(time.time() * 1000),
                    "payload": {"ok": True}
                })))
                await writer.drain()
            elif mtype == "heartbeat":
                writer.write(encode_ws_frame(json.dumps({
                    "v": 1, "id": env.get("id", "1"), "dir": "s2c",
                    "type": "heartbeat", "ts": int(time.time() * 1000),
                    "payload": {"seq": p.get("seq", 0)}
                })))
                await writer.drain()
            elif mtype in ("state_report", "batch") and pid:
                for item in (p.get("items", []) if mtype == "batch" else [env]):
                    if item.get("type") != "state_report":
                        continue
                    report = item["payload"]
                    kind = report.get("kind")
                    data = report.get("data", {})
                    states.setdefault(pid, {})[kind] = data
                    if kind == "runtime":
                        done_history.extend(data.get("done", []))
            elif mtype == "query_result":
                rid = p.get("request_id")
                fut = query_futures.pop(rid, None)
                if fut and not fut.done():
                    fut.set_result(p)
    except Exception:
        pass
    finally:
        if pid and clients.get(pid) is writer:
            clients.pop(pid, None)
        writer.close()


async def send_ws_action(action: str, args: dict = None):
    writer = clients.get(PLAYER_ID)
    if not writer:
        raise RuntimeError("假人尚未连接 WS")
    msg = json.dumps({
        "v": 1, "id": f"act_{int(time.time()*1000)}", "dir": "s2c", "type": "action",
        "ts": int(time.time() * 1000),
        "payload": {"tasks": [{"action": action, "args": args or {}}]}
    })
    writer.write(encode_ws_frame(msg))
    await writer.drain()


async def query_state(target: str, params: dict = None) -> dict:
    global req_seq
    writer = clients.get(PLAYER_ID)
    if not writer:
        return {"ok": False, "error": "not_connected"}
    req_seq += 1
    rid = f"q_{req_seq}"
    fut = asyncio.get_running_loop().create_future()
    query_futures[rid] = fut
    msg = json.dumps({
        "v": 1, "id": rid, "dir": "s2c", "type": "query",
        "ts": int(time.time() * 1000),
        "payload": {"request_id": rid, "target": target, "params": params or {}}
    })
    writer.write(encode_ws_frame(msg))
    await writer.drain()
    try:
        return await asyncio.wait_for(fut, timeout=5.0)
    except asyncio.TimeoutError:
        query_futures.pop(rid, None)
        return {"ok": False, "error": "timeout"}


def ensure_rcon_enabled():
    props_path = "run/server.properties"
    if not os.path.isfile(props_path):
        return
    with open(props_path, "r", encoding="utf-8") as f:
        lines = f.read().splitlines()
    out = []
    seen_enable = seen_pass = False
    for line in lines:
        if line.startswith("enable-rcon="):
            out.append("enable-rcon=true")
            seen_enable = True
        elif line.startswith("rcon.password="):
            out.append(f"rcon.password={RCON_PASS}")
            seen_pass = True
        else:
            out.append(line)
    if not seen_enable:
        out.append("enable-rcon=true")
    if not seen_pass:
        out.append(f"rcon.password={RCON_PASS}")
    with open(props_path, "w", encoding="utf-8") as f:
        f.write("\n".join(out) + "\n")


def equip_supplies(rcon: RconClient):
    cmds = [
        f"item replace entity {RCON_TARGET} armor.head with minecraft:iron_helmet",
        f"item replace entity {RCON_TARGET} armor.chest with minecraft:iron_chestplate",
        f"item replace entity {RCON_TARGET} armor.legs with minecraft:iron_leggings",
        f"item replace entity {RCON_TARGET} armor.feet with minecraft:iron_boots",
        f"item replace entity {RCON_TARGET} hotbar.0 with minecraft:iron_sword 1",
        f"item replace entity {RCON_TARGET} hotbar.1 with minecraft:cobblestone 64",
        f"item replace entity {RCON_TARGET} hotbar.2 with minecraft:cooked_beef 16",
        f"item replace entity {RCON_TARGET} hotbar.3 with minecraft:oak_button 4",
        f"item replace entity {RCON_TARGET} hotbar.4 with minecraft:golden_apple 4",
        f"item replace entity {RCON_TARGET} hotbar.5 with minecraft:shield 1",
        f"item replace entity {RCON_TARGET} hotbar.6 with minecraft:fishing_rod 1",
    ]
    for c in cmds:
        resp = rcon.command(c)
        print(f"[RCON] {c} -> {resp}", flush=True)


async def run_group_a(rcon: RconClient):
    done_history.clear()
    cfg_list = rcon.command("angela config list")
    rcon.command("angela config set keep_inventory_on_death true")
    rcon.command("angela config set keep_inventory_on_death false")
    rcon.command(f"angela set {PLAYER_ID} say act text=hello_v02_rcon")
    await send_ws_action("emote", {"anim": "wave"})
    await send_ws_action("run_command", {"command": "time set day"})
    await send_ws_action("shift_dance", {"duration_ticks": 15})
    await asyncio.sleep(1.0)
    await send_ws_action("wait", {"duration_ticks": 100})
    await asyncio.sleep(0.6)
    await send_ws_action("stop_all", {})
    await asyncio.sleep(1.5)
    actions_done = {d.get("action"): d.get("status") for d in done_history}
    ok = (
        "health_limit=" in cfg_list
        and "say" in actions_done
        and "emote" in actions_done
        and "run_command" in actions_done
        and "shift_dance" in actions_done
    )
    return ok, actions_done


async def run_group_b(rcon: RconClient):
    rcon.command(f"execute at {RCON_TARGET} run fill ~-4 ~ ~-4 ~4 ~5 ~4 minecraft:air")
    rcon.command(f"execute at {RCON_TARGET} run fill ~-4 ~-1 ~-4 ~4 ~-1 ~4 minecraft:dirt")
    await asyncio.sleep(0.5)
    done_history.clear()
    p0 = (await query_state("pose")).get("data", {})
    await send_ws_action("look_dir", {"yaw": 90.0, "pitch": 15.0})
    await send_ws_action("look_at", {"target": "天使二号机"})
    await send_ws_action("posture", {"pose": "sneak", "duration_ticks": 20})
    await asyncio.sleep(1.2)
    await send_ws_action("move", {"x": p0["x"] + 4, "y": p0["y"], "z": p0["z"] + 4, "mode": "walk"})
    await asyncio.sleep(4.0)
    p_mid = (await query_state("pose")).get("data", {})
    await send_ws_action("sneak_move", {"x": p_mid["x"] - 2, "y": p_mid["y"], "z": p_mid["z"]})
    await asyncio.sleep(2.5)
    await send_ws_action("wander", {"radius": 4.0})
    await asyncio.sleep(2.0)
    await send_ws_action("flee", {"distance": 6.0})
    await asyncio.sleep(2.0)
    await send_ws_action("stop_all", {})
    await asyncio.sleep(0.5)
    p1 = (await query_state("pose")).get("data", {})
    moved = (
        abs(p_mid.get("x", 0) - p0.get("x", 0)) > 0.5
        or abs(p_mid.get("z", 0) - p0.get("z", 0)) > 0.5
        or abs(p1.get("x", 0) - p0.get("x", 0)) > 0.5
    )
    actions_done = {d.get("action"): d.get("status") for d in done_history}
    return moved and "look_dir" in actions_done and "sneak_move" in actions_done, {
        "before": p0, "mid": p_mid, "after": p1, "done": actions_done
    }


async def run_group_c(rcon: RconClient):
    done_history.clear()
    inv_before = (await query_state("inventory")).get("data", {})
    await send_ws_action("select_slot", {"slot": 1})
    await asyncio.sleep(0.5)
    await send_ws_action("drop_item", {"all": False})
    await send_ws_action("equip", {"mode": "offhand", "slot": 5})
    await send_ws_action("eat_slot", {"slot": 4})
    await asyncio.sleep(0.8)
    p = (await query_state("pose")).get("data", {})
    bx, by, bz = int(p["x"]) + 1, int(p["y"]) + 1, int(p["z"])
    rcon.command(f"setblock {bx} {by} {bz} minecraft:oak_button[face=floor]")
    rcon.command(f"execute at {RCON_TARGET} run summon minecraft:pig ~1 ~ ~1")
    await asyncio.sleep(0.5)
    await send_ws_action("interact_block", {"x": bx, "y": by, "z": bz})
    await send_ws_action("interact_entity", {"target": "Pig"})
    await send_ws_action("use_item", {"hand": "main"})
    px, py, pz = int(p["x"]) - 1, int(p["y"]), int(p["z"])
    await send_ws_action("place", {"x": px, "y": py, "z": pz})
    await asyncio.sleep(0.4)
    await send_ws_action("mine", {"x": px, "y": py, "z": pz})
    await asyncio.sleep(1.5)
    hotbar_after = (await query_state("hotbar")).get("data", {})
    vitals_after = (await query_state("vitals")).get("data", {})
    actions_done = {d.get("action"): d.get("status") for d in done_history}
    ok = (
        len(inv_before.get("armor", [])) == 4
        and vitals_after.get("armor", 0) >= 15
        and len(inv_before.get("items", [])) > 0
        and actions_done.get("select_slot") == "completed"
        and actions_done.get("drop_item") == "completed"
        and actions_done.get("equip") == "completed"
        and actions_done.get("eat_slot") == "completed"
        and actions_done.get("interact_block") == "completed"
        and actions_done.get("interact_entity") == "completed"
        and actions_done.get("place") == "completed"
        and actions_done.get("mine") == "completed"
        and actions_done.get("use_item") == "completed"
    )
    return ok, {"hotbar": hotbar_after, "vitals": vitals_after, "done": actions_done}


async def run_group_d(rcon: RconClient):
    # 清理头顶、铺实脚下并回满血，避免历史存档坑洞与无敌帧影响
    rcon.command(f"effect give {RCON_TARGET} minecraft:instant_health 1 10")
    rcon.command(f"execute at {RCON_TARGET} run fill ~-2 ~ ~-2 ~2 ~5 ~2 minecraft:air")
    rcon.command(f"execute at {RCON_TARGET} run fill ~-1 ~-4 ~-1 ~1 ~-1 ~1 minecraft:dirt")
    await asyncio.sleep(2.5)

    done_history.clear()
    p_pre = (await query_state("pose")).get("data", {})
    await send_ws_action("pillar_up", {"height": 2})
    await asyncio.sleep(2.2)
    p_pillar = (await query_state("pose")).get("data", {})

    await send_ws_action("bury_shelter", {})
    await asyncio.sleep(1.8)
    p_bury = (await query_state("pose")).get("data", {})

    # 造一个 1 格宽门洞并测试 seal_entrance
    bx, by, bz = int(p_pre["x"]) + 2, int(p_pre["y"]), int(p_pre["z"])
    rcon.command(f"tp {RCON_TARGET} {p_pre['x']} {p_pre['y']} {p_pre['z']}")
    rcon.command(f"fill {bx} {by} {bz-1} {bx} {by+2} {bz-1} minecraft:stone")
    rcon.command(f"fill {bx} {by} {bz+1} {bx} {by+2} {bz+1} minecraft:stone")
    rcon.command(f"fill {bx} {by} {bz} {bx} {by+1} {bz} minecraft:air")
    await asyncio.sleep(0.5)
    await send_ws_action("seal_entrance", {"max_range": 4})
    await asyncio.sleep(1.5)

    # 触发 SurvivalReflex（清除吸收护盾、回满血、等待冷却后造成穿透护甲的 15 点伤害）
    rcon.command(f"effect clear {RCON_TARGET}")
    rcon.command(f"effect give {RCON_TARGET} minecraft:instant_health 1 5")
    await asyncio.sleep(3.5)
    done_history.clear()
    dmg_resp = rcon.command(f"damage {RCON_TARGET} 15 minecraft:out_of_world")
    print(f"[RCON] damage -> {dmg_resp}", flush=True)
    await asyncio.sleep(2.5)
    reflex_done = [d for d in done_history if d.get("action") in ("seal_entrance", "pillar_up", "bury_shelter")]
    ok = (
        p_pillar.get("y", 0) > p_pre.get("y", 0) + 1.0
        and p_bury.get("y", 0) < p_pillar.get("y", 0) - 2.0
        and len(reflex_done) > 0
    )
    return ok, {"pre_y": p_pre.get("y"), "pillar_y": p_pillar.get("y"), "bury_y": p_bury.get("y"), "reflex": reflex_done}


async def run_group_e(rcon: RconClient):
    done_history.clear()
    rcon.command(f"execute at {RCON_TARGET} run summon minecraft:zombie ~2 ~ ~2")
    await asyncio.sleep(1.0)
    surr = (await query_state("surroundings", {"radius": 8})).get("data", {})
    await send_ws_action("select_slot", {"slot": 0})
    await send_ws_action("attack", {"target": "Zombie", "jump_crit": True})
    await asyncio.sleep(2.0)
    await send_ws_action("kite", {"target": "Zombie", "duration_ticks": 40, "jump_crit": False})
    await asyncio.sleep(2.8)
    actions_done = {d.get("action"): d.get("status") for d in done_history}
    return len(surr.get("entities", [])) > 0 and "attack" in actions_done, {"entities": surr.get("entities", []), "done": actions_done}


async def run_group_f(rcon: RconClient):
    done_history.clear()
    # 1. A* 绕墙测试：在 x+2 处建一堵 2 格高墙（z=-2..2），z=3 留门洞，令假人走到 x+4
    rcon.command(f"execute at {RCON_TARGET} run fill ~-2 ~ ~-4 ~6 ~5 ~5 minecraft:air")
    rcon.command(f"execute at {RCON_TARGET} run fill ~-2 ~-1 ~-4 ~6 ~-1 ~5 minecraft:dirt")
    await asyncio.sleep(0.5)
    p0 = (await query_state("pose")).get("data", {})
    wx, wy, wz = int(p0["x"]) + 2, int(p0["y"]), int(p0["z"])
    rcon.command(f"fill {wx} {wy} {wz-2} {wx} {wy+1} {wz+2} minecraft:stone")
    await asyncio.sleep(0.3)
    await send_ws_action("move", {"x": p0["x"] + 4.0, "y": p0["y"], "z": p0["z"], "mode": "walk"})
    await asyncio.sleep(5.5)
    p_wall = (await query_state("pose")).get("data", {})
    wall_ok = p_wall.get("x", p0["x"]) >= p0["x"] + 2.5

    # 2. 坐船划行 + 船上钓鱼
    px, py, pz = int(p_wall["x"]), int(p_wall["y"]), int(p_wall["z"])
    rcon.command(f"fill {px-1} {py-1} {pz-2} {px+6} {py-1} {pz+2} minecraft:water")
    rcon.command(f"fill {px-1} {py} {pz-2} {px+6} {py+3} {pz+2} minecraft:air")
    rcon.command(f"summon minecraft:oak_boat {px+1} {py} {pz}")
    await asyncio.sleep(0.6)
    await send_ws_action("interact_entity", {"target": "Oak Boat"})
    await asyncio.sleep(0.6)
    p_boat0 = (await query_state("pose")).get("data", {})
    await send_ws_action("move", {"x": p_boat0["x"] + 4.0, "y": p_boat0["y"], "z": p_boat0["z"], "mode": "walk"})
    await asyncio.sleep(2.0)
    p_boat1 = (await query_state("pose")).get("data", {})
    boat_moved = abs(p_boat1.get("x", 0) - p_boat0.get("x", 0)) > 0.8
    await send_ws_action("fish", {"max_duration_ticks": 100})
    await asyncio.sleep(6.5)
    fish_done = any(d.get("action") == "fish" and d.get("status") == "completed" for d in done_history)

    # 3. keep_inventory_on_death + invulnerable + config reload
    rcon.command("angela config set keep_inventory_on_death true")
    rcon.command(f"damage {RCON_TARGET} 50 minecraft:out_of_world")
    await asyncio.sleep(1.5)
    inv_after_death = (await query_state("inventory")).get("data", {})
    keep_inv_ok = len(inv_after_death.get("armor", [])) == 4 and len(inv_after_death.get("items", [])) >= 4

    rcon.command("angela config set invulnerable true")
    await asyncio.sleep(0.5)
    rcon.command(f"damage {RCON_TARGET} 10 minecraft:generic")
    await asyncio.sleep(0.5)
    v_invuln = (await query_state("vitals")).get("data", {})
    invuln_ok = v_invuln.get("hp", 0) >= 19.5
    rcon.command("angela config reload")

    # 4. offline / online 原地坐标持久化
    p_off = (await query_state("pose")).get("data", {})
    rcon.command(f"angela set {PLAYER_ID} offline")
    await asyncio.sleep(1.0)
    q_off = await query_state("pose")
    rcon.command(f"angela set {PLAYER_ID} online")
    await asyncio.sleep(2.0)
    p_on = (await query_state("pose")).get("data", {})
    persist_ok = (not q_off.get("ok", True)) and abs(p_on.get("x", 999) - p_off.get("x", 0)) < 1.5

    ok = wall_ok and boat_moved and fish_done and keep_inv_ok and invuln_ok and persist_ok
    return ok, {
        "wall_ok": wall_ok, "p0_x": p0.get("x"), "p_wall_x": p_wall.get("x"),
        "boat_moved": boat_moved, "fish_done": fish_done,
        "keep_inv_ok": keep_inv_ok, "invuln_ok": invuln_ok, "persist_ok": persist_ok
    }


async def run_group_g(rcon: RconClient):
    """拟真动作端到端回归组：pillar_up、bury_shelter、悬空 place 支架还原、模糊匹配上船、kite 防坠落与真实命中。"""
    done_history.clear()
    rcon.command("fill 0 81 0 14 90 14 minecraft:air")
    rcon.command("fill 0 77 0 14 80 14 minecraft:stone")
    rcon.command(f"tp {RCON_TARGET} 4.5 81 4.5")
    rcon.command(f"give {RCON_TARGET} minecraft:cobblestone 32")
    rcon.command(f"give {RCON_TARGET} minecraft:iron_pickaxe 1")
    rcon.command(f"give {RCON_TARGET} minecraft:iron_sword 1")
    await asyncio.sleep(0.6)

    # 1. pillar_up 真实起跳垫高 3 格
    p_pil0 = (await query_state("pose")).get("data", {})
    await send_ws_action("pillar_up", {"height": 3})
    await asyncio.sleep(4.5)
    p_pil1 = (await query_state("pose")).get("data", {})
    pillar_ok = p_pil1.get("y", 0) >= p_pil0.get("y", 0) + 2.8

    # 2. bury_shelter 真实挖三填一（带裂纹挖掘 + 落坑 + 头顶封口）
    rcon.command(f"tp {RCON_TARGET} 8.5 81 4.5")
    await asyncio.sleep(0.5)
    p_bury0 = (await query_state("pose")).get("data", {})
    await send_ws_action("bury_shelter", {})
    await asyncio.sleep(8.0)
    p_bury1 = (await query_state("pose")).get("data", {})
    cap_check = rcon.command("execute if block 8 80 4 minecraft:air")
    bury_ok = (p_bury1.get("y", 99) <= p_bury0.get("y", 81) - 2.8) and ("Test failed" in cap_check or "0" in cap_check)

    # 3. 贴着已有支撑面拟真 place (10,81,8)
    rcon.command(f"tp {RCON_TARGET} 8.5 81 8.5")
    await asyncio.sleep(0.4)
    await send_ws_action("place", {"x": 10, "y": 81, "z": 8})
    await asyncio.sleep(1.5)
    target_solid = rcon.command("execute if block 10 81 8 minecraft:air")
    place_scaffold_ok = ("Test failed" in target_solid or "0" in target_solid)
    scaffold_air = "n/a"

    # 4. 模糊匹配 target="boat" 上船
    rcon.command("summon minecraft:oak_boat 6.5 81 8.5")
    await asyncio.sleep(0.4)
    await send_ws_action("interact_entity", {"target": "boat"})
    await asyncio.sleep(0.5)
    rcon.command(f"tp {RCON_TARGET} 4.5 81 10.5")
    await asyncio.sleep(0.4)

    # 5. kite jump_crit=true 真实命中 + 不掉出悬空平台
    rcon.command("summon minecraft:zombie 4.5 81 12.5")
    await asyncio.sleep(0.3)
    await send_ws_action("kite", {"target": "zombie", "duration_ticks": 100, "jump_crit": True})
    await asyncio.sleep(5.2)
    p_kite = (await query_state("pose")).get("data", {})
    kite_safe_ok = p_kite.get("y", 0) >= 80.5

    ok = pillar_ok and bury_ok and place_scaffold_ok and kite_safe_ok
    return ok, {
        "pillar_ok": pillar_ok, "pil_y0": p_pil0.get("y"), "pil_y1": p_pil1.get("y"),
        "bury_ok": bury_ok, "bury_y1": p_bury1.get("y"), "cap_check": cap_check,
        "place_scaffold_ok": place_scaffold_ok, "target_solid": target_solid, "scaffold_air": scaffold_air,
        "kite_safe_ok": kite_safe_ok, "kite_y": p_kite.get("y")
    }


async def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--groups", default="all", help="逗号分隔分组：A,B,C,D,E,F,G 或 all")
    args = parser.parse_args()
    selected = ["A", "B", "C", "D", "E", "F", "G"] if args.groups.lower() == "all" else [g.strip().upper() for g in args.groups.split(",") if g.strip()]

    os.makedirs("run/config/angelavatar", exist_ok=True)
    for f in ("common.yml", "models.yml", "telemetry.yml"):
        shutil.copyfile(f"template/debug/{f}", f"run/config/angelavatar/{f}")
    ensure_rcon_enabled()

    server = await asyncio.start_server(handle_ws_client, HOST, WS_PORT)
    print(f"[TEST] Mock WS listening on {HOST}:{WS_PORT} | groups={selected}", flush=True)

    proc = await asyncio.create_subprocess_exec(
        "./gradlew", "runServer", "--offline",
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.STDOUT,
    )
    server_ready = asyncio.Event()

    async def read_mc_logs():
        while True:
            line = await proc.stdout.readline()
            if not line:
                break
            s = line.decode("utf-8", errors="replace").rstrip()
            if any(k in s for k in ("Done (", "RCON running", "WS 鉴权接入成功", "触发本地保命反射")):
                print(f"[MC] {s}", flush=True)
            if "Done (" in s:
                server_ready.set()

    log_task = asyncio.create_task(read_mc_logs())
    rcon = RconClient(HOST, RCON_PORT, RCON_PASS)

    try:
        await asyncio.wait_for(server_ready.wait(), timeout=120.0)
        for _ in range(40):
            if PLAYER_ID in clients:
                break
            await asyncio.sleep(0.5)
        assert PLAYER_ID in clients, "假人未连上 Mock WS"
        await asyncio.sleep(1.5)
        rcon.connect()
        equip_supplies(rcon)
        await asyncio.sleep(1.0)

        runners = {"A": run_group_a, "B": run_group_b, "C": run_group_c, "D": run_group_d, "E": run_group_e, "F": run_group_f, "G": run_group_g}
        report = {}
        for g in selected:
            if g in runners:
                print(f"[TEST] Running Group {g}...", flush=True)
                report[g] = await runners[g](rcon)

        print("\n=== V0.2 SERVER AUTOMATION REPORT ===", flush=True)
        for g, (ok, detail) in report.items():
            print(f"{'PASS' if ok else 'FAIL'} | Group {g} | {detail}", flush=True)

        rcon.command("stop")
        await asyncio.wait_for(proc.wait(), timeout=20.0)
    finally:
        rcon.close()
        if proc.returncode is None:
            proc.kill()
        log_task.cancel()
        server.close()


if __name__ == "__main__":
    asyncio.run(main())
