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
2. **【P0·长程档】8h 压测首跑中止于 37min（2026-12-05 分析完毕，待重跑）**：
   - 中止原因：测试进程组随 agent 会话拆除（非代码缺陷，服务端干净关停），**必须按 [服务端长程压测分析-20261205.md](./服务端长程压测分析-20261205.md) §6 以 `setsid nohup` 脱离会话重跑**；
   - 37min 部分数据已验证插件侧上下文裁剪器成功（cached 峰值 24K vs 801K，延迟 p50 5.9s）；
   - 发现并已同步插件侧一个送达缺陷：LLM 在 `mc_action` 批次省略 `say` 时纯文本回复无送达通道（7/7 失败轮，详见插件仓库 `MOD_SYNC_NOTES.md` `[2026-12-05]` 条目）；
   - 重跑前置：插件侧修复送达缺口后，脚本长程参数已就绪（150s 超时 / `--idle-dura 0` / 食物补给 / 自愈关服 / `_SUMMARY.md` 自动生成）。
3. **【P1】第三方模组兼容实测**
   - 验证 `tpa_anywhere`、`warputils`、`curios` 与假人交互/槽位兼容（参考 `docs/客户端测试清单.md`）。
4. **【P2】正式发布收尾与 Post-1.0 规划**
   - 模组图标集成：待用户提供图片后放置于 `src/main/resources/icon.png` 并检查 `neoforge.mods.toml`。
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

## 7. 长程首跑 5h07m 被 Server Watchdog 强杀 + 续跑段（2026-12-05 14:55 更新）

**结论**：非模组缺陷，是宿主机内存换页把服务端 tick 拖停 60s，被 watchdog 强杀。

- **时间线**：09:30:41 启动 → 前 5h07m 共 653 轮 **0 失败**（WS 恒连、零异常）→ 14:13:59 起单 tick 停摆 → **14:14:59 Server Watchdog 强杀**（`single tick took 60.09 seconds`，gradle `runServer FAILED` exit 1）→ 之后脚本 32 轮 `Connection refused`（RCON 连不上，已及时停止）。
- **证据**：崩溃报告 `run/crash-reports/crash-2026-12-05_14.14.59-server.txt`；JVM 堆 used 397MB / max 1958MB（**非堆泄漏**）；栈停在原版自然刷怪 `ChunkMap.getPlayersCloseForSpawning`（微秒级路径，却卡 60s）；主机 7.6G 内存仅剩 137M、swap 8G 用 7.8G、**无 OOM-killer**；`zcode-cli`（PID 777699，09:36 启动）RSS 2.3G + swap 5.4G，另一实例 1.5G；`run/world` 仅 16M，排除世界膨胀。
- **处置**：两个空闲 `zcode-cli` 于 14:50 自行退出（可用内存回到 4.4G，swap 降至 2.2G）；14:54 重启服务端（`run/logs/server_console_seg2.log`）；14:55:31 启动续跑段 `--duration 9269`（至 17:30 自动 `stop-at-end`），soak PID `803476`。
- **数据落盘**：
  - 段 1：`run/soak_results/soak_20261205_093041.json`（685 轮：653 ok / 32 崩溃后失败）；console `soak_console_20261205_093041.log`；
  - 段 2：`run/soak_results/soak_20261205_145531.json` + `soak_console_seg2_20261205_145531.log`。
- **判定口径**：8h 门槛需按「两段合计 5h07m + 2h35m，中间因宿主机内存压力非计划重启一次」表述，不能算作单段连续 8h；报告需单列该环境事件。
