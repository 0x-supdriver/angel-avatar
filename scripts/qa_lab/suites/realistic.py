"""A real model decides from human wording; the model never receives forced actions."""
from __future__ import annotations

import os
import time

from ._legacy import ACTORS, connected, harness, load, run_list, select

ADDED = {
    "R15": "拟真：请求建立临时聊天室，验成员视角与非房主撤销拒绝",
    "R16": "拟真：让假人看懂工作台与原料，自行合成并把产物留在背包",
}
QUICK = {"R1"}


def cases(ctx):
    _, config, registry, _, _ = load(ctx)
    return [(k, registry.get_case(k).title) for k in config.REALISTIC_KEYS] + list(ADDED.items())


def _room(h, legacy):
    a, b, c = ACTORS
    legacy._park_all(h)
    # Separate each avatar just enough to avoid collision, but stay in 32-block hearing range.
    for actor, x in zip(ACTORS,(4,8,12)):
        h.cmd(f"tp {actor} {x}.5 201 4.5")
        h.cmd(f"angela set {actor} coop act action=end")
        h.cmd(f"angela set {actor} chatroom act action=end")
    if not all("未加入" in h.cmd(f"angela set {actor} chatroom act action=status") for actor in ACTORS):
        return None, "前置环境已有聊天室；等待它结束后重跑"
    try:
        h.cmd(f"msg {a} 请你开一个30秒的临时聊天室，仅邀请真实游戏ID为 {b} 的同伴，主题为训练演练。不要建队；开好后先不要发公屏或退房。")
        limit = time.monotonic() + 120
        seen = []
        while time.monotonic() < limit:
            seen = [h.cmd(f"angela set {actor} chatroom act action=status") for actor in ACTORS]
            if any("当前聊天室" in st for st in seen):
                denied = h.cmd(f"angela set {b} chatroom act action=end")
                still = h.cmd(f"angela set {a} chatroom act action=status")
                return all(("当前聊天室" in seen[0], "当前聊天室" in seen[1],
                            "未加入" in seen[2], "只有创建者" in denied, "当前聊天室" in still)), \
                    f"三端={seen}; 非房主解散={denied}; 房主仍在={still}（RCON不公开主题/额度/事件收件人）"
            time.sleep(.35)
        return False, f"120s内未观察到建房；三端最终状态={seen}"
    finally:
        for actor in ACTORS:
            h.cmd(f"angela set {actor} chatroom act action=end")


def _model_craft(h, legacy):
    a = ACTORS[0]
    legacy._park_all(h)
    bench = "4 201 7"
    h.cmd(f"setblock {bench} minecraft:crafting_table")
    h.cmd(f"item replace entity {a} hotbar.0 with minecraft:cobblestone 3")
    h.cmd(f"item replace entity {a} hotbar.1 with minecraft:stick 2")
    try:
        if "stone_pickaxe" in h.cmd(f"data get entity {a} Inventory"):
            return False, "前置失败：合成前已有石镐"
        h.cmd(f"msg {a} 工作台在(4,201,7)，你身上有三个圆石和两根木棍。请用手上的材料做一把石镐，放自己背包里。")
        ok, elapsed, result = legacy._poll(h, 150, lambda: (
            "stone_pickaxe" in (v := h.cmd(f"data get entity {a} Inventory")), v))
        return ok, f"耗时={elapsed:.1f}s；最终背包={str(result)[:400]}"
    finally:
        h.cmd(f"setblock {bench} minecraft:air")


def run(ctx):
    ac, _, registry, p, legacy = load(ctx)
    chosen = select(cases(ctx), ctx.options, QUICK)
    if os.environ.get("AA_QA_MODEL_READY") != "1":
        return {"status":"SKIP", "detail":"未声明真实隔离 AstrBot/模型 (AA_QA_MODEL_READY=1)；不把脚本预设动作算成拟真通过。",
                "selected":[k for k,_ in chosen]}
    if not all(connected(ctx.cmd(f"angela set {a} bridge status")) for a in ctx.actors):
        return {"status":"SKIP", "detail":"三名测试假人未全部 CONNECTED；准备真实 AstrBot 后重跑。",
                "selected":[k for k,_ in chosen]}
    handlers = {"R15":lambda h:_room(h,legacy), "R16":lambda h:_model_craft(h,legacy)}
    def adapt(scene):
        def call(h):
            scene.prepare(h)
            return scene.action(h)
        return call
    for key, _ in chosen:
        if key not in handlers:
            handlers[key] = adapt(registry.get_case(key))
    with harness(ctx, ac, p) as h:
        return run_list(ctx, "realistic", chosen, handlers, h, p)
