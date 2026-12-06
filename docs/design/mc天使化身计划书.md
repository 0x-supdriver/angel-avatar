# MC 天使化身计划书

最近养了只大肥鱼当女儿，为了能让她在我自己的服务器里玩得开心，老父亲也是煞费苦心...

## 1. 项目背景与目标

### 1.1 项目定位

天使化身（Angel Avatar）是一个 Minecraft Java 版 NeoForge 模组，作用是把 AstrBot 里的 AI 机器人接进游戏世界。机器人以一个玩家实体的身份存在于服务器中：显示在玩家列表里，拥有名字、皮肤与模型，能被其他玩家和游戏系统感知。AstrBot 在外部读取配置并驱动这个实体完成移动、转向、说话、使用物品等动作，使它成为机器人在游戏里的身体。

产品形态是「替身」而非「NPC 系统」：模组只负责生成并维护这一个可由外部操控的身体，不包含游戏内任务、剧情、交易等内容。

### 1.2 核心目标

- 生成：按配置为每个 AstrBot 机器人实例生成唯一对应的假玩家，身份与外观随实例固定，服务器启动后即出现在世界中。
- 决策控制：提供稳定的外部控制通道，AstrBot 通过它向假人下达动作指令。
- 模型渲染：假人在游戏中可被正常渲染：复用 Fox Model Loader: Revival 加载 YSM 模型与贴图，并同步给所有客户端。
- 信息获取：模组抓取游戏内容，一类是关键事件，另一类是操作游戏的最小信息（比如坐标，朝向，快捷栏物品等）
- 假人遵循生存规则：不免疫伤害，会被怪物击杀。自动复活
- 假人的连接与状态稳定：不会因异常数据包掉线，服务器重启后恢复。
- 玩家可以打开假人的背包，放入装备与食物供其使用。
- 运行时依赖最小化：只需安装本模组与 Fox，无需额外服务端组件。

### 1.3 范围边界

1. 皮肤渲染依赖前置模组
2. 皮肤模型来自用户自行导入到前置模组fox*(agent读到这里的话帮我补全一下模组名)，本模组从里面直接获取，如果模型不存在，则使用默认皮肤（模组内置一个问号人2d皮肤）
3. 动作决策依赖网络通信从astrbot获取（需要我开发的兼容插件）
4. 动作执行ai/算法仅限于模组内置

## 2. 背景与名词

### 2.1 AstrBot 及其接入方式

1. 与AstrBot兼容插件做网络通信
2. 组网采用域名+ip的方式，通过模型配置获取
3. 目标模型名称从模型配置获取
4. 网络层走websocket全双工通信
5. 业务层上传分两大模块，一个是游戏内重要事件，一个是基础操作信息（可以从f3参数里面裁剪），具体建模待细化
6. 业务层下达则是获取决策信息，触发对应的内置ai行为

### 2.2 假玩家（Fake Player）机制

1. 服务器内的身份是假玩家，可以在tabs和记分板中出现
2. 三级皮肤渲染，顶层是ysm模型，降级是指定id的皮肤（低优先级实现），兜底是内置皮肤
3. 生存模式
4. 生成：和普通玩家一样，首次出生在世界出生点，之后原地上下线
5. 上线与下线：由模组维持在线状态，提供上下线的接口给bot调用
6. 皮肤渲染: 假玩家生成时先校验2d皮肤，如果有就以这个皮肤生成假玩家，否则走内置皮肤，生成完后尝试渲染ysm模型，如果失败就停止尝试

### 2.3 YSM 与 Fox Model Loader: Revival

依赖该前置模组渲染和分发假人的ysm皮肤模型

## 3. 需求对齐

**这一段属于给开发Agent看的，人类请略过** 

### 3.1 已确认事项

- 项目目标：把 AstrBot 的机器人接入游戏，按配置为每个机器人实例生成唯一对应的假玩家。
- 假人实体由本模组自行实现，不引入其他假人模组作为前置。
- Fox Model Loader: Revival 为强制前置依赖，仅负责模型渲染与联机同步，不修改其代码。
- 假人显示在玩家列表中，不做隐藏。
- 假人不免疫伤害，会被怪物击杀。
- 玩家可以打开假人的背包，放入装备与食物。

### 3.2 待决策清单

#### 3.2.1 目标与边界

#### 3.2.2 AstrBot 接入通道

后续版本确定

#### 3.2.3 假人身份与外观

- 假人约等于玩家，但是保活由服务器模组保持，操作由astrbot下达
- 外观： 三级自动降级方案

#### 3.2.4 运行环境

- 服务端+客户端双端模组：全部核心逻辑与 AI 桥接在服务端生效，客户端提供轻量化渲染增强（中文头顶名牌与内置占位 2D 皮肤）

#### 3.2.5 交付方式

参照每一个版本目标文件

## 4. 总体方案

### 4.1 架构分层

1. 服务器实体接入层
2. 皮肤渲染层/Fox接口兼容层
3. 内置行为AI层
4. astr插件兼容层

### 4.2 模块划分

![模块树](./模块树.png)

#### 服务器实体接入层

1. 假人定义模块：整个模块树的顶层，定义假人类，编排假人能力，包括渲染，能力集，数据采集等
2. 游戏数据采集模块：
   1. 游戏事件采集子模块
   2. 玩家操作信息采集子模块
   3. 聊天信息/上下文采集模块

#### 皮肤渲染层

1. 皮肤加载器: 2d皮肤调用，内置皮肤调用， fox接口调用覆盖2d皮肤

三级降级链路，顶层是 YSM 模型，中层是指定 ID 的 2D 皮肤，兜底是模组内置的 2D 问号人皮肤：

- 生成假人时先校验 `2d_skin_id`：配置了就按该 Minecraft ID 拉取对应账号皮肤生成假玩家，未配置则直接用内置皮肤。
- 模型应用由本模组注册的指令触发，仅管理员可执行；指令内部调用 Fox 的 `FakePlayerAppearanceService.apply` 渲染 `ysm_model_name` 指定的模型与贴图，覆盖 2D 皮肤。
- 以 `apply` 返回值判断是否成功：成功即完成；失败就停止本次尝试，按链路降级到 2D 皮肤或内置皮肤。
- `ysm_model_name` 为空、模型不存在或贴图缺失，都按失败处理并打警告日志，随后降级。
- 模组不自动重试；需要再次应用时仍由管理员执行该指令。
- 皮肤通过 Fox 同步给所有客户端；客户端重载资源、重新进服后外观保持一致。


#### 内置行为AI层（已按 v0.2 定稿同步）

- **架构原则**：核心框架按**类**组织，不额外拆模块；具体动作能力按**平级子模块**划分，并与 8 位能力 ID 码段（高 4 位子模块号 `0x0`–`0xF` + 低 4 位能力序号 `0x0`–`0xF`）一一对应。
- **核心类**：
  1. `Capability` / `CapabilityHandler`：统一能力元数据与执行回调接口（瞬时动作直接返回 `SUCCESS`，持续动作创建 `Task` 交由主线程调度）。
  2. `CapabilityRegistry` / `CapabilitySet`：服务端只读注册表母版 + 假人实例 1:1 私有能力集；支持单项或按子模块码段批量启停、冷却维护，并支持向 LLM 导出紧凑 JSON Schema 能力集（不含 `handler`、禁用项与示例）。
  3. `CommandSet` / `AngelAvatarCommands`：假人实例私有指令集（`hash_map<string, int>`）与统一指令入口，不含决策逻辑。
  4. `RuntimeContext` / `Task` / `CompletedTask`：挂载于 `AngelFakePlayer.tick()`，维护 `task_q`（等待队列）、`cur_task_q`（按 `channel` 互斥的并行队列）与 `done_task_q`（有界完成态队列），支持 `start_time` 过期跳过、`end_time` 强停与精简紧凑 JSON 运行态上报。
- **能力子模块划分（已实现 22 项原语 + 本地保命反射）**：
  - `0x0` 通用与流控（Core）：`wait`、`stop_all`、`run_command`
  - `0x1` 移动与寻路（Locomotion）：`move`、`follow`、`wander`、`posture`、`flee`
  - `0x2` 视线与朝向（Head）：`look_at`、`look_dir`
  - `0x3` 交互与战斗（Interaction）：`interact_block`、`use_item`、`attack`（含 `jump_crit` 跳劈参数）、`kite`（自适应敌怪速度放风筝，含 `jump_crit`）
  - `0x4` 背包与生存（Inventory）：`select_slot`、`drop_item`、`eat`
  - `0x5` 交流与演出（Social）：`say`、`emote`
  - `0x6` 世界编辑与生产（World，二阶段挂起）：`mine`、`place`
  - `0x7` 预设复合动作（Preset，后续挂起）：`shift_dance` 等模组内置预设动作
  - `0x8` 可选模组兼容（Compat，暂挂起）：TPA 等第三方模组兼容原语
  - `0x9` 应急生存与保命（Survival / Reflex）：`bury_shelter`（挖三填一）、`pillar_up`（原地垫高）、`seal_entrance`（堵洞）；配套本地自主保命反射层 `SurvivalReflex`（低血量受击时不等待 LLM 直接触发）

#### astr插件兼容层

1. astrbot握手模块 : 创建websocket连接实例
2. astrbot通信模块 :抽象消息类型和消息回调

### 4.3 技术选型与依赖关系

- 前置走courseMaven导入

## 5. 实体层设计

### 5.1 假人实体

就是个被模组接管的假玩家

### 5.2 网络连接与包过滤

astrbot握手模块与abstrbot兼容插件创建独占websocket

### 5.3 生命周期与保活

- 生命周期
  - 生成：指令生成,如果已存在实例，则第二次生成失败
  - 渲染皮肤：生成后立即试图渲染皮肤
  - 下线： 指令下线/服务器内无玩家10min(默认)以上下线
- 保活由模组实现
- 服务器启动时按配置生成假玩家。
- 假人为 `ServerPlayer` 子类，类名包含 `fakeplayer`，让 Fox 自动识别并渲染。
- 身份与展示分离：底层 `GameProfile` 用户名与 UUID 固定使用 `player_id`（1–16 位 `[A-Za-z0-9_]`），使 `/give`、`/tp`、`/damage` 等原版指令直接匹配 `player_id`；`display_name` 仅用于游戏内名牌、Tab 列表与聊天展示。
- 拟真度与复活：`AngelFakePlayer.tick()` 主动驱动 `doTick()`，使假人与真实玩家一样消耗饱食度/饥饿值、自然回血、同步护甲属性、触发药水与水下氧气消耗、拾取地上掉落物；被击杀后自动复活并重置生命、饱食度、氧气、着火与药水状态。
- 每个 AstrBot（`astrbot_url` + `astrbot_id`）只允许一个假人实例；重复召唤不执行并打警告。
- 实现参照 Carpet `EntityPlayerMPFake`：假人继承 `ServerPlayer`，经 `FakeClientConnection` 与 `CommonListenerCookie` 由 `server.getPlayerList().placeNewPlayer(...)` 放入世界；连接与位置保活沿用其 tick 逻辑（`connection.resetPosition()` 并移动区块源），`getIpAddress()` 返回 `127.0.0.1`。
- Carpet 为 MIT 许可（Copyright (c) 2020 gnembon）；参照或移植其代码须保留其版权与许可声明并随分发提供，详见 

### 5.4 唯一性与并发

## 6. 控制接口设计

TODO

### 6.1 指令集

统一根指令前缀 `/angela`，第一参数固定为 `<player_id>`（默认 OP2 权限）：

- 查看服务端可用 YSM 模型列表（支持分页）：`/angela models [page]`
- 为假人应用 YSM 模型：`/angela set <player_id> apply_model [model_name]`
- WS 桥接诊断：`/angela set <player_id> bridge status|reconnect`
- 假人能力控制：`/angela set <player_id> <action> <act> [args...]`（`act` 支持 `act | stop | enable | disable | status`，`[args...]` 采用 `key=value` 格式）
- 指定假人上线/下线：`/angela set <player_id> online` / `/angela set <player_id> offline`

### 6.2 通信通道（已按 v0.3 定稿同步）

1. WebSocket 长连接客户端（`AvatarBridgeClient` + `BridgeManager`）：支持首帧 `auth`（`astrbot_token` 鉴权）、10s `heartbeat`、5s–60s 指数退避重连与单写者串行发送。
2. 下行动作队列：接收 `{"tasks": [{"action": ..., "args": {...}, "start_time": ..., "end_time": ...}]}`，投递至 MC 服务端主线程 `CapabilitySet`。
3. 完成态与状态回传：不做逐条阻塞强 `ack`，任务终态统一沉淀至 `done_task_q` 随 `state_report(kind="runtime")` 消费式上报；建连/重连与查询采样均切回 MC 主线程执行。
4. 统一主动查询接口：`s2c` `type="query"` -> `c2s` `type="query_result"`，插件侧仅需注册一个通用查询 Tool 即可按需拉取已开启 `queryable` 的采集项。

### 6.3 感知与事件回传（已按 v0.3 定稿同步）

1. **可配置采集策略**（`config/angelavatar/telemetry.yml`）：支持 `periodic`（定时）、`on_change`（变更）、`queryable`（主动查询）三个独立开关自由组合，小数秒自动对齐换算为服务端 tick。
2. **保护机制**：全局最小上报间隔限速、变更防抖、同帧去重、以及无变化时指数退避降级降速（最高 30s）；支持 `global.debug` 开关控制 `[Telemetry-Debug]` 日志。
3. **覆盖数据项**：`pose`、`vitals`（含盔甲值与水下氧气值）、`runtime`、`hands`、`hotbar`、`inventory`、`world_env`、`surroundings`，以及实时事件 `chat`、`damage`、`death`、`join`、`leave`、`sight_player`（视野内玩家进出）。


### 6.4 权限与安全

1. 加密传输：自签署https证书，与兼容插件握手的websocket底层走https加密通信
2. url安全性：由用户自行配置，模组不保证也不做安全性检查
3. 握手重试：服务器启动时，和每一次用户打指令试图生成假人时，如果没有已有的连接，会尝试一次握手，最多三次重试，依然失败则告警和停止握手。模组强制限速握手请求，防止高频指令造成网络拥塞

## 7. 表现与模型

### 7.1 名牌与皮肤

就是走玩家模型渲染，这里不赘述了

### 7.2 YSM 模型接入

全权交给前置模组，这里只做接口调用和引用

### 7.3 动作与动画演出

本模组只负责触发和调用Fox的接口，不负责接入和实现

## 8. 配置文件

### 8.1 文件位置与格式


三 YAML 配置文件（`common.yml`、`models.yml`、`telemetry.yml`），模板按 `template/common/` 与 `template/debug/` 分类存放，服务器启动时读取（`telemetry.yml` 缺失时自动生成默认配置）。配置模板：

这个是模型列表模板

```yaml
models:
    # fake player's <display_name> will be shown in game,tab or other places。Chinese allowed
    # 假人的<display name>会被展示在游戏中，tab中或者其它地方，支持中文
  - display_name: 天使一号机
    # Minecraft id,server generates UUID by it. if you change it,then faken player's inventory will be changed,which is same as being cleared
    # recommeded to edit only once
    # Minecraft游戏id, 服务器玩家UUID生成凭据，玩家的唯一标识。如果修改它，假人的物品栏会被切换，相当于被清空
    # 建议只编辑一次
    player_id: angel_avatar_001
    ysm_model_name: 
    # default 2d skin id, according to Minecraft id
    2d_skin_id:
    # url link to astrbot plugin server address, the port number will be shown in the our plugin
    astrbot_url:

    # unique_id reffering to bot in astrbot， whitch will be shown in astrbot plugin
    astrbot_id:
```

这个是模组配置文件:

```yaml
# default:20
# the health limit of fake player
health_limit: 20

# allow fake player to attack player
enable_pvp: true

# 无敌
invulnerable: false

# IDLE duration: when there's no true player in server, fake player will stay for certain minutes
# 空闲时间： 当服务器内无玩家时，假人会停留的分钟数
idle_dura_minu: 10

```

### 8.2 字段说明

| 字段 | 含义 |
|---|---|
| `display_name` | 游戏内显示名，出现在名牌、Tab 列表与聊天等处，允许中文，不参与原版指令匹配。 |
| `player_id` | 假人唯一标识与原版 Minecraft 用户名（1–16 位 `[A-Za-z0-9_]`），服务端据此生成 UUID。改动会连带清空假人数据，建议只设定一次。 |
| `astrbot_token` | WS 首帧 `auth` 鉴权密钥（`models.yml` 可覆盖 `common.yml` 全局默认）。 |
| `ysm_model_name` | YSM 模型名，取自 Fox 模型库。 |
| `2d_skin_id` | 用户自定义的2D 皮肤 ID，按 Minecraft ID。ysm模型失效时降级到这个皮肤，如果这个皮肤也失效，就降级到内置皮肤 |
| `astrbot_url` | 占位字段；后续阶段用于填写 AstrBot 插件服务地址。 |
| `astrbot_id` | AstrBot 实例 ID，与 `astrbot_url` 共同唯一标识一个 AstrBot。 |

### 8.3 校验规则与默认值

- 只做基础校验：字段非空、ID 合法。非法实例跳过并打日志，不阻断启动。
- Fox应用模型失败时显示默认 2D 皮肤：用户通过 `2d_skin_id` 自定义，未配置则使用模组内置的 2D 问号人皮肤。
- 内置默认皮肤以资源文件形式随 jar 打包。

## 9. 数据与状态

### 9.1 运行时状态

### 9.2 持久化策略

### 9.3 重启恢复

## 10. 运行环境与依赖

- neoforge26.1.2.130

### 10.1 版本矩阵

- v0.1 alpha测试： 验证Fox Model Loader: Revival兼容性，能够正确渲染皮肤

### 10.2 运行形态

- 服务端+客户端双端模组：全部核心逻辑与 AI 桥接在服务端生效，客户端提供轻量化渲染增强（中文头顶名牌与内置占位 2D 皮肤）

### 10.3 外部依赖与许可

- Fox Model Loader: Revival 为强制前置依赖，缺失时阻止 Minecraft 启动（`neoforge.mods.toml` 中声明 `type="required"`）。
- 版本锁定 `2.0`（NeoForge 26.1.x 构建），依赖范围 `[2.0,)`。
- 采用外部依赖方式使用，不 fork、不改写其代码；本项目不内部分发其代码或二进制。
- 导入方式为CurseMaven引用

## 11. 里程碑与交付

### 11.1 阶段划分

### 11.2 验收标准

### 11.3 风险与备选路径

## 12. 术语表

## 13. 变更记录
