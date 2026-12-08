# Changelog

## [1.1.2-beta] - 2026-12-08

### English

> Changes in `1.1.2-beta` compared to `1.1.1-beta` (backward-compatible with existing AstrBot plugins; adapt the new `task_finished` event on the plugin side to enable `follow` timeout wake-ups).

#### New Features
- **Playful Attack Primitive: `kill_aura` (`0x36`, `InteractionCapabilities`)**:
  - Inspired by Bilibili creator **月影Yancie**: shouts `rua～杀～戮～光～环～` in chat, then spins rapidly in place and simulates a left-click auto-clicker swinging indiscriminately at mobs within vanilla melee reach (default 2-tick interval / 10 CPS, no teammate friendly-fire, respects `enable_pvp`).
  - Strictly obeys modern Minecraft weapon attack cooldowns (empty swings also reset the attack ticker) — not strong, just hilarious.
- **Unified Opt-In Task Finish Event (`task_finished`)**:
  - Added `TaskFinishListener` and default-silent hooks (`CapabilityHandler.shouldNotifyOnFinish` / `buildFinishEventData`), unified in `RuntimeContext` to emit `task_finished` game events via `BridgeManager.sendGameEvent` only for opt-in capabilities/outcomes.
  - Enabled `task_finished` reporting for `follow` natural timeout endings (`duration_ticks` expiry and external `timeout_ticks`/`end_time` expiry), attaching `target`, `duration_ticks`, `finish_cause="timeout"`, and a readable `text` prompt so the avatar can decide whether to keep following; manual stops and preemptions remain silent.

#### Performance & Stability
- **Hybrid Repair-A\* 3D Pathfinding Upgrade (`LocalAStarPathfinder`, `LocomotionCapabilities`)**:
  - Replaced boxed `HashMap<Long, Double>` / `PriorityQueue<Node>` with a `ThreadLocal` flat-array workspace (`stamp` O(1) reset), primitive binary min-heap, and 3D Octile heuristic (~5× faster under multi-avatar concurrency with near-zero GC).
  - Added D\*-inspired lookahead waypoint validation (`findFirstBlockedWaypoint`, `allowBridge`-aware), small-window local obstacle repair (`repairPathAsync`, preserving rejoin anchors and falling back to full replan when locally unsolvable), and moving-target tail appending (`appendGoalTailAsync`), cutting main-thread voxel snapshot scanning by 50–70%.
  - Hardened edge cases: start-anchored snapshot clamping for long spans (>56 horizontal / >24 vertical) with top-of-world sky clearance (`getMaxY() + 2`), O(1) `closedStamp` deduplication in the min-heap, lookahead diagonal `CELL_DANGER` + `isLoaded` guards, multi-block drop mid-air obstacle checks, direct-step validation for local patch splicing, 3D stuck detection (fixing ladder/vertical climb false replans), forward waypoint alignment on async completion, per-tick `PathFollower` sneak reset (fixing permanent 0.08 slow-sneak after cliff edges), and clean state/future cancellation on empty replans, stuck failure, or `WanderHandler` leg switches.
- **Precision vs. Fuzzy Movement & Accurate Multi-Tick Failure Reporting (`Task`, `RuntimeContext`, `LocomotionCapabilities`, `GameInteractionHelper`)**:
  - Added optional `coord_mode` (`"ground"` default | `"fuzzy"`) and `tolerance` (`0.5..16`, default `2.0`) to `move` and `sneak_move`: `"ground"` automatically resolves block collision-shape top height (full blocks, slabs, farmland, etc., plus feet-air compatibility without snapping airborne unreachable targets) with strict arrival checks (`±0.35` H / `±0.45` V), while `"fuzzy"` uses 3D radius `tolerance`.
  - Added `Task.markFailed(String reason)` / `clearFailure()` so multi-tick handlers can explicitly report `FAILED` with a concrete reason and update `CapabilityEntry.lastError`; `MoveHandler` (stuck for 40 ticks) and `JumpHandler` (timeout) now report `FAILED` with current coordinates/phase instead of misreporting `COMPLETED`, fixing LLM retry loops, while `WanderHandler` clears single-leg stuck markers on new legs.
  - Added `MAX_MISSING_TICKS = 200` (10s) to `FollowHandler` and enforced same-dimension matching in `GameInteractionHelper.findEntity` so following an offline or cross-dimension target reliably ends with `FAILED` and releases the `LOCOMOTION` channel.
  - Added `DEBUG` task lifecycle logs (enqueue, start, complete, fail) for non-`IDLE` channels in `RuntimeContext`.
- **Follow Telemetry Backoff (`TelemetryCollectors`)**:
  - Quantized `active_targets` (`pos`, `dist`, `dy`) in `runtime` telemetry to `0.5`-block increments so minor entity jitter no longer prevents exponential telemetry backoff.

#### Documentation
- Rewrote `docs/MOD_DESCRIPTION.md` (bilingual, gameplay-focused), removed hardcoded capability counts across active docs, added acknowledgements for **Alan Becker** (*Animation vs. Minecraft*) and **月影Yancie**, replaced the README disclaimer with a top-placed **Related Projects & Implementation Notes** section linking to `docs/RELATED_PROJECTS.md`, and archived the pathfinding benchmark & loop postmortem reports.

---

### 中文

> `1.1.2-beta` 相对 `1.1.1-beta` 的版本差异（向下兼容现有 AstrBot 插件；如需启用 `follow` 超时唤醒决策，插件侧适配新增的 `task_finished` 事件即可）。

#### 新增功能
- **新增整活攻击原语 `kill_aura`（杀戮光环，`0x36`，`InteractionCapabilities`）**：
  - 灵感来自 B 站 UP 主 **月影Yancie**：发动前会在公屏自动大喊 `rua～杀～戮～光～环～`，随后原地高速转圈并模拟鼠标连点左键（默认每 2 tick 点一次，对多人服负载极低），无差别攻击原版近战触及范围内的周围生物（不误伤队友假人、遵循 `enable_pvp`）。
  - 严格遵循高版本武器攻击冷却 CD 结算（挥空同样重置冷却），连点时 CD 转不出来——不强，但很好玩。
- **统一任务结束事件接口（`task_finished`）**：
  - 新增 `TaskFinishListener` 与默认静默钩子（`CapabilityHandler.shouldNotifyOnFinish` / `buildFinishEventData`），在 `RuntimeContext` 统一收口任务终态，仅对显式接入的能力/终态通过 `BridgeManager.sendGameEvent(..., "task_finished", data)` 主动上报（其余任务默认静默，仅写入 `done_task_q`）。
  - 为 `follow` 的自然超时结束（`duration_ticks` 到期与外部 `timeout_ticks` / `end_time` 超时）启用 `task_finished` 主动通知（附带 `target`、`duration_ticks`、`finish_cause="timeout"` 与 `text` 提示），让假人自行决定是否继续跟随；手动停止或被抢占保持静默。

#### 性能与稳定性优化
- **混合增量 3D 寻路升级（Hybrid Repair-A\*，`LocalAStarPathfinder` / `LocomotionCapabilities`）**：
  - 将 `HashMap<Long, Double>` 与 `PriorityQueue<Node>` 替换为 `ThreadLocal` 扁平数组工作区（`stamp` O(1) 复位）+ 原生二叉最小堆 + 3D Octile 启发式，多假人并发算路提速约 5× 且大幅降低 GC。
  - 吸收 D\*“局部感知 + 增量修复”思路，在 `MoveHandler` / `PathFollower` 中接入前瞻路点校验（`findFirstBlockedWaypoint`，兼容 `allowBridge` 搭桥/垫脚）、遇动态障碍小窗局部拼接绕障（`repairPathAsync`，保留回归锚点并在局部无解时退化全图）与追击目标尾部续接（`appendGoalTailAsync`），主线程体素快照扫描量降低 50%~70%。
  - 边界加固：超距快照改为以起点为锚点向目标截取并留出建筑上限天空余量（`getMaxY() + 2`）、最小堆补充 `closedStamp` O(1) 闭集去重、前瞻对角校验补齐 `CELL_DANGER` 与 `isLoaded` 区块守卫、多格下落逐层检查中段阻挡、局部拼接末步校验防切角、卡死检测升级为 3D 位移、异步回包自动对齐前向路点、`PathFollower` 每 tick 显式复位潜行（修复崖边一次自动潜行后永久 0.08 龟速问题），并在全图无解、卡死失败或 `WanderHandler` 换段时彻底清理旧路点与在途异步任务。
- **精准/模糊移动坐标模式与多 tick 失败精准上报（`Task` / `RuntimeContext` / `LocomotionCapabilities` / `GameInteractionHelper`）**：
  - 为 `move` / `sneak_move` 新增可选参数 `coord_mode`（默认 `"ground"` 地面方块精准坐标，可选 `"fuzzy"` 模糊区域坐标）与 `tolerance`（误差半径 `0.5..16`，默认 `2.0`）：`ground` 模式自动读取地面方块碰撞箱顶面作为站立高度（支持完整方块、半砖、农田等，并兼容脚部空气坐标且不向下吸附悬空不可达目标），配合严格落脚判定（水平 `≤ 0.35`、垂直 `≤ 0.45`）；`fuzzy` 模式按 3D 球半径判定到达。
  - 为 `Task` 新增 `markFailed(String reason)` / `clearFailure()`，`MoveHandler` 卡死满 40 tick 与 `JumpHandler` 超时中止改为上报 `FAILED` 与当前坐标/阶段，彻底消除“原地卡死却误报 `completed` 诱发 LLM 死循环重试”的问题；`WanderHandler` 单段遇阻换点时自动清除失败标记。
  - 为 `FollowHandler` 新增目标丢失上限（`MAX_MISSING_TICKS = 200`，约 10 秒）并在 `GameInteractionHelper.findEntity` 强制同维度匹配，跟随目标离线或跨维度超时后可靠报 `FAILED` 并释放 `LOCOMOTION` 通道。
  - 在 `RuntimeContext` 中为非 `IDLE` 通道补充入队、启动、完成与失败的 `DEBUG` 日志。
- **跟随遥测退避优化（`TelemetryCollectors`）**：
  - 将 `runtime` 遥测中 `active_targets` 的 `pos`、`dist`、`dy` 改为 `0.5` 格量化，避免目标微小抖动阻止遥测进入指数退避。

#### 文档更新
- 重写双语模组介绍（`docs/MOD_DESCRIPTION.md`）、全面清除活跃文档中的硬编码能力数量、补充对 **Alan Becker（《火柴人 VS 我的世界》）** 与 **月影Yancie** 的致谢、将 `README.md` 免责声明调整为前置「相关项目与实现说明」并新增 `docs/RELATED_PROJECTS.md`，同时归档寻路压测与死循环复盘报告。
