package com.angelavatar.mods.bridge.telemetry;

import java.util.List;
import java.util.Map;

import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.bridge.event.EventPipeline;
import com.angelavatar.mods.bridge.event.AreaDetector;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;

/** 每代连接重新建立快照基线，采集逻辑与物理传输无关。 */
public final class TelemetryAdapter {
    public final long generation;
    private final AreaDetector areas = new AreaDetector();
    private final StateSync states = new StateSync();
    public final SightSync sight = new SightSync();
    public final EventPipeline events = new EventPipeline();
    private boolean initial = true;

    public TelemetryAdapter(long generation) { this.generation = generation; }
    public void markTeleported() { states.markTeleported(); sight.invalidate(); }

    public List<Map<String, Object>> damageNearby(AngelFakePlayer fake) {
        return states.entities.damageNearby(fake);
    }

    public void tick(AngelFakePlayer fake, long tick) {
        if (initial) {
            initial = false;
            String id = fake.getPlayerId();
            BridgeManager.notifyCapabilitiesChanged(id);
        }
        states.tick(fake, tick, AvatarConfig.telemetry);
        areas.tick(fake, tick, AvatarConfig.events);
        sight.refresh(fake, fake.level().getServer().getTickCount(), false);
    }
}
