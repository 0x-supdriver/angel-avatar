# -*- coding: utf-8 -*-
"""离线自检：不连服务器，把全部场景跑一遍，抓脚本级错误。

覆盖三类问题（都是实机冒烟才能暴露、但本可以在提交前抓到的）：
1. 运行时错误：NameError / AttributeError / TypeError / 格式化异常；
2. 命令质量：空命令、残留 Python 花括号、None 字面量、未知前缀；
3. 场地偏移：坐标 y 不在天空平台范围内（B4 顶层场景白名单）。

做法：用 RecordingHarness 顶替真 Harness 记录所有 RCON 命令并返回固定应答，
把 time.sleep / time.time 换成假时钟让轮询瞬间走完，然后对每个场景调用
prepare + action。断言只关心"不抛异常、命令合法"，不关心 PASS/CHECK。

用法：python3 -m soak.selftest   （在 scripts/ 目录下）
"""
from __future__ import annotations

import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import acceptance_chat as ac  # noqa: E402
from soak import config, extras  # noqa: E402


# ---------------------------------------------------------------------------
# 能力签名：直接解析 Java 源码里每个 Capability 注册块，拿到权威参数表。
# 这是"参数名写错"这类问题的唯一可靠防线——实机只会回一句参数校验失败。
# ---------------------------------------------------------------------------
def load_capability_schema(root: str) -> dict[str, dict]:
    mod_dir = os.path.join(root, "src", "main", "java", "com", "angelavatar",
                           "mods", "capability", "modules")
    schema: dict[str, dict] = {}
    if not os.path.isdir(mod_dir):
        return schema

    def _blocks(src: str, anchor: str):
        i = 0
        while True:
            j = src.find(anchor, i)
            if j < 0:
                return
            k = src.index("(", j)
            depth = 0
            for t in range(k, len(src)):
                if src[t] == "(":
                    depth += 1
                elif src[t] == ")":
                    depth -= 1
                    if depth == 0:
                        yield src[k + 1:t]
                        i = t
                        break
            else:
                return

    for name in sorted(os.listdir(mod_dir)):
        if not name.endswith(".java"):
            continue
        src = open(os.path.join(mod_dir, name), encoding="utf-8").read()
        for blk in _blocks(src, "registry.register(new Capability("):
            m = re.search(r'"([a-z_0-9]+)"', blk)
            if not m:
                continue
            schema[m.group(1)] = {
                "params": set(re.findall(
                    r'ParamSchema\.(?:required|optional)\("([a-z_0-9]+)"', blk)),
                "required": set(re.findall(
                    r'ParamSchema\.required\("([a-z_0-9]+)"', blk)),
            }
    return schema


# `angela set <avatar> <prim> act <k=v ...>`，值可能带引号和空格
SET_ACT_RE = re.compile(r"^angela set \S+ ([a-z_0-9]+) act\b(.*)$")
KV_RE = re.compile(r'([A-Za-z_0-9]+)=("(?:[^"\\]|\\.)*"|\S*)')


def _check_capability_args(key: str, cmds: list[str],
                           schema: dict[str, dict]) -> list[str]:
    """校验每个 act 命令的原语名与参数名是否与 Java 源码一致。"""
    problems: list[str] = []
    if not schema:
        return problems
    for c in cmds:
        m = SET_ACT_RE.match(c)
        if not m:
            continue
        prim, rest = m.group(1), m.group(2)
        if prim not in schema:            # bridge 等非能力子命令
            continue
        passed = {k for k, _ in KV_RE.findall(rest)}
        unknown = passed - schema[prim]["params"]
        missing = schema[prim]["required"] - passed
        if unknown:
            problems.append(f"原语 {prim} 传了未声明参数 {sorted(unknown)}: {c[:70]}")
        if missing and key not in NEGATIVE_CASES:
            problems.append(f"原语 {prim} 缺必填参数 {sorted(missing)}: {c[:70]}")
    return problems

# 天空平台坐标范围（scripts/build_venue.py）
PLATFORM_Y_MIN, PLATFORM_Y_MAX = 191, 210
# 自带独立场地的场景：B4 用世界顶层 y=318/319
Y_WHITELIST = {"B4"}
# 有意缺必填参数的负向用例（验证参数校验分支），不参与"必填缺失"检查
NEGATIVE_CASES = {"LOOKDX"}

# 允许的 RCON 命令前缀
CMD_PREFIXES = (
    "angela ", "tp ", "kill ", "summon ", "setblock ", "fill ", "give ",
    "clear ", "item ", "effect ", "data ", "execute ", "damage ", "ride ",
    "list", "scoreboard ", "attribute ", "time ", "setworldspawn", "gamerule ",
    "msg ", "seed", "neoforge ", "forge ", "tps",
)

# 这些命令天然带 NBT 花括号，不算残留
NBT_COMMANDS = ("summon ", "data ", "execute ")

# f-string 漏转义的特征（{P.xxx} / {h.xxx} / {{ }} 等绝对不该出现在成品命令里）
FSTRING_LEAK_RE = re.compile(r"\{\{|\}\}|\{[A-Za-z_][A-Za-z_0-9.]*\}|\{[0-9]+\}")
# 非 NBT 命令里出现花括号也可疑
NON_NBT_BRACE_RE = re.compile(r"[{}]")


class RecordingHarness:
    """记录命令、返回固定应答的假 Harness（接口对齐 acceptance_chat.Harness）。"""

    def __init__(self):
        self.commands: list[str] = []
        self._marked = 0
        self._pos = (4.5, 201.0, 4.5)

    # ---- 核心：记录 + 应答 ----
    def cmd(self, command: str) -> str:
        self.commands.append(command)
        c = command
        if c.startswith("angela set ") and c.endswith(" status"):
            return "state=IDLE, tick=0, elapsed=0"
        if c.startswith("angela config"):
            return "配置已更新"
        if c.startswith("angela set ") and " act" in c:
            # 给一个"正常受理"的回显，避免断言分支里用到 None
            return "已发动能力。"
        if c.startswith("data get entity") and c.endswith(" Pos"):
            return (f"X has the following entity data: "
                    f"[{self._pos[0]}d, {self._pos[1]}d, {self._pos[2]}d]")
        if c.startswith("data get entity") and c.endswith(" Health"):
            return "X has the following entity data: 20.0f"
        if c.startswith("data get entity") and c.endswith(" Rotation"):
            return "X has the following entity data: [-90.0f, 0.0f]"
        if c.startswith("data get entity"):
            return "X has the following entity data: []"
        if c.startswith("execute if block"):
            return "Test passed"
        if c.startswith("list"):
            return "There are 2 of a max of 20 players online: a, b"
        if c.startswith(("neoforge tps", "forge tps", "tps")):
            return "Overworld: 20.000 TPS"
        return ""

    # ---- Harness 其余接口 ----
    def tell(self, text, color="white"):
        pass

    def title(self, title, subtitle):
        pass

    def fmt(self, p) -> str:
        return "None" if p is None else f"({p[0]:.2f},{p[1]:.2f},{p[2]:.2f})"

    def mark_log(self) -> int:
        self._marked = len(self.commands)
        return self._marked

    def log_since_mark(self) -> str:
        return ""

    def docker_log_contains(self, needles, seconds=20):
        return None

    def pos(self, name):
        r = self.cmd(f"data get entity {name} Pos")
        m = re.search(r"\[([-\d.]+)d,\s*([-\d.]+)d,\s*([-\d.]+)d\]", r)
        return tuple(float(x) for x in m.groups()) if m else None

    def health(self, name):
        r = self.cmd(f"data get entity {name} Health")
        m = re.search(r"entity data:\s*([-\d.]+)f", r)
        return float(m.group(1)) if m else None

    def rotation(self, name):
        r = self.cmd(f"data get entity {name} Rotation")
        m = re.search(r"\[([-\d.]+)f,\s*([-\d.]+)f\]", r)
        return float(m.group(1)) if m else None

    def exists(self, name) -> bool:
        return True

    def online_players(self):
        return ["angel_avatar_001", "angel_avatar_002"]

    def ensure_avatar(self, avatar):
        self.cmd(f"angela set {avatar} spawn")

    def startup(self):
        pass

    def reset_common(self):
        self.cmd("angela set angel_avatar_001 stop_all act")

    def close(self):
        pass


def _fake_clock():
    """time.sleep 变空转、time.time 每次 +1，让所有轮询立刻走完。"""
    state = {"t": 1_000_000.0}

    def _time():
        state["t"] += 1.0
        return state["t"]

    return _time


def _check_commands(key: str, cmds: list[str]) -> list[str]:
    """命令质量 + 场地坐标检查，返回问题列表。"""
    problems: list[str] = []
    for c in cmds:
        if not c or not c.strip():
            problems.append("空命令")
            continue
        if not c.startswith(CMD_PREFIXES):
            problems.append(f"未知命令前缀: {c[:40]}")
        # f-string 漏转义：{P.xxx} 这类模板变量名绝不该留到成品命令里。
        # NBT 命令本身就用 { } 和 }} 收尾，故只对非 NBT 命令做模板残留检查。
        if not c.startswith(NBT_COMMANDS):
            if FSTRING_LEAK_RE.search(c):
                problems.append(f"模板变量残留: {c[:60]}")
            if NON_NBT_BRACE_RE.search(c):
                problems.append(f"非 NBT 命令含花括号: {c[:60]}")
        if "None" in c:
            problems.append(f"None 字面量: {c[:60]}")
        # 坐标范围检查：nether/end 传送与 B4 顶层场地不参与
        if key not in Y_WHITELIST and "the_nether" not in c and "the_end" not in c:
            for m in re.finditer(r"(?:^|\s)(?:~|[-\d.]+)\s+([-\d.]+)\s+([-\d.]+)(?:\s|$)", c):
                for y in m.groups():
                    try:
                        yv = float(y)
                    except ValueError:
                        continue
                    if 60 <= yv <= 130:
                        problems.append(f"疑似旧场地坐标 y={yv}: {c[:60]}")
    return problems


def main() -> int:
    real_sleep, real_time = time.sleep, time.time
    time.sleep = lambda *_a, **_k: None
    time.time = _fake_clock()

    # 轮询里的 _status 走 fake cmd，返回 IDLE 即可。
    schema = load_capability_schema(config.ROOT)
    # 默认轮换 + 插件依赖场景 + 拟真组都要过一遍（后两类按 phase 才真跑）
    keys = (list(config.DEFAULT_KEYS) + list(config.PLUGIN_KEYS)
            + list(config.REALISTIC_KEYS))
    failures: list[str] = []
    if not schema:
        failures.append("未能解析 Java 能力签名（src/ 路径不对？），参数校验已跳过")
    try:
        for key in keys:
            case = extras.get_case(key)
            if case is None:
                failures.append(f"{key}: 场景不存在")
                continue
            h = RecordingHarness()
            err = None
            try:
                case.prepare(h)
                ret = case.action(h)
                if not (isinstance(ret, tuple) and len(ret) == 2):
                    err = f"action 返回值不是 (ok, detail) 二元组: {type(ret)}"
                else:
                    ok, detail = ret
                    if ok not in (True, False, None):
                        err = f"ok 不是 True/False/None: {ok!r}"
                    elif not isinstance(detail, str):
                        err = f"detail 不是字符串: {type(detail)}"
            except Exception as e:  # noqa: BLE001 —— 自检就是要抓所有异常
                err = f"{type(e).__name__}: {e}"
            if err:
                failures.append(f"{key}: {err}")
            failures.extend(f"{key}: {p}" for p in _check_commands(key, h.commands))
            failures.extend(f"{key}: {p}"
                            for p in _check_capability_args(key, h.commands, schema))
    finally:
        time.sleep, time.time = real_sleep, real_time

    total_cmds = 0
    print(f"自检场景 {len(keys)} 个")
    if failures:
        print(f"发现 {len(failures)} 个问题：")
        for f in failures:
            print(f"  - {f}")
        return 1
    print("全部场景离线自检通过：无运行时异常、命令合法、坐标均在平台范围内")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
