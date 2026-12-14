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

    @Test void steeringReachesLandingWithoutOvershoot() {
        for (var m : List.of(NORMAL,SPEED,BOOST,MovementProfile.simulate(1.4,.62,.08))) {
            for (int span = 2; span <= m.maxSpan(); span++) {
                var target = new Vec3(span,0,0);
                var pos = new Vec3(MovementProfile.TAKEOFF,0,0);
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
