package com.angelavatar.mods.bridge.event;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static com.angelavatar.mods.bridge.event.AreaTransitions.Terrain.*;
import static org.junit.jupiter.api.Assertions.*;

class AreaTransitionsTest {
    private final AreaTransitions tracker = new AreaTransitions();
    private static final String DIM = "overworld";
    private static final AreaTransitions.Site A = new AreaTransitions.Site("village_plains", 1);
    private static final AreaTransitions.Site B = new AreaTransitions.Site("example:fort", 2);

    @Test void lightAndCoverBoundaries() {
        assertEquals(SURFACE, AreaDetector.classify(12, 16, () -> fail()));
        assertEquals(SURFACE, AreaDetector.classify(0, 2, () -> fail()));
        assertEquals(UNCERTAIN, AreaDetector.classify(5, 8, () -> fail()));
        assertEquals(UNCERTAIN, AreaDetector.classify(0, 7, () -> fail()));
        assertEquals(UNCERTAIN, AreaDetector.classify(0, 20, () -> false));
        assertEquals(CAVE, AreaDetector.classify(4, 8, () -> true));
    }

    @Test void caveMouthInterruptsConfirmationAndBothDirectionsAreReportedOnce() {
        assertNull(tracker.environment(DIM, SURFACE));
        assertNull(tracker.environment(DIM, CAVE));
        assertNull(tracker.environment(DIM, UNCERTAIN));
        assertNull(tracker.environment(DIM, CAVE));
        var enter = tracker.environment(DIM, CAVE);
        assertEquals(EventRegistry.ENVIRONMENT_CHANGED, enter.type);
        assertEquals(Map.of("dim", DIM, "from", "surface", "to", "cave"), enter.payload());
        assertNull(tracker.environment(DIM, CAVE));
        assertNull(tracker.environment(DIM, SURFACE));
        assertEquals(Map.of("dim", DIM, "from", "cave", "to", "surface"),
                tracker.environment(DIM, SURFACE).payload());
    }

    @Test void overlappingStructuresAndDifferentInstances() {
        assertFalse(AreaDetector.large(31, 31));
        assertTrue(AreaDetector.large(32, 8));
        assertTrue(AreaDetector.large(8, 32));
        assertNull(tracker.structures(DIM, Set.of(A)));
        assertNull(tracker.structures(DIM, Set.of(A, B)));
        var enter = tracker.structures(DIM, Set.of(A, B));
        assertEquals(EventRegistry.STRUCTURE_CHANGED, enter.type);
        assertEquals(Map.of("dim", DIM, "entered", List.of(B.id()), "exited", List.of()), enter.payload());
        var next = Set.of(new AreaTransitions.Site(A.id(), 3));
        assertNull(tracker.structures(DIM, next));
        var change = tracker.structures(DIM, next);
        assertEquals(List.of(A.id()), change.payload().get("entered"));
        assertEquals(List.of(B.id(), A.id()), change.payload().get("exited"));
        assertNull(tracker.structures(DIM, Set.of()));
        assertEquals(List.of(A.id()), tracker.structures(DIM, Set.of()).payload().get("exited"));
    }

    @Test void resetAndReenableStartSilently() {
        tracker.structures(DIM, Set.of(A));
        tracker.environment(DIM, CAVE);
        tracker.reset();
        for (int i = 0; i < 2; i++) {
            assertNull(tracker.structures("the_nether", Set.of(B)));
            assertNull(tracker.environment("example:dim", SURFACE));
        }
        tracker.structures(DIM, null);
        tracker.environment(DIM, null);
        assertNull(tracker.structures(DIM, Set.of()));
        assertNull(tracker.environment(DIM, CAVE));
    }
}
