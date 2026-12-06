# AngelAvatar (天使化身)

**Give your AI companion a real body in Minecraft — one that walks, fights, fishes, remembers, and talks back.**

AngelAvatar is a dual-side NeoForge mod for Minecraft 26.1.2 (server-authoritative logic + lightweight client rendering) with **zero required mod dependencies**. It spawns high-fidelity fake players — real `ServerPlayer`s with persistent `.dat` inventories, armor, hunger, potions, underwater air, personal bed/respawn anchors, and tab-list presence — and lets an external AI agent drive them through **39 action primitives**, **zero-latency local survival reflexes**, a **native in-game config & inventory GUI**, and a **token-thrifty telemetry bridge**. No AI connected? It still runs standalone via `/angela` commands and the in-game UI.

> **✅ ZERO REQUIRED DEPENDENCIES — OPTIONAL 3D MODEL LOADERS**
>
> **AngelAvatar runs out of the box with no extra mod dependencies.**
>
> 3D model loaders are **100% optional** and degrade gracefully in 3 tiers:
> 1. **Yes Steve Model (`yes_steve_model`, MC 26.1.2 NeoForge)** — primary upstream support via zero-compile-dependency `/ysm` integration.
> 2. **Fox Model Loader: Revival (`foxmodelloader`)** — optional isolated backward compatibility.
> 3. **2D Minecraft Skin / Built-in Fallback** — works natively with zero model loaders installed (`2d_skin_id` or built-in placeholder skin).

> **🌟 FOR THE FULL EXPERIENCE — THE ASTRBOT SIDE (not Minecraft plugins)**
>
> Out of the box, AngelAvatar is a **body without a brain**: it can walk, survive, be equipped via GUI, and be commanded, but the personality, memory and conversation live outside Minecraft. For the complete companion experience you need three pieces, and **two of them are AstrBot plugins — they are installed in AstrBot's built-in plugin marketplace, NOT in your Minecraft server's `plugins/` or `mods/` folder**:
>
> 1. **[AstrBot](https://github.com/AstrBotDevs/AstrBot)** — the open-source AI agent runtime. Runs next to your Minecraft server (or anywhere reachable).
> 2. **Angel Avatar plugin** (`astrbot_plugin_angel_avatar`, 天使化身) — **install it from AstrBot's built-in plugin marketplace** (or its [repo](https://github.com/0x-supdriver/angel-avatar-plugin)). It owns the WebSocket bridge, the persona binding, the 39 action tools, the in-game chat pipeline, and the QQ/IM cross-platform side. *It is an AstrBot plugin; do not drop it into the Minecraft server.*
> 3. **Angel Soul plugin** (`astrbot_plugin_angel_memory`, 天使之魂) — **also from AstrBot's built-in plugin marketplace**. Gives the avatar long-term memory and a persistent persona across chat platforms and Minecraft. *Also an AstrBot plugin.*
>
> Then point the mod at it: configure `astrbot_url`, `astrbot_id`, and `astrbot_token` directly in the **in-game Config GUI (`/angela ui`)** or `config/angelavatar/models.yml` (the plugin's config page generates and shows the token).
>
> **Upstream note:** the mod's WebSocket protocol is built specifically against the **Angel Avatar plugin**, and that pair is the combination we develop and test against. You are free to connect other frontends or write your own integration — the protocol is documented — but I don't support or provide help for those setups: as an individual developer, my focus is this mod and the Angel Avatar plugin.

---

### What Makes AngelAvatar Feel Alive?

Skinning is the garnish; the meal is a **body with instincts, senses, and vanilla-faithful physics**. AngelAvatar's core job is to make a fake player behave like a real survival player on the server side, while keeping the LLM in the loop only where a brain is genuinely needed — so you get long-term companionship without burning tokens every tick.

#### 1. A Real Survival Body, Not a Hologram
- Full `ServerPlayer` simulation: hunger drain, natural regeneration, armor protection, potion effects, drowning/air supply, vanilla nearby item pickup, and normal tab-list presence.
- **Persistent inventory & crash-safe auto-save**: loads and saves real vanilla `.dat` playerdata across server restarts and `online`/`offline` toggles, backed by 30-second periodic + 2-second inventory-dirty auto-saves so unexpected crashes don't wipe gear.
- **Personal bed & respawn anchor**: right-clicking a bed or respawn anchor sets a real `RespawnConfig` (cross-dimension capable, persisted in `avatars.json`), with multiplayer sleep-ratio exemption (`SleepStatusMixin`) so fake players never block night-skipping.
- Clean separation between `player_id` (1–16 ASCII chars, usable directly with `/tp`, `/give`, etc.) and `display_name` (Unicode/Chinese, rendered above-head and in the tab list).

#### 2. Local Instincts & Vanilla-Faithful Combat (39 Built-in Capabilities)
- **Async 3D A\* pathfinding**: read-only voxel snapshot on the main thread, search on a daemon pool — wall avoidance, 1-block auto step-up, ladder/vine/scaffolding climbing (`#minecraft:climbable`), water buoyancy, automatic edge-sneaking near cliffs, and optional bridging.
- **Combat & zero-latency survival reflexes**:
  - Vanilla 3D eye-to-AABB reach (`3.0` blocks for entities, `4.5` blocks for blocks) and pure vanilla falling jump-crits (`!onGround && fallDistance > 0`).
  - `attack` & `kite` with 16-block A\* chase and `until_dead=true`; `frenzy_attack` (indiscriminate melee clearing that shouts the skill name in chat); `use_item` with `slot` switching, `target` LOS auto-repositioning, `shots` multi-shot, automatic crossbow load-and-fire (Quick Charge & offhand fireworks aware), and loyalty trident return waiting.
  - Zero-latency `SurvivalReflex`: automatic **creeper close-range shield reflex (`shield_creeper`)** whenever carrying a shield, plus low-health narrow-entrance sealing (`seal_entrance`), pillaring (`pillar_up`, up to 16 blocks), and 3-down-1-cap shelter (`bury_shelter`).
- **Daily life & lively `IDLE` micro-behaviors**: Animation-vs-Minecraft sequential hotbar/bag hand switching (`HandItemSwitcher`), full ~32-tick eating animations, vanilla boat rowing physics, bobber-bite fishing, container storage (`store_items`), furnace smelting (`use_furnace`), handoff `drop_item` (inventory + offhand), and 3 interruptible idle micro-behaviors (`fidget_bag`, `look_around`, `peek_container`).
- **Strict FIFO Task Queue**: exposes `interruptible` & `scheduling_hint` to the LLM; supports `queue=true` / `preempt=false` (including during cooldown) and protects atomic actions (`select_slot`, `equip`, survival reflexes) from mid-way preemption.

#### 3. Native In-Game Inventory & Config GUI (Zero Extra Mods)
- **Dedicated `AvatarInventoryScreen`**: right-click any avatar to open its 41-slot inventory with vanilla empty armor/offhand icons, gold-highlighted main-hand slot `0`, a **live right-side status sidebar (Health / Armor / Food bars)**, configurable player access (`read_write` / `read_only` / `op_only`), and OP2 quick-config gear icons.
- **Split `AngelConfigScreen`** (via **Mods → AngelAvatar → Config**, **`/angela ui`**, or the avatar screen, server-side OP2 verified):
  - **Global Mode (4 Tabs)**: live-edit `common.yml`, `behavior.yml`, `telemetry.yml`, and `models.yml` Avatar Manager (add, edit, save & spawn, one-click offline, per-avatar config, delete).
  - **Per-Avatar Sparse Overrides (`overrides.json`)**: override any of 20 per-avatar settings (including per-avatar `keep_inventory_on_death`) with one-click reset to global defaults.

#### 4. Bidirectional Chat & Token-Efficient Senses
- Real players' chat forwards to the agent and avatars reply in-game at natural typing pace (auto-chunked, echo-filtered, chat prioritized over status noise).
- Per-collector `telemetry.yml` (`periodic` / `on_change` / `queryable`) with rate limiting, debouncing, deduplication, and **idle exponential backoff**.
- Smart context without token bloat: item `enchantments`, in-flight `returning_loyalty_tridents` anti-false-alarm hint, live `runtime.active_targets` coordinates/LOS during active targeting, nearby `furnaces` & `player_hands`, `game_mode_change`, and aggregated `player_crouch_spam` (summarizing rapid Shift presses instead of flooding raw shift events).

#### 5. Ops-Friendly & Soft-Compatible
- Full `/angela` command suite with tab completion (`docs/命令手册.md`).
- Auto-detects optional **TPA Anywhere (`tpa_anywhere`)**, **WarpUtils (`warputils`)**, and **Curios API (`curios`)** keep-on-death without hard dependencies.

---

### Requirements (Minecraft side)

- **Minecraft**: `26.1.2`
- **Mod loader**: NeoForge `26.1.2.130+`
- **Required mods**: **None** (Yes Steve Model / Fox Model Loader / Curios / TPA Anywhere / WarpUtils are all optional)
- **Side**: Both — server drives all logic, client provides native GUI, Unicode nametags, and 2D skin fallback.

**For the full experience (AstrBot side, optional):** AstrBot + the **Angel Avatar plugin** + the **Angel Soul plugin** — installed from **AstrBot's built-in plugin marketplace** (not Minecraft plugins).

### Status

`1.1.0-beta` (second public beta release, following `1.0.0-beta`). Verified with 23 framework unit tests, 5 WebSocket bridge loopback tests, 24 automated live-server regression checks, and extended real AstrBot + LLM playtesting. Treat as beta: back up your world and report issues on GitHub.

### Privacy, Network & AI Disclosure

- **No hardcoded servers, no telemetry, no user-data collection.** Outbound WebSocket connections are made **only** to the user-configured `astrbot_url` with a user-provided `astrbot_token`. Leave it blank and the mod opens no network connection at all.
- Designed to bridge Minecraft with user-hosted or user-configured LLM agents (via WebSocket); developed with AI-assisted coding tools.
- Open source under the **MIT License**: [https://github.com/0x-supdriver/angel-avatar](https://github.com/0x-supdriver/angel-avatar)

---

# AngelAvatar（天使化身）

**给你的 AI 伙伴一具真正能“活”在 Minecraft 里的身体——会走、会打、会钓鱼、会记得你、也会开口聊天。**

AngelAvatar 是一款面向 Minecraft 26.1.2 的 NeoForge **双端模组**（服务端主导逻辑 + 客户端轻量渲染），**零强制前置模组**。它会在世界里生成高拟真的假玩家——完整的 `ServerPlayer`，拥有持久化 `.dat` 背包、护甲、饥饿、药水、水下氧气、个人床/重生锚与玩家列表展示——并让外部 AI 通过 **39 项动作原语**、**本地零延迟生存反射**、**游戏内原生背包与配置界面** 以及 **极致省 Token 的遥测桥接** 来驱动它。即使不接 AI，也能通过 `/angela` 指令和游戏内 GUI 独立使用。

> **✅ 零强制前置 —— 可选 3D 模型加载器三级降级**
>
> **不装任何前置模组也能直接启动运行。**
>
> 3D 模型加载器现为**完全可选软依赖**，按三级自动降级：
> 1. **Yes Steve Model（`yes_steve_model`，MC 26.1.2 NeoForge）**：主推正统 YSM，通过零编译依赖的 `/ysm` 软桥接接入。
> 2. **Fox Model Loader: Revival（`foxmodelloader`）**：可选类隔离向后兼容。
> 3. **2D 皮肤 / 内置兜底皮肤**：未装任何模型加载器时自动降级，支持 `2d_skin_id` 或内置占位皮肤。

> **🌟 完整体验需要什么 —— AstrBot 侧（不是 MC 插件）**
>
> 开箱即用时，AngelAvatar 是一具**没有大脑的身体**：能走、能活、能通过 GUI 换装和指令控制，但人格、记忆与对话都在 Minecraft 之外。想要完整体验，需要三样东西，其中**后两样是 AstrBot 插件——请在 AstrBot 内置插件市场安装，不要放进 Minecraft 服务端的 `plugins/` 或 `mods/` 目录**：
>
> 1. **[AstrBot](https://github.com/AstrBotDevs/AstrBot)** —— 开源大模型 Agent 框架，跑在 MC 服务端旁边（或任何能连通的地方）。
> 2. **天使化身插件**（`astrbot_plugin_angel_avatar`）—— **在 AstrBot 内置插件市场搜索安装**（或从[仓库](https://github.com/0x-supdriver/angel-avatar-plugin)安装）。它负责 WebSocket 长连接、人格绑定、39 项动作工具、游戏内聊天管线以及 QQ/IM 跨端能力。**它是 AstrBot 插件，不是 Minecraft 服务端插件。**
> 3. **天使之魂插件**（`astrbot_plugin_angel_memory`）—— **同样在 AstrBot 内置插件市场安装**。为假人提供长期记忆与跨平台一致的人格。**同样是 AstrBot 插件。**
>
> 然后在**游戏内配置界面（`/angela ui`）**或 `config/angelavatar/models.yml` 中填入 `astrbot_url`、`astrbot_id` 与 `astrbot_token` 即可连通（Token 由天使化身插件配置页生成）。
>
> **上游说明：** 本模组的 WebSocket 协议是**专门针对“天使化身插件”对接**的，这一对组合是我们开发与实测的目标。你也可以接其他前端，或参照协议文档自己写对接，但**我不负责、也不提供帮助**——作为个人开发者，我的重心只有这个模组和“天使化身插件”。

---

### 这个模组的核心能力

皮肤只是点缀，正餐是**一具带本能、感官和原版物理的身体**。AngelAvatar 让假人在服务端表现得像一个真实的生存玩家，只在真正需要“大脑”的地方才让大模型介入——于是你能得到长期陪伴，而不用为每一个 tick 烧 Token。

#### 1. 是一具真实的生存身体，不是全息投影
- 完整 `ServerPlayer` 模拟：饥饿消耗、自然回血、护甲减伤、药水效果、溺水与氧气、原版近身掉落物拾取，并正常出现在玩家列表。
- **背包 `.dat` 持久化与防崩溃落盘**：上线显式读取原版玩家 `.dat` 存档，重启与热上下线完整保留背包、盔甲、耐久与血量；配合每 30 秒定时 + 背包变动 2 秒防抖自动落盘，意外崩溃也不丢装备。
- **个人床/重生锚与睡觉豁免**：支持跨维度床/重生锚复活并持久化（`avatars.json`）；内置 `SleepStatusMixin` 豁免多人睡觉比例，假人可躺床演出但不卡全服跳夜。
- `player_id`（1–16 位 ASCII，兼容 `/tp`/`/give`）与 `display_name`（支持中文头顶名牌与 Tab 展示）彻底分离。

#### 2. 本地本能层与原版级战斗（39 项内置能力）
- **后台异步 3D A\* 寻路**：主线程抓只读体素快照、守护线程池搜索；支持绕墙、1 格整块台阶自动跳跃、爬梯/藤蔓/脚手架（`#minecraft:climbable`）、水中浮起防溺水、悬崖自动潜行与可选搭桥。
- **原版级战斗与零延迟保命反射**：
  - 统一原版 3D 眼睛到 AABB 触及距离（实体 3.0 格、方块 4.5 格）与纯原版下落暴击（`!onGround && fallDistance > 0`）。
  - `attack` / `kite` 支持 16 格 3D A* 追击与 `until_dead=true`；新增 `frenzy_attack`（疯狗攻击：公屏大喊技能名，无差别连斩清场）；`use_item` 支持 `slot` 切槽、`target` 隔墙绕障找视野与抛物线瞄准、`shots`（`1..16`）连射、弩自动「装填+发射」（兼容快速装填与副手烟花火箭）、忠诚三叉戟连投自动等飞回。
  - 零延迟 `SurvivalReflex`：身上带盾时**苦力怕贴脸自动切盾面向举盾（`shield_creeper`）**，低血量受击自动堵洞（`seal_entrance`）、原地垫高（`pillar_up`，支持 `2..16` 格并跳过栅栏/墙等非整块方块）或挖三填一（`bury_shelter`）。
- **日常起居与活人感 `IDLE` 待机**：火柴人风格轮询切主手（`HandItemSwitcher`）、完整 32 tick 进食演出、原版划船物理、浮标咬钩钓鱼、只存不取箱子（`store_items`）、自由熔炉交互（`use_furnace`）、支持背包与副手的递出物品（`drop_item`），以及 3 种随时可打断的待机小动作（低头翻包、四处张望、翻箱倒柜）。
- **严格 FIFO 任务队列**：向 AI 暴露 `interruptible` 与 `scheduling_hint`，支持 `queue=true`/`preempt=false` 串行排队（含冷却期排队），并保护 `select_slot`/`equip`/保命动作不被抢占。

#### 3. 零依赖原生背包与配置 GUI（OP2 权限校验）
- **专属假人背包界面（`AvatarInventoryScreen`）**：右键假人即可打开 41 格专属背包，复用原版护甲/副手空槽底图、0 号主手格金框高亮、**右侧实时状态栏（血量/盔甲/饱食度进度条）**、可配置普通玩家背包权限（`read_write`/`read_only`/`op_only`），右上角提供 OP2 快捷配置图标按钮，并双侧拦截右键防止手持三叉戟/弓/盾牌穿透蓄力。
- **拆分式原生配置界面（`AngelConfigScreen`）**（可通过 **Mods → Config**、**`/angela ui`** 或假人背包进入）：
  - **全局模式（4 标签）**：在线可视化编辑并热保存 `common.yml`、`behavior.yml`、`telemetry.yml` 与 `models.yml` 假人列表（新增、编辑、保存并上线、一键下线假人、独立配置、删除）。
  - **单实例模式（`overrides.json`）**：全量 20 项单假人稀疏覆写（含单实例「死亡不掉落」），一键恢复继承全局。

#### 4. 双向聊天与低 Token 智能感官
- 玩家公屏发言转发给 AI，假人按自然打字节奏在公屏作答（长文自动切块、过滤自身回环、聊天优先于状态噪音）。
- `telemetry.yml` 支持按采集器独立配置定时/变化/查询、限速防抖与**空闲指数退避**。
- 智能上下文不上冗余包：物品 `enchantments` 附魔词条、在途忠诚三叉戟 `returning_loyalty_tridents` 防误判提示、`runtime.active_targets` 活跃目标实时坐标与视线、附近熔炉与玩家手持物、`game_mode_change`，以及防风暴汇总事件 `player_crouch_spam`（玩家 2 秒内连按 Shift ≥ 3 次汇总通知 16 格内假人，交由 AI 判断是打招呼还是嘲讽）。

#### 5. 服主友好与软兼容
- 完整 `/angela` 指令集与 Tab 补全（见 [docs/命令手册.md](file:///home/supdriver/bluefish/mods/docs/命令手册.md)）。
- 自动软兼容 **TPA Anywhere（`tpa_anywhere`）**、**WarpUtils（`warputils`）** 与 **Curios API（`curios`）** 死亡保留饰品，无任何硬依赖开销。

---

### 运行环境（Minecraft 侧）

- **Minecraft**：`26.1.2`
- **模组加载器**：NeoForge `26.1.2.130+`
- **必需前置**：**无**（Yes Steve Model / Fox Model Loader / Curios / TPA Anywhere / WarpUtils 均为可选软兼容）
- **安装侧**：双端——服务端主导全部逻辑，客户端提供原生 GUI、中文头顶名牌与 2D 皮肤兜底。

**完整体验（AstrBot 侧，可选）：** AstrBot + **天使化身插件** + **天使之魂插件**——后两者请在 **AstrBot 内置插件市场**安装（不是 Minecraft 插件）。

### 当前状态

`1.1.0-beta`（第二个公测版本，承接首个公测版本 `1.0.0-beta`）。已通过 23 项能力框架单测、5 项 WebSocket 桥接回环测试、24 项实机自动化回归测试，以及真实 AstrBot + 大模型联调验证。仍请按 beta 对待：先备份世界，遇到问题欢迎到 GitHub issue 区反馈。

### 网络、隐私与 AI 声明

- **不内置任何第三方地址，不收集遥测与用户数据。** 仅当用户显式配置 `astrbot_url` 与 `astrbot_token` 时，才会向用户指定的服务发起 WebSocket 连接；留空则完全不联网。
- 本模组用于把 Minecraft 与用户自建/自配的大模型 Agent（经 WebSocket）桥接起来，开发过程使用了 AI 辅助编码工具。
- 基于 **MIT 协议** 开源：[https://github.com/0x-supdriver/angel-avatar](https://github.com/0x-supdriver/angel-avatar)
