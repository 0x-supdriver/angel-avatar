# 插件侧对模组 `bridge` 模块的问题反馈报告

> 写入日期：2026-12-02  
> 来源：插件侧（`astrbot_plugin_angel_avatar`）协议核对

以下为核对模组 `src/main/java/com/angelavatar/mods/bridge/` 源码时发现的 **2 处严重问题** 与 **1 处可清理项**，供模组侧排查修复（插件侧不直接修改模组代码）：

---

## 1. [高危] `GameEventForwarder.onServerTickPost` 每 tick 提前消费清空 `done_task_q`，导致完成态任务大概率丢失

- **位置**：`src/main/java/com/angelavatar/mods/bridge/GameEventForwarder.java`（约第 95–104 行）
- **现象**：
  在 `for (String target : TelemetryCollectors.PERIODIC_OR_CHANGE_TARGETS)` 循环中，代码在调用 `scheduler.evaluate(...)` **之前**，就传入 `consumeDone = "runtime".equals(target)` 调用了 `TelemetryCollectors.collect(fake, target, Map.of(), consumeDone)`。
  这会导致：
  1. 只要本 tick 因 `minReportIntervalTicks`（全局限速）、`debounceTicks`（防抖）或未到 `periodic` 周期导致 `scheduler.evaluate(...)` 返回 `null`，`done_task_q` 已经被清空，但数据并未发送给插件，**已完成/失败任务记录永久丢失**。
  2. 此外，`onChange` 场景下防抖期间，第一次 `collect(..., true)` 清空了 `done_task_q`，等到防抖结束真正发送的那一 tick 再次 `collect` 时，`done` 已经是空的。
- **建议修复**：
  评估阶段先传 `consumeDone = false` 采样（或缓存待发 `done`），仅在 `scheduler.evaluate(...) != null` 确认本次真的要 `sendStateReport` 时，再消费清空 `done_task_q`。

---

## 2. [高危] WS IO 线程直接访问 MC `Level` / `Entity` / `CapabilitySet`（跨线程安全风险）

- **位置**：
  - `BridgeManager.java` 第 61 行：`client.setQueryHandler(TelemetryCollectors::handleQuery);`
  - `AvatarBridgeClient.java` 第 321 行：`handleQueryPayload` 在 `WsListener.onText`（Java `HttpClient` 异步 IO 线程）直接调用 `queryHandler.handle(...)` -> `TelemetryCollectors.collect(...)`（内部访问 `fake.level().getEntities(...)`、`fake.level().getBiome(...)`、`fake.getInventory()`、`fake.getCapabilitySet()`）。
  - `AvatarBridgeClient.java` 第 350–355 行：`handleAuthResult` 同样在 WS IO 线程直接调用 `capabilitiesSupplier.get()` 与 `runtimeStateSupplier.get()`。
- **风险**：
  Minecraft 服务端 `Level`、`Entity` 列表与 `CapabilitySet` 均非线程安全，在非服务端主线程调用 `level.getEntities` / `level.getBiome` 可能触发 `ConcurrentModificationException`、区块加载死锁或崩服。
- **建议修复**：
  - `handleQuery` 通过 `server.submit(() -> TelemetryCollectors.handleQuery(...))` 切回 MC 主线程采集，拿到结果后再回发 `query_result`。
  - `handleAuthResult` 中的首次 `capabilities` / `runtime` 上报同样投递到 `server.execute(...)` 在主线程快照后发送。

---

## 3. [建议清理] 模组侧残留的旧版兼容代码

- **位置**：`AvatarBridgeClient.java` 第 375–380 行与第 401–403 行
- **说明**：
  插件侧已按最新协议统一发送 `{"tasks": [{"action": ..., "args": {...}, "start_time": ..., "end_time": ...}]}`，并清理了 `params` 别名与单条顶层 `action` 兼容。模组侧 `handleActionPayload` / `parseSingleTask` 中的 `params` 与顶层 `action` 兼容分支也可同步清理，保持两端契约一致。
