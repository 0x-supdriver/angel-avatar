package com.angelavatar.mods.bridge;

import com.angelavatar.mods.bridge.event.EventPipeline;
import com.angelavatar.mods.bridge.event.EventSignal;
import com.angelavatar.mods.config.EventConfig;
import com.angelavatar.mods.vision.BlockSight.Ore;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OreSightingsTest {
    private static final String WORLD = "minecraft:overworld";
    private static final Ore DIAMOND = new Ore("minecraft:deepslate_diamond_ore", -2, 12, 0);
    private static final Ore GOLD = new Ore("example:gold_ore", -2, 12, 1);
    private final OreSightings sightings = new OreSightings();
    private EventSignal last;

    private boolean report(String avatar, String dimension, long seconds, Ore... hits) {
        last = null;
        sightings.report(avatar, dimension, List.of(hits), 1, 10, -3, TimeUnit.SECONDS.toNanos(seconds), signal -> {
            last = signal;
            return SendResult.ACCEPTED;
        });
        return last != null;
    }

    private void checkPayload(List<Map<String, Object>> ores) {
        assertEquals(SendResult.ACCEPTED, new EventPipeline().submit(last, 1, EventConfig.DEFAULTS, (name, data) -> {
            assertEquals("ore_spotted", name);
            assertEquals(Map.of("dim", "overworld", "ores", ores), data);
            return SendResult.ACCEPTED;
        }));
    }

    @Test void mergesRaysAndFiltersOnlyPreviouslyAcceptedPositions() {
        assertTrue(report("a", WORLD, 0, DIAMOND, DIAMOND));
        checkPayload(List.of(Map.of("block", "deepslate_diamond_ore", "dx", -3, "dy", 2, "dz", 3)));
        assertTrue(report("a", WORLD, 1, DIAMOND, GOLD, GOLD));
        checkPayload(List.of(Map.of("block", "example:gold_ore", "dx", -3, "dy", 2, "dz", 4)));
        assertFalse(report("a", WORLD, 299, new Ore("minecraft:iron_ore", -2, 12, 0)));
        assertTrue(report("a", WORLD, 300, DIAMOND));
        assertFalse(report("a", WORLD, 300, GOLD));
    }

    @Test void perAvatarAndDimensionAndNoEvictionAt256() {
        assertTrue(report("a", WORLD, 0, DIAMOND));
        assertTrue(report("b", WORLD, 0, DIAMOND));
        assertTrue(report("a", "minecraft:the_nether", 0, DIAMOND));
        for (int i = 0; i < 300; i++) assertTrue(report("a", WORLD, 1, new Ore("minecraft:iron_ore", i, 12, 0)));
        assertFalse(report("a", WORLD, 2, DIAMOND));
    }

    @Test void rejectedSubmissionsDoNotConsumeWindow() {
        for (var result : List.of(SendResult.FILTERED, SendResult.OFFLINE, SendResult.BACKPRESSURE)) {
            sightings.report("a", WORLD, List.of(DIAMOND), 0, 0, 0, 0, signal -> result);
        }
        assertTrue(report("a", WORLD, 1, DIAMOND));
    }
}
