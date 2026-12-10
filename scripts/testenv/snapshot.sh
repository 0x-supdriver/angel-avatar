#!/usr/bin/env bash
# 测试服快照：把 run/ 冻成一份独立的游戏目录，测试服从快照启动。
#
# 为什么要这个：日常开发/调试会直接折腾 run/（世界、配置、mods、日志、删档重来），
# 测试现场跟着一起变就没法复现。改成「开发用 run/，测试用脚本快照」后互不污染；
# 想用最新数据时再 sync 一次。
#
# 用法：
#   scripts/testenv/snapshot.sh create          # 从 run/ 全量生成快照（覆盖旧快照）
#   scripts/testenv/snapshot.sh sync            # 增量同步 run/ -> 快照
#   scripts/testenv/snapshot.sh sync --to-run   # 反向：快照 -> run/（把开发环境恢复干净）
#   scripts/testenv/snapshot.sh start           # 从快照后台启动测试服
#   scripts/testenv/snapshot.sh stop            # 停测试服（先 RCON stop，超时再 TERM/KILL）
#   scripts/testenv/snapshot.sh restart         # stop + start
#   scripts/testenv/snapshot.sh status          # 快照信息 + 测试服状态
#   scripts/testenv/snapshot.sh list            # 快照里有什么
#
# 约定：
#   - 快照数据在 scripts/testenv/run/，日志在 scripts/testenv/logs/，都不入库；
#     仓库里只提交本脚本和 .gitignore。
#   - 启动方式和 ./gradlew runServer 等价（同一套 classpath / vmargs / programargs），
#     区别只是工作目录指向快照；因此代码仍取当前 build 产物，快照冻结的是数据。
#   - 测试服端口 25565 与开发服冲突：起不来先确认没有别的服在跑。

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"
SNAP_DIR="${SNAP_DIR:-$SCRIPT_DIR/run}"
LIVE_DIR="${LIVE_DIR:-$REPO_DIR/run}"
LOG_DIR="${LOG_DIR:-$SCRIPT_DIR/logs}"
PID_FILE="$SCRIPT_DIR/server.pid"
MANIFEST="$SCRIPT_DIR/manifest.json"
RCON_HOST="${RCON_HOST:-127.0.0.1}"
RCON_PORT="${RCON_PORT:-25575}"
RCON_PASS="${RCON_PASS:-angelavatar_test}"
GAME_PORT="${GAME_PORT:-25565}"
MARKER_FILE="$SNAP_DIR/.snapshot-provenance"

# 传输中会变、与测试无关或纯备份的东西不进快照。
RSYNC_EXCLUDES=(
  --exclude='/logs/' --exclude='/crash-reports/' --exclude='/.cache/'
  --exclude='/1.1.3/' --exclude='/soak/' --exclude='/soak_results/'
  --exclude='/bluemap/' --exclude='/mods_disabled/' --exclude='/mods_vanilla/'
  --exclude='/server.properties.bak-*' --exclude='*.log' --exclude='hs_err_pid*'
  --exclude='replay_pid*' --exclude='*.hprof' --exclude='.DS_Store'
  --exclude='.snapshot-provenance'
)

info()  { printf '\033[36m[快照]\033[0m %s\n' "$*"; }
warn()  { printf '\033[33m[快照]\033[0m %s\n' "$*" >&2; }
die()   { printf '\033[31m[快照]\033[0m %s\n' "$*" >&2; exit 1; }

# ---------- 基础工具 ----------

rsync_into() { # rsync_into <src> <dst>
  rsync -a --delete --stats "${RSYNC_EXCLUDES[@]}" "$1/" "$2/" >/dev/null
}

require_live() {
  [ -d "$LIVE_DIR" ] || die "找不到 $LIVE_DIR（先跑一次 ./gradlew runServer 生成）"
  [ -f "$LIVE_DIR/eula.txt" ] || warn "$LIVE_DIR/eula.txt 不存在，快照起的服可能拒绝启动"
}

require_snapshot() {
  [ -f "$SNAP_DIR/eula.txt" ] || die "还没有快照，先跑：$0 create"
}

port_open() { # port_open <port>
  (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null && exec 3>&- && return 0 || return 1
}

pid_alive() {
  local pid="${1:-}"
  [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null
}

# 最小 RCON 客户端，避免依赖 python 测试框架
rcon() { # rcon <command> [host port pass]
  python3 - "$1" "${2:-$RCON_HOST}" "${3:-$RCON_PORT}" "${4:-$RCON_PASS}" <<'PY'
import socket, struct, sys
cmd, host, port, pwd = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4]
def pkt(rid, typ, body):
    body = body.encode() + b"\x00\x00"
    return struct.pack("<iii", 8 + len(body), rid, typ) + body
s = socket.create_connection((host, port), timeout=5)
s.sendall(pkt(1, 3, pwd))
hdr = s.recv(4)
if len(hdr) < 4:
    sys.exit(2)
n = struct.unpack("<i", hdr)[0]
body = b""
while len(body) < n:
    body += s.recv(n - len(body))
rid, typ = struct.unpack("<ii", body[:8])
if rid == -1:
    sys.exit(3)  # 密码错
s.sendall(pkt(2, 2, cmd))
hdr = s.recv(4)
if len(hdr) < 4:
    sys.exit(4)
n = struct.unpack("<i", hdr)[0]
body = b""
while len(body) < n:
    body += s.recv(n - len(body))
sys.stdout.write(body[8:-2].decode("utf-8", "replace"))
PY
}

write_manifest() {
  local files size commit dirty
  files=$(find "$SNAP_DIR" -type f | wc -l)
  size=$(du -sh "$SNAP_DIR" | cut -f1)
  commit=$(git -C "$REPO_DIR" rev-parse --short HEAD 2>/dev/null || echo unknown)
  if git -C "$REPO_DIR" diff --quiet 2>/dev/null; then dirty=clean; else dirty=dirty; fi
  cat > "$MANIFEST" <<EOF
{
  "created_at": "$(date -Iseconds)",
  "source": "$LIVE_DIR",
  "snapshot": "$SNAP_DIR",
  "files": $files,
  "size": "$size",
  "git_commit": "$commit",
  "git_worktree": "$dirty"
}
EOF
  printf '%s\n' "$(date -Iseconds) commit=$commit $dirty files=$files size=$size" > "$MARKER_FILE"
}

check_snapshot_writable() {
  local pid
  pid=$(cat "$PID_FILE" 2>/dev/null || true)
  if pid_alive "$pid"; then
    die "测试服正在用这份快照（pid=$pid），先 $0 stop 再改快照"
  fi
  if [ "${FORCE:-0}" != 1 ] && port_open "$GAME_PORT"; then
    die "端口 $GAME_PORT 有服在跑，世界可能正被写入；先停服，确认无碍可加 --force"
  fi
}

# 由 gradle 生成的标准启动命令改出来：只把工作目录换成快照目录。
ensure_launch_source() {
  [ -f "$REPO_DIR/build/moddev/runServer.sh" ] || {
    info "生成 gradle 启动脚本（首次需要几十秒）..."
    ( cd "$REPO_DIR" && ./gradlew createServerLaunchScript --offline -q ) \
      || die "gradle createServerLaunchScript 失败"
  }
}

gen_launch_script() { # gen_launch_script <输出文件>
  ensure_launch_source
  local line
  line="$(tr -d '\n' < "$REPO_DIR/build/moddev/runServer.sh")"
  line="${line#*(cd }"        # 去掉 "(cd "
  line="${line#*; exec }"     # 去掉 "'; exec "
  line="${line%)}"            # 去掉结尾 ")"
  local out="$1"
  {
    printf '#!/usr/bin/env bash\n'
    printf 'cd %q || exit 1\n' "$SNAP_DIR"
    printf 'exec %s\n' "$line"
  } > "$out"
  chmod +x "$out"
}

# ---------- 命令 ----------

cmd_create() {
  [ "${1:-}" = "--force" ] && FORCE=1
  require_live
  check_snapshot_writable
  case "$SNAP_DIR" in
    "$SCRIPT_DIR"/*) ;;
    *) die "拒绝操作 $SNAP_DIR：不在 $SCRIPT_DIR 下" ;;
  esac
  info "全量生成快照 $LIVE_DIR -> $SNAP_DIR"
  rm -rf -- "${SNAP_DIR:?}"
  mkdir -p "$SNAP_DIR"
  rsync_into "$LIVE_DIR" "$SNAP_DIR"
  [ -f "$SNAP_DIR/eula.txt" ] || echo "eula=true" > "$SNAP_DIR/eula.txt"
  write_manifest
  info "完成：$(du -sh "$SNAP_DIR" | cut -f1)，$(find "$SNAP_DIR" -type f | wc -l) 个文件"
}

cmd_sync() {
  require_live
  local to_run=0 assume_yes=0
  for a in "$@"; do
    case "$a" in
      --to-run) to_run=1 ;;
      --force) FORCE=1 ;;
      -y|--yes) assume_yes=1 ;;
      *) die "sync 不认识的参数：$a" ;;
    esac
  done

  if [ "$to_run" = 1 ]; then
    [ -f "$SNAP_DIR/eula.txt" ] || die "还没有快照，先跑：$0 create"
    if port_open "$GAME_PORT"; then die "有服在跑（$GAME_PORT 已占用），先停掉再回写"; fi
    if [ "$assume_yes" != 1 ]; then
      warn "将用快照覆盖 $LIVE_DIR（开发环境里的改动会被丢掉）"
      read -r -p "确认回写？[y/N] " ans
      [ "$ans" = y ] || [ "$ans" = Y ] || { info "已取消"; exit 0; }
    fi
    info "回写快照 -> $LIVE_DIR"
    rsync -a --delete "${RSYNC_EXCLUDES[@]}" "$SNAP_DIR/" "$LIVE_DIR/" >/dev/null
    info "完成"
    return
  fi

  check_snapshot_writable
  info "增量同步 $LIVE_DIR -> $SNAP_DIR"
  mkdir -p "$SNAP_DIR"
  rsync_into "$LIVE_DIR" "$SNAP_DIR"
  [ -f "$SNAP_DIR/eula.txt" ] || echo "eula=true" > "$SNAP_DIR/eula.txt"
  write_manifest
  info "完成：$(du -sh "$SNAP_DIR" | cut -f1)"
}

cmd_start() {
  require_snapshot
  local pid
  pid=$(cat "$PID_FILE" 2>/dev/null || true)
  if pid_alive "$pid"; then die "测试服已经在跑（pid=$pid），先 $0 stop"; fi
  if port_open "$GAME_PORT"; then
    die "端口 $GAME_PORT 已被占用（开发服？），先停掉再起测试服"
  fi
  mkdir -p "$LOG_DIR"
  local stamp launch log
  stamp="$(date +%Y%m%d-%H%M%S)"
  launch="$LOG_DIR/launch-$stamp.sh"
  log="$LOG_DIR/server-$stamp.log"
  gen_launch_script "$launch"
  info "从快照启动：$SNAP_DIR"
  setsid nohup bash "$launch" >"$log" 2>&1 </dev/null &
  echo $! > "$PID_FILE"
  info "pid=$(cat "$PID_FILE")  日志=$log"
  printf '\033[36m[快照]\033[0m 等待端口 %s ...\n' "$GAME_PORT"
  for _ in $(seq 1 180); do
    if port_open "$GAME_PORT"; then
      info "就绪（$(cat "$PID_FILE")）"
      return 0
    fi
    pid_alive "$(cat "$PID_FILE")" || die "进程已退出，看日志：$log"
    sleep 1
  done
  die "180s 内端口未就绪，看日志：$log"
}

cmd_stop() {
  local pid
  pid=$(cat "$PID_FILE" 2>/dev/null || true)
  if ! pid_alive "$pid"; then
    rm -f "$PID_FILE"
    info "测试服没在跑"
    return 0
  fi
  info "RCON stop（pid=$pid）"
  rcon "stop" >/dev/null 2>&1 || true
  for _ in $(seq 1 60); do
    pid_alive "$pid" || break
    sleep 1
  done
  if pid_alive "$pid"; then
    warn "60s 未退，发 SIGTERM"
    kill -TERM "$pid" 2>/dev/null || true
    for _ in $(seq 1 20); do pid_alive "$pid" || break; sleep 1; done
  fi
  if pid_alive "$pid"; then
    warn "SIGTERM 无效，SIGKILL"
    kill -KILL "$pid" 2>/dev/null || true
  fi
  rm -f "$PID_FILE"
  info "已停"
}

cmd_status() {
  echo "== 快照 =="
  if [ -d "$SNAP_DIR" ]; then
    printf '路径   %s\n大小   %s\n文件   %s\n' "$SNAP_DIR" \
      "$(du -sh "$SNAP_DIR" | cut -f1)" "$(find "$SNAP_DIR" -type f | wc -l)"
    [ -f "$MANIFEST" ] && sed -n '2,7p' "$MANIFEST" | sed 's/^ *//'
    [ -f "$MARKER_FILE" ] && echo "溯源   $(cat "$MARKER_FILE")"
  else
    echo "还没生成（$0 create）"
  fi
  echo
  echo "== 测试服 =="
  local pid
  pid=$(cat "$PID_FILE" 2>/dev/null || true)
  if pid_alive "$pid"; then
    echo "进程   pid=$pid 存活"
  else
    echo "进程   未运行"
  fi
  if port_open "$GAME_PORT"; then
    echo "端口   $GAME_PORT 已监听"
  else
    echo "端口   $GAME_PORT 未监听"
  fi
  if out=$(rcon "list" 2>/dev/null); then
    echo "RCON   正常：$out"
  else
    echo "RCON   不可用"
  fi
}

cmd_list() {
  require_snapshot
  ( cd "$SNAP_DIR" && du -sh * 2>/dev/null | sort -h )
}

usage() { sed -n '2,25p' "$0" | sed 's/^# \{0,1\}//'; }

main() {
  local cmd="${1:-}"
  shift || true
  case "$cmd" in
    create)  cmd_create "$@" ;;
    sync)    cmd_sync "$@" ;;
    start)   cmd_start "$@" ;;
    stop)    cmd_stop "$@" ;;
    restart) cmd_stop "$@"; cmd_start ;;
    status)  cmd_status "$@" ;;
    list)    cmd_list "$@" ;;
    ""|-h|--help|help) usage ;;
    *) die "不认识的命令：$cmd（看 $0 --help）" ;;
  esac
}

main "$@"
