# 客户端联调记录与待办备忘（CLIENT_TEST_NOTES）

> 约定：客户端测试期间**先记录问题、不打断测试节奏边测边改**，等每一阶段集中测完后统一排查与修复。

---

## 1. 架构定位修正 & 文档同步待办

- **定位变更：服务端 + 客户端双端模组（Dual-Side Mod）**
  - 原因：纯服务端实现约束过大（例如原版客户端无法同步玩家头顶中文名牌、内置占位 2D 皮肤 `skin_unknown_fish.png` 需客户端 `SkinManagerMixin`、Fox Model Loader 本身也需双端安装等）。
  - 后续定位统一调整为：**服务端主导逻辑与 AI 桥接 + 客户端轻量化渲染/交互增强（双端安装推荐）**。
- **需要同步更新“纯服务端”表述的文档与元数据清单**：
  - [x] `README.md`（正文“纯服务端”改为“双端模组 / 服务端主导 + 客户端轻量增强”，并同步 `/angela models [page]` 与 `/angela set <player_id> ...`）
  - [x] `docs/MOD_DESCRIPTION.md`（中英文介绍页同步改为双端模组说明）
  - [x] `docs/AI_INTEGRATION_GUIDE.md`（开篇定位说明同步更新）
  - [x] `docs/mc天使化身计划书.md`（架构定位与指令格式同步）
  - [x] `docs/客户端测试清单.md`（指令同步为 `/angela models` 与 `/angela set <player_id> apply_model`）
  - [x] `src/main/templates/META-INF/neoforge.mods.toml`（已核对全部依赖为 `side="BOTH"`）
  - [ ] 同步给 `angel-avatar-plugin/MOD_SYNC_NOTES.md`（后续顺手附注）

---

## 2. v0.1 alpha 实测记录与待办

### 已修复并待复测项
- [x] **Fox 默认模型覆盖 2D 皮肤降级**：已在 `FakeAvatarSpawner.applyFoxDefaultFallback` 中对无/缺失 YSM 模型的假人自动 `ModelInfoCapability.setDisabled(true)`，使底层 2D 皮肤 / 内置问号人皮肤真正生效。
- [x] **假人死亡复活会广播 `joined the game`**：已通过 `PlayerListJoinSilenceMixin` 在死亡实体重建复活期间静默拦截 `joined the game` 系统广播。
- [x] **缺少服务端可用 YSM 模型 ID 列表查询指令**：已新增 `/angela models [page]`（每页 10 条分页查询）并为 `/angela set <player_id> apply_model [model_name]` 加上 Fox 模型库 Tab 自动补全。
- [x] **普通 `attack` 攻击前不转向目标**：已统一升级 `AttackHandler`，普通攻击与跳劈攻击均先平滑转向目标再挥手攻击。
- [x] **客户端方案 B 中文名牌（`PlayerNametagMixin`）**：已复测通过。
- [x] **自定义 `.ysm` 模型（大肥鱼）切换、`/angela models` 分页与静默复活**：已复测通过。
- [ ] **内置兜底 2D 皮肤显示为 Alex 而非 `skin_unknown_fish.png`**（小问题，先挂起后面一起修）：二号机关闭 Fox 默认模型后已正常回退 2D 皮肤，但客户端显示的是默认 Alex 而非内置问号人贴图（排查方向：核对 `ClientFakeSkin.isFake(uuid)` 是否依赖客户端本地 `models.yml` 未同步，或 `SkinManagerMixin` 的 `ResourceTexture` 路径/后缀与 MC 26.1.2 纹理解析规则）。

---

## 3. v0.2 ~ v0.4 实测记录与待办

### 第 1 组（视线、社交、姿态、移动）
- [x] `look_dir` / `look_at` 平滑转头、`say`、`shift_dance`、`posture`、`sneak_move` 整体表现正常（注：第 1 项卡地里是测试脚本 `tp ^ ^ ^4` 按低头视线传进地下所致，非模组 bug）。
- [ ] **`follow` / `move` 移动时不转身转头（像平移）**：当前 `GameInteractionHelper.stepTowards` 仅改了 `yBodyRot`，未同步平滑转动 `yRot` / `yHeadRot`，导致客户端看到假人面向不动、横着滑动；后续改为：当 `HEAD` 通道无独立 `look_at` 任务占领时，移动自动平滑转向前进方向（`smoothLookTowards`）。
