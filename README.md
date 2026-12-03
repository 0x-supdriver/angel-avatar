# AngelAvatar（天使化身）

面向 **Minecraft 26.1.2（NeoForge）** 的纯服务端 AI 假人化身模组：将外部 AI 伙伴（推荐配合 [AstrBot](https://github.com/AstrBotDevs/AstrBot) 与 [angel-avatar-plugin](https://github.com/0x-supdriver/angel-avatar-plugin)）以高拟真、低 Token 的假玩家实体形式接入游戏世界。

## 核心特性

- **高拟真假人 & 三级皮肤降级**：完整模拟饥饿、自然回血、护甲、药水、氧气与掉落物拾取；支持 Fox Model Loader（YSM 3D 模型）→ `2d_skin_id` → 内置默认皮肤自动降级；`player_id`（1–16 位 `[A-Za-z0-9_]`）与中文 `display_name` 彻底分离。
- **33 项内置能力 + 本地自主算法**：覆盖移动、视线、交互、背包、战斗（自适应放风筝与跳劈）、挖放方块、自动钓鱼、坐船划行，以及**主线程体素快照 + 后台异步 3D A\* 寻路**（支持绕墙、边缘自动潜行、低价值方块搭桥/垫脚）与**低血量受击零延迟本地保命反射**（堵洞 / 垫高 / 挖三填一）。
- **低 Token 可配置数据采集**：通过 `telemetry.yml` 自由组合定时、变更与主动查询（`query` / `query_result`），内置限速、防抖、去重与空闲退避降级。
- **按需软兼容**：自动适配 `tpa_anywhere`、`warputils` 传送指令及 `curios` 死亡保留饰品，未安装时零依赖、零开销。

## 快速开始

1. 安装前置模组 **Fox Model Loader: Revival**（`>= 2.0`）。
2. 将 [template/common/](file:///home/supdriver/bluefish/mods/template/common/)（或联调用 [template/debug/](file:///home/supdriver/bluefish/mods/template/debug/)）中的配置文件复制到服务端的 `config/angelavatar/`：
   - `common.yml`：血量上限、PVP、无敌、死亡保留物品栏、无人自动下线分钟数、默认 WS Token
   - `models.yml`：假人实例清单与 WS 地址
   - `telemetry.yml`：数据采集与限速退避策略（缺失自动生成）
   - `behavior.yml`：本地自主 AI 策略（均衡/保守/激进/建筑服防破坏，缺失自动生成）
3. 常用管理员指令（OP2）：
   - `/angela <player_id> model`：应用 YSM 模型
   - `/angela <player_id> online | offline`：手动上线/下线（自动保存原地坐标）
   - `/angela <player_id> bridge status | reconnect`：查看/重连 WS 桥接
   - `/angela <player_id> <action> <act> [args...]`：直接执行/控制假人能力
   - `/angela config list | set <key> <value> | reload`：运行时查看、修改或热重载配置

## 开发与测试

```bash
# 离线运行全部单元测试与 JAR 打包（需 JDK 25，downloadAssets 需 JDK 21）
./gradlew verifyFramework verifyBridge jar --offline

# 运行无 GUI 服务端全量分组自动化测试（A–F 组）
python3 scripts/test_server_v02.py --groups all
```

更多文档见 [docs/版本手册.md](file:///home/supdriver/bluefish/mods/docs/版本手册.md)、[docs/服务端自动化测试指南.md](file:///home/supdriver/bluefish/mods/docs/服务端自动化测试指南.md) 与 [docs/MOD_DESCRIPTION.md](file:///home/supdriver/bluefish/mods/docs/MOD_DESCRIPTION.md)。

## 许可

本项目采用 [MIT License](file:///home/supdriver/bluefish/mods/LICENSE) 开源。
