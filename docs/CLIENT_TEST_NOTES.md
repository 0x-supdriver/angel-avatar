# 客户端联调记录与待办备忘（CLIENT_TEST_NOTES）

> 约定：客户端测试期间**先记录问题、不打断测试节奏边测边改**，等每一阶段集中测完后统一排查与修复。

---

## 1. 架构定位修正 & 文档同步待办

- **定位变更：服务端 + 客户端双端模组（Dual-Side Mod）**
  - 原因：纯服务端实现约束过大（例如原版客户端无法同步玩家头顶中文名牌、内置占位 2D 皮肤 `skin_unknown_fish.png` 需客户端 `SkinManagerMixin`、Fox Model Loader 本身也需双端安装等）。
  - 后续定位统一调整为：**服务端主导逻辑与 AI 桥接 + 客户端轻量化渲染/交互增强（双端安装推荐）**。
- **需要同步更新“纯服务端”表述的文档与元数据清单**：
  - [ ] `README.md`（正文“纯服务端”改为“双端模组 / 服务端主导 + 客户端轻量增强”，并确认指令示例全部为 `/angela set <player_id> ...`）
  - [ ] `docs/MOD_DESCRIPTION.md`（中英文 Modrinth / CurseForge 介绍页同步改为双端模组说明，标注客户端可选/推荐安装以启用中文头顶名牌与内置 2D 皮肤）
  - [ ] `docs/AI_INTEGRATION_GUIDE.md`（开篇定位说明同步更新）
  - [ ] `docs/mc天使化身计划书.md`（架构定位与指令格式同步）
  - [ ] `docs/客户端测试清单.md`（指令全部同步为 `/angela set <player_id> apply_model` 等最新格式）
  - [ ] `src/main/templates/META-INF/neoforge.mods.toml`（核对模组简介与 `side` 声明）
  - [ ] 同步给 `angel-avatar-plugin/MOD_SYNC_NOTES.md`（如有影响插件侧 README 的定位描述）

---

## 2. v0.1 alpha 实测记录与待办

### 已确认现象 / 待优化项
- [ ] **Fox 默认模型覆盖 2D 皮肤降级**：`foxmodelloader-server.toml` 默认配了 `DefaultModelId = "default"`，导致未配置或缺失 `ysm_model_name` 的假人（如 `angel_avatar_002`）进服后也会被 Fox 自动套上内置 `default`（`xiduo`）模型，而非回退显示 2D 皮肤。后续考虑在模组内针对“无 YSM 模型 / 模型加载失败”的假人自动调用 Fox 禁用模型接口以真正呈现 2D 皮肤降级。
- [ ] **客户端方案 B 中文名牌（`PlayerNametagMixin`）**：待 Windows 客户端拉取最新代码后实测验证头顶中文名牌显示效果。
- [ ] **自定义 `.ysm` 模型（大肥鱼）切换与失败降级**：待测 `/angela set angel_avatar_001 apply_model <模型名>` 与 `/angela set angel_avatar_002 apply_model`（`missing_model_xyz`）。
- [ ] **物理击退与实体级复活（新 `entityId`）**：待实测击杀复活后能否无限正常受击与击退。
- [ ] **`F3+T` 重载与断开重进一致性**：待实测。

### 现场新发现问题（测试中随时追加）
- [ ] **假人死亡复活会广播 `joined the game`**：当前 `respawnAfterDeath` 调用了 `PlayerList.placeNewPlayer(...)` 导致每次复活都会在公屏刷一条假人加入游戏提示（后续应改为静默重生或走不广播加入消息的重生流程）。
- [ ] **缺少服务端可用 YSM 模型 ID 列表查询指令**：Fox 自身无模型列表查询且 `/ysm model set` 无模型名 Tab 补全；后续新增带翻页的查询指令（如 `/angela models [page]`）并为 `/angela set <player_id> apply_model [model_name]` 加上模型 ID 的 Tab 自动补全。
- [ ] **普通 `attack` 攻击前不转向目标**：当前 `AttackHandler` 仅在 `jump_crit` 跳劈分支调了朝向，普通攻击直接原地挥手打人，看着非常假；后续统一改为先平滑转向目标再挥手攻击。

---

## 3. v0.2 ~ v0.4 实测记录与待办（延后至 v0.1 验完后开始）

- （暂无）
