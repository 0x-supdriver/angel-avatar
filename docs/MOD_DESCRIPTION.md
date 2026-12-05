# AngelAvatar (天使化身)

**Give your AI companion a real body in Minecraft — one that walks, fights, fishes, remembers, and talks back.**

AngelAvatar is a dual-side NeoForge mod for Minecraft 26.1.2 (server-authoritative logic + lightweight client rendering). It spawns high-fidelity fake players — real `ServerPlayer`s with hunger, armor, potions, underwater air, item pickup and tab-list presence — and lets an external AI agent drive them through **33 action primitives**, **zero-latency local survival reflexes**, and a deliberately **token-thrifty telemetry bridge**. No AI connected? It still runs standalone via `/angela` commands.

> **⚠️ REQUIRED PREREQUISITE — PLEASE READ FIRST**
>
> **Fox Model Loader: Revival (version ≥ 2.0) must be installed on both the server and the client.**
>
> This is a **temporary hard dependency**: the mod currently routes YSM 3D model rendering through Fox Model Loader, so the game will refuse to load without it.
>
> **The author (supdriver) is already working on it: the first stable 1.x release will ship with a soft dependency only** — model loading becomes truly optional, and avatars automatically fall back to 2D skins (and then to a built-in placeholder) when no model loader is present. If a strict "no extra prerequisites" install matters to you, wait for that release; otherwise grab the loader and enjoy the beta.

> **🌟 FOR THE FULL EXPERIENCE — THE ASTRBOT SIDE (not Minecraft plugins)**
>
> Out of the box, AngelAvatar is a **body without a brain**: it can walk, survive and be commanded, but the personality, memory and conversation live outside Minecraft. For the complete companion experience you need three pieces, and **two of them are AstrBot plugins — they are installed in AstrBot's built-in plugin marketplace, NOT in your Minecraft server's `plugins/` or `mods/` folder**:
>
> 1. **[AstrBot](https://github.com/AstrBotDevs/AstrBot)** — the open-source AI agent runtime. Runs next to your Minecraft server (or anywhere reachable).
> 2. **Angel Avatar plugin** (`astrbot_plugin_angel_avatar`, 天使化身) — **install it from AstrBot's built-in plugin marketplace** (or its [repo](https://github.com/0x-supdriver/angel-avatar-plugin)). It owns the WebSocket bridge, the persona binding, the 33 action tools, the in-game chat pipeline, and the QQ/IM cross-platform side. *It is an AstrBot plugin; do not drop it into the Minecraft server.*
> 3. **Angel Soul plugin** (`astrbot_plugin_angel_memory`, 天使之魂) — **also from AstrBot's built-in plugin marketplace**. Gives the avatar long-term memory and a persistent persona across chat platforms and Minecraft. *Also an AstrBot plugin.*
>
> Then point the mod at it: fill in `astrbot_url`, `astrbot_id` and `astrbot_token` in `config/angelavatar/models.yml` (the plugin's config page generates and shows the token).
>
> **Upstream note:** the mod's WebSocket protocol is built specifically against the **Angel Avatar plugin**, and that pair is the combination we develop and test against. You are free to connect other frontends or write your own integration — the protocol is documented — but I don't support or provide help for those setups: as an individual developer, my focus is this mod and the Angel Avatar plugin.

---

### So what is the mod itself?

Skinning is the garnish; the meal is a **body with instincts and senses**. AngelAvatar's core job is to make a fake player behave like a real survival player on the server side, while keeping the LLM in the loop only where a brain is genuinely needed — so you get long-term companionship without burning tokens every tick.

#### 1. A body, not a hologram
- Full `ServerPlayer` simulation: hunger drain, natural regeneration, armor protection, potion effects, drowning/air supply, dropped-item pickup, and a normal player-list entry.
- Clean separation between `player_id` (1–16 ASCII chars, usable directly with `/tp`, `/give`, etc.) and `display_name` (Unicode/Chinese, used only for nametags and the tab list).
- Avatars persist their dimension, coordinates and rotation across logout/restart (`avatars.json`), and can respawn silently at their respawn point after death.

#### 2. Local instincts, so your LLM doesn't have to micromanage
- **Async 3D A\* pathfinding**: a lightweight read-only voxel snapshot is taken on the main thread; the search runs on a daemon pool. Wall avoidance, automatic edge-sneaking near cliffs, optional bridging/stepping with low-value blocks (dirt, cobblestone, planks…).
- **Combat & survival reflexes**: adaptive kiting (`kite`) with cliff-brake, optional jump-crits (`jump_crit`), and a zero-latency `SurvivalReflex` that — on critical damage — seals narrow entrances (< 3 blocks wide), pillars up, or digs a classic 3-down-1-cap shelter before the LLM even hears about it.
- **Daily life**: boat auto-rowing, bobber-bite fishing (works on land, in boats, and on the shore), safe vs. forced-slot eating, armor auto-equip, mining/placing with proper tool progress, and emotes.

#### 3. Chat that goes both ways
- Real players' public chat is forwarded to the agent as a `chat` event, and the avatar answers **in the game chat**, in its own name, with natural typing-paced lines (long replies are split into several messages automatically).
- Because the brain is AstrBot + Angel Soul, the conversation carries the same persona and long-term memory as your QQ/IM chats — talk in Minecraft in the morning, continue on QQ at night.
- No echo: the avatar's own lines are filtered out of the upstream, so it never replies to itself.
- Chat outranks status noise: a player speaking pre-empts queued low-priority state events, so replies stay snappy even during combat spam.
- No AI connected? `/angela set <player_id> say <text>` (and `/angela debug chat` over RCON) still lets you speak through the avatar.

#### 4. Token-efficient senses
- `telemetry.yml` lets you independently toggle **periodic**, **on-change** and **queryable** per collector: `pose`, `vitals`, `hands`, `hotbar`, `inventory`, `world_env`, `surroundings`, `sight_player`.
- Built-in rate limiting, debouncing, deduplication and **idle exponential backoff** — a quiet avatar can drop to almost zero traffic.
- Bulk data (full inventory, surrounding entities) is fetched on demand through the unified `query` WebSocket endpoint instead of being pushed every second.

#### 5. Ops-friendly by default
- Four readable YAML configs (`common.yml`, `models.yml`, `telemetry.yml`, `behavior.yml`) with balanced / conservative / aggressive / build-server presets.
- `/angela config list|set|reload`, `/angela models [page]`, `/angela set <player_id> online|offline|apply_model|...`, all with tab completion.
- `keep_inventory_on_death`, `enable_pvp`, `invulnerable`, `idle_dura_minu` auto-despawn, and position persistence.
- **Soft compatibility, zero hard cost**: TPA Anywhere (`tpa_anywhere`), WarpUtils (`warputils`) teleport commands and Curios API (`curios`) keep-on-death are auto-detected; grave/corpse mods, Carry On and vehicles stay friendly.

#### 6. Visual layer: YSM model support is an adaptation, not the product
- Avatars render as **YSM 3D models** through the current loader, and degrade gracefully: YSM model → a specified Minecraft account's **2D skin** (`2d_skin_id`) → built-in placeholder skin.
- The client side only adds the lightweight bits that vanilla cannot do — Chinese/Unicode above-head nametags, fallback 2D skins, and model sync.
- This layer is exactly what is being decoupled: once the dependency work lands, you will be able to install AngelAvatar without any model loader and still get a fully functional avatar.

---

### Requirements (Minecraft side)

- **Minecraft**: 26.1.2
- **Mod loader**: NeoForge 26.1.2.130+
- **Required mod**: **Fox Model Loader: Revival ≥ 2.0** (temporary — see the note at the top)
- **Side**: Both — the server drives the logic, the client adds nametags/skins; installing on both is recommended.

**For the full experience (AstrBot side, optional):** AstrBot + the **Angel Avatar plugin** + the **Angel Soul plugin** — the latter two installed from **AstrBot's built-in plugin marketplace** (see the box at the top; they are not Minecraft plugins).

### Status

`1.0.0-beta`. Core flows have passed full regression (mock WebSocket, A–G groups) and multi-hour soak testing (7h+ effective, 1000+ rounds, zero business failures), plus live integration with a real AstrBot + LLM. Treat it as a beta: back up your world, and report issues on the tracker.

### Privacy, Network & AI Disclosure

- **No hardcoded servers, no telemetry, no user-data collection.** Outbound WebSocket connections are made **only** to the user-configured `astrbot_url` with a user-provided `astrbot_token` in `config/angelavatar/models.yml`. Leave it blank and the mod opens no connection at all.
- The mod is designed to bridge Minecraft with user-hosted or user-configured LLM agents (via WebSocket) and was developed with AI-assisted coding tools.
- Open source under the **MIT License**: [https://github.com/0x-supdriver/angel-avatar](https://github.com/0x-supdriver/angel-avatar)

---

# AngelAvatar（天使化身）

**给你的 AI 伙伴一具真正能“活”在 Minecraft 里的身体——会走、会打、会钓鱼、会记得你、也会开口聊天。**

AngelAvatar 是一款面向 Minecraft 26.1.2 的 NeoForge **双端模组**（服务端主导逻辑 + 客户端轻量渲染）。它会在世界里生成高拟真的假玩家——完整的 `ServerPlayer`，具备饥饿、护甲、药水、水下氧气、掉落物拾取与玩家列表展示——并让外部 AI 通过 **33 项动作原语**、**本地零延迟生存反射** 与 **极致省 Token 的遥测桥接** 来驱动它。即使不接 AI，也能用 `/angela` 指令独立运行。

> **⚠️ 必需前置 —— 请先阅读**
>
> **必须同时安装 Fox Model Loader: Revival（版本 ≥ 2.0），服务端与客户端都要装。**
>
> 这是一个**临时的硬依赖**：本模组目前的 YSM 3D 模型渲染走 Fox Model Loader，缺少它游戏会拒绝加载。
>
> **作者（supdriver）已经在处理：1.x 的第一个正式版会保证只保留软依赖**——模型加载将改为真正的可选依赖；未安装模型加载器时，假人会依次降级为 2D 皮肤与内置兜底皮肤。如果你坚持“零额外前置”的安装体验，可以等那个版本；否则装上加载器就能体验这个 beta。

> **🌟 完整体验需要什么 —— AstrBot 侧（不是 MC 插件）**
>
> 开箱即用时，AngelAvatar 是一具**没有大脑的身体**：能走、能活、能听指令，但人格、记忆与对话都在 Minecraft 之外。想要完整体验，需要三样东西，其中**后两样是 AstrBot 插件——请在 AstrBot 内置插件市场安装，不要放进 Minecraft 服务端的 `plugins/` 或 `mods/` 目录**：
>
> 1. **[AstrBot](https://github.com/AstrBotDevs/AstrBot)** —— 开源大模型 Agent 框架，跑在 MC 服务端旁边（或任何能连通的地方）。
> 2. **天使化身插件**（`astrbot_plugin_angel_avatar`）—— **在 AstrBot 内置插件市场搜索安装**（或从[仓库](https://github.com/0x-supdriver/angel-avatar-plugin)安装）。它负责 WebSocket 长连接、人格绑定、33 项动作工具、游戏内聊天管线以及 QQ/IM 跨端能力。**它是 AstrBot 插件，不是 Minecraft 服务端插件。**
> 3. **天使之魂插件**（`astrbot_plugin_angel_memory`）—— **同样在 AstrBot 内置插件市场安装**。为假人提供长期记忆与跨平台一致的人格。**同样是 AstrBot 插件。**
>
> 然后让模组连上它：在 `config/angelavatar/models.yml` 中填入 `astrbot_url`、`astrbot_id` 与 `astrbot_token`（Token 由天使化身插件的配置页生成并展示）。
>
> **上游说明：** 本模组的 WebSocket 协议是**专门针对“天使化身插件”对接**的，这一对组合是我们开发与实测的目标。你也可以接其他前端，或参照协议文档自己写对接，但**我不负责、也不提供帮助**——作为个人开发者，我的重心只有这个模组和“天使化身插件”。

---

### 那这个模组本身在做什么？

皮肤只是点缀，正餐是**一具带本能和感官的身体**。AngelAvatar 的核心，是让假人在服务端表现得像一个真实的生存玩家，只在真正需要“大脑”的地方才让大模型介入——于是你能得到长期陪伴，而不用为每一个 tick 烧 Token。

#### 1. 是一具身体，不是全息投影
- 完整 `ServerPlayer` 模拟：饥饿消耗、自然回血、护甲减伤、药水效果、溺水与氧气、掉落物拾取，并正常出现在玩家列表。
- `player_id`（1–16 位英文/数字/下划线，可被 `/tp`、`/give` 直接匹配）与 `display_name`（支持中文，仅用于头顶名牌与 Tab）彻底分离。
- 下线/重启后原地恢复维度、坐标与朝向（`avatars.json`）；死亡后可静默复活（回到重生点）。

#### 2. 本地本能层，别让大模型干微操
- **后台异步 3D A\* 寻路**：主线程只抓一份只读体素快照，搜索跑在守护线程池。支持绕墙、悬崖边缘自动潜行，以及可选的低价值方块（泥土/圆石/木板等）搭桥垫脚。
- **战斗与濒危反射**：自适应拉开距离的放风筝（`kite`，后退前先探崖刹停）、可选跳劈（`jump_crit`）；濒死受击时零延迟触发 `SurvivalReflex`——堵住 < 3 格宽的入口、原地垫高，或经典“挖三填一”，等大模型反应过来之前它已经活下来了。
- **日常起居**：坐船自动划行、浮标咬钩自动钓鱼（岸上/船上都行）、安全进食与强制槽位进食、自动穿甲、带真实挖掘进度的挖放方块、表情演出。

#### 3. 双向聊天，真的能对话
- 真实玩家的公屏发言会作为 `chat` 事件转发给外部 AI，假人则以**自己的名字在游戏公屏作答**，按模拟打字的节奏逐条发送（长回复自动切块分条）。
- 因为大脑是 AstrBot + 天使之魂，对话沿用你在 QQ/IM 里同一个人格与长期记忆——早上在 MC 里聊的事，晚上在 QQ 上还能接着聊。
- 不会自问自答：假人自己的发言会被过滤，不进入上行事件。
- 聊天优先于状态噪音：玩家开口会抢占积压的低优先级状态事件，战斗刷屏时回复也不至于被堵。
- 没接 AI 也能说：`/angela set <player_id> say <text>`（以及 RCON 下的 `/angela debug chat`）随时能让假人开口。

#### 4. 省 Token 的感官
- `telemetry.yml` 中每一项采集都可独立组合 **定时**、**变更推送**、**可查询**：`pose`、`vitals`、`hands`、`hotbar`、`inventory`、`world_env`、`surroundings`、`sight_player`。
- 内置全局限速、防抖、去重与**空闲指数退避**——安静的假人可以低到几乎零流量。
- 完整背包、周围实体这类大体积数据走统一的 `query` WebSocket 主动查询，而不是每秒推送。

#### 5. 对服主友好
- 四份可读的 YAML 配置（`common.yml`、`models.yml`、`telemetry.yml`、`behavior.yml`），含均衡 / 保守 / 激进 / 建筑服防破坏预设。
- `/angela config list|set|reload`、`/angela models [page]`、`/angela set <player_id> online|offline|apply_model|...`，全参数 Tab 补全。
- 支持 `keep_inventory_on_death`、`enable_pvp`、`invulnerable`、`idle_dura_minu` 无人自动下线与坐标持久化。
- **软兼容、零硬开销**：自动识别 TPA Anywhere（`tpa_anywhere`）、WarpUtils（`warputils`）传送指令与 Curios API（`curios`）死亡保留；对尸体/墓碑、Carry On 与载具保持友好。

#### 6. 视觉层：YSM 模型加载只是重点适配，不是产品本身
- 假人通过当前加载器渲染为 **YSM 3D 模型**，并逐级降级：YSM 模型 → 指定 Minecraft 账号的 **2D 皮肤**（`2d_skin_id`）→ 内置兜底皮肤。
- 客户端只补原版做不到的轻量部分：中文/Unicode 头顶名牌、2D 皮肤兜底与模型同步。
- 这一层正是接下来要解耦的部分：依赖改造完成后，不装任何模型加载器也能安装 AngelAvatar，并获得功能完整的假人。

---

### 运行环境（Minecraft 侧）

- **Minecraft**：26.1.2
- **模组加载器**：NeoForge 26.1.2.130+
- **必需前置**：**Fox Model Loader: Revival ≥ 2.0**（临时，见开头说明）
- **安装侧**：双端——服务端跑逻辑，客户端补名牌/皮肤；建议两端都装。

**完整体验（AstrBot 侧，可选）：** AstrBot + **天使化身插件** + **天使之魂插件**——后两者请在 **AstrBot 内置插件市场**安装（见开头说明，它们不是 Minecraft 插件）。

### 当前状态

`1.0.0-beta`。核心链路已通过 Mock WebSocket 全量回归（A–G 组）与多小时稳态压测（有效 7h+、1000+ 轮、零业务失败），并完成真实 AstrBot + 大模型联调。仍请按 beta 对待：先备份世界，遇到问题请到 issue 区反馈。

### 网络、隐私与 AI 声明

- **不内置任何第三方地址，不收集遥测与用户数据。** 仅当用户在 `config/angelavatar/models.yml` 中显式配置了 `astrbot_url` 与 `astrbot_token` 时，才会向用户指定的服务发起 WebSocket 连接；留空则完全不联网。
- 本模组用于把 Minecraft 与用户自建/自配的大模型 Agent（经 WebSocket）桥接起来，开发过程使用了 AI 辅助编码工具。
- 基于 **MIT 协议** 开源：[https://github.com/0x-supdriver/angel-avatar](https://github.com/0x-supdriver/angel-avatar)
