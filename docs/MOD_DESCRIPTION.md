# AngelAvatar (天使化身)

**Give your AI companion a real body in Minecraft — one that walks, fights, fishes, remembers, and talks back.**

AngelAvatar is a client-and-server NeoForge mod for Minecraft 26.1.2. It brings your AI companion into your world as a living, breathing survival player — with hunger, armor, potions, personal beds, and real presence in the world — driven by **39 built-in abilities**, **instant local survival instincts**, and a **token-thrifty AI bridge**. No AI connected? It still works standalone via `/angela` commands and the in-game menu.

> **✅ ZERO REQUIRED DEPENDENCIES — OPTIONAL YSM 3D MODELS**
>
> **No extra mods are required to play.** AngelAvatar launches cleanly on its own and renders your companion with a 2D Minecraft skin (or a built-in fallback skin).
>
> Want full 3D anime/character models? Install **Yes Steve Model (YSM)** alongside it (optional backward compatibility for **Fox Model Loader: Revival** is also included) — AngelAvatar detects it automatically and upgrades your companion's look with zero extra setup.

> **🌟 FOR THE FULL EXPERIENCE — THE ASTRBOT SIDE (not Minecraft plugins)**
>
> Out of the box, AngelAvatar is a **body without a brain**: it can walk, survive, wear gear, and follow commands, while personality, memory, and conversation live outside Minecraft. For the complete companion experience you need three pieces, and **two of them are AstrBot plugins — install them from AstrBot's built-in plugin marketplace, NOT in your Minecraft server's `plugins/` or `mods/` folder**:
>
> 1. **[AstrBot](https://github.com/AstrBotDevs/AstrBot)** — the open-source AI agent runtime. Runs next to your Minecraft server (or anywhere reachable).
> 2. **Angel Avatar plugin** (`astrbot_plugin_angel_avatar`, 天使化身) — **install it from AstrBot's built-in plugin marketplace** (or its [repo](https://github.com/0x-supdriver/angel-avatar-plugin)). It owns the WebSocket bridge, persona binding, in-game chat pipeline, and QQ/IM cross-platform side. *It is an AstrBot plugin; do not drop it into the Minecraft server.*
> 3. **Angel Soul plugin** (`astrbot_plugin_angel_memory`, 天使之魂) — **also from AstrBot's built-in plugin marketplace**. Gives your companion long-term memory and a consistent persona across chat platforms and Minecraft. *Also an AstrBot plugin.*
>
> Then connect them in seconds: open the in-game config menu (`/angela ui`) or `config/angelavatar/models.yml` and fill in your `astrbot_url`, `astrbot_id`, and `astrbot_token`.
>
> **Upstream note:** the mod's WebSocket protocol is built specifically against the **Angel Avatar plugin**, and that pair is the combination we develop and test against. You are free to connect other frontends or write your own integration — the protocol is documented — but I don't support or provide help for those setups: as an individual developer, my focus is this mod and the Angel Avatar plugin.

---

### What Makes AngelAvatar Feel Alive?

Pretty models are the garnish; the real heart of AngelAvatar is **a body with instincts, habits, and personality**. The mod handles moment-to-moment survival locally and only wakes up the AI when a real decision or conversation is needed — so your companion feels responsive all day without burning through tokens.

#### 1. A Real Companion, Not a Hologram
- **Full survival life**: gets hungry, heals naturally, wears armor, drinks potions, swims for air, picks up nearby items, and keeps their gear and personal bed/respawn anchor across sessions.
- **Multiplayer-friendly**: can lie in a bed to sleep alongside you, yet never holds up night-skipping for the rest of the server.
- **Little human habits**: when nothing is going on, they won't just freeze like a statue — they'll flip through their hotbar with an Animation-vs-Minecraft-style scroll, glance around at nearby players, or peek into a chest with real open/close animations.
- **Right-click to interact**: open your companion's backpack anytime to check their health, armor, and hunger at a glance, or hand them gear directly (with configurable permissions for regular players).

#### 2. Local Instincts & Clever Touches
- **Built-in lightweight pathfinding**: smoothly navigates around walls, climbs ladders and vines, swims out of water, steps up ledges, and automatically sneaks near cliff edges so they don't casually walk off a ravine.
- **Combat with real personality**:
  - Kites enemies while watching for cliffs, lands natural jump-crits, and handles ranged weapons properly — walking around walls to find a clear shot, loading and firing crossbows (including offhand firework rockets!), and waiting for Loyalty tridents to fly back.
  - Feeling outnumbered? They even have a **Frenzy Attack** mode that clears nearby mobs one after another — and **shouts the skill name in chat** when they trigger it.
- **Zero-latency survival reflexes**:
  - Carry a shield and a Creeper sneaks up? They'll **instantly whip out the shield and face the Creeper** before it blows.
  - Low on health under attack? Before the AI even finishes thinking, they'll seal a narrow tunnel, pillar up to safety, or dig a classic 3-down-1-cap emergency shelter.
- **Daily life**: rows boats with real paddling feel, fishes by watching the bobber, eats food with full chewing animations, deposits items into chests, uses furnaces freely (even trying goofy recipes if the AI wants to!), and hands items directly to you.

#### 3. Two-Way Chat & Playful Social Awareness
- Talk to them right in game chat and they'll answer in their own name at a natural typing pace (long thoughts split into readable messages automatically, and chat always takes priority over background status noise).
- Paired with AstrBot + Angel Soul, they share the **same memory and persona across Minecraft and QQ/IM** — chat in-game in the morning, keep talking on QQ at night.
- **Playful details**: they can notice what you're holding, read item enchantments, know when a Loyalty trident is still flying back (so they don't panic thinking they lost it!), and even **catch when you rapidly spam Shift at them** — letting the AI decide for itself whether you're saying hello or taunting them.

#### 4. Token-Thrifty by Design
- Every sense (position, health, held items, surroundings, nearby players) is independently configurable, with built-in rate limiting, deduplication, and **idle exponential backoff** — a quiet companion uses almost zero tokens.
- Heavy snapshots (full inventory, nearby blocks and entities) are only fetched when the AI actually asks for them, instead of spamming every second.

#### 5. Visuals & Easy Management
- **Optional YSM 3D models**: seamlessly renders **Yes Steve Model** 3D characters (with optional Fox Model Loader compatibility), and cleanly falls back to any Minecraft account's 2D skin or a built-in skin when no model loader is installed. Supports Chinese/Unicode nametags above their head and in the tab list.
- **Easy for players & server admins**: manage companions, bring them online/offline, tweak global or per-companion rules in-game (`/angela ui` or **Mods → Config**) or via clean YAML files and `/angela` commands. Soft-compatible with TPA Anywhere, WarpUtils, and Curios API.

---

### Requirements (Minecraft side)

- **Minecraft**: `26.1.2`
- **Mod loader**: NeoForge `26.1.2.130+`
- **Required mods**: **None** (Yes Steve Model / Fox Model Loader / Curios / TPA Anywhere / WarpUtils are all optional)
- **Side**: Both — server drives the companion, client adds nametags, 2D skin fallback, and the in-game UI.

**For the full experience (AstrBot side, optional):** AstrBot + the **Angel Avatar plugin** + the **Angel Soul plugin** — installed from **AstrBot's built-in plugin marketplace** (not Minecraft plugins).

### Status

`1.1.0-beta` — second public beta release (following `1.0.0-beta`). Back up your world before trying beta builds, and feel free to report issues or ideas on GitHub.

### Privacy, Network & AI Disclosure

- **No hardcoded servers, no telemetry, no user-data collection.** Outbound WebSocket connections are made **only** to the user-configured `astrbot_url` with a user-provided `astrbot_token`. Leave it blank and the mod opens no network connection at all.
- Designed to bridge Minecraft with user-hosted or user-configured LLM agents (via WebSocket); developed with AI-assisted coding tools.
- Open source under the **MIT License**: [https://github.com/0x-supdriver/angel-avatar](https://github.com/0x-supdriver/angel-avatar)

---

# AngelAvatar（天使化身）

**给你的 AI 伙伴一具真正能“活”在 Minecraft 里的身体——会走、会打、会钓鱼、会记得你、也会开口聊天。**

AngelAvatar 是一款面向 Minecraft 26.1.2 的 NeoForge **双端模组**。它把你的 AI 伙伴带进方块世界，化身为一个真正参与生存的玩家——会饿、会穿甲、会喝药、会睡自己的床——由 **39 项内置能力**、**本地零延迟生存本能** 与 **极致省 Token 的 AI 桥接** 共同驱动。即使暂不接入 AI，也可以通过 `/angela` 指令和游戏内界面独立体验。

> **✅ 零强制前置 —— 可选 YSM 3D 模型视觉加持**
>
> **不装任何前置模组就能直接启动游玩。** 裸跑时假人会自动使用指定 Minecraft 账号的 2D 皮肤或内置兜底皮肤。
>
> 想要精致的 3D 角色模型？只需额外装上 **Yes Steve Model（YSM）**（同时保留对 **Fox Model Loader: Revival** 的可选兼容），模组会自动识别并无缝切换，无需额外折腾。

> **🌟 完整体验需要什么 —— AstrBot 侧（不是 MC 插件）**
>
> 开箱即用时，AngelAvatar 是一具**没有大脑的身体**：能走、能活、能换装、能听指令，而人格、记忆与对话都在 Minecraft 之外。想要完整体验，需要三样东西，其中**后两样是 AstrBot 插件——请在 AstrBot 内置插件市场安装，不要放进 Minecraft 服务端的 `plugins/` 或 `mods/` 目录**：
>
> 1. **[AstrBot](https://github.com/AstrBotDevs/AstrBot)** —— 开源大模型 Agent 框架，跑在 MC 服务端旁边（或任何能连通的地方）。
> 2. **天使化身插件**（`astrbot_plugin_angel_avatar`）—— **在 AstrBot 内置插件市场搜索安装**（或从[仓库](https://github.com/0x-supdriver/angel-avatar-plugin)安装）。它负责 WebSocket 长连接、人格绑定、游戏内聊天管线以及 QQ/IM 跨端能力。**它是 AstrBot 插件，不是 Minecraft 服务端插件。**
> 3. **天使之魂插件**（`astrbot_plugin_angel_memory`）—— **同样在 AstrBot 内置插件市场安装**。为你的伙伴提供长期记忆与跨平台一致的人格。**同样是 AstrBot 插件。**
>
> 装好后，在游戏内配置界面（`/angela ui`）或 `config/angelavatar/models.yml` 中填入 `astrbot_url`、`astrbot_id` 与 `astrbot_token` 即可连通。
>
> **上游说明：** 本模组的 WebSocket 协议是**专门针对“天使化身插件”对接**的，这一对组合是我们开发与实测的目标。你也可以接其他前端，或参照协议文档自己写对接，但**我不负责、也不提供帮助**——作为个人开发者，我的重心只有这个模组和“天使化身插件”。

---

### 为什么它能像“活人”一样陪你玩？

好看的模型只是点缀，真正的核心是**一具自带本能、习惯与温度的身体**。AngelAvatar 把日常生存和微操都交给本地本能层处理，只在真正需要思考和对话时才唤醒大模型——让你能长久陪伴，而不必为每一秒烧掉大量 Token。

#### 1. 是一具真实的生存身体，不是全息投影
- **完整的生存体验**：会掉饥饿、会自然回血、会穿护甲、吃药水、水下憋气、捡掉落物，也能认领自己的床或重生锚，装备与状态在重启后完整保留。
- **贴心的多人细节**：可以和你一起躺床睡觉，但绝不会拖累全服跳夜。
- **有活人感的小习惯**：闲着没事时不会像木头人一样干站着——会像《火柴人 vs Minecraft》那样一格一格翻看自己的快捷栏、四处张望看你、或者好奇地打开旁边的箱子瞄一眼再关上。
- **右键直接互动**：随时右键打开伙伴的背包，侧边就能一眼看到血量、盔甲和饱食度，还能直接塞装备给它（支持按需配置普通玩家的背包权限）。

#### 2. 本地本能与作者的小巧思
- **内置轻量寻路**：省资源的同时效果扎实——自动绕墙、跨台阶、爬梯子与藤蔓、水中浮起防溺水，走到悬崖边还会下意识按住潜行，不会傻傻一脚踩空。
- **有性格的战斗表现**：
  - 近战会拉扯放风筝、探崖刹停、自然跳劈；远程用弓、弩（支持副手烟花火箭！）和三叉戟时，被墙挡住会自己绕出去找视野，弩会自动装填并连射，忠诚三叉戟还会乖乖等它飞回来再继续投。
  - 被一群怪围住怎么办？内置了一招 **「疯狗攻击」**，无差别连斩清场——而且**出招时还会在公屏大喊技能名字**。
- **零延迟保命反射**：
  - 身上带盾时遇到苦力怕贴脸？**不等 AI 思考，立刻切盾转头面向苦力怕举盾硬扛**。
  - 残血挨打时，也会抢在大模型反应过来之前自动堵洞、原地垫高，或使出经典的“挖三填一”保命。
- **烟火气十足的日常**：坐船会像真人一样划桨、岸边船上都能看浮标钓鱼、吃东西有完整的咀嚼过程、会往箱子里存东西、会用熔炉烧东西（甚至允许像萌新一样乱放原料试试看），还能专门转过身来把物品递给你。

#### 3. 双向聊天与会心一笑的互动感知
- 在游戏公屏直接和它说话，它会以自己的名字、按模拟打字的节奏回复你（长回复自动分段发送，聊天永远优先于后台状态噪音）。
- 配合 AstrBot + 天使之魂，它在 **Minecraft 和 QQ/IM 里共享同一份记忆与人格**——早上在游戏里一起盖房子，晚上在 QQ 上还能接着聊。
- **懂梗的小细节**：它看得到你手里拿了什么、读得懂物品附魔、知道自己丢出去的忠诚三叉戟正在飞回来（不会误以为弄丢了）；当你对着它**短时间疯狂连按 Shift 蹲起**时，模组会自动汇总成一条事件告诉它——至于你是在友好打招呼还是在挑衅嘲讽，就交给 AI 自己判断啦！

#### 4. 天生为省 Token 而设计
- 每一项感官（位置、血量、手持物、环境、周围玩家）都能按需开关，自带限速、防抖、去重与**空闲指数退避**——安静陪伴时几乎零开销。
- 背包全貌、周围实体这类大体积信息只在 AI 主动想看时才按需查询，绝不每秒刷屏。

#### 5. 视觉亮点与轻松管理
- **可选 YSM 3D 模型**：原生适配 **Yes Steve Model** 3D 角色（并可选兼容 Fox Model Loader），未装模型加载器时优雅降级为任意正版账号的 2D 皮肤或内置皮肤，支持中文头顶名牌与 Tab 列表展示。
- **服主与玩家都省心**：通过游戏内界面（`/angela ui` 或 **Mods → Config**）就能增删假人、一键上下线、调整全局或单个假人的行为规则，也提供完整的 `/angela` 指令补全与软兼容（TPA Anywhere、WarpUtils、Curios API）。

---

### 运行环境（Minecraft 侧）

- **Minecraft**：`26.1.2`
- **模组加载器**：NeoForge `26.1.2.130+`
- **必需前置**：**无**（Yes Steve Model / Fox Model Loader / Curios / TPA Anywhere / WarpUtils 均为可选）
- **安装侧**：双端——服务端主导行为，客户端补齐中文名牌、2D 皮肤兜底与游戏内界面。

**完整体验（AstrBot 侧，可选）：** AstrBot + **天使化身插件** + **天使之魂插件**——后两者请在 **AstrBot 内置插件市场**安装（不是 Minecraft 插件）。

### 当前状态

`1.1.0-beta` —— 第二个公测版本（承接首个公测版本 `1.0.0-beta`）。仍处于公测阶段，使用前请先备份存档，欢迎到 GitHub 反馈问题与想法。

### 网络、隐私与 AI 声明

- **不内置任何第三方地址，不收集遥测与用户数据。** 仅当用户显式配置 `astrbot_url` 与 `astrbot_token` 时，才会向用户指定的服务发起 WebSocket 连接；留空则完全不联网。
- 本模组用于把 Minecraft 与用户自建/自配的大模型 Agent（经 WebSocket）桥接起来，开发过程使用了 AI 辅助编码工具。
- 基于 **MIT 协议** 开源：[https://github.com/0x-supdriver/angel-avatar](https://github.com/0x-supdriver/angel-avatar)
