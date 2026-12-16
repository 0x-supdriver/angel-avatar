"""Build the repo and prepare/start an isolated NeoForge test server."""
from __future__ import annotations
import argparse
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import zipfile
from .core import ACTORS, MARKER, checked_server

def _run(cmd, cwd, **kw):
    subprocess.run([str(x) for x in cmd], cwd=cwd, check=True, **kw)

def _world_into(source, target):
    if source.is_dir():
        if not (source / "level.dat").is_file():
            raise ValueError("world folder missing level.dat")
        shutil.copytree(source,target,ignore=shutil.ignore_patterns("session.lock"))
        return
    with zipfile.ZipFile(source) as z:
        desc=[x for x in z.namelist() if x.endswith('/level.dat') or x=='level.dat']
        if len(desc)!=1:
            raise ValueError("expected exactly one level.dat inside save archive")
        prefix=desc[0].removesuffix('level.dat')
        for ent in z.infolist():
            if not ent.filename.startswith(prefix) or ent.is_dir():
                continue
            rel=Path(ent.filename[len(prefix):])
            if rel.is_absolute() or '..' in rel.parts or rel.name=='session.lock':
                continue
            path=target/rel
            path.parent.mkdir(parents=True,exist_ok=True)
            path.write_bytes(z.read(ent))

def prepare(a):
    dest=a.server_dir.resolve()
    if dest.exists():
        raise SystemExit("目标目录已存在；请为新测试服选择空的新路径，不覆盖任何服务器。")
    repo=a.repo.resolve()
    props={}
    for line in (repo/"gradle.properties").read_text().splitlines():
        if '=' in line and not line.lstrip().startswith('#'):
            k,v=line.split('=',1);props[k.strip()]=v.strip()
    neo=props['neo_version']
    java=a.java
    if a.mod_jar:
        jar=a.mod_jar.resolve()
    else:
        launcher = repo/('gradlew.bat' if os.name=='nt' else 'gradlew')
        env=os.environ.copy()
        if Path(java).is_absolute():
            env['JAVA_HOME']=str(Path(java).resolve().parent.parent)
        _run([launcher,'--console=plain','build'],repo,env=env)
        jars=[p for p in (repo/'build/libs').glob('*.jar') if not p.name.endswith(('-sources.jar','-javadoc.jar','-dev.jar'))]
        if len(jars)!=1:
            raise SystemExit("build/libs 中没有唯一的可用模组 JAR；请用 --mod-jar 显式指定。")
        jar=jars[0]
    if not jar.is_file():
        raise SystemExit("JAR 不存在："+str(jar))
    if not a.installer and not a.server_template:
        raise SystemExit("必须提供官方 NeoForge installer.jar 或已有干净安装的 --server-template。")
    if a.port==a.rcon_port or not all(1024<=p<=65535 for p in (a.port,a.rcon_port)):
        raise SystemExit("游戏和 RCON 端口应不同，且范围 1024–65535。")
    if a.bridge_port and (a.bridge_port in (a.port,a.rcon_port) or not 1024 <= a.bridge_port <= 65535):
        raise SystemExit("桥接端口必须独立且范围 1024–65535。")
    if a.bridge_port and not a.bridge_token:
        raise SystemExit("--bridge-port 同时需要环境变量 AA_QA_BRIDGE_TOKEN。")
    dest.mkdir(parents=True)
    if a.installer:
        _run([java,'-jar',a.installer.resolve(),'--installServer'],dest)
    else:
        template=a.server_template.resolve()
        lib=template/'libraries'
        if not (lib/'net/neoforged/neoforge'/neo/'unix_args.txt').exists():
            raise SystemExit(f"服务端模板不包含 NeoForge {neo}")
        for name in ('run.sh','run.bat','user_jvm_args.txt'):
            if (template/name).exists():
                shutil.copy2(template/name,dest/name)
        if a.link_libraries:
            (dest/'libraries').symlink_to(lib, target_is_directory=True)
        else:
            shutil.copytree(lib,dest/'libraries')
    (dest/'mods').mkdir(exist_ok=True)
    shutil.copy2(jar,dest/'mods'/jar.name)
    if not a.accept_eula:
        raise SystemExit("未接受 Minecraft EULA；请阅读后用新目录及 --accept-eula 重试。")
    (dest/'eula.txt').write_text("eula=true\n")
    p={
        'server-ip':'127.0.0.1', 'server-port':a.port, 'enable-rcon':'true',
        'rcon.port':a.rcon_port, 'rcon.password':secrets.token_urlsafe(24),
        'broadcast-rcon-to-ops':'false','level-name':'world','level-type':'minecraft:flat',
        'generator-settings':json.dumps({'biome':'minecraft:the_void','layers':[{'block':'minecraft:air','height':1}],'structure_overrides':[]},separators=(',',':')),
        'generate-structures':'false','view-distance':5,'simulation-distance':5,
        'online-mode':'true','enable-command-block':'false','spawn-protection':0,
        'pause-when-empty-seconds':-1,'difficulty':'normal','allow-flight':'true',
        'motd':'AngelAvatar QA isolated lab'
    }
    (dest/'server.properties').write_text(''.join(f'{k}={v}\n' for k,v in p.items()),encoding='ascii')
    if os.name!='nt':
        (dest/'server.properties').chmod(0o600)
    c=dest/'config'/'angelavatar'
    c.mkdir(parents=True)
    (c/'models.yml').write_text('models:\n'+''.join(f'''  - display_name: {player}
    player_id: {player}
    astrbot_id: qa_{i:03d}
    connection_mode: BOT_TO_MOD
''' for i,player in enumerate(ACTORS,1)))
    if a.bridge_port:
        (c/'network.yml').write_text(f'''listener:
  enabled: true
  host: 127.0.0.1
  port: {a.bridge_port}
  server_token: {json.dumps(a.bridge_token)}
''')
        if os.name!='nt':
            (c/'network.yml').chmod(0o600)
    if a.world:
        _world_into(a.world.resolve(),dest/'world')
    (dest/'.angelavatar-qa-lab').write_text(MARKER+'\n')
    (dest/'.qa-server.json').write_text(json.dumps({'neo':neo,'mod_jar':jar.name})+'\n')
    print(f'Prepared QA server: {dest}; Minecraft localhost:{a.port}')

def start(a):
    dest=a.server_dir.resolve()
    checked_server(dest)
    neo=json.loads((dest/'.qa-server.json').read_text())['neo']
    platform='win' if os.name=='nt' else 'unix'
    argsfile=f'@libraries/net/neoforged/neoforge/{neo}/{platform}_args.txt'
    _run([a.java,'-XX:ActiveProcessorCount='+str(a.cpus),'-Xms384M',f'-Xmx{a.heap}',argsfile,'nogui'],dest)

def main():
    p=argparse.ArgumentParser(description=__doc__)
    s=p.add_subparsers(required=True)
    prep=s.add_parser('prepare');prep.set_defaults(func=prepare)
    run=s.add_parser('start');run.set_defaults(func=start)
    for sub in [prep,run]:
        sub.add_argument('--server-dir',type=Path,required=True)
        sub.add_argument('--java',default='java')
    prep.add_argument('--repo',type=Path,default=Path.cwd())
    prep.add_argument('--port',type=int,default=25567);prep.add_argument('--rcon-port',type=int,default=25577)
    prep.add_argument('--mod-jar',type=Path);prep.add_argument('--installer',type=Path)
    prep.add_argument('--server-template',type=Path);prep.add_argument('--link-libraries',action='store_true')
    prep.add_argument('--world',type=Path);prep.add_argument('--accept-eula',action='store_true')
    prep.add_argument('--bridge-port',type=int);prep.set_defaults(bridge_token=os.environ.get('AA_QA_BRIDGE_TOKEN'))
    run.add_argument('--heap',default='2G');run.add_argument('--cpus',type=int,default=2)
    a=p.parse_args();a.func(a)

if __name__=='__main__':
    main()
