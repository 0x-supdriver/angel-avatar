# AngelAvatar (天使化身) — Store Description (EN / 中文)

> 本文件专用于 CurseForge / Modrinth 模组发布页简介维护，与仓库 `README.md` 分离。

---

## English Description (For CurseForge & Modrinth)

# AngelAvatar

**Bring your AI companion into Minecraft as a living, low-token, survival-capable player avatar.**

**AngelAvatar** is a **dual-side (server-driven + lightweight client enhancement) NeoForge mod** (Minecraft 26.1.2) that spawns realistic, controllable player avatars (`AngelFakePlayer`) in your world. Unlike standalone "demo" AI mods that burn tokens on every tick, AngelAvatar separates **high-level persona & long-term memory** (handled externally by your own AI agent, such as AstrBot) from **low-level survival, pathfinding, combat, and telemetry** (handled natively on the server, while the client side adds Chinese above-head nametags and built-in fallback 2D skin support).

Even without connecting an external AI backend, AngelAvatar works standalone—server operators can spawn, customize, and drive avatars directly via `/angela` commands.

---

### Key Features

- **Realistic Player Avatar & 3-Tier Visual Fallback**
  - Appears in the player list and world as a full `ServerPlayer` with hunger, natural regeneration, armor calculation, potion effects, underwater air supply, and item pickup.
  - Supports **YSM 3D models** via *Fox Model Loader: Revival* → falls back to a custom Minecraft account 2D skin (`2d_skin_id`) → falls back to a built-in placeholder skin.
  - Clean separation between `player_id` (1–16 ASCII chars for vanilla commands like `/give`, `/tp`) and `display_name` (supports Unicode/Chinese for nametags & tab list).
- **33 Built-in Capabilities + Local Autonomous Instincts (No LLM Micromanagement)**
  - **Async 3D A\* Pathfinding**: Captures a lightweight read-only voxel snapshot on the main thread and computes paths asynchronously on a daemon thread pool—supports wall avoidance, automatic edge sneaking near cliffs, and optional low-value block bridging/stepping (dirt, cobblestone, planks, etc.).
  - **Combat & Survival Reflex**: Adaptive kiting (`kite`), optional jump-crits (`jump_crit`), and a zero-latency local `SurvivalReflex` that automatically seals narrow entrances (`< 3` blocks wide), pillars up, or digs a 3-down-1-cap shelter when critically injured.
  - **Daily Life & World Actions**: Boat auto-rowing (`move` detects boat riding), automatic bobber-bite fishing (`fish`, works on land and in boats), safe eating vs. forced slot eating (`eat` / `eat_slot`), equipment auto-equip, block mining/placing, and emotes.
- **Token-Efficient Telemetry & Unified Query API (`telemetry.yml`)**
  - Independently toggle `periodic`, `on_change`, and `queryable` per data collector (`pose`, `vitals`, `hands`, `hotbar`, `inventory`, `world_env`, `surroundings`, `sight_player`).
  - Built-in rate limiting, debouncing, deduplication, and **idle exponential backoff**—large snapshots (full inventory, surroundings) are fetched on-demand via a single unified `query` WebSocket endpoint.
- **Highly Configurable & Server-Friendly**
  - Four clean YAML configs (`common.yml`, `models.yml`, `telemetry.yml`, `behavior.yml`) with live `/angela config list|set|reload` management.
  - Supports `keep_inventory_on_death`, `enable_pvp`, `invulnerable`, `idle_dura_minu` auto-despawn, and in-place coordinate persistence (`avatars.json`).
  - **Soft Compatibility** (auto-detected, zero hard dependencies): **TPA Anywhere** (`tpa_anywhere`), **WarpUtils** (`warputils`), **Curios API** (`curios` keep-on-death rule), plus grave/corpse and Carry On / vehicle friendliness.

---

### Requirements & Recommended Ecosystem

- **Required**: Minecraft `26.1.2`, **NeoForge**, and **Fox Model Loader: Revival** (for 3D model rendering & sync).
- **Recommended (Optional, for full AI companionship)**:
  - [AstrBot](https://github.com/AstrBotDevs/AstrBot) — Open-source multi-platform AI chatbot & agent framework.
  - [AngelAvatar AstrBot Bridge Plugin](https://github.com/0x-supdriver/angel-avatar-plugin) — Connects AstrBot to this mod over WebSocket.
  - Angel Soul Plugin (`<optional-soul-plugin-link>`) — Recommended for long-term memory and persistent persona across chat platforms and Minecraft.

---

### Privacy, Network & AI Disclosure

- **Network Transparency**: This mod makes **no** connections to any hardcoded third-party servers and collects **no** telemetry or user data. Outbound WebSocket connections are initiated **only** to the user-configured `astrbot_url` with a user-provided `astrbot_token` in `config/angelavatar/models.yml`. If left blank, no network connection is made.
- **AI Disclosure**: This mod is designed to bridge Minecraft with user-hosted or user-configured LLM agents (via WebSocket) and was developed with AI-assisted coding tools. All source code is open-source under the **MIT License**: [https://github.com/0x-supdriver/angel-avatar](https://github.com/0x-supdriver/angel-avatar).

---

## 中文简介（适用于发布页双语说明 / 国内社区）

# AngelAvatar（天使化身）

**让你的跨平台 AI 伙伴真正“住进” Minecraft 世界——低 Token 消耗、高拟真、适合长线陪伴的双端 AI 假人模组。**

**AngelAvatar（天使化身）** 是一款面向 Minecraft 26.1.2（NeoForge）的**双端假人模组（服务端主导逻辑与桥接 + 客户端轻量化渲染增强）**。不同于把高频游戏快照硬塞给大模型做微操的“快餐式” AI 模组，本模组将**长期记忆与人格**留给外部 AI 框架（推荐配合 AstrBot），而将**寻路、战斗拉扯、钓鱼划船、濒危保命与数据采集降噪**全部下沉到服务端本地算法，并在客户端提供中文头顶名牌与内置兜底 2D 皮肤渲染，实现极低 Token 成本的长线陪伴。

即使不连接外部 AI，本模组也可独立运行——管理员可随时通过 `/angela` 指令生成、配置并直接驱动假人。

---

### 核心特色

- **高拟真假人 & 三级外观降级**
  - 以标准 `ServerPlayer` 存在于世界与玩家列表中，完整支持饥饿消耗、自然回血、护甲属性、药水效果、水下氧气与掉落物拾取。
  - 支持 *Fox Model Loader: Revival* 加载 **YSM 3D 模型** → 缺失时降级为指定 Minecraft 账号的 2D 皮肤 → 兜底使用内置默认皮肤。
  - `player_id`（1–16 位英文/数字/下划线，供 `/give`、`/tp` 等原版指令直接匹配）与 `display_name`（支持中文，仅用于头顶名牌与 Tab 展示）彻底分离。
- **33 项内置能力 + 本地自主本能层（告别 LLM 微操）**
  - **主线程快照 + 后台异步 3D A\* 寻路**：不卡服务端 TPS，支持绕墙、悬崖边缘自动潜行防滑落，以及可选的低价值方块（泥土/圆石/石头/木板等）自动搭桥与垫脚上升。
  - **战斗与濒危保命反射**：支持自适应敌怪速度的放风筝（`kite`）与跳劈（`jump_crit`）；低血量受击时本地零延迟触发 `SurvivalReflex`，自动评估并执行**堵洞（< 3 格宽入口）**、**原地垫高**或**挖三填一**。
  - **日常交互原语**：坐船自动识别划行、岸上/船上自动监测浮标咬钩钓鱼（`fish`）、安全进食与强制指定槽位进食（`eat` / `eat_slot`）、自动穿甲/切副手、挖放方块与表情演出。
- **极致省 Token 的数据采集与统一查询（`telemetry.yml`）**
  - 每个采集项均可自由组合 `periodic`（定时）、`on_change`（变更）、`queryable`（主动查询）三开关；内置全局限速、防抖、去重与**无变化退避降级降速**。
  - 完整背包与周围环境等大体积数据默认走统一 `query` 主动查询接口，日常挂机几乎零额外 Token 消耗。
- **完善的运维配置与多模组软兼容**
  - 提供 `common.yml`、`models.yml`、`telemetry.yml`、`behavior.yml` 四份清晰配置（含均衡/保守/激进/建筑服防破坏策略注释），支持 `/angela config list|set|reload`、`/angela models [page]` 与 `/angela set <id> online|offline` 热管理。
  - 支持假人独立死亡保留物品栏（`keep_inventory_on_death`）、无人超时自动下线（`idle_dura_minu`）与原地上下线坐标持久化。
  - **按需软兼容**（未安装零依赖、零开销）：自动适配 **TPA Anywhere**、**WarpUtils** 传送指令与 **Curios API** 死亡保留饰品，并对尸体/墓碑及骑乘/Carry On 保持良好兼容。

---

### 依赖与推荐生态

- **必需前置**：Minecraft `26.1.2`、**NeoForge**、**Fox Model Loader: Revival**。
- **推荐配合（非强制依赖，搭配可获得最佳长线陪伴体验）**：
  - [AstrBot](https://github.com/AstrBotDevs/AstrBot)（开源跨平台大模型聊天与 Agent 框架）
  - [AngelAvatar 配套 AstrBot 桥接插件](https://github.com/0x-supdriver/angel-avatar-plugin)
  - 天使之魂插件（`<optional-soul-plugin-link>`，用于跨平台长期记忆与人格延续）

---

### 网络安全与开源声明

- 本模组不内置任何第三方远端地址，不收集玩家隐私数据；仅在用户在 `models.yml` 中显式配置了 `astrbot_url` 与 `astrbot_token` 后，才会向用户指定的本地/私有服务发起 WebSocket 连接。
- 本模组基于 **MIT 协议** 开源：[https://github.com/0x-supdriver/angel-avatar](https://github.com/0x-supdriver/angel-avatar)。
