"""Directed fake-player PvP pressure: fights, death counters, inventory and re-entry."""
import time
from .combat_common import fixture, health, pos, prepare_actor, report, sample, start, stat, stop, timing, verify_inventory, wait_for

CENTER_X = 192
DEFAULT_SECONDS = 7200

def run(ctx):
    requested, limit = timing(ctx, DEFAULT_SECONDS)
    started = time.monotonic()
    rounds, tps, errors = [], [], []
    a, b = ctx.actors[:2]
    actors = (a, b)
    try:
        with fixture(ctx, x=CENTER_X, actors=actors, pvp=True) as (objective, kills, _):
            deadline = time.monotonic() + requested
            while not rounds or (limit is None and time.monotonic() < deadline):
                i = len(rounds) + 1
                round_started = time.monotonic()
                attacker, defender = (a, b) if i % 2 else (b, a)
                # Four to seven blocks apart: actual attack pursuit, no teleports after the start.
                distance = 4 + (i - 1) % 4
                prepare_actor(ctx, attacker, CENTER_X - distance / 2 + 0.5, 0.5, respawn=(CENTER_X - 4, 12))
                prepare_actor(ctx, defender, CENTER_X + distance / 2 + 0.5, 0.5, respawn=(CENTER_X + 4, 12))
                counts = {actor: stat(ctx, actor, objective) for actor in actors}
                kills_before = {actor: stat(ctx, actor, kills) for actor in actors}
                if any(v is None for v in (*counts.values(), *kills_before.values())):
                    raise RuntimeError(f"无法读取死亡计数：{counts}")
                launch = time.monotonic()
                echoes = [start(ctx, attacker, "attack", f"target={defender} until_dead=true")]
                echoes.append(start(ctx, defender, "attack", f"target={attacker} until_dead=true"))
                def first_death():
                    for who in actors:
                        value = stat(ctx, who, objective)
                        if value is not None and value > counts[who]:
                            return who
                    return None
                victim = wait_for(first_death, 25)
                if not victim:
                    raise RuntimeError(f"25 秒内没有假人死亡；血量={[(x, health(ctx,x)) for x in actors]}；发令回显={echoes}")
                death_time = time.monotonic()
                for who in actors:
                    if pos(ctx, who) is not None:
                        stop(ctx, who)
                if not wait_for(lambda: (health(ctx, victim) or 0) > 0 and pos(ctx, victim) is not None, 6):
                    raise RuntimeError(f"死亡后 6 秒未重建上线：{victim}")
                killer = next(who for who in actors if who != victim)
                kills_after = stat(ctx, killer, kills)
                if kills_after != kills_before[killer] + 1:
                    raise RuntimeError(f"确认有死亡，但对手原版 PvP 击杀计数未增长：{killer} {kills_before[killer]}→{kills_after}")
                if not verify_inventory(ctx, victim):
                    raise RuntimeError(f"复活丢失背包哨兵物品：{victim}")
                row = {
                    "event": "pvp_round", "round": i, "attacker": attacker, "defender": defender,
                    "opening_distance": distance, "victim": victim, "killer": killer, "killer_count": kills_after,
                    "death_count": stat(ctx, victim, objective),
                    "death_seconds": round(death_time - launch, 3),
                    "return_observed_seconds": round(time.monotonic() - death_time, 3),
                    "inventory_retained": True,
                }
                rounds.append(row)
                ctx.emit(row)
                sample(ctx, tps)
                if limit is None:
                    time.sleep(min(max(0, 4.0 - (time.monotonic() - round_started)), max(0, deadline - time.monotonic())))
    except (RuntimeError, OSError, TimeoutError) as exc:
        errors.append(str(exc))
    result = report(started, rounds, tps, errors)
    result.update(profile="smoke" if limit else "soak", requested_seconds=None if limit else requested)
    return result
