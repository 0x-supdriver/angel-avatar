package com.angelavatar.mods.capability.modules;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MiningAndBridgeTest {
    @Test void noMinimumProgressForObsidianOrCancelledBreakSpeed() {
        var progress = new MiningProgress();
        Object obsidian = new Object();
        for (int i = 0; i < 67; i++) progress.advance(obsidian, 1f / 50 / 100);
        assertEquals(.0134f, progress.advance(obsidian, 0), 1e-6f);
        assertEquals(.0134f, progress.advance(obsidian, -1), 1e-6f);
        assertEquals(.1f, progress.advance(new Object(), .1f));
    }

    @Test void harvestTierWinsOverRawSpeed() {
        assertTrue(HandItemSwitcher.preferTool(true, 8, false, 12));
        assertFalse(HandItemSwitcher.preferTool(false, 12, true, 8));
        assertTrue(HandItemSwitcher.preferTool(true, 11, true, 9));
        assertFalse(HandItemSwitcher.preferTool(true, 9, true, 9));
        assertTrue(HandItemSwitcher.preferTool(false, 6, false, 1));
    }

    @Test void bridgeAimFromCrouchedEyeIntersectsTheOutsideFace() {
        var base = new BlockPos(-40,64,30);
        for (var face : Direction.Plane.HORIZONTAL) {
            var bridge = new BridgeStep(base.above(), base.above().relative(face));
            Vec3 eye = bridge.edge().add(0, 1.27, 0);
            float[] angles = bridge.aimAngles(eye.y);
            Vec3 ray = Vec3.directionFromRotation(angles[1], angles[0]);
            var hit = AABB.clip(List.of(new AABB(0,0,0,1,1,1)), eye, eye.add(ray.scale(4.5)), base);
            assertNotNull(hit);
            assertEquals(face, hit.getDirection());
            assertTrue(angles[1] > 75);
        }
    }

    @Test void bridgeRequiresThreeConsecutiveHitsOnExactOutsideFace() {
        var base = new BlockPos(13,64,-9);
        for (var face : Direction.Plane.HORIZONTAL) {
            var bridge = new BridgeStep(base.above(), base.above().relative(face));
            Vec3 point = Vec3.atCenterOf(base).add(face.getStepX() * .5, .15, face.getStepZ() * .5);
            var hit = new BlockHitResult(point, face, base, false);
            for (var invalid : new BlockHitResult[]{
                    hit.withDirection(Direction.UP), hit.withDirection(face.getOpposite()),
                    hit.withPosition(base.relative(face)), BlockHitResult.miss(point, face, base),
                    new BlockHitResult(point, face, base, true)}) {
                assertFalse(bridge.aimedAtSide(hit));
                assertFalse(bridge.aimedAtSide(hit));
                assertFalse(bridge.aimedAtSide(invalid));
            }
            assertFalse(bridge.aimedAtSide(hit));
            assertFalse(bridge.aimedAtSide(hit));
            assertTrue(bridge.aimedAtSide(hit));
        }
    }
}
