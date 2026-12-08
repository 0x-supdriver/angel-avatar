# Changelog

## [1.1.2-beta] - 2026-12-09

### English

> Changes in `1.1.2-beta` compared to `1.1.1-beta` (backward-compatible with existing AstrBot plugins; adapt `task_finished` and `kill_player` on the plugin side to enable `follow` timeout wake-ups and player-kill reactions).

#### New Features
- **Playful Attack Primitive `kill_aura` (`0x36`)**: Inspired by **月影Yancie** — shouts `rua～杀～戮～光～环～`, spins continuously with smooth client-side head/body lock and a visual `0.2`-block hover, auto-chases targets within 16 blocks, and rapid-clicks melee attacks while respecting vanilla weapon cooldowns, teammates, and `enable_pvp`. Spin speed (`15..165`, default `75°/t`), click interval (`1..10`, default `1` tick), and damage scale (`0.1..1.0`, default `0.5×`) are configurable in `behavior.yml`, per-avatar `overrides.json`, in-game GUI, or per call.
- **Standalone Shield-Blocking Primitive `shield_block` (`0x54`)**: Lightweight `HAND`-channel action that auto-equips a shield, raises it continuously, and tracks an optional `target` with flat aim (defensive lookup ignores `enable_pvp`); supports `duration_ticks` (`10..200`) and `stop_on_hit`.
- **Direct `/msg` Whisper Reception**: Avatars now receive `/msg`, `/tell`, `/w`, and `/teammsg` as targeted `chat` events (`channel="whisper"` / `"team"`).
- **Task Finish & Kill/Death Events**:
  - Added opt-in `task_finished` reporting, enabled for `follow` natural timeout endings (`finish_cause="timeout"`).
  - Enriched avatar `death` events with structured killer metadata (`damage_source`, `killer_name`, `killer_type`, `killed_by_player`, etc.) and added a dedicated `kill_player` event when an avatar kills a player or another avatar.

#### Performance & Stability
- **Hybrid Repair-A\* 3D Pathfinding**: Replaced boxed maps/queues with a flat-array `ThreadLocal` workspace and primitive min-heap (~5× faster under multi-avatar load, near-zero GC); added lookahead obstacle repair and moving-target tail appending (50–70% less main-thread voxel scanning), plus edge-case hardening (danger buffer, corner-cut prevention, complete sneak reset, and clean async task cancellation).
- **Precision vs. Fuzzy Movement & Accurate Failure Reporting**: Added `coord_mode` (`"ground"` default | `"fuzzy"`) and `tolerance` to `move` / `sneak_move` with proper slab/carpet/farmland stand-height resolution; fixed unreachable overhead-target blind jumping; `move` stuck (40 ticks) and `jump` timeout now report `FAILED` instead of `COMPLETED`; `follow` enforces same-dimension matching and fast-fails within 1s when a followed player logs out or changes dimension.
- **Follow Telemetry Backoff**: Quantized `active_targets` (`pos`, `dist`, `dy`) to `0.5`-block increments so minor jitter does not block exponential backoff.

#### Documentation
- Rewrote `docs/MOD_DESCRIPTION.md` (bilingual), removed hardcoded capability counts, added acknowledgements for **Alan Becker** and **月影Yancie**, and added `docs/RELATED_PROJECTS.md`.

---

### 中文

> `1.1.2-beta` 相对 `1.1.1-beta` 的版本差异（向下兼容现有 AstrBot 插件；插件侧适配 `task_finished` 与 `kill_player` 事件即可启用 `follow` 超时唤醒与击杀玩家互动）。

#### 新增功能
- **整活攻击原语 `kill_aura`（杀戮光环，`0x36`）**：灵感来自 B 站 UP 主 **月影Yancie**——发动前公屏大喊 `rua～杀～戮～光～环～`，高速旋转（客户端平滑锁定头身并视觉悬浮 `0.2` 格）、16 格内自动追击并模拟左键连点；严格遵循高版本武器冷却与 `enable_pvp`，不误伤队友。转速（`15..165`，默认 `75°/t`）、点击间隔（`1..10`，默认 `1` tick）与伤害倍率（`0.1..1.0`，默认 `0.5×`）支持在 `behavior.yml`、单假人 `overrides.json`、游戏内 GUI 及单次调用中配置。
- **独立举盾原语 `shield_block`（`0x54`）**：轻量 `HAND` 通道举盾能力，自动装备副手盾并持续格挡，支持可选 `target` 平视追踪（防御性锁定不受 `enable_pvp` 限制），支持 `duration_ticks`（`10..200`）与 `stop_on_hit`。
- **支持 `/msg` 私聊接收**：假人现可正常接收 `/msg`、`/tell`、`/w`、`/teammsg` 并上报为定向 `chat` 事件（`channel="whisper"` / `"team"`）。
- **任务结束与击杀/死亡事件**：
  - 新增按需上报的 `task_finished` 事件，为 `follow` 自然超时结束启用通知（`finish_cause="timeout"`）。
  - 为假人 `death` 事件补充结构化击杀来源字段（`damage_source`、`killer_name`、`killer_type`、`killed_by_player` 等），并在假人击杀玩家或其他假人时单独上报 `kill_player` 事件。

#### 性能与稳定性
- **混合增量 3D 寻路升级（Hybrid Repair-A\*）**：改用扁平数组 `ThreadLocal` 工作区与原生二叉最小堆（多假人并发提速约 5×、大幅降低 GC）；新增前瞻校验、遇障小窗局部绕障与追击尾部续接（主线程快照扫描减少 50%~70%），并加固危险格缓冲、防切角、潜行复位与异步任务清理。
- **精准/模糊移动与多 tick 失败精准上报**：为 `move` / `sneak_move` 新增 `coord_mode`（默认 `"ground"` / 可选 `"fuzzy"`）与 `tolerance`，正确适配半砖、农田、地毯等非完整方块站立高度；修复高空不可达目标盲跳问题；`move` 卡死（40 tick）与 `jump` 超时改为精准上报 `FAILED`；`follow` 强制同维度匹配，玩家离线或跨维度 1 秒内快速释放。
- **跟随遥测退避优化**：将 `active_targets`（`pos`、`dist`、`dy`）按 `0.5` 格量化，避免微小抖动阻止遥测退避。

#### 文档更新
- 重写双语模组介绍 `docs/MOD_DESCRIPTION.md`，清理活跃文档中的硬编码能力数量，补充对 **Alan Becker** 与 **月影Yancie** 的致谢，并新增 `docs/RELATED_PROJECTS.md`。
