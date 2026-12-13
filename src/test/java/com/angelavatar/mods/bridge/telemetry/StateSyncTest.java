package com.angelavatar.mods.bridge.telemetry;

import java.util.Map;

import com.angelavatar.mods.config.CollectorPolicy;
import com.angelavatar.mods.config.TelemetryConfig;

public final class StateSyncTest {
    public static void run() {
        testTaskResultLimits();
        testWorldEnvironment();
        var entities = new EntitySync();
        var legacy = TelemetryConfig.fromMap(Map.of("collectors", Map.of("entities",
                Map.of("queryable", true, "interval_seconds", 0.25))));
        if (legacy.toYamlText().contains("queryable") || legacy.policy("entities").intervalTicks() != 5)
            throw new AssertionError("旧查询开关应被丢弃，扫描周期保留");
        var policy = TelemetryConfig.DEFAULTS.policy("entities");
        for (int tick = 0; tick <= 60; tick++) {
            if (entities.due(tick, policy) != (tick % 3 == 0)) {
                throw new AssertionError("实体扫描频率错误 tick=" + tick);
            }
        }
        testScan();
        testRelativeMotion();
        var snapshot = new EntityCollector.Snapshot(16, java.util.List.of(
                Map.of("dist", 9.0), Map.of("dist", 8.0), Map.of("dist", 4.0),
                Map.of("dist", 5.0), Map.of("dist", 2.0), Map.of("dist", 3.0),
                Map.of("dist", 1.0, "uuid", "target", "hp", 10.0)));
        var nearby = snapshot.damageNearby();
        if (nearby.size() != 5 || !nearby.getFirst().equals(Map.of("dist", 1.0, "uuid", "target"))
                || !nearby.getLast().get("dist").equals(5.0) || snapshot.entities().size() != 7)
            throw new AssertionError("受伤事件应只读取快照中最近的五个实体");
        if (!new EntityCollector.Snapshot(16, java.util.List.of(Map.of("dist", 8.1))).damageNearby().isEmpty())
            throw new AssertionError("受伤事件不应包含 8 格外的实体");
        var runtime = new StateSync.Channel();
        var tasks = TelemetryConfig.DEFAULTS.policy("runtime");
        check(runtime, tasks, 0, 1, false, "change");
        check(runtime, tasks, 1, 1, false, null);
        check(runtime, tasks, 2, 2, false, "change");
        check(runtime, tasks, 3, 3, false, "change");
        check(runtime, tasks, 500, 3, false, null);
        runtime.submitted(com.angelavatar.mods.bridge.SendResult.BACKPRESSURE);
        check(runtime, tasks, 501, 3, false, "change");
        var off = new CollectorPolicy(false, false, 1, 0);
        if (entities.due(62, off) || !entities.due(63, policy)) {
            throw new AssertionError("热重载应按开关重新建立实体基线");
        }
        var periodic = new StateSync.Channel();
        check(periodic, policy, 0, 1, false, "periodic");
        check(periodic, policy, 3, 1, false, "periodic");
        check(periodic, policy, 6, 0, false, "periodic");
        policy = new CollectorPolicy(false, true, 0.15, 0);
        var changed = new StateSync.Channel();
        check(changed, policy, 0, 1, false, "change");
        check(changed, policy, 3, 1, false, null);
        check(changed, policy, 6, 0, false, "change");
        changed.submitted(com.angelavatar.mods.bridge.SendResult.BACKPRESSURE);
        check(changed, policy, 9, 0, false, "change");
        var pose = new StateSync.Channel();
        var vitals = new StateSync.Channel();
        for (int t = 0; t <= 400; t++) {
            if (t % 2 == 0) {
                String expected = t % 400 == 0 ? "periodic" : t == 2 ? "change" : null;
                check(pose, TelemetryConfig.DEFAULTS.policy("pose"), t, Math.min(t, 2), false, expected);
            }
            check(vitals, TelemetryConfig.DEFAULTS.policy("vitals"), t, t, false, "change");
        }
        check(pose, TelemetryConfig.DEFAULTS.policy("pose"), 401, 2, true, "change");
        var slow = new CollectorPolicy(false, true, 1, 0.1);
        check(vitals, slow, 401, 1, false, "change");
        check(vitals, slow, 402, 2, false, null);
        check(vitals, slow, 403, 3, false, null);
        check(vitals, slow, 404, 4, false, "change");
    }

    private static void testTaskResultLimits() {
        var clock = new java.util.concurrent.atomic.AtomicLong();
        var box = new TaskResultOutbox(clock::get);
        for (int i = 0; i < 10; i++) box.add(Map.of("task_id", "t" + i));
        box.add(Map.of("task_id", "t0"));
        clock.incrementAndGet();
        box.add(Map.of("task_id", "t10"));
        if (box.size() != 10) throw new AssertionError("待确认任务最多 10 条");
        var sent = new java.util.ArrayList<Object>();
        for (int i = 0; i < 3; i++) {
            box.flush(i, 1, data -> {
                sent.add(data.get("task_id"));
                return com.angelavatar.mods.bridge.SendResult.ACCEPTED;
            });
        }
        if (sent.size() != 10 || !"t1".equals(sent.getFirst()) || !"t10".equals(sent.getLast()))
            throw new AssertionError("重复入队不能改变淘汰顺序 " + sent);
        long ttl = java.util.concurrent.TimeUnit.MINUTES.toNanos(5);
        clock.set(ttl - 1);
        box.flush(3, 2, data -> com.angelavatar.mods.bridge.SendResult.ACCEPTED);
        if (box.size() != 10) throw new AssertionError("未到期不能清理");
        clock.set(ttl);
        if (box.acknowledge("t1", 2) || box.size() != 1)
            throw new AssertionError("重连不续期，到期 ACK 无效");
        clock.incrementAndGet();
        box.flush(4, 3, data -> { throw new AssertionError("到期不可重发"); });
        if (box.size() != 0) throw new AssertionError("到期应清空");
        box.add(Map.of("task_id", "offline"));
        clock.addAndGet(ttl);
        if (box.size() != 0) throw new AssertionError("未发送记录也应过期");
    }

    private static void testRelativeMotion() {
        var info = new java.util.HashMap<String, Object>();
        EntityCollector.relativeMotion(info, 3, 4, -0.7, 0.12345, -0.1, 143.13);
        assertMotion(info, -0.5, 0.5, 0.123, 0);
        EntityCollector.relativeMotion(info, 0, -5, -1, 0, -2, 540);
        assertMotion(info, 2, -1, 0, -180);
        EntityCollector.relativeMotion(info, -1, 0, 0, 0, 0, -460);
        assertMotion(info, 0, 0, 0, -10);
        info.clear();
        EntityCollector.relativeMotion(info, 0, 0, 1, -0.2, 1, 0);
        if (!info.equals(Map.of("vertical_speed", -0.2))) throw new AssertionError(info);
    }

    private static void assertMotion(Map<String, Object> info, double radial, double tangent,
                                     double vertical, double facing) {
        if (!info.equals(Map.of("radial_speed", radial, "tangential_speed", tangent,
                "vertical_speed", vertical, "facing_deg", facing))) throw new AssertionError(info);
    }

    private static void testScan() {
        if (EntityChannel.classifyType(com.angelavatar.mods.entity.AngelFakePlayer.class) != EntityChannel.FAKE_PLAYER
                || EntityChannel.classifyType(net.minecraft.server.level.ServerPlayer.class) != EntityChannel.PLAYER
                || EntityChannel.classifyType(net.minecraft.world.entity.ExperienceOrb.class) != null) {
            throw new AssertionError("实体白名单或继承优先级错误");
        }
        for (int limit : new int[]{1, 3, 24}) {
            var bucket = new java.util.ArrayList<EntityReporter.Scored>();
            var distances = new java.util.Random(42).ints(1000, 0, 500).toArray();
            for (int d : distances) {
                EntityReporter.offer(bucket, null, d, limit);
                if (bucket.size() > limit) throw new AssertionError("候选桶超额");
            }
            java.util.Arrays.sort(distances);
            for (int i = 0; i < limit; i++) {
                if (bucket.get(i).distSq() != distances[i]) throw new AssertionError("漏选近处实体");
            }
        }
    }

    private static void testWorldEnvironment() {
        var channel = new StateSync.Channel();
        var policy = TelemetryConfig.DEFAULTS.policy("world_env");
        for (int t = 0; t <= 40; t++) {
            var sample = new TelemetryCollectors.Environment(t < 3, t >= 7, t >= 9,
                    t < 15 ? "plains" : "forest");
            String expected = switch (t) {
                case 0, 20, 40 -> "periodic";
                case 3, 7, 9, 15 -> "change";
                default -> null;
            };
            String actual = channel.ready(t, policy, false) ? channel.evaluate(t, sample, false) : null;
            if (!java.util.Objects.equals(actual, expected)) {
                throw new AssertionError("world_env tick=" + t + " expected=" + expected + " actual=" + actual);
            }
        }
    }

    private static void check(StateSync.Channel channel, CollectorPolicy policy, int tick, int value,
                              boolean force, String expected) {
        String result = channel.ready(tick, policy, force)
                ? channel.evaluate(tick, Map.of("value", value), force) : null;
        if (!java.util.Objects.equals(expected, result)) {
            throw new AssertionError("tick=" + tick + " expected=" + expected + " actual=" + result);
        }
    }
}
