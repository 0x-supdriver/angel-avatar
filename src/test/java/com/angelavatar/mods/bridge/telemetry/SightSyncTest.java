package com.angelavatar.mods.bridge.telemetry;

import com.angelavatar.mods.config.TelemetryConfig;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import static com.angelavatar.mods.bridge.telemetry.SightSync.Step.*;
import static org.junit.jupiter.api.Assertions.*;

class SightSyncTest {
    @Test void samplesTwiceAndReportsOnceEvenWithEventsEveryTick() {
        var sync = new SightSync();
        for (int t = 1; t <= 61; t++) {
            var expected = t % 20 == 1 ? SAMPLE_AND_REPORT : t % 10 == 1 ? SAMPLE : CACHED;
            assertEquals(expected, sync.step(t, false));
            assertEquals(CACHED, sync.step(t, false));
        }
    }

    @Test void actionDoesNotShiftEitherClockOrDuplicateTheSample() {
        var sync = new SightSync();
        assertEquals(SAMPLE_AND_REPORT, sync.step(0, false));
        assertEquals(SAMPLE_AND_REPORT, sync.step(6, true));
        assertEquals(CACHED, sync.step(6, false));
        assertEquals(SAMPLE, sync.step(10, false));
        assertEquals(REPORT, sync.step(10, true));
        assertEquals(CACHED, sync.step(10, true));
        assertEquals(SAMPLE_AND_REPORT, sync.step(20, true));
        assertEquals(CACHED, sync.step(20, false));
    }

    @Test void teleportDropsOldViewWithoutExtraReport() {
        var sync = new SightSync();
        assertEquals(SAMPLE_AND_REPORT, sync.step(0, false));
        sync.invalidate();
        assertEquals(SAMPLE, sync.step(5, false));
        assertEquals(SAMPLE_AND_REPORT, sync.step(20, false));
    }

    @Test void yamlAndGuiPreserveLimits() {
        var cfg = TelemetryConfig.fromMap(Map.of("sight", Map.of("enabled", false, "focus_range", 14,
                "columns", 99, "fan_range", 8, "max_kinds", 3)));
        assertEquals(new TelemetryConfig.Sight(false,14,8,7,3),cfg.sight);
        assertEquals(cfg.sight,TelemetryConfig.fromMap(new Yaml().load(cfg.toYamlText())).toSnapshotDto().toConfig().sight);
    }
}
