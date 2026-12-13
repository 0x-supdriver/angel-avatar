package com.angelavatar.mods.bridge.telemetry;

import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;

/** 每代连接重新建立快照基线，采集逻辑与物理传输无关。 */
public final class TelemetryAdapter {
    public final long generation;
    private final StateSync states = new StateSync();
    private final SightPlayerEvent sight = new SightPlayerEvent();
    private boolean initial = true;

    public TelemetryAdapter(long generation) { this.generation = generation; }
    public void markTeleported() { states.markTeleported(); }

    public void tick(AngelFakePlayer fake, long tick) {
        if (initial) {
            initial = false;
            String id = fake.getPlayerId();
            BridgeManager.notifyCapabilitiesChanged(id);
            BridgeManager.sendStateReport(id, "runtime", "delta",
                    fake.getCapabilitySet().exportRuntimeStateForModel(fake.level().getGameTime(), true));
        }
        states.tick(fake, tick, AvatarConfig.telemetry);
        sight.tick(fake, tick, AvatarConfig.telemetry);
    }
}
