package com.angelavatar.mods.bridge;

import com.angelavatar.mods.bridge.event.EventRegistry;
import com.angelavatar.mods.bridge.event.EventSignal;
import com.angelavatar.mods.bridge.telemetry.TelemetryIds;
import com.angelavatar.mods.vision.BlockSight.Ore;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** 服务端主线程持有，跨连接保留。按实际经过时间去重，不受游戏时间、TPS 或矿石种类变化影响。 */
final class OreSightings {
    private static final long WINDOW = TimeUnit.MINUTES.toNanos(5);
    private record Key(String avatar, String dimension, int x, int y, int z) {}
    private final LinkedHashMap<Key, Long> reported = new LinkedHashMap<>();

    void clear() {
        reported.clear();
    }

    void report(String avatar, String dimension, List<Ore> hits, int x, int y, int z, long now,
                Function<EventSignal, SendResult> send) {
        while (!reported.isEmpty() && now - reported.firstEntry().getValue() >= WINDOW) {
            reported.pollFirstEntry();
        }
        var fresh = new LinkedHashMap<Key, Ore>();
        for (var hit : hits) {
            var key = new Key(avatar, dimension, hit.x(), hit.y(), hit.z());
            if (!reported.containsKey(key)) fresh.putIfAbsent(key, hit);
        }
        if (fresh.isEmpty()) return;
        var signal = new EventSignal(EventRegistry.ORE_SPOTTED, dimension, () -> Map.of(
                "dim", TelemetryIds.strip(dimension),
                "ores", fresh.values().stream().map(hit -> Map.of(
                        "block", TelemetryIds.strip(hit.block()),
                        "dx", hit.x() - x, "dy", hit.y() - y, "dz", hit.z() - z)).toList()));
        if (send.apply(signal) == SendResult.ACCEPTED) {
            for (var key : fresh.keySet()) reported.put(key, now);
        }
    }
}
