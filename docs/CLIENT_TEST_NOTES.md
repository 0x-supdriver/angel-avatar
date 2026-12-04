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
- [x] **内置兜底 2D 皮肤显示为 Alex 而非 `skin_unknown_fish.png`**：已修复 `SkinManagerMixin` 重复 `textures/` 前缀（`ResourceTexture` 会自动补 `textures/` 与 `.png`），并在服务端 `FakeAvatarSpawner` 给假人 `GameProfile` 写入 `angelavatar_fake=1` 标记（无需客户端复制 `models.yml`）。

---

## 3. v0.2 ~ v0.4 实测记录与待办

### 第 1 组（视线、社交、姿态、移动）
- [x] `look_dir` / `look_at` 平滑转头、`say`、`shift_dance`、`posture`、`sneak_move` 整体表现正常（注：第 1 项卡地里是测试脚本 `tp ^ ^ ^4` 按低头视线传进地下所致，非模组 bug）。
- [x] **`follow` / `move` 移动时不转身转头（像平移）**：已在 `GameInteractionHelper.stepTowards` 中实现无独立 `HEAD` 任务时平滑转向移动方向（`smoothLookTowards`）。

### 第 2 组（穿甲、垫高、挖三填一、放方块）& 模型切换复测
- [x] **`pillar_up` 只起跳和低头，没有放下任何一个方块**：已改为等待脚底完全离开碰撞箱 `>= +1.02D` 后再右键放置，实机验证 `y: 81.00 -> 84.00` 通过。
- [x] **`bury_shelter`（挖三填一）算法过于草率**：已重写状态机，逐格等待真实落坑并保持竖井居中、坑底落地后再抬头右键封顶，实机验证 `y: 81.00 -> 78.00` 且封顶成功。
- [x] **切换 YSM 模型第 1 次有效、后续再切不生效**：已在 `AngelAvatarCommands.applyModel` 中重置 `setMandatory(false)` 并在切换后主动调用 `ServerModelManager.syncModelToPlayer`。
- [x] **悬空 `place` 单跳支架分支**：实机验证搭临时支架 → 放目标方块 → 逐帧挖除临时支架还原全部通过。
- [x] **自动化测试脚本 `scripts/test_server_v02.py` 覆盖补强**：已新增 G 组端到端回归断言（`pillar_up` / `bury_shelter` / 悬空 `place` 支架 / 模糊上船 / `kite` 命中与防坠落）。

### 第 3 组（战斗风筝跳劈、坐船钓鱼、上下线持久化）
- [x] **`kite` 跳劈手不够长 + 后退掉平台**：已收敛拉扯距离至 `2.1–2.85` 格（原版剑距内）、跳劈滞空期不倒退、后退前探 `0.85` 格遇悬崖立刻刹停并侧移。
- [x] **`interact_entity` / `attack` / `kite` 实体模糊匹配**：已升级 `matchesEntityTarget`，兼容名称包含匹配与实体类型 ID（`boat` / `oak_boat` / `zombie`），实机验证 `target=boat` 成功交互 `Oak Boat`。
- [x] **`offline` → `online` 原地坐标持久化**：已实测通过，且重新上线时正常刷新了新配置的皮肤。

### 复测收尾小项 & 后续增强规划
- [x] **内置 2D 皮肤第二层（问号脸/帽子/外套）**：`modelCustomisation = 0x7F` 已实测通过，问号脸与外层显示正常。
- [x] **`apply_model` 连续热切换模型同步增强**：已补齐 NeoForge Data Attachment 同步 `fake.syncData(NeoForgeCapabilityTypes.MODEL_INFO.get())` + `NetworkHandler.sendToAll(pkt)` 双重广播（待客户端复测确认）。
- [x] **`place` 简化 & `pillar_up` 起步居中**：已完成并编译通过。
- [x] **LLM 长文本 / 多段空行自动切块分条发言（`say`）**：已在 `SocialCapabilities.splitChatChunks` 实现按换行/句末标点自动切块，并由 `SayHandler` 按模拟打字节奏（16–45 tick/条）分条发送。
- [ ] **[正式版后规划]** 新增连续搭桥/延伸方块原语（指定方向与长度连续放置方块）。

---

## 4. v0.3 真实 AstrBot 插件联调记录（`ava1` @ `ws://127.0.0.1:6199`）

### 已验证通过项
- [x] WS 建连、`auth` 鉴权、`capabilities`/`runtime` 动态上报、`plugin_policy` 冲突协商警告均一次通过。
- [x] `query` / `query_result`（实机触发 `surroundings` 与 `inventory`）与 `say` 长文本自动切块分条发言工作正常。
- [x] **无客户端 `chat` 模拟指令**：已新增 `/angela debug chat <sender> <msg>`，支持脱离客户端直接通过 RCON 进行真实 AI 对话与指挥联调。
- [x] **遥测空闲退避修复**：`TelemetryScheduler` 已忽略 `tick`/`day_time` 时钟字段，空闲 12s 上报量由 16+ 条降至 4 条，大幅减轻 WS 与插件事件循环压力。
- [x] **`damage` 内联上下文优化**：`damage` 事件已内联 `max_hp`、`food`、`armor` 与 8 格内 `nearby` 实体，实机 `damage` 触发 `query` 次数已降为 0，延迟由 **27.98s → 15.06s（-46%）**。
- [x] **低血量 `SurvivalReflex` + AstrBot 联动**：低血量受僵尸攻击时 **0.0s** 零延迟触发本地 `pillar_up` 垫高 3 格保命。

### 第二次联调复测结果（2026-12-04 08:03–08:05，插件已部署 `event_scheduler` 与紧凑 `capabilities`）
- [x] **`damage` 延迟继续下降**：单次受击响应由 **15.06s → 11.31s**（`queries=[]`，AI 直接读出了模组内联的 `nearby` 实体与 `health_after`）。
- [x] **背包主动查询 `query(inventory)`**：总耗时 **9.39s**（其中 `3.77s` 发出 `query`，模组毫秒级返回，AI 准确报出全部格子与护甲）。
- [ ] **发现插件侧 `event_scheduler` 残留积压/漏唤醒问题**：
  - 时间线：`08:03:25` `[1]` 刚回完 → `08:03:30` 发 `[2]`（`跳一下或者做个蹲起舞`）未触发任何回复或动作（`runtime` 退避至 16s 证实未执行）→ `08:03:59` 发 `damage` 反而于 `08:04:11` 抢先响应 → 直到 `08:04:18` 再次发 `chat` 才把 `08:03:30` 那条旧 `chat` 一并冲出来在 `08:04:34` 执行。
  - 怀疑根因：插件侧 `mc_action(say)` 走 WS 主动推消息，未必每次都触发 AstrBot 原生 `@filter.after_message_sent` 释放调度槽位，或新 `chat` 到达时未检查/排空前序已挂起事件。已将精确时间线同步给 `angel-avatar-plugin/MOD_SYNC_NOTES.md`。
