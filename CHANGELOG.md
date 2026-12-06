# Changelog

All notable changes to **AngelAvatar (天使化身)** are documented in this file.  
Each release provides bilingual notes (**English first, followed by Chinese**) ready for CurseForge and Modrinth.

---

## [1.1.0-beta] - 2026-12-06

### English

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
- **Nearby Player Held-Item, Game Mode & World Telemetry**:
  - `sight_player` (optional `player_hands` map) and `surroundings` now report non-empty `main_hand` / `off_hand` item IDs, non-survival `game_mode`, `blocked: true` when line-of-sight is obstructed, and nearby active `furnaces` status/progress (all omitted when empty/normal to stay token-thrifty).
  - Added `game_mode_change` event forwarding when players switch game modes.
- **Lively `IDLE` Channel & Collaborative Interactions (37 Built-in Capabilities)**:
  - Added lowest-priority `CapabilityChannel.IDLE` (instantly preempted by any real task, excluded from LLM tool schema and `done_task_q`) driving 5 configurable idle micro-behaviors (`behavior.yml` `idle_fidget`): look-down 2-tick bag fidget with gaze restoration, look around at nearby entities, crouch-spam/hop, harmless air swing, and container peeking (real chest/barrel open/close visuals & sounds without moving items or reporting contents).
  - Enhanced `drop_item` (`target`, `item` handoff) and added pathfinding-based `pickup_item` (retaining 100% vanilla nearby pickup physics).
  - Added `store_items` (deposit-only chest/barrel storage with open/close animation) and `use_furnace` (`put_input` with no recipe filter, `take_input`, `put_fuel` with fuel burn values in prompt, `take_output`, `inspect`).
  - Added multiplayer sleep-ratio exemption (`SleepStatusMixin`) so fake players never block night-skipping while still able to lie in beds.
- **Zero-Dependency Native Config & Avatar Management GUI (OP2-Verified)**:
  - Replaced the placeholder chest view with a dedicated native `AvatarInventoryScreen` (`AvatarMenu`): labeled helmet/chest/legs/boots + off-hand slots with vanilla equip validation, clearly separated main inventory vs. hotbar with a gold-highlighted main-hand slot `0`, configurable player inventory access (`read_write` / `read_only` / `op_only`), and OP2 quick buttons (`本机` / `全局`).
  - Added a 3-tab native `AngelConfigScreen` accessible via **Mods → AngelAvatar → Config**, **`/angela ui`**, or the avatar screen:
    - **Global Behavior Config**: live-edits and saves `behavior.yml` (including sleep exemption, player inventory access, and per-behavior `idle_fidget` toggles).
    - **Avatar Manager**: visually list, add (`+ 新增假人`), edit, live-spawn, or delete avatars in `models.yml` (fresh installs now auto-create an empty `models.yml` for zero-YAML startup).
    - **Per-Avatar Sparse Overrides**: override individual avatar behavior in `overrides.json` (only non-default fields persisted; unset fields inherit global defaults with one-click reset).
  - All config reads/writes enforce server-side OP2 (`COMMANDS_GAMEMASTER`) permission checks.
  - Hardened realism from live testing: 3D eye-to-AABB vanilla `entityInteractionRange()` (3.0 blocks) across both `attack` and `kite`, hysteresis + knockback-respecting `follow` & continuous returning `wander`, ladder-descent A* priority, shield auto-retry after interruption, fast-turn + 6-tick aim pause, default charge ticks for bows/tridents/crossbows, and NeoForge 26.1 `iconFile` + bilingual mod description.
- **Documentation**:
  - Added a dedicated command manual (`docs/命令手册.md`) linked directly from `README.md`, and organized layered living docs in `docs/`.

### 中文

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
- **视野玩家手持物、游戏模式切换与环境感知升级**：
  - `sight_player`（可选 `player_hands`）与 `surroundings` 现按需上报附近玩家主/副手物品、非生存 `game_mode`、视线遮挡标记 `blocked: true` 及附近非空/燃烧中的 `furnaces` 熔炉状态与进度（默认省略空值，保持极低 Token）。
  - 新增 `game_mode_change` 事件转发，玩家切换游戏模式时及时通知 AI。
- **活人感 `IDLE` 待机通道与协作交互（内置能力扩展至 37 项）**：
  - 新增最低优先级 `CapabilityChannel.IDLE`（不占 LLM 能力清单 Token、不污染 `done_task_q`、任意真实任务瞬间打断），在 `behavior.yml` 的 `idle_fidget` 策略下随机触发 5 种待机小动作：低头看手 2t 顺序翻包并抬头复原、四处张望、经典蹲起/小跳、零伤害无害空挥、随机翻箱倒柜（真实箱子/木桶开关动画与音效，不拿不放不上报）。
  - 增强 `drop_item`（支持 `target` 面向指定玩家递出与 `item` 关键词翻找），新增基于寻路的 `pickup_item`（保持 100% 原版近身自然吸取物理）。
  - 新增 `store_items`（仅存不取，带完整开箱→停留→关箱动画）与 `use_furnace`（`put_input` 不校验可烧配方允许萌新乱放尝试、`take_input`、`put_fuel` 附带常见燃料热值提示、`take_output`、`inspect` 进度上报）。
  - 新增多人睡觉比例豁免（`SleepStatusMixin`：假人不卡全服跳夜且仍可躺床演出）。
- **零第三方依赖原生配置与假人管理 GUI（严格 OP2 权限校验）**：
  - 全新专属原生 `AvatarInventoryScreen`（`AvatarMenu`）：独立带“头/胸/腿/靴/副”标识与原版护甲校验的装备栏、清晰分隔的假人主背包与快捷栏（第 1 格金色高亮标示主手 `0` 号格）、可配置普通玩家背包权限（`read_write` 可读可写 / `read_only` 仅查看 / `op_only` 仅 OP2），以及右上角 OP2 快捷入口（`[本机]` / `[全局]`）。
  - 新增三标签原生 `AngelConfigScreen`，支持通过 **Mods → AngelAvatar → Config**、**`/angela ui`** 或右键假人界面进入：
    - **全局行为配置**：可视化修改并热写回 `behavior.yml`（含背包权限、睡觉豁免、`idle_fidget` 5 项子动作分项开关）。
    - **假人管理（`models.yml`）**：可视化列表 + **[+ 新增假人]** + 编辑字段 + 保存并即时上线/删除（首次无配置自动生成空 `models.yml`，零 YAML 开箱即用）。
    - **单实例稀疏覆盖（`overrides.json`）**：仅持久化偏离全局的覆写项，未改项显式标注“继承全局”并支持一键恢复默认，避免配置膨胀。
  - 所有配置读写均在服务端强制校验 OP2 权限。
  - 实机测试专项加固：`attack` 与 `kite` 统一改为 3D 眼睛到 AABB 原版 3.0 格触及距离、`follow` 迟滞窗口与击飞落地保护、`wander` 持续巡回归巢与落地检测、A* 下梯子优先于跳落 4 格、举盾被打断自动重举、快转头+6t 瞄准停顿、弓/三叉戟/弩默认蓄力时长、NeoForge 26.1 `iconFile` 缩略图与双语描述。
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
