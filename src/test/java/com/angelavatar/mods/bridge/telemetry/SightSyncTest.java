package com.angelavatar.mods.bridge.telemetry;

import com.angelavatar.mods.config.TelemetryConfig;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import static org.junit.jupiter.api.Assertions.*;

class SightSyncTest {
    @Test void coalescesRequestsWithoutShiftingCadence() {
        var sync = new SightSync();
        for (int t=1; t<=61; t++) {
            assertEquals(t%20 == 1 || t == 12, sync.due(t, t == 12 || t == 21));
            if (t%20 == 1 || t == 12) assertFalse(sync.due(t,true));
        }
    }

    @Test void yamlAndGuiPreserveLimits() {
        var cfg = TelemetryConfig.fromMap(Map.of("sight", Map.of("enabled", false, "focus_range", 14,
                "columns", 99, "fan_range", 8, "max_kinds", 3)));
        assertEquals(new TelemetryConfig.Sight(false,14,8,7,3),cfg.sight);
        assertEquals(cfg.sight,TelemetryConfig.fromMap(new Yaml().load(cfg.toYamlText())).toSnapshotDto().toConfig().sight);
    }
}
