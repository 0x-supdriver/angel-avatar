package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.entity.AngelFakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** 潜行倒退到边沿，准星稳定命中原支撑块的外侧面才右键，再退到新桥面中心。 */
final class BridgeStep {
    enum Result { WAIT, DONE, FAILED }
    private final BlockPos base;
    private final Direction face;
    private final Vec3 edge, landing;
    private int aimed;
    private boolean placed;

    BridgeStep(BlockPos from, BlockPos to) {
        base = from.below();
        face = Direction.getApproximateNearest(to.getX() - from.getX(), 0, to.getZ() - from.getZ());
        // 身体中心探出 0.16 格，保留约 0.14 格的碰撞箱支撑。
        edge = Vec3.atBottomCenterOf(from).add(face.getStepX() * .66, 0, face.getStepZ() * .66);
        landing = Vec3.atBottomCenterOf(to);
    }

    Vec3 edge() { return edge; }

    // 用边缘站位计算朝向，避免越过棱边时水平朝向突然翻转 180°。
    float[] aimAngles(double eyeY) {
        Vec3 aim = Vec3.atCenterOf(base).add(face.getStepX() * .5, .15, face.getStepZ() * .5);
        return GameInteractionHelper.computeLookAngles(new Vec3(edge.x, eyeY, edge.z), aim);
    }

    boolean aimedAtSide(BlockHitResult hit) {
        boolean valid = hit.getType() == HitResult.Type.BLOCK && !hit.isInside()
                && hit.getBlockPos().equals(base) && hit.getDirection() == face;
        aimed = valid ? aimed + 1 : 0;
        return aimed >= 3;
    }

    Result tick(AngelFakePlayer player) {
        var level = player.level();
        BlockPos target = base.relative(face);
        player.setShiftKeyDown(true);
        if (!player.onGround() || !level.isLoaded(base) || !level.isLoaded(target)
                || Math.abs(player.getY() - landing.y) > .05
                || player.position().distanceToSqr(placed ? landing : edge) > 1.1) return Result.FAILED;
        if (placed) {
            if (level.getBlockState(target).isAir()) return Result.FAILED;
            return backUp(player, landing) ? Result.DONE : Result.WAIT;
        }
        if (!player.getOnPos().equals(base) || !level.getBlockState(target).isAir()
                || RealisticBlockHelper.bringBlockToMainHand(player, LocomotionCapabilities::isLowValueBlockItem) < 0)
            return Result.FAILED;

        Vec3 eye = player.getEyePosition();
        float[] angles = aimAngles(eye.y);
        boolean aligned = GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 24, 16);
        if (!aligned || !player.isCrouching() || !backUp(player, edge)) {
            aimed = 0;
            return Result.WAIT;
        }
        var hit = level.clip(new ClipContext(eye, eye.add(player.getLookAngle().scale(player.blockInteractionRange())),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        if (!aimedAtSide(hit)) return Result.WAIT;
        player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        player.swing(InteractionHand.MAIN_HAND, true);
        placed = !level.getBlockState(target).isAir();
        return placed ? Result.WAIT : Result.FAILED;
    }

    private static boolean backUp(AngelFakePlayer player, Vec3 point) {
        double dx = point.x - player.getX(), dz = point.z - player.getZ();
        double distance = Math.hypot(dx, dz);
        if (distance < .015) return true;
        double scale = Math.min(1, .065 / distance);
        player.setDeltaMovement(dx * scale, player.getDeltaMovement().y, dz * scale);
        return false;
    }
}
