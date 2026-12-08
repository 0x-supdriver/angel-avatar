# AngelAvatar (天使化身)

**Bring your AI companion into Minecraft as a survival player — walking, fighting, crafting, fishing, and chatting alongside you.**

AngelAvatar is a client-and-server NeoForge mod for Minecraft 26.1.2. It adds an AI-controlled companion to your world with full survival mechanics, local autonomous behaviors, and an optional AI bridge. Without an AI connected, it still works standalone via `/angela` commands and the in-game config menu.

> **✅ ZERO REQUIRED DEPENDENCIES — OPTIONAL 3D MODELS**
>
> **No extra mods are required to play.** AngelAvatar runs on its own and renders your companion using a 2D Minecraft skin or the built-in fallback skin.
>
> For 3D character models, install **Yes Steve Model (YSM)** alongside it (optional compatibility for **Fox Model Loader: Revival** is also included). AngelAvatar detects installed model loaders automatically.

> **🌟 FULL EXPERIENCE — ASTRBOT SIDE (NOT MINECRAFT PLUGINS)**
>
> Standalone AngelAvatar provides the in-game body and local actions. Personality, long-term memory, and conversation run outside Minecraft via AstrBot. **The two plugins below are AstrBot plugins — install them from AstrBot's built-in plugin marketplace, NOT in your Minecraft server's `plugins/` or `mods/` folder:**
>
> 1. **[AstrBot](https://github.com/AstrBotDevs/AstrBot)** — open-source AI agent runtime.
> 2. **Angel Avatar plugin** (`astrbot_plugin_angel_avatar`, 天使化身) — install from AstrBot's plugin marketplace (or its [repo](https://github.com/0x-supdriver/angel-avatar-plugin)). Handles the bridge connection, persona binding, in-game chat, and QQ/IM cross-platform messaging.
> 3. **Angel Soul plugin** (`astrbot_plugin_angel_memory`, 天使之魂) — install from AstrBot's plugin marketplace. Provides long-term memory and a consistent persona across chat platforms and Minecraft.
>
> To connect, open `/angela ui` (or `config/angelavatar/models.yml`) and fill in `astrbot_url`, `astrbot_id`, and `astrbot_token`.
>
> **Upstream note:** The mod's protocol is developed and tested specifically against the **Angel Avatar plugin**. You may connect other frontends using the documented protocol, though third-party setups are not officially supported.

---

### What's Inside

#### Everyday Survival & Companionship
- **Full survival player**: Gets hungry, regenerates health, wears armor, drinks potions, swims for air, picks up drops, and keeps their gear and personal bed/respawn anchor across restarts. They can sleep in a bed with you without holding up night-skipping on multiplayer servers.
- **Daily life & exploration**: Navigates around terrain, climbs ladders and vines, digs and places blocks, fishes from shore or boat, rows boats, eats food, uses chests and furnaces, and hands items directly to you. Right-click them anytime to inspect their health, hunger, armor, and backpack or pass them gear.
- **Combat & ranged weapons**: Handles melee fights as well as bows, crossbows (including offhand firework rockets), and Loyalty tridents (waiting for the trident to return before throwing again), moving around obstacles to get a clear shot.
- **In-game chat & cross-platform memory**: Chat with them directly in Minecraft; replies arrive with natural typing pacing and automatic message splitting. With AstrBot + Angel Soul, they share the same memory and persona across Minecraft and QQ/IM.
- **Appearance & controls**: Supports YSM 3D models (and Fox Model Loader), 2D player skins, Chinese/Unicode nametags, and tab-list display. Manage companions, permissions, and behavior presets via `/angela ui`, **Mods → Config**, `/angela` commands, or YAML configs.

#### Fun Little Details
- **Frenzy Attack**: When surrounded, they can shout `<Name> 疯狗攻击！` in chat and charge into nearby mobs with sprint combos and jump-crits (without hitting fellow companions).
- **Kill Aura**: Shouts `<Name> rua～杀～戮～光～环～` in chat, then spins rapidly in place while mimicking a left-click auto-clicker to swing at every mob within melee reach (excluding fellow companions). Because it strictly follows modern Minecraft's weapon attack cooldown, clicking that fast never lets the bar recharge — not strong at all, just hilarious to watch.
- ***Animation vs. Minecraft*-style hotbar flipping**: When switching items, they visibly scroll slot by slot through their hotbar before snapping the target item into their main hand.
- **Kiting & cliff-edge braking**: In melee combat, they weave back while attacks are on cooldown, brake and sidestep immediately if there's a cliff or lava behind them, and time jump-crits on the way down.
- **Crafting table showmanship**: When crafting, they face the crafting table, cycle through ingredients in hand with little swings before holding up the finished item, and can step through prerequisite recipes automatically.
- **Idle fidgets**: When nothing is going on, they occasionally flip through their hotbar, glance around at nearby players or animals, or peek into a nearby chest and close it without taking anything.
- **Instant survival reflexes**: If a Creeper sneaks up and starts hissing, they immediately raise a shield and face it; when low on health under attack, they can seal off a doorway, pillar up, or dig a classic 3-down-1-cap shelter on the spot.
- **Playful touches**: They notice when you rapidly spam Shift at them (letting the AI decide whether you're saying hello or taunting them), can toss odd items into a furnace like a curious beginner, and show up in a built-in "Question-Mark Fish" fallback skin if no skin is configured.

---

### Requirements (Minecraft side)

- **Minecraft**: `26.1.2`
- **Mod loader**: NeoForge `26.1.2.130+`
- **Required mods**: **None** (Yes Steve Model / Fox Model Loader / Curios / TPA Anywhere / WarpUtils are all optional)
- **Side**: Both — server drives companion behavior; client provides nametags, 2D skin fallback, and the in-game config UI.

**Optional AstrBot stack (for AI chat & memory):** AstrBot + **Angel Avatar plugin** + **Angel Soul plugin** (installed from AstrBot's built-in plugin marketplace, not Minecraft plugins).

### Status

`1.1.2-beta` — public beta. Back up your world before trying beta builds, and report issues or suggestions on GitHub.

### Acknowledgements

- Special thanks to **Alan Becker** and the ***Animation vs. Minecraft*** series for inspiring many of the companion's animations and playful in-game touches.
- Thanks to Bilibili creator **月影Yancie** for inspiring the playful "Kill Aura" auto-clicker spin gag.

### Privacy, Network & AI Disclosure

- **No hardcoded servers, no telemetry, no user-data collection.** Outbound WebSocket connections are made **only** to the user-configured `astrbot_url` with a user-provided `astrbot_token`. Leave it blank and the mod opens no network connection.
- Designed to connect Minecraft with user-hosted or user-configured LLM agents; developed with AI-assisted coding tools.
- Open source under the **MIT License**: [https://github.com/0x-supdriver/angel-avatar](https://github.com/0x-supdriver/angel-avatar)

---

# AngelAvatar（天使化身）

**让你的 AI 伙伴作为一名真实的生存玩家进入 Minecraft，陪你跑图、打怪、合成、钓鱼、聊天。**

AngelAvatar 是一款面向 Minecraft 26.1.2 的 NeoForge **双端模组**。它把 AI 伙伴以假人玩家的形式带进游戏世界，具备完整的生存机制、本地自主行为以及可选的 AI 桥接能力。暂不接入 AI 时，也可以通过 `/angela` 指令和游戏内界面独立体验。

> **✅ 零强制前置 —— 可选 3D 模型**
>
> **不装任何前置模组即可直接启动。** 裸跑时假人会使用指定账号的 2D 皮肤或内置兜底皮肤。
>
> 如需 3D 角色模型，额外安装 **Yes Steve Model（YSM）** 即可（同时保留对 **Fox Model Loader: Revival** 的可选兼容），模组会自动识别。

> **🌟 完整体验需要什么 —— AstrBot 侧（不是 MC 插件）**
>
> 单独安装模组时，提供的是游戏内的身体与本地行动能力；人格、长期记忆与对话运行在 Minecraft 之外的 AstrBot 侧。**以下后两项均为 AstrBot 插件，请在 AstrBot 内置插件市场安装，不要放进 Minecraft 服务端的 `plugins/` 或 `mods/` 目录：**
>
> 1. **[AstrBot](https://github.com/AstrBotDevs/AstrBot)** —— 开源大模型 Agent 框架。
> 2. **天使化身插件**（`astrbot_plugin_angel_avatar`）—— 在 AstrBot 内置插件市场安装（或从[仓库](https://github.com/0x-supdriver/angel-avatar-plugin)获取）。负责桥接连接、人格绑定、游戏内聊天以及 QQ/IM 跨端消息。
> 3. **天使之魂插件**（`astrbot_plugin_angel_memory`）—— 在 AstrBot 内置插件市场安装。提供长期记忆与跨平台一致的人格。
>
> 在游戏内配置界面（`/angela ui`）或 `config/angelavatar/models.yml` 中填入 `astrbot_url`、`astrbot_id`、`astrbot_token` 即可连通。
>
> **上游说明：** 本模组的通信协议专门针对“天使化身插件”开发与实测。你可以参照协议文档对接其他前端，但不对第三方对接提供官方支持。

---

### 模组里有哪些好玩的？

#### 日常生存与陪伴
- **完整的生存玩家**：会掉饥饿、自然回血、穿护甲、喝药水、水下憋气、捡掉落物，也能认领自己的床或重生锚，装备与状态在重启后完整保留。可以和你一起躺床睡觉，且不会拖累多人服跳夜。
- **跑图与日常**：会绕障寻路、爬梯子和藤蔓、挖放方块、在岸边或船上钓鱼、划船、吃东西、存取箱子、用熔炉烧东西，也会转身把物品递给你。随时右键伙伴就能查看血量、饱食度、护甲与背包，直接塞装备给它。
- **近战与远程战斗**：近战会走位打怪，远程支持弓、弩（含副手烟花火箭）和忠诚三叉戟（会等三叉戟飞回来再继续投），被墙挡住还会自己绕出去找视野。
- **公屏聊天与跨端记忆**：在游戏里直接打字聊天，它会按模拟打字的节奏分段回复。搭配 AstrBot + 天使之魂后，在 Minecraft 和 QQ/IM 里共享同一份记忆与人格。
- **外观与管理**：支持 YSM 3D 模型（兼容 Fox Model Loader）、2D 皮肤、中文头顶名牌与 Tab 列表显示；通过 `/angela ui`、**Mods → Config**、`/angela` 指令或配置文件即可完成全部管理。

#### 作者塞进去的一堆小巧思
- **疯狗攻击**：被围攻或想清场时，会先在公屏大喊一声 `<假人名> 疯狗攻击！`，然后自动锁最近的活物冲刺连斩加跳劈暴击，清场也不会误伤队友假人。
- **杀戮光环**：发动前先在公屏大喊一声 `<假人名> rua～杀～戮～光～环～`，随后原地高速陀螺转圈并模拟鼠标连点左键，无差别挥砍周围近战范围内的生物（不误伤队友假人）；伤害严格按高版本武器攻击冷却结算，连点太快武器 CD 根本转不出来——不强，但是很好玩。
- **《火柴人 VS 我的世界》式翻包切手**：切物品时会像动画里那样一格一格翻过去预览，最后“啪”地切到主手。
- **风筝走位与悬崖急刹跳劈**：近战冷却没好且离怪太近时会边拉扯边后撤，发现身后是悬崖或岩浆立刻刹停改横移，还会卡着下落时机打跳劈暴击。
- **真打开工作台翻原料的合成演出**：合成时会先面向工作台停顿，再把原料和中间产物挨个切出来挥手比划，最后亮出成品；缺前置材料时还能一层层自动合出来。
- **闲暇摸鱼小动作**：闲着没事会自己翻背包发呆、东张西望盯着路人或小动物看，甚至手贱掀开旁边的箱子盖瞄一眼再关上（只看不拿）。
- **保命本能反射**：苦力怕贴脸或开始蓄爆时，立刻切盾锁头面向它举盾硬扛；残血挨打会自动判断堵门、原地垫高，或者直接使出经典的“挖三填一”钻坑封顶。
- **其他活人细节**：看得懂你对着它疯狂连按 Shift 蹲起（至于你是在打招呼还是在挑衅，交给 AI 自己判断）、熔炉允许像萌新一样塞各种奇怪物品试错、没配皮肤时会顶着内置的“问号鱼”兜底皮肤出场。

---

### 运行环境（Minecraft 侧）

- **Minecraft**：`26.1.2`
- **模组加载器**：NeoForge `26.1.2.130+`
- **必需前置**：**无**（Yes Steve Model / Fox Model Loader / Curios / TPA Anywhere / WarpUtils 均为可选）
- **安装侧**：双端——服务端负责假人行为，客户端负责中文名牌、2D 皮肤兜底与游戏内配置界面。

**可选 AstrBot 侧（用于 AI 对话与记忆）：** AstrBot + **天使化身插件** + **天使之魂插件**（后两者在 AstrBot 内置插件市场安装，不是 Minecraft 插件）。

### 当前状态

`1.1.2-beta` —— 公测版本。使用前请先备份存档，欢迎到 GitHub 反馈问题与建议。

### 致谢

- 特别感谢 **Alan Becker（艾伦·贝克尔）** 及其系列动画 **《火柴人 VS 我的世界》（*Animation vs. Minecraft*）**，为本模组中的动作演出与互动小巧思提供了重要灵感。
- 感谢 B 站 UP 主 **月影Yancie** 为“杀戮光环”原地高速转圈连点整活提供了灵感。

### 网络、隐私与 AI 声明

- **不内置任何第三方地址，不收集遥测与用户数据。** 仅当用户显式配置 `astrbot_url` 与 `astrbot_token` 时，才会向用户指定的服务发起 WebSocket 连接；留空则完全不联网。
- 本模组用于将 Minecraft 与用户自建/自配的大模型 Agent 桥接，开发过程使用了 AI 辅助编码工具。
- 基于 **MIT 协议** 开源：[https://github.com/0x-supdriver/angel-avatar](https://github.com/0x-supdriver/angel-avatar)
