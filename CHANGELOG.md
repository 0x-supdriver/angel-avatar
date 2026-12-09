# Changelog

## [1.1.3-beta] - 2026-12-09

> 安全与稳定性修复版本。协议只动两处，都向后兼容、插件不改也能跑：
> `task_finished` 在被同通道新指令顶掉时给 `status=preempted`，被谁顶掉拼进**已有**的 `reason`
> （形如 `被 move 抢占`，不新增 `preempted_by` 字段）；`damage` 的无攻击者伤害把 id 映射成
> `source="环境(窒息)"`（原版机制）或 `source="模组(acid)"`（模组自定义伤害类型），不新增 `damage_type`。
> 协作通知的 `sender_name` 从 `协作系统` 改成模组内硬编码魔数 `协作系统0x1050`，其余字段不变。
> 死亡事件、`surroundings` 手持/游戏模式、`active_targets.pos` 一律保持不变。

### 中文

#### 安全（注入面）
- **移除 `run_command`**：不再向 AI/桥接暴露"整条指令"入口；0x03 槽位改为只读 `query_blocks`（半径 1–4 格，按方块 id 汇总 + 样本坐标，最终去留待拍板）。
- **compat 收口**：`tpa_request` / `tpa_respond` / `warp_teleport` 的 `target` 先解析为在线玩家真实 username 再断言字符集，`name` 校验 `^[A-Za-z0-9_-]{1,32}$`，改走 Brigadier dispatcher 按返回值判成败；默认随模组启用，`common.yml` 的 `compat_teleport_enabled` 与全局配置 GUI 可一键关闭。
- **参数校验硬化**：拒绝 `NaN`/`Infinity`/INT 溢出；`len:min..max` 真正生效（按 code point，STRING 兜底 1024）；schema 外未知键拒绝，调度键走白名单强类型校验，时间窗钳制在 1 小时内。
- **桥接鉴权闸门**：只接受 `dir=s2c` 且已鉴权成功（CONNECTED）的下行帧；非 loopback 强制 `wss://`；单帧/缓冲上限 256 KB、JSON 深度 32，超限断开重连。
- **三道上限**：单帧 `tasks` ≤16、每实例等待队列 ≤64、断线清空队列。
- **say / emote / debug chat**：`say` 剥 `§` 与控制字符、`text` ≤500 字，限速默认**关闭**（`limits.yml` 里 `say_rate_limit_max_messages` 设正数才限速）；`emote` 仅限制 UTF-8 256 字节（不做白名单），YSM 改走假人命令源并始终转义参数；`/angela debug chat` 仅限控制台/RCON 并打审计日志。
- **定位距离**：`look_at` 32 格、`follow` 64 格、`drop_item` 4.5 格；桥接下行改走实例 `CommandSet`，绕过 registry 名字即拒绝。

#### 稳定性 / 正确性
- **死亡重建死循环**：载入 playerdata 后清洗死亡残留；**落盘前**（`saveWithoutId`）对死亡态强制清洗（生命值置 1、deathTime/hurtTime/落差归零、清 buff）；同一 player_id 10 秒内重建 >3 次熔断并置 OFFLINE。
- **主线程不再等网络**：`sendEnvelope` 改为有界队列 + 单 writer 线程（发送 future 不 join，避免对端半关时卡死 writer）。
- **移动/世界门禁**：`move`/`sneak_move` 水平距离 ≤256 格、`wander` 中心 ≤256 格、移动任务时长 ≤6000 tick；`store_items` 仅箱子/木桶并校验 `stillValid`/`canOpen`/`mayInteract`；`mine`/`place`/`bury_shelter`/`seal_entrance` 统一受 `allow_world_modify` 约束，被取消时记 `failed`。
- **限制项外置**：新增 `config/angelavatar/limits.yml`（不进 GUI），移动/跟随/看向/丢弃距离、移动任务时长、`say` 限速、`look_at track` 时长、`query_blocks` 冷却均可调，`/angela config reload` 热生效。
- **PvP**：`enable_pvp=false` 时只拦假人本体造成的近战/横扫；箭、投掷三叉戟、投掷药水保留友伤。
- **苦力怕举盾反射**：排队态去重、苦力怕远离时释放 HAND 通道、日志 40 tick 节流、轮询 2→4 tick。

#### 验收
- 新增 `V23`（compat 注入）、`V24`（死亡重建）、`V08a`/`V08b`（PvP 近战必修 / 远程可选），套件共 25 条。
- `V21`（环境伤害 `source` 读成 `环境(窒息)`）与 `V12`（`surroundings` 保留手持装备）已按定稿口径改成正向断言；`V14`（即时失败补发 `task_finished`）仍待协议定稿，暂不作为回归。

### English

Security & stability release. **Two backward-compatible wire changes**: `task_finished` now reports `status=preempted` when a new same-channel command tops an older one, with the preemptor folded into the **existing** `reason` field (`被 move 抢占`) instead of a new `preempted_by` field; `damage.source` now renders attacker-less damage as `环境(窒息)` for vanilla mechanics or `模组(acid)` for modded damage types instead of a bare id, with no new `damage_type` field; the coop notice identity became the hardcoded magic `协作系统0x1050` (was a guessable natural-language name). Death events, `surroundings` hand/game-mode fields and `active_targets.pos` are deliberately unchanged. What remains: removed `run_command` (0x03 slot now a read-only `query_blocks`, final decision pending), hardened compat command assembly (validated usernames/names, Brigadier dispatch, config + GUI toggle), `ParamSchema` hardening (`NaN`/`Infinity`/overflow, real `len:` limits, strict scheduler-key whitelist), the bridge auth gate plus frame/queue caps and a non-blocking single-writer sender, death-respawn sanitization on both load and save plus a circuit breaker, world-modify gating, melee-only PvP blocking (projectiles keep friendly fire), externalized `limits.yml`, and creeper-shield reflex log throttling.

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
