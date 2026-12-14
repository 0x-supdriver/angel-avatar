package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.entity.AngelFakePlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;

/** 主线程读取属性。每份快照只推演一次跳跃，A* 扩边直接读取结果。 */
record MovementProfile(double speedScale, double jump, double gravity, int flightTicks,
                       double apex, int clearance, int maxSpan, int maxRise) {
    static final MovementProfile NORMAL = simulate(1, .42, .08);
    private static final double TAKEOFF = .32;
    private static final double EDGE_TAKEOFF = .40; // 仍在支撑格内，距边缘 0.10 格
    private static final double LANDING_TOLERANCE = .20;
    private static final double PLANNING_MARGIN = LANDING_TOLERANCE - .05;
    static final int MAX_SPAN = 8;
    private static final double JUMP_SPEED = .26;

    static double speedScale(AngelFakePlayer player) {
        // 执行器已经区分步行和疾跑。剥离原版临时疾跑修饰符，保留药水和装备。
        return player.getAttributeValue(Attributes.MOVEMENT_SPEED) / (player.isSprinting() ? .13 : .10);
    }

    static MovementProfile capture(AngelFakePlayer player) {
        return simulate(speedScale(player), player.getAttributeValue(Attributes.JUMP_STRENGTH)
                + player.getJumpBoostPower(), player.getGravity());
    }

    static MovementProfile atTakeoff(AngelFakePlayer player) {
        var level = player.level();
        var pos = player.getBlockPosBelowThatAffectsMyMovement();
        var floor = level.getBlockState(pos);
        var feet = level.getBlockState(player.blockPosition()).getBlock();
        float factor = feet.getJumpFactor() == 1 ? floor.getBlock().getJumpFactor() : feet.getJumpFactor();
        float speed = feet.getSpeedFactor() == 1 ? floor.getBlock().getSpeedFactor() : feet.getSpeedFactor();
        // 高滑度表面临边加速困难，保守降低可用水平速度。
        double traction = Math.min(1, .6F / Math.max(.01F, floor.getFriction(level, pos, player)));
        return simulate(speedScale(player) * speed * traction,
                player.getAttributeValue(Attributes.JUMP_STRENGTH) * factor + player.getJumpBoostPower(),
                player.getGravity());
    }

    static boolean expiring(AngelFakePlayer player) {
        return expiring(player.getEffect(MobEffects.SPEED)) || expiring(player.getEffect(MobEffects.SLOWNESS))
                || expiring(player.getEffect(MobEffects.JUMP_BOOST));
    }

    private static boolean expiring(MobEffectInstance effect) {
        return effect != null && !effect.isInfiniteDuration() && effect.getDuration() > 0 && effect.getDuration() <= 40;
    }

    double airSpeed() { return JUMP_SPEED * speedScale; }

    int ticksToLanding(double rise) {
        if (flightTicks == 0 || rise > apex) return 0;
        if (rise == 0) return flightTicks;
        double y = 0, vy = jump;
        for (int i = 1; i <= 64; i++) {
            y += vy;
            if (vy <= 0 && y <= rise) return i;
            vy = (vy - gravity) * .98F;
        }
        return 0;
    }

    double speed(boolean sprint) {
        return sprint ? airSpeed() : .215 * speedScale;
    }

    boolean reaches(double distance, double rise, boolean sprint) {
        int ticks = ticksToLanding(rise);
        return ticks > 0 && distance <= speed(sprint) * ticks + LANDING_TOLERANCE;
    }

    double takeoffOffset(int span) {
        return span <= TAKEOFF + airSpeed() * flightTicks + PLANNING_MARGIN ? TAKEOFF : EDGE_TAKEOFF;
    }

    static MovementProfile simulate(double scale, double jump, double gravity) {
        double y = 0, highest = 0, vy = jump;
        int ticks = 0;
        // LivingEntity.travelInAir 先移动再施加重力与空气阻力。拒绝无落点的极端属性。
        while (ticks < 64 && jump > 0 && gravity > 0) {
            y += vy;
            ticks++;
            highest = Math.max(highest, y);
            if (y <= 0) break;
            vy = (vy - gravity) * .98F;
        }
        if (y > 0 || ticks == 0 || scale <= 0)
            return new MovementProfile(scale, jump, gravity, 0, 0, 0, 0, 0);
        // 在目标格中心前 0.20 格以内落地，给边沿对齐、侧偏和取整留余量。
        int span = Math.min(MAX_SPAN, (int)Math.floor(EDGE_TAKEOFF + JUMP_SPEED * scale * ticks + PLANNING_MARGIN));
        int rise = Math.min(3, (int)Math.floor(highest - .01));
        return new MovementProfile(scale, jump, gravity, ticks, highest,
                (int)Math.ceil(highest + 1.8), span, Math.max(0, rise));
    }
}
