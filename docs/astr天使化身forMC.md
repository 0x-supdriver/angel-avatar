# AstrBot → 天使化身 兼容插件可行性报告

调研日期：2026-11-27。目标：确定假人 AI 的实现设计。基线：Minecraft 26.1.2 / NeoForge 26.1.2.130 / Java 25，强制前置 Fox Model Loader: Revival 2.1.1。AstrBot 侧按主线 v4.30.0-beta.2（2026-11-26 发布，https://github.com/AstrBotDevs/AstrBot/releases/tag/v4.30.0-beta.2）与稳定版评估；兼容插件建议声明 `astrbot_version: ">=4.24,<5>"`。

检索范围：AstrBot 官方文档站 https://docs.astrbot.app 、官方仓库 https://github.com/AstrBotDevs/AstrBot 、插件市场 https://cloud.astrbot.app/market 、GitHub 关键词 `astrbot_plugin` + `minecraft` / `天使之魂` / `angel_memory` / `soul` / `persona` / `spirit`。未找到的项目在对应节明确标注。

## 1. AstrBot 插件开发框架

官方仓库 https://github.com/AstrBotDevs/AstrBot ，AGPL-3.0，47.6k stars，Python 3.12+。插件模板 https://github.com/Soulter/helloworld 。开发指南 https://docs.astrbot.app/dev/star/plugin-new.html ，最小实例 https://docs.astrbot.app/dev/star/guides/simple.html 。

### 1.1 插件形态与目录

插件是放在 `AstrBot/data/plugins/<name>/` 的 Python 包，类继承 `astrbot.api.star.Star`，主文件必须叫 `main.py`，元数据必须在 `metadata.yaml`。插件代码运行在 AstrBot 进程内，由框架在启动/重载时注入，直接使用 AstrBot 的 asyncio 事件循环。

```
astrbot_plugin_angel_avatar/
├─ metadata.yaml          # 必需，市场与加载依赖它
├─ main.py                # 必需，Star 子类
├─ _conf_schema.json      # 可选，WebUI 配置
├─ requirements.txt       # 可选，pip 依赖
├─ logo.png               # 可选
├─ views/<view>/index.html # 可选，插件页面
└─ skills/                # 可选，随插件分发 Skill
```

`metadata.yaml` 必填 `name` / `display_name` / `desc` / `version` / `author` / `repo`；可选 `short_desc`、`astrbot_version`、`support_platforms`、`tags`、`category`。发布规范见 https://docs.astrbot.app/dev/star/plugin-publish.html ，市场 JSON 规范见 https://docs.astrbot.app/dev/plugin-market/2026-06-27.html 。市场发布走 https://cloud.astrbot.app/publish ，压缩包上限 16 MB，安装身份按 `author/name` 校验。

### 1.2 入口与生命周期

入口类签名：

```python
class AngelAvatarBridge(Star):
    def __init__(self, context: Context, config: AstrBotConfig):
        super().__init__(context)
        self.context = context
        self.config = config
        self.logger = ...   # 每个插件自动拥有 self.logger，也可 from astrbot.api import logger

    async def terminate(self):
        """插件卸载/停用时调用，关闭 WS、任务与后台协程。"""
```

`Context` 提供 `provider_manager`、`persona_manager`、`conversation_manager`、`platform_manager`、`send_message(umo, chain)`、`llm_generate()`、`tool_loop_agent()`、`decision`、`register_web_api()`、`add_llm_tools()`、`get_all_stars()` 等。详见 https://docs.astrbot.app/dev/star/guides/other.html 与 https://docs.astrbot.app/dev/star/guides/ai.html 。

启动完成钩子：

```python
@filter.on_astrbot_loaded()
async def on_loaded(self):
    ...
```

调试方式：启动 AstrBot 本体，改代码后在 WebUI「插件」页点卡片刷新图标热重载；失败插件在「加载失败插件」列表里重载。日志用 `astrbot.api.logger` 或 `self.logger`，不用标准 `logging`。

### 1.3 事件体系

消息统一封装为 `AstrMessageEvent`，平台原始消息在 `event.message_obj.raw_message`，纯文本在 `event.message_str`，会话唯一标识 `event.unified_msg_origin`（形如 `platform:message_type:session_id`）。文档：https://docs.astrbot.app/dev/star/guides/listen-message-event.html 。

装饰器注册处理函数，前两个参数固定为 `self`、`event`：

| 装饰器 | 用途 |
|---|---|
| `@filter.command("name")` / `@filter.command_group("g")` | 指令与指令组，支持别名 `alias=`、参数自动解析、`priority=` |
| `@filter.event_message_type(EventMessageType.ALL/PRIVATE_MESSAGE/GROUP_MESSAGE)` | 私聊/群聊过滤 |
| `@filter.platform_adapter_type(...)` | 平台适配器过滤 |
| `@filter.permission_type(PermissionType.ADMIN)` | 管理员指令 |
| `@filter.llm_tool(name=...)` | 把方法注册成 LLM 工具 |

多个过滤器是 AND 逻辑。`event.stop_event()` 终止后续传播（含其它 handler 与 LLM 请求）。主动消息用 `await self.context.send_message(event.unified_msg_origin, chain)`。钩子不能与上述过滤器混用。

事件钩子清单（旧指南仍有效，https://docs.astrbot.app/dev/star/plugin.html ）：

| 钩子 | 触发点 | 可操作对象 |
|---|---|---|
| `on_astrbot_loaded` | AstrBot 初始化完成 | 无 |
| `on_llm_request` | LLM 调用前 | `ProviderRequest`，可改 `system_prompt` / `extra_user_content_parts` / `contexts` |
| `on_llm_response` | LLM 调用后 | `LLMResponse` |
| `on_agent_begin` | Agent 开始运行（>4.23.1） | `ContextWrapper[AstrAgentContext]` |
| `on_using_llm_tool` | 工具调用前（>4.23.1） | `FunctionTool`、参数 |
| `on_llm_tool_respond` | 工具调用后（>4.23.1） | 工具、参数、结果 |
| `on_agent_done` | Agent 运行完成（>4.23.1） | `LLMResponse` |
| `on_decorating_result` | 发送前装饰 | `event.get_result().chain` |
| `after_message_sent` | 发送后 | 无 |

优先级：指令、监听器、钩子默认 `priority=0`，数值越大越先执行。

### 1.4 配置、依赖与存储

配置用插件目录下 `_conf_schema.json`，AstrBot 自动保存到 `data/config/<plugin_name>_config.json` 并在实例化时注入 `AstrBotConfig`（dict 子类）。支持 `string/text/int/float/bool/object/list/dict/template_list`、`secret`、`default`、`_special`（`select_provider`、`select_persona`、`select_provider_tts/stt`）。Schema 升级自动补默认值，不删多余键。文档 https://docs.astrbot.app/dev/star/guides/plugin-config.html 。

依赖只用 pip 的 `requirements.txt`；网络请求禁用 `requests`，用 `aiohttp`/`httpx`。持久化放 `data/`：KV 用 `self.put_kv_data/get_kv_data/delete_kv_data`（>=4.9.2），大文件放 `data/plugin_data/{plugin_name}/`。文档 https://docs.astrbot.app/dev/star/guides/storage.html 。

### 1.5 可直接抄的骨架

`metadata.yaml`：

```yaml
name: astrbot_plugin_angel_avatar
display_name: 天使化身兼容插件
desc: "把 AstrBot 的人格、记忆与决策接入 Minecraft 假人实体"
version: 0.1.0
author: your-name
repo: https://github.com/your-name/astrbot_plugin_angel_avatar
astrbot_version: ">=4.24,<5"
category: 工具
tags: [minecraft, astrbot, avatar, ai]
```

`_conf_schema.json` 关键字段：

```json
{
  "ws_host": {"description": "WS 监听地址，跨机器用 0.0.0.0", "type": "string", "default": "127.0.0.1"},
  "ws_port": {"description": "WS 端口", "type": "int", "default": 8765, "slider": {"min": 1024, "max": 65535, "step": 1}},
  "ws_path": {"description": "WS 路径", "type": "string", "default": "/ws"},
  "token": {"description": "两端一致的 Bearer Token", "type": "string", "default": "", "secret": true},
  "avatar_umo": {"description": "承载假人会话的 UMO", "type": "string", "default": ""},
  "persona_id": {"description": "假人使用的人格 ID", "type": "string", "default": "", "_special": "select_persona"},
  "decision_provider_id": {"description": "门控用判断提供商", "type": "string", "default": "", "_special": "select_provider"},
  "push_interval_ms": {"description": "状态上报最小间隔", "type": "int", "default": 500}
}
```

`main.py`：

```python
from astrbot.api.event import filter, AstrMessageEvent
from astrbot.api.star import Context, Star
from astrbot.api import AstrBotConfig, logger


class AngelAvatarBridge(Star):
    def __init__(self, context: Context, config: AstrBotConfig):
        super().__init__(context)
        self.context = context
        self.config = config
        self._server = None
        self._pending = {}  # task_id -> asyncio.Future，由 WS 线程投递

    @filter.on_astrbot_loaded()
    async def on_loaded(self):
        """在这里启动 WS 服务；不要把阻塞循环放进 __init__。"""
        token = self.config.get("token") or ""
        if not token:
            logger.warning("[angel_avatar] 未设置 token，拒绝启动桥接")
            return
        # self._server = await start_ws_server(self.config, self._on_message)

    async def terminate(self):
        if self._server:
            await self._server.close()

    @filter.command("avatar")
    async def avatar(self, event: AstrMessageEvent):
        """查看假人连接与任务状态"""
        yield event.plain_result(f"connected={self._connected()}, tasks={len(self._pending)}")

    @filter.on_llm_request()
    async def inject_game_context(self, event: AstrMessageEvent, req):
        """只对走主回复管线的会话注入动态游戏上下文。"""
        snap = self._latest_snapshot(event.unified_msg_origin)
        if snap:
            req.extra_user_content_parts.append(snap.as_temp_part())

    def _connected(self) -> bool:
        return bool(self._server)

    def _latest_snapshot(self, umo: str):
        return None

    def _on_message(self, msg: dict):
        """WS 收包回调；只做解析、校验、入队，不直接操作游戏。"""
        return None
```

工具注册用 `@dataclass` + `FunctionTool[AstrAgentContext]`，再把实例传给 `self.context.add_llm_tools(...)`；或用 `@filter.llm_tool`，但 docstring 必须有 `Args:` 段且格式为 `参数名(类型): 描述`。示例与限制见 https://docs.astrbot.app/dev/star/guides/ai.html 。

## 2. 人格与记忆机制

### 2.1 存储位置

人格与对话历史存在 `AstrBot/data/data.db`（SQLAlchemy/SQLModel 异步 ORM，表定义 https://github.com/AstrBotDevs/AStrBot/blob/master/astrbot/core/db/po.py ）：

| 对象 | 位置 | 内容 |
|---|---|---|
| `Persona` | `personas` 表 | `persona_id`、`system_prompt`、`begin_dialogs`、`tools`、`skills` |
| `ConversationV2` | `conversations` 表 | `content` JSON 消息段、`persona_id`、`title`、`token_usage` |
| `PlatformMessageHistory` | `platform_message_history` 表 | 平台原始消息链，供审计与群聊上下文 |
| `Preference` 等 | 同库 | 配置、配额、cron 等 |

新版主线另有事件溯源的 `ConversationStore`（`ConversationEvent/Revision/Read`），v4.30.0-beta.2 把子代理历史迁入其中（release notes）。插件读历史优先用 `self.context.conversation_manager`，不要直接读库表。

人格管理器：

```python
persona = self.context.persona_manager.get_persona(persona_id)
conv = self.context.conversation_manager
cid = await conv.get_curr_conversation_id(event.unified_msg_origin)
conversation = await conv.get_conversation(event.unified_msg_origin, cid)
default_v3 = self.context.persona_manager.get_default_persona_v3(event.unified_msg_origin)
```

默认人格由 `provider_settings.default_personality` 指定；`persona_pool` 尚未实际使用。配置文件里的顶层 `persona` 已在 4.0.0 废弃，仅作迁移来源。字段说明 https://docs.astrbot.app/dev/astrbot-config.html 。

### 2.2 长期记忆与群聊上下文

- `provider_ltm_settings.group_icl_enable`：把群聊记录注入模型上下文，内容放在系统提示词，默认 false，最多保留 1000 条。
- `provider_settings.max_context_length`：超限丢最旧轮次，-1 不限。
- 内置知识库：RAG，上传资料切片建索引，聊天时检索片段注入请求；需要单独的嵌入模型，可选重排。文档 https://docs.astrbot.app/use/knowledge-base.html 。插件也可以自建向量库或复用知识库。

### 2.3 关键问题：插件如何拿到“基于人格和记忆的决策”

结论：有现成 hook 与内部封装，插件不需要裸调 LLM。

1. **LLM 请求前注入**：`@filter.on_llm_request()` 拿到 `ProviderRequest`，可改 `req.system_prompt`、`req.extra_user_content_parts`、`req.contexts`。动态内容（时间、状态、本轮相关记忆）放 `extra_user_content_parts`，用 `TextPart(text=...).mark_as_temp()` 标记为只参与本轮、不写入历史（>=4.24.0）；稳定人设与全局规则才追加到 `system_prompt`。`ProviderRequest` 字段定义 https://github.com/AstrBotDevs/AstrBot/blob/master/astrbot/core/provider/entities.py ，字段含义见文档 https://docs.astrbot.app/dev/star/plugin.html 。
2. **复用内部 LLM 封装与提供商配置**：
   - `provider_id = await self.context.get_current_chat_provider_id(umo=event.unified_msg_origin)`
   - `await self.context.llm_generate(chat_provider_id=provider_id, prompt=..., contexts=..., system_prompt=..., tools=...)`
   - `await self.context.tool_loop_agent(event=..., chat_provider_id=..., prompt=..., system_prompt=..., tools=ToolSet([...]), max_steps=...)`
   - `self.context.decision.ask(...)`：独立的低延迟结构化判断提供商，适合“要不要动、选哪个动作”，与聊天模型互不影响（https://docs.astrbot.app/dev/star/guides/ai.html ）。
   - `Context` 源码 https://github.com/AstrBotDevs/AstrBot/blob/master/astrbot/core/star/context.py 。
3. **人格接入**：普通 IM 会话由主回复管线自动加载 `persona_id` 对应的 system prompt 与历史。插件主动发起的独立 `llm_generate` / `tool_loop_agent` 不经过 `on_llm_request` 钩子，需要插件自己把人格与记忆摘要拼进 `system_prompt` / `prompt`。社区已确认该边界：`on_llm_request` 注入只对平台完整提示词组装链路生效，插件内部独立 LLM 调用不受影响（https://github.com/Him666233/astrbot_plugin_group_chat_plus ）。
4. **记忆接入两条路**：
   - 被动注入：插件挂 `on_llm_request`，按当前输入召回少量记忆，放入 `extra_user_content_parts` 并 `mark_as_temp()`。参考实现 https://github.com/KonmaKanSinPack/astrbot_plugin_simple_memory 、https://github.com/zhanzhao2/astrbot-plugin-persistent-memory （LanceDB 向量+BM25+rerank）。
   - 主动回忆：注册 `memory_recall` / `memory_store` 之类工具，让模型在 Agent 循环里按需调用。
5. **自主决策路径**：假人动作由游戏事件触发而非用户聊天。推荐插件为每个假人实例维护一个绑定 `persona_id` 的隐藏会话，收到游戏事件后用 `tool_loop_agent` 组装「人格 system prompt + 最近记忆摘要 + 压缩状态」，工具集只含有限动作原语；输出结构化动作。不要用自由文本生成动作再解析。

未找到：AstrBot 官方提供面向第三方进程的 WebSocket 推送通道。官方开放接口是 HTTP/SSE（`POST /api/v1/chat`、`GET /api/v1/chat/sessions`、`GET /api/v1/personas` 等，需 API Key 与 scope，https://docs.astrbot.app/dev/openapi.html ）。因此本项目的双向实时链路需要插件自己开 WS 服务。

## 3. 「天使之魂」插件

结论：存在，可用，但它解决的是记忆与人格，不解决游戏身体控制。

- 仓库：https://github.com/kawayiYokami/astrbot_plugin_angel_memory
- 展示名：天使之魂；作者 kawayiYokami；当前 metadata 版本 3.1.0（https://raw.githubusercontent.com/kawayiYokami/astrbot_plugin_angel_memory/master/metadata.yaml ）
- 许可：GPL-3.0（https://github.com/kawayiYokami/astrbot_plugin_angel_memory/blob/master/LICENSE ）
- 市场条目：https://cloud.astrbot.app/market 搜「天使之魂」
- 同系列「天使之心」https://github.com/kawayiYokami/astrbot_plugin_angel_heart （AGPL-3.0，152 stars），提供群聊状态机、轻重双模型、能量与主动应答；当前 README 写明天使之魂只装自己也能跑，推荐搭配天使之心。

### 3.1 能力

- 长期记忆：从对话提取「判断/依据/线索」三字段记忆，按人格或群聊分柜，支持公共柜。
- 知识库：`raw/` 下 Markdown 卡片笔记 + `.angel/note/` 自写笔记，参与检索。
- 灵魂状态：四对情绪影响语气与表达，不改变记忆量；状态只在内存。
- 睡眠维护：每日整理、衰减、备份。
- 工具：`angel_remember` / `angel_recall` / `angel_note_read` / `angel_note_create`。
- WebUI：记忆浏览、用户画像、标签调试、导入导出。
- 可选嵌入与重排；BM25 始终可用。

### 3.2 与本需求的关系与缺口

可复用点：

1. 记忆召回与注入模式：按 UMO/人格分柜、检索后注入 `extra_user_content_parts`、短卡片优于长文。
2. 知识库组织：`raw/<主题>/*.md`，一条一卡片。
3. 工具形态：把「记住/回忆/读笔记/写笔记」做成 LLM 工具，假人可用同一套工具读写长期记忆。
4. WebUI 与数据导入导出，可用于人工修订假人的记忆。

缺口（本兼容插件必须自研）：

1. 没有游戏状态上行协议、没有动作原语、没有假人实体概念。
2. 它的记忆作用域是 IM 会话/群/人格，需要增加「游戏世界状态」这一新的触发源与作用域（如 `angelavatar:<instance>`）。
3. 它的决策发生在 IM 回复链路；假人自主行为要走 `tool_loop_agent` 或隐藏会话，并处理 MC 主线程约束。
4. 许可为 GPL-3.0：直接复制其代码或改编进本插件会触发 GPL 义务。安全做法是「并列安装 + 通过工具/UMO 集成」，不 import 其内部模块、不拷贝源码；若必须读它的数据文件，先做合规确认。

## 4. 通信通道

### 4.1 选型对比

| 方案 | 结论 |
|---|---|
| WebSocket | 推荐。全双工、帧开销小、天然心跳、Java 25 自带 `java.net.http.WebSocket`、Python 侧 `aiohttp`/`websockets` 成熟 |
| HTTP 轮询/SSE | 可做单向下行（插件→Mod），上行要另开端口；qcm 插件用 HTTP+AES（https://github.com/huntersxy/astrbot_plugin_qcm ），端口 26333。延迟与实现复杂度更高 |
| 裸 TCP | 可行但要自己设计帧边界、心跳、TLS；无现成收益 |
| UDP | 不适合动作指令，丢包乱序需自处理；只适合高频状态广播且能容忍丢失 |
| 命名管道/本地 socket | 仅限同机，跨机器作废；可作为同机低延迟备选，但不作为主链路 |

### 4.2 推荐架构

沿用 MineAstr 已验证的形态：AstrBot 插件侧开 WS 服务端，MC 服务端内的模组主动外连。参考 https://github.com/Hgit-1/MineAstr/tree/astrbot-plugin 与 https://github.com/Hgit-1/MineAstr/tree/minecraft-mod ，默认 `ws://127.0.0.1:8765/ws`，鉴权 `Authorization: Bearer <token>`，断开按 `reconnectSeconds=5` 重连。另一个同类实现是 astrbot_plugin_minecraft_adapter（https://github.com/Railgun19457/astrbot_plugin_minecraft_adapter ），插件与 MC 端用 WebSocket + REST，token 鉴权，多服务器，当前插件 v2.0.2 / 端 v2.0.5。

选 Mod 主动外连的理由：MC 侧不用监听端口，跨机器只需 AstrBot 侧放行一个端口；符合租赁服常见网络结构；断线重连逻辑集中在 Mod。代价是 AstrBot 必须对 MC 可达；若 MC 在公网红墙后而 AstrBot 在内网，可改用反向模式（插件连 Mod 的 WS 服务端），MineAstr 与 mcqq 都支持正/反两向。

默认参数建议：端口 `8765`（避开 MC 25565 与查询 25565/25575），路径 `/ws`；同机 `127.0.0.1`，跨机 `0.0.0.0`；公网必须经反向代理上 `wss://`，不要把明文监听口暴露公网。

### 4.3 JSON 协议草案

统一信封：

```json
{
  "v": 1,
  "id": "b3f1...",
  "dir": "c2s",
  "type": "action",
  "ts": 1764200000000,
  "payload": {}
}
```

`dir` 取值 `c2s`（Mod→插件）/ `s2c`（插件→Mod）。`id` 用于 ack 与去重。

消息类型：

| type | dir | payload 关键字段 |
|---|---|---|
| `auth` | c2s | `instance_id`, `token`, `client="angel-avatar"`, `mc_version`, `mod_version`, `protocol_min/max` |
| `auth_result` | s2c | `ok`, `error`, `assigned_uuid`, `server_tick_ms` |
| `heartbeat` | 双向 | `seq`, `load_ms` |
| `action` | s2c | `task_id`, `action`, `params`, `timeout_ms` |
| `ack` | 双向 | `task_id`, `status=accepted/completed/failed/canceled`, `result`, `error` |
| `query` | s2c | `query_id`, `kind=pose/vitals/inventory/entities/blocks/time`, `args` |
| `state_report` | c2s | `kind`, `seq`, `data`, `reason=periodic/triggered/delta` |
| `event` | c2s | `event=chat/damage/death/join/leave/advancement/dimension_change`, `data` |
| `error` | 双向 | `code`, `message`, `fatal` |
| `batch` | 双向 | `items:[...]`，用于合并高频状态 |

动作指令示例：

```json
{"v":1,"id":"a1","dir":"s2c","type":"action","payload":{
  "task_id":"t-1001","action":"move","timeout_ms":30000,
  "params":{"target":{"x":120.5,"y":64.0,"z":-310.5},"mode":"walk"}
}}
```

状态上报示例：

```json
{"v":1,"id":"s1","dir":"c2s","type":"state_report","payload":{
  "kind":"pose","seq":9182,"reason":"delta",
  "data":{"x":120.5,"y":64.0,"z":-310.5,"yaw":91.5,"pitch":0.0,"dim":"minecraft:overworld"}
}}
```

鉴权建议：token 用长随机串，随 `auth` 首帧或 `Authorization` 头发送；插件校验通过后才允许 `action`/`query`。每个 AstrBot 机器人实例对应一个 `instance_id` 与假人 UUID，映射持久化在插件 `data/plugin_data/` 下，服务器重启后可恢复绑定。协议带 `protocol_min/max` 协商，版本变动时降级并保留连接。

### 4.4 并发与线程安全（MC 主线程约束）

- WS 收包运行在 Netty/插件 IO 线程。该线程只做 JSON 解析、鉴权、入队，禁止调用 `ServerPlayer`/`Level`/`Entity` 等游戏 API。
- 动作意图放入有界队列（建议 `ArrayBlockingQueue`/协程安全队列），在 `ServerTickEvent`/`ServerChatEvent` 等主线程事件里取出执行。移动、攻击、交互等一次只允许一个活动任务；新任务按策略取消旧任务或排队。
- 状态快照在主线程构建成不可变对象，用 `volatile`/`AtomicReference` 发布；WS 线程只读快照并序列化，不遍历世界。
- 上行发送串行化：单 writer + 发送锁，避免多 tick 并发写同一 WebSocket；单包上限建议 1 MiB，超长按 `batch` 拆分。
- 频率整形：见第 6 节；插件侧再做一层令牌桶，防止 Mod 高频刷屏触发限流。
- 断线：Mod 侧指数退避重连（初始 5 s，上限 60 s），重连后补发一次全量状态；插件侧把未 ack 的动作标记失败并可选择重放。

## 5. 决策映射

### 5.1 有限动作原语

以模组可稳定执行的闭集为准，建议首批：

| 原语 | 参数 |
|---|---|
| `move` | `target{x,y,z}` 或 `follow_player(uuid)`，`mode=walk/sprint` |
| `look` | `yaw,pitch` 或 `target{x,y,z}` |
| `jump` / `sneak` / `sprint` | `duration_ticks` |
| `attack` | `target_entity_id` 或 `direction`，受冷却与生命保护约束 |
| `interact` | `block_pos` 或 `entity_id`，`hand=main/off` |
| `use_item` | `slot`，`duration_ticks` |
| `select_slot` / `drop` / `equip` | `slot`，数量 |
| `eat` | `slot`，由模组做安全检查 |
| `say` | `text`，可选项 `broadcast=true` |
| `wait` | `ticks` |
| `emote` | `anim`，交给 Fox 动画层 |

`mine`/`place` 作为第二阶段扩展，涉及破坏与世界修改，必须额外确认与禁区检查。

### 5.2 意图到原语的映射流程

1. 插件把动作原语注册为 LLM 工具，schema 用 JSON 对象，参数枚举化（`action` 用 enum，方向用角度区间）。
2. 触发源只有三类：玩家聊天/被点名、游戏事件（受击、死亡、时间变化）、定时低频巡检。禁止每 tick 请求模型。
3. 每次决策输入只包含：人格 system prompt（稳定前缀）、最近记忆摘要（临时）、压缩状态（临时）、允许工具列表。
4. 先用 `context.decision.ask()` 做门控：是否响应、选哪个原语、是否需要工具；低置信度直接忽略。
5. 主决策用 `tool_loop_agent`，`max_steps` 设小（如 8），单步超时与总超时双限制。
6. 输出必须是结构化 JSON 动作；解析失败按错误处理并重试一次，仍失败则放弃并上报，不猜动作。
7. 模组执行前做二次校验：权限、距离、维度、生命/饥饿红线、黑名单方块/实体、动作速率。

### 5.3 省 token 手段

- 世界状态默认不进 prompt，改为按需 `query` 工具结果；模型需要时才拉取。
- 状态摘要压缩：坐标保留 1 位小数，附近实体按类型聚合计数，背包只报快捷栏与关键物品数量。
- 增量更新：只发变化量，加 `seq`，插件侧维护最新快照，重复快照丢弃。
- 事件触发式：聊天/受击/死亡立即推；位置与生命按阈值或 0.2–1 Hz；时间天气 1/min。
- 动作原语替代文本生成：模型输出小 JSON，不生成解释性长文；说话内容单独走 `say`，默认短句。
- 缓存友好：人格与长期规则固定在最前；动态块放 `extra_user_content_parts` 并 `mark_as_temp()`，避免打断提供商前缀缓存（文档明确提示动态内容进 system prompt 会显著抬高成本）。
- 门控前置：`decision` 便宜模型先筛，主模型只处理需要推理的轮次。
- 上下文上限：`max_context_length` 与临时内容不入库，减少历史膨胀。

## 6. 上行信息

| 类别 | 粒度 | 频率建议 |
|---|---|---|
| 坐标/朝向/维度 | 1 位小数；维度变更即推 | 移动时 5–10 Hz，静止 1 Hz 兜底 |
| 血量/饥饿/护甲/经验 | 整数或半格 | 变化即推，最低 1–2 Hz |
| 背包/快捷栏 | 槽位 + 物品 id + 数量；不含完整 NBT | 槽位变化即推，周期 2–5 s |
| 附近实体 | 类型计数、最近距离、敌对/中立分类；必要时单个实体 id | 1 Hz；敌对进入半径立即推 |
| 附近方块 | 按需查询，不周期推 | 仅 `query` |
| 时间/天气/维度 | 游戏刻、天气状态 | 1/min 或变化即推 |
| 聊天 | 发送者、文本、频道 | 立即 |
| 受击/死亡/复活 | 伤害源、数值、死亡坐标（仅内部） | 立即 |
| 加入/离开/成就 | 玩家名、事件 | 立即 |
| 服务器状态 | TPS/MSPT、在线人数 | 5–10 s |
| 连接/任务状态 | 心跳、当前任务 id 与阶段 | 心跳 5–10 s；任务状态变化即推 |

坐标、背包、截图类信息属于玩家数据，多人服务器必须做隐私告知、权限与最小化采集；参考 MineAstr 的隐私开关与告知设计（https://github.com/Hgit-1/MineAstr/tree/minecraft-mod ）。

## 7. 结论

### 7.1 技术可行性

可行。三条依据：

1. AstrBot 插件框架提供完整生命周期、事件钩子、LLM/Agent 封装、人格与会话管理器、配置与调试链路（https://docs.astrbot.app/dev/star/plugin-new.html ）。
2. 已有同形态落地项目：MineAstr 用 AstrBot 插件 + NeoForge Mod + WebSocket + Bearer token + LLM 工具 + 状态查询，验证了桥接、鉴权、重连、状态上报与 Agent 任务协议（https://github.com/Hgit-1/MineAstr ）；astrbot_plugin_minecraft_adapter 验证了多服务器与指令白名单（https://github.com/Railgun19457/astrbot_plugin_minecraft_adapter ）。
3. 「天使之魂」提供了可借鉴的记忆分柜、召回注入与工具形态（https://github.com/kawayiYokami/astrbot_plugin_angel_memory ）。注意它当前版本面向 IM 陪伴，假人动作控制仍需自研。

差异点：MineAstr Mod 面向 Minecraft 1.21.1 / NeoForge 21.1.219，其 Agent 用 Mineflayer Node 子进程；本项目改用 YSM/Fox 假玩家实体。协议与设计可复用，版本适配与实体实现要重做。

### 7.2 主要风险

- 网络延迟：LLM 往返加 WS 往返，动作会滞后。模组内置本地安全层（自动进食、低血撤退、溺水/坠落中止、禁区），联网只负责意图；动作超时与取消语义必须明确。
- 线程安全：MC 主线程约束是硬约束；跨线程直接碰实体会崩服。用主线程队列 + 不可变快照 + 单 writer 上行。
- 服务端无头：纯服务端可用，但不能依赖客户端 GUI；配置走 TOML，渲染同步走 Fox 服务端通道。
- 多人同步：假人必须对所有客户端可见；复用原版玩家实体与 Fox 的 `MODEL_INFO`/`FakePlayerAppearanceService`，避免自定义载荷导致客户端掉线；遵守反作弊与服规，不做隐藏假人。
- 版本变动：MC/NeoForge/Fox 升级会改映射与 API。锁定版本，Fox 调用收拢到单个类并用 `ModList.get().isLoaded("foxmodelloader")` 包裹，异常时降级原版外观。
- 许可：AstrBot 本体 AGPL-3.0；天使之魂 GPL-3.0、天使之心 AGPL-3.0。自研插件默认独立仓库，集成方式选「工具/UMO 并列」，不拷贝源码。
- 隐私与授权：采集位置、背包、聊天需服主告知与同意；不上传敏感数据到外部模型。

### 7.3 工作量估算（人日）

兼容插件侧：

| 模块 | 人日 |
|---|---|
| 插件骨架、metadata、配置 Schema、日志 | 1–2 |
| WS 服务、token 鉴权、心跳、重连、协议编解码 | 2–3 |
| 动作任务队列、取消/超时、ack、幂等 | 2–3 |
| 状态接收、缓存、增量合并、上行分发 | 2–3 |
| 人格绑定、记忆召回注入、`tool_loop_agent` 决策链 | 3–5 |
| 省 token 策略（摘要、事件触发、缓存、decision 门控） | 2–3 |
| 联调（同机/跨机/断线/并发/压力） | 3–5 |
| 文档、市场发布 | 1–2 |
| 合计 | 16–26 |

模组侧桥接相关（不含假人实体与 Fox 渲染本体）：

| 模块 | 人日 |
|---|---|
| WS 客户端、协议、鉴权、重连 | 2–3 |
| 主线程任务队列、动作执行、安全红线 | 4–6 |
| 状态采集、快照、事件 Hook | 3–5 |
| 配置、持久化、实例绑定 | 2–3 |
| 与插件联调 | 3–5 |
| 合计 | 14–22 |

假人实体、连接模拟、Fox 模型接入、寻路/动画属于模组本体工程，不在此表内；按复杂度另估 20–40 人日。

### 7.4 分阶段落地

阶段 1：单向指令打通。插件 WS 服务 + token 鉴权 + `say`/`look`/`move` 三个原语 + 心跳与重连；模组执行并回 ack。验收：假人在游戏里可见、能走向目标、能说话、断线可重连。约 5–8 人日。

阶段 2：状态回传。坐标/朝向/血量/饥饿/快捷栏/时间天气 + 聊天/受击/死亡事件，增量与频率整形，插件侧缓存最新快照。验收：WebUI 或调试指令能读到假人实时状态，断线补发全量。约 5–8 人日。

阶段 3：人格与记忆。为假人绑定 `persona_id`；用 `on_llm_request` 注入游戏上下文与召回记忆；用 `decision` 门控、`tool_loop_agent` 输出动作；接入天使之魂工具或自研等价记忆层。验收：假人对玩家发言有稳定人格反应，长期记忆可召回。约 6–10 人日。

阶段 4：安全与加固。wss/反向代理、权限与命令白名单、反作弊适配、隐私告知、协议版本协商、Fox 降级路径。约 3–5 人日。
