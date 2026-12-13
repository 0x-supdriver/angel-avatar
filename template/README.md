# AngelAvatar 配置文件模板

将对应子目录下的 `.yml` 文件复制到服务端的 `config/angelavatar/`（开发环境为 `run/config/angelavatar/`）即可使用。

---

## 目录说明

- `common/`：常规/生产默认配置（关闭 debug 日志、均衡行为策略、标准生存参数）。
- `debug/`：本地开发/联调配置（开启 `telemetry.yml` 的 `debug: true` 详细日志、预填测试 `astrbot_token: dev_test_token`、延长无人驻留时间、包含模型正常与降级 2D 皮肤双示例）。

---

## 四个配置文件一览

| 文件 | 作用 | 缺失时行为 |
| :--- | :--- | :--- |
| `common.yml` | 全局基础规则（血量上限、PVP 开关、无敌、死亡不掉落、无人自动下线分钟数） | 使用代码默认值 |
| `network.yml` | 全局 WS 监听、Server Token、心跳及重连策略 | 首次启动自动生成，请勿分发实际凭据 |
| `models.yml` | 假人实例清单（显示名、`player_id`、YSM 模型名、2D 皮肤 ID、AstrBot WS 地址/ID/Token） | 不生成任何假人 |
| `telemetry.yml` | 状态采集、触发周期、防抖和主动查询策略 | 启动时自动生成默认文件 |
| `events.yml` | 聊天子类开关、普通事件预算、事件冷却与去重，可用 `/angela config reload` 重载 | 启动时自动生成默认文件 |
| `behavior.yml` | 本地自主 AI 行为策略（保命反射阈值/防破坏、寻路边缘潜行/搜索上限、放风筝距离偏移） | 启动时自动生成默认文件 |

---

## 关键字段约束与热重载

- `models.yml` 中的 `player_id`：同时作为假人唯一标识与原版 Minecraft `GameProfile` 用户名（`/give`、`/tp`、`/angela <player_id>` 均认此 ID），**仅允许英文、数字与下划线（`[A-Za-z0-9_]`），长度限制 1–16 个字符**。
- `models.yml` 中的 `display_name`：仅用于头顶名牌、Tab 列表与聊天消息的前端展示（支持中文），不参与原版指令匹配。
- **游戏内动态管理**（OP2 权限）：
  - `/angela config list`：查看当前运行时配置
  - `/angela config set <key> <value>`：实时修改 `health_limit` / `enable_pvp` / `invulnerable` / `idle_dura_minu` / `keep_inventory_on_death` / `telemetry.debug`
  - `/angela config reload`：从磁盘重新加载全部 `.yml` 配置并同步至在线假人
