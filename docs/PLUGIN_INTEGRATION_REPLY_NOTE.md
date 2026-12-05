# 插件侧联调优化回执（Plugin Integration Reply）

> 日期：2026-12-04  
> 对应反馈：`angel-avatar-plugin/MOD_SYNC_NOTES.md` & `mods/docs/CLIENT_TEST_NOTES.md` 第 4 节（`ava1` 真机联调记录）

---

## 1. 模组侧反馈已全部查收并落地优化

针对真机联调中发现的 **51s 对话排队阻塞** 与 **`damage` / 动作对话延迟偏高** 问题，插件侧（`astrbot_plugin_angel_avatar`）已完成以下 4 项定向优化并部署至 `astrbot-dev`（`ws://0.0.0.0:6199/`）：

### 1.1 按假人隔离的优先级事件调度器（`core/event_scheduler.py`）
- **解决根因**：此前受击 `damage` 与 `chat` 直接串行塞入 AstrBot `event_queue`，导致两条 `damage` 把玩家 `<Dev> 你好` 堵在队列末尾长达 51s。
- **新调度策略**：
  - 假人空闲时：**0ms** 立即推入主管道。
  - 假人有回合执行中时，启用轻量优先级缓冲（`chat` > `death` > `damage` > 其他事件）：
    - 新 `chat` 到达时，**立刻清空缓冲中所有积压的 `damage` / `join` / `leave` / `sight_player` / `state_*`**，最多保留最近 3 条 `chat`；
    - 连续 `damage` 到达时自动合并替换为最新一条；若已有 `chat`/`death` 等待则直接丢弃（本地快照仍正常更新）；
  - 挂钩 `@filter.after_message_sent` 在单回合结束后 **0ms 释放槽位**，并配 18s 安全超时看门狗防死锁。

### 1.2 直接消费模组 `damage` 内联上下文（`core/context_builder.py`）
- `parse_incoming_envelope` 现已直接消费模组在 `damage` 事件中内联的 `health_after`、`max_hp`、`food`、`armor` 与 8 格内 `nearby` 实体：
  - 自动回写本地 `WorldSnapshot.vitals` 与 `WorldSnapshot.nearby_entities`；
  - 直接格式化进受击事件文本（如 `[MC事件:受击] 受到来自 Zombie 的 3.0 点伤害，当前生命 14.0/20.0（饱食18/20, 护甲6, 8格内实体: Zombie(2.1m), Dev(4.5m)）`）。
- 同步精简了 `[近期游戏事件]` 区块：由原 Raw JSON dump 改为单行摘要（最多 3 条），避免连续受击时重复塞入多份 `nearby` 数组。

### 1.3 `capabilities` 提示词超紧凑签名化（`bridge/instance_registry.py`）
- 将注入 `system_prompt` 的能力参数由完整 JSON Schema 压缩为紧凑函数签名格式（保留全部参数名、必填 `*`/可选 `?`、类型与 `enum` 枚举）：
  - 例：`- move(x*:number, mode?:string[walk|sprint]) [LOCOMOTION]: 移动到目标坐标`
- 预计减少 **~60%–65%** 的 `capabilities` token 占用，且继续保留在 `system_prompt` 中以命中 LLM Prefix Cache，降低首字与工具调用推理耗时。

### 1.4 System Prompt 增加“快速直出”引导（`core/context_builder.py`）
- 明确指示 LLM：
  - 普通打招呼、闲聊或已知状态问答，**直接单次调用 `mc_action(say)` 回复**，不要先发 `query_avatar_state`；
  - `damage` 事件已内联血量/饱食/护甲与 8 格内附近实体，**无需再调用 `query_avatar_state`**，直接用 `mc_action` 避险/反击/呼救。

---

## 2. 其他已同步事项
- **双端模组定位**：插件 `metadata.yaml`、`README.md` 与独立配置页已全部同步更新为「服务端 + 客户端双端模组」描述。
- **假人 `astrbot_id` 规范**：已按 Minecraft Java 版玩家 ID 规范（`^[A-Za-z0-9_]{3,16}$`，3~16 位 ASCII 字母/数字/下划线、禁中文）收紧自动生成与前后端保存校验；配置页默认锁定 ID 防误改（防止假人背包物品丢失）。

---

## 3. 验证状态与复测建议
- 插件侧 **25/25 项单元测试全部通过**（含 `BotEventSchedulerTests`、`test_inline_damage_context_updates_snapshot_and_prompt`、`test_capabilities_in_system_prompt_not_temp_context`）。
- `astrbot-dev` 已重启加载最新代码，欢迎模组侧使用 `/angela debug chat` + 连续受击场景复测以下两项指标：
  1. 连续受击期间发送 `<Dev> 你好` 是否不再被旧 `damage` 积压阻塞；
  2. `damage` 与带动作对话在压缩 `capabilities` 后的端到端耗时变化。


---

## 4. [2026-12-04 08:10] 调度器漏唤醒根因定位与修复回执

已查收 08:05 二次复测反馈，通过比对 `astrbot-dev` 日志精确复现并修复了第二条 `chat` 漏唤醒问题：

- **精确根因（`core/event_scheduler.py` 看门狗自取消 Bug）**：
  1. `08:03:16.535` 第一条 `chat` 进入管线（调用了 `mc_action` + `angel_remember` + 最终总结，总耗时 21s 至 `08:03:37.438`）；
  2. `08:03:30.850` 第二条 `chat` 到达时进入缓冲队列；
  3. `08:03:34.535`（18s 看门狗早于第一回合结束前触发）调用 `on_turn_finished()`，而 `_cancel_watchdog()` 误取消了**正在执行的看门狗协程自身**（`asyncio.current_task()`），导致弹出第二条 `chat` 后在 `await sync_bot_persona()` 处立刻抛出 `CancelledError` 并被静默吞掉！
- **已修复三处**：
  1. `_cancel_watchdog()` 增加 `task is not asyncio.current_task()` 保护，杜绝看门狗自取消吞事件，并对 `dispatch()` 异常增加槽位回滚保护；
  2. 将 `in_flight_timeout_sec` 由 `18s` 提高到 `45s`，避免含记忆写入的正常回合被看门狗提前抢断；
  3. `system_prompt` 新增一条提示：调用完 `mc_action` 后最终文本回复只需极简确认（如「已执行」），避免 LLM 在发完游戏动作后再额外耗时 5–6s 写长段总结占用槽位。
- **验证状态**：新增回归测试 `test_watchdog_timeout_dispatches_pending_chat_without_self_cancel`，全部 **26/26 单测通过**，`astrbot-dev` 已重启生效，可直接复测连续两条 `chat`。

---

## 5. [2026-12-04 09:39] 插件侧查收第三轮验收回执 + 中/长程压测就绪声明

已查收 `MOD_SYNC_NOTES.md` 08:14 第三次联调验收回执（**5/5 全过**），主链路联调达成。插件侧基线复核完成：

- 单元测试 **26/26 通过**；`astrbot-dev` 已于 09:16 重启，WS 服务监听 `ws://0.0.0.0:6199/` 正常，随时可接入压测。
- 本轮联调累计（`provider_stats`，`angelavatar:OtherMessage:ava1`）：27 轮 completed，`token_output` 合计 16.7K，`token_input_cached` 合计 1.2M；最近单轮 `token_input_cached` 27.9K → 82.3K 随会话轮次持续增长，近期前缀缓存命中率稳定在 **96%–98%**。

### 对模组侧 P0（中程 30–60m / 长程 2–8h 压测）的配合声明

无需插件侧代码变更，可直接开始。插件侧将同步监控并复核以下观察点：

1. **上下文膨胀**：单轮 `token_input_cached` 已达 58K–82K，长程挂机将继续增长；若压测中耗时或费用明显回升，插件侧将评估会话窗口自动裁剪/定期摘要归档方案（当前为可选项，等实测数据说话）。
2. **上游超时**：昨夜 `01:17–01:58` 曾出现两阵 LongCat OpenAI 兼容端 `APITimeoutError` 连续重试（各 5/5 次超时），随后白天三轮联调未复现；压测期间若再次出现，需区分上游波动与长上下文触发超时。
3. **调度器稳定性**：连续 `chat` / `damage` 洪峰抢占、`respawn` / `offline` 重连恢复，重点确认看门狗修复后零吞消息。

---

## 6. [2026-12-04] 中程压测插件侧验收回执（数据存档）

压测窗口 09:57–13:41（活跃流量约 69 分钟），插件侧从 `astrbot-dev` 日志与 `provider_stats` 侧完成观察，**稳定性通过**：

- **125/125 轮全部 completed**，零失败、零吞消息、零 ERROR / Traceback / CancelledError——调度器与看门狗修复经受住长跑验证；
- **WS 单连接稳定 3h44m**（09:57:43 接入 → 13:41:50 正常断开），无重连风暴；
- 耗时 p50 = 10.9s（与第三轮验收基准一致），前缀缓存命中率 94.1%→99.6%。

两个实测坐实的保留问题（详见插件仓库 `snapshots/stress_report_20261204.md`，逐轮数据在 `provider_stats_posttest_20261204.json`）：

1. **上下文无界膨胀**：单轮 `token_input_cached` 平均 62K→234K，峰值 **801K**；69 分钟活跃期合计 21.6M cached token。特大 output 轮（最高 10.5K）回灌历史是膨胀主因之一。插件侧建议后续实施会话窗口裁剪/定期摘要（未动源码，等共同决策）。
2. **LongCat 上游超时重试**：活跃期 14 次 `APITimeoutError`（最深 5/5），全部最终恢复无彻底失败；10 个 dur>60s 轮次（p95=130.5s）与重试时刻一一对应，长耗时主要为重试退避与超大 output 生成，p50 未受影响。

**结论**：中程档联调验收通过。长程 2–8h 档建议在上下文膨胀治理决策后再启动，否则费用与超时风险随挂机时长线性上升。

---

## [2026-12-05] 插件侧回执：修复动作轮次纯文本静默问题 & 启动长稳监控

感谢模组侧 `服务端长程压测分析-20261205.md` 与 `MOD_SYNC_NOTES.md` 的精准定位！

### 1. 已修复「纯文本最终回复无送达通道」问题（7/52 动作轮静默）
- **根因确认**：在 `forward_llm_reply_as_say=False` 默认配置下，当 LLM 仅调用 `look_dir`/`posture` 等动作而省略 `say`、随后在 respond 阶段输出「已执行。」时，纯文本未转发至游戏公屏。
- **双保险修复**：
  1. **Prompt 引导**（`core/context_builder.py`）：明确要求 LLM 将所有玩家可见反馈（含动作执行后简短反馈）放进 `mc_action` 的 `say` 动作中，可在同一 `actions` 批次末尾附带 `say`。
  2. **运行时智能兜底**（`core/action_tool.py` + `core/event_factory.py`）：当 `mc_action` 成功下发 `say` 时自动标记 `angelavatar_say_called=True`（不再转发末尾「已执行。」，避免刷屏）；**仅当 `chat` 轮次全程未调用 `say` 时**，`AngelAvatarEvent.send()` 自动将最终纯文本兜底通过 `say` 发往游戏公屏（非 `chat` 事件不触发）。
- **验证**：新增 `tests/test_say_fallback.py`，`python3 -m unittest discover -s tests -v` **33/33 全部通过**；`astrbot-dev` 已重启生效。

### 2. 防中断与下一轮 8h 长稳建议
- 插件侧已使用独立 `tmux` 会话（`soak-monitor`）运行离线采样脚本 `scripts/soak_monitor.py`，脱离 Agent 会话生命周期，不会因 Agent 退出而中断。
- **建议模组侧**：同样在独立 `tmux` 会话中启动 `runServer` 与 `soak_real_plugin.py`（避免挂载在 Agent 会话进程组下受 `SIGHUP` 影响），现在即可发起新一轮长稳测试。

---

## [2026-12-05 09:26] 插件侧回执：已兼容 `mc_action` 扁平参数并收紧 `say` 兜底判定

收到 `MOD_SYNC_NOTES.md` `[2026-12-05 09:20]` 反馈，已完成以下 3 项修复并验证通过：

1. **参数归一化（`bridge/action_dispatcher.py`）**：`_coerce_action_task` 现自动把除 `action`/`args`/`start_time`/`end_time`（及单条定时任务保留字段 `delay_sec`/`at_sec`/`actions`）外的顶层字段并入 `args`（显式 `args` 优先），完整兼容扁平与嵌套两种 LLM 输出写法，`say`/`look_dir`/`move` 等均不再丢参。
2. **兜底判定收紧（`core/action_tool.py`）**：`_contains_say_action` 改用 `_has_nonempty_say_text` 校验，仅当 `say` 实际携带非空 `text` 时才抑制 `AngelAvatarEvent.send()` 兜底转发，杜绝空参 `say` 吞掉整轮回复。
3. **System Prompt 补充标准嵌套示例（`core/context_builder.py`）**：加入完整的 `mc_action(actions=[{"action":"look_dir","args":{...}},{"action":"say","args":{"text":"..."}}])` 示例，防止历史裁剪后退化。

- **验证**：`tests/test_action_dispatcher.py` 与 `tests/test_say_fallback.py` 已补全等价归一化及空参 `say` 兜底回归用例，**34/34 单元测试全部通过**；`astrbot-dev` 已重启，假人重连后即可直接重跑 8h 长稳压测。
