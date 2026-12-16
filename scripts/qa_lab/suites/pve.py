"""Seeded waves of live hostile mobs with exact targets and mod-driven kills."""
import random
import time
from .combat_common import fixture, health, pos, prepare_actor, regional_cleanup, report, sample, start, stat, stop, timing, verify_inventory, wait_for

CENTER_X = 288
DEFAULT_SECONDS = 7200


def run(ctx):
    requested, limit = timing(ctx, DEFAULT_SECONDS)
    started = time.monotonic()
    rng = random.Random(ctx.options.seed)
    rounds, tps, errors = [], [], []
    actors = tuple(ctx.actors[:2])
    try:
        with fixture(ctx, x=CENTER_X, actors=actors, pvp=False) as (objective, kills, tag):
            deadline = time.monotonic() + requested
            while not rounds or (limit is None and time.monotonic() < deadline):
                i = len(rounds) + 1
                counts0 = {}
                for k, actor in enumerate(actors):
                    prepare_actor(ctx, actor, CENTER_X + 0.5, (-5, 5)[k] + 0.5, respawn=(CENTER_X + 12, (-5, 5)[k]), armored=True)
                    counts0[actor] = stat(ctx, actor, objective)
                kills0 = {actor: stat(ctx, actor, kills) for actor in actors}
                if any(v is None for v in (*counts0.values(), *kills0.values())):
                    raise RuntimeError(f"无法读取死亡计数：{counts0}")
                mob_kind = ("husk", "husk", "spider") if i % 2 else ("husk", "spider", "husk")
                entries = []
                for k, kind in enumerate(mob_kind if limit is None else mob_kind[:2]):
                    entry_tag = f"{tag}_{k}"
                    name = f"AAWave{i}Target{k}"
                    direction = -1 if k % 2 else 1
                    x = CENTER_X + direction * rng.uniform(5.0, 8.0)
                    z = (-5, 5, 0)[k] + 0.5
                    summon = f"""summon minecraft:{kind} {x:.2f} 201 {z:.1f} {{Tags:["{tag}","{entry_tag}"],PersistenceRequired:1b,Silent:1b,CustomName:'"{name}"',CanPickUpLoot:0b}}"""
                    summon_reply = ctx.cmd(summon)
                    selector = f"@e[tag={entry_tag},limit=1]"
                    if not wait_for(lambda s=selector: (health(ctx, s) or 0) > 0, 2):
                        raise RuntimeError(f"未生成存活目标 {name}：{summon_reply!r}")
                    entries.append((name, selector))
                begun = time.monotonic()
                for offset in range(0, len(entries), len(actors)):
                    current = list(zip(actors, entries[offset:offset+len(actors)]))
                    for actor, (name, _) in current:
                        start(ctx, actor, "attack", f"target={name} until_dead=true")
                    def observe():
                        # Summoned targets are persistent; nothing else kills them during the wave.
                        # Zero Health may remain visible briefly during the death animation.
                        alive = []
                        for actor, (_, selector) in current:
                            mh = health(ctx, selector)
                            alive.append(mh is not None and mh > 0)
                            p = pos(ctx, actor)
                            if p and p[1] < 195:
                                raise RuntimeError(f"假人跌出 PVE 空岛：{actor} {p}")
                        return not any(alive)
                    if not wait_for(observe, 35):
                        raise RuntimeError(f"PVE 波次 {i} 35 秒内未清：{[(n, health(ctx, s)) for _, (n, s) in current]}")
                    # Let the attack task settle before sending the next target to the same channel.
                    def settled():
                        return all(
                            "state=RUNNING" not in ctx.cmd(f"angela set {actor} attack status")
                            for actor, _ in current
                        )
                    if not wait_for(settled, 5):
                        raise RuntimeError("击杀后 attack 未退出 RUNNING")
                    time.sleep(0.55)
                kills1 = {actor: stat(ctx, actor, kills) for actor in actors}
                if any(v is None for v in kills1.values()):
                    raise RuntimeError(f"无法读取击杀计数：{kills1}")
                kills_delta = {a: kills1[a] - kills0[a] for a in actors}
                if sum(kills_delta.values()) != len(entries):
                    raise RuntimeError(f"目标已消失但击杀计数不符：{kills_delta}（预期战斗击杀 {len(entries)} 只）")
                counts1 = {actor: stat(ctx, actor, objective) for actor in actors}
                if any(v is None for v in counts1.values()):
                    raise RuntimeError(f"无法读取死亡计数：{counts1}")
                deaths = {a: counts1[a] - counts0[a] for a in actors}
                for actor, n in deaths.items():
                    if n and (not wait_for(lambda a=actor: (health(ctx, a) or 0) > 0, 6) or not verify_inventory(ctx, actor)):
                        raise RuntimeError(f"PVE 假人死亡后复活/背包校验失败：{actor}")
                row = {
                    "event": "pve_wave", "wave": i, "mobs": [n for n, _ in entries],
                    "mob_types": list(mob_kind[:len(entries)]), "verified_kills": len(entries),
                    "death_count_delta": deaths, "mob_kills_delta": kills_delta, "seconds": round(time.monotonic() - begun, 2),
                }
                rounds.append(row)
                ctx.emit(row)
                for actor in actors:
                    stop(ctx, actor)
                regional_cleanup(ctx, CENTER_X)
                sample(ctx, tps)
    except (RuntimeError, OSError, TimeoutError) as exc:
        errors.append(str(exc))
    result = report(started, rounds, tps, errors)
    result.update(profile="smoke" if limit else "soak", requested_seconds=None if limit else requested,
                  seed=ctx.options.seed, kills=sum(row["verified_kills"] for row in rounds))
    return result
