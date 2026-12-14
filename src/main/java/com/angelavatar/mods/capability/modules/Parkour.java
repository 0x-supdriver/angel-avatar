package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.entity.AngelFakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import static com.angelavatar.mods.capability.modules.LocalAStarPathfinder.*;

/** 每段移动独立持有。起跳后继续瞄准同一落点，避免空中切换路点或提前转弯。 */
final class Parkour {
    private Vec3 landing;
    private int remaining;
    private double speed;
    private long waitUntil;
    private boolean waitingAtEdge;

    void clear() {
        landing = null;
        waitUntil = 0;
        waitingAtEdge = false;
    }

    boolean airborne(AngelFakePlayer player) {
        if (landing == null) return false;
        if (player.onGround() || player.hurtTime > 0 || player.isInWater()
                || player.onClimbable() || remaining <= 0) {
            landing = null;
            return false;
        }
        steer(player, player.getDeltaMovement().y);
        return true;
    }

    private void steer(AngelFakePlayer player, double vy) {
        Vec3 delta = velocity(player.position(), landing, speed, remaining--, vy);
        player.setDeltaMovement(delta);
    }

    static Vec3 velocity(Vec3 pos, Vec3 end, double speed, int ticks, double vy) {
        double dx = end.x - pos.x, dz = end.z - pos.z;
        double scale = Math.min(1.0 / ticks, speed / Math.max(1e-6, Math.hypot(dx, dz)));
        return new Vec3(dx * scale, vy, dz * scale);
    }

    boolean waitForEffect(AngelFakePlayer player) {
        if (!shouldWait(player.level().getGameTime(), MovementProfile.expiring(player))) return false;
        player.setDeltaMovement(0, player.getDeltaMovement().y, 0);
        player.setSprinting(false);
        return true;
    }

    boolean shouldWait(long now, boolean expiring) {
        if (!expiring) {
            waitUntil = 0;
            return false;
        }
        if (waitUntil == 0) waitUntil = now + 40;
        return now < waitUntil;
    }

    boolean waitingAtEdge() { return waitingAtEdge; }

    boolean pauseAtEdge(AngelFakePlayer player) {
        waitingAtEdge = player.onGround() && waitForEffect(player);
        return waitingAtEdge;
    }

    boolean approachJump(AngelFakePlayer player, Vec3 target) {
        if (!player.onGround() || player.isInWater() || player.onClimbable() || player.hurtTime > 0) return false;
        BlockPos start = player.blockPosition(), end = BlockPos.containing(target);
        if (Math.abs(player.getY() - start.getY()) > .01) return false;
        int diffX = end.getX() - start.getX(), diffZ = end.getZ() - start.getZ();
        int span = Math.abs(diffX) + Math.abs(diffZ);
        if (span == 1 && end.getY() > start.getY()) return pauseAtEdge(player);
        if (span < 2 || span > MovementProfile.MAX_SPAN || (diffX != 0 && diffZ != 0)
                || Math.abs(target.y - player.getY()) > .1) return false;
        int dx = Integer.signum(diffX), dz = Integer.signum(diffZ);
        var cells = liveCells(player.level());
        if (cells.get(start.getX() + dx, start.getY() - 1, start.getZ() + dz) == CELL_SOLID) return false;
        var motion = MovementProfile.atTakeoff(player);
        if (!canJump(cells, start.getX(), start.getY(), start.getZ(), dx, dz, span, motion)) return false;
        if (pauseAtEdge(player)) return true;
        Vec3 takeoff = takeoffPoint(start, end, motion);
        if (takeoff.distanceToSqr(player.position()) > .0009) {
            GameInteractionHelper.stepTowards(player, takeoff, false);
            return true;
        }
        launch(player, Vec3.atBottomCenterOf(end), motion, true);
        return true;
    }

    static Vec3 takeoffPoint(BlockPos start, BlockPos end, MovementProfile motion) {
        int dx = end.getX() - start.getX(), dz = end.getZ() - start.getZ();
        double offset = motion.takeoffOffset(Math.abs(dx) + Math.abs(dz));
        return Vec3.atBottomCenterOf(start).add(Integer.signum(dx) * offset, 0, Integer.signum(dz) * offset);
    }

    // 探边的 0.2 格采样和助跑步长会改变首次判定位置。临界直跳可在同一支撑格内补齐助跑。
    static Vec3 refineApproach(Vec3 pos, Vec3 target, MovementProfile motion, boolean sprint) {
        if (Math.abs(target.y - pos.y) > .01) return pos;
        BlockPos start = BlockPos.containing(pos), end = BlockPos.containing(target);
        int dx = end.getX() - start.getX(), dz = end.getZ() - start.getZ();
        int span = Math.abs(dx) + Math.abs(dz);
        if (span < 2 || span > motion.maxSpan() || (dx != 0 && dz != 0)) return pos;
        Vec3 point = takeoffPoint(start, end, motion);
        if (point.distanceToSqr(pos) <= .0009 || point.distanceToSqr(target) >= pos.distanceToSqr(target)
                || !motion.reaches(point.distanceTo(target), 0, sprint)) return pos;
        return point;
    }

    // 显式跑酷支持斜跳和高低差。逐 tick 校验玩家碰撞箱，末 tick 的下落截到落脚面。
    static boolean clearArc(AngelFakePlayer player, Vec3 target, MovementProfile motion, boolean sprint) {
        Vec3 start = player.position();
        double rise = target.y - start.y;
        if (!motion.reaches(Math.hypot(target.x - start.x, target.z - start.z), rise, sprint)) return false;
        var level = player.level();
        if (!level.isLoaded(BlockPos.containing(target))) return false;
        Vec3 delta = velocity(start, target, motion.speed(sprint), motion.ticksToLanding(rise), 0);
        var body = player.getBoundingBox().deflate(1e-5);
        double vy = motion.jump(), y = 0;
        for (int i = motion.ticksToLanding(rise); i > 0; i--) {
            double dy = i == 1 ? rise - y : vy;
            if (!level.noCollision(player, body.expandTowards(0, dy, 0))) return false;
            body = body.move(0, dy, 0);
            if (!level.noCollision(player, body.expandTowards(delta.x, 0, delta.z))) return false;
            body = body.move(delta.x, 0, delta.z);
            y += dy;
            vy = (vy - motion.gravity()) * .98F;
        }
        return level.getBlockCollisions(player, body.move(0, -.05, 0)).iterator().hasNext();
    }

    void launch(AngelFakePlayer player, Vec3 target, MovementProfile motion, boolean sprint) {
        player.setShiftKeyDown(false);
        player.setSprinting(sprint);
        landing = target;
        remaining = motion.ticksToLanding(target.y - player.getY());
        speed = motion.speed(sprint);
        player.jumpFromGround();
        steer(player, player.getDeltaMovement().y);
        player.setOnGround(false);
    }
}
