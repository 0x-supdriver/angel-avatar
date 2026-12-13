package com.angelavatar.mods.bridge.session;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.*;
import com.angelavatar.mods.bridge.*;
import com.angelavatar.mods.bridge.dispatch.*;
import com.angelavatar.mods.bridge.protocol.BridgeEnvelope;
import com.angelavatar.mods.bridge.transport.*;
import com.angelavatar.mods.config.*;

import static com.angelavatar.mods.bridge.SessionState.*;

/** 一个假人的逻辑会话。所有异步回调都以原物理连接为条件，避免旧回调影响新连接。 */
public final class BridgeSession {
    private static final AtomicLong GENERATIONS = new AtomicLong();
    public final ModelEntry model;
    private final String id;
    private final Executor main;
    private final ScheduledExecutorService pool;
    private final HttpClient http;
    private final String mcVersion, modVersion;
    private final ActionHandler actions;
    private final QueryHandler queries;
    private final SessionListener listener;
    private final Consumer<Map<String,Object>> policy;
    private NetworkConfig config;
    private BridgeTransport socket;
    private OutboundDispatcher writer;
    private ScheduledFuture<?> timer;
    private long generation, lastReceived, lastHeartbeat;
    private int delay, heartbeatSeq;
    private volatile SessionState state = DISCONNECTED;
    private volatile String error = "";

    public BridgeSession(ModelEntry model, String mcVersion, String modVersion, NetworkConfig config,
                         Executor main, ScheduledExecutorService pool, HttpClient http, ActionHandler actions,
                         QueryHandler queries, SessionListener listener, Consumer<Map<String,Object>> policy) {
        this.model = model;
        id = model.playerId();
        this.main = main;
        this.pool = pool;
        this.http = http;
        this.mcVersion = mcVersion;
        this.modVersion = modVersion;
        this.actions = actions;
        this.queries = queries;
        this.listener = listener;
        this.policy = policy;
        this.config = config;
        delay = config.retry();
    }

    public static URI normalizeWsUri(String address) {
        URI uri = URI.create(address.trim());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                || !Set.of("ws","wss").contains(uri.getScheme()) || uri.getPort() > 65535)
            throw new IllegalArgumentException("无效 WS 地址");
        return uri.getRawPath().isEmpty() ? URI.create(uri.getScheme()+"://"+uri.getRawAuthority()+"/"
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())) : uri;
    }

    public SessionState state() { return state; }
    public String lastError() { return error; }
    public synchronized SessionView view() { return new SessionView(id, model.connectionMode(), state, generation, error); }

    public synchronized void configure(NetworkConfig next) {
        if (delay == config.retry()) delay = next.retry();
        config = next;
        if (model.connectionMode().inbound() && socket == null) state = next.enabled() ? WAITING : DISABLED;
    }

    public synchronized void start() {
        if (model.connectionMode().inbound()) {
            configure(config);
            return;
        }
        if (socket != null) return;
        if (model.astrbotToken().isBlank()) {
            state = AUTH_FAILED;
            error = "未填写 Bot Token";
            return;
        }
        URI target;
        try { target = normalizeWsUri(model.astrbotUrl()); }
        catch (IllegalArgumentException ex) {
            state = DISABLED;
            error = "Bot 地址无效";
            return;
        }
        var client = new ClientTransport(this);
        attach(client, CONNECTING);
        pool.execute(() -> {
            try { client.connect(http, target); }
            catch (RuntimeException ex) { lost(client); }
        });
    }

    public synchronized boolean reserve(ServerTransport transport) {
        if (state != WAITING || socket != null || !model.connectionMode().inbound()) return false;
        attach(transport, AUTHENTICATING);
        return true;
    }

    private void attach(BridgeTransport transport, SessionState phase) {
        socket = transport;
        state = phase;
        writer = new OutboundDispatcher(pool, transport, () -> lost(transport));
        lastReceived = System.nanoTime();
        timer = pool.scheduleAtFixedRate(() -> pulse(transport), 1, 1, TimeUnit.SECONDS);
    }

    public synchronized void opened(BridgeTransport transport) {
        if (socket != transport) { transport.close(); return; }
        if (model.connectionMode().inbound()) {
            online();
            return;
        }
        state = AUTHENTICATING;
        writer.offer(BridgeEnvelope.c2s("auth", Map.of("astrbot_id", model.astrbotId(),
                "token", model.astrbotToken(), "client", "angel-avatar", "player_id", id,
                "mc_version", mcVersion, "mod_version", modVersion, "protocol_min", 1, "protocol_max", 1)));
    }

    private void online() {
        generation = GENERATIONS.incrementAndGet();
        delay = config.retry();
        error = "";
        lastReceived = lastHeartbeat = System.nanoTime();
        state = ONLINE;
        var snapshot = view();
        main.execute(() -> listener.onOnline(snapshot));
    }

    private synchronized void pulse(BridgeTransport source) {
        if (source != socket) return;
        long now = System.nanoTime();
        if (now - lastReceived >= TimeUnit.SECONDS.toNanos(state == ONLINE ? config.timeout() : 15)) {
            lost(source);
        } else if (state == ONLINE && now - lastHeartbeat >= TimeUnit.SECONDS.toNanos(config.heartbeat())) {
            lastHeartbeat = now;
            writer.offer(BridgeEnvelope.c2s("heartbeat", Map.of("seq", ++heartbeatSeq)));
        }
    }

    public synchronized void lost(BridgeTransport source) {
        if (source != socket || source == null) return;
        disconnect();
        if (!model.connectionMode().inbound()) {
            state = RETRY_WAIT;
            int seconds = Math.min(delay, config.maxRetry());
            delay = Math.min(seconds * 2, config.maxRetry());
            timer = pool.schedule(() -> {
                synchronized (this) { if (state == RETRY_WAIT) start(); }
            }, seconds, TimeUnit.SECONDS);
        }
    }

    private void disconnect() {
        if (timer != null) timer.cancel(false);
        boolean notify = state == ONLINE;
        var old = socket;
        socket = null;
        state = model.connectionMode().inbound() && config.enabled() ? WAITING : DISCONNECTED;
        if (writer != null) writer.close();
        if (old != null) old.close();
        if (notify) {
            var snapshot = view();
            main.execute(() -> listener.onOffline(snapshot));
        }
    }

    public synchronized void stop() { disconnect(); state = DISABLED; }
    public synchronized void reconnectNow() { disconnect(); start(); }

    @SuppressWarnings("unchecked")
    public void receive(BridgeTransport source, String raw) {
        if (raw.getBytes(StandardCharsets.UTF_8).length > BridgeTransport.MAX_BYTES) { lost(source); return; }
        BridgeEnvelope frame;
        try { frame = BridgeRouter.decode(raw); }
        catch (RuntimeException ex) { return; }
        if (frame == null) return;
        synchronized (this) {
            if (source != socket) return;
            if (state == AUTHENTICATING && !model.connectionMode().inbound() && frame.type().equals("auth_result")) {
                if (!Boolean.TRUE.equals(frame.payload().get("ok"))) {
                    String reason = Objects.toString(frame.payload().get("error"), "鉴权失败");
                    if ("already_connected".equals(reason)) {
                        error = "该人格已连接其他服务器，等待重试";
                        lost(source);
                    }
                    else {
                        error = reason.replace(model.astrbotToken(), "***");
                        disconnect();
                        state = AUTH_FAILED;
                    }
                    return;
                }
                online();
                if (frame.payload().get("plugin_policy") instanceof Map<?,?> p)
                    main.execute(() -> { if (current(source)) policy.accept((Map<String,Object>) p); });
                return;
            }
            if (state != ONLINE) return;
            lastReceived = System.nanoTime();
        }
        if (BridgeEnvelope.TYPE_TASK_ACK.equals(frame.type())) {
            if (frame.payload().get("task_id") instanceof String taskId && taskId.length() == 36) {
                main.execute(() -> { if (current(source)) listener.onTaskAck(view(), taskId); });
            }
        } else if ("action".equals(frame.type())) {
            var tasks = BridgeRouter.tasks(frame.payload());
            if (!tasks.isEmpty()) main.execute(() -> { if (current(source)) actions.handle(id, tasks); });
        } else if ("query".equals(frame.type())) {
            long expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            main.execute(() -> {
                if (!current(source)) return;
                var reply = BridgeRouter.query(id, frame, System.nanoTime() < expires ? queries :
                        (pid, target, params) -> Map.of("ok", false, "error", "server_thread_timeout"));
                synchronized (this) {
                    if (current(source) && writer.offer(reply) != SendResult.ACCEPTED) lost(source);
                }
            });
        }
    }

    private synchronized boolean current(BridgeTransport source) { return source == socket && state == ONLINE; }

    public synchronized SendResult sendGameEvent(String name, Map<String,Object> data) {
        if (state != ONLINE) return SendResult.OFFLINE;
        if (name == null || name.isBlank()) return SendResult.INVALID;
        return writer.offer(BridgeEnvelope.c2s("event", Map.of("event", name, "data", data == null ? Map.of() : data)));
    }

    public synchronized SendResult sendStateReport(String kind, String reason, Map<String,Object> data) {
        return state == ONLINE ? writer.state(kind, reason, data) : SendResult.OFFLINE;
    }

    public synchronized boolean hasPendingState(String kind) { return state == ONLINE && writer.pending(kind); }
    public synchronized boolean flushStateReports(long tick) { return state == ONLINE && writer.flush(tick); }
}
