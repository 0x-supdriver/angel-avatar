# AngelAvatar 第三方 AI 接入指南（AI Compatibility & Integration Guide）

**AngelAvatar（天使化身）** 是一个协议驱动、框架无关的 Minecraft 双端假人模组（服务端主导逻辑与 WebSocket 桥接 + 客户端轻量渲染增强）。虽然官方默认提供 [AstrBot](https://github.com/AstrBotDevs/AstrBot) 配套插件（[angel-avatar-plugin](https://github.com/0x-supdriver/angel-avatar-plugin)），但模组本身**不强绑定任何特定 AI 框架**。

只要你的程序能作为 **WebSocket 服务端**实现本文档定义的 v1 JSON 协议，无论是 Python / TypeScript / Go / Rust 自研 Agent，还是 LangGraph、AutoGen、Coze、Dify、Koishi、NoneBot、OpenClaw 等任意框架，都可以直接接管 Minecraft 中的假人实体。

---

## 1. 通信架构概览

```text
+-------------------------------+         WebSocket (ws:// / wss://)         +-------------------------------+
|  Minecraft Server (NeoForge)  |  <======================================>  |   任意外部 AI / Agent 服务端   |
|  AngelAvatar Mod (WS Client)  |   c2s: auth / heartbeat / event /          |   (WS Server + LLM + Memory)  |
|  - 每个假人一条独立长连接       |        state_report / batch                |  - 鉴权并维护假人状态缓存       |
|  - 本地 3D A* 寻路 & 保命反射   |   s2c: auth_result / heartbeat /           |  - 消费动态能力 Schema          |
|  - 限速 / 防抖 / 事件去重   |        action / task_ack                   |  - 下发任务队列 & 任务确认       |
+-------------------------------+                                            +-------------------------------+
```

- **连接方向**：MC 模组作为 **WebSocket Client**，启动时根据 `config/angelavatar/models.yml` 中的 `astrbot_url` 主动向你的 AI 服务端发起连接（路径为空时自动补齐 `/`）。
- **多假人隔离**：`models.yml` 中每个配置了 `astrbot_url` 与 `astrbot_id` 的假人实例各维护一条独立 WS 连接。
- **断线重连与心跳**：
  - 鉴权通过后，模组每 **10 秒**发送一次 `heartbeat`。
  - 非鉴权错误导致的断线会自动触发 **5s → 10s → 20s → 40s → 60s** 指数退避重连。
  - 若服务端以 WebSocket Close Code **`4003`** 或 **`4004`** 主动关闭连接，模组会判定为鉴权/配置永久拒绝并停止重连（需管理员修正配置后执行 `/angela set <player_id> bridge reconnect`）。

---

## 2. 统一消息信封（Protocol v1）

所有上下行文本帧均为单行 JSON 对象：

```json
{
  "v": 1,
  "id": "a1b2c3d4e5f6...",
  "dir": "c2s",
  "type": "event",
  "ts": 1733220000000,
  "payload": {}
}
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `v` | int | 协议版本号，固定为 `1` |
| `id` | string | 非空消息唯一 ID（推荐 UUID 去掉连字符） |
| `dir` | string | 方向：`c2s`（Mod → AI 服务端）或 `s2c`（AI 服务端 → Mod） |
| `type` | string | 消息类型，见下表 |
| `ts` | long | 毫秒级 Unix 时间戳 |
| `payload` | object | 消息体 JSON 对象 |

### 支持的消息类型一览

| `type` | 方向 | 用途 |
|---|---|---|
| `auth` | `c2s` | 首帧鉴权请求 |
| `auth_result` | `s2c` | 鉴权结果与可选策略声明 |
| `heartbeat` | 双向 | 心跳保活（Mod 每 10s 发一次，服务端可回包） |
| `state_report` | `c2s` | 能力集 Schema 与游戏状态上报 |
| `event` | `c2s` | 实时游戏事件推送（聊天、受击、死亡、进出、任务结果） |
| `action` | `s2c` | 下发动作任务队列 |
| `batch` | `c2s` | 一帧内的多项状态快照 |
| `task_ack` | `s2c` | 按 task_id 确认任务结果 |
| `error` | `s2c` | 服务端下发错误提示（记录日志与状态，不断开连接） |

---

## 3. 握手、鉴权与策略协商

### 3.1 Mod 首帧发送 `auth`（`c2s`）

```json
{
  "v": 1,
  "id": "0f8fad5b...",
  "dir": "c2s",
  "type": "auth",
  "ts": 1733220000000,
  "payload": {
    "astrbot_id": "angel_bot_01",
    "token": "your-shared-secret",
    "client": "angel-avatar",
    "player_id": "Angel01",
    "mc_version": "26.1.2",
    "mod_version": "0.4.0",
    "protocol_min": 1,
    "protocol_max": 1
  }
}
```

### 3.2 AI 服务端回复 `auth_result`（`s2c`）

鉴权成功：

```json
{
  "v": 1,
  "id": "resp-001",
  "dir": "s2c",
  "type": "auth_result",
  "ts": 1733220000100,
  "payload": {
    "ok": true,
    "plugin_policy": {
      "event_rate_limit_sec": 1.5
    }
  }
}
```

鉴权失败：

```json
{
  "v": 1,
  "id": "resp-001",
  "dir": "s2c",
  "type": "auth_result",
  "ts": 1733220000100,
  "payload": {
    "ok": false,
    "error": "invalid token"
  }
}
```

- `plugin_policy` 可省略。模组按 events.yml 筛选事件，插件自行决定唤醒与冷却。
- 当 `ok: false` 时，模组会自动断开连接并进入 `AUTH_REJECTED` 状态，不再重连。

---

## 4. 动态能力发现（无需硬编码动作表）

鉴权成功后（以及管理员在游戏内启用/禁用某项能力时），模组会立即主动推送两条 `state_report`：
1. `kind: "capabilities"`：当前假人所有**已启用**能力的紧凑 JSON Schema。
2. `kind: "runtime"`：当前假人的任务队列与冷却状态。

### `capabilities` 上报示例（`c2s` `state_report`）

```json
{
  "v": 1,
  "id": "cap-001",
  "dir": "c2s",
  "type": "state_report",
  "ts": 1733220000200,
  "payload": {
    "kind": "capabilities",
    "seq": 1,
    "reason": "change",
    "data": {
      "player_id": "Angel01",
      "task_queue_format": "{\"tasks\":[{\"action\":\"<name>\",\"args\":{}}]}",
      "capabilities": [
        {
          "name": "move",
          "description": "移动到指定坐标（自动 A* 寻路、避障、过桥与划船）",
          "channel": "MOVEMENT",
          "parameters": {
            "type": "object",
            "properties": {
              "x": { "type": "number", "description": "目标 X 坐标" },
              "y": { "type": "number", "description": "目标 Y 坐标" },
              "z": { "type": "number", "description": "目标 Z 坐标" },
              "sprint": { "type": "boolean", "description": "是否疾跑" }
            },
            "required": ["x", "y", "z"]
          }
        },
        {
          "name": "say",
          "description": "在游戏公屏发送聊天消息",
          "channel": "SOCIAL",
          "parameters": {
            "type": "object",
            "properties": {
              "text": { "type": "string", "description": "发言内容" }
            },
            "required": ["text"]
          }
        }
      ]
    }
  }
}
```

> **强烈建议**：AI 服务端不要硬编码能力列表，而是动态缓存 `capabilities` 上报结果，直接转换或注入为 LLM 的 Tools / Function Calling Schema。这样未来模组新增能力、或服主禁用某些能力（如禁用了 `run_command` / `mine` / 第三方传送软兼容能力）时，你的 AI 服务端会自动适配，零代码改动。

---

## 5. 下发动作指令（`s2c` `action`）

AI 服务端通过 `type: "action"` 下发任务队列。**注意：payload 必须严格使用 `tasks` 数组格式**（不支持顶层单动作或 `params` 别名）：

```json
{
  "v": 1,
  "id": "act-001",
  "dir": "s2c",
  "type": "action",
  "ts": 1733220001000,
  "payload": {
    "tasks": [
      {
        "action": "look_at",
        "args": { "target": "Steve" }
      },
      {
        "action": "say",
        "args": { "text": "我来了，等我一下！" }
      },
      {
        "action": "follow",
        "args": { "target": "Steve", "distance": 3.0 }
      }
    ]
  }
}
```

### 调度与并发语义说明

- **`args`**：参数字典，字段名与类型严格对应 `capabilities` Schema 中的 `parameters`。无参数能力可传 `{}` 或省略。
- 通用参数只保留 `args.queue` 和 `args.preempt`，前者为 true 时优先排队。定时投递由插件负责。旧时间字段会导致该任务被拒绝。原语自身声明的 duration_ticks 继续生效。
- **通道并发（`channel`）**：
  - 不同通道的能力可以**天然并发**，例如 `follow`（`LOCOMOTION`）+ `look_at`（`HEAD`）+ `say`（`SPEECH`）可同时运行；在船上时 `move`（`LOCOMOTION`）与 `fish`（`HAND`）也可共存。
  - 同一通道的冲突任务会根据能力的 `interruptible` 属性自动抢占或排队。
  - 如需立刻打断所有动作，下发 `{"action": "stop_all", "args": {}}`。

---

## 6. 感知数据：状态缓存与事件

### 6.1 实时游戏事件（`c2s` `event`）

```json
{
  "v": 1,
  "id": "evt-001",
  "dir": "c2s",
  "type": "event",
  "ts": 1733220002000,
  "payload": {
    "event": "chat",
    "data": {
      "sender_name": "Steve",
      "sender_id": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
      "text": "Angel01 跟我去挖矿吧",
      "channel": "global"
    }
  }
}
```

所有内置事件类型及其 `data` 结构：

| `event` | 触发时机 | `data` 字段 |
|---|---|---|
| `chat` | 聊天、私聊、队伍、协作、TPA、调试消息 | `sender_name`, 可选 `sender_id`, `text` 或 `message`, `channel` |
| `damage` | 假人受伤，默认独立冷却 10 ticks | `amount` (float), `health_after` (float), `max_hp` (float), `food` (int), `armor` (int), `source`（有实体攻击者时是实体名；原版环境机制是 `环境(<中文名>)`，如 `环境(窒息)`、`环境(摔落)`；模组自定义伤害类型是 `模组(<原 id>)`，如 `模组(acid)`）, 可选 `nearby[]`（8 格内最多 5 个实体） |
| `death` | 假人死亡 | `message` (本地化死亡消息) |
| `join` | 真实玩家加入服务器 | `player_name` |
| `leave` | 真实玩家离开服务器 | `player_name` |
| `dimension_changed` | 假人切换维度 | `from`、`to` 为维度 ID |
| `structure_changed` | 进入或离开大型生成结构 | `dim`、`entered[]`、`exited[]`，同一次进出合并处理 |
| `environment_changed` | 假人在地表和地下之间切换 | `dim`、`from`、`to`，状态为 `surface` 或 `cave`，不代表发现特定结构 |
| `nearby_player_death` | 同维度 16 格内真人死亡，击杀方假人仅收到 `kill_player` | `victim_name`, `victim_id`, `dim`, `x`, `y`, `z`, `message`, `damage_source` |
| `ore_spotted` | 视野命中钻石矿、铁矿或金矿，每个假人同维度同坐标 5 分钟内只提醒一次 | `dim`、`ores[]`，每项含 `block` 及相对采样时假人脚下方块的 `dx`、`dy`、`dz`。按整条事件处理 |
| `kill_player` | 假人击杀玩家或另一假人 | `dim`, `x`, `y`, `z`, `victim_name`, `victim_id`, `victim_is_avatar`, `message`, `damage_source`, 可选 `weapon` |
| `game_mode_change` | 玩家切换游戏模式 | `player_name`, `old_mode`, `new_mode`, `text` |
| `inventory_changed` | 玩家操作假人背包并关闭后有净存取，仅通知该假人 | `player`、`player_id`（玩家 UUID）、`added`、`removed`（从假人视角各最多 12 项）、`truncated`，不要用差量覆盖背包状态 |
| `player_crouch_spam` | 同维度 16 格内的玩家在 40 ticks 内连续蹲起至少 3 次 | `player`, `count`, `distance`, `facing_you`, `text` |
| `task_finished` | 非待机任务终态。先缓存并回传 `task_ack`（每个任务最多重发 3 次），仅首次收到且 `notify=true` 才判断是否唤醒 | `action`, `task_id`, `status`, `tick`, `notify`, 下行附 request_id、task_index。可选 message、reason、result、target_uuid 和原语扩展字段 |

### 6.2 状态上报（`c2s` `state_report`）

```json
{
  "v": 1,
  "id": "sr-001",
  "dir": "c2s",
  "type": "state_report",
  "ts": 1733220003000,
  "payload": {
    "kind": "runtime",
    "seq": 12,
    "reason": "change",
    "data": {
      "player_id": "Angel01",
      "tick": 48200,
      "running": [{ "action": "follow", "task_id": "550e8400-e29b-41d4-a716-446655440000" }],
      "queued": [],
      "cooldowns": { "pillar_up": 40 }
    }
  }
}
```

- `seq`：单连接递增序号。
- `reason`：`"periodic"`（定时上报）或 `"change"`（变更上报）。
- 任务结束只走 [task_finished 与 task_ack](网络层接口契约.md)。运行态按变化整体覆盖，目标位置通过 target_uuid 关联 entities。
- `attack` 锁定有效目标后暂停 `follow`，跟随保留在 `runtime.running`，附 `suspended=true`。暂停期间冻结跟随时长，实体优先名额让给攻击目标。攻击结束后原任务自动恢复，保留 task_id 和跟随目标 UUID，恢复时省略 suspended。暂停和恢复均不发 `task_finished`，无需重发跟随。已停止或被替换的跟随不会恢复。

各 `kind` 的 `data` 结构一览：

| `kind` | `data` 字段说明 |
|---|---|
| `capabilities` | `player_id`, `task_queue_format`, `capabilities[]` |
| `runtime` | `player_id`, `tick`, `running[]`, `queued[]`, 可选 `cooldowns{}` |
| `pose` | `x`, `y`, `z`, `yaw`, `pitch`, `dim`（如 `"minecraft:overworld"`） |
| `vitals` | `hp`, `max_hp`, `food`, `armor`，水下/缺氧时附带 `air`, `max_air` |
| `hands` | `main_hand`: `{item, count}`, `off_hand`: `{item, count}` |
| `hotbar` | `selected_slot` (0–8), `slots[]`（非空槽位 `{slot, item, count}`） |
| `inventory` | `armor[]` (`{slot, item, count}`), `off_hand`, `items[]`（0–35 非空槽位 `{slot, item, count}`） |
| `sight` | `summary`（第一人称方块短句，最多 100 字，空串清除缓存） |
| `world_env` | `day_time` (0–23999), `is_day`, `raining`, `thundering`, `biome` |
| `entities` | `radius`, `entities[]`（默认向各方向扩展 16 格，上限 24 个实体，含 UUID、通道、相对运动及[实体详情](网络层接口契约.md)） |

### 6.3 从本地缓存读取状态

模组已移除 `query` 和 `query_result`。插件按假人和当前连接缓存 9 类状态，`summary` 直接在本地汇总。收到 `batch` 时遍历 `payload.items`，将每个 `state_report` 按 kind 整体替换。重连时清空旧代缓存。尚未收到的状态标记为未知。

- 新增第九类状态 `sight`，单帧和 `batch` 都按假人及连接代次覆盖缓存。`data.summary` 是最多 100 字的第一人称方块短句，空串清除缓存。每 10 tick 采样，常规每 20 tick 只上报最新一份短句。
- 下发 `{"action":"sight","args":{}}` 可提前刷新。同一 tick 共用一次采样，保持原周期。`task_finished` 照常 ACK，成功表示已提交状态，短句从 `state_report` 读取，不能假定帧到达顺序。
- `chat`、`damage`、`death` 复用最近的本地采样，不触发额外状态上报。拼装本次上下文时优先使用可选的 `event.payload.data.sight` 字符串，缺失时读取缓存。避免把两份短句重复放入提示词。

`telemetry.yml` 顶层 `sight` 默认开启。`enabled` 控制所有视野触发，`focus_range` 和 `fan_range` 默认 12 和 9 格（范围 1～24），`columns` 默认 5 列（5～7 列，每列三条射线），`max_kinds` 默认 4 项（1～4）。采样使用当前朝向，无转头动作，稀疏射线可能漏掉视野内的小目标。游戏内采集页可开关，其他参数修改文件后热重载。

`entities` 固定将假人碰撞箱向各方向扩展 16 格。插件可以按距离过滤已上报条目，无法临时扩大扫描范围。需要方块统计时仍可下发 `action` 的 `query_blocks` 原语，从 `task_finished.data.result` 读取结果并回传 `task_ack`。

`query_blocks` 从眼睛向四周及上下检查遮挡，不转头。以脚下方块为中心，半径 1～4 格（默认 2）的立方体内，`non_air_blocks` 和 `block_types` 仅统计采样可见的非空气方块。`counts` 按数量降序最多 24 种，`samples` 按方块中心到眼睛的距离独立选最近的 16 种，每种一个相对脚下的坐标。

---

## 7. 低 Token 与高响应最佳实践

1. **状态缓存静默更新，事件驱动唤醒 LLM**：
   - 收到 `state_report`（`pose` / `vitals` / `runtime` 等）时，仅更新服务端内存中的假人状态快照，**不要每次都触发 LLM 推理**。
   - 在聊天或通过插件筛选的游戏事件到达时，将最新状态快照拼入 Prompt 唤醒 LLM。
2. **把高频细节交给模组本地算法**：
   - 寻路避障、边缘防坠落、低价值方块搭桥、坐船划行、战斗放风筝、以及低血量零延迟保命反射均已在模组内本地实现，**无需让 LLM 逐格微操**。
   - LLM 只需下发高层意图（如 `follow`、`move`、`kite`、`fish`、`eat`、`mine`）。
3. **按状态类型更新缓存**
   - 1.2.0-beta 默认每 20 ticks 同步 `world_env`，昼夜、雨、雷、群系变化时补发。时间自然流逝不会触发额外同步。
   - `entities` 的 `interval_seconds` 控制实体扫描周期，默认 0.15 秒（3 ticks）。默认每次扫描都发送完整快照，空列表用于清空缓存。实体扫描受通道配额限制。受伤事件的 `nearby` 复用最近 3 ticks 内的主动实体快照。插件只将它用于本次受伤上下文，不要覆盖完整实体缓存。
4. **多假人路由**：
   - 服务端可按 `auth.payload.player_id`（或 `astrbot_id`）索引每条 WS 连接，轻松支持单进程托管多个不同人设的 MC 假人。

---

## 8. 最小可运行示例（Python）

以下脚本使用标准 `websockets` 库（`pip install websockets`）即可直接对接 AngelAvatar 模组，无需安装 AstrBot：

```python
import asyncio
import json
import time
import uuid
import websockets

EXPECTED_TOKEN = "your-shared-secret"
HOST = "0.0.0.0"
PORT = 6199


def make_env(msg_type: str, payload: dict) -> str:
    return json.dumps({
        "v": 1,
        "id": uuid.uuid4().hex,
        "dir": "s2c",
        "type": msg_type,
        "ts": int(time.time() * 1000),
        "payload": payload,
    }, ensure_ascii=False)


async def handle_avatar(ws):
    player_id = None
    results = {}
    ack_counts = {}
    state_cache = {}

    async for raw in ws:
        env = json.loads(raw)
        msg_type = env.get("type")
        payload = env.get("payload", {})

        # 1. 首帧鉴权
        if msg_type == "auth":
            if payload.get("token") != EXPECTED_TOKEN:
                await ws.send(make_env("auth_result", {"ok": False, "error": "invalid token"}))
                await ws.close(code=4003, reason="invalid token")
                return
            player_id = payload.get("player_id")
            print(f"[Connected] player_id={player_id}, mod={payload.get('mod_version')}")
            await ws.send(make_env("auth_result", {"ok": True}))

        # 2. 心跳回包
        elif msg_type == "heartbeat":
            await ws.send(make_env("heartbeat", {"seq": payload.get("seq", 0)}))

        # 3. 缓存能力集与状态快照（静默更新，不触发 LLM）
        elif msg_type in ("state_report", "batch"):
            for item in payload["items"] if msg_type == "batch" else [env]:
                if item.get("type") != "state_report":
                    continue
                report = item["payload"]
                state_cache[report["kind"]] = report["data"]

        # 4. 收到游戏事件（此处可替换为你的 LLM 推理调用）
        elif msg_type == "event":
            event_name = payload.get("event")
            data = payload.get("data", {})
            print(f"[{player_id}] Event {event_name}: {data}")

            if event_name == "chat":
                sender = data.get("sender_name", "")
                text = data.get("text", "")
                print("当前生命值", state_cache.get("vitals", {}).get("hp", "未知"))
                # 演示：并发下发看向玩家 + 聊天回复
                await ws.send(make_env("action", {
                    "tasks": [
                        {"action": "look_at", "args": {"target": sender}},
                        {"action": "say", "args": {"text": f"收到，{sender}！你刚才说：{text}"}},
                    ]
                }))

            elif event_name == "task_finished":
                # 最小示例仅缓存当前连接。生产环境应跨重连去重并限制缓存大小。
                task_id = data["task_id"]
                results.setdefault(task_id, data)
                if ack_counts.get(task_id, 0) < 4:
                    await ws.send(make_env("task_ack", {"task_id": task_id}))
                    ack_counts[task_id] = ack_counts.get(task_id, 0) + 1


async def main():
    async with websockets.serve(handle_avatar, HOST, PORT):
        print(f"AngelAvatar AI Bridge listening on ws://{HOST}:{PORT}/")
        await asyncio.Future()


if __name__ == "__main__":
    asyncio.run(main())
```

---

## 9. 联调配置与排查

1. 在服务端 `config/angelavatar/common.yml` 中配置 `astrbot_token: "your-shared-secret"`。
2. 在 `config/angelavatar/models.yml` 中为目标假人配置：
   ```yaml
   models:
     - player_id: "Angel01"
       display_name: "天使一号"
       astrbot_id: "angel_bot_01"
       astrbot_url: "ws://127.0.0.1:6199/"
   ```
3. 开发阶段推荐直接复制 [template/debug/](../template/debug/) 下的配置（默认开启 `telemetry.yml` 的 `global.debug: true`），可在服务端日志中实时看到每条 `[Telemetry-Debug]` 状态提交记录。
4. 游戏内使用管理员指令实时排障：
   - `/angela set Angel01 bridge status`：查看当前 WS 连接状态与最近错误。
   - `/angela set Angel01 bridge reconnect`：手动重置退避并立刻重连。
5. 如需参考自动化联调测试脚手架，可查阅仓库内的 [scripts/test_server_v02.py](../scripts/test_server_v02.py) 与 [服务端自动化测试指南.md](./服务端自动化测试指南.md)。
