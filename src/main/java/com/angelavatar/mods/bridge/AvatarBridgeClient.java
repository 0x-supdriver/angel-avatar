package com.angelavatar.mods.bridge;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

/**
 * 单个假人实例的 WebSocket 长连接客户端（基于 Java 25 标准库 {@link HttpClient} + {@link WebSocket}）。
 *
 * <p>职责：首帧 {@code auth} 鉴权、心跳保活、指数退避重连（5s–60s）、单 writer 串行发送、
 * 以及将下行 {@code action}（{@code tasks} 队列或单条动作）安全投递至主线程执行。
 */
public final class AvatarBridgeClient {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final long INITIAL_RECONNECT_SEC = 5L;
    private static final long MAX_RECONNECT_SEC = 60L;
    private static final long HEARTBEAT_INTERVAL_SEC = 10L;

    /** P07：单帧 {@code tasks} 数量上限，超限整帧拒绝。 */
    private static final int MAX_TASKS_PER_FRAME = 16;
    /** P06/P07：单帧与 {@code textBuffer} 上限（256 KB）。 */
    private static final int MAX_FRAME_BYTES = 256 * 1024;
    /** P06：下行 JSON 最大嵌套深度。 */
    private static final int MAX_JSON_DEPTH = 32;
    /** P09：每客户端发送队列上限（满了丢弃并记日志，绝不阻塞调用线程）。 */
    private static final int OUTBOUND_QUEUE_CAPACITY = 256;

    public enum State {
        DISCONNECTED,
        CONNECTING,
        AUTHENTICATING,
        CONNECTED,
        AUTH_REJECTED,
        STOPPED
    }

    /** P09：待发送帧（绑定发送时的 socket，重连后旧帧自动丢弃）。 */
    private record Outbound(WebSocket socket, String json) {
    }

    /** 下行单条任务规格，交由主线程路由至 {@code CapabilitySet}。 */
    public record IncomingTask(String action, Map<String, Object> args, long startTime, long endTime) {
    }

    private final String playerId;
    private final String astrbotId;
    private final URI wsUri;
    private final String token;
    private final String mcVersion;
    private final String modVersion;

    @FunctionalInterface
    public interface QueryHandler {
        Map<String, Object> handle(String playerId, String target, Map<String, Object> params);
    }

    private final Supplier<Map<String, Object>> capabilitiesSupplier;
    private final Supplier<Map<String, Object>> runtimeStateSupplier;
    private final Consumer<List<IncomingTask>> onIncomingTasks;
    private volatile QueryHandler queryHandler;
    private volatile Consumer<Map<String, Object>> pluginPolicyConsumer;

    private final HttpClient httpClient;
    private final ScheduledExecutorService scheduler;

    /** P09：单 writer 发送队列，网络发送全部移到独立线程，主线程只入队。 */
    private final BlockingQueue<Outbound> outboundQueue = new LinkedBlockingQueue<>(OUTBOUND_QUEUE_CAPACITY);
    private volatile boolean writerStarted;
    private volatile Runnable disconnectListener;

    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong seqCounter = new AtomicLong(0L);
    private final AtomicInteger heartbeatSeq = new AtomicInteger(0);

    private volatile State state = State.DISCONNECTED;
    private volatile WebSocket webSocket;
    private volatile ScheduledFuture<?> heartbeatTask;
    private volatile ScheduledFuture<?> reconnectTask;
    private volatile long reconnectDelaySec = INITIAL_RECONNECT_SEC;
    private volatile String lastError = "";

    public AvatarBridgeClient(
            String playerId,
            String astrbotId,
            String astrbotUrl,
            String token,
            String mcVersion,
            String modVersion,
            Supplier<Map<String, Object>> capabilitiesSupplier,
            Supplier<Map<String, Object>> runtimeStateSupplier,
            Consumer<List<IncomingTask>> onIncomingTasks
    ) {
        this.playerId = playerId;
        this.astrbotId = astrbotId;
        this.wsUri = normalizeWsUri(astrbotUrl);
        this.token = token == null ? "" : token.trim();
        this.mcVersion = mcVersion == null ? "" : mcVersion;
        this.modVersion = modVersion == null ? "" : modVersion;
        this.capabilitiesSupplier = capabilitiesSupplier;
        this.runtimeStateSupplier = runtimeStateSupplier;
        this.onIncomingTasks = onIncomingTasks;

        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "angelavatar-bridge-" + playerId);
            t.setDaemon(true);
            return t;
        });
    }

    /** 将配置中的 {@code astrbot_url} 规范化为根路径 {@code /} 的 WebSocket URI。 */
    public static URI normalizeWsUri(String rawUrl) {
        String trimmed = rawUrl == null ? "" : rawUrl.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("astrbot_url 不能为空");
        }
        URI uri = URI.create(trimmed);
        String path = uri.getPath();
        if (path == null || path.isEmpty()) {
            return URI.create(trimmed.endsWith("/") ? trimmed : trimmed + "/");
        }
        return uri;
    }

    public State state() {
        return state;
    }

    public String lastError() {
        return lastError;
    }

    public String playerId() {
        return playerId;
    }

    public String astrbotId() {
        return astrbotId;
    }

    public URI wsUri() {
        return wsUri;
    }

    /** 启动连接（幂等）。 */
    public void start() {
        if (closed.get()) {
            return;
        }
        scheduler.execute(this::connectNow);
    }

    /** 主动触发重连（例如管理员执行 {@code /angela <id> bridge reconnect}）。 */
    public void reconnectNow() {
        if (closed.get()) {
            return;
        }
        reconnectDelaySec = INITIAL_RECONNECT_SEC;
        lastError = "";
        scheduler.execute(() -> {
            closeActiveSocket("manual reconnect");
            connectNow();
        });
    }

    /** 优雅关闭客户端并释放线程池。 */
    public void stop() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        state = State.STOPPED;
        cancelScheduledTasks();
        outboundQueue.clear();
        closeActiveSocket("client shutdown");
        scheduler.shutdownNow();
    }

    /**
     * 线程安全地发送信封：只把帧压入单 writer 队列，绝不在调用线程（可能是 MC 主线程）等待网络。
     *
     * <p>仅在 {@link State#CONNECTED}（或鉴权帧）时发送；队列满时丢弃并记日志（P09）。
     */
    public boolean sendEnvelope(BridgeEnvelope envelope) {
        WebSocket ws = this.webSocket;
        if (ws == null || closed.get()) {
            return false;
        }
        if (state != State.CONNECTED && !BridgeEnvelope.TYPE_AUTH.equals(envelope.type())) {
            return false;
        }
        ensureWriter();
        boolean queued = outboundQueue.offer(new Outbound(ws, envelope.toJson()));
        if (!queued) {
            LOGGER.warn("假人 {} 发送队列已满（{} 帧），丢弃 {} 帧", playerId, OUTBOUND_QUEUE_CAPACITY, envelope.type());
        }
        return queued;
    }

    /** 注册断线回调（用于清空等待队列等收尾动作）。 */
    public void setDisconnectListener(Runnable disconnectListener) {
        this.disconnectListener = disconnectListener;
    }

    private void ensureWriter() {
        if (writerStarted) {
            return;
        }
        synchronized (this) {
            if (writerStarted) {
                return;
            }
            writerStarted = true;
            Thread writer = new Thread(this::writerLoop, "angelavatar-bridge-writer-" + playerId);
            writer.setDaemon(true);
            writer.start();
        }
    }

    private void writerLoop() {
        while (!closed.get()) {
            Outbound item;
            try {
                item = outboundQueue.poll(500L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (item == null) {
                continue;
            }
            if (item.socket() != this.webSocket) {
                // 连接已更换/断开：丢弃上一代 socket 的积压帧，避免把旧指令发到新连接
                continue;
            }
            try {
                // 不 join：全部排队交给 HttpClient 的 socket 写队列（单 writer 保证顺序），
                // 对端半关时 future 可能永不完成，join 会把 writer 线程永久卡死（连鉴权帧都发不出去）
                item.socket().sendText(item.json(), true)
                        .orTimeout(5L, TimeUnit.SECONDS)
                        .whenComplete((ignored, error) -> {
                            if (error != null) {
                                LOGGER.debug("假人 {} 异步发送 WS 帧失败：{}", playerId, error.toString());
                            }
                        });
            } catch (RuntimeException e) {
                LOGGER.warn("假人 {} 异步发送 WS 帧失败：{}", playerId, e.toString());
            }
        }
    }

    public void setQueryHandler(QueryHandler queryHandler) {
        this.queryHandler = queryHandler;
    }

    public void setPluginPolicyConsumer(Consumer<Map<String, Object>> pluginPolicyConsumer) {
        this.pluginPolicyConsumer = pluginPolicyConsumer;
    }

    // 仅服务器线程读写快照。鉴权成功后在下一次 tick 重新建立基线。
    private final AtomicBoolean initialSync = new AtomicBoolean();
    private StateSync states = new StateSync();
    private SightPlayerEvent sight = new SightPlayerEvent();
    private final Map<String, Map<String, Object>> pendingStates = new LinkedHashMap<>();
    private long lastFlushTick = Long.MIN_VALUE;

    public void markTeleported() {
        states.markTeleported();
    }

    void tickTelemetry(com.angelavatar.mods.entity.AngelFakePlayer fake, long tick,
                       com.angelavatar.mods.config.TelemetryConfig config) {
        beginStateTick();
        states.tick(fake, tick, config, this);
        if (config.debug() && !pendingStates.isEmpty()) {
            LOGGER.info("[Telemetry-Debug] state player={} tick={} kinds={}", playerId, tick, pendingStates.keySet());
        }
        flushStateReports(tick);
        sight.tick(fake, tick, config, this);
    }

    public void beginStateTick() {
        if (!initialSync.getAndSet(false)) return;
        pendingStates.clear();
        states = new StateSync();
        sight = new SightPlayerEvent();
        if (capabilitiesSupplier != null) sendStateReport("capabilities", "delta", capabilitiesSupplier.get());
        if (runtimeStateSupplier != null) sendStateReport("runtime", "delta", runtimeStateSupplier.get());
    }

    boolean hasPendingState(String kind) {
        return pendingStates.containsKey(kind);
    }

    /** 只暂存完整快照。运行态含一次性 done 队列，待发送时采集器跳过再次消费。 */
    public boolean sendStateReport(String kind, String reason, Map<String, Object> data) {
        if (state != State.CONNECTED || data == null) return false;
        if ("runtime".equals(kind) && hasPendingState(kind)) return false;
        pendingStates.put(kind, Map.of("kind", kind, "seq", seqCounter.incrementAndGet(),
                "reason", reason, "data", data));
        return true;
    }

    /** 每连接每 tick 至多向 writer 提交一帧状态。队列满时保留到下一 tick。 */
    public boolean flushStateReports(long tick) {
        if (lastFlushTick == tick || pendingStates.isEmpty()) return false;
        lastFlushTick = tick;
        BridgeEnvelope frame;
        if (pendingStates.size() == 1) {
            frame = BridgeEnvelope.c2s(BridgeEnvelope.TYPE_STATE_REPORT, pendingStates.values().iterator().next());
        } else {
            var items = new ArrayList<Map<String, Object>>(pendingStates.size());
            for (var payload : pendingStates.values()) {
                items.add(Map.of("type", BridgeEnvelope.TYPE_STATE_REPORT, "payload", payload));
            }
            frame = BridgeEnvelope.c2s(BridgeEnvelope.TYPE_BATCH, Map.of("items", items));
        }
        if (!sendEnvelope(frame)) return false;
        pendingStates.clear();
        return true;
    }

    /** 主动上报一次游戏事件 {@code event}。 */
    public boolean sendGameEvent(String eventName, Map<String, Object> data) {
        if (state != State.CONNECTED) {
            return false;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", eventName);
        payload.put("data", data == null ? Map.of() : data);
        return sendEnvelope(BridgeEnvelope.c2s(BridgeEnvelope.TYPE_EVENT, payload));
    }

    private void connectNow() {
        if (closed.get() || state == State.CONNECTED || state == State.CONNECTING || state == State.AUTHENTICATING) {
            return;
        }
        if (token.isEmpty()) {
            state = State.AUTH_REJECTED;
            lastError = "未配置 astrbot_token，跳过连接";
            LOGGER.warn("假人 {}（astrbot_id={}）未配置 astrbot_token，拒绝发起 WS 连接。", playerId, astrbotId);
            return;
        }

        state = State.CONNECTING;
        LOGGER.info("假人 {} 正在连接 AstrBot WS：{}（astrbot_id={}）", playerId, wsUri, astrbotId);
        httpClient.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(wsUri, new WsListener())
                .whenComplete((ws, err) -> {
                    if (err != null) {
                        lastError = err.getMessage() == null ? err.toString() : err.getMessage();
                        LOGGER.warn("假人 {} 连接 {} 失败：{}", playerId, wsUri, lastError);
                        state = State.DISCONNECTED;
                        scheduleReconnect();
                        return;
                    }
                    this.webSocket = ws;
                    this.state = State.AUTHENTICATING;
                    sendAuthFrame();
                });
    }

    private void sendAuthFrame() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("astrbot_id", astrbotId);
        payload.put("token", token);
        payload.put("client", "angel-avatar");
        payload.put("player_id", playerId);
        payload.put("mc_version", mcVersion);
        payload.put("mod_version", modVersion);
        payload.put("protocol_min", BridgeEnvelope.PROTOCOL_VERSION);
        payload.put("protocol_max", BridgeEnvelope.PROTOCOL_VERSION);
        sendEnvelope(BridgeEnvelope.c2s(BridgeEnvelope.TYPE_AUTH, payload));
    }

    private void handleIncomingText(String raw) {
        BridgeEnvelope env;
        try {
            env = BridgeEnvelope.parse(raw);
        } catch (IllegalArgumentException e) {
            LOGGER.warn("假人 {} 收到非法 WS 信封：{}", playerId, e.getMessage());
            return;
        }

        // P06：只接受 s2c 方向；除 auth_result 外，只有已鉴权成功（CONNECTED）的连接才允许产生副作用
        if (!BridgeEnvelope.DIR_S2C.equals(env.dir())) {
            LOGGER.warn("假人 {} 丢弃方向非 s2c 的下行帧：dir={} type={}", playerId, env.dir(), env.type());
            return;
        }
        boolean authResult = BridgeEnvelope.TYPE_AUTH_RESULT.equals(env.type());
        if (authResult) {
            if (state != State.AUTHENTICATING) {
                LOGGER.warn("假人 {} 在状态 {} 收到 auth_result，已丢弃。", playerId, state);
                return;
            }
        } else if (state != State.CONNECTED) {
            LOGGER.warn("假人 {} 在状态 {} 丢弃未鉴权下行帧：type={}", playerId, state, env.type());
            return;
        }

        switch (env.type()) {
            case BridgeEnvelope.TYPE_AUTH_RESULT -> handleAuthResult(env.payload());
            case BridgeEnvelope.TYPE_HEARTBEAT -> {
                // 心跳回包，连接正常
            }
            case BridgeEnvelope.TYPE_ACTION -> handleActionPayload(env.payload());
            case BridgeEnvelope.TYPE_QUERY -> handleQueryPayload(env.id(), env.payload());
            case BridgeEnvelope.TYPE_ERROR -> {
                String code = String.valueOf(env.payload().getOrDefault("code", ""));
                String msg = String.valueOf(env.payload().getOrDefault("message", ""));
                lastError = code + ": " + msg;
                LOGGER.warn("假人 {} 收到插件错误 [{}]：{}", playerId, code, msg);
            }
            default -> LOGGER.debug("假人 {} 忽略未处理下行消息类型：{}", playerId, env.type());
        }
    }

    @SuppressWarnings("unchecked")
    private void handleQueryPayload(String envelopeId, Map<String, Object> payload) {
        String requestId = payload.get("request_id") != null
                ? String.valueOf(payload.get("request_id"))
                : envelopeId;
        String target = payload.get("target") != null
                ? String.valueOf(payload.get("target")).trim()
                : "";
        Map<String, Object> params = payload.get("params") instanceof Map<?, ?> rawParams
                ? (Map<String, Object>) rawParams
                : Map.of();

        scheduler.execute(() -> {
            Map<String, Object> result;
            if (queryHandler == null) {
                result = new LinkedHashMap<>();
                result.put("ok", false);
                result.put("error", "query_handler_not_configured");
            } else {
                try {
                    result = new LinkedHashMap<>(queryHandler.handle(playerId, target, params));
                } catch (RuntimeException e) {
                    result = new LinkedHashMap<>();
                    result.put("ok", false);
                    result.put("error", "query_failed: " + e.getMessage());
                }
            }
            result.put("request_id", requestId);
            result.put("target", target);
            sendEnvelope(BridgeEnvelope.c2s(BridgeEnvelope.TYPE_QUERY_RESULT, result));
        });
    }

    private void handleAuthResult(Map<String, Object> payload) {
        boolean ok = Boolean.TRUE.equals(payload.get("ok"));
        if (!ok) {
            String err = String.valueOf(payload.getOrDefault("error", "鉴权被拒绝"));
            lastError = err;
            state = State.AUTH_REJECTED;
            LOGGER.error("假人 {}（astrbot_id={}）WS 鉴权失败：{}", playerId, astrbotId, err);
            closeActiveSocket("auth failed");
            return;
        }

        initialSync.set(true);
        state = State.CONNECTED;
        reconnectDelaySec = INITIAL_RECONNECT_SEC;
        lastError = "";
        LOGGER.info("假人 {}（astrbot_id={}）WS 鉴权接入成功。", playerId, astrbotId);

        if (pluginPolicyConsumer != null && payload.get("plugin_policy") instanceof Map<?, ?> rawPolicy) {
            @SuppressWarnings("unchecked")
            Map<String, Object> policy = new LinkedHashMap<>((Map<String, Object>) rawPolicy);
            pluginPolicyConsumer.accept(policy);
        }

        startHeartbeat();
    }

    @SuppressWarnings("unchecked")
    private void handleActionPayload(Map<String, Object> payload) {
        if (onIncomingTasks == null || payload == null) {
            return;
        }
        List<IncomingTask> tasks = new ArrayList<>();
        Object rawTasks = payload.get("tasks");
        if (rawTasks instanceof List<?> list) {
            // P07：单帧任务数硬上限，避免一帧把主线程拖死
            if (list.size() > MAX_TASKS_PER_FRAME) {
                LOGGER.warn("假人 {} 单帧 tasks 数量 {} 超过上限 {}，整帧拒绝。",
                        playerId, list.size(), MAX_TASKS_PER_FRAME);
                return;
            }
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    IncomingTask parsed = parseSingleTask((Map<String, Object>) map);
                    if (parsed != null) {
                        tasks.add(parsed);
                    }
                }
            }
        }

        if (!tasks.isEmpty()) {
            onIncomingTasks.accept(tasks);
        }
    }

    @SuppressWarnings("unchecked")
    private static IncomingTask parseSingleTask(Map<String, Object> map) {
        Object actionObj = map.get("action");
        if (actionObj == null) {
            return null;
        }
        String action = actionObj.toString().trim();
        if (action.isEmpty()) {
            return null;
        }
        Map<String, Object> args = Map.of();
        Object argsObj = map.get("args");
        if (argsObj instanceof Map<?, ?> rawArgs) {
            args = new LinkedHashMap<>((Map<String, Object>) rawArgs);
        }
        long startTime = toLong(map.get("start_time"));
        long endTime = toLong(map.get("end_time"));
        return new IncomingTask(action, args, startTime, endTime);
    }

    private static long toLong(Object val) {
        return val instanceof Number n ? n.longValue() : 0L;
    }

    private void startHeartbeat() {
        cancelHeartbeat();
        heartbeatTask = scheduler.scheduleAtFixedRate(() -> {
            if (state != State.CONNECTED) {
                return;
            }
            sendEnvelope(BridgeEnvelope.c2s(
                    BridgeEnvelope.TYPE_HEARTBEAT,
                    Map.of("seq", heartbeatSeq.incrementAndGet())
            ));
        }, HEARTBEAT_INTERVAL_SEC, HEARTBEAT_INTERVAL_SEC, TimeUnit.SECONDS);
    }

    private void scheduleReconnect() {
        if (closed.get() || state == State.AUTH_REJECTED) {
            return;
        }
        if (reconnectTask != null && !reconnectTask.isDone()) {
            return;
        }
        long delay = reconnectDelaySec;
        reconnectDelaySec = Math.min(MAX_RECONNECT_SEC, reconnectDelaySec * 2L);
        LOGGER.info("假人 {} 将在 {} 秒后尝试重连 WS...", playerId, delay);
        reconnectTask = scheduler.schedule(this::connectNow, delay, TimeUnit.SECONDS);
    }

    private void cancelHeartbeat() {
        if (heartbeatTask != null) {
            heartbeatTask.cancel(false);
            heartbeatTask = null;
        }
    }

    private void cancelScheduledTasks() {
        cancelHeartbeat();
        if (reconnectTask != null) {
            reconnectTask.cancel(false);
            reconnectTask = null;
        }
    }

    private void closeActiveSocket(String reason) {
        WebSocket ws = this.webSocket;
        this.webSocket = null;
        outboundQueue.clear();
        if (ws != null) {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, reason);
            } catch (RuntimeException ignored) {
                ws.abort();
            }
        }
    }

    /** P06：超限帧直接断开当前连接，并由 onClose/onError 触发自动重连。 */
    private void dropOversizedFrame(WebSocket ws, String reason) {
        LOGGER.error("假人 {} 收到超限 WS 帧（{}），主动断开连接。", playerId, reason);
        lastError = "oversized_frame: " + reason;
        this.webSocket = null;
        outboundQueue.clear();
        cancelHeartbeat();
        if (state != State.STOPPED && state != State.AUTH_REJECTED) {
            state = State.DISCONNECTED;
        }
        try {
            ws.abort();
        } catch (RuntimeException ignored) {
            // socket 已关闭
        }
        notifyDisconnected();
        if (!closed.get() && state == State.DISCONNECTED) {
            scheduleReconnect();
        }
    }

    /** P06：粗粒度 JSON 深度检查（跳过字符串内容），防止深层嵌套撑爆解析栈。 */
    private static boolean exceedsMaxDepth(String raw, int maxDepth) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{' || c == '[') {
                depth++;
                if (depth > maxDepth) {
                    return true;
                }
            } else if (c == '}' || c == ']') {
                depth--;
            }
        }
        return false;
    }

    private void notifyDisconnected() {
        Runnable listener = this.disconnectListener;
        if (listener == null) {
            return;
        }
        try {
            listener.run();
        } catch (RuntimeException e) {
            LOGGER.warn("假人 {} 断线回调异常：{}", playerId, e.toString());
        }
    }

    private final class WsListener implements WebSocket.Listener {

        private final StringBuilder textBuffer = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            textBuffer.append(data);
            // P06/P07：单帧与累积缓冲上限，超限直接断开（不把超长文本留在内存里）
            if (textBuffer.length() > MAX_FRAME_BYTES) {
                dropOversizedFrame(webSocket, "frame>" + MAX_FRAME_BYTES + "B");
                return CompletableFuture.completedFuture(null);
            }
            if (last) {
                String full = textBuffer.toString();
                textBuffer.setLength(0);
                if (exceedsMaxDepth(full, MAX_JSON_DEPTH)) {
                    LOGGER.warn("假人 {} 丢弃嵌套过深的下行 JSON 帧（>{} 层）。", playerId, MAX_JSON_DEPTH);
                } else {
                    handleIncomingText(full);
                }
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            cancelHeartbeat();
            AvatarBridgeClient.this.webSocket = null;
            if (statusCode == 4003 || statusCode == 4004) {
                state = State.AUTH_REJECTED;
                lastError = "WS 关闭 (" + statusCode + "): " + reason;
                LOGGER.error("假人 {} WS 被服务端拒绝关闭 ({}): {}，停止重连。", playerId, statusCode, reason);
            } else if (!closed.get() && state != State.AUTH_REJECTED) {
                state = State.DISCONNECTED;
                LOGGER.warn("假人 {} WS 连接关闭 ({}): {}", playerId, statusCode, reason);
                notifyDisconnected();
                scheduleReconnect();
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            cancelHeartbeat();
            AvatarBridgeClient.this.webSocket = null;
            if (!closed.get() && state != State.AUTH_REJECTED) {
                lastError = error.getMessage() == null ? error.toString() : error.getMessage();
                state = State.DISCONNECTED;
                LOGGER.warn("假人 {} WS 连接异常：{}", playerId, lastError);
                notifyDisconnected();
                scheduleReconnect();
            }
        }

        @Override
        public CompletionStage<?> onPong(WebSocket webSocket, ByteBuffer message) {
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }
    }
}
