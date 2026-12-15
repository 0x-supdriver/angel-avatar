package com.angelavatar.mods.bridge;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.net.http.HttpClient;
import java.util.concurrent.*;
import com.angelavatar.mods.bridge.session.BridgeSession;
import com.angelavatar.mods.bridge.transport.BridgeListener;
import com.angelavatar.mods.bridge.telemetry.*;
import com.angelavatar.mods.bridge.event.EventRegistry;
import com.angelavatar.mods.bridge.event.EventSignal;
import com.angelavatar.mods.vision.BlockSight;
import com.angelavatar.mods.config.NetworkConfig;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.server.MinecraftServer;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.CapabilitySet;
import com.angelavatar.mods.capability.CompletedTask;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.entity.AvatarManager;

/** 业务层唯一门面。会话表由服务端主线程维护，Netty 只按 player_id 查找。 */
public final class BridgeManager {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<String, BridgeSession> sessions = new ConcurrentHashMap<>();
    private static final Map<String, TaskResultOutbox> results = new java.util.HashMap<>();
    private static final OreSightings oreSightings = new OreSightings();
    private static final Map<String, TelemetryAdapter> adapters = new java.util.HashMap<>();
    private static final List<SessionListener> listeners = new CopyOnWriteArrayList<>();
    private static ActionHandler actionHandler = BridgeManager::executeIncomingTasks;
    private static ScheduledThreadPoolExecutor workers;
    private static HttpClient http;
    private static BridgeListener listener;
    private static NetworkConfig applied;
    private static MinecraftServer server;
    private static String version;

    private BridgeManager() {}

    public static void registerActionHandler(ActionHandler handler) { actionHandler = java.util.Objects.requireNonNull(handler); }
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
                actionHandler, events);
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
            if (outbox != null) outbox.flush(tick, adapter.generation, data -> sendGameEvent(id, EventSignal.of(EventRegistry.TASK_FINISHED, data)));
        }
    }

    static List<Map<String, Object>> damageNearby(AngelFakePlayer fake) {
        var adapter = adapters.get(fake.getPlayerId());
        return adapter == null ? List.of() : adapter.damageNearby(fake);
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
        oreSightings.clear();
        results.clear();
        if (http != null) http.shutdownNow();
        if (workers != null) workers.shutdownNow();
        workers = null;
        server = null;
        applied = null;
        listeners.clear();
        actionHandler = BridgeManager::executeIncomingTasks;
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
        AvatarManager.findByPlayerId(id).ifPresent(player -> {
            var schema = player.getCapabilitySet().exportEnabledJsonSchema();
            schema.put("display_name", player.getDisplayName().getString());
            sendStateReport(id, "capabilities", "delta", schema);
        });
    }

    /** 主线程记录任务终态。未过期且未被淘汰的结果可跨连接和假人重生重发。 */
    public static void recordTaskResult(String id, Map<String, Object> data) {
        results.computeIfAbsent(id, ignored -> new TaskResultOutbox()).add(data);
    }

    /** 在 MC 服务端主线程将插件下发的 {@code tasks} 依次路由至目标假人 {@link CapabilitySet}。 */
    public static void executeIncomingTasks(String playerId, List<IncomingTask> tasks) {
        AngelFakePlayer player = AvatarManager.findByPlayerId(playerId).orElse(null);
        if (player == null) {
            // 下行抵达主线程前假人可能已经下线。仍按原 ACK 窗口等待重新上线。
            if (server == null) return;
            for (var incoming : tasks) {
                var result = CompletedTask.rejected(incoming.action(), incoming.source(),
                        server.overworld().getGameTime(), "假人当前不在线");
                var data = result.toCompactMap();
                data.put("notify", false);
                recordTaskResult(playerId, data);
            }
            return;
        }
        CapabilitySet set = player.getCapabilitySet();
        AvatarRuntimeContext ctx = player.createRuntimeContext();

        for (IncomingTask incoming : tasks) {
            CapabilityResult res = incoming.error() == null
                    ? set.executeByAction(incoming.action(), incoming.args(), ctx, incoming.source())
                    : set.rejectIncoming(incoming.action(), incoming.source(), ctx, incoming.error());
            if (!res.isOk()) {
                LOGGER.debug("假人 {} 下行动作 {} 被拒绝/失败: {}", playerId, incoming.action(), res.message());
            }
        }
    }

    /** 保留原字符串门面，未注册事件拒绝发送。 */
    public static Map<String,SendResult> broadcastGameEvent(String name, Map<String,Object> data) {
        var payload = data == null ? Map.<String,Object>of() : data;
        var type = EventRegistry.resolve(name, payload);
        return type == null ? Map.of() : broadcastGameEvent(EventSignal.of(type, payload));
    }

    public static SendResult sendGameEvent(String id, String name, Map<String,Object> data) {
        var payload = data == null ? Map.<String,Object>of() : data;
        var type = EventRegistry.resolve(name, payload);
        return type == null ? SendResult.INVALID : sendGameEvent(id, EventSignal.of(type, payload));
    }

    public static Map<String,SendResult> broadcastGameEvent(EventSignal signal) {
        var deliveries = new java.util.LinkedHashMap<String,SendResult>();
        sessions.forEach((id, session) -> {
            if (session.state() == SessionState.ONLINE) deliveries.put(id, sendGameEvent(id, signal));
        });
        return deliveries;
    }

    public static SendResult sendGameEvent(String id, EventSignal signal) {
        var session = sessions.get(id);
        var adapter = adapters.get(id);
        if (session == null || adapter == null || session.state() != SessionState.ONLINE
                || session.view().generation() != adapter.generation) return SendResult.OFFLINE;
        long tick = server.getTickCount();
        return adapter.events.submit(signal, tick, AvatarConfig.events, (name, data) -> {
            // 事件可能先于本 tick 的 state 发出。广播载荷由多个假人共享，按收件人复制。
            switch (signal.type.group) {
                case CHAT, DAMAGE, CRITICAL -> {
                    var fake = AvatarManager.findByPlayerId(id).orElse(null);
                    if (fake != null) {
                        String text = adapter.sight.refresh(fake, tick, false);
                        if (text != null) {
                            data = new java.util.LinkedHashMap<>(data);
                            data.put("sight", text);
                        }
                    }
                }
                default -> {}
            }
            return session.sendGameEvent(name, data);
        });
    }

    public static void reportOres(AngelFakePlayer fake, List<BlockSight.Ore> ores) {
        if (!AvatarConfig.events.rules().get(EventRegistry.ORE_SPOTTED).enabled()) return;
        var origin = fake.blockPosition();
        String id = fake.getPlayerId();
        oreSightings.report(id, fake.level().dimension().identifier().toString(), ores,
                origin.getX(), origin.getY(), origin.getZ(), System.nanoTime(), signal -> sendGameEvent(id, signal));
    }

    public static boolean requestSight(AngelFakePlayer fake) {
        var adapter = adapters.get(fake.getPlayerId());
        return adapter != null && adapter.sight.refresh(fake, server.getTickCount(), true) != null;
    }

    public static SendResult sendStateReport(String id, String kind, String reason, Map<String,Object> data) {
        var s = sessions.get(id);
        var result = s == null ? SendResult.OFFLINE : s.sendStateReport(kind, reason, data);
        if (AvatarConfig.telemetry.debug()) {
            LOGGER.info("[Telemetry-Debug] state player={} kind={} reason={} result={}", id, kind, reason, result);
        }
        return result;
    }
}
