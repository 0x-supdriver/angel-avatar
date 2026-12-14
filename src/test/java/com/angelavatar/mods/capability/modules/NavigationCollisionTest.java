package com.angelavatar.mods.capability.modules;

import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.angelavatar.mods.capability.modules.LocalAStarPathfinder.*;
import static org.junit.jupiter.api.Assertions.*;

class NavigationCollisionTest {
    private static final AABB PLAYER = new AABB(0.1, 0, 0.2, 0.7, 1.8, 0.8);
    private static final AABB STEP = new AABB(1, 0, 0, 2, 1, 1);

    private static LocalAStarPathfinder.VoxelGrid heightSnapshot(boolean ladder, boolean cliff) {
        byte[] cells = new byte[21 * 11 * 21];
        var grid = new LocalAStarPathfinder.VoxelGrid(-10, -5, -10, 21, 11, 21, cells);
        for (int x = -10; x <= 10; x++) {
            for (int z = -10; z <= 10; z++) {
                if (cliff && x > 0) continue;
                for (int y = -5; y < 0; y++) {
                    cells[grid.indexOf(x, y, z)] = LocalAStarPathfinder.CELL_SOLID;
                }
            }
        }
        if (ladder) {
            for (int y = 0; y <= 5; y++) {
                cells[grid.indexOf(0, y, 0)] = LocalAStarPathfinder.CELL_CLIMBABLE;
            }
        }
        return grid;
    }

    @Test
    void flatGroundKeepsSnapshotWithoutReadingMoreCells() {
        var flat = heightSnapshot(false, false);
        assertSame(flat, LocalAStarPathfinder.expandHeight(flat, 0, 0, 0, -64, 319,
                (x, y, z) -> fail("平地无需补采")));
    }

    @Test
    void ladderExtendsOnlyLocalSquareAndIncludesHeadroom() {
        var grid = LocalAStarPathfinder.expandHeight(heightSnapshot(true, false), 0, 0, 0, -64, 319,
                (x, y, z) -> {
                    assertTrue(Math.abs(x) <= 8 && Math.abs(z) <= 8);
                    assertTrue(y >= -9 && y <= 9 && Math.abs(y) > 5);
                    return x == 0 && z == 0 && y > 0 && y <= 8
                            ? LocalAStarPathfinder.CELL_CLIMBABLE : LocalAStarPathfinder.CELL_OPEN;
                });
        assertEquals(LocalAStarPathfinder.CELL_CLIMBABLE, grid.get(0, 5, 0));
        assertTrue(grid.isStandable(0, 8, 0));
        assertTrue(grid.isPassable(-8, 9, 8));
        assertFalse(grid.isPassable(9, 6, 0));
        assertFalse(grid.isPassable(0, -6, -9));
        assertTrue(grid.isPassable(9, 5, 0));
    }

    @Test
    void sixBlockLadderNeedsTheExtraHeadroomToCross() {
        // 05 关剖面：脚部 Y65，铜墙顶面 Y71，初始快照恰好缺少 Y72。
        byte[] cells = new byte[10 * 12];
        var grid = new LocalAStarPathfinder.VoxelGrid(0, 60, 0, 10, 12, 1, cells);
        for (int x = 0; x < 10; x++) {
            for (int y = 60; y <= 64; y++) {
                cells[grid.indexOf(x, y, 0)] = LocalAStarPathfinder.CELL_SOLID;
            }
        }
        for (int y = 65; y < 71; y++) {
            cells[grid.indexOf(2, y, 0)] = LocalAStarPathfinder.CELL_CLIMBABLE;
            cells[grid.indexOf(3, y, 0)] = LocalAStarPathfinder.CELL_SOLID;
            cells[grid.indexOf(4, y, 0)] = LocalAStarPathfinder.CELL_CLIMBABLE;
        }
        var initial = LocalAStarPathfinder.findGridPathBounded(grid, 1, 65, 0, 9, 65, 0, 3, false, 2500);
        assertTrue(initial.stream().noneMatch(p -> p.x() >= 3));
        var expanded = LocalAStarPathfinder.expandHeight(grid, 2, 65, 0, -64, 319,
                (x, y, z) -> y < 60 ? LocalAStarPathfinder.CELL_SOLID : LocalAStarPathfinder.CELL_OPEN);
        var path = LocalAStarPathfinder.findGridPathBounded(expanded, 2, 65, 0, 9, 65, 0, 3, false, 2500);
        assertTrue(path.contains(new LocalAStarPathfinder.GridPoint(3, 71, 0)));
        assertTrue(path.getLast().x() >= 8);
    }

    // 原版 maze_11.mcfunction 的碰撞地形。梯子东侧第一阶顶面 Y57，承重块 Y56。
    private static byte deepPitCell(int x, int y, int z) {
        if (x >= 156 && x <= 165 && z >= 111 && z <= 113 && y >= 55 && y <= 64) {
            if (x == 156) return CELL_CLIMBABLE;
            return y <= x - 101 ? CELL_SOLID : CELL_OPEN;
        }
        if (y <= 64) return CELL_SOLID;
        if (y <= 71 && (x == 144 || x == 175 || z == 96 || z == 127)) return CELL_SOLID;
        if (y <= 67 && ((x == 151 && (z < 101 || z > 103))
                || (x == 168 && (z < 120 || z > 122)))) return CELL_SOLID;
        if (y <= 72 && ((x >= 154 && x <= 166 && (z == 110 || z == 114))
                || (x == 160 && (z <= 110 || z >= 114)))) return CELL_SOLID;
        return CELL_OPEN;
    }

    @Test
    void retryFromMaze11CornerDescendsLadderAndReachesExit() {
        byte[] cells = new byte[46 * 12 * 36];
        var grid = new VoxelGrid(143, 60, 93, 46, 12, 36, cells);
        for (int y = 60; y <= 71; y++) {
            for (int z = 93; z <= 128; z++) {
                for (int x = 143; x <= 188; x++) {
                    cells[grid.indexOf(x, y, z)] = deepPitCell(x, y, z);
                }
            }
        }
        var expanded = expandHeight(grid, 159, 65, 109, -64, 319, NavigationCollisionTest::deepPitCell);
        var path = findGridPathBounded(expanded, 159, 65, 109, 172, 65, 112, 3, false, 2500);
        assertTrue(path.stream().anyMatch(p -> p.x() == 157 && p.y() == 57), path::toString);
        assertTrue(path.getLast().x() >= 171 && path.getLast().y() == 65, path::toString);
    }

    @Test
    void cliffIncludesSupportBelowEighthBlock() {
        var grid = LocalAStarPathfinder.expandHeight(heightSnapshot(false, true), 0, 0, 0, -64, 319,
                (x, y, z) -> x == 1 && y == -8 ? LocalAStarPathfinder.CELL_WATER : LocalAStarPathfinder.CELL_OPEN);
        assertEquals(LocalAStarPathfinder.CELL_WATER, grid.get(1, -8, 0));
        assertEquals(CELL_OPEN, grid.get(1, -9, 0));
        assertFalse(grid.isStandable(2, -8, 0), "额外采到空气仍不能落脚");
        assertFalse(grid.inBounds(1, -10, 0));
    }

    @Test
    void heightExpansionRespectsWorldLimits() {
        var grid = LocalAStarPathfinder.expandHeight(heightSnapshot(true, true), 0, 0, 0, -6, 7,
                (x, y, z) -> {
                    assertTrue(y >= -6 && y <= 7);
                    return LocalAStarPathfinder.CELL_OPEN;
                });
        assertEquals(-6, grid.minY);
        assertTrue(grid.inBounds(0, 7, 0));
    }

    private static List<LocalAStarPathfinder.GridPoint> dropIntoPool(byte fill) {
        // 高台脚底 y=7，池面格 y=2，落差 5 格；池底 y=0，对岸脚底 y=3。
        byte[] cells = new byte[8 * 11];
        var grid = new LocalAStarPathfinder.VoxelGrid(0, 0, 0, 8, 11, 1, cells);
        for (int x = 0; x < 8; x++) {
            int top = x == 0 ? 6 : 2;
            for (int y = 0; y <= top; y++) {
                cells[grid.indexOf(x, y, 0)] = x >= 1 && x <= 4 && y > 0
                        ? fill : LocalAStarPathfinder.CELL_SOLID;
            }
        }
        return LocalAStarPathfinder.findGridPathBounded(grid, 0, 7, 0, 7, 3, 0, 3, false, 100);
    }

    @Test
    void deepDropRequiresWaterAndCanSwimToBank() {
        var path = dropIntoPool(LocalAStarPathfinder.CELL_WATER);
        for (int x = 1; x <= 4; x++) {
            assertTrue(path.contains(new LocalAStarPathfinder.GridPoint(x, 2, 0)), "应沿水面格平游: " + path);
        }
        assertTrue(path.contains(new LocalAStarPathfinder.GridPoint(5, 3, 0)), "应能上岸: " + path);
        assertTrue(dropIntoPool(LocalAStarPathfinder.CELL_SOLID).isEmpty(), "干地不能缓冲超限落差");
        assertTrue(dropIntoPool(LocalAStarPathfinder.CELL_DANGER).isEmpty(), "不可落入岩浆");
    }

    @Test
    void closedFenceGateNeedsTwoBlocksOfClearance() {
        // 单行走廊，门两侧无法绕行。门上方先留空，独立验证门顶不能承重。
        byte[] cells = new byte[6 * 5];
        var grid = new LocalAStarPathfinder.VoxelGrid(0, 0, 0, 6, 5, 1, cells);
        for (int x = 0; x < 6; x++) {
            cells[grid.indexOf(x, 0, 0)] = LocalAStarPathfinder.CELL_SOLID;
        }
        cells[grid.indexOf(2, 1, 0)] = LocalAStarPathfinder.CELL_GATE_X;
        assertFalse(grid.isStandable(2, 2, 0));

        cells[grid.indexOf(2, 3, 0)] = LocalAStarPathfinder.CELL_SOLID;
        var through = LocalAStarPathfinder.findGridPathBounded(grid, 0, 1, 0, 5, 1, 0, 3, false, 100);
        assertTrue(through.contains(new LocalAStarPathfinder.GridPoint(2, 1, 0)));
        assertTrue(through.getLast().x() >= 4);

        cells[grid.indexOf(2, 2, 0)] = LocalAStarPathfinder.CELL_SOLID;
        var blocked = LocalAStarPathfinder.findGridPathBounded(grid, 0, 1, 0, 5, 1, 0, 3, false, 100);
        assertTrue(blocked.stream().noneMatch(p -> p.x() >= 2));
    }

    private static List<LocalAStarPathfinder.GridPoint> acrossTrench(int landingX, int ceilingX) {
        // 单行地形，脚底 y=5，沟底超出安全下落 3 格的范围。
        byte[] cells = new byte[7 * 10];
        var grid = new LocalAStarPathfinder.VoxelGrid(0, 0, 0, 7, 10, 1, cells);
        for (int x = 0; x < 7; x++) {
            int top = x <= 1 || x >= landingX ? 4 : 0;
            for (int y = 0; y <= top; y++) {
                cells[grid.indexOf(x, y, 0)] = LocalAStarPathfinder.CELL_SOLID;
            }
        }
        if (ceilingX >= 0) cells[grid.indexOf(ceilingX, 8, 0)] = LocalAStarPathfinder.CELL_SOLID;
        return LocalAStarPathfinder.findGridPathBounded(grid, 1, 5, 0, landingX, 5, 0, 3, false, 100);
    }

    @Test
    void jumpAcrossTwoBlockTrench() {
        assertEquals(List.of(new LocalAStarPathfinder.GridPoint(4, 5, 0)), acrossTrench(4, -1));
    }

    @Test
    void rejectTooWideTrench() {
        assertTrue(acrossTrench(5, -1).isEmpty());
    }

    @Test
    void rejectLowCeilingAnywhereAlongJump() {
        for (int x = 1; x <= 4; x++) {
            assertTrue(acrossTrench(4, x).isEmpty(), "跳跃净空不足 x=" + x);
        }
    }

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

    @Test
    void snapshotEdgeCannotSupportAPathAcrossVoid() {
        byte[] cells = new byte[9 * 12];
        var grid = new VoxelGrid(0, 0, 0, 9, 12, 1, cells);
        for (int y = 0; y < 5; y++) cells[grid.indexOf(0, y, 0)] = CELL_SOLID;
        assertFalse(grid.isStandable(1, 0, 0));
        assertFalse(grid.isPassable(1, -1, 0));
        assertTrue(findGridPathBounded(grid, 0, 5, 0, 8, 5, 0, 5, false, 2500).isEmpty());
        cells[grid.indexOf(1, 0, 0)] = CELL_SOLID;
        assertTrue(grid.isStandable(1, 1, 0));
    }

    @Test
    void gatesRequireAxialEntryAndExit() {
        byte[] cells = new byte[5 * 4 * 5];
        var grid = new VoxelGrid(0, 0, 0, 5, 4, 5, cells);
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 5; z++) cells[grid.indexOf(x, 0, z)] = CELL_SOLID;
        }
        for (byte gate : new byte[]{CELL_GATE_X, CELL_GATE_Z}) {
            cells[grid.indexOf(2, 1, 2)] = gate;
            assertFalse(canStepDirectlyInGrid(grid, 1, 1, 1, 2, 1, 2));
            assertFalse(canStepDirectlyInGrid(grid, 2, 1, 2, 3, 1, 3));
            for (int sign : new int[]{-1, 1}) {
                int dx = gate == CELL_GATE_X ? sign : 0;
                int dz = gate == CELL_GATE_Z ? sign : 0;
                assertTrue(canStepDirectlyInGrid(grid, 2 - dx, 1, 2 - dz, 2, 1, 2));
                assertFalse(canStepDirectlyInGrid(grid, 2, 1, 2, 2 + dz, 1, 2 + dx));
                var path = findGridPathBounded(grid, 2 - 2*dx, 1, 2 - 2*dz,
                        2 + 2*dx, 1, 2 + 2*dz, 3, false, 100);
                assertTrue(path.contains(new GridPoint(2, 1, 2)));
            }
            var diagonal = findGridPathBounded(grid, 1, 1, 1, 3, 1, 3, 3, false, 100);
            assertFalse(diagonal.isEmpty());
            assertNotEquals(new GridPoint(2, 1, 2), diagonal.getFirst());
        }
    }

    @Test
    void onlyOpenWhenApproachingAlongGateAxis() {
        assertTrue(GatePassage.alignedForPassage(true, -1, 0.1, 1, -0.1));
        assertTrue(GatePassage.alignedForPassage(false, 0, 1, 0, -1));
        assertFalse(GatePassage.alignedForPassage(false, -1, 0, 1, 0));
        assertFalse(GatePassage.alignedForPassage(true, -1, -1, 1, 1));
        assertFalse(GatePassage.alignedForPassage(true, -1, 0, -1, 0));
    }
}
