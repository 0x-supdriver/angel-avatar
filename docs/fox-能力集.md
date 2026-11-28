# Fox Model Loader: Revival 可调用能力集

版本基线：`2.0`（CurseMaven file 9074964，NeoForge 26.1.x，面向 Minecraft 26.1.2 / NeoForge 26.1.2.70+）。

Fox 没有官方的 addon API，也没有把任何入口标注为公开接口。下面所有条目都来自源码实测，是第三方模组**可以实际调用或利用**的入口，按稳定性分三档：

- **稳定契约**：字符串/类名约定或长期存在的 public API，可直接依赖
- **可用**：public 方法，但属于实现细节，升级可能改签名
- **内部**：能读到，但不要依赖

---

## 0. 能力总览

| 能力域 | 入口 | 能做什么 | 档位 |
|---|---|---|---|
| 实体识别 | `FakePlayerTargetRules` | 让 Fox 自动认领你的假人并渲染模型 | 稳定契约 |
| 模型数据读写 | `ModelInfoCapability` 等 attachment | 设置/切换模型、贴图、强制生效、禁用 | 可用 |
| 模型库查询 | `ServerModelManager` | 查模型是否存在、默认模型、纹理解析、重载 | 可用 |
| 网络通道 | `YSMChannel.register(...)` | 在 Fox 的通道上注册自己的自定义包 | 可用 |
| 消息发送 | `NetworkHandler` | 向玩家/全体/追踪者发 Fox 通道包 | 可用 |
| 渲染事件 | `SpecialPlayerRenderEvent` | 拦截/替换玩家模型渲染 | 可用 |
| 外观广播 | `FakePlayerAppearanceBroadcast` | 订阅假人外观变更（Cloud 挂钩点） | 可用 |
| 指令 | `/ysm ...`、`/ysmclient ...` | 全部现成的模型管理指令 | 稳定契约 |
| 客户端模型管理 | `ClientModelManager` | 查客户端已加载模型、同步状态 | 可用 |
| 平台桥 | `RenderLivingBridge` 等 | 渲染、缓冲、持久数据、资源 id 工具 | 内部偏可用 |
| 配置读取 | `ConfigPolicies` | 读取渲染/内存/隐私/网络策略快照 | 可用 |

---

## 1. 实体识别（零代码接入）

Fox 在渲染时按类型分派，分派逻辑硬编码在 `EntityRenderDispatcherMixin`：

| 目标类型 | 判定方式 |
|---|---|
| 玩家（含假人） | 任意 `Player`，走 `CustomPlayerRenderer` |
| 假人 | 类名/连接类名匹配 `FakePlayerTargetRules.looksLikeFakeProvider` |
| 女仆实体 | `TouhouMaidCompat.isMaidEntity(entity)` |
| 载具 | `VehicleCapability` |
| 抛射物 | `Projectile`，含 `FishingHook` 特例 |

假人的类名规则（转小写后包含即命中）：

```
fakeclientconnection / fake_client_connection / entityplayermpfake /
fakeplayer / fake_player / siliconedoll / rollinggate / carpetbot / botplayer
```

结论：自定义 NPC 只要做成 `ServerPlayer` 子类且类名含 `fakeplayer`（或 `botplayer`），就无需改 Fox 任何代码即可被渲染和同步。其他类型的自定义实体目前无法直接接入。

---

## 2. 模型数据（NeoForge Data Attachment）

注册入口：`com.micaftic.morpher.neoforge.NeoForgeCapabilityTypes`（命名空间 `foxmodelloader`）。

| 常量 | 注册名 | 类型 | 适用对象 |
|---|---|---|---|
| `MODEL_INFO` | `model_info` | `AttachmentType<ModelInfoCapability>` | 玩家/假人 |
| `AUTH_MODELS` | `auth_models` | `AuthModelsCapability` | 玩家/假人 |
| `STAR_MODELS` | `star_models` | `StarModelsCapability` | 玩家/假人 |
| `PROJECTILE_MODEL` | `projectile_model` | `ProjectileModelCapability` | 抛射物 |
| `VEHICLE_MODEL` | `vehicle_model` | `VehicleModelCapability` | 载具 |

### 2.1 ModelInfoCapability（最常用）

获取方式（返回 `Optional`，恒非空）：

```java
ModelInfoCapability cap = player.getData(NeoForgeCapabilityTypes.MODEL_INFO);
```

| 方法 | 作用 |
|---|---|
| `setModelAndTexture(String modelId, String textureId)` | 切换模型/贴图，相同值不触发 |
| `setSelectTexture(String)` | 只换贴图 |
| `setMandatory(boolean)` | 强制使用，忽略授权 |
| `setDisabled(boolean)` | 关闭模型显示（恢复原版） |
| `playAnimation(ServerPlayer, String animName)` | 播放一次性/指定动画 |
| `stopAnimation(ServerPlayer)` | 停止，恢复默认 |
| `markDirty()` / `clearDirty()` / `isDirty()` | 标记脏，由 Fox 在下一个 server tick 下发 |
| `createSyncMessage(ServerPlayer, boolean fullSync)` | 主动生成同步包 |
| `withMolangVars(Consumer<Object2FloatOpenHashMap<String>>)` | 注入 Molang 变量（模型/动画联动） |
| `getMolangVars()` | 读取当前变量表 |
| `copyFrom(ModelInfoCapability)` | 克隆（死亡/跨维度用） |
| `resetToDefault()` | 回到服务端配置的默认模型 |
| `getAnimSync()` | 动画状态同步器（高级） |

关键机制：`markDirty()` 之后，Fox 的 `TickEvent.SERVER_POST` 会自动调用 `createSyncMessage` 下发，不需要自己发包。

限制：`createSyncMessage` 在 `ServerModelManager.getModelDefinition(modelId)` 为空时返回空，即模型不在服务端模型库就静默不同步。

### 2.2 AuthModelsCapability / StarModelsCapability

```
addModel(String) / removeModel(String) / containsModel(String)
getAuthModels() / setAuthModels(Set) / clear()
```

用于授权模型白名单与收藏列表，语义与 `ModelInfoCapability` 分开。Star 有本地子类 `LocalStarModelsCapability` 带文件持久化。

### 2.3 VehicleModelCapability

```
setModel(String modelId, Object2FloatOpenHashMap<String> molangVars)
setMaidModel(String modelId, String texture, Object2FloatOpenHashMap<String> molangVars)
clearMaidModel()
setRouletteAnimation(String animation)
getOwnerModelId() / getOwnerTexture() / getRouletteAnimation()
isInitialized() / getMolangVars()
```

---

## 3. 服务端模型库 ServerModelManager

模型文件目录常量（`ModelStoragePaths` 派生）：`FOLDER` / `BUILT` / `CUSTOM` / `AUTH` / `EXPORT` / `CACHE`。

| 方法 | 用途 |
|---|---|
| `getModelDefinition(String modelId)` → `Optional<ServerModelData>` | 判断模型是否存在，最重要 |
| `getServerModelInfo()` → `Map<String, ServerModelData>` | 全量模型表 |
| `getDefaultModelConfig()` → `Pair<modelId, textureId>` | 服务端默认模型 |
| `resolveTextureOrDefault(String modelId, String requestedTexture)` | 贴图回退解析，`-` 表示默认 |
| `isModelCatalogReady()` / `reloadPacks()` | 目录就绪状态 / 重载模型包 |
| `loadModels(Consumer<ModelLoadResult>, Consumer<UUIDComponentData>)` | 异步加载全部模型 |
| `isModelUploadAllowed()` / `getModelUploadMaxBytes()` / `beginModelUpload` / `receiveModelUploadChunk` / `finishModelUpload` | 玩家上传模型的完整流程 |
| `requestPlayerAuth(ServerPlayer, Consumer<UUIDComponentData>)` | 申请模型授权 |
| `syncModelToPlayer(UUID uuid)` | 手动同步某玩家 |
| `nativeSendModelData(UUID, ByteBuffer)` / `nativeExportModel(...)` | 原生层导出/推送（高级） |

---

## 4. 网络通道

### 4.1 在 Fox 的通道上注册自定义包

`com.micaftic.morpher.core.api.network.YSMChannel`：

```java
public static <T> void register(
    int discriminator,
    Class<T> type,
    BiConsumer<T, FriendlyByteBuf> encoder,
    Function<FriendlyByteBuf, T> decoder,
    BiConsumer<T, PacketContext> handler,
    PacketDirection direction)
```

还有 `sendToServer` / `sendToClientPlayer` / `sendToAll` / `sendToTrackingEntity` / `sendToTrackingEntityAndSelf`。

通道标识：`NetworkHandler.CHANNEL_ID`（命名空间 `foxmodelloader`），协议版本常量 `NetworkHandler.VERSION = "2.6.0"`。在 Fox 通道上注册自定义包是最省事的多人同步方式，避免自建通道。

### 4.2 NetworkHandler 工具方法

```
sendToServer(Object) / sendToClientPlayer(Object, Player) / sendToAll(Object)
sendToTrackingEntity(Object, Entity) / sendToTrackingEntityAndSelf(Object, Player)
toClientboundPacket(Object) / toServerboundPacket(Object)
isPlayerConnected(ServerPlayer) / isClientConnected() / isConnectionValid(Connection)
setChannelVersion(Connection, String)
```

### 4.3 S2CSetModelAndTexturePacket

字段：`entityId`、`modelId`、`textureId`、`disabled`、`playerState`（`S2CSyncPlayerStatePacket`）。

---

## 5. 事件与广播

| 入口 | 说明 |
|---|---|
| `com.micaftic.morpher.event.api.SpecialPlayerRenderEvent.EVENT` | 客户端渲染玩家模型时的回调，可改贴图或拦截渲染 |
| `FakePlayerAppearanceBroadcast.setPublisher(Consumer<AppearanceDelta>)` | 订阅假人外观变更；`AppearanceDelta` 含 uuid、providerId、modelId、textureId、disabled、sequence |
| `FakePlayerAppearanceBroadcast.publish(...)` | Fox 内部发出外观变更用，一般不手动调用 |

---

## 6. 指令（无需自己实现）

服务端根指令 `/ysm`：

| 语法 | 权限 | 作用 |
|---|---|---|
| `/ysm model reload` | OP2 | 重载模型包 |
| `/ysm model disable <players> <true\|false>` | 所有人 | 关闭/开启某玩家模型显示 |
| `/ysm model set <players> <modelId> <textureId>` | OP2 | 设置模型；`textureId` 用 `-` 取默认 |
| `/ysm model set <players> <modelId> <textureId> <ignore_auth>` | OP2 | 同上，跳过授权检查 |
| `/ysm auth <players> add\|remove <modelId>` | OP2 | 维护授权模型 |
| `/ysm auth <players> all\|clear` | OP2 | 全部授权/清空 |
| `/ysm play <players> <animation>` | OP2 | 播放指定动画 |
| `/ysm molang execute <players> <expr>` | OP2 | 执行 Molang 表达式 |
| `/ysm export <modelId> [extra]` | OP2 | 导出模型 |
| `/ysm ping` | 所有人 | 连通性检测 |

客户端根指令 `/ysmclient`：`watch`、`debug`、`molang` 系列（变量监视/注入），仅限本人。

另有一套 `/player` 语义的假人外观命令（`FakePlayerAppearanceService.apply` 驱动，权限 OP2）。

---

## 7. 客户端能力

- `ClientModelManager`：`getModelContext(String)`、`getModelAssemblyMap()`、`getModelPackMap()`、`getSyncStatus()`、`loadDefaultModel()`、`MODEL_RESOLVER`（实体模型候选决策器）、`MODEL_SELECTION`
- `PlayerCapabilityClientStore`：客户端玩家模型状态缓存
- 本地模型导入管线、模型选择界面、动画轮盘、音效解码（`org.concentus`）均为现成实现，但入口在 GUI/网络层，没有对外 SPI

---

## 8. 平台桥与工具

| 类 | 用途 |
|---|---|
| `RenderLivingBridge.firePre/firePost(...)` | LivingEntity 渲染前后回调 |
| `BufferBuilderBridge.putBulkData(...)` | 批量提交顶点数据 |
| `EntityDataBridge.getPersistentData(Entity)` / `shouldRiderSit(Entity)` | 持久数据、载具乘坐姿态 |
| `ResourceApi` | `ResourceId` 与 `Identifier` 互转（`nativeId`/`parse`） |
| `CapabilityLifecycle` | attachment 生命周期回调 |
| `ConfigPolicies` | 读取 Fox 配置策略快照（渲染/内存/诊断/隐私/网络/图形/音频/功能开关） |
| `PlayerModelSelectionStore.restore/saveCurrentSelection` | 玩家模型选择的持久化 |

---

## 9. 假人专用服务

```
FakePlayerAppearanceService.apply(ServerPlayer actor, UUID targetUuid, String modelId, String textureId) -> boolean
FakePlayerListService.sendTo(ServerPlayer actor)
FakePlayerTargetRules.isFakePlayer(ServerPlayer) / targetType(ServerPlayer) / providerId(ServerPlayer)
FakePlayerTargetRules.isLikelyFakeClientEntity(Entity)
```

`apply` 需要 OP2，会自动处理授权校验、默认贴图回退、保存选择和广播，是给假人换模型的最完整入口。

---

## 10. 不建议依赖的内部实现

- `EntityRenderDispatcherMixin` 的分派分支（改它等于改 Fox）
- `EntityModelResolver` / `EntityModelCandidates` / `ClientResourceLifecycleEvent`（决策与捕获机制）
- 所有 `mixin/` 下的类、`core/render/`、`geckolib3/` 内部渲染栈
- `network/message/` 里除 `S2CSetModelAndTexturePacket` 外的包（协议随版本变）
- `core/architectury/` 下的事件包装（Fox 自用抽象层）

---

## 11. 对本项目的建议用法

只使用以下三项，其余一概不碰：

1. 类名约定（假人被自动识别）
2. `MODEL_INFO` attachment 的 `setModelAndTexture` / `setMandatory` / `markDirty`（或直接用 `FakePlayerAppearanceService.apply`）
3. `ServerModelManager.getModelDefinition` 做模型存在性预检

隔离策略：把 Fox 调用收拢到单个类，用 `ModList.get().isLoaded("foxmodelloader")` 包裹；模型不存在或 Fox 异常时降级为原版外观并记录日志。不要 import 内部包里的类。
