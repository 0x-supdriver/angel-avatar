package com.angelavatar.mods.capability.modules;

import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static com.angelavatar.mods.capability.modules.LocalAStarPathfinder.*;
import static org.junit.jupiter.api.Assertions.*;

class MovementProfileTest {
    private static final MovementProfile NORMAL = MovementProfile.NORMAL;
    private static final MovementProfile SPEED = MovementProfile.simulate(1.2, .42, .08);
    private static final MovementProfile BOOST = MovementProfile.simulate(1, .62, .08);

    private VoxelGrid corridor(MovementProfile profile, int span, int rise, int ceiling) {
        byte[] cells = new byte[12 * 12];
        var grid = new VoxelGrid(0, 0, 0, 12, 12, 1, cells, profile);
        cells[grid.indexOf(0,4,0)] = CELL_SOLID;
        for (int x = span; x < 12; x++) {
            for (int y = 0; y <= 4 + rise; y++) cells[grid.indexOf(x,y,0)] = CELL_SOLID;
        }
        if (ceiling > 0) cells[grid.indexOf(0,5 + ceiling,0)] = CELL_SOLID;
        return grid;
    }

    private List<GridPoint> route(MovementProfile profile, int span, int rise, int ceiling) {
        return findGridPathBounded(corridor(profile,span,rise,ceiling),0,5,0,span,5+rise,0,3,false,100);
    }

    @Test void expiryWaitIsBoundedAndResetsAfterRefresh() {
        var parkour = new Parkour();
        assertFalse(parkour.shouldWait(1, false));
        assertTrue(parkour.shouldWait(5, true));
        assertTrue(parkour.shouldWait(44, true));
        assertFalse(parkour.shouldWait(45, true));
        assertFalse(parkour.shouldWait(46, false));
        assertTrue(parkour.shouldWait(70, true));
        assertFalse(parkour.shouldWait(71, false));
    }

    @Test void explicitSprintDecisionUsesCurrentAttributes() {
        assertFalse(NORMAL.reaches(3,0,false));
        assertTrue(NORMAL.reaches(3,0,true));
        assertTrue(SPEED.reaches(3,0,false));
        assertFalse(NORMAL.reaches(3,1,true));
        assertTrue(BOOST.reaches(3,1,true));
        assertTrue(MovementProfile.simulate(1,.42,.04).flightTicks() > NORMAL.flightTicks());
    }

    @Test void predictJumpTimeAndHeight() {
        assertEquals(12,NORMAL.flightTicks());
        assertEquals(1.2522,NORMAL.apex(),.0001);
        assertEquals(4,NORMAL.clearance());
        assertEquals(16,BOOST.flightTicks());
        assertEquals(2,BOOST.maxRise());
        assertEquals(5,BOOST.clearance());
        assertTrue(BOOST.ticksToLanding(2) < BOOST.flightTicks());
        assertTrue(BOOST.ticksToLanding(-2) > BOOST.flightTicks());
        assertFalse(BOOST.reaches(.2,3,true));
        assertEquals(0, MovementProfile.simulate(1,.42,0).maxSpan());
        assertEquals(0, MovementProfile.simulate(1,0,.08).maxSpan());
    }

    @Test void speedAndSlownessAffectRoutes() {
        assertTrue(route(NORMAL,4,0,0).isEmpty());
        assertEquals(List.of(new GridPoint(4,5,0)),route(SPEED,4,0,0));
        assertTrue(route(MovementProfile.simulate(.7,.42,.08),3,0,0).isEmpty());
        assertFalse(route(MovementProfile.simulate(.7,.42,.08),2,0,0).isEmpty());
        assertFalse(route(MovementProfile.simulate(1,.52,.08),4,0,0).isEmpty());
        assertFalse(route(MovementProfile.simulate(1.2,.62,.08),5,0,0).isEmpty());
    }

    @Test void higherJumpRequiresMoreHeadroom() {
        assertFalse(route(NORMAL,3,0,4).isEmpty());
        assertTrue(route(BOOST,3,0,4).isEmpty());
        assertFalse(route(BOOST,3,0,5).isEmpty());
        assertTrue(route(NORMAL,1,2,0).isEmpty());
        assertFalse(route(BOOST,1,2,0).isEmpty());
        assertTrue(route(BOOST,1,2,4).isEmpty());
        var wall = new AABB(1,0,0,2,2,1);
        var body = new AABB(.3,0,.2,.9,1.8,.8);
        assertTrue(GameInteractionHelper.needsStepJump(body,.215,0,.6,2,wall::intersects));
        assertFalse(GameInteractionHelper.needsStepJump(body,.215,0,.6,1,wall::intersects));
    }

    @Test void enhancedSearchUsesSameJumpBeforeBuilding() {
        var grid = corridor(SPEED,4,0,0);
        var plan = new TerrainSearch(new byte[grid.totalCells()],4,new Vec3(.5,5,.5))
                .plan(grid,new GridPoint(4,5,0),3);
        assertTrue(plan.complete());
        assertEquals(1,plan.steps().size());
        assertEquals(TerrainSearch.Action.WALK,plan.steps().getFirst().action());
    }

    @Test void dedicatedServerPotionMatrix() {
        // 443972b 专服同高直跳。表中记录起终点方块中心距离，1 代表只能跨步。
        double[] speeds = {1, 1.2, 1.4, .85, .7, .55, .4, 1.4 * .85, 1.4 * .4};
        int[][] distances = {
                {3,4,4}, {4,4,5}, {4,5,6}, {3,3,4}, {2,3,3},
                {2,2,2}, {1,2,2}, {4,4,5}, {2,2,2}
        };
        for (int i = 0; i < speeds.length; i++) {
            for (int boost = 0; boost < 3; boost++) {
                var m = MovementProfile.simulate(speeds[i], .42 + .1 * boost, .08);
                int span = distances[i][boost];
                assertEquals(span, m.maxSpan(), "speed=" + speeds[i] + ", boost=" + boost);
                if (span > 1) {
                    assertFalse(route(m,span,0,0).isEmpty());
                    assertTrue(m.reaches(span - m.takeoffOffset(span) + .03, 0, true));
                }
                assertTrue(route(m,span+1,0,0).isEmpty());
            }
        }
    }

    @Test void slownessFourAndJumpOneAlignFromDifferentRunUps() {
        var m = MovementProfile.simulate(.4, .52, .08);
        assertFalse(m.reaches(2 - .32, 0, true));
        assertEquals(.32, NORMAL.takeoffOffset(3));
        for (int[] axis : new int[][]{{1,0},{-1,0},{0,1},{0,-1}}) {
            var center = new Vec3(-9.5, 65, 7.5);
            var target = center.add(2 * axis[0], 0, 2 * axis[1]);
            for (double offset : new double[]{.25, .30, .32, .35, .38, .44}) {
                Vec3 pos = center.add(offset * axis[0], 0, offset * axis[1]);
                for (int tick = 0; tick < 5; tick++) {
                    Vec3 point = Parkour.refineApproach(pos, target, m, true);
                    if (point.equals(pos)) break;
                    pos = pos.add(Parkour.velocity(pos, point, .08 * m.speedScale(), 1, 0));
                }
                assertTrue(m.reaches(pos.distanceTo(target),0,true));
                assertTrue(pos.distanceTo(center) < .5);
                assertFalse(m.reaches(pos.distanceTo(target),0,false));
                for (int t = m.flightTicks(); t > 0; t--) {
                    pos = pos.add(Parkour.velocity(pos,target,m.airSpeed(),t,0));
                }
                assertTrue(pos.distanceTo(target) <= .20);
            }
        }
    }

    @Test void steeringReachesLandingWithoutOvershoot() {
        for (var m : List.of(NORMAL,SPEED,BOOST,MovementProfile.simulate(1.4,.62,.08))) {
            for (int span = 2; span <= m.maxSpan(); span++) {
                var target = new Vec3(span,0,0);
                var pos = new Vec3(m.takeoffOffset(span),0,0);
                double vy = m.jump();
                for (int i = m.flightTicks(); i > 0; i--) {
                    var velocity = Parkour.velocity(pos,target,m.airSpeed(),i,vy);
                    pos = pos.add(velocity);
                    assertTrue(pos.x <= span + 1e-6);
                    assertTrue(i == 1 ? pos.y <= 0 : pos.y > 0);
                    vy = (vy - m.gravity()) * .98F;
                }
                assertEquals(span,pos.x,.2);
            }
        }
    }
}
