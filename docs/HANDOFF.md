# AngelAvatar（天使化身）项目接力文档

> 更新时间：2026-12-04  
> 适用对象：接手本项目的下一个 AI 会话或自动化压测 Agent

---

## 1. 仓库与环境现状

- **主仓库**：`/home/supdriver/bluefish/mods`（`main` 分支，基于 `7dfad87` 及本接力文档提交，工作区干净）
- **关联插件仓库（只读沟通）**：`/home/supdriver/bluefish/angel-avatar-plugin`
  - **严格约束**：不要直接修改插件仓库源码；跨端协议与联调需求仅通过 `/home/supdriver/bluefish/angel-avatar-plugin/MOD_SYNC_NOTES.md` 同步。
- **Git 约束**：仅在本地提交（`feat:` / `docs:` / `fix:` / `refactor:` + 中文简明提交信息），除非用户明确要求，不要自动 `git push`。
- **MC / NeoForge 版本**：Minecraft `26.1.2` / NeoForge `26.1.2.130` / Java 25。
- **常用构建与离线验证命令**（需注意：Gradle 构建、`runServer`、`git commit` 需在有写权限/非只读沙盒环境下执行）：
  ```bash
  ./gradlew verifyFramework verifyBridge jar --offline
  ```

---

## 2. 已完成里程碑与当前基线

1. **架构定位与文档对齐**：已从“纯服务端模组”更新为**双端轻量模组**（核心 AI 桥接/假人逻辑在服务端，客户端仅保留轻量 `PlayerNametagMixin` 头顶中文名渲染及 `FoxModelLoader` 联机模型同步）。
2. **v0.1–v0.4 实机与全量回归通过**：
   - Mock WS 全量回归（[scripts/test_server_v02.py](../scripts/test_server_v02.py) A–G 组）：v0.2 `16/16`、v0.3 `5/5` 通过。
   - 客户端实机测试遗留问题（击退、真实跌落伤害、死亡原地复活继承模型、2D 皮肤第二层、中文头顶名、拟真垫高/挖洞/放方块/划船/风筝/分段聊天等）已全部修复并验收。
3. **真实 AstrBot + LongCat2.5 联调（第 3 轮）全过（5/5）**：
   - 打招呼：`5.52s`
   - 动作指令（`jump` + `shift_dance`）：`7.13s`
   - `damage` 事件响应：`7.95s`（`queries=[]`，利用内联 `max_hp` / `food` / `armor` / `nearby`）
   - `damage` 洪峰后 `chat` 抢占：`9.74s`
   - 主动 `query(inventory)` 问答：`7.13s`
   - 空闲阶段 `runtime` / `world_env` 退避恢复正常（排除 `tick` / `day_time` 抖动字段后，12s 内空闲上报由 16+ 次降至 4 次）。
4. **【P0】中程稳态压测（59min / 100 轮）通过（2026-12-04）**：
   - WS 恒连 32/32、零未捕获异常、空闲退避三窗均爬满 1→30s 阶梯、offline/online 与击杀复活 20/20 机制成功；
   - 14 轮 45s 超时全部证实为 LongCat 侧间歇慢响应导致的迟到送达（48.4–135.7s），**零丢消息、零死锁**；
   - `idle_dura_minu` 边界已实录验证（无真实玩家整 120min → 假人一次性 despawn，与代码一致）；
   - 详见 [服务端稳态压测报告-20261204.md](./服务端稳态压测报告-20261204.md)，原始数据 `run/soak_results/soak_20261204_100804.json`。

---

## 3. 核心代码地图

| 模块 | 关键文件 | 职责说明 |
| :--- | :--- | :--- |
| **假人与物理/复活** | `src/main/java/com/angelavatar/mods/entity/AngelFakePlayer.java`<br>`FakeAvatarSpawner.java`<br>`FakeClientConnection.java` | `isClientAuthoritative()=false` 真实重力/跌落、击退包拦截、`die()` 延时重建实体复活并继承 YSM 模型、2D 皮肤 fallback 与 `apply_model` 原地静默刷新 |
| **客户端/静默 Mixin** | `src/main/java/com/angelavatar/mods/mixin/client/PlayerNametagMixin.java`<br>`PlayerListJoinSilenceMixin.java` | 头顶中文 `display_name` 渲染；静默刷新与复活时屏蔽 `joined the game` 公屏广播 |
| **WS 桥接与遥测** | `src/main/java/com/angelavatar/mods/bridge/AvatarBridgeClient.java`<br>`TelemetryScheduler.java`<br>`GameEventForwarder.java`<br>`TelemetryCollectors.java` | v1 协议 WS 通信、断线重连、`damage` 内联上下文、剔除 `tick`/`day_time` 后的空闲退避 |
| **指令与无客户端注入** | `src/main/java/com/angelavatar/mods/command/AngelAvatarCommands.java` | `/angela set <id> ...`、`/angela models [page]`、`/angela debug chat <sender> <msg>`（无客户端 RCON 注入对话） |
| **行为与拟真能力** | `src/main/java/com/angelavatar/mods/capability/modules/*`<br>`RealisticBlockHelper.java` | 平滑转头、矿镐挖掘进度、支撑面放方块、4-tick 穿甲、划船、`kite` 防坠崖与跳劈、长文本分块发言 |

---

## 4. 联调与压测环境速查

- **真实插件 WS**：`ws://127.0.0.1:6199/`，`astrbot_id=ava1`，测试服务端的 `run/config/angelavatar/models.yml` 与 `common.yml` 已预配好对应 token。
- **RCON（无客户端控制）**：`127.0.0.1:25575`，密码见 `run/server.properties`（默认测试配置为 `angelavatar_test`）。
- **无客户端压测规范**：直接参照 [服务端自动化测试指南.md](./服务端自动化测试指南.md)，内含：
  - 第一部分：Mock WS 模组 A–G 组全量回归；
  - 第二部分：真实插件分档压测方案（**短程冒烟 5–10m / 中程稳态 30–60m / 长程耐力 2–8h**）、RCON 注入原语与 `run/logs/latest.log` 延迟锚点。

---

## 5. 待办接力清单（按优先级）

1. **【P0·已完成】中程稳态压测（2026-12-04）**：59min / 100 轮通过，判定与数据见 [服务端稳态压测报告-20261204.md](./服务端稳态压测报告-20261204.md)。
2. **【P0·两段式完成】8h 长程档（2026-12-05）**：
   - **段 1**：09:30:41 起跑，4h44m / 653 轮 **0 业务失败**，14:14:59 被 `Server Watchdog` 强杀（宿主机 swap 7.8G/8G 引发换页停顿，非模组缺陷）→ 详见 §7 与报告 §4；
   - **段 2**：14:55:31 续跑，2h29m / 351 轮 **0 失败**，17:24:33 正常收尾（RCON `stop`、`_SUMMARY.md` 自动生成）；
   - **合计**：1004 有效轮次 / 0 业务失败、200/200 生命周期、41 个退避窗全部爬满 30s、WS 检查 283/285 OK（2 次失败均在崩溃后）；累计有效 **7h13m**，墙钟 7h54m，中断 40m32s；
   - 详见 [服务端长稳压测报告-20261205.md](./服务端长稳压测报告-20261205.md)；**"单段连续 8h"仍缺证据**，需在内存充足窗口按报告 §8 建议重跑一次；
   - 早前 37min 首跑的会话拆除问题已用 `setsid` 解决；插件侧送达缺陷已修复并在本次冒烟 3/3 验证通过（`MOD_SYNC_NOTES.md` `[2026-12-05 09:20]`）。
3. **【P1】第三方模组兼容实测**
   - 验证 `tpa_anywhere`、`warputils`、`curios` 与假人交互/槽位兼容（参考 `docs/客户端测试清单.md`）。
4. **【P2】正式发布收尾与 Post-1.0 规划**
   - ~~模组图标集成~~（已完成：`src/main/resources/icon.png` + `neoforge.mods.toml`，版本已定为 `1.0.0-beta`）。
   - **【挂起 · 后续兼容开发目标】模型加载器迁移至 Yes Steve Model (YSM) 并改为可选依赖**：
     - 背景：已确认源头模型加载器 **Yes Steve Model (YSM)** 已有 `26.1.2` 版本；而本模组核心定位是**动作原语实现**与**高省 token 的环境数据采集**，模型加载属于附属视觉增强能力。
     - 目标：后续详细调研 YSM 与 Fox Model Loader 的机制差异，将前置模组从 `Fox Model Loader: Revival` 切换为 **YSM**（或兼容双端），并将模型加载器前置改造为 **`type="optional"`（软依赖隔离，未安装时优雅降级为 2D 皮肤裸跑）**，同时顺便解决 Modrinth 平台无独立前置跳转的问题。
   - 1.0 之后再排期连续方向性搭路原语（详见 `docs/CLIENT_TEST_NOTES.md`）。

---

## 6. 8h 复跑阻塞与现场状态（2026-12-05 09:20 更新）

- **状态**：8h 长程档**未开始计时**。09:08 按 §6 分离方式启动后，首轮 `greet` 即 150s 无回复，连续 4 次采样 100% 复现，已主动中止（未产生有效数据，仅残留 `run/soak_results/soak_20261205_090836.json` 的 1 轮失败样本）。
- **根因（插件侧，模组无缺陷）**：LLM 把 `mc_action` 动作参数拍平成顶层字段（如 `{"action":"say","text":"..."}`），插件 `_coerce_action_task` 只读 `args` → 参数被静默丢弃；同时新加的兜底用 `angelavatar_say_called`（仅按动作名判定）抑制「已执行。」转发 → 整轮彻底静默。完整证据链与 3 处最小修复建议已写入插件仓库 `MOD_SYNC_NOTES.md` 的 `[2026-12-05 09:20]` 条目。
- **模组侧反证**：RCON 直发 `angela set angel_avatar_001 say act text=隔离测试` → `<天使一号机> 隔离测试` 正常落日志；WS 全程 `CONNECTED`；模组日志零异常。
- **当前现场（保持运行，等待插件侧修复）**：
  - 服务端已 `setsid` 脱离 agent 会话，不受会话拆除影响：MC JVM `PID 774557`（父 gradle `774449` / wrapper `774448`），GameDir `run/`，RCON `127.0.0.1:25575` / `angelavatar_test`；
  - 假人 `angel_avatar_001` 在线且 WS `CONNECTED`，插件侧重启 `astrbot-dev` 后会自动重连，**无需重启服务端**；
  - 关服：RCON 下发 `stop`（或 `kill 774557` 后确认 `run/logs/latest.log` 出现 `All dimensions are saved`）。
- **修复后的复跑步骤**（插件侧回执后执行）：
  ```bash
  cd /home/supdriver/bluefish/mods
  # 1) 确认假人已重连（latest.log 出现「WS 鉴权接入成功」）
  # 2) 分离启动 8h 压测
  setsid nohup python3 -I scripts/soak_real_plugin.py \
      --duration 28800 --idle-dura 0 --stop-at-end \
      > run/soak_results/soak_console_$(date +%Y%m%d_%H%M%S).log 2>&1 &
  # 3) 看首轮是否 ✓（约 30s 内），确认无「150.0s 内无回复」
  ```
- **给下一个会话的提醒**：本轮失败样本**不要**计入 8h 统计；重跑前先跑 2–3 轮冒烟确认 `say` 文案真的落到 `latest.log`，再放 8h。

---

## 7. 长程首段 4h44m 被 Server Watchdog 强杀 + 续跑段（2026-12-05 17:30 收尾）

**结论**：非模组缺陷，是宿主机内存换页把服务端 tick 拖停 60s，被 watchdog 强杀。

- **时间线**：09:30:41 启动 → 前 4h44m 共 653 轮 **0 失败**（WS 恒连、零异常）→ 14:12:50 起单 tick 停摆 → **14:14:59 Server Watchdog 强杀**（`single tick took 60.09 seconds`，gradle `runServer FAILED` exit 1）→ 之后脚本 32 轮 `Connection refused`（RCON 连不上，已及时停止）。
- **证据**：崩溃报告 `run/crash-reports/crash-2026-12-05_14.14.59-server.txt`；JVM 堆 used 397MB / max 1958MB（**非堆泄漏**）；栈停在原版自然刷怪 `ChunkMap.getPlayersCloseForSpawning`（微秒级路径，却卡 60s）；主机 7.6G 内存仅剩 137M、swap 8G 用 7.8G、**无 OOM-killer**；`zcode-cli`（PID 777699，09:36 启动）RSS 2.3G + swap 5.4G，另一实例 1.5G；`run/world` 仅 16M，排除世界膨胀。
- **处置**：两个空闲 `zcode-cli` 于 14:50 自行退出（可用内存回到 4.4G，swap 降至 2.2G）；14:54 重启服务端（`run/logs/server_console_seg2.log`）；14:55:31 启动续跑段 `--duration 9269`（至 17:30 自动 `stop-at-end`），soak PID `803476`。
- **数据落盘**：
  - 段 1：`run/soak_results/soak_20261205_093041.json`（685 轮：653 ok / 32 崩溃后失败）；console `soak_console_20261205_093041.log`；
  - 段 2：`run/soak_results/soak_20261205_145531.json` + `soak_console_seg2_20261205_145531.log`。
- **判定口径**：8h 门槛需按「两段合计 4h44m + 2h29m（有效 7h13m），中间因宿主机内存压力非计划重启一次」表述，不能算作单段连续 8h；报告需单列该环境事件。
- **结果**：段 2 于 17:24:33 正常收尾，服务端 RCON `stop` 干净关服、端口已释放；正式报告 [服务端长稳压测报告-20261205.md](./服务端长稳压测报告-20261205.md) 已产出（含崩溃归因与重跑建议）。
