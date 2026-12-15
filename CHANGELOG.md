# Changelog

## [1.2.0-beta] - 2026-12-15

### English

#### Upgrade notes

- Update the Minecraft server and clients together. The in-game configuration packet format has changed.
- Set a unique `player_id` and a nonempty `astrbot_id` for each avatar. Bot IDs may repeat. Outbound connections still require a unique Bot URL and Bot ID pair.
- **Mod → Bot** supports WS and WSS. Move the old `common.yml` Bot Token into each outbound avatar’s `astrbot_token` in `models.yml`. The global fallback has been removed.
- **Terrain edits are enabled by default.** To prevent automatic digging, bridging and pillaring during movement, set `survival_reflex.allow_world_modify` to `false` in `behavior.yml` and check per-avatar overrides.

#### WebSocket connections

- **Bot → Mod** can run alongside outbound connections. The shared listener starts on `127.0.0.1:6200` by default. On first launch the mod creates `network.yml` and generates a Server Token. Copy it from the Network tab and configure the plugin to connect to `/avatar/{player_id}`.
- All inbound avatars share the Server Token. The plugin sends it in the WebSocket upgrade header. For public WSS, use an external TLS proxy that preserves the path and Authorization header.
- A second connection to an occupied avatar receives HTTP 409. The existing connection stays online. Outbound clients retry with backoff when the plugin reports `already_connected`.
- Changing the listener or rotating the Server Token leaves outbound connections running. After rotation, update the token on all inbound clients.
- The inbound listener retries once after 50 ms if the port is temporarily unavailable during a rebind.
- Avatar `display_name` is now forwarded in both directions: outbound `auth` payloads include `display_name`, inbound HTTP 101 upgrade responses include `X-Avatar-Player-Id` and URL-encoded `X-Avatar-Display-Name`, and both modes include `display_name` in `capabilities` and `runtime` state reports.
- Taking an avatar offline now shows a concise `<display_name>已下线` notice to players while keeping persistence details in server logs and still surfacing save errors. `/angela config reload` now reports failure with invalid entries when a config file fails validation and falls back to its previous valid policy.

#### Avatar chat and cooperation

- **Breaking change**. Only `coop(action=start)` starts cooperation. Use `say(target_player=...)` with the real game ID to coordinate directly. Public messages no longer wake teammates through `coop`.
- Added `chatroom` with `create`, `status`, `leave` and `end`. Creation requires a list of avatar IDs and a fixed lifetime. Public messages remain visible to humans. Only nearby room members receive avatar broadcasts.
- Defaults in `limits.yml` allow 30–300 seconds and 30 messages per room. Leaving or closing starts a 120-second cooldown for each departing member. Rooms close silently and cannot be renewed.

#### Navigation

- Avatars can take wider detours around fences, jump short gaps, climb ladders more reliably and plan a landing in water followed by a route ashore. Dry landings keep their fall limit.
- Avatars try nearby pressure plates before opening fence gates manually and try to close wooden doors and gates they opened after passing through.
- A* no longer treats unknown terrain below a snapshot or in unloaded chunks as solid ground. Routes through wooden doors and closed fence gates follow the opening axis, and avatars avoid opening doors when passing sideways.
- Local path retries now check the block beneath an eight-block descent so avatars can leave a ladder onto a deep staircase.

#### Parkour and potion effects

- Movement and pathfinding account for Speed, Slowness, Jump Boost and attribute modifiers. Routes check jump range, headroom and reachable ledges. Avatars can wait up to 40 ticks for a movement effect to expire before recalculating a jump.
- The `jump` action in `parkour` mode checks the predicted arc and landing support before takeoff. It reports failure when the avatar lands away from the target.
- For level jumps near the range limit, `move` and `jump` in `parkour` mode can take off closer to the edge. This adjustment targets inconsistent refusals across a one-block gap with Slowness IV and Jump Boost I. The landing accuracy target remains 0.20 blocks.

Dedicated server tests covered 27 effect combinations. Of 157 attempts, all 102 actual jumps landed on the target block, with a maximum error of 0.195 blocks. The avatar declined 51 attempts before takeoff and stepped across 4 times. These results predate the takeoff adjustment, which has passed offline tests and awaits [server verification](docs/releases/v1.2.0-beta.md#跑酷专项验收).

#### Automatic terrain edits

- `move` and `sneak_move` try ordinary paths first. If no route is found and terrain edits are allowed, each plan can use up to four edits. A two-block-high opening counts as one edit. Building is limited by available materials. Automatic digging avoids nearby lights and decorations. Wandering and following never trigger this fallback.
- Bridge building now requires crouching, backing up to the edge and aiming at the exposed side of the supporting block for three consecutive ticks. Avatars step onto the new block before planning the next segment, including gaps wider than the four-edit budget.
- Terrain planning cools down for 80 ticks on success. Consecutive failures delay retries by 80, 160, 320 and then 600 ticks. Ordinary pathfinding remains available. Routine replanning preserves the current edit until it finishes or times out.

#### Avatar vision

- Added a reusable server-side visibility check for entities, blocks and points. Each observation uses one absolute bearing clockwise from north, independent of head rotation. Horizontal field of view, 3D range and block occlusion apply at every elevation. When no task controls the view, the avatar turns smoothly toward the observation bearing while keeping its pitch. Visibility takes effect immediately and creates no task events.
- `sight` samples the avatar’s view every 10 ticks and reports the latest `data.summary` every 20 ticks. The no-argument `sight` action requests an early report without shifting the schedule.
- The summary describes nearby hazards, the block under the crosshair and visible points of interest in up to 100 characters. It uses relative directions and preserves modded block IDs. Adjust ray ranges, the number of fan columns and the entry limit (default 4) in `telemetry.yml` under `sight`.
- Chat, damage and death events can include the latest local sample in `data.sight` without an extra state report. This sample may be newer than the plugin cache. An empty `sight` summary clears the cached view.
- `query_blocks` scans in all directions without turning. Counts exclude occluded blocks. Samples give the nearest visible position for each of up to 16 distinct block types.

#### Telemetry

- **Breaking change**. Removed `query`, `query_result`, the `queryable` setting and its in-game toggle. Cache the nine state kinds from individual or batched reports and build `summary` locally. Entity scans use a fixed 16-block range. `query_blocks` remains an `action` with results delivered through `task_finished`.
- Each avatar submits at most one state frame per server tick. Multiple snapshots share a batch.
- New configurations check movement every two ticks, check vitals and inventory slots each tick, and refresh the world environment every second. Existing settings for active collectors are preserved.
- World snapshots follow the overworld clock. Daylight, weather and biome changes trigger an extra refresh.
- **Breaking change**. Replace `surroundings` with `entities` in state kinds and telemetry settings. Avatars send full lists every three ticks by default, including unchanged and empty lists. Use the targeted furnace action for status.
- Entity snapshots now report UUIDs, channels, relative facing and velocity, and type-specific details such as item counts, equipment and targets. Damage events retain their compact format.
- Slot reports skip temporary hand previews and resume on completion or cancellation. Disabled inventory reporting skips slot checks. Unchanged vitals reuse their previous sample.
- `dimension_changed` reports the avatar’s previous and new dimensions. `structure_changed` groups entries and exits for generated structures spanning at least 32 blocks along either horizontal axis.
- `environment_changed` estimates transitions between the surface and caves using skylight, depth and overhead terrain. Structure and terrain changes require two matching samples 10 ticks apart. Reconnecting or changing dimension resets the baseline.
- `nearby_player_death` reports the location and cause of a real player’s death within 16 blocks in the same dimension. The avatar credited with the kill receives the position in `kill_player` only.
- `ore_spotted` groups newly visible diamond, iron and gold ores from the existing sight rays. Each avatar reports a block position at most once per dimension in five minutes, even across reconnects.
- Closing an editable avatar inventory now sends one `inventory_changed` event to that avatar if the player added or removed items. Rearranging stacks, returning items and changes by other viewers do not count. Configure the event in `events.yml`.
- Removed `sight_player`. Existing events now use a shared registry and per-avatar limits in `events.yml`. Chat takes priority over gameplay notifications. Damage reuses recent entity snapshots.

#### Tasks and primitive results

- Removed the minimum mining speed for `mine`, automatic digging and emergency shelters. Tool selection prioritizes harvest eligibility, then speed. Successful `mine` results include `hardness` and `harvestable`. Harvest eligibility does not guarantee drops.
- A targeted `attack` pauses `follow` and its timer. The same task resumes after combat unless stopped or replaced. Paused entries carry `suspended=true` in `runtime.running`.
- **Breaking change**. Schedule delayed actions in the plugin. Remove `start_time`, `end_time` and `timeout_ticks` from tasks and arguments, even when set to zero. `queue`, `preempt`, primitive durations and cooldowns still apply.
- `runtime` snapshots refresh when tasks or cooldowns change. Resolve `target_uuid` against `entities`. Read completed tasks from `task_finished` events. Removed `runtime.done` and `active_targets`.
- Match each action result to its envelope ID (`request_id`) and zero-based `task_index`. Successful actions can return `message`, unsuccessful actions can return `reason`, and both can include structured `result` data such as `query_blocks` counts or missing crafting ingredients.
- Fixed crafting and item use reporting success after a later step failed, including sustained `use_item` actions (such as drinking milk or holding a shield) interrupted when the held item is removed or released before completion. Invalid arguments, unknown actions, disabled abilities and cooldown refusals now return `rejected` without requesting an AI turn.
- Cache and deduplicate by avatar and `task_id`. Send `task_ack` even for silent results, with up to three retries. Only the first delivery with `notify=true` can request an AI turn. Each avatar keeps up to ten unacknowledged results in memory across reconnects for up to five minutes, evicting the oldest first.

---

### 中文

#### 升级说明

- 游戏内配置同步包格式已变更，请同步更新 Minecraft 服务端和客户端。
- 每个假人的 `player_id` 必须全服唯一，`astrbot_id` 必填、允许重复。正向连接仍要求 Bot URL 与 Bot ID 的组合唯一。
- **Mod → Bot** 支持 WS 和 WSS。已取消全局 Bot Token 回退，原先依赖 `common.yml` 的假人需要在 `models.yml` 中分别填写 `astrbot_token`。
- **默认允许修改地形。** 若不希望假人在移动时自动挖墙、搭桥或垫高，请将 `behavior.yml` 中的 `survival_reflex.allow_world_modify` 设为 `false`，并检查单个假人的覆盖配置。

#### WebSocket 连接

- **Bot → Mod** 可与正向连接混用。共享监听器默认在 `127.0.0.1:6200` 启动。首次启动自动创建 `network.yml` 并生成 Server Token。在网络页复制该值，在插件侧通过 `/avatar/{player_id}` 指定假人。
- 所有反向连接共用本服的 Server Token，由插件在 WebSocket 握手请求头中提交。公网 WSS 由外部反代终止 TLS，需保留路径和 Authorization 请求头。
- 已有健康连接的假人会拒绝重复接入，向新连接返回 HTTP 409。正向连接收到插件的 `already_connected` 后会退避重试。
- 修改监听设置或轮换 Server Token 不会中断正向连接。轮换后需在所有反向连接的插件端更新凭据。
- 反向监听重启时若端口暂未释放，延迟 50 毫秒重试一次。
- 正反向连接现均透传假人 `display_name`：正向（M2B）在首帧 `auth` 中携带 `display_name`，反向（B2M）在 HTTP 101 响应头携带 `X-Avatar-Player-Id` 及 URL 编码的 `X-Avatar-Display-Name`，两种模式的 `capabilities` 与 `runtime` 状态帧均携带 `display_name`。
- 精简假人下线提示，正常下线仅向玩家显示「`<display_name>已下线`」，保存细节改写开发日志并保留实际保存失败的错误提示；`/angela config reload` 检测到无效配置时返回失败并列出无效项与回退说明，不再误报重载成功。

#### 假人聊天与协作

- **破坏性变更**。只有 `coop(action=start)` 能发起协作。使用 `say(target_player=真实游戏id)` 定向沟通，私聊不再自动建队，公屏发言不再通过组队唤醒同伴。
- 新增 `chatroom`，支持创建、查询、退出和解散。创建必须指定成员 ID 列表和存活时间。公屏仍对真人可见，仅附近同房假人收到公屏互听事件。
- 聊天室默认持续 30 至 300 秒，全房最多 30 条，退出或解散后个人冷却 120 秒，可在 `limits.yml` 调整。房间不可续期，到期或耗尽额度时静默关闭。

#### 常规寻路

- 扩大绕行栅栏的搜索范围，支持跳过短沟，减少爬梯时在梯脚反复折返。高台落水时可规划入水和上岸路线，干地落差限制保持不变。
- 通过栅栏门时优先尝试踩附近的压力板，未开门再手动交互。穿过自己打开的木门或栅栏门后，假人会尝试回身关门。
- A* 不再把快照下方和未加载区块当作可站立的地面。假人沿门洞方向穿过木门和关闭的栅栏门，侧向经过时不再主动开门。
- 局部重算时补采向下第八格的脚下支撑，修复假人无法沿梯子下到深坑第一阶的问题。

#### 跑酷与药水效果

- 移动和寻路计入速度、缓慢、跳跃提升及属性修饰。按当前能力计算跨沟距离、头顶净空和可攀高差。移动效果即将到期时，假人可在起跳前等待最多 40 tick 再重算。
- `jump` 的 `parkour` 模式在起跳前检查预计轨迹和落点支撑，偏离目标落地时返回失败。
- 同高直跳接近距离上限时，`move` 和 `jump` 的 `parkour` 模式可向边缘多走一步再起跳。针对缓慢 IV 与跳跃提升 I 叠加时跨一格沟偶发拒跳的问题，调整了起跳位置，落点精度目标仍为 0.20 格。

专服测试覆盖 27 种药效组合。157 次尝试中，102 次实际起跳均首次落在目标方块上，最大误差 0.195 格。另有 51 次起跳前拒绝、4 次跨步。上述数据来自起跳位置调整前的版本。调整后已通过离线回归，仍待[专服复测](docs/releases/v1.2.0-beta.md#跑酷专项验收)。

#### 自动越障与地形修改

- `move` 和 `sneak_move` 优先走普通路线。允许修改地形且普通寻路无解时，每次规划最多改动 4 步，挖出两格高的通道算 1 步。搭桥和垫高受背包可用材料限制。自动挖掘避开附近光源和装饰，漫步、跟随不会触发。
- 假人搭桥时潜行倒退到边缘，低头连续 3 tick 瞄准脚下支撑块的外侧面才放置。遇到超过 4 步预算的断桥，站稳在新桥面中心后再续算，等待期间停止预移动。
- 改地形规划成功后冷却 80 tick，连续失败时重试间隔依次为 80、160、320、600 tick。普通寻路不受此冷却限制，常规重算会保留正在执行的改地形步骤，直到完成或超时。

#### 假人视觉

- 新增可复用的服务端可见性判定，支持实体、方块和空间坐标。每次观察指定一个独立于头部朝向的绝对方位角，从正北 0° 顺时针计量。取消俯仰限制，保留水平视场角、三维视距和方块遮挡。视锥立即生效。没有任务占用视角时，假人保持俯仰角，平滑转向观察方位。自动转向不产生任务事件。
- 新增第一人称方块感知 `sight`，每 10 tick 采样，每 20 tick 通过 `data.summary` 上报最新短句。无参 `sight` 原语可提前上报，原定周期不变。
- 视野短句优先描述脚边危险、准星方块和可见设施，以相对方位描述位置，保留模组方块注册名，最多 100 字。可在 `telemetry.yml` 的 `sight` 下调整射程、扇面列数和保留条数（默认 4 条）。
- 聊天、受伤和死亡事件可通过 `data.sight` 携带最新本地样本，不额外发送状态帧。该样本可能比插件缓存更新。收到空的 `sight` 短句时，插件应清除视野缓存。
- `query_blocks` 全向环视，不触发转头。仅统计采样可见的方块，坐标样本按种类各取最近一格，最多 16 种。

#### 状态与事件

- **破坏性变更**。移除 `query`、`query_result`、`queryable` 配置和游戏内主动查询开关。插件从单帧或批量上报中缓存九类状态，本地生成 `summary`。实体扫描范围固定为 16 格。`query_blocks` 保留为 `action` 原语，结果走 `task_finished`。
- 每个假人每个服务端 tick 最多提交一帧状态，多项快照合并为 batch。
- 新配置每 2 ticks 检查位姿，每 tick 检查生命值和物品槽变化，每秒刷新世界环境。已有 `telemetry.yml` 保留仍在使用的采集器策略。
- 世界时间改用主世界时钟。昼夜、雨、雷或群系变化时立即补发环境快照。
- **破坏性变更**。状态类型和采集配置键从 `surroundings` 改为 `entities`。默认每 3 ticks 同步完整列表，静止和空列表也发送。移除周边熔炉扫描，保留定点操作。
- 实体快照新增 UUID、通道、相对朝向、径向、切向和垂直速度，以及物品数量、装备、目标等分类信息。受伤事件保留精简格式。
- 切物品时跳过临时预览槽位，落位或取消后恢复检查。全部装备采集关闭时跳过槽位检测。生命值未变时复用上次采样。
- `dimension_changed` 上报假人跨越前后的维度。`structure_changed` 合并上报大型生成结构的进出，包围盒水平任一轴跨度至少 32 格。
- `environment_changed` 根据天空光、深度和覆盖层推断假人进出矿洞。结构及环境变化需间隔 10 tick 的两次采样确认，重连或切换维度后重新建立基线。
- 同维度 16 格内的真人死亡时，`nearby_player_death` 上报位置和死因。击杀方假人只收到补充了位置的 `kill_player`。
- `ore_spotted` 复用视野射线，合并上报新看到的钻石矿、铁矿和金矿。每个假人在同一维度的同一方块坐标 5 分钟内最多上报一次，重连保留去重记录。
- 玩家关闭假人背包时，若本人操作产生物品净增减，向该假人提交一条 `inventory_changed` 事件。仅整理槽位、原样放回或他人操作不触发。支持在 `events.yml` 中配置。
- 移除 `sight_player` 事件和配置。现有事件统一注册，`events.yml` 支持热重载。聊天优先于游戏事件，普通事件按假人限频。受伤事件复用近期实体快照。

#### 任务与原语返回值

- 移除 `mine`、自动破墙和自救挖掘的进度下限，修复徒手约 3.4 秒即可挖掉黑曜石的问题。优先选择符合采收要求的工具，再比较挖速。`mine` 成功时返回方块硬度 `hardness` 和采收资格 `harvestable`，采收资格不保证物品掉落。
- `attack` 锁定目标时暂停 `follow` 和跟随计时，`runtime.running` 标记 `suspended=true`。攻击结束后沿用原任务和目标恢复跟随，已停止或被替换的任务不会恢复。
- **破坏性变更**。延迟投递交给插件。任务和参数中需移除 `start_time`、`end_time`、`timeout_ticks`，即便传 0 也会被拒绝。保留 `queue`、`preempt`、原语自身的持续时间和冷却。
- `runtime` 在任务或冷却变化时同步，通过 `target_uuid` 关联 `entities`。移除 `runtime.done` 和 `active_targets`，完成记录改从 `task_finished` 事件读取。
- 用 `request_id` 对应下行信封 ID，`task_index` 对应从 0 开始的任务下标。成功可返回 `message`，未成功可返回 `reason`，两者均可附带结构化 `result`，例如 `query_blocks` 的方块统计或合成缺料清单。
- 修复合成和物品使用在后续步骤失败时仍报成功的问题（含持续 `use_item` 如喝奶、举盾中途移走物品或未达完成时长即中断时准确回报 `failed`）。参数错误、未知动作、能力禁用和冷却拒绝等会返回 `rejected`，默认不唤醒模型。
- 插件按假人和 `task_id` 去重缓存，静默结果也需回传 `task_ack`，首次确认后最多补发 3 次。只有首次收到且 `notify=true` 时才可请求唤醒。每个假人在内存中保留最多 10 条待确认结果，满 5 分钟清理，超量淘汰最旧记录，断线重连可重发。

## [1.1.4-beta] - 2026-12-10

### English

> Fix release for 1.1.3-beta.

#### Fixes
- **Dedicated-server startup crash fixed**: `snakeyaml` is now embedded in the mod jar via JarJar. On servers that do not provide the library, 1.1.3 crashed during startup with `NoClassDefFoundError: org/yaml/snakeyaml/Yaml` in `TelemetryConfig.loadOrCreate`.
- **Plaintext `ws://` restored**: the "non-loopback endpoints must use `wss://`" check introduced in 1.1.3 is removed, so LAN endpoints such as `ws://192.168.x.x:6199/` connect again, matching 1.1.2 behavior.
- **Per-avatar bridge restart**: saving or bringing one avatar online restarts only that avatar's WS client; other avatars' bridge connections are no longer dropped.

---

### 中文

> 1.1.3-beta 的修复版本。

#### 修复
- **修复专用服务器启动崩溃**：`snakeyaml` 改为通过 JarJar 随 jar 内嵌。1.1.3 在不提供该库的服务器上会于 `TelemetryConfig.loadOrCreate` 抛 `NoClassDefFoundError: org/yaml/snakeyaml/Yaml`，导致服务器无法启动。
- **恢复明文 `ws://`**：移除 1.1.3 引入的“非 loopback 强制 `wss://`”校验，`ws://192.168.x.x:6199/` 等局域网地址恢复可用，与 1.1.2 行为一致。
- **单实例桥接重启**：保存并上线/上线单个假人只重启该假人的 WS 连接，不再断开其它假人的桥接。

## [1.1.3-beta] - 2026-12-09

### English

> Security and stability release, backward compatible with existing AstrBot plugins. Only two wire changes: attacker-less `damage` now reports a readable `source` (`环境(窒息)` for vanilla mechanics / `模组(acid)` for modded damage types), and coop system messages use hardcoded magic sender names (`协作系统0x1050` / `系统0x1051`). Fields on `task_finished`, `death`, `surroundings` and `active_targets` are unchanged.

#### Security & Permissions
- **`run_command` removed**: the AI/bridge no longer has a "run arbitrary command" entry point. The `0x03` slot is now a read-only `query_blocks` (radius `1..4`, default 2) returning non-air counts, distinct block types, the top `24` types and up to `16` sample offsets, with a per-avatar cooldown of `20` ticks (configurable/disableable in `limits.yml`).
- **Bridge auth gate and caps**: downstream frames are accepted only when `dir=s2c` and the client is CONNECTED; non-loopback endpoints must use `wss://`; frames/buffers are capped at `256 KB` and JSON nesting at `32`; at most `16` tasks per frame and `64` queued tasks per instance (cleared on disconnect); outbound queue of `256` serviced by a single writer thread that never `join`s the socket (`orTimeout 5s`).
- **Hardened parameter validation**: `NaN`/`Infinity`/INT overflow rejected; `len:min..max` is now enforced by code point (STRING default cap `1024`); unknown schema keys rejected; scheduler keys (`queue`, `preempt`, `start_time`, `end_time`, `timeout_ticks`) are strictly typed and whitelisted, with `timeout_ticks` in `1..72000` ticks and start/end clamped to one hour.
- **Compat commands contained**: `target` is resolved to a real online username before charset validation (`^[A-Za-z0-9_]{1,16}$`), `name` must match `^[A-Za-z0-9_-]{1,32}$`, and commands run through the Brigadier dispatcher with the return value checked. Enabled by default when the teleport mod is installed; can be disabled via `common.yml` (`compat_teleport_enabled`), the global config GUI or `/angela config set`.
- **World-modify gating**: `mine`, `place`, `bury_shelter`, `seal_entrance` and furnace writes honor `behavior.survival_reflex.allow_world_modify` (default `true`, i.e. not blocked); `store_items` only accepts chests/barrels and re-checks `stillValid`, rejecting hoppers, droppers, furnaces and other containers.
- **Social surface contained**: `say` strips `§` and control characters and caps text at `500` characters (rate limiting off by default); `emote` is limited to `256` UTF-8 bytes (no whitelist), runs through the avatar's own command source with escaped arguments, and a `0` return value is no longer treated as failure; `coop` only lets the leader change the goal/reset the fence/end, with the goal stripped of control characters and capped at `200` characters; `/angela debug chat` is console/RCON only, prefixes `[DEBUG]` in chat, tags events with `debug=true`/`spoofed=true` and writes an audit log.
- **Locating and telemetry**: `look_at` reach `32` blocks, `follow` `64`, `drop_item` `4.5`; bridge dispatch goes through the per-instance `CommandSet` so disabled actions are rejected even if they exist in the registry; `active_targets` only reports targets within `64` blocks, `surroundings` keeps player main/off-hand items, and `game_mode` is only reported for non-survival players.

#### Stability & Correctness
- **Death/respawn loop fixed**: death residue and fall state are sanitized after loading playerdata, and death state is force-sanitized before saving (`saveWithoutId`: health 1, `deathTime`/`hurtTime`/`invulnerableTime` zeroed, effects cleared, motion zeroed). More than `3` rebuilds for the same player_id within `10` seconds trip a breaker and mark the avatar OFFLINE.
- **Failures are no longer reported as completions**: `mine` reports `block_lost` / `out_of_reach` / `denied`, `place` reports `out_of_reach` / `blocked` / `no_support`, block/entity interaction reports `interact_failed`, and `kill_aura` / trident / ranged attacks report `target_lost`, all as `failed` with a reason. A full queue during cooldown no longer fails silently.
- **Creeper shield reflex**: polling reduced from `2` to `4` ticks, queued reflexes de-duplicated, the HAND channel released when the creeper leaves, and INFO logging throttled to one line per `40` ticks.
- **Plugin auto-broadcast filtering**: the chat entry point drops plugin auto messages by prefix (list currently contains `[CursorFule]`) so they are never forwarded as player speech for the AI to repeat.

#### Behavior & Configuration
- **Limits externalized**: new `config/angelavatar/limits.yml` (not exposed in the GUI) tunes move/follow/look/drop distances, movement task duration, `say` rate limiting, `look_at track` duration and the `query_blocks` cooldown; `/angela config reload` applies changes without a restart.
- **Movement and task caps**: `move`/`sneak_move` horizontal ≤`256` blocks, `wander` center ≤`256` blocks, `follow` resolution ≤`64` blocks, movement tasks ≤`6000` ticks (5 minutes); `look_at track` ≤`600` ticks (30 seconds).
- **PvP scope**: with `enable_pvp=false` only direct melee/sweep damage from the avatar is blocked; arrows, thrown tridents and thrown potions keep friendly fire.
- **GUI**: the global config screen gains a "allow third-party teleport compatibility (tpa/warp)" toggle; `limits.yml` is intentionally file-only.

#### Protocol Changes
- **`damage.source`**: still the attacker's name when an entity is responsible; otherwise vanilla mechanics render as `环境(窒息)` / `环境(摔落)` and modded damage types as `模组(<msgId>)` (e.g. `模组(acid)`). No new `damage_type` field.
- **`chat.sender_name` (coop)**: coop notices use `协作系统0x1050` (was `协作系统`) and coop status polls use `系统0x1051` (was `系统`); `sender_id`, `sender_is_avatar` and `channel` are unchanged.
- **Unchanged on purpose**: `task_finished` still only fires for `follow` time-outs so the AI can decide whether to keep following (no extra events on preemption); `death` gains no fields; `surroundings` hand/game-mode fields and `active_targets.pos` are preserved.

#### Verification
- The acceptance suite grew to `25` cases: new `V23` (compat injection), `V24` (death rebuild), `V08a`/`V08b` (PvP melee required / ranged optional); `V16` now checks UTF-8 bytes; `V21` (readable environmental `source`) and `V12` (`surroundings` keeps hand items) were flipped to positive assertions.
- Unit tests: `30` capability-framework and `7` bridge tests pass (new coverage for parameter hardening, queue caps, limit defaults, damage-source mapping and auto-broadcast prefixes).

#### Documentation
- `docs/AI_INTEGRATION_GUIDE.md`: updated the `damage` event row to document the readable `source` (`环境(窒息)` / `模组(acid)`), and kept the `task_finished.status` list in sync.

---

### 中文

> 安全与稳定性修复版本，向下兼容现有 AstrBot 插件。协议只有两处变化：`damage` 的无攻击者伤害改用可读来源（`环境(窒息)` / `模组(acid)`），协作系统消息的 `sender_name` 改为模组内硬编码魔数（`协作系统0x1050` / `系统0x1051`）；`task_finished`、`death`、`surroundings`、`active_targets` 的字段保持原样。

#### 安全与权限
- **移除 `run_command`**：不再向 AI/桥接暴露"整条指令"入口；`0x03` 槽位改为只读 `query_blocks`——半径 `1..4` 格（默认 2），返回非空气方块数、方块种类数、出现最多的 `24` 种方块与最多 `16` 个样本坐标，每假人冷却默认 `20` tick（`limits.yml` 可关）。
- **桥接鉴权与上限**：只接受 `dir=s2c` 且已鉴权成功（CONNECTED）的下行帧，鉴权前一律丢弃；非 loopback 强制 `wss://`；单帧/缓冲上限 `256 KB`、JSON 深度 `32` 层；单帧 `tasks` ≤`16` 条、每实例等待队列 ≤`64` 条（断线清空）；出站队列 `256` 条 + 单 writer 线程（发送不 `join`，`orTimeout 5s`），主线程不再等网络。
- **参数校验硬化**：拒绝 `NaN` / `Infinity` / INT 溢出；`len:min..max` 真正生效（按 code point 计，STRING 未声明时上限 `1024`）；schema 外未知键拒绝；`queue`/`preempt`/`start_time`/`end_time`/`timeout_ticks` 走白名单强类型校验，`timeout_ticks` 限制在 `1..72000` tick，开始/结束时间钳制在 1 小时内。
- **compat 收口**：`tpa_request` / `tpa_respond` / `warp_teleport` 的 `target` 先解析为在线玩家真实 username 再校验字符集（`^[A-Za-z0-9_]{1,16}$`），`name` 校验 `^[A-Za-z0-9_-]{1,32}$`，改走 Brigadier dispatcher 并按返回值判成败；默认随模组安装启用，`common.yml` 的 `compat_teleport_enabled`、全局配置 GUI 或 `/angela config set` 可关闭。
- **世界修改门禁**：`mine` / `place` / `bury_shelter` / `seal_entrance` / 熔炉写取统一受 `behavior.survival_reflex.allow_world_modify` 约束（默认 `true`，不拦截）；`store_items` 仅允许箱子/木桶并校验 `stillValid`，漏斗、发射器、熔炉等一律拒绝直写。
- **社交面收口**：`say` 剥 `§` 与控制字符、`text` ≤`500` 字（限速默认关闭）；`emote` 仅限制 UTF-8 `256` 字节（不做白名单），YSM 改走假人自身命令源并始终转义参数，返回值 `0` 不再当失败；`coop` 仅队长可改目标/清围栏/结束，`goal` 去控制字符且 ≤`200` 字；`/angela debug chat` 仅限控制台/RCON，聊天栏带 `[DEBUG]` 前缀，事件带 `debug=true`/`spoofed=true` 并打审计日志。
- **定位与信息面**：`look_at` 目标 `32` 格、`follow` `64` 格、`drop_item` `4.5` 格；桥接下行改走实例 `CommandSet`，registry 里存在但被禁用的动作一律拒绝；`active_targets` 只上报 `64` 格内目标，`surroundings` 保留玩家主/副手，`game_mode` 仅非生存玩家上报。

#### 稳定性与正确性
- **死亡重建死循环**：载入 playerdata 后清洗死亡残留与落差；**落盘前**（`saveWithoutId`）对死亡态强制清洗（生命值置 1、`deathTime`/`hurtTime`/`invulnerableTime` 归零、清空 buff、零速度）；同一 player_id `10` 秒内重建超过 `3` 次熔断并置 OFFLINE。
- **失败不再被记成完成**：`mine` 中途 `block_lost` / `out_of_reach` / `denied`，`place` 的 `out_of_reach` / `blocked` / `no_support`，方块与实体交互的 `interact_failed`，`kill_aura` / 三叉戟 / 远程攻击的 `target_lost` 全部上报 `failed` 并带原因；冷却中入队失败也不再静默丢弃。
- **苦力怕举盾反射**：轮询 `2`→`4` tick，排队态去重，苦力怕远离后释放 HAND 通道，INFO 日志按 `40` tick 节流。
- **插件自动播报过滤**：聊天入口按前缀过滤插件自动消息（当前列表含 `[CursorFule]`），这类行不再作为玩家发言转发给 AI，避免被复读。

#### 行为与配置
- **限制项外置**：新增 `config/angelavatar/limits.yml`（不进 GUI），可调移动/跟随/看向/丢弃距离、移动任务时长、`say` 限速、`look_at track` 时长与 `query_blocks` 冷却，改完 `/angela config reload` 热生效。
- **移动与任务上限**：`move`/`sneak_move` 水平 ≤`256` 格、`wander` 中心 ≤`256` 格、`follow` 解析 ≤`64` 格，移动类任务单次 ≤`6000` tick（5 分钟）；`look_at track` ≤`600` tick（30 秒）。
- **PvP 口径**：`enable_pvp=false` 时只拦假人本体造成的近战/横扫；箭、投掷三叉戟、投掷药水保留友伤。
- **GUI**：全局配置新增"允许第三方传送兼容 (tpa/warp)"开关；`limits.yml` 各项有意不进 GUI，只改文件。

#### 协议变更
- **`damage.source`**：有实体攻击者时仍是实体名；无攻击者时原版机制映射为 `环境(窒息)`、`环境(摔落)` 这类可读串，模组自定义伤害类型映射为 `模组(<原 msgId>)`（如 `模组(acid)`），不新增 `damage_type` 字段。
- **`chat.sender_name`（协作）**：协作通知 `协作系统` → `协作系统0x1050`，协作状态轮询 `系统` → `系统0x1051`，其余字段（`sender_id`、`sender_is_avatar`、`channel`）不变。
- **明确未变**：`task_finished` 仍只服务 `follow` 到点重发给 AI 决策是否继续跟随，不因抢占多发事件；`death` 不新增字段；`surroundings` 手持/游戏模式与 `active_targets.pos` 保留。

#### 验收
- 验收套件扩到 `25` 条：新增 `V23`（compat 注入）、`V24`（死亡重建）、`V08a`/`V08b`（PvP 近战必修 / 远程可选）；`V16` 改为 UTF-8 字节口径；`V21`（环境伤害 `source` 可读）、`V12`（`surroundings` 保留手持装备）改为正向断言。
- 单元测试：能力框架 `30` 项、桥接 `7` 项全过（新增参数硬化、队列上限、限制项默认值、伤害来源映射、自动播报前缀等用例）。
#### 文档更新
- `docs/AI_INTEGRATION_GUIDE.md`：`damage` 事件字段更新为可读 `source`（`环境(窒息)` / `模组(acid)`），`task_finished.status` 列表同步。
