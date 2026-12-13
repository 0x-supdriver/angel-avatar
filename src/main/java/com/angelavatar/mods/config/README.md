# `com.angelavatar.mods.config` 配置模块说明

本包负责加载、校验与持有 `config/angelavatar/` 下的YAML 配置文件，并为游戏内 `/angela config` 指令提供运行时配置入口。

---

## 类文件清单

| 类名 | 对应配置文件 | 职责说明 |
| :--- | :--- | :--- |
| `AvatarConfig` | 各 YAML | 统一加载入口（`load(Path configDir)`），维护全局静态只读/可热重载引用 `settings`、`models`、`telemetry`、`behavior`，负责 `player_id`（1–16 位 `[A-Za-z0-9_]`）与 实例连接配置 |
| `ModSettings` | `common.yml` | 全局基础配置模型（`healthLimit`、`enablePvp`、`invulnerable`、`idleDuraMinu`、`keepInventoryOnDeath`） |
| `NetworkConfig` | `network.yml` | 全局监听地址、端口、Server Token、心跳与重连策略 |
| `ModelEntry` | `models.yml` | 单个假人实例配置条目（`displayName`、`playerId`、`ysmModelName`、`skinId`、`astrbotUrl`、`astrbotId`、`astrbotToken`、`connectionMode`） |
| `TelemetryConfig` | `telemetry.yml` | 状态采集和查询策略 |
| `EventConfig` | `events.yml` | 从事件注册表生成默认规则，校验通过后整体重载 |
| `CollectorPolicy` | `telemetry.yml`（子项） | 单个采集项策略（`periodic`、`onChange`、`queryable` 自由组合，自动将小数秒对齐换算为服务端 tick） |
| `BehaviorConfig` | `behavior.yml` | 本地自主 AI 策略配置（`survival_reflex`、`pathfinding`、`combat`），保留均衡默认值并在生成模板中附策略参考注释 |

---

## 运行时刷新

- 服务端启动时在 `AngelAvatarMod.onServerStarted` 调用 `AvatarConfig.load(...)`。
- 运行中可通过 `/angela config reload` 重新读取磁盘上的全部 YAML，或通过 `/angela config set <key> <value>` 动态修改并同步至在线假人。
