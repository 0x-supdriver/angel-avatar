package com.angelavatar.mods;

import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import com.angelavatar.mods.bridge.*;
import com.angelavatar.mods.bridge.session.BridgeSession;
import com.angelavatar.mods.bridge.transport.BridgeListener;
import com.angelavatar.mods.bridge.protocol.BridgeEnvelope;
import com.angelavatar.mods.config.*;

final class ReverseBridgeTest {
    private static final class Peer implements WebSocket.Listener {
        final BlockingQueue<String> received = new LinkedBlockingQueue<>();
        @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            received.add(data.toString());
            ws.request(1);
            return null;
        }
        BridgeEnvelope read() throws Exception {
            String raw = received.poll(4, TimeUnit.SECONDS);
            if (raw == null) throw new AssertionError("missing frame");
            return BridgeEnvelope.parse(raw);
        }
    }

    private static WebSocket open(HttpClient http, String url, String token, Peer peer, int expected) throws Exception {
        try {
            var socket = http.newWebSocketBuilder().header("Authorization", "Bearer " + token)
                    .buildAsync(URI.create(url), peer).get(5, TimeUnit.SECONDS);
            if (expected != 101) throw new AssertionError("unexpected upgrade");
            return socket;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof WebSocketHandshakeException h && h.getResponse().statusCode() == expected)
                return null;
            throw e;
        }
    }

    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("listener transition timed out");
            Thread.sleep(10);
        }
    }

    static void run() throws Exception {
        int port;
        try (var probe = new ServerSocket(0)) { port = probe.getLocalPort(); }
        var conf = new NetworkConfig(true, "127.0.0.1", port, NetworkConfig.generateToken(), 10, 30, 2, 60);
        var sessions = new ConcurrentHashMap<String,BridgeSession>();
        var pool = Executors.newScheduledThreadPool(2);
        var http = HttpClient.newHttpClient();
        var actions = new LinkedBlockingQueue<String>();
        try (var listener = new BridgeListener(sessions::get)) {
            for (String id : List.of("alice","bob")) {
                var model = new ModelEntry(id,id,"","","","sameBot","",ModelEntry.Mode.BOT_TO_MOD);
                var s = new BridgeSession(model,"mc","test",conf,Runnable::run,pool,http,
                        (pid,tasks) -> actions.add(pid), (pid,key,args) -> Map.of("pid",pid),
                        BridgeFrameworkTest.NOOP, policy -> {});
                sessions.put(id,s);
                s.start();
            }
            listener.configure(conf);
            await(() -> listener.status().startsWith("监听中"));
            String root = "ws://" + conf + "/avatar/";
            String token = conf.serverToken();
            var a = new Peer();
            var b = new Peer();
            open(http,root+"alice","invalid",a,401);
            open(http,root+"missing",token,a,404);
            var alice = open(http,root+"alice",token,a,101);
            var bob = open(http,root+"bob",token,b,101);
            open(http,root+"alice",token,new Peer(),409);
            var first = sessions.get("alice");
            var second = sessions.get("bob");
            await(() -> first.state() == SessionState.ONLINE && second.state() == SessionState.ONLINE);
            long generation = first.view().generation();
            first.sendGameEvent("chat",Map.of("text","hi"));
            second.sendGameEvent("join",Map.of());
            if (!"chat".equals(a.read().payload().get("event")) || !"join".equals(b.read().payload().get("event")))
                throw new AssertionError("crossed routes");
            alice.sendText(BridgeEnvelope.s2c("action",Map.of("player_id","bob","tasks",List.of(Map.of("action","say")))).toJson(),true).join();
            if (!"alice".equals(actions.poll(3,TimeUnit.SECONDS))) throw new AssertionError("action route");
            bob.sendText(BridgeEnvelope.s2c("query",Map.of("request_id","q1","target","pose")).toJson(),true).join();
            var reply = b.read().payload();
            if (!"bob".equals(reply.get("pid")) || !"q1".equals(reply.get("request_id"))) throw new AssertionError("query route");
            alice.abort();
            await(() -> first.state() == SessionState.WAITING);
            var fresh = open(http,root+"alice",token,new Peer(),101);
            await(() -> first.view().generation() > generation);
            var rotated = new NetworkConfig(true, conf.host(), port, NetworkConfig.generateToken(), 10, 30, 2, 60);
            listener.configure(rotated);
            for (var session : sessions.values()) {
                session.configure(rotated);
                session.reconnectNow();
            }
            await(() -> listener.status().startsWith("监听中"));
            open(http,root+"alice",token,new Peer(),401);
            var updated = open(http,root+"alice",rotated.serverToken(),new Peer(),101);
            await(() -> first.state() == SessionState.ONLINE);
            listener.configure(NetworkConfig.disabled());
            first.configure(NetworkConfig.disabled());
            first.reconnectNow();
            if (first.state() != SessionState.DISABLED) throw new AssertionError("listener still enabled");
            listener.configure(rotated);
            first.configure(rotated);
            await(() -> listener.status().startsWith("监听中"));
            open(http,root+"alice",rotated.serverToken(),new Peer(),101).abort();
            updated.abort();
            fresh.abort();
            bob.abort();
        } finally {
            sessions.values().forEach(BridgeSession::stop);
            pool.shutdownNow();
            http.shutdownNow();
        }
    }
}
