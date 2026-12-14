package com.angelavatar.mods.capability.modules;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static com.angelavatar.mods.capability.modules.LocalAStarPathfinder.*;
import static com.angelavatar.mods.capability.modules.TerrainSearch.*;
import static org.junit.jupiter.api.Assertions.*;

class TerrainSearchTest {
    private final byte[] cells = new byte[16 * 12 * 5];
    private final byte[] costs = new byte[cells.length];
    private final VoxelGrid grid = new VoxelGrid(0, 0, 0, 16, 12, 5, cells);

    TerrainSearchTest() {
        for (int x = 0; x < 16; x++) for (int z = 0; z < 5; z++) fill(x,z,0,4,0);
    }

    private void fill(int x, int z, int from, int to, int cost) {
        for (int y = from; y <= to; y++) {
            int id = grid.indexOf(x,y,z);
            cells[id] = cost < 0 ? CELL_OPEN : CELL_SOLID;
            costs[id] = (byte)Math.max(0, cost);
        }
    }

    private Plan plan(int blocks) {
        return new TerrainSearch(costs, blocks, new Vec3(0.7,5,2.5)).plan(grid, new GridPoint(15,5,2),3);
    }

    private List<Action> edits(Plan plan) {
        return plan.steps().stream().map(Step::action).filter(a -> a != Action.WALK).toList();
    }

    @Test void stoneWallNeedsOneOpeningWithoutBuildingMaterials() {
        for (int z=0; z<5; z++) fill(1,z,5,11,25);
        assertTrue(findGridPathBounded(grid,0,5,2,15,5,2,3,false,2500).isEmpty());
        Plan plan = plan(0);
        assertTrue(plan.complete());
        assertEquals(List.of(Action.DIG_BOTH), edits(plan));
    }

    @Test void offsetOpeningsAndToolChanges() {
        for (int z=0; z<5; z++) {
            fill(2,z,5,11,z == 0 ? 25 : 0);
            fill(10,z,5,11,z == 4 ? 10 : 0);
        }
        var path = plan(0);
        assertTrue(path.complete());
        assertEquals(List.of(0,4), path.steps().stream().filter(s -> s.action() == Action.DIG_BOTH)
                .map(s -> (int)s.point().z).toList());
    }

    @Test void preferDetourAndNeverDigThroughProtectedWall() {
        for (int z=1; z<5; z++) fill(2,z,5,11,25);
        var path = plan(4);
        assertTrue(path.complete());
        assertTrue(edits(path).isEmpty());
        for (int z=0; z<5; z++) fill(2,z,5,11,0);
        assertFalse(plan(4).complete());
        assertTrue(edits(plan(4)).isEmpty());
    }

    @Test void pitAndWallUseDistinctActions() {
        for (int z=0; z<5; z++) {
            fill(0,z,3,4,-1);
            fill(7,z,5,11,25);
        }
        var plan = new TerrainSearch(costs,1,new Vec3(0.5,3,2.5)).plan(grid,new GridPoint(15,5,2),3);
        assertTrue(plan.complete());
        assertEquals(List.of(Action.PILLAR, Action.DIG_BOTH), edits(plan));
    }

    @Test void lowCeilingBridgeStopsAtInventoryAndEditLimit() {
        for (int z=0; z<5; z++) for (int x=0; x<16; x++) {
            fill(x,z,7,7,0);
            if (x>=1 && x<=5) fill(x,z,0,4,-1);
        }
        assertTrue(plan(0).steps().isEmpty());
        assertEquals(2, edits(plan(2)).size());
        var first = plan(5);
        assertFalse(first.complete());
        assertEquals(4, edits(first).size());
        for (Step s : first.steps()) {
            assertEquals(Action.BRIDGE, s.action());
            fill((int)s.point().x,(int)s.point().z,4,4,0);
        }
        Vec3 landing = first.steps().getLast().point();
        Vec3 farBank = new Vec3(6.5,5,2.5);
        assertEquals(4.0, landing.distanceToSqr(farBank));
        assertTrue(new TerrainFallback().needsContinuation(landing, farBank));
        assertTrue(findGridPathBounded(grid,4,5,2,6,5,2,3,false,2500).isEmpty());
        var last = new TerrainSearch(costs,1,landing).plan(grid,new GridPoint(6,5,2),3);
        assertTrue(last.complete());
        assertEquals(List.of(Action.BRIDGE), edits(last));
    }

    @Test void scanAndProtectionBounds() {
        for (int d : new int[]{-500,-36,-23,-5,0,6,25,36,500}) {
            int min = TerrainSnapshot.min(0,d), size = TerrainSnapshot.size(0,d);
            assertTrue(size <= 36 && min < 0 && min + size > 1);
        }
        var flags = new boolean[9*9*9];
        int center = flags.length/2;
        flags[center + 4] = true;
        assertFalse(TerrainSnapshot.nearProtected(flags,center,9,81));
        flags[center - 3*81] = true;
        assertTrue(TerrainSnapshot.nearProtected(flags,center,9,81));
    }

    @Test void cooldownUsesGameTicksAndResetsFailureLevel() {
        var cd = new TerrainFallback.Cooldown();
        var start = new BlockPos(0,0,0);
        var target = new BlockPos(7,0,0);
        int now = 0;
        for (int interval : new int[]{80,160,320,600,600}) {
            cd.finish(now,start,target,false);
            now += interval;
            assertFalse(cd.ready(now-1,start,target));
            assertTrue(cd.ready(now,start,target));
        }
        cd.finish(now,start,target,false);
        assertFalse(cd.ready(now,start,target.offset(4,0,0)));
        assertTrue(cd.ready(now,start,target.offset(5,0,0)));
        cd.finish(now,start,target,false);
        assertTrue(cd.ready(now+80,start,target));
        assertTrue(cd.ready(now,start.above(),target));
        cd.finish(now,start,target,true);
        assertFalse(cd.ready(now+79,start.above(),target));
        assertTrue(cd.ready(now+80,start,target));
    }

    @Test void expansionLimitKeepsClosestFrontierAndRealStartingCost() {
        var terrain = new TerrainSearch(costs, 0, new Vec3(4.8,5,2.5));
        var partial = searchGrid(grid,4,5,2,15,5,2,3,1,terrain);
        assertEquals(List.of(new GridPoint(5,5,2)),partial);
        assertFalse(terrain.complete);
        assertEquals(0.7, 1 + terrain.initialCorrection(grid,5,5,2), 1e-6);
        assertEquals(1.3, 1 + terrain.initialCorrection(grid,3,5,2), 1e-6);
    }

    @Test void softOpeningBeatsHardOpeningAndProtectedHalfBlocksDig() {
        for (int z=0; z<5; z++) fill(2,z,5,11,z == 1 ? 10 : 25);
        var path = plan(0);
        assertTrue(path.complete());
        assertTrue(path.steps().stream().anyMatch(s -> s.action() == Action.DIG_BOTH && s.point().z == 1.5));
        for (int z=0; z<5; z++) fill(2,z,6,6,0);
        assertFalse(plan(0).complete());
        assertTrue(edits(plan(0)).isEmpty());
    }

    @Test void noPointlessDamageWhenSearchExhaustsAtProtectedWall() {
        for (int z=0; z<5; z++) {
            fill(1,z,5,11,25);
            fill(2,z,5,11,0);
        }
        assertTrue(plan(0).steps().isEmpty());
        for (int z=0; z<5; z++) fill(2,z,5,11,10);
        assertEquals(List.of(Action.DIG_BOTH,Action.DIG_BOTH), edits(plan(0)));
    }
}
