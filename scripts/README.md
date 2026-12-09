# scripts/ 目录说明

这个目录放的是**只通过 RCON 驱动服务端**的自动化测试脚本：客户端验收、全量原语长稳、
测试场地搭建。全部纯标准库，不需要 pip 装任何东西。

## 1. 目录里有什么

| 文件 | 用途 | 状态 |
| :--- | :--- | :--- |
| `acceptance_chat.py` | 客户端验收用例 + RCON 客户端 + 日志解析基建 | **被 soak 复用，不要改** |
| `soak_test.py` | 长稳（soak）入口：全量原语轮换压测 | 当前主力 |
| `soak/` | 长稳实现（场景、执行器、监控、离线自检） | 当前主力 |
| `build_venue.py` | 搭建天空厚测试平台（含围栏/照明/鱼塘/重生点） | 一次即可，幂等 |
| `soak_real_plugin.py` | 接真实 AstrBot 插件测响应延迟的稳态压测 | 独立老脚本 |
| `test_server_v02.py` | v0.2 时的全量/分组测试（RCON + Mock WS） | 历史脚本 |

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
```

跑长稳建议挂后台，日志留下来：

```bash
nohup python3 scripts/soak_test.py --duration 2 > run/soak_run.log 2>&1 &
# 中途停：kill -TERM <pid>   （会走优雅收尾，照样出摘要）
```

## 4. 常用参数

| 参数 | 说明 |
| :--- | :--- |
| `--duration 2` | 跑几小时（`0.05` ≈ 3 分钟，冒烟用） |
| `--interval 2` | 两个场景之间的冷却秒数，默认 3 |
| `--keys A1,S1,B1` | 只跑指定场景（逗号分隔，不分大小写） |
| `--exclude X5,B4` | 排除某些场景 |
| `--with-plugin` | 加入依赖真实插件的 `C4`/`N8`（需要 AstrBot WS 在线） |
| `--max-rounds 1` | 最多轮几轮，0 = 按时长结束 |
| `--list` | 只打印场景清单 |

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
- **MANUAL**：环境不具备，不算失败（见第 8 节）。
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

## 7. 测试场

`build_venue.py` 搭的是**天空厚平台**，参数与 `soak/primitives.py` 的常量一一对应：

| 项 | 值 |
| :--- | :--- |
| 平台范围 | x/z ∈ [-8, 47] |
| 厚度 | y 191..200 共 10 层（逐层 fill，防一次性方块更新卡服） |
| 地面层 / 站立层 | 200 / 201（`FLOOR` / `GROUND`） |
| 边缘 | y=201 一圈橡木围栏 |
| 照明 | 顶面 55 盏南瓜灯，7 格网格点状分布（避让鱼塘与工作点位） |
| 鱼塘 | (8..10, 200, 12..14) 3×3 水源，`FISH` 场景用 |
| 重生点 | 世界 + 三个假人的个体重生点都设为 (4, 201, 4) |

为什么不在地表测：开放边缘会刷野怪干扰、地形会被场景挖坏。天空平台四周有围栏、
下面是空的，场景改完地形由复原逻辑还原。

改了平台尺寸或坐标，**三个地方要同步**：`build_venue.py` 顶部常量、
`soak/primitives.py` 的 `FLOOR/GROUND/X/Z`、以及 `soak/prim_*.py` 里的道具点位。

## 8. 已知环境限制（这些项会长期显示 MANUAL，不是失败）

| 场景 | 原因 | 怎么才能真跑 |
| :--- | :--- | :--- |
| `EMOTE` | 需要 Fox / YSM 模型环境，当前回显“调用 Fox 播放表情失败” | 装模型加载器并 `apply_model`，之后该场景自动转为真实断言 |
| `TPAREQ` / `TPARES` / `WARP` | 依赖 `tpa_anywhere` / `warputils` 模组 | 装对应模组即可 |
| `C4` / `N8` | 需要真实 AstrBot 插件在线 | 加 `--with-plugin` |

另外 `B4` 用的是**验收原版**（自带 y=318/319 世界顶层场地），不在天空平台上跑，这是有意的。

## 9. 硬约束

- **不传送玩家**：脚本只操作假人（`angel_avatar_00x`），碰观看台也是 `tp` 假人。
- **不自动输入聊天热键**：不在客户端注入 `1`/`2`/`#n`。
- **不改产品源码**：`src/` 只读；脚本侧发现问题记进 `notes/`，不当场改。
- **只走 RCON**：所有操作都是 `angela set ...` / 原版指令，不依赖客户端。

## 10. 踩过的坑在哪查

改动脚本或排查怪现象前，先扫一眼：

- `notes/长稳脚本复核_2026-12-09.md` —— 15 个脚本级 bug + 3 个产品级发现的根因与修法；
- `notes/补测备忘_1.1.3-beta.md` —— 未覆盖项（emote）与待反馈给开发的问题（伤害事件
  `source` 字段把伤害类型 id 当攻击者名等）。

常见的几条速查：

| 现象 | 先查 |
| :--- | :--- |
| 假人一直掉血/“被 inWall 打” | 假人是否被场景封在方块里；`reset_avatar()` 会清站位格与头部格 |
| 场景莫名超时、状态卡 RUNNING | 是否被同通道任务排队（`P.fire` 已自动等通道空闲） |
| 回显“冷却中”但判了 PASS | 断言是否只写了 `st != "ERROR"` |
| 假人不在线、动作全没反应 | 长稳会自动 `online`；摘要里会记“假人掉线自动拉起” |
| 结果全是 CHECK 且 detail 是脚本异常 | 先跑 `python3 -m soak.selftest` 定位 |
