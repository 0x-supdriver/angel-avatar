package com.angelavatar.mods.bridge;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.server.MinecraftServer;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.Capability;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.CapabilitySet;
import com.angelavatar.mods.capability.CompletedTask;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.entity.AvatarManager;

/**
 * 服务端 AstrBot WS 桥接管理器（按 {@code player_id} 管理 {@link AvatarBridgeClient} 生命周期）。
 */
public final class BridgeManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<String, AvatarBridgeClient> CLIENTS = new ConcurrentHashMap<>();

    private BridgeManager() {
    }

    /** 为所有配置了 {@code astrbot_url} 与 {@code astrbot_id} 的假人启动 WS 客户端。 */
    public static void startAll(MinecraftServer server, List<ModelEntry> models, String modVersion) {
        stopAll();
        String mcVersion = server.getServerVersion();
        for (ModelEntry model : models) {
            if (model.astrbotUrl().isEmpty() || model.astrbotId().isEmpty()) {
                continue;
            }
            String token = AvatarConfig.resolveToken(model);
            String playerId = model.playerId();

            AvatarBridgeClient client = new AvatarBridgeClient(
                    playerId,
                    model.astrbotId(),
                    model.astrbotUrl(),
                    token,
                    mcVersion,
                    modVersion,
                    () -> supplyOnServerThread(server, () -> AvatarManager.findByPlayerId(playerId)
                            .map(p -> p.getCapabilitySet().exportEnabledJsonSchema())
                            .orElse(null)),
                    () -> supplyOnServerThread(server, () -> AvatarManager.findByPlayerId(playerId)
                            .map(p -> p.getCapabilitySet().exportRuntimeStateForModel(p.level().getGameTime(), true))
                            .orElse(null)),
                    tasks -> server.execute(() -> executeIncomingTasks(playerId, tasks))
            );
            client.setQueryHandler((pid, target, params) -> {
                Map<String, Object> res = supplyOnServerThread(server,
                        () -> TelemetryCollectors.handleQuery(pid, target, params));
                if (res == null) {
                    Map<String, Object> err = new java.util.LinkedHashMap<>();
                    err.put("ok", false);
                    err.put("error", "server_thread_timeout");
                    return err;
                }
                return res;
            });
            client.setPluginPolicyConsumer(policy -> server.execute(() -> checkPluginPolicyConflicts(server, playerId, policy)));
            // P07：断线即清空该假人的等待队列，避免重连后执行一堆过期指令
            client.setDisconnectListener(() -> server.execute(() -> AvatarManager.findByPlayerId(playerId).ifPresent(p -> {
                int cleared = p.getCapabilitySet().runtime().clearQueuedTasks();
                if (cleared > 0) {
                    LOGGER.info("假人 {} 断线，已清空 {} 个排队任务。", playerId, cleared);
                }
            })));
            CLIENTS.put(playerId, client);
            client.start();
        }
    }

    public static void stopAll() {
        for (AvatarBridgeClient client : CLIENTS.values()) {
            client.stop();
        }
        CLIENTS.clear();
    }

    public static Optional<AvatarBridgeClient> findClient(String playerId) {
        return playerId == null ? Optional.empty() : Optional.ofNullable(CLIENTS.get(playerId));
    }

    /** 能力启用/禁用状态变化时，主动向插件重新上报一次能力集。 */
    public static void notifyCapabilitiesChanged(String playerId) {
        findClient(playerId).ifPresent(client -> AvatarManager.findByPlayerId(playerId).ifPresent(player ->
                client.sendStateReport("capabilities", "delta", player.getCapabilitySet().exportEnabledJsonSchema())));
    }

    /** 在 MC 服务端主线程将插件下发的 {@code tasks} 依次路由至目标假人 {@link CapabilitySet}。 */
    public static void executeIncomingTasks(String playerId, List<AvatarBridgeClient.IncomingTask> tasks) {
        AngelFakePlayer player = AvatarManager.findByPlayerId(playerId).orElse(null);
        if (player == null) {
            LOGGER.warn("收到下发任务但假人 {} 当前不在线。", playerId);
            return;
        }
        CapabilitySet set = player.getCapabilitySet();
        AvatarRuntimeContext ctx = player.createRuntimeContext();

        for (AvatarBridgeClient.IncomingTask incoming : tasks) {
            // P22：一律走实例私有指令集（CommandSet）解析，不允许按 registry 名字绕过白名单
            var resolved = set.commandSet().resolve(incoming.action());
            if (resolved.isEmpty()) {
                LOGGER.warn("假人 {} 收到未知动作原语（不在指令集中）: {}", playerId, incoming.action());
                sendImmediateFailureEvent(playerId, incoming.action(), "unknown_action: 动作原语不在指令集中");
                continue;
            }
            CapabilityResult res = set.execute(resolved.getAsInt(), incoming.args(), ctx,
                    incoming.startTime(), incoming.endTime());
            if (!res.isOk()) {
                LOGGER.warn("假人 {} 下行动作 {} 被拒绝/失败: {}", playerId, incoming.action(), res.message());
                // P14：能力在启动前就被拒绝（参数非法/冷却/队列满/禁用）时不会进入任务生命周期，
                // 这里补发一次 task_finished，并带上结构化 data，避免 AI 只看到 debug 日志
                sendImmediateFailureEvent(playerId, incoming.action(), res.message());
            }
        }
    }

    /**
     * P14：为"还没变成任务就被拒绝"的下发补一条 {@code task_finished} 事件。
     *
     * <p>状态固定为 {@code failed} 且 reason 非空，与任务生命周期结束时的字段保持一致。
     */
    public static void sendImmediateFailureEvent(String playerId, String action, String reason) {
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("action", action == null ? "" : action);
        data.put("status", "failed");
        data.put("reason", reason == null || reason.isBlank() ? "未提供原因" : reason);
        data.put("immediate", true);
        sendGameEvent(playerId, "task_finished", data);
    }

    /** 供 {@link GameEventForwarder} 向所有已连接的假人客户端广播游戏事件（如聊天、玩家进出）。 */
    public static void broadcastGameEvent(String eventName, Map<String, Object> data) {
        for (AvatarBridgeClient client : CLIENTS.values()) {
            client.sendGameEvent(eventName, data);
        }
    }

    /** 向指定假人的桥接客户端发送事件（如受击、死亡）。 */
    public static void sendGameEvent(String playerId, String eventName, Map<String, Object> data) {
        findClient(playerId).ifPresent(client -> client.sendGameEvent(eventName, data));
    }

    /** 向指定假人的桥接客户端上报运行态/位置/生命。 */
    public static void sendStateReport(String playerId, String kind, String reason, Map<String, Object> data) {
        findClient(playerId).ifPresent(client -> client.sendStateReport(kind, reason, data));
    }

    /** 握手协商：对比插件侧 {@code plugin_policy} 与本地 {@code telemetry.yml}，存在覆盖/节流冲突时在游戏内播报警告。 */
    private static void checkPluginPolicyConflicts(MinecraftServer server, String playerId, Map<String, Object> policy) {
        var sightPolicy = com.angelavatar.mods.config.AvatarConfig.telemetry.policy("sight_player");
        boolean sightActive = sightPolicy.periodic() || sightPolicy.onChange();
        boolean triggerOnSight = Boolean.TRUE.equals(policy.get("trigger_on_sight_player"));
        double eventRateLimit = policy.get("event_rate_limit_sec") instanceof Number n ? n.doubleValue() : 1.5D;

        if (sightActive && !triggerOnSight) {
            broadcastChatWarning(server, "[AngelAvatar] 警告(" + playerId + ")：模组已启用 sight_player 上报，但 AstrBot 插件当前关闭了 trigger_on_sight_player，该事件不会唤醒 AI 思考。");
        } else if (sightActive && sightPolicy.intervalSeconds() < eventRateLimit) {
            broadcastChatWarning(server, "[AngelAvatar] 警告(" + playerId + ")：模组 sight_player 间隔(" + sightPolicy.intervalSeconds() + "s) 小于插件冷却(" + eventRateLimit + "s)，高频触发将被插件节流丢弃。");
        }
    }

    private static void broadcastChatWarning(MinecraftServer server, String msg) {
        LOGGER.warn(msg);
        var component = net.minecraft.network.chat.Component.literal(msg);
        for (var p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof com.angelavatar.mods.entity.AngelFakePlayer)) {
                p.sendSystemMessage(component);
            }
        }
    }

    /** 将对 MC 服务端世界/实体/能力集的读取统一切换回主线程执行，避免跨线程并发风险。 */
    private static <T> T supplyOnServerThread(MinecraftServer server, java.util.function.Supplier<T> supplier) {
        if (server == null) {
            return null;
        }
        if (server.isSameThread()) {
            return supplier.get();
        }
        try {
            return server.submit(supplier::get).get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("主线程状态采样被中断：{}", e.toString());
            return null;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            LOGGER.warn("主线程状态采样超时或失败：{}", e.toString());
            return null;
        }
    }
}
