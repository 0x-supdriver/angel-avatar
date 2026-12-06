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
- **Vanilla-Faithful Mining Realism**:
  - Switched `mine` and `bury_shelter` block breaking from `level.destroyBlock` to `player.gameMode.destroyBlock`, enabling real tool durability consumption, harvest-tier checks, Fortune/Silk Touch enchantment drops, hunger exhaustion, and NeoForge `BlockEvent.BreakEvent` claim-protection compatibility.
- **Documentation**:
  - Added a dedicated command manual (`docs/命令手册.md`) linked directly from `README.md`.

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
- **挖掘拟真升级**：
  - `mine` 与 `bury_shelter` 改用原版 `player.gameMode.destroyBlock`，补齐工具耐久消耗、挖掘等级校验、时运/精准采集附魔掉落、饥饿消耗与 NeoForge 领地保护事件兼容。
- **文档完善**：
  - 新增管理员命令手册（`docs/命令手册.md`）并在 `README.md` 显式引入。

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
