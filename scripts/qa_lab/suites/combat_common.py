"""RCON adapters for the two combat suites. No third-party modules."""
from collections import deque
from contextlib import contextmanager
import re
import time
import uuid

HEALTH = re.compile(r":\s*(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)[fd]?\s*$")
POS = re.compile(r"\[(-?[\d.]+)d?,\s*(-?[\d.]+)d?,\s*(-?[\d.]+)d?\]")
REJECT = re.compile("冷却中|忙碌|未找到|未上线|拒绝|无法|失败|错误|Unknown|Incorrect|Invalid", re.I)
CONFIG_KEYS = ("enable_pvp", "invulnerable", "idle_dura_minu", "keep_inventory_on_death")


def wait_for(predicate, timeout=7.0, pause=0.18):
    deadline = time.monotonic() + timeout
    while True:
        result = predicate()
        if result:
            return result
        due = deadline - time.monotonic()
        if due <= 0:
            return None
        time.sleep(min(pause, due))


def health(ctx, who):
    out = ctx.cmd(f"data get entity {who} Health")
    m = HEALTH.search(out)
    return float(m[1]) if m else None


def pos(ctx, who):
    m = POS.search(ctx.cmd(f"data get entity {who} Pos"))
    return tuple(float(x) for x in m.groups()) if m else None


def start(ctx, actor, action, args=""):
    out = ""
    for _ in range(5):
        out = ctx.cmd(f"angela set {actor} {action} act {args}".rstrip())
        if "冷却中" in out:
            remaining = re.search(r"剩余\s*(\d+)\s*tick", out)
            time.sleep(min(3, (int(remaining[1]) / 20 + 0.18) if remaining else 0.7))
            continue
        if not out or REJECT.search(out):
            break
        return out
    # A rejected action is never evidence of damage or a kill.
    raise RuntimeError(f"{actor}/{action}: {out!r}")


def online(ctx, actor):
    if pos(ctx, actor) is None:
        ctx.cmd(f"angela set {actor} online")
    if wait_for(lambda: pos(ctx, actor), 8) is None:
        raise RuntimeError(f"假人未上线：{actor}")


def prepare_actor(ctx, actor, x, z, *, respawn, armored=False, item="minecraft:diamond_sword"):
    online(ctx, actor)
    stop(ctx, actor)
    ctx.cmd(f"gamemode survival {actor}")
    ctx.cmd(f"clear {actor}")
    ctx.cmd(f"effect clear {actor}")
    ctx.cmd(f"effect give {actor} minecraft:instant_health 1 10 true")
    ctx.cmd(f"effect give {actor} minecraft:saturation 1 10 true")
    ctx.cmd(f"spawnpoint {actor} {respawn[0]} 201 {respawn[1]}")
    ctx.cmd(f"tp {actor} {x} 201 {z}")
    ctx.cmd(f"item replace entity {actor} weapon.mainhand with {item}")
    if armored:
        for slot, piece in (("head", "helmet"), ("chest", "chestplate"), ("legs", "leggings"), ("feet", "boots")):
            ctx.cmd(f"item replace entity {actor} armor.{slot} with minecraft:iron_{piece}")
    ctx.cmd(f"item replace entity {actor} hotbar.8 with minecraft:echo_shard 3")
    h = health(ctx, actor)
    if h is None or h <= 0:
        raise RuntimeError(f"无法读取假人有效血量：{actor}")
    return h


def stop(ctx, actor):
    ctx.cmd(f"angela set {actor} stop_all act")


def stat(ctx, actor, objective):
    out = ctx.cmd(f"scoreboard players get {actor} {objective}")
    m = re.search(r"\bhas\s+(-?\d+)(?=\s|$)", out, flags=re.I)
    return int(m[1]) if m else None


def verify_inventory(ctx, actor):
    return "minecraft:echo_shard" in ctx.cmd(f"data get entity {actor} Inventory")


def regional_cleanup(ctx, x):
    # Only strips battle-generated drops and XP within our own disjoint test zone.
    for kind in ("item", "experience_orb"):
        ctx.cmd(f"kill @e[type=minecraft:{kind},x={x-18},y=199,z=-18,dx=36,dy=15,dz=36]")


@contextmanager
def fixture(ctx, *, x, actors, pvp):
    config = ctx.cmd("angela config list")
    saved = {k: re.search(rf"(?:^|[\s,]){k}=(true|false|\d+)(?=\s|,|$)", config) for k in CONFIG_KEYS}
    if not all(saved.values()):
        raise RuntimeError(f"不能保存原始模组配置，拒绝改动：{config[:350]!r}")
    originals = {a: pos(ctx, a) for a in actors}
    objective = f"acd{uuid.uuid4().hex[:8]}"
    kills = "ack" + objective[3:]
    tag = f"qa_combat_{uuid.uuid4().hex[:8]}"
    try:
        for key, val in zip(CONFIG_KEYS, (str(pvp).lower(), "false", "0", "true")):
            ctx.cmd(f"angela config set {key} {val}")
        add = ctx.cmd(f"scoreboard objectives add {objective} deathCount")
        if not add or REJECT.search(add):
            raise RuntimeError(f"死亡统计目标创建失败：{add!r}")
        criterion = "playerKillCount" if pvp else "minecraft.custom:minecraft.mob_kills"
        add = ctx.cmd(f"scoreboard objectives add {kills} {criterion}")
        if not add or REJECT.search(add):
            raise RuntimeError(f"击杀统计目标创建失败：{add!r}")
        for actor in actors:
            ctx.cmd(f"scoreboard players set {actor} {objective} 0")
            ctx.cmd(f"scoreboard players set {actor} {kills} 0")
        regional_cleanup(ctx, x)
        yield objective, kills, tag
    finally:
        ctx.cmd(f"kill @e[tag={tag}]")
        for actor in actors:
            if pos(ctx, actor) is None:
                continue
            stop(ctx, actor)
            ctx.cmd(f"clear {actor}")
            ctx.cmd(f"effect clear {actor}")
            origin = originals[actor]
            if origin:
                ctx.cmd(f"spawnpoint {actor} {int(origin[0] // 1)} {int(origin[1] // 1)} {int(origin[2] // 1)}")
                ctx.cmd(f"tp {actor} {origin[0]} {origin[1]} {origin[2]}")
            else:
                ctx.cmd(f"angela set {actor} offline")
        regional_cleanup(ctx, x)
        ctx.cmd(f"scoreboard objectives remove {kills}")
        ctx.cmd(f"scoreboard objectives remove {objective}")
        for key, match in saved.items():
            ctx.cmd(f"angela config set {key} {match[1]}")


def sample(ctx, scan):
    out = ctx.cmd("neoforge tps")
    # Current NeoForge reports "Overall: ... Mean TPS: 20.000"; tolerate the old order.
    m = re.search(r"Mean TPS:\s*([\d.]+)", out, flags=re.I)
    if m is None:
        m = re.search(r"([\d.]+)\s*TPS\b", out, flags=re.I)
    val = float(m[1]) if m else None
    if val is not None:
        scan.append(val)
    ctx.emit({"event": "combat_tps", "tps": val, "reply": out[:200] if val is None else None})
    if len(scan) >= 3 and all(x < 17 for x in scan[-3:]):
        raise RuntimeError("连续三次 TPS < 17")
    return val


def report(started, results, tps, errors):
    return {
        "status": "FAIL" if errors or not results else "PASS",
        "elapsed_seconds": round(time.monotonic() - started, 2),
        "rounds_completed": len(results),
        "tps_samples": len(tps),
        "tps_min": min(tps, default=None),
        "tps_mean": round(sum(tps) / len(tps), 2) if tps else None,
        "errors": errors,
        "rounds_tail": list(deque(results, maxlen=8)),
    }


def timing(ctx, default_seconds):
    requested = ctx.options.duration if ctx.options.duration is not None else default_seconds
    if requested <= 0:
        raise ValueError("duration 必须大于 0 秒")
    return requested, 1 if ctx.options.quick else None
