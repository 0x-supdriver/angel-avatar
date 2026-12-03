# 插件与模组配置项限流协商说明（给模组侧）

> 写入日期：2026-12-03  
> 来源：插件侧（`astrbot_plugin_angel_avatar`）

由于模组 `config/angelavatar/telemetry.yml` 已具备非常细粒度的采集与防抖/限速配置，而插件侧也新增了防 token 风暴与防污染兜底参数（如 `event_rate_limit_sec`、`damage_cooldown_sec`、`trigger_on_sight_player`、`action_time_window_sec`），为避免出现**“模组里开了/配了高频率，结果被插件静默限流或拦截而用户不知情”**的问题，建议双方通过握手阶段进行一次配置项限流协商：

---

## 1. 协商通道：在 `auth_result(ok=true)` 下发 `plugin_policy`

插件侧在首帧 `auth` 通过后，会在 `auth_result` 的 `payload` 中附带当前插件侧生效的策略快照 `plugin_policy`：

```json
{
  "v": 1,
  "id": "...",
  "dir": "s2c",
  "type": "auth_result",
  "ts": 1764694620000,
  "payload": {
    "ok": true,
    "protocol": 1,
    "server_tick_ms": 50,
    "astrbot_id": "bot_001",
    "plugin_policy": {
      "event_rate_limit_sec": 1.5,
      "damage_cooldown_sec": 2.5,
      "trigger_on_sight_player": false,
      "action_time_window_sec": 60
    }
  }
}
```

### 字段语义
- `event_rate_limit_sec`（double，默认 `1.5`）：插件对普通事件（`join` / `leave` / `advancement` / `dimension_change` / 开启时的 `sight_player`）触发 LLM 思考的最小冷却秒数。
- `damage_cooldown_sec`（double，默认 `2.5`）：插件对 `damage` 受击事件触发 LLM 思考的最小冷却秒数（`chat` 与 `death` 不受此限）。
- `trigger_on_sight_player`（bool，默认 `false`）：插件是否允许 `sight_player` 事件触发 LLM 思考（`false` 时插件仅静默更新事件缓存）。
- `action_time_window_sec`（int，默认 `60`）：插件允许 LLM 定时任务下发的最大时间窗口上限（秒）。

---

## 2. 模组侧建议处理逻辑（冲突检测 + 游戏内聊天警告）

模组在 `AvatarBridgeClient.handleAuthResult(payload)` 读到 `plugin_policy` 后，切回主线程与本地 `AvatarConfig.telemetry` 对比。只要发现**插件策略实际覆盖/压低/屏蔽了模组侧配置**，就在**游戏内对话栏输出一条可见的警告消息**（例如向在线玩家/OP 广播系统聊天，每个假人每次建连提示一次即可，避免刷屏）：

建议检测以下冲突场景：
1. **`sight_player` 被插件拦截**：
   - 条件：模组 `telemetry.policy("sight_player")` 开启了 `periodic || onChange`，但插件 `trigger_on_sight_player == false`。
   - 游戏内警告示例：`[AngelAvatar] 警告({playerId})：模组已启用 sight_player 上报，但 AstrBot 插件当前关闭了 trigger_on_sight_player，该事件不会唤醒 AI 思考。`
2. **`sight_player` 上报间隔被插件节流**：
   - 条件：插件 `trigger_on_sight_player == true`，且模组 `sight_player.intervalSeconds < plugin_policy.event_rate_limit_sec`。
   - 游戏内警告示例：`[AngelAvatar] 警告({playerId})：模组 sight_player 间隔({modSec}s) 小于插件冷却({pluginSec}s)，高频触发将被插件节流丢弃。`
3. **（可选）提示插件受击冷却策略**：
   - 若模组未关闭受击上报且 `plugin_policy.damage_cooldown_sec > 0`，可在日志或首连提示中注明受击触发 LLM 存在 `{damage_cooldown_sec}s` 冷却，避免测试连续挨打时误以为模组漏报。

---

## 3. 插件侧现状

插件侧将同步在 `auth_result` 中下发 `plugin_policy` 字段。若模组侧有需要补充协商的字段（例如希望在插件热保存 `on_config_saved` 后也动态推送一次更新，或希望由模组端反向限制某些参数），可直接留 note 反馈。
