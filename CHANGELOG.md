# Changelog

## [1.1.2-beta] - 2026-12-08

### English

> Changes in `1.1.2-beta` compared to `1.1.1-beta` (backward-compatible with existing AstrBot plugins; adapt the new `task_finished` and `kill_player` events on the plugin side to enable `follow` timeout wake-ups and player-kill reactions).

#### New Features
- **Playful Attack Primitive: `kill_aura` (`0x36`, `InteractionCapabilities`, `AngelNetwork`, `KillAuraVisualRenderer`, `BehaviorConfig`, `AngelConfigScreen`)**:
  - Inspired by Bilibili creator **月影Yancie**: shouts `rua～杀～戮～光～环～` in chat, then spins rapidly while simulating a left-click auto-clicker swinging indiscriminately at mobs within vanilla melee reach (default `75.0 °/tick` spin speed, `1`-tick click interval, `0.5×` damage scale, no teammate friendly-fire, respects `enable_pvp`).
  - Automatically chases nearby valid targets within 16 blocks via `PathFollower` while maintaining continuous spin, and spins in place when no target is around.
  - Added S2C `KillAuraVisualPayload` + client-side `KillAuraVisualRenderer` to lock head/body rotation smoothly with `partialTick` (eliminating vanilla `tickHeadTurn` lag and ±180° jitter) and render a pure-visual `0.2`-block hover offset without affecting server physics, hitboxes, pathfinding, or combat checks.
  - Strictly obeys modern Minecraft weapon attack cooldowns (empty swings also reset the attack ticker, clears opening full-charge and jump-crit `fallDistance`, and scales damage via `LivingDamageEvent.Pre`) — playful rather than lethal.
  - Exposed `kill_aura_spin_speed` (`15..165`, default `75`), `kill_aura_click_interval_ticks` (`1..10`, default `1`), and `kill_aura_damage_scale` (`0.1..1.0`, default `0.5`) in global `behavior.yml`, per-avatar `overrides.json`, and the in-game `AngelConfigScreen` GUI (still overridable per action call).
- **Standalone Shield-Blocking Primitive: `shield_block` (`0x54`, `SurvivalCapabilities`)**:
  - Dedicated `HAND`-channel primitive (lighter than `use_item`) that auto-equips a shield to the offhand, raises it continuously, and tracks an optional `target` with smooth flat aim (defensive lookup ignores `enable_pvp` and retries after axe cooldown).
  - Supports `duration_ticks` (`10..200`, default `60`) and `stop_on_hit` (default `false`, exits early when a hit is blocked, shield enters cooldown, or the avatar takes damage).
- **Enriched `death` Metadata & `kill_player` Event (`GameEventForwarder`)**:
  - Enriched avatar self-death (`death`) events with `damage_source`, `killer_name`, `killer_type`, `killer_is_player`, `killer_is_avatar`, and `killed_by_player` (no global death broadcast to avoid noise).
  - Added a dedicated `kill_player` event emitted to the killer avatar whenever it kills a player or another avatar (`victim_name`, `victim_id`, `victim_is_avatar`, `message`, `damage_source`, `weapon`).
- **Direct `/msg` (`/tell`, `/w`, `/teammsg`) Reception (`AngelFakePlayer`)**:
  - Overrode `AngelFakePlayer.sendChatMessage` to capture `ChatType.MSG_COMMAND_INCOMING` and `TEAM_MSG_COMMAND_INCOMING` and forward them as targeted `chat` game events (`channel="whisper"` / `"team"`), fixing avatars not receiving vanilla `/msg` whispers.
- **Unified Opt-In Task Finish Event (`task_finished`)**:
  - Added `TaskFinishListener` and default-silent hooks (`CapabilityHandler.shouldNotifyOnFinish` / `buildFinishEventData`), unified in `RuntimeContext` to emit `task_finished` game events via `BridgeManager.sendGameEvent` only for opt-in capabilities/outcomes.
  - Enabled `task_finished` reporting for `follow` natural timeout endings (`duration_ticks` expiry and external `timeout_ticks`/`end_time` expiry), attaching `target`, `duration_ticks`, `finish_cause="timeout"`, and a readable `text` prompt so the avatar can decide whether to keep following; manual stops and preemptions remain silent.

#### Performance & Stability
- **Hybrid Repair-A\* 3D Pathfinding Upgrade (`LocalAStarPathfinder`, `LocomotionCapabilities`)**:
  - Replaced boxed `HashMap<Long, Double>` / `PriorityQueue<Node>` with a `ThreadLocal` flat-array workspace (`stamp` O(1) reset), primitive binary min-heap, and 3D Octile heuristic (~5× faster under multi-avatar concurrency with near-zero GC).
  - Added D\*-inspired lookahead waypoint validation (`findFirstBlockedWaypoint`, `allowBridge`-aware), small-window local obstacle repair (`repairPathAsync`, preserving rejoin anchors and falling back to full replan when locally unsolvable), and moving-target tail appending (`appendGoalTailAsync`), cutting main-thread voxel snapshot scanning by 50–70%.
  - Hardened edge cases: start-anchored snapshot clamping for long spans (>56 horizontal / >24 vertical) with top-of-world sky clearance (`getMaxY() + 2`), O(1) `closedStamp` deduplication in the min-heap, lookahead diagonal `CELL_DANGER` + `isLoaded` guards (also rejecting diagonal up/down corner-cutting), adjacent-danger buffer penalty (`+2.5`) plus tighter corner waypoint advance (`0.35` blocks) to avoid cactus grazing, multi-block drop mid-air obstacle checks, direct-step validation for local patch splicing, forward waypoint alignment on async completion, complete sneak reset across `PathFollower` and all chase/combat/pickup handlers (`FollowHandler`, `AttackHandler`, `KiteHandler`, `FrenzyAttackHandler`, `PickupItemHandler`), and clean state/future cancellation on empty replans, stuck failure, or `WanderHandler` leg switches.
- **Precision vs. Fuzzy Movement & Accurate Multi-Tick Failure Reporting (`Task`, `RuntimeContext`, `LocomotionCapabilities`, `GameInteractionHelper`)**:
  - Added optional `coord_mode` (`"ground"` default | `"fuzzy"`) and `tolerance` (`0.5..16`, default `2.0`) to `move` and `sneak_move`: `"ground"` automatically resolves block collision-shape top height (full blocks, slabs, farmland, carpets, etc., centering integer X/Z for both ground-block and feet-air inputs without snapping airborne unreachable targets), elevates non-full solid pathfinding goals to the standable air cell above (`resolvePathfindGoal`), and compares `footBlocked` against actual collision-box top height so standing on slabs never triggers false obstacle jumps; `"fuzzy"` uses 3D radius `tolerance`.
  - Fixed unreachable overhead-target blind jumping (`stepUpWaypoint` restricted to reachable 1-block step-ups) and prevented in-place gravity bounce (`dy`) from resetting the stuck counter (`hasMoveProgressed`), ensuring unreachable sealed-cavity targets reliably report `FAILED` within 40 ticks.
  - Added `Task.markFailed(String reason)` / `clearFailure()` so multi-tick handlers can explicitly report `FAILED` with a concrete reason and update `CapabilityEntry.lastError`; `MoveHandler` (stuck for 40 ticks) and `JumpHandler` (timeout) now report `FAILED` with current coordinates/phase instead of misreporting `COMPLETED`, fixing LLM retry loops, while `WanderHandler` clears single-leg stuck markers on new legs.
  - Enforced same-dimension matching in `GameInteractionHelper.findEntity` and fast-failed `FollowHandler` within `FAST_MISSING_TICKS = 20` (1s) when the followed player goes offline or changes dimension (`MAX_MISSING_TICKS = 60` / 3s for non-player entities), releasing the `LOCOMOTION` channel promptly.
  - Added `DEBUG` task lifecycle logs (enqueue, start, complete, fail) for non-`IDLE` channels in `RuntimeContext`.
- **Follow Telemetry Backoff (`TelemetryCollectors`)**:
  - Quantized `active_targets` (`pos`, `dist`, `dy`) in `runtime` telemetry to `0.5`-block increments so minor entity jitter no longer prevents exponential telemetry backoff.

#### Documentation
- Rewrote `docs/MOD_DESCRIPTION.md` (bilingual, gameplay-focused), removed hardcoded capability counts across active docs, added acknowledgements for **Alan Becker** (*Animation vs. Minecraft*) and **月影Yancie**, replaced the README disclaimer with a top-placed **Related Projects & Implementation Notes** section linking to `docs/RELATED_PROJECTS.md`, and archived the pathfinding benchmark & loop postmortem reports.

---

### 中文

> `1.1.2-beta` 相对 `1.1.1-beta` 的版本差异（向下兼容现有 AstrBot 插件；如需启用 `follow` 超时唤醒与击杀玩家互动，插件侧适配新增的 `task_finished` 与 `kill_player` 事件即可）。

#### 新增功能
- **新增整活攻击原语 `kill_aura`（杀戮光环，`0x36`，`InteractionCapabilities` / `AngelNetwork` / `KillAuraVisualRenderer` / `BehaviorConfig` / `AngelConfigScreen`）**：
  - 灵感来自 B 站 UP 主 **月影Yancie**：发动前会在公屏自动大喊 `rua～杀～戮～光～环～`，随后高速旋转并模拟鼠标连点左键（默认转速 `75.0 °/tick`、每 `1` tick 点一次、伤害倍率 `0.5×`），无差别攻击原版近战触及范围内的周围生物（不误伤队友假人、遵循 `enable_pvp`）。
  - 16 格内存在可攻击目标时通过 `PathFollower` 自动追击贴近并保持边追边转；无目标或已贴近时原地转圈。
  - 新增 S2C `KillAuraVisualPayload` 与客户端 `KillAuraVisualRenderer`，使用 `partialTick` 连续锁定头身同步旋转（根治原版客户端 `tickHeadTurn` 滞后与跨 ±180° 抖动），并在纯视觉层抬升 `0.2` 格营造“悬浮光环”感，零影响服务端物理、碰撞箱、寻路与攻击判定。
  - 严格遵循高版本武器攻击冷却 CD 结算（挥空同样重置冷却、发动时重置起手满蓄力、攻击前清空下落暴击 `fallDistance`，并通过 `LivingDamageEvent.Pre` 按倍率缩放每刀伤害），偏向娱乐整活而非高伤害秒杀。
  - 将 `kill_aura_spin_speed`（转速 `15..165`，默认 `75`）、`kill_aura_click_interval_ticks`（点击间隔 `1..10`，默认 `1`）与 `kill_aura_damage_scale`（伤害倍率 `0.1..1.0`，默认 `0.5`）接入全局 `behavior.yml`、单假人 `overrides.json` 与游戏内 `AngelConfigScreen` 配置 GUI（单次调用参数仍可临时覆盖）。
- **新增独立举盾原语 `shield_block`（`0x54`，`SurvivalCapabilities`）**：
  - 独立的 `HAND` 通道原语（相比通用的 `use_item` 更轻量），自动将背包盾牌装备到副手并持续举盾，支持可选 `target` 平视平滑瞄准锁定（防御性追踪不受 `enable_pvp` 限制，破盾冷却后自动重举）。
  - 支持 `duration_ticks`（持续时间 `10..200`，默认 `60`）与 `stop_on_hit`（默认 `false`，开启后挡住攻击、盾牌进入冷却或受击时提前结束）。
- **完善死亡事件元信息与新增 `kill_player` 击杀上报（`GameEventForwarder`）**：
  - 为假人自身死亡（`death`）事件补充 `damage_source`、`killer_name`、`killer_type`、`killer_is_player`、`killer_is_avatar`、`killed_by_player` 等结构化击杀来源字段（不广播无关的世界死亡消息，避免刷屏）。
  - 假人击杀玩家或其他假人时，向击杀者假人单独上报 `kill_player` 事件（含 `victim_name`、`victim_id`、`victim_is_avatar`、`message`、`damage_source`、`weapon`），提升对战互动性。
- **支持接收原版 `/msg`（`/tell` / `/w` / `/teammsg`）私聊消息（`AngelFakePlayer`）**：
  - 重写 `AngelFakePlayer.sendChatMessage`，捕获 `ChatType.MSG_COMMAND_INCOMING` 与 `TEAM_MSG_COMMAND_INCOMING` 并定向转发为 `chat` 游戏事件（`channel="whisper"` / `"team"`），修复真人通过 `/msg` 私聊假人时假人收不到消息的问题。
- **统一任务结束事件接口（`task_finished`）**：
  - 新增 `TaskFinishListener` 与默认静默钩子（`CapabilityHandler.shouldNotifyOnFinish` / `buildFinishEventData`），在 `RuntimeContext` 统一收口任务终态，仅对显式接入的能力/终态通过 `BridgeManager.sendGameEvent(..., "task_finished", data)` 主动上报（其余任务默认静默，仅写入 `done_task_q`）。
  - 为 `follow` 的自然超时结束（`duration_ticks` 到期与外部 `timeout_ticks` / `end_time` 超时）启用 `task_finished` 主动通知（附带 `target`、`duration_ticks`、`finish_cause="timeout"` 与 `text` 提示），让假人自行决定是否继续跟随；手动停止或被抢占保持静默。

#### 性能与稳定性优化
- **混合增量 3D 寻路升级（Hybrid Repair-A\*，`LocalAStarPathfinder` / `LocomotionCapabilities`）**：
  - 将 `HashMap<Long, Double>` 与 `PriorityQueue<Node>` 替换为 `ThreadLocal` 扁平数组工作区（`stamp` O(1) 复位）+ 原生二叉最小堆 + 3D Octile 启发式，多假人并发算路提速约 5× 且大幅降低 GC。
  - 吸收 D\*“局部感知 + 增量修复”思路，在 `MoveHandler` / `PathFollower` 中接入前瞻路点校验（`findFirstBlockedWaypoint`，兼容 `allowBridge` 搭桥/垫脚）、遇动态障碍小窗局部拼接绕障（`repairPathAsync`，保留回归锚点并在局部无解时退化全图）与追击目标尾部续接（`appendGoalTailAsync`），主线程体素快照扫描量降低 50%~70%。
  - 边界加固：超距快照改为以起点为锚点向目标截取并留出建筑上限天空余量（`getMaxY() + 2`）、最小堆补充 `closedStamp` O(1) 闭集去重、前瞻对角校验补齐 `CELL_DANGER` 与 `isLoaded` 守卫（同时禁止斜向上/斜向下切角）、邻近仙人掌/岩浆等危险格增加安全缓冲代价（`+2.5`）并将拐角路点推进半径收紧至 `0.35` 格防擦伤、多格下落逐层检查中段阻挡、局部拼接末步校验防切角、异步回包自动对齐前向路点、全量补齐 `PathFollower` 与所有追击/战斗/拾取处理器（`FollowHandler`、`AttackHandler`、`KiteHandler`、`FrenzyAttackHandler`、`PickupItemHandler`）的潜行复位与 `onCancel`，并在全图无解、卡死失败或 `WanderHandler` 换段时彻底清理旧路点与在途异步任务。
- **精准/模糊移动坐标模式与多 tick 失败精准上报（`Task` / `RuntimeContext` / `LocomotionCapabilities` / `GameInteractionHelper`）**：
  - 为 `move` / `sneak_move` 新增可选参数 `coord_mode`（默认 `"ground"` 地面方块精准坐标，可选 `"fuzzy"` 模糊区域坐标）与 `tolerance`（误差半径 `0.5..16`，默认 `2.0`）：`ground` 模式自动读取地面方块碰撞箱顶面作为站立高度（支持完整方块、半砖、农田、地毯等，地面方块与脚部空气整数坐标均自动居中且不向下吸附悬空不可达目标）、通过 `resolvePathfindGoal` 将非完整实心方块顶面寻路目标自动提升至上方可站立空气格、并改为按碰撞箱顶面高度判定 `footBlocked` 避免站在半砖上误起跳，配合严格落脚判定（水平 `≤ 0.35`、垂直 `≤ 0.45`）；`fuzzy` 模式按 3D 球半径判定到达。
  - 修复高空不可达目标原地盲跳（`stepUpWaypoint` 仅限可一步跨上的 1 格台阶）与普通重力原地起跳/下落反复清零卡死计数的问题（`hasMoveProgressed`），确保封闭空腔高空目标在 40 tick 内稳定报 `FAILED`。
  - 为 `Task` 新增 `markFailed(String reason)` / `clearFailure()`，`MoveHandler` 卡死满 40 tick 与 `JumpHandler` 超时中止改为上报 `FAILED` 与当前坐标/阶段，彻底消除“原地卡死却误报 `completed` 诱发 LLM 死循环重试”的问题；`WanderHandler` 单段遇阻换点时自动清除失败标记。
  - 在 `GameInteractionHelper.findEntity` 强制同维度匹配，并为 `FollowHandler` 新增玩家离线/跨维度快速释放上限（`FAST_MISSING_TICKS = 20`，约 1 秒；普通生物走远 `MAX_MISSING_TICKS = 60`，约 3 秒），目标离线或跨维度后迅速报 `FAILED` 并释放 `LOCOMOTION` 通道。
  - 在 `RuntimeContext` 中为非 `IDLE` 通道补充入队、启动、完成与失败的 `DEBUG` 日志。
- **跟随遥测退避优化（`TelemetryCollectors`）**：
  - 将 `runtime` 遥测中 `active_targets` 的 `pos`、`dist`、`dy` 改为 `0.5` 格量化，避免目标微小抖动阻止遥测进入指数退避。

#### 文档更新
- 重写双语模组介绍（`docs/MOD_DESCRIPTION.md`）、全面清除活跃文档中的硬编码能力数量、补充对 **Alan Becker（《火柴人 VS 我的世界》）** 与 **月影Yancie** 的致谢、将 `README.md` 免责声明调整为前置「相关项目与实现说明」并新增 `docs/RELATED_PROJECTS.md`，同时归档寻路压测与死循环复盘报告。
