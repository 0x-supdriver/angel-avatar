package com.angelavatar.mods.bridge.telemetry;

import java.util.Map;

import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.config.CollectorPolicy;
import com.angelavatar.mods.entity.AngelFakePlayer;

/** 每个连接独立限频。interval 控制世界扫描，查询不占用主动同步周期。 */
final class EntitySync {
    private final StateSync.Channel channel = new StateSync.Channel();
    private CollectorPolicy policy;
    private long nextScan;

    boolean due(long tick, CollectorPolicy current) {
        if (!current.equals(policy)) {
            policy = current;
            nextScan = tick;

        }
        if (tick < nextScan) return false;
        boolean ready = channel.ready(tick, current, false);
        nextScan = tick + current.intervalTicks();
        return ready;
    }

    void tick(AngelFakePlayer fake, long tick, CollectorPolicy current) {
        if (!due(tick, current)) return;
        var data = EntityCollector.collect(fake, Map.of());
        String reason = channel.evaluate(tick, data, false);
        if (reason != null) {
            channel.submitted(BridgeManager.sendStateReport(fake.getPlayerId(), "entities", reason, data));
        }
    }
}
