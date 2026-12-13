package com.angelavatar.mods.bridge.telemetry;

import java.util.Map;

import com.angelavatar.mods.config.CollectorPolicy;
import com.angelavatar.mods.config.TelemetryConfig;

public final class StateSyncTest {
    public static void run() {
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
        var slow = new CollectorPolicy(false, true, true, 1, 0.1);
        check(vitals, slow, 401, 1, false, "change");
        check(vitals, slow, 402, 2, false, null);
        check(vitals, slow, 403, 3, false, null);
        check(vitals, slow, 404, 4, false, "change");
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
