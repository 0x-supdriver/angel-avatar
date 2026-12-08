# 相关项目对比与开发时间线

本文档记录 **AngelAvatar（天使化身）** 与同类 Minecraft AI 伙伴项目在架构分工、代码来源与公开时间线上的客观对比，供社区与开发者查证。

---

## 一、架构与实现层对比（AngelAvatar vs. Numen）

| 维度 | Numen / 言出法随 | AngelAvatar（天使化身） |
|---|---|---|
| 大脑位置 | 模组内 Java Agent Loop + Lua 沙箱 | 模组外 [AstrBot](https://github.com/AstrBotDevs/AstrBot)（Python），通过 WebSocket 通信 |
| 扩展方式 | 插件注册 Lua API + Markdown 技能 | 内置 Java 能力原语 + RPC（通过 JSON Schema 向外部大脑暴露） |
| 外接大脑 | 自身充当 MCP Server | 自身作为外置大脑在游戏内的“身体”与执行器 |
| 寻路实现 | 参考 Baritone 思路重写 | 自写主线程体素快照 + 后台异步混合增量 A\*（Hybrid Repair-A\*） |
| 开源许可 | LGPL-3.0 | MIT（假人连接层附 Carpet `NOTICE`） |
| 公开时间 | 2026-05 建仓，2026-06 起公开 | 2026-11-27 设计调研，2026-11-28 建仓 |

### 代码溯源说明

1. **零代码依赖与零复用**：全仓检索 `numen` / `言出法随` / `dwinovo` 为 **0 命中**，仓库不包含 Numen 的任何源码、资源或依赖。
2. **假人连接层的公共上游**：本仓库根目录 [`NOTICE`](../NOTICE) 已明确注明，假人虚拟网络连接层参考并移植自 **Carpet Mod**（MIT License，gnembon）的 `EntityPlayerMPFake` / `FakeClientConnection` 思路。
3. **相似层对比**：AngelAvatar 的 `FakeClientConnection` 与 Numen 的 `FakeConnection` 虽然都继承原版 `Connection` 并使用 Netty `EmbeddedChannel`，但构造方式、重写方法与职责划分各不相同；最接近的一层恰恰源自同一个公共开源上游（Carpet），属于**共同祖先**，而非互相复制。

---

## 二、其他相关项目

- **MineAstr**：采用 AstrBot + Mineflayer 子进程方案；AngelAvatar 改为 NeoForge 服务端原生假玩家实体，无需维护外部协议机器人客户端。
- **Mindcraft / Voyager**：LLM 在 Minecraft 中自主行动与工具调用方向的早期先驱项目。
- **Carpet Mod**：服务端假玩家连接与实体封装的参考上游（MIT，详见 [`NOTICE`](../NOTICE)）。

---

## 三、开发与发布时间线

- **2026-11-27**：完成前期设计与调研（围绕 AstrBot、MineAstr、`astrbot_plugin_minecraft_adapter` 等方案选型）。
- **2026-11-28**：建立 `angel-avatar` 模组仓库。
- **2026-11-30**：建立配套 AstrBot 插件仓库 `angel-avatar-plugin`。
- **2026-12-05**：发布首个公开测试版 `v1.0.0-beta`。
- **2026-12-06**：发布 `v1.1.0-beta`。
- **2026-12-07**：发布 `v1.1.1-beta` 并上架 CurseForge。
- **2026-12-08**：开发 `v1.1.2-beta`（混合增量 A\* 寻路升级、任务结束统一事件接口、文档与相关项目说明完善）。
- **外部对照**：Numen 于 2026-05-14 建仓，2026-06 起公开。
