# !!!!AI Coding警告!!!!

## 本项目是多个LLM Coding生成的超级杂种(Super Hybird)
1. 立项： 本项目由本人严格审稿+LongCat2.5生成初版代码立项，在最一切的开始，我其实原本打算做个真·个人玩具项目
2. 高速迭代： 得益于gemini neon模型的强大说人话能力和报喜和特大报喜，本人已昏头并降低审核强度高速迭代开发了大量内容
3. DS接力： gemini额度蹬完了的时候会用deepseekv4.1 flash接力，但是因质量较差，本人每次开发都要严格审核和激情对线
4. 开发放缓+项目重构： 目前(12026.12.11)正在缓慢地重新设计项目架构、组装管线等以此保持项目的可维护性，以及调整bot获取信息的即时性

## 赤石警告！！！！！
本人正在努力地让LLM拉屎和屎上雕花，在我觉得这坨项目被我改的脱离屎上雕花的境界的时候才会把这段删了，以及模组才会脱离beta进入正式版

不过好消息是这个模组已经能玩了，你如果不在意实测下来假人比较呆的话，祝你玩的开心

# AngelAvatar（天使化身）

面向 **Minecraft 26.1.2（NeoForge）** 的双端（服务端主导 + 客户端轻量化渲染增强）AI 假人化身模组：将外部 AI 伙伴（推荐配合 [AstrBot](https://github.com/AstrBotDevs/AstrBot) 与 [angel-avatar-plugin](https://github.com/0x-supdriver/angel-avatar-plugin)）以高拟真、低 Token 的假玩家实体形式接入游戏世界。

## 核心特性

- **高拟真假人 & 可选 3D 模型与皮肤降级**：完整模拟饥饿、自然回血、护甲、药水、氧气与掉落物拾取；**零强制模型前置**，支持可选安装 **Yes Steve Model (YSM)**（主推）或 **Fox Model Loader: Revival**（向后兼容）渲染 3D 模型，未安装时自动降级为 `2d_skin_id` → 内置默认皮肤；`player_id`（1–16 位 `[A-Za-z0-9_]`）与中文 `display_name` 彻底分离。
- **丰富的内置能力 + 本地自主算法**：覆盖移动、视线、交互、背包、战斗（自适应放风筝与跳劈）、挖放方块、动态合成、自动钓鱼、坐船划行，以及**主线程体素快照 + 后台异步 3D 寻路**（支持绕墙、局部动态修路、边缘自动潜行、低价值方块搭桥/垫脚）与**低血量受击零延迟本地保命反射**（堵洞 / 垫高 / 挖三填一）。
- **低 Token 可配置数据采集**：通过 `telemetry.yml` 配置定时和变化上报，插件从缓存读取状态，通过 `events.yml` 独立控制事件开关、限频和去重。
- **按需软兼容**：自动适配 `tpa_anywhere`、`warputils` 传送指令及 `curios` 死亡保留饰品，未安装时零依赖、零开销。

## 相关项目与实现说明

本项目为独立实现，仓库不包含 [Numen](https://github.com/Dwinovo/minecraft-numen) 的代码或依赖。两者方向相近，但分工相反：Numen 把智能体放在模组内，AngelAvatar 把大脑放在外部（AstrBot），模组只负责身体、能力 RPC 与遥测。架构代码层对比与开发时间线详见 [相关项目对比与开发时间线](./docs/RELATED_PROJECTS.md)。

- **Numen / 言出法随**：模组内 Agent + Lua 沙箱；本项目为外置大脑 + 内置 Java 能力原语，无代码依赖。
- **MineAstr**：AstrBot + Mineflayer 子进程；本项目改用服务端假玩家。
- **Mindcraft / Voyager**：LLM 在 Minecraft 中行动的先驱。
- **Carpet**：假人连接层参考其 `EntityPlayerMPFake`（MIT，见 [`NOTICE`](./NOTICE)）。

## 快速开始

1. **（可选）** 如需 3D 模型渲染，安装 **Yes Steve Model (YSM)**（推荐，MC 26.1.2 NeoForge）或 **Fox Model Loader: Revival**；不安装也能直接以 2D 皮肤启动运行。
2. 将 [template/common/](./template/common/)（或联调用 [template/debug/](./template/debug/)）中的配置文件复制到服务端的 `config/angelavatar/`：
   - `common.yml`：血量上限、PVP、无敌、死亡保留物品栏、无人自动下线分钟数
   - `models.yml`：假人实例清单与 WS 地址
   - `telemetry.yml`：状态采集策略（缺失自动生成）
   - `events.yml`：事件策略，修改后执行 `/angela config reload`
   - `behavior.yml`：本地自主 AI 策略（均衡/保守/激进/建筑服防破坏，缺失自动生成）
3. 常用管理员指令（OP2，全参数支持 Tab 自动补全，完整用法见 [命令手册](./docs/命令手册.md)）：
   - `/angela models [page]`：分页查看当前生效模型加载器（YSM / Fox）服务端可用的 3D 模型 ID
   - `/angela set <player_id> apply_model [model_name]`：应用配置中（或临时指定）的 3D 模型
   - `/angela set <player_id> online | offline`：手动上线/下线（自动保存原地坐标）
   - `/angela set <player_id> bridge status | reconnect`：查看/重连 WS 桥接
   - `/angela set <player_id> <action> <act> [args...]`：直接执行/控制假人能力
   - `/angela config list | set <key> <value> | reload`：运行时查看、修改或热重载配置

## 1.2.0-beta 网络配置

同步更新 MC 客户端与服务端。首次启动自动创建 `config/angelavatar/network.yml`，默认监听 `127.0.0.1:6200`。在 `/angela ui` 的网络页管理监听、复制或轮换 Server Token。重新生成后需保存并更新所有接入本服的插件。

- Mod → Bot 使用假人自己的 Bot URL、Bot ID 和 Bot Token，支持 WS 和 WSS。
- Bot → Mod 在插件侧填写 `ws://127.0.0.1:6200/avatar/alice`，将 alice 换为对应的 player_id。Server Token 通过握手头传递。全服共用此凭据，持有者可选择任意在线 B2M 假人。跨主机连接请填写实际地址，公网使用保留路径和 Authorization 头的 WSS 反代。
- 两种模式都要求填写 Bot ID。Player ID 在本服唯一。监听开关只影响反向连接。详情见[网络层接口契约](docs/网络层接口契约.md)。

## 开发与测试

```bash
# 离线运行全部单元测试与 JAR 打包（需 JDK 25，downloadAssets 需 JDK 21）
./gradlew verifyFramework verifyBridge test jar --offline

# QA Lab v2 用例列表和离线单测
export PYTHONPATH="$PWD/scripts"
python3 -m qa_lab --server-dir run/qa-lab list
python3 -m unittest discover -s scripts/qa_lab/tests
```

[QA Lab v2 使用说明](scripts/qa_lab/README.md)涵盖原语、拟真、PvP、PvE 和寻路测试。请在隔离测试服使用[场地副本](world/AngelAvatar-QA-world.zip)。

更多文档见 [命令手册](./docs/命令手册.md)、[第三方 AI 接入指南](./docs/AI_INTEGRATION_GUIDE.md)、[版本手册](./docs/版本手册.md)、[服务端自动化测试指南](./docs/服务端自动化测试指南.md) 与 [模组介绍](./docs/MOD_DESCRIPTION.md)。

## 致谢

- 感谢 **Alan Becker（艾伦·贝克尔）** 及其创作的系列动画 **《火柴人 VS 我的世界》（*Animation vs. Minecraft*）**，为本模组中假人的动作表现与互动细节提供了重要灵感。
- 感谢 B 站 UP 主 **月影Yancie**，为“杀戮光环（`kill_aura`）”原地高速转圈连点整活能力提供了灵感。

## 许可

本项目采用 [MIT License](./LICENSE) 开源。
