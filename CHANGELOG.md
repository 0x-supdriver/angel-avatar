# Changelog

All notable changes to **AngelAvatar (天使化身)** are documented in this file.  
Each release provides bilingual notes (**English first, followed by Chinese**) ready for CurseForge and Modrinth.

---

## [1.1.2-beta] - 2026-12-08

### English

> Stability & task-runtime patch following `1.1.1-beta` (fully protocol-compatible with existing AstrBot plugins).

#### Fixes & Improvements
- **Accurate Task Failure Reporting (`Task`, `RuntimeContext`, `LocomotionCapabilities`)**:
  - Added `Task.markFailed(String reason)` / `clearFailure()` so multi-tick handlers can explicitly report business failures (`CompletedTask.Outcome.FAILED` + reason + `CapabilityEntry.lastError`) without breaking the `CapabilityHandler.tick()` interface.
  - Updated `MoveHandler` (stuck after 40 ticks) and `JumpHandler` (exceeding `MAX_JUMP_TICKS`) to report `FAILED` with current coordinates/phase instead of silently returning `COMPLETED`, preventing LLM retry loops caused by "completed but unmoved" state mismatches; `WanderHandler` clears single-leg stuck markers so random wandering stays resilient.
  - Added `MAX_MISSING_TICKS = 200` (10s) to `FollowHandler` so following an offline or cross-dimension player automatically cancels and releases the `LOCOMOTION` channel with a clear `FAILED` reason.
  - Added `DEBUG` task lifecycle logs (enqueue, start, complete, fail) for non-`IDLE` channels in `RuntimeContext` to aid postmortem tracing.
- **Follow Telemetry Backoff (`TelemetryCollectors`)**:
  - Quantized `active_targets` (`pos`, `dist`, `dy`) in `runtime` telemetry to `0.5`-block increments so minor entity jitter no longer blocks exponential telemetry backoff.
- **Hybrid Repair-A\* 3D Pathfinding Upgrade (`LocalAStarPathfinder`, `LocomotionCapabilities`)**:
  - Replaced boxed `HashMap<Long, Double>` / `PriorityQueue<Node>` with a `ThreadLocal` flat-array workspace (`stamp` O(1) reset) and primitive binary min-heap using a 3D Octile heuristic (~5× faster under multi-avatar concurrency with near-zero GC).
  - Adopted D\*-inspired local awareness & incremental repair: lightweight lookahead waypoint validation (`findFirstBlockedWaypoint`) triggers small-window local patch replanning (`repairPathAsync`, falling back to full replan only when the local window has no solution) and moving-target tail appending (`appendGoalTailAsync`) in `PathFollower`, cutting main-thread voxel snapshot scanning by 50–70%.
- **New Playful Attack Primitive: `kill_aura` (`InteractionCapabilities`)**:
  - Added `0x36` `kill_aura` (inspired by Bilibili creator 月影Yancie): spins rapidly in place and simulates a left-click auto-clicker swinging indiscriminately at mobs within vanilla melee reach (default 10 CPS / 2-tick interval, no teammate friendly-fire, respects `enable_pvp`). Strictly follows modern Minecraft weapon cooldown (empty swings also reset the attack ticker) — not strong, just hilarious.
- **Unified Opt-In Task Finish Event (`TaskFinishListener`, `CapabilityHandler`, `RuntimeContext`, `LocomotionCapabilities`)**:
  - Added `TaskFinishListener` and `CapabilityHandler.shouldNotifyOnFinish(...)` / `buildFinishEventData(...)` (default silent: `false`) so `RuntimeContext` can emit unified `task_finished` game events via `BridgeManager.sendGameEvent` only for capabilities/outcomes that need active agent re-decision.
  - Enabled `task_finished` reporting for `follow` natural timeout endings (`duration_ticks` expiry and external `timeout_ticks`/`end_time` expiry), including `target`, `duration_ticks`, `finish_cause="timeout"`, and a readable `text` summary so the avatar can decide whether to continue following, while keeping cancellation/preemption silent.

### 中文

> 基于 `1.1.1-beta` 的任务运行时与稳定性修复补丁（完全复用现有协议字段，无需插件侧联动更新）。

#### 修复与优化
- **新增整活攻击原语 `kill_aura`（杀戮光环，`InteractionCapabilities`）**：
  - 新增 `0x36` `kill_aura`（灵感来自 B 站 UP 主月影Yancie）：假人原地高速转圈并模拟鼠标连点左键（默认每 2 tick 点一次，对多人服负载极低），无差别攻击原版近战触及范围内的周围生物（不误伤队友假人、遵循 `enable_pvp`）；严格遵循高版本武器攻击冷却 CD 结算（挥空同样重置冷却），连点时 CD 转不出来——不强，但很好玩。
- **统一任务结束事件接口（`TaskFinishListener` / `CapabilityHandler` / `RuntimeContext` / `LocomotionCapabilities`）**：
  - 新增 `TaskFinishListener` 与 `CapabilityHandler.shouldNotifyOnFinish(...)` / `buildFinishEventData(...)` 默认静默钩子，在 `RuntimeContext` 统一收口任务终态并按需通过 `BridgeManager.sendGameEvent(..., "task_finished", data)` 主动上报（绝大多数任务默认静默结束，仅写入 `runtime.done`）。
  - 为 `follow` 原语的自然超时结束（`duration_ticks` 到期与外部 `timeout_ticks` / `end_time` 超时）接入 `task_finished` 主动通知（附带 `target`、`duration_ticks`、`finish_cause="timeout"` 与 `text` 提示），让假人可自行决定是否继续跟随；被抢占或手动取消仍保持静默。
- **准确上报多 tick 任务业务失败（`Task` / `RuntimeContext` / `LocomotionCapabilities`）**：
  - 为 `Task` 新增 `markFailed(String reason)` / `clearFailure()`，在不破坏 `CapabilityHandler.tick()` 签名的前提下支持业务失败显式上报为 `CompletedTask.Outcome.FAILED`（附带失败原因并更新 `CapabilityEntry.lastError`）。
  - `MoveHandler` 卡死满 `40` tick 与 `JumpHandler` 超时中止时改为上报 `FAILED` 与当前坐标/阶段，彻底消除“原地卡死却误报 `completed` 诱发 LLM 死循环重试”的问题；`WanderHandler` 在单段遇阻换点时自动清除失败标记。
  - 为 `FollowHandler` 新增目标丢失上限（`MAX_MISSING_TICKS = 200`，约 10 秒），当跟随目标离线或切换维度超时后自动取消并释放 `LOCOMOTION` 通道。
  - 在 `RuntimeContext` 中为非 `IDLE` 通道补充入队、启动、完成与失败的 `DEBUG` 日志，便于完整回放任务调度流。
- **跟随遥测退避优化（`TelemetryCollectors`）**：
  - 将 `runtime` 遥测中 `active_targets` 的 `pos`、`dist`、`dy` 改为 `0.5` 格量化（`roundHalf`），避免目标微小抖动阻止遥测进入指数退避。
- **混合增量 3D 寻路升级 Hybrid Repair-A\*（`LocalAStarPathfinder` / `LocomotionCapabilities`）**：
  - 将 `HashMap<Long, Double>` 与 `PriorityQueue<Node>` 替换为 `ThreadLocal` 扁平数组工作区（`stamp` 版本号 O(1) 复位）+ 原生二叉最小堆 + 3D Octile 启发式，多假人并发算路提速约 5× 且大幅降低 GC。
  - 吸收 D\*“局部感知 + 增量修复”思想：在 `MoveHandler` 与 `PathFollower` 中接入轻量前瞻路点校验（`findFirstBlockedWaypoint`），遇动态障碍时仅采小局部快照拼接绕障（局部无解再按需退化全图）；追击目标小幅移动时走尾部局部续接（`appendGoalTailAsync`），主线程体素快照扫描量降低 50%~70%。

---

## [1.1.1-beta] - 2026-12-07

### English

> Modpack & third-party mod compatibility patch for `1.1.0-beta` (verified live alongside 41 server mods).

#### Mod Compatibility & Fixes
- **Universal NeoForge Custom-Payload Compatibility (`FakeClientConnection`)**:
  - Called NeoForge's `NetworkRegistry.configureMockConnection(this)` when initializing `FakeClientConnection` so fake players declare full `NEOFORGE` connection support and all server-registered custom payload channels.
  - Fixes a critical crash (`UnsupportedOperationException: Payload moonlight:s2c_finalize_fluids may not be sent to the client!`) when **Moonlight Lib** (`4.3.9`) or any other mod sends S2C custom payloads during `OnDatapackSyncEvent` / `PlayerLoggedInEvent`.
- **Curios API 15.0.0+26.1.2 & Attachment Persistence on Death/Refresh**:
  - Updated `CuriosKeepCompat` to resolve `top.theillusivec4.curios.api.common.DropRule` (Curios 15+ for MC 26.1.2) with fallback to legacy `ICurio$DropRule`.
  - Unified `.dat` player-data loading (`loadPersistedPlayerData`) across `place()`, `silentRefreshInPlace()`, and `respawnAfterDeath()` so NeoForge data attachments (Curios slots, Traveler's Backpack, Lightman's Currency, etc.) survive death respawn and model hot-refresh.
  - Moved `fresh.removeAllEffects()` in `respawnAfterDeath()` to run after `placeNewPlayer()`, preventing a `NullPointerException` in `ServerPlayer.onEffectsRemoved` when respawning with lingering potion effects.
- **WarpUtils 0.5.4 & TPA Anywhere 1.0.0**:
  - Fixed `warp_teleport(mode=spawn)` to invoke WarpUtils's actual `/warp spawn` command (instead of non-existent `/spawn`) and added `mode=sethome` (`home|sethome|warp|spawn|back`).
  - Added `resolveTargetUsername()` in `tpa_request` / `tpa_respond` so Chinese/custom `display_name` arguments passed by the LLM are automatically resolved to the target player's Brigadier-compatible `GameProfile.name()`.
  - Added optional `<player>` target argument support for WarpUtils `/tpaaccept` and `/tpadeny` in `tpa_respond`.
  - Overrode `AngelFakePlayer.sendSystemMessage()` to unwrap incoming TPA `TranslatableContents` (`tpa_anywhere.incoming.tpa` / `tpa_anywhere.incoming.here` and WarpUtils incoming prompts, filtering out chat/error/outcome noise) and forward them to the AI so avatars can autonomously respond to incoming TPA requests.
  - Verified live with real-coordinate assertions separately for **TPA Anywhere 1.0.0** (4/4), **WarpUtils 0.5.4** (5/5), and multi-persona AI gameplay.
- **Vanilla Dimension Portals & Cross-Dimension State (`AngelFakePlayer`)**:
  - Automatically clears `ServerPlayer#isChangingDimension` via `hasChangedDimension()` after dimension transitions (`teleport()` and `tick()` guard) so fake players do not get permanently stuck with a frozen `PortalCooldown` (unable to re-enter portals) or permanent dimension-change invulnerability.
  - Marked `seenCredits = true` and overrode `showEndCredits()` on `AngelFakePlayer` so avatars walking into the End exit portal return cleanly to the Overworld instead of stalling on the client credits screen.
  - Verified live under 41 mods: walking into Nether Portal, End Portal, and End exit portal, cross-dimension WarpUtils `/home`, `keep_inventory_on_death=false` with Corpse & Curios (no item duplication), full server restart persistence, FTB Teams + Friendly Fire, Tree Vein Miner, Touhou Little Maid, and Lightman's Currency.
- **Vanilla Clientless Compatibility Fixes (`FakeClientConnection`, `AngelFakePlayer`, `FakeAvatarSpawner`, `LocomotionCapabilities`, `WorldCapabilities`)**:
  - **Ender Pearls & Connection State**: Overrode `FakeClientConnection.isConnected()`, `isConnecting()`, `disconnect()`, and `flushChannel()` so `ServerGamePacketListenerImpl.isAcceptingMessages()` accurately reflects live status (fixing thrown Ender Pearls never teleporting fake players) while preventing null-channel NPEs.
  - **Chunk Batch Acknowledgement**: Auto-acknowledges `ClientboundChunkBatchFinishedPacket` in `FakeClientConnection.send()` so `PlayerChunkSender` does not stall after batch 1 and `ChunkMap.isChunkTracked()` remains accurate as avatars move.
  - **Eliminated 3-Second Post-Spawn Invulnerability**: Called `connection.markClientLoaded()` immediately after `placeNewPlayer()` across `place()`, `silentRefreshInPlace()`, and `respawnAfterDeath()` so fake players are immediately damageable after spawning/respawning instead of staying silently invulnerable for 60 ticks.
  - **Movement Exhaustion & Velocity Inheritance**: Tracked per-tick normal displacement in `AngelFakePlayer.tick()` to update `setKnownMovement()` and invoke `checkMovementStatistics()` / `checkRidingStatistics()`, restoring vanilla sprinting/swimming hunger exhaustion and projectile velocity inheritance.
  - **Boat Physics Alignment**: Removed duplicate water/land drag and duplicate `boat.move()` calls from `LocomotionCapabilities.MoveHandler`, letting server-side `AbstractBoat.tick()` handle buoyancy, drag, and single authoritative movement.
  - **Unopened Natural Loot Chests**: Calls `RandomizableContainer.unpackLootTable(player)` before storing items in `WorldCapabilities.StoreItemsHandler`, ensuring unopened dungeon/village loot chests generate loot instead of behaving like empty containers.
  - Verified 6/6 live in an isolated pure-vanilla (zero third-party mods) server environment.
- **Exact Parabolic Projectile Ballistics & Coordinate Targeting (`ProjectileBallistics`, `use_item`)**:
  - Replaced the flat linear pitch offset with a tick-accurate discrete parabolic trajectory solver (`ProjectileBallistics`) accounting for each item's real vanilla speed, gravity, air drag (`0.99`), and launch pitch offset (Ender Pearls, Eggs, Snowballs, Splash/Lingering Potions, Experience Bottles, Bows, Crossbows, Tridents, Wind Charges).
  - Added optional `x`, `y`, `z` world-coordinate targeting parameters to `use_item` so avatars can throw Ender Pearls, Eggs, Snowballs, or Potions directly at a chosen landing spot without requiring an entity target.
- **Voxel Overhead Chat Bubbles (`ChatBubblePayload`, `ChatBubbleRenderer`)**:
  - Added S2C `ChatBubblePayload` syncing avatar `say` messages to tracking players (or private whisper recipients) and a client-side 3D voxel speech-bubble renderer floating above the avatar's nametag: crisp black pixel-art rounded outline with a speech tail, white fill, black wrapped text, and 1 vanilla block pixel (`1/16` block) thickness with smooth fade-in/fade-out.
- **Collapsible Primitive Task Queue Panel in Avatar Inventory UI (`AvatarInventoryScreen`, `AvatarMenu`)**:
  - Added a live S2C `TaskQueueSnapshotPayload` synced on change while viewing an avatar's inventory.
  - Added a collapsible toggle button (`▶ 任务队列 (N)`) beneath the right-hand status sidebar — **collapsed by default**, expanding into a scrollable panel showing all running (green `●`) and queued (amber `#1..#N`) primitive tasks with channel tags, parameter summaries, scrollbar, and full-line hover preview.
  - Added an optional `@JeiPlugin` (`AngelAvatarJeiPlugin`, `compileOnly` JEI API with zero runtime dependency) that automatically hides JEI's ingredient list, bookmarks, and search overlay while `AvatarInventoryScreen` is open so nothing overlaps the status sidebar or task queue panel.
- **Multi-Avatar Cooperation, Auto-Leader & Anti-Loop Chat Fence (`AvatarCoopCoordinator`, `coop`, `SocialCapabilities`)**:
  - Added configurable avatar-to-avatar chat forwarding (`behavior.yml` `interaction.avatar_chat_enabled`, default `true`, plus per-avatar override & `AngelConfigScreen` toggle) that forwards complete `say` messages to nearby online avatars (32 blocks / whisper target) with `sender_is_avatar: true`, leader metadata, and current fence counters.
  - Automatically appoints the first avatar that initiates cooperation (`coop action=start` or first avatar-to-avatar `say`) as the **Coop Leader** and notifies all online avatars.
  - Added a configurable consecutive avatar-chat fence (`interaction.avatar_chat_fence_limit`, default `6`, range `2..20`, exposed in `AngelConfigScreen`) that automatically resets whenever any real human player speaks; when tripped, avatar-to-avatar forwarding pauses and notifies the leader to judge whether it is a loop and invoke the new `coop` primitive (`start|status|reset_fence|end|transfer_leader`, capped at 3 leader resets without human intervention).
- **Dynamic Server-Side `craft` Primitive (`CraftingEngine`, `WorldCapabilities`)**:
  - Added a unified `craft` capability powered directly by MC `26.1.2`'s server-side `RecipeManager` (zero hardcoded recipe tables, zero client/JEI runtime dependency) covering **2×2 hand crafting**, **3×3 crafting tables**, **stonecutters**, and **smithing tables** (both upgrade transforms and armor trims), with automatic nearby workstation discovery, container remainder returns (e.g. empty buckets), and standard `ItemCraftedEvent` hooks.
  - When materials or a workstation are missing, returns both the missing item list and the target recipe's complete ingredient breakdown in one response without mutating inventory.
  - Added optional multi-step recursive dependency crafting (`auto_craft_deps`, dry-run planned with cycle protection, **off by default**), exposed in `behavior.yml` (`interaction.craft_auto_deps`), per-avatar overrides (`overrides.json`), and `AngelConfigScreen`.
  - Added a realistic multi-tick crafting sequence (`CraftHandler`): opening-station pause (8 ticks for workstations / 4 ticks for 2×2 hand), cycling up to 4 unique crafting ingredients visually through the avatar's main hand via `ClientboundSetEquipmentPacket` (zero inventory slot mutation risk), and automatically equipping the crafted output into the avatar's main hand upon completion (overflowing cleanly onto the ground when all 36 inventory slots are full).
  - Verified 9/9 live in the isolated pure-vanilla server environment (hand crafting with realistic delay & mainhand equip, full-recipe failure report, recursion off/on, cake bucket remainder, stonecutter, netherite upgrade, armor trim, 2-stack log -> 4-stack stick bulk recursion, and full-inventory ground drop overflow).
- **Jump Primitive & Unified Safe/Unsafe Locomotion (`LocomotionCapabilities`, `GameInteractionHelper`)**:
  - Added a dedicated `jump` locomotion capability (`vertical`, `leap_down`, `parkour`) with cliff-edge detection, automatic sprint-runup selection, and proper `CapabilityResult.accepted()` task scheduling.
  - Refactored `GameInteractionHelper.stepTowards(player, target, sprint, checkSafe)` so `checkSafe=true` auto-sneaks near ledges instead of blocking movement outright, while intentional drops (`leap_down`), `parkour` jumps, and pathfinding gap-jumps/drop-downs run with `checkSafe=false`.
- **Config UI, Offline 2D Skins, Curios Icons & Team-Scoped Avatar Chat (`AngelConfigScreen`, `AngelNetwork`, `FakeAvatarSpawner`, `SkinManagerMixin`, `CuriosInventoryHelper`, `AvatarCoopCoordinator`)**:
  - Split "Save Config" and "Bring Online" buttons in `AngelConfigScreen`, added "Refresh Skin" (auto-saving current form edits), fixed button layout spacing, and closed `AvatarMenu` on the server before opening `AngelConfigScreen` so taking an avatar offline no longer closes the config screen.
  - Added Mojang API skin fallback (`FakeAvatarSpawner`, reusing a shared `HttpClient`) for offline-mode servers and relaxed `requireSecure` in `SkinManagerMixin` for fake avatars so valid Mojang textures render instead of falling back to Alex.
  - Cached real Curios slot icons via `CuriosApi.getSlot(type, true)#getIcon()` and added client-side `CuriosApi.getItemStackSlots(stack, true)` validation in `AvatarMenu` so incompatible items are rejected immediately.
  - Allowed directed private avatar messages (`targetPlayer`) outside active coop sessions while filtering avatar chat delivery by team (`isSameTeamOrNoTeam`).

### 中文

> 基于 `1.1.0-beta` 的大型整合包与第三方模组兼容性补丁（已在 41 个服务端模组同屏环境下完成实机自动化验证）。

#### 第三方模组兼容与修复
- **全模组 NeoForge 自定义网络通道兼容（`FakeClientConnection`）**：
  - 在 `FakeClientConnection` 构造时调用 NeoForge 内置 `NetworkRegistry.configureMockConnection(this)`，为假人声明 `NEOFORGE` 连接类型及全部服务端已注册的自定义负载通道。
  - 彻底修复安装 **Moonlight Lib（4.3.9）** 或其他在 `OnDatapackSyncEvent` / `PlayerLoggedInEvent` 下发 S2C 自定义包的模组时，触发 `UnsupportedOperationException: Payload ... may not be sent to the client!` 导致假人上线中断的问题。
- **Curios API 15.0.0+26.1.2 适配与死亡/热刷新附件持久化**：
  - 更新 `CuriosKeepCompat` 反射解析，优先适配 Curios 15+（MC 26.1.2）的 `top.theillusivec4.curios.api.common.DropRule`，并保留旧版 `ICurio$DropRule` 兜底。
  - 将 `.dat` 玩家存档加载（`loadPersistedPlayerData`）统一接入 `place()`、`silentRefreshInPlace()` 与 `respawnAfterDeath()`，确保 Curios 饰品栏、Traveler's Backpack 等 NeoForge 数据附件在死亡复活和模型热刷新后完整保留。
  - 修复 `respawnAfterDeath()` 中 `fresh.removeAllEffects()` 早于 `placeNewPlayer()` 调用导致带药水死亡复活触发 `this.connection == null` NPE 的问题。
- **WarpUtils 0.5.4 与 TPA Anywhere 1.0.0**：
  - 修复 `warp_teleport(mode=spawn)` 在 WarpUtils 0.5.4 下实际应执行 `/warp spawn`（原 `/spawn` 无效），并补充 `mode=sethome`（支持假人自主设家）。
  - 为 `tpa_request` / `tpa_respond` 新增 `resolveTargetUsername()`，自动将大模型传入的中文展示名（如 `矿工伙伴`）解析为 Brigadier 玩家选择器可识别的 `GameProfile.name()`。
  - `tpa_respond` 在 WarpUtils 分支补充支持可选 `<player>` 目标参数（`/tpaaccept <player>` / `/tpadeny <player>`）。
  - 在 `AngelFakePlayer.sendSystemMessage()` 中解析服务端未翻译的 TPA 来电 `TranslatableContents`（精确过滤公屏聊天、指令报错与过期/取消结果播报），自动转发给 AI 以支持假人自主决策同意或拒绝传送请求。
  - 已完成纯 **TPA Anywhere 1.0.0**（4/4 真坐标）、纯 **WarpUtils 0.5.4**（5/5 真坐标）拆分实测，以及三个人格假人的拟真 AI 自主调用实测。
- **原版维度传送门与跨维度状态修复（`AngelFakePlayer`）**：
  - 在 `teleport()` 与 `tick()` 中为切维度后的假人主动调用 `hasChangedDimension()` 清除 `isChangingDimension`，修复假人因无真实客户端回包导致跨维度后 `PortalCooldown` 永久冻结（无法再进任何传送门）且永久处于切维度无敌状态的问题。
  - 为 `AngelFakePlayer` 默认标记 `seenCredits = true` 并覆写 `showEndCredits()`，确保假人走入末地返回传送门时直接切回主世界，不再卡在终末之诗界面。
  - 已在 41 模组环境下实机通过：假人自主走入下界传送门、末地传送门及末地返回传送门、跨维度 WarpUtils `/home`、`keep_inventory_on_death=false` 搭配 Corpse/Curios 死亡掉落防刷物品、完整关服重启持久化、FTB Teams 与友伤、Tree Vein Miner、车万女仆及 Lightman's Currency 兼容实测。
- **原版无客户端机制兼容修复（`FakeClientConnection` / `AngelFakePlayer` / `FakeAvatarSpawner` / `LocomotionCapabilities` / `WorldCapabilities`）**：
  - **末影珍珠传送与连接状态**：覆写 `FakeClientConnection` 的 `isConnected()`、`isConnecting()`、`disconnect()` 与 `flushChannel()`，使 `ServerGamePacketListenerImpl.isAcceptingMessages()` 准确反映在线状态（彻底修复假人投掷末影珍珠落地不传送的问题），同时避免父类空通道引发 NPE。
  - **区块批次自动确认**：在 `FakeClientConnection.send()` 拦截 `ClientboundChunkBatchFinishedPacket` 时自动回调 `chunkSender.onChunkBatchReceivedByClient()`，防止区块发送器卡死在第一批导致新区块 `ChunkMap.isChunkTracked()` 恒为 `false`。
  - **消除出生/重生 3 秒静默无敌**：在 `place()`、`silentRefreshInPlace()`、`respawnAfterDeath()` 调用 `placeNewPlayer()` 后立即执行 `connection.markClientLoaded()`，消除假人上线或复活后 60 tick（3 秒）打不掉血的问题。
  - **移动饱食度消耗与速度继承**：在 `AngelFakePlayer.tick()` 中按单 tick 正常位移更新 `setKnownMovement()` 并调用 `checkMovementStatistics()` / `checkRidingStatistics()`（过滤传送/切维度大跳变），恢复疾跑/游泳原版饥饿消耗与投掷物速度继承。
  - **划船物理去重**：移除 `LocomotionCapabilities.MoveHandler` 中重复施加的水阻与同 tick 二次 `boat.move()`，由服务端 `AbstractBoat.tick()` 统一执行浮力、阻力与单次权威移动。
  - **天然战利品箱自动解包**：在 `WorldCapabilities.StoreItemsHandler` 存入前对 `RandomizableContainer` 调用 `unpackLootTable(player)`，确保首次交互未开启过的地牢/村庄战利品箱时正确生成战利品。
  - 已在隔离的纯净原版服务端（零第三方模组 + 独立原版世界）完成 6/6 全项实机验证。
- **投掷物精确抛物线弹道解算与坐标定点投掷（`ProjectileBallistics` / `use_item`）**：
  - 将原先简易线性抬高升级为按原版逐 tick 重力与空气阻力（`0.99`）积分的精确低弹道二分求解器，按物品真实初速、重力与自带仰角偏移分别解算（覆盖末影珍珠、鸡蛋、雪球、喷溅/滞留药水、附魔之瓶、弓、弩、三叉戟、风弹）。
  - 为 `use_item` 新增可选目标坐标 `x` / `y` / `z`，支持假人无需锁定实体即可按抛物线向指定落点投掷末影珍珠、鸡蛋、雪球或药水。
- **假人头顶 3D 体像素聊天气泡（`ChatBubblePayload` / `ChatBubbleRenderer`）**：
  - 新增 S2C 气泡同步包，假人调用 `say` 发言时自动向追踪玩家（私聊仅向目标玩家）下发气泡文本。
  - 客户端在假人名牌上方渲染面向观察者的 3D 体像素聊天气泡：黑色像素圆角轮廓与底部小尖角、白底黑字自动换行、厚度严格为 1 原版方块像素（`1/16` 格），带淡入淡出过渡。
- **假人背包界面可折叠原语任务队列面板（`AvatarInventoryScreen` / `AvatarMenu`）**：
  - 新增 S2C `TaskQueueSnapshotPayload`，打开假人背包时按需增量同步该假人的运行中与排队中原语任务列表。
  - 在右侧状态栏下方新增默认折叠的切换按钮（`▶ 任务队列 (N)`），点击展开后可滚轮浏览完整列表（绿色 `●` 标示运行中、琥珀色 `#1..#N` 标示排队中，带通道标签、参数摘要、滚动条与鼠标悬浮完整参数提示）。
  - 新增可选 JEI 软兼容插件 `AngelAvatarJeiPlugin`（仅 `compileOnly` 引入 JEI API，未安装 JEI 时零运行时依赖）：打开假人背包界面时自动隐藏 JEI 物品栏、书签与搜索框，彻底避免遮挡右侧状态栏与任务队列面板。
- **多假人互听协作、自动任命队长与防死循环围栏（`AvatarCoopCoordinator` / `coop` / `SocialCapabilities`）**：
  - 新增可配置的假人互听协作机制（`behavior.yml` 的 `interaction.avatar_chat_enabled`，默认开启，支持单假人覆写并在 `AngelConfigScreen` 暴露开关）：假人 `say` 完整发言自动转发给附近 32 格内（或私聊目标）其他在线假人，并附带 `sender_is_avatar: true`、队长信息与围栏计数。
  - 率先发起假人协作（`coop action=start` 或率先向同伴发言）的假人自动任命为**协作队长**，并通知全体在线假人配合分工。
  - 新增可配置防死循环互聊围栏（`interaction.avatar_chat_fence_limit`，默认 6 条、范围 2..20，已暴露至配置与 GUI）：任意人类玩家发言即自动清零；无人类插话达到上限时自动暂停互听转发，并专门通知队长通过新增 `coop` 原语（`start|status|reset_fence|end|transfer_leader`）裁决是否死循环（放行计数或结束协作，单轮无人类介入最多放行 3 次）。
- **服务端动态合成原语 `craft`（`CraftingEngine` / `WorldCapabilities`）**：
  - 新增统一 `craft` 原语，直接动态读取 MC `26.1.2` 服务端 `RecipeManager`（零内置合成表、零客户端/JEI 依赖），首版一次性覆盖 **2×2 手搓**、**3×3 工作台**、**切石机**与**锻造台**（含下界合金升级与盔甲纹饰），自动探测附近可达工作站，完整支持残余物返还（如蛋糕返还空桶）及标准 NeoForge `ItemCraftedEvent` 事件。
  - 材料不足或缺少工作站时，单次失败返回即包含缺失清单与目标配方的完整原料结构（不改动真实背包），兼顾“查询 + 合成”且极省 Token。
  - 支持可选多层递归自动合成前置材料（`auto_craft_deps`，虚拟背包原子预演+防环路，**默认关闭**），并已暴露至 `behavior.yml`（`interaction.craft_auto_deps`）、单假人覆写配置与 `AngelConfigScreen` 界面。
  - 新增多 tick 拟真合成演出（`CraftHandler`）：还原真人打开工作站/背包的自然停顿（工作站 8 tick / 手搓 4 tick）、期间通过纯视觉 `ClientboundSetEquipmentPacket` 将最多 4 种去重原料依次在主手里过一遍（不改动真实槽位，被打断零风险），合成完成后自动将成品真正切到假人主手（36 格背包全满时像正常玩家一样安全掉落到脚边）。
  - 已在纯净原版服务端完成 9/9 全项实机验证（2×2 手搓时差与主手持成品、缺料返回完整配方、递归默认关闭与显式开启、蛋糕空桶返还、切石机、锻造台升级与盔甲纹饰、2 组原木批量递归合成 4 组木棍、36 格满背包爆物品到地面）。
- **跳跃原语 `jump` 与安全/无限制统一移动重构（`LocomotionCapabilities` / `GameInteractionHelper`）**：
  - 新增 `jump` 移动原语，支持 `vertical`（原地跳）、`leap_down`（无视高度差强行跃下）与 `parkour`（边缘探测 + 自动疾跑助跑跑酷跳），并确保通过 `CapabilityResult.accepted()` 正常进入逐 tick 调度。
  - 重构 `GameInteractionHelper.stepTowards(player, target, sprint, checkSafe)`：`checkSafe=true` 仅在非路径悬崖边缘自动潜行防滑落而不再强行拒绝移动；目标路径跳下、跨沟跑酷与 `leap_down`/`parkour` 统一走 `checkSafe=false` 无限制移动通道。
- **配置界面、离线 2D 皮肤、Curios 图标校验与同队定向聊天修复（`AngelConfigScreen` / `AngelNetwork` / `FakeAvatarSpawner` / `SkinManagerMixin` / `CuriosInventoryHelper` / `AvatarCoopCoordinator`）**：
  - 将 `AngelConfigScreen` 中的「保存配置」与「上线假人」拆分为独立按钮，新增「刷新皮肤」（自动保存当前表单），修正按钮排布间距；打开配置界面前先在服务端关闭 `AvatarMenu`，修复下线假人时连带关闭配置界面的问题。
  - 为离线服新增 Mojang 公开接口皮肤拉取兜底（复用静态单例 `HttpClient`），并在 `SkinManagerMixin` 中为假人放宽 `requireSecure` 校验，修复离线服 2D 皮肤被客户端退回 Alex 的问题。
  - 通过 `CuriosApi.getSlot(type, true)#getIcon()` 读取真实饰品空槽位图标并做 `ConcurrentHashMap` 缓存，同时在 `AvatarMenu` 客户端侧接入 `CuriosApi.getItemStackSlots(stack, true)` 校验，即时拦截不匹配的饰品放入。
  - 允许未开启协作时仍可进行假人间定向私聊，同时通过 `isSameTeamOrNoTeam` 禁止跨队伍广播与互聊。

---

## [1.1.0-beta] - 2026-12-06

### English

> Second public beta release (following `1.0.0-beta`).

#### Highlights
- **Zero Forced Model-Loader Dependency & Upstream YSM Support**:
  - 3D model loaders are now **truly optional** (`type="optional"` in `neoforge.mods.toml`). AngelAvatar launches cleanly with zero extra mod dependencies and automatically falls back to 2D Minecraft skins (`2d_skin_id`) or the built-in fallback skin.
  - Added a decoupled soft-bridge layer (`ModelLoaderBridge`) prioritizing upstream **Yes Steve Model (`yes_steve_model`, MC 26.1.2 NeoForge)** via zero-compile-dependency `/ysm` command integration, while keeping isolated optional backward compatibility for **Fox Model Loader: Revival (`foxmodelloader`)**.
- **Personal Bed & Respawn Anchor Persistence**:
  - Fake players now honor vanilla `RespawnConfig` when right-clicking a bed or respawn anchor: death respawn validates the bed/anchor, handles cross-dimension respawn and safe landing spots, preserves the personal respawn point across entity rebuilds and server restarts (`avatars.json`), and falls back to `home` if the bed/anchor is broken or obstructed.
- **Ladder Pathfinding, Water Buoyancy & Home Patrol**:
  - Upgraded the local 3D A* pathfinder with `CELL_CLIMBABLE` (`#minecraft:climbable`: ladders, vines, scaffolding) for vertical climbing and dismounting.
  - Unified movement physics (`stepTowards`) across all locomotion primitives (`move`, `sneak_move`, `follow`, `wander`, `flee`) to support automatic 1-block step-up jumping, ladder climbing/descending, and water buoyancy to prevent drowning.
  - Enhanced `wander` with optional `anchor=home|self`, `center_x`, and `center_z` parameters so avatars patrol around home and automatically return when outside the configured radius.
- **Vanilla-Faithful Execution Realism & Animation-vs-Minecraft Hand Switcher**:
  - Added a unified `HandItemSwitcher` hook locking the avatar's main hand to hotbar slot `0` and sequentially rolling through indexed inventory slots (`1..35`) via lossless 2-slot swaps until the target item lands in hand (applied to `select_slot`, `eat`, `eat_slot`, `place`, `mine`, `fish`).
  - Upgraded `eat` / `eat_slot` to hold the `HAND` channel for the full ~32-tick vanilla chewing animation/sound instead of completing on tick 1.
  - Upgraded `use_item` with optional `hold_ticks` (`0..200`) for sustained right-click release (`releaseUsingItem`), enabling bows, crossbows, shields, tridents, and potions.
  - Upgraded boat rowing (`move` while seated in a boat) to replicate vanilla `AbstractBoat.controlBoat()` acceleration, water drag, turning inertia, and left/right paddle animation.
  - Upgraded `place` and `interact_block` to smoothly aim (`smoothLookTowards`) before clicking, and switched `mine` / `bury_shelter` to `player.gameMode.destroyBlock` (real tool durability, harvest tiers, Fortune/Silk Touch drops, hunger exhaustion, and NeoForge `BlockEvent.BreakEvent` claim compatibility).
- **Nearby Player Held-Item, Enchantments, Returning Tridents & Live Target Telemetry**:
  - `hands` / `hotbar` / `inventory` / `armor` now include compact item `enchantments` (including enchanted books' `STORED_ENCHANTMENTS`) and detect in-flight `returning_loyalty_tridents` owned by the avatar with an explicit anti-false-alarm hint.
  - `runtime` telemetry dynamically attaches `active_targets` (`name`, `pos`, `dist`, `dy`, `los`) whenever running primitives target a player or mob.
  - `sight_player` (optional `player_hands` map) and `surroundings` now report non-empty `main_hand` / `off_hand` item IDs, non-survival `game_mode`, `blocked: true` when line-of-sight is obstructed, and nearby active `furnaces` status/progress (all omitted when empty/normal to stay token-thrifty).
  - Added `game_mode_change` and aggregated `player_crouch_spam` events (detects >=3 rapid Shift presses within 2s with a 5s cooldown and sends one summarized event with `distance` & `facing_you` to nearby avatars within 16 blocks, avoiding raw Shift event storms).
- **Lively `IDLE` Channel, Combat/Survival Primitives & Strict FIFO Queueing (39 Built-in Capabilities)**:
  - Added lowest-priority `CapabilityChannel.IDLE` (instantly preempted by any real task, excluded from LLM tool schema and `done_task_q`) driving 3 natural idle micro-behaviors (`behavior.yml` `idle_fidget`): look-down 2-tick bag fidget with gaze restoration, look around at nearby entities, and container peeking (real chest/barrel open/close visuals & sounds without moving items or reporting contents).
  - Added `frenzy_attack` (indiscriminate melee clearing that shouts the skill name in chat and seamlessly chains to the nearest alive target) and `shield_creeper` (instant shield equip + creeper-facing guard, also wired into `SurvivalReflex` for automatic close-range creeper defense).
  - Upgraded `use_item` with optional `slot`, `target` (3D A* LOS repositioning + ballistic aim), `shots` (`1..16` multi-shot), automatic crossbow load-and-fire (Quick Charge & offhand fireworks aware), loyalty trident return waiting, and honest `PASS`/`FAIL` error reporting.
  - Upgraded task scheduling (`CapabilitySet` / `RuntimeContext`): exposed per-capability `interruptible` & `scheduling_hint` to LLM, added `queue=true` / `preempt=false` FIFO chaining (including during cooldown), protected `select_slot` / `equip` / survival tasks from preemption, and made `PathFollower` yield to non-interruptible `LOCOMOTION` tasks (`pillar_up` / `bury_shelter` / `seal_entrance`).
  - Enhanced `drop_item` (`target`, `item` handoff across inventory & offhand) and added pathfinding-based `pickup_item` (retaining 100% vanilla nearby pickup physics).
  - Added `store_items` (deposit-only chest/barrel storage with open/close animation) and `use_furnace` (`put_input` with no recipe filter, `take_input`, `put_fuel` with fuel burn values in prompt, `take_output`, `inspect`).
  - Added multiplayer sleep-ratio exemption (`SleepStatusMixin`) so fake players never block night-skipping while still able to lie in beds.
- **Inventory `.dat` Persistence & Crash-Safe Auto-Save**:
  - Fixed MC 26.1.2 avatar spawn (`FakeAvatarSpawner.place`) to explicitly load player `.dat` archives (`loadPlayerData` + `player.load`) before `placeNewPlayer`, preserving inventory, armor, durability, and health across restarts and `offline`/`online` toggles.
  - Added periodic (30s) + inventory-dirty debounced (2s) auto-save (`PlayerDataStorage.save` + `AvatarStateStore.savePose`) to guard against unexpected crashes.
- **Zero-Dependency Native Config & Avatar Management GUI (OP2-Verified)**:
  - Replaced the placeholder chest view with a dedicated native `AvatarInventoryScreen` (`AvatarMenu`): vanilla empty armor/offhand slot icons, clearly separated main inventory vs. hotbar with a gold-highlighted main-hand slot `0`, live right-side status panel (Health / Armor / Food bars synced via `ContainerData`), configurable player inventory access (`read_write` / `read_only` / `op_only`), OP2 pixel-icon quick buttons (gear / global gear with tooltips), and dual-side right-click interception preventing held tridents/bows/shields from charging on open.
  - Added a cleanly split native `AngelConfigScreen` accessible via **Mods → AngelAvatar → Config**, **`/angela ui`**, or the avatar screen:
    - **Global Mode (4 Tabs)**: `common.yml`, `behavior.yml`, `telemetry.yml`, and `models.yml` Avatar Manager (list, `+ 新增假人`, edit, `保存并上线`, `下线假人`, `独立配置`, `删除假人`).
    - **Per-Avatar Sparse Overrides (`overrides.json`)**: all 20 per-avatar overrides (including per-avatar `keep_inventory_on_death`) with full-width single-row interaction/permission toggles and one-click reset.
  - All config reads/writes enforce server-side OP2 (`COMMANDS_GAMEMASTER`) permission checks.
  - Hardened vanilla fidelity: 3D eye-to-AABB vanilla `entityInteractionRange()` (3.0) across `attack`/`kite`/`interact_entity`, vanilla `blockInteractionRange()` (4.5) across all 6 block-interaction sites, pure vanilla falling jump-crit (`!onGround && fallDistance > 0`), 1-block auto-jump probe + air drift fix, `pillar_up` height `2..16` with full-cube block filtering (excluding fences/walls/beds/doors/containers/falling blocks), and NeoForge 26.1 `iconFile` + bilingual mod description.
- **Documentation**:
  - Added a dedicated command manual (`docs/命令手册.md`) linked directly from `README.md`, and organized layered living docs in `docs/`.

### 中文

> 第二个公测版本（承接首个公测版本 `1.0.0-beta`）。

#### 更新亮点
- **移除强制模型加载器前置，主推正统 YSM（`yes_steve_model`）**：
  - 将 3D 模型加载器彻底改为**可选软依赖**（`neoforge.mods.toml` 中均为 `type="optional"`）。不装任何模型加载器也能零报错启动，自动降级为 `2d_skin_id` 2D 皮肤或内置兜底皮肤。
  - 新增解耦软桥接层（`ModelLoaderBridge`）：优先通过零编译依赖的 `/ysm` 服务端指令适配正统 **Yes Steve Model（MC 26.1.2 NeoForge）**，同时保留 **Fox Model Loader: Revival（`foxmodelloader`）** 的类隔离向后兼容。
- **假人床 / 重生锚个人复活点与持久化**：
  - 假人右键床或重生锚后，死亡重建时优先按原版 `RespawnConfig` 校验有效性、支持跨维度与安全落脚点复活，并在实体重建与关服重启（`avatars.json`）间持续保留；床/重生锚失效或被阻挡时自动回退至默认 `home` 复活点。
- **A\* 爬梯寻路、水中浮力与定点巡回**：
  - 局部 3D A* 寻路新增 `CELL_CLIMBABLE`（兼容 `#minecraft:climbable`：梯子、藤蔓、脚手架），支持垂直上下攀爬。
  - 统一所有移动原语（`move` / `sneak_move` / `follow` / `wander` / `flee`）的物理步进：同时支持 1 格自动跳跃越障、自动爬梯/缓降与水中自动浮起防溺水。
  - `wander` 新增可选参数 `anchor=home|self`、`center_x`、`center_z`，支持围绕家或指定坐标定点巡回，超出半径自动返回。
- **过程表现拟真升级 & “火柴人 vs Minecraft” 风格轮询切主手**：
  - 新增统一主手轮询切换钩子 `HandItemSwitcher`：主手永远锁定快捷栏第 0 格，其余 1..35 格（快捷栏+背包）归一化编号，切物品时按序号逐格守恒互换翻找直到落位目标物品（已接入 `select_slot` / `eat` / `eat_slot` / `place` / `mine` / `fish`；穿装备保持原有 4-tick 逻辑）。
  - 升级 `eat` / `eat_slot`：完整占用 `HAND` 通道等待原版 ~32 tick 咀嚼粒子与音效自然结束，避免第 1 tick 提前释放通道导致进食被打断。
  - 升级 `use_item`：新增可选参数 `hold_ticks`（`0..200`）支持按住右键蓄力与到期 `releaseUsingItem()` 释放，正式支持拉弓、蓄弩、举盾、喝药水与三叉戟。
  - 升级坐船划行：复刻原版 `AbstractBoat.controlBoat()` 转向惯性、加速度、水阻与左右船桨联动，不再恒速硬推船体。
  - 升级 `place` 与 `interact_block` 为平滑转头瞄准后再挥手点击；`mine` 与 `bury_shelter` 改用原版 `player.gameMode.destroyBlock`，补齐工具耐久、挖掘等级、时运/精准采集附魔掉落、饥饿消耗与领地保护事件兼容。
- **视野玩家手持物、附魔词条、在途三叉戟与目标高频追踪**：
  - `hands` / `hotbar` / `inventory` / `armor` 现按需上报物品 `enchantments`（含附魔书 `STORED_ENCHANTMENTS`），并在忠诚三叉戟飞行返回途中上报 `returning_loyalty_tridents` 与防误判提示。
  - `runtime` 高频上报在动作原语带有 `target`（玩家或生物）时自动附带 `active_targets`（实时 `name`/`pos`/`dist`/`dy`/`los`）。
  - `sight_player`（可选 `player_hands`）与 `surroundings` 现按需上报附近玩家主/副手物品、非生存 `game_mode`、视线遮挡标记 `blocked: true` 及附近非空/燃烧中的 `furnaces` 熔炉状态与进度（默认省略空值，保持极低 Token）。
  - 新增 `game_mode_change` 与汇总型 `player_crouch_spam` 事件（检测真实玩家 2 秒内连按 Shift >= 3 次后按 5 秒冷却汇总为单条事件通知 16 格内假人，附带距离与是否面对自己，避免裸 Shift 事件风暴）。
- **活人感 `IDLE` 待机、战斗/保命原语与严格 FIFO 任务队列（内置能力扩展至 39 项）**：
  - 新增最低优先级 `CapabilityChannel.IDLE`（不占 LLM 能力清单 Token、不污染 `done_task_q`、任意真实任务瞬间打断），在 `behavior.yml` 的 `idle_fidget` 策略下随机触发 3 种自然待机动作：低头看手 2t 顺序翻包并抬头复原、四处张望、随机翻箱倒柜（真实箱子/木桶开关动画与音效，不拿不放不上报）。
  - 新增 `frenzy_attack`（疯狗攻击：公屏大喊技能名，近战无差别连斩并无缝切下一个最近目标）与 `shield_creeper`（苦力怕贴脸切盾面向举盾，同步接入 `SurvivalReflex` 自动本地防爆反射）。
  - 升级 `use_item`：支持 `slot` 直接切槽、`target` 远程 3D A* 绕障找视野与抛物线瞄准、`shots`（`1..16`）连射、弩自动「装填+发射」（兼容快速装填与副手烟花火箭）、忠诚三叉戟连投自动等飞回，以及对不可右键物品（`PASS`）如实报错。
  - 升级调度队列（`CapabilitySet` / `RuntimeContext`）：向 AI 暴露 `interruptible` 与 `scheduling_hint`，支持 `queue=true`/`preempt=false` 严格 FIFO 串行排队（含冷却期排队）、保护 `select_slot`/`equip`/保命动作不被抢占，且 `PathFollower` 在搭柱/保命期间主动礼让不抢位移。
  - 增强 `drop_item`（支持 `target` 面向指定玩家递出与 `item` 检索背包及副手），新增基于寻路的 `pickup_item`（保持 100% 原版近身自然吸取物理）。
  - 新增 `store_items`（仅存不取，带完整开箱→停留→关箱动画）与 `use_furnace`（`put_input` 不校验可烧配方允许萌新乱放尝试、`take_input`、`put_fuel` 附带常见燃料热值提示、`take_output`、`inspect` 进度上报）。
  - 新增多人睡觉比例豁免（`SleepStatusMixin`：假人不卡全服跳夜且仍可躺床演出）。
- **假人背包 `.dat` 持久化与防崩溃自动落盘**：
  - 修复 MC 26.1.2 假人上线流程（`FakeAvatarSpawner.place`），在 `placeNewPlayer` 前按原版 `PrepareSpawnTask` 显式读取 `.dat` 存档，重启与热上下线完整保留背包、盔甲、耐久与血量。
  - 新增每 30 秒定时 + 背包变动 2 秒防抖自动落盘，防止服务端意外崩溃丢背包。
- **零第三方依赖原生配置与假人管理 GUI（严格 OP2 权限校验）**：
  - 全新专属原生 `AvatarInventoryScreen`（`AvatarMenu`）：复用原版装备/副手空槽底图与护甲校验、假人主背包与快捷栏清晰分隔（0 号主手格金色高亮）、右侧实时状态栏（血量/盔甲/饱食度进度条通过 `ContainerData` 实时同步）、可配置普通玩家背包权限、右上角 16×16 像素图标按钮（配置当前假人 / 修改全局配置，带悬浮提示），并双侧拦截右键假人防止三叉戟/弓/盾牌穿透蓄力。
  - 拆分原生 `AngelConfigScreen` 为纯全局模式（`common` / `behavior` / `telemetry` / `假人列表` 4 标签，假人列表支持新增、编辑、保存并上线、一键下线假人、独立配置与删除）与纯单实例模式（全量 20 项稀疏覆写含「死亡不掉落」，交互与权限按钮整行布局并支持一键恢复继承全局）。
  - 所有配置读写均在服务端强制校验 OP2 权限。
  - 实机测试专项加固：`attack`/`kite`/`interact_entity` 统一 3D 眼睛到 AABB 原版 3.0 格触及、全部 6 处方块交互统一原版 4.5 格触及、纯原版下落暴击（移除强制 `fallDistance`）、1 格整块台阶自动跳跃修复、`pillar_up` 放宽至 `2..16` 格并过滤栅栏/墙/床/门/容器/沙砾、以及 NeoForge 26.1 `iconFile` 缩略图与双语描述。
- **文档完善**：
  - 新增管理员命令手册（`docs/命令手册.md`）并在 `README.md` 显式引入，按分层将核心活文档整理至 `docs/` 根目录。

---

## [1.0.0-beta] - 2026-12-05

### English
- Initial public beta release for Minecraft `26.1.2` (NeoForge `26.1.2.130+`).
- High-fidelity `ServerPlayer` fake players with 33 built-in action primitives, zero-latency local survival reflexes, low-token configurable WebSocket telemetry bridge (`query` / `query_result` + idle exponential backoff), and lightweight client rendering (Unicode nametags & 2D skin fallback).
- Verified through full Mock WebSocket regression (Groups A–G) and 7h+ real AstrBot + LLM soak testing (1,004 valid rounds, 0 business failures).

### 中文
- 面向 Minecraft `26.1.2`（NeoForge `26.1.2.130+`）的首个公开 Beta 版本。
- 提供高拟真 `ServerPlayer` 假人、33 项内置动作原语、零延迟本地保命反射、低 Token 可配置 WebSocket 遥测桥接（含 `query` 主动查询与空闲指数退避），以及轻量客户端渲染增强（中文头顶名牌与 2D 皮肤兜底）。
- 已通过 Mock WebSocket 全量回归（A–G 组）与 7 小时以上真实 AstrBot + 大模型长稳压测（1,004 个有效轮次、0 业务失败）。
