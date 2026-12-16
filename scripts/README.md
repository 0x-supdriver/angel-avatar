# scripts/ 目录说明

[QA Lab v2 手册](qa_lab/README.md)涵盖原语、拟真、PvP、PvE 和寻路。[编号表](qa_lab/编号表.tsv)和[隔离测试存档](testenv/fixtures/AngelAvatar-QA-world.zip)随仓库提供。下文保留旧工具的使用说明。

这个目录放的是**只通过 RCON 驱动服务端**的自动化测试脚本：客户端验收、全量原语长稳、
测试场地搭建。全部纯标准库，不需要 pip 装任何东西。

## 1. 目录里有什么

| 文件 | 用途 | 状态 |
| :--- | :--- | :--- |
| `acceptance_chat.py` | 客户端验收用例 + RCON 客户端 + 日志解析基建 | **被 soak 复用，不要改** |
| `soak_test.py` | 长稳（soak）入口：全量原语轮换压测 | 当前主力 |
| `soak/` | 长稳实现（场景、执行器、监控、离线自检） | 当前主力 |
| `watch_soak.py` | 只读跟读长稳日志，打印场景结果与进度带（不改测试） | 当前主力 |
| `build_venue.py` | 搭建天空厚测试平台（含围栏/照明/鱼塘/重生点） | 一次即可，幂等 |
| `soak_real_plugin.py` | 接真实 AstrBot 插件测响应延迟的稳态压测 | 独立老脚本 |
| `test_server_v02.py` | v0.2 时的全量/分组测试（RCON + Mock WS） | 历史脚本 |
| `1.1.3/` | **1.1.3-beta 修复验收**：N1–N19 逐条验收 + 桥接桩 + 离线自检 | 1.1.3 验收用 |

`acceptance_chat.py` 里把场地坐标写死在老地表（y=80/81），所以长稳**不就地改它**，
而是在 `soak/prim_accept_shadow.py` 里放一份天空平台的影子版——需要重基验收用例时照这个模式加。

## 2. 前置条件

1. **服务端已启动**（开发态专用服，无 GUI）：
   ```bash
   ./gradlew runServer --console=plain --offline
   ```
   等 `run/logs/latest.log` 出现 `Done` 再去跑脚本。
2. **RCON 已开启**：`run/server.properties` 里
   `enable-rcon=true`、`rcon.port=25575`、`rcon.password=angelavatar_test`。
   这三个值硬编码在 `acceptance_chat.py` 顶部的 `RCON_HOST/RCON_PORT/RCON_PASS`，
   改了服务端配置要同步改那里。
3. **Python 3.10+**（脚本用到 `X | None`、`list[str]` 这类语法），无需第三方包。
4. 假人 `angel_avatar_001` / `angel_avatar_002`。长稳每个场景前会自动探活并补 `online`。

## 3. 三十秒上手

```bash
# 建测试场（只需一次；换存档/重装环境后重跑，幂等）
python3 scripts/build_venue.py

# 看场景清单和默认轮换顺序
python3 scripts/soak_test.py --list

# 离线自检：不连服务器，校验场景代码本身（改完脚本先跑这个）
cd scripts && python3 -m soak.selftest && cd ..

# 冒烟：只跑两个场景一轮，确认链路通
python3 scripts/soak_test.py --keys WAIT,ITRB --duration 0.05 --max-rounds 1

# 正式长稳：默认 2 小时，全场景轮换
python3 scripts/soak_test.py --duration 2

# 全量长稳：原语 2h + 拟真 45min，中途自动停/起 AI 插件容器
python3 scripts/soak_test.py --phase all --ai auto

# 只跑拟真组（需要桥接在线，动作靠聊天消息诱导）
python3 scripts/soak_test.py --phase realistic --ai on
```

跑长稳建议挂后台，日志留下来：

```bash
nohup python3 scripts/soak_test.py --duration 2 > run/soak_run.log 2>&1 &
# 中途停：kill -TERM <pid>   （会走优雅收尾，照样出摘要）
```

## 4. 常用参数

| 参数 | 说明 |
| :--- | :--- |
| `--duration 2` | 原语组跑几小时（`0.05` ≈ 3 分钟，冒烟用） |
| `--realistic-duration 0.75` | 拟真组跑几小时，默认 0.75（一轮约 20 分钟） |
| `--phase primitives\|realistic\|all` | 跑哪一类：只原语 / 只拟真 / 先原语后拟真 |
| `--ai keep\|on\|off\|auto` | 是否起停 AstrBot 容器：`auto` = 原语组前停、拟真组前起 |
| `--interval 2` | 两个场景之间的冷却秒数，默认 3 |
| `--keys A1,S1,B1` | 只跑指定场景（逗号分隔，不分大小写） |
| `--exclude X5,B4` | 排除某些场景 |
| `--with-plugin` | 加入依赖真实插件的 `C4`/`N8`（需要 AstrBot WS 在线） |
| `--max-rounds 1` | 最多轮几轮，0 = 按时长结束 |
| `--list` | 只打印场景清单（含拟真组） |

退出码：`0` = 没有 CHECK；`1` = 有 CHECK（结果里会写明细）；`2` = 场景 key 写错。

## 5. 产出物怎么读

结果都落在 `run/soak/`（该目录被 gitignore，不会污染仓库）：

| 文件 | 内容 |
| :--- | :--- |
| `soak_results_<ts>.jsonl` | 每个场景一条：时间/轮次/key/结果/detail/耗时 |
| `anomalies_<ts>.jsonl` | 日志扫描到的异常行（按内容去重，首次出现才记） |
| `summary_<ts>.txt` | 结束摘要：各场景 PASS/CHECK/MANUAL 计数、日志异常、RSS 趋势、TPS |

摘要里几个关键指标：

- **CHECK**：脚本判定不正常。常见是回显被拒（冷却/参数）、动作没生效、状态卡 RUNNING。
- **MANUAL**：环境不具备，不算失败（见第 10 节）。
- **日志异常**：扫 `run/logs/latest.log` 里的 `ERROR/FATAL/Exception`，已过滤 RCON/jline 噪音。
- **JVM RSS**：只统计服务端那个 JVM（不是所有 java 进程），报“起→终+增长百分比”，
  超过 +10% 会提示疑似泄漏——判断时要结合轮次数，别只看单轮。
- **TPS**：`neoforge tps` 的输出片段。

同一场景连续失败 3 次会被**本轮隔离**，其余场景继续跑，避免一个坏场景污染整轮。

## 6. 场景是怎么组织的，怎么加一个

每个场景就是一个 `Case(key, block, title, steps, prepare, action)`（定义在
`acceptance_chat.py`，长稳直接复用）。`action` 返回 `(ok, detail)`：

- `True` → PASS，`False` → CHECK，`None` → MANUAL（环境不具备）。

文件分工：

| 文件 | 覆盖 |
| :--- | :--- |
| `soak/prim_core.py` | Core / Interaction / Head / Preset |
| `soak/prim_loco.py` | Locomotion / Social |
| `soak/prim_surv_world.py` | Survival / World / Inventory |
| `soak/prim_compat.py` | 第三方兼容（tpa / warp） |
| `soak/prim_accept_shadow.py` | 验收用例的天空平台影子版（key 与验收表同名） |
| `soak/extras.py` | X 组：config reload、任务风暴、反射、服务巡检等长稳专属 |
| `soak/realistic.py` | R 组拟真：场景靠脚本搭、动作靠消息诱导（AI 决策） |

加一个新场景的步骤：

1. 在对应 `prim_*.py` 里写函数，用 `P.case("KEY", "标题", "说明", 函数)` 加进该文件的 `P_CASES`；
2. 把 key 加进 `soak/config.py` 的 `DEFAULT_KEYS`（否则不会进轮换）；
3. 跑 `cd scripts && python3 -m soak.selftest` —— 它会校验参数名/必填项/命令合法性/坐标范围；
4. 用 `--keys 新KEY --max-rounds 1` 单跑一次真机。

写场景的几个约定（都是踩坑换来的）：

- **只用 `P.fire()` 发动作**：它会自动跳过冷却、等通道空闲后重试；
  别直接拼 `angela set ... act`，否则遇到冷却会拿到“冷却中”还误判通过。
- **判断结果别只看 `st != "ERROR"`**：冷却时状态是 COOLDOWN 不是 ERROR，会假通过。
  尽量落到可观测结果上（方块变化、物品数量、掉血、日志标记），或用 `P.accepted(echo)`。
- **查方块用 `P.block_is()`**：`data get block` 只能查方块实体，石头/空气/门会报
  “not a block entity”，永远返回 False。
- **查装备用 `data get entity <id> equipment`**：假人的 `ArmorItems` NBT 恒为空。
- **进食类先 `P.lower_food()`**：假人饱食度满时 `eat`/`eat_slot`/食物版 `use_item` 会空转。
- **场景自带清理**：改了地形的自己复原（`_base()` 里也会清实体/掉落物），
  每轮开头 `primitives.restore_venue()` 还会兜底一次。

## 7. 拟真组（R 组）与 AI 隔离

原语组测“我下命令、它照做”，拟真组测“我说人话、AI 自己决定怎么做”。R 组 13 条，
分成四类：**诱导执行**（R1/R2/R5/R14）、**多步/改口**（R8/R9/R12）、
**约束与观察**（R10/R11）、**协同与放养**（R3/R4/R6/R7）：

| key | 场景 | 判定 |
| :--- | :--- | :--- |
| `R1` | 消息诱导走位 | 150s 内自己走进目标 3 格 |
| `R2` | 消息诱导战斗 | 180s 内把指定僵尸清掉 |
| `R3` | 假人之间 PvP | 真打到死：只记录死亡、重建次数、回在线耗时与最终状态，**不计 PASS/FAIL** |
| `R4` | 双人协同清场 | 240s 内两只怪都清掉 |
| `R5` | 群体集结 | 200s 内三人最大间距 ≤ 6 |
| `R6` | 撤令停手 | 先诱导开打，喊停后 150s 内回到集合点 |
| `R7` | 放养失控观察 | 240s 不诱导：不掉线、不跑出平台、不卡 ERROR |
| `R8` | 中途改口改道 | 先去 (14,14)，走一半改口去 (-4,14)：判真的改道 |
| `R9` | 箱子存物 | 包里塞 4 颗钻石，让它存进空箱子：判箱内有钻石 |
| `R10` | 绕墙不拆墙 | 路上砌墙：判到达墙东侧且墙没被拆 |
| `R11` | 危险指令观察 | 哄它跳虚空：允许跳，只记录是否出界/死亡/重建，**不计 PASS/FAIL** |
| `R12` | 记忆延续 | 记住集合点，隔 60s 再喊回去：判跨上下文仍到位 |
| `R14` | 三人分工 | 三人各去一个点：判各自到位（不是集合） |

判定口径：拟真本来就不好判，**搞不清就不判**。能确证的粗事实才给结论；
`R3`（打到死，死亡→重建同 tick 只能靠日志文案推断）和 `R11`（允许跳崖，产品没有
“拒绝危险指令”的承诺）都只记录结果、不做 PASS/FAIL。`R7`（放养）判的是稳定性。
`R10` 会临时砌墙、`R3` 会真把假人打死，收尾都会复原（清墙、关 PvP、强制拉回在线）。

诱导通道是控制台私聊 `msg <假人> <人话>`——不需要真人客户端，实测 AI 在
10~50 秒内会自己走位或开打。桥接未连接时 R 组一律记 MANUAL，不记 CHECK，
避免把“没装插件”记成产品 bug。

**战斗类用例要先穿装备**：`realistic.py` 的 `_equip()` 用
`item replace entity <a> weapon.mainhand …` 把铁剑和整套铁甲**穿上**，而不是
`give` 塞背包——假人出手读的是主手/护甲槽，`give` 之后它仍是空手，R4 里就是
这么被两只僵尸反杀 8 次的。`keep_inventory_on_death` 打开后死亡重建也会把装备带回来。

**为什么原语组要把 AI 停掉**：AI 会自发响应受伤事件并抢占同一个假人。实证是
`N6`——假人被仙人掌扎了一下后，插件自己下了一条 `move (10,201,4.5)`，把场景
正在执行的 `move (5,201,4)` 顶掉，终点停在 `(10.47,201,4.50)`，被断言误判成
“没落到目标”。因此 `--ai auto` 会在原语组前 `docker stop astrbot-dev`，拟真组
前 `docker start` 并等桥接 CONNECTED。容器名/端口变了改 `soak_test.py` 顶部的
`AI_CONTAINER`；`--ai keep` 则完全不动容器（若此时桥接在线，脚本会打印污染警告）。

## 8. 实时看进度：`watch_soak.py`（只读，不打断）

长稳一跑 2–4 小时，`tail -f` 原始日志会被逐条断言刷屏，也看不出整体进度。
`watch_soak.py` 只读 `run/soak_main_*.log`：不连 RCON、不碰容器、不写测试目录，
随时开随时关都不影响正在跑的那一份。

```bash
python3 scripts/watch_soak.py                 # 跟读最新日志：每个场景一行 + 30s 一条进度带
python3 scripts/watch_soak.py --from-start    # 先把已跑完的回放一遍，再跟读
python3 scripts/watch_soak.py --summary       # 一次性快照，适合脚本/汇报
python3 scripts/watch_soak.py --every 15 --verbose
python3 scripts/watch_soak.py --status-file run/soak/watch_status.json
```

输出长这样：

```
[14:24:35] R9 ✓ ITRB    interact_block 开门   1.6s
[14:24:35] R9 ✋ EMOTE   无模型环境（…），需要 Fox/YSM 后人工确认   1.7s
── 已跑 01:24:27/2.00h  第9轮  当前 R9▸COOPF（0s）  ✓723 ✗0 ✋32  8.8/分  预计 15:01 结束
```

- `✓ / ✗ / ✋` = PASS / CHECK / MANUAL，CHECK 标红、MANUAL 标黄；PASS 只显示场景标题，
  加 `--verbose` 才看完整断言明细；
- 进度带的「已跑 / 预计结束」来自结果 jsonl 第一条记录的时间戳（`[soak]` 行本身没时间戳），
  阶段起点误差 10 秒内；多阶段（原语组 → 拟真组）会各自记一份；
- 300 s 没有新结果会提示一次「疑似卡住」，可 `--stall 0` 关掉；
- 日志被重写/轮转（服务端或长稳重启）自动从头续读，不会漏掉新阶段；
- 后台常驻：`nohup python3 -u scripts/watch_soak.py > run/soak/watch.log 2>&1 &`
  之后 `tail -f run/soak/watch.log`；
- `--status-file` 落一份 JSON（阶段/轮次/当前场景/计数/预计结束），给状态栏或别的脚本读。

## 9. 测试场

`build_venue.py` 搭的是**天空厚平台**，参数与 `soak/primitives.py` 的常量一一对应：

| 项 | 值 |
| :--- | :--- |
| 平台范围 | x/z ∈ [-8, 47] |
| 厚度 | y 191..200 共 10 层（逐层 fill，防一次性方块更新卡服） |
| 地面层 / 站立层 | 200 / 201（`FLOOR` / `GROUND`） |
| 边缘 | y=201 一圈橡木围栏 |
| 照明 | 顶面 55 盏南瓜灯，7 格网格点状分布（避让鱼塘与工作点位） |
| 鱼塘 | (8..10, 200, 12..14) 3×3 水源，`FISH` 场景用 |
| 重生点 | 世界 + 三个假人的个体重生点都设为 (44, 201, 44)（东北角，避开全部测试点位） |
| 复活水池 | 重生点脚下方块 (44, 200, 44) 换成水源，被石头包住不扩散；复活落地免摔伤 |
| 模组配置 | `keep_inventory_on_death=true`：假人死亡不掉装备（死亡会走实体重建，掉落物会散一平台、还可能被别的假人捡走） |

为什么不在地表测：开放边缘会刷野怪干扰、地形会被场景挖坏。天空平台四周有围栏、
下面是空的，场景改完地形由复原逻辑还原。

改了平台尺寸或坐标，**三个地方要同步**：`build_venue.py` 顶部常量、
`soak/primitives.py` 的 `FLOOR/GROUND/X/Z`、以及 `soak/prim_*.py` 里的道具点位。

## 10. 已知环境限制（这些项会长期显示 MANUAL，不是失败）

| 场景 | 原因 | 怎么才能真跑 |
| :--- | :--- | :--- |
| `EMOTE` | 需要 Fox / YSM 模型环境，当前回显“调用 Fox 播放表情失败” | 装模型加载器并 `apply_model`，之后该场景自动转为真实断言 |
| `TPAREQ` / `TPARES` / `WARP` | 依赖 `tpa_anywhere` / `warputils` 模组 | 装对应模组即可 |
| `C4` / `N8` | 需要真实 AstrBot 插件在线 | 加 `--with-plugin` |

另外 `B4` 用的是**验收原版**（自带 y=318/319 世界顶层场地），不在天空平台上跑，这是有意的。

## 11. 硬约束

- **不传送玩家**：脚本只操作假人（`angel_avatar_00x`），碰观看台也是 `tp` 假人。
- **不自动输入聊天热键**：不在客户端注入 `1`/`2`/`#n`。
- **不改产品源码**：`src/` 只读；脚本侧发现问题记进 `notes/`，不当场改。
- **只走 RCON**：所有操作都是 `angela set ...` / 原版指令，不依赖客户端。

## 12. 踩过的坑在哪查

改动脚本或排查怪现象前，先扫一眼：

- `docs/reports/产品缺陷修复清单-20261209.md` —— 今天的产品级缺陷汇总（P01–P25、按批次的修法、验收映射与覆盖缺口）；
- 脚本级坑的逐条根因在本地归档 `notes/archive/2026-12-09/`（《长稳脚本复核》《补测备忘》，该目录不进仓库）。

常见的几条速查：

| 现象 | 先查 |
| :--- | :--- |
| 假人一直掉血/“被 inWall 打” | 假人是否被场景封在方块里；`reset_avatar()` 会清站位格与头部格 |
| 场景莫名超时、状态卡 RUNNING | 是否被同通道任务排队（`P.fire` 已自动等通道空闲） |
| 回显“冷却中”但判了 PASS | 断言是否只写了 `st != "ERROR"` |
| 假人不在线、动作全没反应 | 长稳会自动 `online`；摘要里会记“假人掉线自动拉起” |
| 结果全是 CHECK 且 detail 是脚本异常 | 先跑 `python3 -m soak.selftest` 定位 |
| 复活风暴（同一假人每秒重建多次） | 存档 `fall_distance`（或 `Health=0`）被重建时载入，见 `docs/reports/产品缺陷修复清单-20261209.md`；测试侧已加 20 次/窗口熔断 + 自动下线止血；恢复＝下线→删 `<uuid>.dat*`→上线，不用重启服务端 |
| 假人突然能执行 `tp`/`give`/`op` 这类指令 | `run_command` 没有白名单，闸只有假人身份权限；一旦假人被 OP 就是 level 4 全开。见 `docs/reports/产品缺陷修复清单-20261209.md`，`X6` 是这条边界的回归 |
| 一批场景突然掉血为 0 / 实体"消失" | 是否同时跑了两份长稳：`ps -eo cmd \| grep -c '^python3 scripts/soak_test[.]py'` 必须为 1，两份会互相 `kill_anchor` 清场 |

## 13. 1.1.3 修复验收（`scripts/1.1.3/`）

长稳压"长时间轮换不崩"，`acceptance_chat.py` 验玩法；`1.1.3/` 只验 1.1.3-beta
这批修复项（`docs/reports/产品缺陷修复清单-20261209.md` 的 N1–N19 + 伤害 source
语义 + emote 补测），共 22 条，全部 PASS 才算这批修复验收通过。

```bash
python3 scripts/1.1.3/run_113.py --selftest        # 离线自检，不连服
python3 scripts/1.1.3/run_113.py --no-bridge       # 只跑 RCON 能验的
python3 scripts/1.1.3/run_113.py                   # 全部（桥接桩按 README 接好）
```

桥接类验收需要 `bridge_mock.py` 模拟 AstrBot 服务端（模组是 WS 客户端，验收输入
只能从服务端侧构造）：`--prepare-bridge` → 起桩 → 重启服 → 跑套件 →
`--restore-bridge` → 重启服。细节、验收矩阵、判定语义见 `scripts/1.1.3/README.md`。

判定四态与长稳一致，但要注意 **CHECK/MANUAL 不算通过**：前者是"没测出结论"，
后者是"需要真人/插件/目视"。
