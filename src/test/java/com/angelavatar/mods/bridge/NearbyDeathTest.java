package com.angelavatar.mods.bridge;

import org.junit.jupiter.api.Test;
import static com.angelavatar.mods.bridge.GameEventForwarder.receivesNearbyDeath;
import static org.junit.jupiter.api.Assertions.*;

class NearbyDeathTest {
    @Test void includesBoundaryButExcludesKillerDeadAndOtherDimensions() {
        assertTrue(receivesNearbyDeath(true, true, false, 256));
        assertFalse(receivesNearbyDeath(true, true, false, 256.01));
        assertFalse(receivesNearbyDeath(true, true, true, 1));
        assertFalse(receivesNearbyDeath(false, true, false, 1));
        assertFalse(receivesNearbyDeath(true, false, false, 1));
    }
}
