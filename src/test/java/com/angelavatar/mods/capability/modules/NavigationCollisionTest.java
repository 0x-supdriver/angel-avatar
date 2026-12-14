package com.angelavatar.mods.capability.modules;

import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NavigationCollisionTest {
    private static final AABB PLAYER = new AABB(0.1, 0, 0.2, 0.7, 1.8, 0.8);
    private static final AABB STEP = new AABB(1, 0, 0, 2, 1, 1);

    @Test
    void longStraightRouteIncludesOffsetGates() {
        // 起终点同轴相距 25 格，前后两墙分别要求先向负方向、再向正方向绕行。
        int pad = LocalAStarPathfinder.HORIZONTAL_PADDING;
        assertEquals(16, pad);
        int width = 2 * pad + 1;
        byte[] cells = new byte[26 * width * 5];
        var grid = new LocalAStarPathfinder.VoxelGrid(0, 0, -pad, 26, 5, width, cells);
        for (int z = -pad; z <= pad; z++) {
            for (int x = 0; x <= 25; x++) {
                cells[grid.indexOf(x, 0, z)] = LocalAStarPathfinder.CELL_SOLID;
            }
            for (int y = 1; y <= 3; y++) {
                if (z < -11 || z > -9) cells[grid.indexOf(4, y, z)] = LocalAStarPathfinder.CELL_SOLID;
                if (z < 8 || z > 10) cells[grid.indexOf(21, y, z)] = LocalAStarPathfinder.CELL_SOLID;
            }
        }
        var path = LocalAStarPathfinder.findGridPathBounded(grid, 0, 1, 0, 25, 1, 0, 3, false, 2500);
        assertTrue(path.stream().anyMatch(p -> p.x() == 4 && p.z() <= -9));
        assertTrue(path.stream().anyMatch(p -> p.x() == 21 && p.z() >= 8));
        assertTrue(path.getLast().x() >= 24);
    }

    @Test
    void jumpOnlyWhenEnteringStep() {
        assertFalse(GameInteractionHelper.needsStepJump(PLAYER, 0.215, 0, 0.6, STEP::intersects));
        var edge = PLAYER.move(0.3, 0, 0);
        assertTrue(GameInteractionHelper.needsStepJump(edge, 0.08, 0, 0.6, STEP::intersects));
        var slab = new AABB(1, 0, 0, 2, 0.5, 1);
        assertFalse(GameInteractionHelper.needsStepJump(edge, 0.215, 0, 0.6, slab::intersects));
        var ceiling = new AABB(0, 2, 0, 1, 3, 1);
        assertFalse(GameInteractionHelper.needsStepJump(edge, 0.215, 0, 0.6,
                box -> STEP.intersects(box) || ceiling.intersects(box)));
    }

    @Test
    void slideBesideFenceWithoutJumping() {
        var fence = new AABB(0.375, 0, 0, 0.625, 1.5, 1);
        // 中心在栅栏同格，右边缘刚好接触碰撞面。
        var beside = new AABB(-0.225, 0, 0.2, 0.375, 1.8, 0.8);
        assertFalse(GameInteractionHelper.needsStepJump(beside, 0, 0.215, 0.6, fence::intersects));
        assertFalse(GameInteractionHelper.needsStepJump(beside, 0.15, 0.15, 0.6, fence::intersects));
    }

    @Test
    void keepUpperWaypointDuringAscent() {
        assertFalse(LocalAStarPathfinder.reachedWaypoint(0.3, 0.35, 1));
        assertFalse(LocalAStarPathfinder.reachedWaypoint(0.3, 0.35, 0.58));
        assertTrue(LocalAStarPathfinder.reachedWaypoint(0.3, 0.35, 0));
    }
}
