package com.angelavatar.mods.bridge;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.net.http.HttpClient;
import java.util.concurrent.*;
import com.angelavatar.mods.bridge.session.BridgeSession;
import com.angelavatar.mods.bridge.transport.BridgeListener;
import com.angelavatar.mods.bridge.telemetry.*;
import com.angelavatar.mods.config.NetworkConfig;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.server.MinecraftServer;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.CapabilitySet;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.entity.AvatarManager;

/** 业务层唯一门面。会话表由服务端主线程维护，Netty 只按 player_id 查找。 */
public final class BridgeManager {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<String, BridgeSession> sessions = new ConcurrentHashMap<>();
    private static final Map<String, TaskResultOutbox> results = new java.util.HashMap<>();
    private static final Map<String, TelemetryAdapter> adapters = new java.util.HashMap<>();
    private static final List<SessionListener> listeners = new CopyOnWriteArrayList<>();
    private static ActionHandler actionHandler = BridgeManager::executeIncomingTasks;
    private static QueryHandler queryHandler = TelemetryCollectors::handleQuery;
    private static ScheduledThreadPoolExecutor workers;
    private static HttpClient http;
    private static BridgeListener listener;
    private static NetworkConfig applied;
    private static MinecraftServer server;
    private static String version;

    private BridgeManager() {}

    public static void registerActionHandler(ActionHandler handler) { actionHandler = java.util.Objects.requireNonNull(handler); }
    public static void registerQueryHandler(QueryHandler handler) { queryHandler = java.util.Objects.requireNonNull(handler); }
    public static void registerSessionListener(SessionListener handler) { listeners.add(handler); }

    public static void startAll(MinecraftServer mc, String modVersion) {
        if (workers != null) stopAll();
        server = mc;
        version = modVersion;
        workers = new ScheduledThreadPoolExecutor(4, Thread.ofPlatform().daemon().name("avatar-network-", 0).factory());
        workers.setRemoveOnCancelPolicy(true);
        http = HttpClient.newBuilder().executor(workers).build();
        listener = new BridgeListener(sessions::get);
        reload();
    }

    public static String listenerStatus() { return listener == null ? "未启动" : listener.status(); }

    public static void reload() {
        if (listener == null) return;
        var next = AvatarConfig.network;
        boolean rebind = applied == null || applied.enabled() != next.enabled() || applied.port() != next.port()
                || !applied.host().equals(next.host()) || !applied.serverToken().equals(next.serverToken())
                || listener.status().startsWith("绑定失败");
        applied = next;
        if (rebind) listener.configure(next);
        for (var s : List.copyOf(sessions.values())) {
            if (!s.model.equals(AvatarConfig.findByPlayerId(s.model.playerId()))) {
                stopOne(s.model.playerId());
                continue;
            }
            s.configure(next);
            if (rebind && s.model.connectionMode().inbound()) s.reconnectNow();
        }
        for (var fake : AvatarManager.all()) ensureSession(fake.getPlayerId());
    }

    private static void ensureSession(String id) {
        if (sessions.containsKey(id) || workers == null) return;
        var model = AvatarConfig.findByPlayerId(id);
        if (model == null || (!model.connectionMode().inbound() && model.astrbotUrl().isBlank())) return;
        var events = new SessionListener() {
            @Override public void onOnline(SessionView view) {
                if (session(id).filter(view::equals).isEmpty()) return;
                adapters.put(id, new TelemetryAdapter(view.generation()));
                listeners.forEach(l -> l.onOnline(view));
            }
            @Override public void onTaskAck(SessionView view, String taskId) {
                var outbox = results.get(id);
                if (outbox != null && outbox.acknowledge(taskId, view.generation()) && outbox.size() == 0) {
                    results.remove(id);
                }
            }
            @Override public void onOffline(SessionView view) {
                var adapter = adapters.get(id);
                if (adapter == null || adapter.generation != view.generation()) return;
                adapters.remove(id);
                AvatarManager.findByPlayerId(id).ifPresent(p -> p.getCapabilitySet().runtime().clearQueuedTasks(p.getCapabilitySet(), p.createRuntimeContext()));
                listeners.forEach(l -> l.onOffline(view));
            }
        };
        var session = new BridgeSession(model, server.getServerVersion(), version, applied, server, workers, http,
                actionHandler, queryHandler, events, policy -> checkPluginPolicyConflicts(server, id, policy));
        sessions.put(id, session);
        session.start();
    }

    /** 独立于在线会话清理，假人下线后也不能永久积压终态。 */
    static void expireTaskResults() {
        if (!results.isEmpty()) results.values().removeIf(outbox -> outbox.size() == 0);
    }

    public static void tick(AngelFakePlayer fake, long tick) {
        String id = fake.getPlayerId();
        ensureSession(id);
        var s = sessions.get(id);
        var adapter = adapters.get(id);
        if (s != null && adapter != null && s.state() == SessionState.ONLINE && adapter.generation == s.view().generation()) {
            adapter.tick(fake, tick);
            s.flushStateReports(tick);
            var outbox = results.get(id);
            if (outbox != null) outbox.flush(tick, adapter.generation, data -> s.sendGameEvent("task_finished", data));
        }
    }

    public static void markTeleported(String id) {
        var adapter = adapters.get(id);
        if (adapter != null) adapter.markTeleported();
    }

    public static void stopOne(String id) {
        var old = sessions.remove(id);
        if (old != null) old.stop();
    }

    public static void stopAll() {
        if (listener != null) listener.close();
        listener = null;
        for (String id : List.copyOf(sessions.keySet())) stopOne(id);
        adapters.clear();
        results.clear();
        if (http != null) http.shutdownNow();
        if (workers != null) workers.shutdownNow();
        workers = null;
        server = null;
        applied = null;
        listeners.clear();
        actionHandler = BridgeManager::executeIncomingTasks;
        queryHandler = TelemetryCollectors::handleQuery;
    }

    public static Optional<SessionView> session(String id) {
        return Optional.ofNullable(sessions.get(id)).map(BridgeSession::view);
    }

    public static boolean isConnected(String id) {
        var s = sessions.get(id);
        return s != null && s.state() == SessionState.ONLINE;
    }

    public static boolean reconnect(String id) {
        var s = sessions.get(id);
        if (s == null) return false;
        s.reconnectNow();
        return true;
    }

    public static boolean hasPendingState(String id, String kind) {
        var s = sessions.get(id);
        return s != null && s.hasPendingState(kind);
    }

    public static void notifyCapabilitiesChanged(String id) {
        AvatarManager.findByPlayerId(id).ifPresent(player ->
                sendStateReport(id, "capabilities", "delta", player.getCapabilitySet().exportEnabledJsonSchema()));
    }

    /** 主线程记录任务终态。未过期且未被淘汰的结果可跨连接和假人重生重发。 */
    public static void recordTaskResult(String id, Map<String, Object> data) {
        results.computeIfAbsent(id, ignored -> new TaskResultOutbox()).add(data);
    }

    /** 在 MC 服务端主线程将插件下发的 {@code tasks} 依次路由至目标假人 {@link CapabilitySet}。 */
    public static void executeIncomingTasks(String playerId, List<IncomingTask> tasks) {
        AngelFakePlayer player = AvatarManager.findByPlayerId(playerId).orElse(null);
        if (player == null) {
            LOGGER.warn("收到下发任务但假人 {} 当前不在线。", playerId);
            return;
        }
        CapabilitySet set = player.getCapabilitySet();
        AvatarRuntimeContext ctx = player.createRuntimeContext();

        for (IncomingTask incoming : tasks) {
            // P22：一律走实例私有指令集（CommandSet）解析，不允许按 registry 名字绕过白名单
            var resolved = set.commandSet().resolve(incoming.action());
            if (resolved.isEmpty()) {
                LOGGER.warn("假人 {} 收到未知动作原语（不在指令集中）: {}", playerId, incoming.action());
                continue;
            }
            CapabilityResult res = set.execute(resolved.getAsInt(), incoming.args(), ctx,
                    incoming.startTime(), incoming.endTime());
            if (!res.isOk()) {
                LOGGER.debug("假人 {} 下行动作 {} 被拒绝/失败: {}", playerId, incoming.action(), res.message());
            }
        }
    }

    public static Map<String,SendResult> broadcastGameEvent(String name, Map<String,Object> data) {
        Map<String,SendResult> results = new java.util.LinkedHashMap<>();
        sessions.forEach((id,s) -> {
            if (s.state() == SessionState.ONLINE) results.put(id, s.sendGameEvent(name, data));
        });
        return results;
    }

    public static SendResult sendGameEvent(String id, String name, Map<String,Object> data) {
        var s = sessions.get(id);
        return s == null ? SendResult.OFFLINE : s.sendGameEvent(name, data);
    }

    public static SendResult sendStateReport(String id, String kind, String reason, Map<String,Object> data) {
        var s = sessions.get(id);
        return s == null ? SendResult.OFFLINE : s.sendStateReport(kind, reason, data);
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
}
