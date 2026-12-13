package com.angelavatar.mods.bridge.telemetry;

import java.util.List;
import java.util.Map;

import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.config.CollectorPolicy;
import com.angelavatar.mods.entity.AngelFakePlayer;

/** 每个连接独立限频。interval 控制世界扫描，查询不占用主动同步周期。 */
final class EntitySync {
    private final StateSync.Channel channel = new StateSync.Channel();
    private CollectorPolicy policy;
    private long nextScan;
    private EntityCollector.Snapshot latest;
    private long sampledAt;
    private int entityId;
    private Object dimension;

    void invalidate() { latest = null; }

    List<Map<String, Object>> damageNearby(AngelFakePlayer fake) {
        if (latest == null || fake.getId() != entityId || fake.level().dimension() != dimension) return List.of();
        long age = fake.level().getGameTime() - sampledAt;
        return age >= 0 && age <= 3 ? latest.damageNearby() : List.of();
    }

    boolean due(long tick, CollectorPolicy current) {
        if (!current.equals(policy)) {
            policy = current;
            nextScan = tick;
            invalidate();
        }
        if (tick < nextScan) return false;
        boolean ready = channel.ready(tick, current, false);
        nextScan = tick + current.intervalTicks();
        return ready;
    }

    void tick(AngelFakePlayer fake, long tick, CollectorPolicy current) {
        if (!due(tick, current)) return;
        latest = EntityCollector.collect(fake, Map.of());
        sampledAt = fake.level().getGameTime();
        entityId = fake.getId();
        dimension = fake.level().dimension();
        var data = latest.payload();
        String reason = channel.evaluate(tick, data, false);
        if (reason != null) {
            channel.submitted(BridgeManager.sendStateReport(fake.getPlayerId(), "entities", reason, data));
        }
    }
}
