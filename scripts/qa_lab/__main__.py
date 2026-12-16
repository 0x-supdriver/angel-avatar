"""AngelAvatar QA lab: build, list, run and player-controlled test cursor."""
from __future__ import annotations
import argparse
from contextlib import contextmanager
import os
import subprocess
from dataclasses import dataclass, replace
from importlib import import_module
import json
from pathlib import Path
import re
import signal
import time

from .core import Context, PLAYER, checked_server
GROUPS = {
    "primitives": (100, "全量原语"),
    "realistic": (200, "全量拟真"),
    "pvp": (300, "PvP 长稳"),
    "pve": (400, "PvE 长稳"),
    "navigation": (500, "长途寻路"),
}
# Only normal player-chat lines on the actual server thread. No tellraw, RCON, /say,
# system, debug, or arbitrary substrings. A caller must supply the operator name.
_CHAT = re.compile(
    r"^\[[^\]\r\n]+\] \[Server thread/INFO\](?: \[(?:minecraft/MinecraftServer|net\.minecraft\.server\.MinecraftServer/?)\])?"
    r": (?:\[Not Secure\] )?<([A-Za-z0-9_]{1,16})> (1|2|#[0-9]{3,4})\s*$"
)

@dataclass(frozen=True)
class Item:
    number: int
    suite: str
    key: str | None
    title: str

def _module(suite):
    return import_module(f".suites.{suite}", __package__)

def items(ctx, names):
    out = []
    for name in names:
        root, label = GROUPS[name]
        module = _module(name)
        cases = list(module.cases(ctx)) if hasattr(module, "cases") else []
        if len(cases) >= 100:
            # Reserve 1000+ sub-range for groups that exceed their normal slot.
            start = 1000 + root * 10
        else:
            start = root
        if not cases:
            out.append(Item(root + 1, name, None, label))
        for i, (key, title) in enumerate(cases, 1):
            out.append(Item(start + i, name, str(key), str(title)))
    return out

def _choices(raw):
    if raw == 'all':
        return list(GROUPS)
    return list(dict.fromkeys(raw.split(',')))

@contextmanager
def model_stage(ctx):
    spec = getattr(ctx.options, 'model_command', None)
    if not spec:
        yield
        return
    argv = json.loads(spec.read_text(encoding="utf-8"))
    if not isinstance(argv,list) or not argv or not all(isinstance(x,str) and x for x in argv):
        raise ValueError("--model-command must name a JSON string array [executable, args...]")
    # Explicit opt-in only. Start one local foreground AstrBot process, never
    # stop a process the runner did not create or interpret shell syntax.
    env = os.environ.copy()
    ctx.report.parent.mkdir(parents=True,exist_ok=True)
    output = ctx.report.with_suffix(".astrbot.log")
    old = env.get('AA_QA_MODEL_READY')
    with output.open("ab") as log:
        if os.name != 'nt':
            output.chmod(0o600)
        proc=subprocess.Popen(argv,cwd=spec.resolve().parent,env=env,stdout=log,stderr=subprocess.STDOUT)
        try:
            deadline=time.monotonic()+ctx.options.model_timeout
            while time.monotonic()<deadline:
                if proc.poll() is not None:
                    raise RuntimeError(f"isolated AstrBot launcher exited ({proc.returncode}); inspect {output.name}")
                if all(re.search(r"(?<![A-Z])CONNECTED(?![A-Z])",ctx.cmd(f"angela set {a} bridge status")) for a in ctx.actors):
                    os.environ['AA_QA_MODEL_READY']='1'
                    yield
                    return
                time.sleep(.5)
            raise TimeoutError("no complete AstrBot bridge connection in the allowed startup time")
        finally:
            if old is None:
                os.environ.pop('AA_QA_MODEL_READY',None)
            else:
                os.environ['AA_QA_MODEL_READY']=old
            if proc.poll() is None:
                proc.terminate()
                try:proc.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()

def _one(ctx, name, key=None, number=None):
    local = replace(ctx, options=argparse.Namespace(**vars(ctx.options)), suite=name)
    local.options.case = key
    started = time.monotonic()
    print(f"START {name} {key or ''}", flush=True)
    try:
        if name == 'realistic':
            with model_stage(local):
                data = _module(name).run(local)
        else:
            data = _module(name).run(local)
        if not isinstance(data, dict) or data.get("status") not in {"PASS", "FAIL", "SKIP"}:
            raise TypeError("suite needs a dict with status PASS, FAIL or SKIP")
    except Exception as exc:
        data = {"status": "FAIL", "detail": f"{type(exc).__name__}: {exc}"}
    row = {**data, "kind": "result", "case": key, "number": number, "seconds": round(time.monotonic()-started, 2)}
    local.emit(row)
    print(f"{row['status']} {name} {key or ''}: {json.dumps(row,ensure_ascii=False,default=str)}",flush=True)
    return row

def _tell(ctx, operator, line):
    ctx.cmd("tellraw "+operator+" "+json.dumps({"text":"[QA] "+line,"color":"aqua"},ensure_ascii=False))

def _chat_command(line, operator):
    m = _CHAT.match(line.rstrip("\r\n"))
    return m[2] if m and m[1].casefold() == operator.casefold() else None

def interactive(ctx, names, operator):
    menu = items(ctx,names)
    if not menu:
        raise SystemExit("No registered items")
    if not ctx.log.is_file():
        raise SystemExit("服务器日志不存在，拒绝猜测：请先启动 QA 测试服。")
    if not PLAYER.fullmatch(operator):
        raise SystemExit("操作者必须是 Minecraft 真实用户名，不能是显示昵称。")
    book = {it.number:k for k,it in enumerate(menu)}
    at = -1
    stat = ctx.log.stat()
    inode, offset = stat.st_ino,stat.st_size
    def tell(text):
        _tell(ctx,operator,text)
    def next_hint():
        if at+1 >= len(menu):
            return "已到最后一项。2 重测，#编号跳转。"
        x=menu[at+1]
        return f"1 → #{x.number} {x.title}；2 重测；#编号跳转。"
    first = menu[0]
    print(f"Waiting for {operator}: 1, 2, #编号. First item #{first.number}.",flush=True)
    # If operator has not connected yet, the terminal still prints the expected input.
    tell(next_hint())
    pending = ""
    while True:
        stat = ctx.log.stat()
        if stat.st_ino != inode or stat.st_size < offset:
            inode,offset,pending = stat.st_ino,0,""
        with ctx.log.open('rb') as f:
            f.seek(offset)
            read = f.read(262144)
            offset = f.tell()
        combined=pending+read.decode('utf-8','replace')
        lines=combined.split('\n')
        pending=lines.pop()
        advanced = False
        for line in lines:
            message = _chat_command(line,operator)
            if not message:
                continue
            if message == "1":
                k=at+1
            elif message == "2":
                k=max(0,at)
            else:
                k=book.get(int(message[1:]),-1)
            if not 0 <= k < len(menu):
                tell("没有这个序号，或已经结束。用 list 查看全部编号。")
                continue
            at=k
            it=menu[k]
            tell(f"开始 #{it.number} {it.title}。运行中输入的控制命令不排队。")
            row=_one(ctx,it.suite,it.key,it.number)
            tell(f"#{it.number} {row['status']}，{row['seconds']} 秒。"+next_hint())
            # Discard commands sent during the run and any earlier batch of input.
            offset=ctx.log.stat().st_size
            inode=ctx.log.stat().st_ino
            pending=""
            advanced=True
            break
        if not advanced:
            time.sleep(.2)

def _parse():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--repo",type=Path,default=Path.cwd(),help="AngelAvatar checkout")
    p.add_argument("--server-dir",type=Path,default=Path("run/qa-lab"))
    p.add_argument("--report",type=Path,default=None)
    s=p.add_subparsers(dest="action",required=True)
    s.add_parser("build",help="build and verify shared venue through RCON; only QA save")
    listp=s.add_parser("list",help="print item numbers; no connection")
    run=s.add_parser("run",help="fully automatic; all or selected suites")
    play=s.add_parser("play",help="allowlisted player's public chat controls")
    for x in [listp,run,play]:
        x.add_argument("--suite",default="all",help="all or comma-separated "+','.join(GROUPS))
        x.add_argument("--quick",action="store_true",help="smoke profile; not a full soak")
        x.add_argument("--duration",type=float,help="override duration in seconds where supported")
        x.add_argument("--seed",type=int,default=20261216)
        x.add_argument("--case",help="one suite's case key (only run)")
    play.add_argument("--operator",required=True)
    run.add_argument("--model-command",type=Path,help="optional JSON argv file starting isolated AstrBot for realistic stage")
    run.add_argument("--model-timeout",type=int,default=120)

    a=p.parse_args()
    if getattr(a,'duration',None) is not None and not 1 <= a.duration <= 86400:
        p.error("--duration must be between 1 and 86400 seconds")
    if not 1 <= getattr(a,'model_timeout',120) <= 900:
        p.error("--model-timeout must be between 1 and 900 seconds")
    a.repo=a.repo.resolve();a.server_dir=a.server_dir.resolve()
    return p,a

def main():
    p,a=_parse()
    names=_choices(getattr(a,'suite','all'))
    if any(x not in GROUPS for x in names):
        p.error("unknown suite")
    if getattr(a,'case',None) and (a.action!='run' or len(names)!=1):
        p.error("--case is only for run with one suite")
    report=a.report or a.server_dir/"qa-reports"/(str(time.time_ns())+".jsonl")
    connector=None if a.action=="list" else checked_server(a.server_dir)
    ctx=Context(connector,a,a.repo,a.server_dir/"logs/latest.log",report)
    if a.action=="list":
        for it in items(ctx,names):
            print(f"#{it.number}\t{it.suite}\t{it.key or '-'}\t{it.title}")
        return 0
    lock=a.server_dir/".qa-run-lock"
    try:
        lock.mkdir()
    except FileExistsError:
        raise SystemExit("这个测试存档已有运行中的套件；若上次被强杀，先确认进程停止再删 .qa-run-lock。")
    def stop(_sig,_frame):
        raise KeyboardInterrupt
    signal.signal(signal.SIGTERM,stop)
    try:
        if a.action=="build":
            from . import venue
            print(venue.build(ctx))
            return 0
        if a.action=="play":
            interactive(ctx,names,a.operator)
            return 0
        # RCON-driven suites first; optionally start the model only for the last stage.
        ordered=[name for name in names if name!='realistic']+[name for name in names if name=='realistic']
        a.nav_long_only = {"primitives","navigation"}.issubset(ordered)
        results=[_one(ctx,name,a.case) for name in ordered]
        print(f"Report: {report}",flush=True)
        return 1 if any(r['status']=='FAIL' for r in results) else 3 if any(r['status']=='SKIP' for r in results) else 0
    except KeyboardInterrupt:
        print("Interrupted; see report for finished cases.",flush=True)
        return 130
    finally:
        connector.close()
        lock.rmdir()

if __name__=='__main__':
    raise SystemExit(main())
