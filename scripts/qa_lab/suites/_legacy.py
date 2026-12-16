"""Bridge the upstream scene registry into the isolated RCON runner."""
from __future__ import annotations

from contextlib import contextmanager
from pathlib import Path
import importlib
import re
import sys
import time

ACTORS = ("angel_avatar_001", "angel_avatar_002", "angel_avatar_003")


def load(ctx):
    path = Path(ctx.repo).resolve() / "scripts"
    if not (path / "soak" / "config.py").is_file():
        raise RuntimeError(f"找不到上游用例：{path}/soak")
    if str(path) not in sys.path:
        sys.path.insert(0, str(path))
    ac = importlib.import_module("acceptance_chat")
    if Path(ac.__file__).resolve().parent != path:
        raise RuntimeError("当前进程已经从另一份仓库加载原有用例；请开新进程。")
    return ac, *(importlib.import_module(f"soak.{m}") for m in ("config", "extras", "primitives", "realistic"))


def connected(message):
    return bool(re.search(r"(?<![A-Z])CONNECTED(?![A-Z])", str(message or "")))


def select(all_cases, options, quick_keys):
    user = str(options.case or "").strip()
    if user:
        want = list(dict.fromkeys(k.strip().upper() for k in user.split(",") if k.strip()))
        unknown = set(want) - {k for k, _ in all_cases}
        if not want or unknown:
            raise ValueError("未知或空用例编号: " + ", ".join(sorted(unknown)))
        index = dict(all_cases)
        return [(k, index[k]) for k in want]
    if options.quick:
        return [(k, name) for k, name in all_cases if k in quick_keys]
    return all_cases


@contextmanager
def harness(ctx, ac, primitive, *, reset_floor=True):
    """No subprocesses, no old hardcoded RCON ports or docker control."""
    if tuple(ctx.actors) != ACTORS:
        raise ValueError("旧用例写死三个测试 ID；请用默认 angel_avatar_001/002/003。")
    log_path = Path(ctx.log)
    debug_path = log_path.with_name("debug.log")
    chosen = debug_path if debug_path.is_file() else log_path
    old_debug = ac.DEBUG_LOG_PATH
    ac.DEBUG_LOG_PATH = str(chosen)

    class Adapter(ac.Harness):
        def cmd(self, command):
            return ctx.cmd(command)
        def docker_log_contains(self, needles, seconds=20):
            return None  # never read any pre-existing AstrBot container

    h = Adapter("", ACTORS[0], False, True, set(), False)
    raw = ctx.cmd("angela config list")
    flags = re.findall(r"\b(enable_pvp|invulnerable|keep_inventory_on_death|health_limit|idle_dura_minu)=([a-z0-9]+)", raw or "")
    try:
        primitive.ensure_online(h)
        if not all(primitive.avatar_online(h, a) for a in ACTORS):
            raise RuntimeError("未能上线全部三个测试假人；核对测试服 models.yml")
        if reset_floor:
            primitive.restore_venue(h)
        yield h
    finally:
        try:
            try:
                for a in ACTORS:
                    h.cmd(f"angela set {a} stop_all act")
                primitive.reset_avatar(h)
                for actor, x, z in ((ACTORS[1], 40, 40), (ACTORS[2], 40, 4)):
                    h.cmd(f"tp {actor} {x}.5 201 {z}.5")
                    h.cmd(f"clear {actor}")
                    h.cmd(f"effect clear {actor}")
                    h.cmd(f"effect give {actor} minecraft:instant_health 1 10 true")
                if reset_floor:
                    primitive.restore_venue(h)
            finally:
                for key, val in flags:
                    h.cmd(f"angela config set {key} {val}")
        finally:
            ac.DEBUG_LOG_PATH = old_debug


def run_list(ctx, suite, chosen, handlers, h, primitive):
    start = time.monotonic()
    deadline = start + ctx.options.duration if ctx.options.duration else float("inf")
    records = []
    for key, title in chosen:
        t = time.monotonic()
        if t >= deadline:
            status, detail = "SKIP", "已达本组时长预算，未执行"
        else:
            try:
                primitive.ensure_online(h)
                primitive.reset_avatar(h)
                ok, detail = handlers[key](h)
                if ok is None or ok == "MANUAL":
                    status = "SKIP"
                elif isinstance(ok, str) and ok in {"FAIL", "CHECK"}:
                    status = "FAIL"
                else:
                    status = "PASS" if bool(ok) else "FAIL"
            except Exception as exc:
                status, detail = "FAIL", f"{type(exc).__name__}: {exc}"
            finally:
                for avatar in ACTORS:
                    h.cmd(f"angela set {avatar} stop_all act")
                # Scoped just to the test pad; targets never include real players.
                h.cmd("kill @e[type=!minecraft:player,x=-7,y=185,z=-7,dx=53,dy=40,dz=53]")
                if key == "B4":
                    h.cmd("fill 0 318 0 15 318 15 minecraft:air")
                    h.cmd("fill 0 318 20 15 318 24 minecraft:air")
                primitive.restore_venue(h)
        row = {"suite": suite, "case": key, "title": title, "status": status,
               "detail": str(detail), "elapsed_seconds": round(time.monotonic() - t, 2)}
        records.append(row)
        ctx.emit(row)
    counts = {k: sum(r["status"] == k for r in records) for k in ("PASS", "FAIL", "SKIP")}
    return {"status": "FAIL" if counts["FAIL"] else "PASS" if counts["PASS"] else "SKIP",
            "counts": counts, "elapsed_seconds": round(time.monotonic()-start, 2),
            "cases": records}
