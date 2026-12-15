package com.angelavatar.mods.bridge.event;

import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import com.angelavatar.mods.bridge.SendResult;
import com.angelavatar.mods.bridge.dispatch.OutboundDispatcher;
import com.angelavatar.mods.bridge.protocol.BridgeEnvelope;
import com.angelavatar.mods.bridge.transport.BridgeTransport;
import com.angelavatar.mods.config.EventConfig;
import com.angelavatar.mods.config.TelemetryConfig;

import static com.angelavatar.mods.bridge.event.EventRegistry.*;
import static com.angelavatar.mods.bridge.SendResult.*;

public final class EventPipelineTest {
    public static void run() throws Exception {
        check(EventRegistry.find("sight_player") == null
                && !TelemetryConfig.DEFAULTS.collectors().containsKey("sight_player"), "已删除视野入口");
        check(resolve("chat", Map.of("channel", "team")) == CHAT_TEAM, "聊天子类");
        check(resolve("chat", Map.of("channel", "chatroom")) == CHAT_ROOM, "临时聊天室独立注册");
        check(resolve("chat", Map.of("debug", true)) == CHAT_DEBUG, "调试聊天");
        var config = EventConfig.parse(Map.of("normal_per_second", 1));
        var pipeline = new EventPipeline();
        var builds = new AtomicInteger();
        var join = new EventSignal(JOIN, "alice", () -> Map.of("count", builds.incrementAndGet()));
        check(pipeline.submit(join, 1, config, (name, data) -> BACKPRESSURE) == BACKPRESSURE, "传递背压");
        check(submit(pipeline, join, 1, config) == ACCEPTED, "未接管不扣额度");
        check(submit(new EventPipeline(), join, 1, config) == ACCEPTED && builds.get() == 1, "广播共用数据，限额隔离");
        var leave = new EventSignal(LEAVE, "alice", () -> Map.of("count", builds.incrementAndGet()));
        check(submit(pipeline, leave, 20, config) == FILTERED && builds.get() == 1, "限流前不构造载荷");
        for (var type : EventRegistry.values()) {
            if (type.group == Group.CHAT || type == DEATH || type == TASK_FINISHED) {
                check(submit(pipeline, EventSignal.of(type, Map.of()), 20, config) == ACCEPTED, type.key);
            }
        }
        var damage = EventSignal.of(DAMAGE, Map.of());
        check(submit(pipeline, damage, 20, config) == ACCEPTED, "受伤独立冷却");
        check(submit(pipeline, leave, 21, config) == ACCEPTED, "滑动窗口边界");
        check(submit(pipeline, damage, 29, config) == FILTERED, "受伤冷却中");
        check(submit(pipeline, damage, 30, config) == ACCEPTED, "冷却结束");
        var crouch = new EventSignal(PLAYER_CROUCH_SPAM, "alice", Map::of);
        check(submit(pipeline, crouch, 42, config) == ACCEPTED, "蹲起");
        check(submit(pipeline, crouch, 141, config) == FILTERED, "同玩家去重");
        check(submit(pipeline, new EventSignal(PLAYER_CROUCH_SPAM, "bob", Map::of), 141, config) == ACCEPTED, "不同玩家");
        testReload();
        testWriter();
    }

    private static SendResult submit(EventPipeline pipeline, EventSignal event, long tick, EventConfig config) {
        return pipeline.submit(event, tick, config, (name, data) -> {
            if (event.type.group == Group.CHAT) check("chat".equals(name), "聊天协议");
            return ACCEPTED;
        });
    }

    private static void testReload() throws Exception {
        var dir = Files.createTempDirectory("angel-events");
        var file = dir.resolve("events.yml");
        try {
            var original = EventConfig.load(file, EventConfig.DEFAULTS);
            check(EventConfig.load(file, original).equals(original), "自动生成配置可读");
            for (String template : java.util.List.of("common", "debug")) {
                var path = java.nio.file.Path.of("template", template, "events.yml");
                check(Files.readString(path).equals(EventConfig.defaultYaml()), "模板需与事件注册表一致 " + template);
            }
            Files.writeString(file, "events:\n  chat.debug: {enabled: false}\n");
            var loaded = EventConfig.load(file, original);
            var pipeline = new EventPipeline();
            var signal = EventSignal.of(CHAT_DEBUG, Map.of());
            check(submit(pipeline, signal, 1, loaded) == FILTERED, "按子类禁用");
            check(submit(pipeline, signal, 2, original) == ACCEPTED, "重载立即生效");
            Files.writeString(file, "events:\n  damage: {cooldown_ticks: -1}\n");
            check(EventConfig.load(file, loaded) == loaded, "错误配置保留旧策略");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    private static void testWriter() {
        var work = new ArrayDeque<Runnable>();
        var sent = new ArrayList<Object>();
        var socket = new BridgeTransport() {
            public CompletableFuture<Void> send(String text) {
                sent.add(BridgeEnvelope.parse(text).payload().get("event"));
                return CompletableFuture.completedFuture(null);
            }
            public void close() {}
        };
        var writer = new OutboundDispatcher(work::add, socket, () -> { throw new AssertionError(); });
        var game = BridgeEnvelope.c2s("event", Map.of("event", "join"));
        var chat = BridgeEnvelope.c2s("event", Map.of("event", "chat"));
        for (int i = 0; i < 224; i++) check(writer.offer(game) == ACCEPTED, "普通事件入队");
        check(writer.offer(game) == BACKPRESSURE, "聊天预留空间");
        for (int i = 0; i < 32; i++) check(writer.offer(chat) == ACCEPTED, "聊天入队");
        check(writer.offer(chat) == BACKPRESSURE, "事件容量不扩张");
        while (!work.isEmpty()) work.remove().run();
        check(sent.size() == 256 && sent.get(31).equals("chat") && sent.get(32).equals("join"), "聊天优先");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
