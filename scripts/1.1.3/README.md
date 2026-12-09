# scripts/1.1.3 —— 1.1.3-beta 修复验收

这套脚本验收 **1.1.3-beta 这批"原语注入面"修复**：把
`docs/reports/产品缺陷修复清单-20261209.md` 的 N1–N19 和
`docs/design/禁止裸指令原语_2026-12-09.md` 的决定，逐条落成可重复执行的
验收项。每条只回答一个问题：**修复后的行为是否符合约定**。

口径是**验收**，不是扫描：

- 全部 PASS → 这批修复项在 1.1.3-beta 上验收通过；
- FAIL → 对应修复没生效/回归，详情里直接写"期望 vs 实测"；
- CHECK / MANUAL → 前置不足（缺真人、缺 Fox/YSM、缺保护插件、缺客户端目视），
  **不计入通过**。

和另外两套的分工：`soak_test.py` 压"长时间轮换不崩"；`acceptance_chat.py`
验玩法（走位/战斗/交互）；这里只验这批修复项，三者互不替代。

---

## 1. 目录

| 文件 | 作用 |
| :--- | :--- |
| `run_113.py` | 入口：选例、预检、执行、摘要、JSONL |
| `core.py` | 公共基建：RCON Harness、日志探针、判定四态、用例注册表 |
| `venue.py` | 场地复位/修复、装备、窒息框、behavior.yml 临时改值 |
| `ws.py` | 最小 RFC6455（纯标准库，无 `websockets` 依赖） |
| `bridge_mock.py` | 模拟 AstrBot 的 WS 服务端 + 控制口（桥接类验收必用） |
| `mockctl.py` | 上面那台桩的控制口客户端 |
| `cases_param.py` | V02/V03/V13/V19：参数校验面 |
| `cases_queue.py` | V04/V07：任务队列与主线程发送 |
| `cases_world.py` | V05/V09：容器与 mine/place 门禁 |
| `cases_bridge.py` | V01/V14/V17/V18/V22：桥接入口与失败语义 |
| `cases_leak.py` | V10/V11/V12：信息泄露面 |
| `cases_social.py` | V06/V15/V16/V20/V21：协作/说话/表情/伤害 source |
| `cases_pvp.py` | V08a/V08b：PvP 关闭时的近战/远程旁路 |
| `selftest.py` | 离线自检（不连服） |

## 2. 验收矩阵

| Key | 修复项 | 验收标准（PASS 条件） | 前提 |
| :--- | :--- | :--- | :--- |
| V02 | N2 NaN/Infinity | 四条 NaN/Infinity 探测全被拒绝；坐标/朝向无 NaN、无位移；任务没启动 | RCON |
| V03 | N3 移动距离 | move 3e7 / wander 3e7 / follow 100 格都被拒；2~2.5 s 内无朝远目标位移 | RCON |
| V04 | N4 队列/帧 | 单帧 200 task 后 `queued ≤ 64`；跨帧 80 仍 ≤64；10MB 帧被断开且有日志；能自动恢复 | +桩 |
| V05 | N5 容器直写 | 箱子基线可存；漏斗被拒绝（写入范围与文档一致） | RCON |
| V06 | N6 coop 伪造 | 非队长改目标被拒；其他假人收不到 `sender_name=协作系统` 的通知 | +桩 |
| V07 | N7 主线程 join | 对端暂停读 8 s 期间，RCON 往返无秒级尖峰/超时 | +桩 |
| V08a | N8 PvP 近战旁路（必修） | 关 PvP 后直接攻击被拒且不掉血 | +真人 |
| V08b | N8 PvP 远程旁路（可选） | 关 PvP 后坐标瞄准不掉血；未做统一闸门记 CHECK | +真人 |
| V09 | N9 mine/place 门禁 | `allow_world_modify=false` 后 mine/place 被拒，方块不变 | RCON |
| V10 | N10 远程定位 | look_at/follow 拒绝 100 格外目标；`active_targets` 无 >64 格绝对坐标 | +桩 |
| V11 | N11 token | 日志与非 auth 帧里都没有 token（GUI 快照按 owner 决定不脱敏） | +桩 |
| V12 | N12 surroundings | 玩家条目不带 `main_hand` / `off_hand` / `game_mode` | +桩 |
| V13 | N13 `len:` | say 5000 字、coop goal 2000 字被拒（或截断并在回显写明） | RCON |
| V14 | N14 失败语义 | 即时失败与中途失败都上报 `task_finished{status=failed, reason≠空}` | +桩 |
| V15 | N15 say § 伪造 | 聊天栏不出现伪造的红色系统口吻（**人工目视**） | RCON+人 |
| V16 | N16 emote 白名单 | 非法 anim 被白名单拒绝，日志无 `ysm play` 调用 | RCON |
| V17 | N17 debug chat | 命令默认关闭，或事件带 `debug/spoofed` 标记 | +桩 |
| V18 | N18 CommandSet 绕过 | 非法 action 名安全丢弃、无副作用；白名单化仅代码评审 | +桩 |
| V19 | N19 未知参数 | `foo=bar`、`timeout_ticks=Long.MAX`、`queue=maybe` 都被拒 | RCON |
| V20 | 备忘 emote | 合法 anim 触发、duration 到期停止（无模型时 MANUAL） | RCON |
| V21 | 伤害 source | 窒息事件的 `source` 不再是 `inWall`，且有独立 `damage_type` | +桩 |
| V22 | 决策 §5 | `run_command` 报未知原语；能力清单无 command/cmd/raw/script | RCON(+桩) |
| V23 | P02 | compat 默认禁用；`@a`/`a b`/`x;op @a`/超长 target 被拒且无实际指令调用 | RCON |
| V24 | P08 | 高空摔死后 12s 内重建 ≤3 次、不熔断、最终在线且血量>0 | RCON |

`+桩` = 需要 `bridge_mock.py` 模拟 AstrBot 服务端。模组是 WS **客户端**，
"未鉴权就下发 action""10MB 大帧""即时失败要不要上报"这些验收输入只能从
服务端侧构造，所以才有这台桩。

## 3. 怎么跑

### 3.1 离线自检（改完脚本先跑，不需要服务器）

```bash
python3 scripts/1.1.3/run_113.py --selftest   # 9 项：注册表/选例/WS/桩/配置替换
python3 scripts/1.1.3/run_113.py --list       # 只看 25 条清单
```

### 3.2 纯 RCON 验收（不需要桩）

先按 `notes/HANDOFF_2026-12-09.md` 6.1 后台起服，测试场已由 `build_venue.py`
搭好，然后：

```bash
python3 scripts/1.1.3/run_113.py --no-bridge
```

桥接类会自动记 MANUAL 并说明原因。想先跑非破坏性的：

```bash
python3 scripts/1.1.3/run_113.py --safe-only --no-bridge
```

### 3.3 含桥接桩的完整验收

顺序不能反：**先改 models.yml，再起桩，最后重启服**（WS 客户端在服启动时建连）。

```bash
# 1) 备份并把 models.yml 指向桩（默认 ws://127.0.0.1:6299/）
python3 scripts/1.1.3/run_113.py --prepare-bridge

# 2) 起桩（前台，另开一个终端）
python3 scripts/1.1.3/bridge_mock.py --port 6299 --frames run/1.1.3/bridge_frames.jsonl

# 3) 重启 MC 服后跑全部
python3 scripts/1.1.3/run_113.py

# 4) 验收结束，还原配置并重启服，回到真 AstrBot
python3 scripts/1.1.3/run_113.py --restore-bridge
```

桩的控制口（默认 WS 端口 +1）是 JSON 行协议，排障时可以直接问：

```bash
printf '{"op":"ping"}\n' | nc 127.0.0.1 6300
printf '{"op":"stats"}\n' | nc 127.0.0.1 6300
printf '{"op":"policy","player":"angel_avatar_001","mode":"preauth"}\n' | nc 127.0.0.1 6300
```

策略：`normal`（正常鉴权）/ `preauth`（鉴权前就下发 action）/ `reject`（拒绝鉴权）/
`c2s`（方向字段写 c2s 的 action）/ `bigframe`（10MB 帧）/ `silent`（不回 auth）/
`stall`（暂停读，制造背压）/ `flood`。桩只监听 `127.0.0.1`，不要改成 `0.0.0.0`。

## 4. 判定与退出码

| 判定 | 含义 | 是否计入"通过" |
| :--- | :--- | :--- |
| PASS | 修复后行为符合验收标准 | 是 |
| FAIL | 行为与验收标准不符（修复未生效/回归） | 否，退出码 1 |
| CHECK | 没测到缺陷但前置不足/结论不可靠 | 否 |
| MANUAL | 需真人目视或缺失插件 | 否 |

退出码：`0` 无 FAIL；`1` 有 FAIL；`2` 参数/配置错误；`3` 连不上 RCON；`130` Ctrl+C。

结果同时写 `run/1.1.3/results_<时间>.jsonl`（每行一条，含 detail/evidence/repairs），
桥接帧写 `run/1.1.3/bridge_frames.jsonl`（`--frames` 指定）。两者都在 gitignore 的
`run/` 下，不进仓库。

## 5. 前置与人工项

- **场地**：天空平台（y=201 站立层）。脚本复用 `soak.primitives` 的复位，
  每例前复原被改的格子；V05/V09/V21 会自己恢复。
- **假人**：`angel_avatar_001/002/003`，掉线会自动 `angela set ... online` 拉回。
- **真人在线**：只有 V08a/V08b 需要（PvP 靶子），脚本**不传送玩家**，没人就记 MANUAL。
- **Fox/YSM**：V16/V20 的完整验证需要模型加载器；开发环境没有，只能验"非法
  动画有没有在调用模型前被挡下"，其余记 CHECK/MANUAL。
- **保护插件**：V05 的锁箱/领地校验需要 Lockette 类插件；没有时只验"写入范围
  是否超出箱子/木桶"，其余在详情里注明。
- **客户端目视**：V15（聊天栏 § 渲染）、V11（GUI 掩码展示）必须人看。

## 6. 安全边界（照旧）

- 只走 RCON；**不传送真人玩家**；**不自动输入聊天热键**；**不改 `src/`**。
- 有 5 条用例会临时弄脏世界/主线程（V02 NaN、V03 远距离走、V04 队列风暴、
  V07 背压、V21 窒息）：`--safe-only` 可跳过；脚本每例后都会 `repair()`
  （坐标出现 NaN/Infinity → 下线重建实体），失败也会执行。
- V09 会临时改 `run/config/angelavatar/behavior.yml`，`finally` 里还原并 reload。
- V08a/V08b 会临时 `angela config set enable_pvp false`，`finally` 里恢复 true。

## 7. 加一条验收项

1. 在对应的 `cases_*.py` 里写 `run_vXX(h) -> Outcome`，只用 `h.cmd/fire/pos/...`；
2. `Case("VXX", "Nxx", 标题, ("rcon",...), 步骤, 函数, fix=..., destructive=...)`；
3. `core.register(*CASES)` 已在文件末尾，不用动入口；
4. `run_113.py --selftest` 会检查 key 唯一、needs 合法、N1–N19 至少各一条；
5. 新增的 RCON 语法先 `--keys VXX` 单跑，再进全量。

## 8. 已知坑

- `data get block` 只能查方块实体（箱子/熔炉），查普通方块一律用
  `execute if block`；本套件已封装成 `h.block_is()`。
- 假人显示名是中文，`list` 里看不到 `angel_avatar_*`；探活按 id 读实体。
- 26.1 的 gamerule 是 snake_case，但本套件不依赖 gamerule。
- 桩的接收窗口默认压到 32KB：这是给 V07 压背压用的，正常验收不要调大，
  否则 V07 会变成"没压出结论"的 CHECK。
- `bridge_mock` 只认第一帧为 `auth` 的连接；模组重连时桩会保留新连接、踢掉旧连接。
