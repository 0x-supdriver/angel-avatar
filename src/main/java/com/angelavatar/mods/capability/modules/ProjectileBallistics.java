package com.angelavatar.mods.capability.modules;

import net.minecraft.util.Mth;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.LingeringPotionItem;
import net.minecraft.world.item.SplashPotionItem;
import net.minecraft.world.phys.Vec3;

/**
 * 原版投掷物与远程武器精确抛物线弹道解算器（MC 26.1.2）。
 * <p>
 * 基于原版逐 tick 物理积分（{@code pos += vel; vel *= drag; vel.y -= gravity;}）做低弹道二分求解，
 * 覆盖末影珍珠、鸡蛋、雪球、喷溅/滞留药水、附魔之瓶、弓、弩（箭矢/烟花）、三叉戟与风弹。
 */
public final class ProjectileBallistics {

    private static final int MAX_SIM_TICKS = 160;

    public record BallisticProfile(
            double speed,
            double gravity,
            double drag,
            double pitchOffsetDeg,
            boolean straightLine
    ) {
        public static final BallisticProfile ENDER_PEARL_OR_THROWABLE =
                new BallisticProfile(1.5D, 0.03D, 0.99D, 0.0D, false);
        public static final BallisticProfile SPLASH_POTION =
                new BallisticProfile(0.5D, 0.05D, 0.99D, -20.0D, false);
        public static final BallisticProfile EXPERIENCE_BOTTLE =
                new BallisticProfile(0.7D, 0.07D, 0.99D, -20.0D, false);
        public static final BallisticProfile TRIDENT =
                new BallisticProfile(2.5D, 0.05D, 0.99D, 0.0D, false);
        public static final BallisticProfile CROSSBOW_ARROW =
                new BallisticProfile(3.15D, 0.05D, 0.99D, 0.0D, false);
        public static final BallisticProfile STRAIGHT =
                new BallisticProfile(1.6D, 0.0D, 1.0D, 0.0D, true);
    }

    private ProjectileBallistics() {
    }

    /** 根据手持物品与蓄力 tick 返回对应的原版弹道参数。 */
    public static BallisticProfile profileForItem(ItemStack stack, int holdTicks) {
        if (stack == null || stack.isEmpty()) {
            return BallisticProfile.STRAIGHT;
        }
        if (stack.is(Items.ENDER_PEARL) || stack.is(Items.SNOWBALL) || stack.is(Items.EGG)) {
            return BallisticProfile.ENDER_PEARL_OR_THROWABLE;
        }
        if (stack.getItem() instanceof SplashPotionItem || stack.getItem() instanceof LingeringPotionItem) {
            return BallisticProfile.SPLASH_POTION;
        }
        if (stack.is(Items.EXPERIENCE_BOTTLE)) {
            return BallisticProfile.EXPERIENCE_BOTTLE;
        }
        if (stack.is(Items.WIND_CHARGE)) {
            return BallisticProfile.STRAIGHT;
        }
        if (stack.is(Items.TRIDENT)) {
            return BallisticProfile.TRIDENT;
        }
        if (stack.is(Items.BOW)) {
            int charge = holdTicks > 0 ? holdTicks : 20;
            float power = BowItem.getPowerForTime(charge);
            double speed = Math.max(0.3D, power * 3.0D);
            return new BallisticProfile(speed, 0.05D, 0.99D, 0.0D, false);
        }
        if (stack.is(Items.CROSSBOW)) {
            // 装填烟花火箭时近似直线飞行，装填箭矢时初速 3.15
            if (CrossbowItem.isCharged(stack)) {
                var charged = stack.get(net.minecraft.core.component.DataComponents.CHARGED_PROJECTILES);
                if (charged != null && charged.contains(Items.FIREWORK_ROCKET)) {
                    return BallisticProfile.STRAIGHT;
                }
            }
            return BallisticProfile.CROSSBOW_ARROW;
        }
        // 其他自定义/模组投掷物默认按通用抛物线处理
        return BallisticProfile.ENDER_PEARL_OR_THROWABLE;
    }

    /**
     * 计算从 {@code eye} 命中 {@code target} 所需的原版 {@code [yaw, pitch]}（度）。
     */
    public static float[] computeAimAngles(Vec3 eye, Vec3 target, BallisticProfile profile) {
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horizDist = Math.hypot(dx, dz);
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = solvePitchDegrees(horizDist, dy, profile);
        return new float[]{yaw, pitch};
    }

    /**
     * 求解命中水平距离 {@code horizDist}、高度差 {@code dy} 所需的 MC 俯仰角 {@code xRot}（负值抬头、正值低头）。
     */
    public static float solvePitchDegrees(double horizDist, double dy, BallisticProfile profile) {
        if (horizDist < 0.05D) {
            return dy >= 0.0D ? -89.0F : 89.0F;
        }
        if (profile == null || profile.straightLine() || profile.gravity() <= 0.0D || profile.speed() <= 0.0D) {
            double launchDeg = -Math.toDegrees(Math.atan2(dy, horizDist));
            return (float) Mth.clamp(launchDeg - (profile != null ? profile.pitchOffsetDeg() : 0.0D), -89.0D, 89.0D);
        }

        // 扫描低弹道区 [-82°, +48°]（theta 为物理仰角：正值向上），找到首个能到达目标高度的区间
        double bestTheta = 45.0D;
        double bestErr = Double.POSITIVE_INFINITY;
        double prevTheta = -82.0D;
        double prevY = simulateHeightAtDistance(horizDist, prevTheta, profile);
        if (!Double.isNaN(prevY)) {
            double err = Math.abs(prevY - dy);
            bestErr = err;
            bestTheta = prevTheta;
        }

        for (double theta = -79.0D; theta <= 48.0D; theta += 3.0D) {
            double y = simulateHeightAtDistance(horizDist, theta, profile);
            if (!Double.isNaN(y)) {
                double err = Math.abs(y - dy);
                if (err < bestErr) {
                    bestErr = err;
                    bestTheta = theta;
                }
                // 找到从下方穿过目标高度的区间，立刻做 16 次二分精算（精度 < 0.0001°）
                if (!Double.isNaN(prevY) && prevY <= dy && y >= dy) {
                    double lo = prevTheta;
                    double hi = theta;
                    for (int iter = 0; iter < 16; iter++) {
                        double mid = 0.5D * (lo + hi);
                        double ym = simulateHeightAtDistance(horizDist, mid, profile);
                        if (Double.isNaN(ym) || ym < dy) {
                            lo = mid;
                        } else {
                            hi = mid;
                        }
                    }
                    double solvedLaunchXRot = -0.5D * (lo + hi);
                    return (float) Mth.clamp(solvedLaunchXRot - profile.pitchOffsetDeg(), -89.0D, 89.0D);
                }
            }
            prevTheta = theta;
            prevY = y;
        }

        // 超出最大射程时，返回最接近目标高度/最大射程的仰角（约 42~45°）
        double fallbackLaunchXRot = -bestTheta;
        return (float) Mth.clamp(fallbackLaunchXRot - profile.pitchOffsetDeg(), -89.0D, 89.0D);
    }

    /**
     * 模拟原版逐 tick 抛物线运动，返回投掷物到达水平距离 {@code targetDist} 时的相对高度 {@code y}；
     * 若在 {@link #MAX_SIM_TICKS} 内未能到达该水平距离，返回 {@code Double.NaN}。
     */
    static double simulateHeightAtDistance(double targetDist, double thetaDeg, BallisticProfile profile) {
        double rad = Math.toRadians(thetaDeg);
        double vx = Math.cos(rad) * profile.speed();
        double vy = Math.sin(rad) * profile.speed();
        if (vx <= 1.0E-5D) {
            return Double.NaN;
        }
        double x = 0.0D;
        double y = 0.0D;
        double drag = profile.drag();
        double gravity = profile.gravity();
        for (int t = 0; t < MAX_SIM_TICKS; t++) {
            double nextX = x + vx;
            double nextY = y + vy;
            if (nextX >= targetDist) {
                double frac = (targetDist - x) / (nextX - x);
                return y + frac * (nextY - y);
            }
            x = nextX;
            y = nextY;
            vx *= drag;
            vy = vy * drag - gravity;
            // 下坠过深且远低于常见目标时提前终止
            if (y < -128.0D) {
                return Double.NaN;
            }
        }
        return Double.NaN;
    }
}
