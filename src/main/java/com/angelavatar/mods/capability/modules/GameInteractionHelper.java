package com.angelavatar.mods.capability.modules;

import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import com.angelavatar.mods.compat.model.ModelLoaderBridges;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 公共底层 MC / Fox 交互适配工具类。
 *
 * <p>各能力子模块共享使用，避免重复实现实体查找、朝向计算、安全跌落判断与 Fox 动画调用。
 */
public final class GameInteractionHelper {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 无摔落保护时原版不会摔伤的安全跌落高度（格）。 */
    public static final int BASE_SAFE_FALL_BLOCKS = 3;

    private GameInteractionHelper() {
    }

    /**
     * 计算当前假人允许的安全跌落格数（考虑摔落保护附魔等级）。
     *
     * <p>原版无附魔 3 格不掉血；摔落保护每级减伤 12%，每级适当放宽 1 格安全跌落高度（最高 7 格）。
     */
    public static int safeFallHeight(AngelFakePlayer player) {
        if (player == null) {
            return BASE_SAFE_FALL_BLOCKS;
        }
        int featherLevel = getFeatherFallingLevel(player);
        return safeFallHeightForLevel(featherLevel);
    }

    /** 纯数值计算函数，便于单元测试直接校验摔落保护放宽规则。 */
    public static int safeFallHeightForLevel(int featherFallingLevel) {
        int clamped = Math.max(0, Math.min(4, featherFallingLevel));
        return BASE_SAFE_FALL_BLOCKS + clamped;
    }

    public static int getFeatherFallingLevel(AngelFakePlayer player) {
        try {
            var registryOpt = player.level().registryAccess().lookup(Registries.ENCHANTMENT);
            if (registryOpt.isEmpty()) {
                return 0;
            }
            var holderOpt = registryOpt.get().get(Enchantments.FEATHER_FALLING);
            return holderOpt.map(holder -> EnchantmentHelper.getEnchantmentLevel(holder, player)).orElse(0);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /**
     * 检查目标水平步进位置下方是否安全（无超额跌落且非熔岩）。
     */
    /** 检查假人周围四方向 1 格内是否存在超过安全跌落高度的悬崖边缘。 */
    public static boolean isNearDropOff(AngelFakePlayer player, int maxSafeFall) {
        if (!(player.level() instanceof ServerLevel level)) {
            return false;
        }
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        return !isSafeStep(level, px + 0.9D, py, pz, maxSafeFall)
                || !isSafeStep(level, px - 0.9D, py, pz, maxSafeFall)
                || !isSafeStep(level, px, py, pz + 0.9D, maxSafeFall)
                || !isSafeStep(level, px, py, pz - 0.9D, maxSafeFall);
    }

    /** 检查目标水平位置下方是否在安全跌落高度内有落脚点（无悬崖/深坑）。 */
    public static boolean isSafeStep(ServerLevel level, double nextX, double currentY, double nextZ, int maxSafeFall) {
        BlockPos base = BlockPos.containing(nextX, Math.floor(currentY), nextZ);
        for (int drop = 0; drop <= maxSafeFall; drop++) {
            BlockPos foot = base.below(drop);
            BlockPos ground = foot.below();
            BlockState groundState = level.getBlockState(ground);
            if (!groundState.getFluidState().isEmpty()) {
                // 避开熔岩；水视为可缓冲着陆
                if (groundState.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) {
                    return false;
                }
                return true;
            }
            if (!groundState.getCollisionShape(level, ground).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    // 以本 tick 玩家实际扫过的体积检测台阶。贴着栅栏平移时没有相交，
    // 正撞栅栏时抬高一格仍然相交；这两种情况都应留给原版碰撞滑动和 A* 绕行。
    private static boolean needsStepJump(AngelFakePlayer player, double vx, double vz, int rise) {
        var level = player.level();
        return needsStepJump(player.getBoundingBox(), vx, vz, player.maxUpStep(), rise,
                box -> level.getBlockCollisions(player, box).iterator().hasNext());
    }

    static boolean needsStepJump(AABB bounds, double vx, double vz, double autoStep,
                                 java.util.function.Predicate<AABB> collides) {
        return needsStepJump(bounds, vx, vz, autoStep, 1, collides);
    }

    static boolean needsStepJump(AABB bounds, double vx, double vz, double autoStep, int rise,
                                 java.util.function.Predicate<AABB> collides) {
        AABB body = bounds.deflate(1.0E-6D);
        AABB sweep = body.expandTowards(vx, 0, vz);
        if (!collides.test(sweep)) {
            return false;
        }
        // 排除原版可自动迈过的低台阶，以及起跳或落脚时会撞头的路线。
        return autoStep < rise
                && collides.test(sweep.move(0, autoStep, 0))
                && !collides.test(sweep.move(0, rise, 0));
    }

    /**
     * 朝目标点执行单 tick 水平步进，含自动 1 格跳跃越障与摔落伤害规避。
     *
     * @return {@code true} 表示本次推进成功移动；{@code false} 表示前方危险或被完全阻挡
     */
    public static boolean stepTowards(AngelFakePlayer player, Vec3 target, boolean sprint) {
        return stepTowards(player, target, sprint, true);
    }

    /**
     * 统一底层移动原语：{@code checkSafe=true} 时执行悬崖/深坑安全检查（非路径地形防掉落）；
     * {@code checkSafe=false} 时跳过安全检查（用于目标路径跨沟跳跃、{@code leap_down}、{@code parkour}）。
     */
    public static boolean stepTowards(AngelFakePlayer player, Vec3 target, boolean sprint, boolean checkSafe) {
        ServerLevel level = player.level();
        Vec3 pos = player.position();
        double dx = target.x - pos.x;
        double dz = target.z - pos.z;
        double horizDist = Math.hypot(dx, dz);
        if (horizDist < 1.0e-4 && !player.onClimbable()) {
            return true;
        }

        double divisor = Math.max(1.0e-4D, horizDist);
        double scale = MovementProfile.speedScale(player);
        double speed = (player.isShiftKeyDown() ? 0.08D : (sprint ? 0.28D : 0.215D)) * scale;
        double step = Math.min(speed, horizDist);
        double vx = (dx / divisor) * step;
        double vz = (dz / divisor) * step;

        int maxSafeFall = safeFallHeight(player);
        double nextX = pos.x + vx;
        double nextZ = pos.z + vz;

        // 摔落规避：仅在 checkSafe=true 时自动潜行防滑落，不强制拒绝移动
        if (checkSafe && !isSafeStep(level, nextX, pos.y, nextZ, maxSafeFall)) {
            player.setShiftKeyDown(true);
            player.setSprinting(false);
            speed = 0.08D * scale;
            step = Math.min(speed, horizDist);
            vx = (dx / divisor) * step;
            vz = (dz / divisor) * step;
        }

        player.setSprinting(sprint && !player.isShiftKeyDown());
        Vec3 curMotion = player.getDeltaMovement();
        double vy = curMotion.y;
        boolean inAir = !player.onGround() && !player.onClimbable() && !player.isInWater();
        // 空中受击或高速击退飞行阶段：完整保留原版击退抛物线，绝不以水平牵引覆盖动量
        if (inAir && (player.hurtTime > 0 || Math.hypot(curMotion.x, curMotion.z) > 0.28D)) {
            return true;
        }
        if (player.onClimbable()) {
            // 自动爬梯子/藤蔓/脚手架：按目标高度平滑上升、缓降或悬停越过顶沿
            if (target.y > pos.y + 0.35D) {
                vy = 0.2D;
            } else if (target.y < pos.y - 0.35D) {
                vy = -0.15D;
            } else {
                vy = Math.max(vy, 0.0D);
            }
        } else if (player.isInWater()) {
            // 水中游泳浮起与防溺水（氧气不足或目标在上方/同高时自动向上划水）
            if (target.y >= pos.y - 0.2D || player.getAirSupply() < 120) {
                vy = Math.max(vy, 0.08D);
            }
        } else if (player.onGround()) {
            int rise = Math.clamp(Math.round(target.y - pos.y), 1, 3);
            if (needsStepJump(player, vx, vz, rise)) {
                var profile = MovementProfile.atTakeoff(player);
                if (rise <= profile.maxRise()) {
                    player.jumpFromGround();
                    vy = player.getDeltaMovement().y;
                    player.setOnGround(false);
                }
            }
        } else if (inAir) {
            // 主动起跳跨台阶时保留原版按住 W 的空中前推力，避免撞墙清零水平速度后原地垂直起跳上不去
            vx = curMotion.x * 0.55D + vx * 0.45D;
            vz = curMotion.z * 0.55D + vz * 0.45D;
        }
        player.setDeltaMovement(vx, vy, vz);
        if (horizDist < 1.0e-4D) return true; // 纯垂直攀爬保持原朝向
        // 若 HEAD 通道当前无独立 look_at/look_dir 任务占领，则平滑将头和身体转向前进方向，避免“螃蟹横移”
        float moveYaw = (float) (Math.toDegrees(Math.atan2(-vx, vz)));
        boolean hasHeadTask = false;
        var capSet = player.getCapabilitySet();
        if (capSet != null) {
            for (var running : capSet.runtime().currentTasks()) {
                var capOpt = capSet.registry().findById(running.capabilityId());
                if (capOpt.isPresent() && capOpt.get().channel() == com.angelavatar.mods.capability.CapabilityChannel.HEAD) {
                    hasHeadTask = true;
                    break;
                }
            }
        }
        if (hasHeadTask) {
            player.setYBodyRot(moveYaw);
        } else {
            smoothLookTowards(player, moveYaw, 0.0F, 30.0F, 20.0F);
        }
        return true;
    }

    /** 计算从 {@code eyePos} 看向 {@code target} 所需的 {@code [yaw, pitch]}。 */
    public static float[] computeLookAngles(Vec3 eyePos, Vec3 target) {
        return computeLookAngles(eyePos.x, eyePos.y, eyePos.z, target.x, target.y, target.z);
    }

    /** 纯坐标计算朝向角 {@code [yaw, pitch]}，便于脱离 MC 实体直接测试。 */
    public static float[] computeLookAngles(double eyeX, double eyeY, double eyeZ,
                                            double targetX, double targetY, double targetZ) {
        double dx = targetX - eyeX;
        double dy = targetY - eyeY;
        double dz = targetZ - eyeZ;
        double horiz = Math.hypot(dx, dz);
        float yaw = (float) (Mth.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
        float pitch = (float) (-(Mth.atan2(dy, horiz) * (180.0D / Math.PI)));
        return new float[]{Mth.wrapDegrees(yaw), Mth.clamp(pitch, -90.0F, 90.0F)};
    }

    /** 应用假人朝向（同时同步头部 yaw）。 */
    public static void applyLook(AngelFakePlayer player, float yaw, float pitch) {
        float wrappedYaw = Mth.wrapDegrees(yaw);
        float clampedPitch = Mth.clamp(pitch, -90.0F, 90.0F);
        player.setYRot(wrappedYaw);
        player.setXRot(clampedPitch);
        player.setYHeadRot(wrappedYaw);
        player.setYBodyRot(wrappedYaw);
    }

    /**
     * 按原版生物角速度上限平滑转向目标角度，避免 1 tick 瞬间甩头。
     *
     * @return {@code true} 表示已经基本对准目标角度（误差小于 1.5°）
     */
    public static boolean smoothLookTowards(AngelFakePlayer player, float targetYaw, float targetPitch,
                                            float maxYawStep, float maxPitchStep) {
        float currentYaw = player.getYRot();
        float currentPitch = player.getXRot();
        float clampedTargetPitch = Mth.clamp(targetPitch, -90.0F, 90.0F);

        float nextYaw = Mth.approachDegrees(currentYaw, Mth.wrapDegrees(targetYaw), maxYawStep);
        float nextPitch = Mth.approachDegrees(currentPitch, clampedTargetPitch, maxPitchStep);
        applyLook(player, nextYaw, nextPitch);

        float yawRemain = Math.abs(Mth.degreesDifference(nextYaw, Mth.wrapDegrees(targetYaw)));
        float pitchRemain = Math.abs(nextPitch - clampedTargetPitch);
        return yawRemain <= 1.5F && pitchRemain <= 1.5F;
    }

    /**
     * 按玩家名或实体 UUID 在服务端查找目标实体（优先匹配在线玩家，再查当前维度实体）。
     */
    public static Optional<Entity> findEntity(AngelFakePlayer self, String identifier) {
        return findEntity(self, identifier, Double.MAX_VALUE);
    }

    /**
     * 按名字/UUID/显示名解析同维度实体，并要求与假人的距离不超过 {@code maxDistance}（N10/P18）。
     *
     * <p>没有距离上限时，{@code look_at}/{@code follow} 等于跨墙远程雷达：目标解析只要求同维度，
     * 任意远处的实体都能被"看到"。调用方应传入自己的交互 reach。
     */
    public static Optional<Entity> findEntity(AngelFakePlayer self, String identifier, double maxDistance) {
        if (self == null || identifier == null || identifier.isBlank()) {
            return Optional.empty();
        }
        String trimmed = identifier.trim();
        var server = self.level().getServer();
        if (server != null) {
            ServerPlayer byName = server.getPlayerList().getPlayerByName(trimmed);
            if (byName != null && byName != self && byName.level() == self.level()
                    && self.distanceTo(byName) <= maxDistance) {
                return Optional.of(byName);
            }
        }
        try {
            UUID uuid = UUID.fromString(trimmed);
            Entity entity = self.level().getEntity(uuid);
            if (entity != null && entity != self && self.distanceTo(entity) <= maxDistance) {
                return Optional.of(entity);
            }
        } catch (IllegalArgumentException ignored) {
            // 非 UUID 字符串，忽略
        }
        // 在当前维度按显示名兜底查找附近实体
        for (Entity entity : self.level().getAllEntities()) {
            if (entity != self && trimmed.equalsIgnoreCase(entity.getName().getString())
                    && self.distanceTo(entity) <= maxDistance) {
                return Optional.of(entity);
            }
        }
        return Optional.empty();
    }

    /**
     * 计算眼睛位置到目标 3D 碰撞箱的最短距离（与原版 {@code Player#entityInteractionRange} / 方块触及判定一致）。
     */
    public static double eyeDistanceToBox(Vec3 eye, AABB box) {
        double dx = Math.max(0.0D, Math.max(box.minX - eye.x, eye.x - box.maxX));
        double dy = Math.max(0.0D, Math.max(box.minY - eye.y, eye.y - box.maxY));
        double dz = Math.max(0.0D, Math.max(box.minZ - eye.z, eye.z - box.maxZ));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * 检查假人眼睛到目标方块 1×1×1 包围盒的最短距离是否在原版方块触及距离内（默认 4.5 格）。
     */
    public static boolean isWithinBlockReach(AngelFakePlayer player, BlockPos pos) {
        if (player == null || pos == null) {
            return false;
        }
        double reach = player.blockInteractionRange();
        return eyeDistanceToBox(player.getEyePosition(), new AABB(pos)) <= reach;
    }

    /**
     * 通过当前生效的可选模型加载器桥接触发假人表情/动画（YSM / Fox，未安装时安全返回 false）。
     */
    public static boolean playFoxEmote(AngelFakePlayer player, String animName) {
        return ModelLoaderBridges.active().playEmote(player, animName);
    }

    /** 停止当前可选模型加载器播放的表情/动画。 */
    public static void stopFoxEmote(AngelFakePlayer player) {
        ModelLoaderBridges.active().stopEmote(player);
    }
}
