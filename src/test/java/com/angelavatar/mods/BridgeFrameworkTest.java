package com.angelavatar.mods;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.angelavatar.mods.bridge.*;
import com.angelavatar.mods.bridge.session.BridgeSession;
import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.config.NetworkConfig;
import java.net.http.HttpClient;
import java.util.concurrent.Executors;
import com.angelavatar.mods.bridge.protocol.BridgeEnvelope;
import com.angelavatar.mods.bridge.GameEventForwarder;
import com.angelavatar.mods.bridge.telemetry.TelemetryIds;
import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.Capability;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.CapabilitySet;
import com.angelavatar.mods.capability.modules.BuiltinCapabilities;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * v0.3 AstrBot WS 桥接层无 GUI 单元测试与本地回环联调套件。
 */
public final class BridgeFrameworkTest {

    static final SessionListener NOOP = new SessionListener() {
        public void onOnline(SessionView view) {}
        public void onOffline(SessionView view) {}
    };

    public static void main(String[] args) throws Exception {
        testEnvelopeCodecAndValidation();
        testNormalizeWsUri();
        testWsAuthSuccessAndCapabilitiesRuntimeAndTasks();
        testWsAuthRejected();
        ReverseBridgeTest.run();
        com.angelavatar.mods.bridge.telemetry.StateSyncTest.run();
        testTelemetrySchedulerBackoffIgnoresVolatileClock();
        testDamageSourceEnvironmentMapping();
        testPluginAutoMessagePrefixFilter();
        testTelemetryIdNamespaceStripping();
        System.out.println("ALL 10 BRIDGE FRAMEWORK TESTS PASSED.");
    }

    /** 插件自动播报前缀过滤：只认配置的前缀，真人正常发言不受影响。 */
    private static void testPluginAutoMessagePrefixFilter() {
        assertTrue(GameEventForwarder.isPluginAutoMessage("[CursorFule] call. found"),
                "[CursorFule] 开头的自动消息应被过滤");
        assertTrue(GameEventForwarder.isPluginAutoMessage("  [CursorFule] x"), "前导空格不应绕过过滤");
        assertTrue(!GameEventForwarder.isPluginAutoMessage("call. found [CursorFule]"),
                "前缀不在开头时不过滤（避免误伤真人发言）");
        assertTrue(!GameEventForwarder.isPluginAutoMessage("你好，CursorFule"), "普通聊天不应被过滤");
        assertTrue(!GameEventForwarder.isPluginAutoMessage(null), "null 不应被当成自动消息");
    }

    /** 上报名称规范化：原版去 minecraft: 前缀，模组保留命名空间。 */
    private static void testTelemetryIdNamespaceStripping() {
        assertEq("zombie", TelemetryIds.strip("minecraft:zombie"), "原版字符串应去掉命名空间");
        assertEq("mymod:golem", TelemetryIds.strip("mymod:golem"), "模组字符串应保留命名空间");
        assertEq("", TelemetryIds.strip("minecraft:"), "只有前缀时应剥成空串");
        assertEq("plain", TelemetryIds.strip("plain"), "无命名空间应原样返回");
        assertEq("modid:minecraft:zombie", TelemetryIds.strip("modid:minecraft:zombie"),
                "非前缀位置的 minecraft: 不受影响");
        assertTrue(TelemetryIds.strip(null) == null, "null 应安全返回 null");
    }

    /** P16：无攻击者的伤害 source 必须读得懂，且原版机制与模组效果要分得开。 */
    private static void testDamageSourceEnvironmentMapping() {
        assertEq("环境(窒息)", GameEventForwarder.describeFallbackSource("inWall", false),
                "inWall 应映射为 环境(窒息)");
        assertEq("环境(摔落)", GameEventForwarder.describeFallbackSource("fall", false),
                "fall 应映射为 环境(摔落)");
        assertEq("环境(岩浆块)", GameEventForwarder.describeFallbackSource("hotFloor", false),
                "hotFloor 应映射为 环境(岩浆块)");
        assertEq("环境(未知)", GameEventForwarder.describeFallbackSource("generic", false),
                "generic 不应输出裸 id");
        assertEq("环境(未知)", GameEventForwarder.describeFallbackSource(null, false),
                "null 不应输出 环境(null)");
        assertEq("环境(unknown_vanilla_id)", GameEventForwarder.describeFallbackSource("unknown_vanilla_id", false),
                "没收录的原版 id 应原样保留在环境括号里");
        assertEq("模组(acid)", GameEventForwarder.describeFallbackSource("acid", true),
                "模组伤害类型不能叫环境，应报 模组(原 id)");
        assertEq("模组(mymod:acid)", GameEventForwarder.describeFallbackSource("mymod:acid", true),
                "模组 id 带命名空间时原样保留");
        assertEq("模组(未知)", GameEventForwarder.describeFallbackSource(null, true),
                "模组 id 为空时也不能输出 模组(null)");
    }

    private static void testEnvelopeCodecAndValidation() {
        BridgeEnvelope env = BridgeEnvelope.c2s(BridgeEnvelope.TYPE_AUTH, Map.of("astrbot_id", "bot_1", "token", "sec"));
        String json = env.toJson();
        BridgeEnvelope parsed = BridgeEnvelope.parse(json);
        assertEq(1, parsed.v(), "协议版本应为 1");
        assertEq("c2s", parsed.dir(), "方向应为 c2s");
        assertEq("auth", parsed.type(), "类型应为 auth");
        assertEq("bot_1", parsed.payload().get("astrbot_id"), "astrbot_id 应还原");

        assertThrows(() -> BridgeEnvelope.parse("{\"v\":2,\"id\":\"1\",\"type\":\"auth\"}"),
                IllegalArgumentException.class, "不支持的协议版本应报错");
        assertThrows(() -> BridgeEnvelope.parse("{\"v\":1,\"id\":\"1\",\"type\":\"unknown_type\"}"),
                IllegalArgumentException.class, "未知消息类型应报错");
    }

    private static void testNormalizeWsUri() {
        assertEq("ws://127.0.0.1:6199/", BridgeSession.normalizeWsUri("ws://127.0.0.1:6199").toString(),
                "无路径时应自动补 /");
        assertEq("ws://127.0.0.1:6199/", BridgeSession.normalizeWsUri("ws://127.0.0.1:6199/").toString(),
                "已有 / 时保持不变");
        assertThrows(() -> BridgeSession.normalizeWsUri("  "), IllegalArgumentException.class, "空 URL 应报错");
    }

    private static void testWsAuthSuccessAndCapabilitiesRuntimeAndTasks() throws Exception {
        CapabilityRegistry registry = new CapabilityRegistry();
        BuiltinCapabilities.registerAll(registry);
        CapabilitySet capSet = new CapabilitySet("angel_ws", registry);
        AvatarRuntimeContext runtimeCtx = new AvatarRuntimeContext() {
            @Override public String playerId() { return "angel_ws"; }
            @Override public long gameTime() { return 100L; }
            @Override public AngelFakePlayer fakePlayer() { return null; }
            @Override public CapabilitySet capabilitySet() { return capSet; }
        };

        try (MiniWsServer server = new MiniWsServer()) {
            server.start();
            BlockingQueue<List<IncomingTask>> receivedTasks = new LinkedBlockingQueue<>();
            var acks = new LinkedBlockingQueue<String>();
            var listener = new SessionListener() {
                public void onOnline(SessionView view) {}
                public void onOffline(SessionView view) {}
                public void onTaskAck(SessionView view, String taskId) { acks.offer(taskId); }
            };

            var pool = Executors.newScheduledThreadPool(2);
            var http = HttpClient.newHttpClient();
            BridgeSession client = new BridgeSession(new ModelEntry("a","angel_ws","default","",
                    "ws://127.0.0.1:" + server.port(),"bot_ws_01","secret-123"),"26.1.2","1.2.0-beta",
                    NetworkConfig.disabled(), Runnable::run, pool, http, (id,tasks) -> receivedTasks.offer(tasks),
                    (id,key,params) -> Map.of(), listener, policy -> {});
            try {
                client.start();

                // 1. 校验首帧 auth
                BridgeEnvelope auth = BridgeEnvelope.parse(server.takeText(5));
                assertEq(BridgeEnvelope.TYPE_AUTH, auth.type(), "首帧必须为 auth");
                assertEq("bot_ws_01", auth.payload().get("astrbot_id"), "auth astrbot_id");
                assertEq("secret-123", auth.payload().get("token"), "auth token");

                // 插件忙时保持原连接优先，客户端退避后重新鉴权。
                server.sendText(BridgeEnvelope.s2c("auth_result", Map.of("ok", false, "error", "already_connected")).toJson());
                assertEq("auth", BridgeEnvelope.parse(server.takeText(6)).type(), "占用后应自动重试");

                // 2. 服务端返回 auth_result(ok=true)
                server.sendText(BridgeEnvelope.s2c(BridgeEnvelope.TYPE_AUTH_RESULT,
                        Map.of("ok", true, "astrbot_id", "bot_ws_01", "protocol", 1)).toJson());

                // 3. 鉴权后的下一 tick 合并初始状态，事件独立发送。
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (client.state() != SessionState.ONLINE && System.nanoTime() < deadline) {
                    Thread.sleep(5);
                }
                client.sendStateReport("capabilities","delta",capSet.exportEnabledJsonSchema());
                client.sendStateReport("runtime","delta",capSet.exportRuntimeStateForModel(100L));
                assertTrue(client.flushStateReports(100), "初始状态应入队");
                BridgeEnvelope batch = BridgeEnvelope.parse(server.takeText(5));
                assertEq("batch", batch.type(), "多项状态应合帧");
                var items = (List<?>) batch.payload().get("items");
                assertEq(2, items.size(), "鉴权需要能力集和运行态");
                assertEq("capabilities", ((Map<?, ?>)((Map<?, ?>) items.get(0)).get("payload")).get("kind"), "能力集");
                assertEq("runtime", ((Map<?, ?>)((Map<?, ?>) items.get(1)).get("payload")).get("kind"), "运行态");
                client.sendStateReport("pose", "change", Map.of("x", 1));
                assertTrue(!client.flushStateReports(100), "同 tick 不能重复提交");
                client.sendGameEvent("sight_player", Map.of("players", List.of("Alex")));
                assertEq("event", BridgeEnvelope.parse(server.takeText(5)).type(), "视野事件不等待状态额度");
                client.sendStateReport("pose", "change", Map.of("x", 2));
                client.flushStateReports(101);
                var pose = BridgeEnvelope.parse(server.takeText(5));
                assertEq("state_report", pose.type(), "单项沿用原帧");
                assertEq(2, ((Number)((Map<?, ?>)pose.payload().get("data")).get("x")).intValue(), "合并后使用最新位置");
                assertTrue(!client.flushStateReports(102), "空 tick 不发帧");

                // 4. 服务端下发任务队列 action -> 模组路由至 CapabilitySet -> done_task_q 记录终态
                server.sendText(BridgeEnvelope.s2c(BridgeEnvelope.TYPE_ACTION, Map.of(
                        "tasks", List.of(Map.of("action", "say", "args", Map.of("text", "hello")))
                )).toJson());

                List<IncomingTask> tasks = receivedTasks.poll(5, TimeUnit.SECONDS);
                assertTrue(tasks != null && tasks.size() == 1, "应收到 1 条下行任务");
                Capability cap = registry.findByName(tasks.get(0).action()).orElseThrow();
                var outbox = new com.angelavatar.mods.bridge.telemetry.TaskResultOutbox();
                capSet.setTaskFinishListener((pid, c, task, completed, data) -> outbox.add(data));
                CapabilityResult res = capSet.execute(cap.id(), tasks.get(0).args(), runtimeCtx, 0L, 0L);
                assertTrue(res.isOk(), "say 任务应执行成功");

                outbox.flush(1, 1, data -> SendResult.BACKPRESSURE);
                assertEq(1, outbox.size(), "背压保留结果");
                outbox.flush(2, 1, data -> client.sendGameEvent("task_finished", data));
                var result = BridgeEnvelope.parse(server.takeText(5));
                assertEq("task_finished", result.payload().get("event"), "结果走事件");
                String id = (String) ((Map<?, ?>) result.payload().get("data")).get("task_id");
                outbox.flush(61, 1, data -> { throw new AssertionError("不能提前重发"); });
                var retries = new java.util.ArrayList<Object>();
                outbox.flush(62, 1, data -> {
                    retries.add(data.get("task_id"));
                    return SendResult.ACCEPTED;
                });
                assertEq(List.of(id), retries, "超时重发沿用原任务 ID");
                outbox.flush(63, 2, data -> SendResult.ACCEPTED);
                assertTrue(!outbox.acknowledge(id, 1), "旧连接不能消费重发记录");
                server.sendText(BridgeEnvelope.s2c("task_ack", Map.of("task_id", id)).toJson());
                assertTrue(outbox.acknowledge(acks.poll(5, TimeUnit.SECONDS), 2), "ACK 后消费");
                assertTrue(!outbox.acknowledge(id, 2) && outbox.size() == 0, "重复 ACK 幂等");
                client.sendStateReport("runtime", "change", capSet.exportRuntimeStateForModel(101L));
                client.sendStateReport("runtime", "change", capSet.exportRuntimeStateForModel(102L));
                client.flushStateReports(103);
                String rtJson = server.takeText(5);
                assertTrue(!rtJson.contains("\"done\"") && rtJson.contains("\"tick\":102"), "仅发送最新快照");
            } finally {
                client.stop();
                pool.shutdownNow();
                http.shutdownNow();
            }
        }
    }

    private static void testTelemetrySchedulerBackoffIgnoresVolatileClock() {
        var scheduler = new com.angelavatar.mods.bridge.telemetry.TelemetryScheduler();
        var policy = new com.angelavatar.mods.config.CollectorPolicy(true, false, true, 1.0D, 0.0D);
        var config = new com.angelavatar.mods.config.TelemetryConfig(
                false, 0.0D, true, 2.0D, 30.0D, Map.of("runtime", policy));

        // 首次触发（tick=0），之后仅 tick 字段变化：20t 触发后退避到 40t（tick=40 不触发，tick=60 触发并退避到 80t）
        assertEq("periodic", scheduler.evaluate("p1", "runtime", 0L, policy, config,
                Map.of("tick", 0L, "running", List.of(), "queued", List.of())), "tick=0 应触发");
        assertEq("periodic", scheduler.evaluate("p1", "runtime", 20L, policy, config,
                Map.of("tick", 20L, "running", List.of(), "queued", List.of())), "tick=20 首次无变化触发并退避至 40t");
        assertEq(null, scheduler.evaluate("p1", "runtime", 40L, policy, config,
                Map.of("tick", 40L, "running", List.of(), "queued", List.of())), "退避至 40t 后 tick=40 不应触发");
        assertEq("periodic", scheduler.evaluate("p1", "runtime", 60L, policy, config,
                Map.of("tick", 60L, "running", List.of(), "queued", List.of())), "退避 40t 后 tick=60 应触发");
        // 当有真实状态变化（如 done 非空）时，下次应重置回基础间隔 20t
        assertEq("periodic", scheduler.evaluate("p1", "runtime", 140L, policy, config,
                Map.of("tick", 140L, "running", List.of(), "done", List.of(Map.of("action", "say")))),
                "真实变化后应触发并重置间隔");
        assertEq("periodic", scheduler.evaluate("p1", "runtime", 160L, policy, config,
                Map.of("tick", 160L, "running", List.of(), "done", List.of(Map.of("action", "say")))),
                "重置后 20t 应再次触发");
    }

    private static void testWsAuthRejected() throws Exception {
        try (MiniWsServer server = new MiniWsServer()) {
            server.start();
            var pool = Executors.newScheduledThreadPool(2);
            var http = HttpClient.newHttpClient();
            BridgeSession client = new BridgeSession(new ModelEntry("a","angel_bad","default","",
                    "ws://127.0.0.1:" + server.port(),"bot_bad","wrong-token"),"26.1.2","1.2.0-beta",
                    NetworkConfig.disabled(), Runnable::run, pool, http, (id,tasks) -> {},
                    (id,key,params) -> Map.of(), NOOP, policy -> {});
            try {
                client.start();
                server.takeText(5); // auth
                server.sendText(BridgeEnvelope.s2c(BridgeEnvelope.TYPE_AUTH_RESULT,
                        Map.of("ok", false, "error", "token 无效")).toJson());

                long deadline = System.currentTimeMillis() + 3000L;
                while (client.state() != SessionState.AUTH_FAILED && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20L);
                }
                assertEq(SessionState.AUTH_FAILED, client.state(), "鉴权失败应进入 AUTH_REJECTED");
                assertTrue(client.lastError().contains("token 无效"), "应记录失败原因");
            } finally {
                client.stop();
                pool.shutdownNow();
                http.shutdownNow();
            }
        }
    }

    /** 轻量级纯 Java RFC 6455 测试用 WebSocket 服务端。 */
    private static final class MiniWsServer implements AutoCloseable {
        private ServerSocket serverSocket;
        private Socket clientSocket;
        private InputStream in;
        private OutputStream out;
        private final BlockingQueue<String> incoming = new LinkedBlockingQueue<>();
        private Thread acceptThread;

        void start() throws IOException {
            serverSocket = new ServerSocket(0);
            acceptThread = new Thread(() -> {
                while (!serverSocket.isClosed()) runLoop();
            }, "mini-ws-server");
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        String takeText(long timeoutSec) throws InterruptedException {
            String msg = incoming.poll(timeoutSec, TimeUnit.SECONDS);
            if (msg == null) {
                throw new AssertionError("等待客户端 WS 消息超时");
            }
            return msg;
        }

        synchronized void sendText(String text) throws IOException {
            byte[] data = text.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write(0x81); // FIN + text
            if (data.length <= 125) {
                frame.write(data.length);
            } else {
                frame.write(126);
                frame.write((data.length >> 8) & 0xFF);
                frame.write(data.length & 0xFF);
            }
            frame.write(data);
            out.write(frame.toByteArray());
            out.flush();
        }

        private void runLoop() {
            try {
                clientSocket = serverSocket.accept();
                in = clientSocket.getInputStream();
                out = clientSocket.getOutputStream();

                StringBuilder headers = new StringBuilder();
                int b;
                while ((b = in.read()) != -1) {
                    headers.append((char) b);
                    if (headers.toString().endsWith("\r\n\r\n")) {
                        break;
                    }
                }
                String key = "";
                for (String line : headers.toString().split("\r\n")) {
                    if (line.toLowerCase().startsWith("sec-websocket-key:")) {
                        key = line.substring("sec-websocket-key:".length()).trim();
                        break;
                    }
                }
                byte[] hash = MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.UTF_8));
                String accept = Base64.getEncoder().encodeToString(hash);
                String resp = "HTTP/1.1 101 Switching Protocols\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
                out.write(resp.getBytes(StandardCharsets.US_ASCII));
                out.flush();

                ByteArrayOutputStream fragBuf = new ByteArrayOutputStream();
                boolean inFrag = false;
                while (!clientSocket.isClosed()) {
                    int first = in.read();
                    if (first == -1) {
                        break;
                    }
                    boolean fin = (first & 0x80) != 0;
                    int opcode = first & 0x0F;
                    int second = in.read();
                    if (second == -1) {
                        break;
                    }
                    boolean masked = (second & 0x80) != 0;
                    int len = second & 0x7F;
                    if (len == 126) {
                        len = ((in.read() & 0xFF) << 8) | (in.read() & 0xFF);
                    } else if (len == 127) {
                        long l = 0;
                        for (int i = 0; i < 8; i++) {
                            l = (l << 8) | (in.read() & 0xFF);
                        }
                        len = (int) l;
                    }
                    byte[] mask = new byte[4];
                    if (masked) {
                        in.readNBytes(mask, 0, 4);
                    }
                    byte[] payload = in.readNBytes(len);
                    if (masked) {
                        for (int i = 0; i < payload.length; i++) {
                            payload[i] ^= mask[i % 4];
                        }
                    }
                    if (opcode == 0x8) {
                        break;
                    }
                    if (opcode == 0x1) {
                        if (fin) {
                            incoming.offer(new String(payload, StandardCharsets.UTF_8));
                        } else {
                            fragBuf.reset();
                            fragBuf.write(payload);
                            inFrag = true;
                        }
                    } else if (opcode == 0x0 && inFrag) {
                        fragBuf.write(payload);
                        if (fin) {
                            incoming.offer(fragBuf.toString(StandardCharsets.UTF_8));
                            fragBuf.reset();
                            inFrag = false;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        @Override
        public void close() throws IOException {
            if (clientSocket != null) {
                clientSocket.close();
            }
            if (serverSocket != null) {
                serverSocket.close();
            }
        }
    }

    private static void assertEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(msg + " | expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private static void assertThrows(Runnable runnable, Class<? extends Throwable> expected, String msg) {
        try {
            runnable.run();
        } catch (Throwable t) {
            if (expected.isInstance(t)) {
                return;
            }
            throw new AssertionError(msg + " | 抛出异常类型不符: " + t.getClass().getName(), t);
        }
        throw new AssertionError(msg + " | 未抛出预期异常 " + expected.getSimpleName());
    }
}
