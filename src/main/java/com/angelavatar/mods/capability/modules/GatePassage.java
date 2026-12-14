package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.entity.AngelFakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** 每个移动任务独立记录自己打开的门，绝不接管本来就开着的门。 */
final class GatePassage {
    private BlockPos gate;
    private Level level;
    private BlockState opened;
    private boolean entered;
    private Direction crossing;

    // 开门时记录通行方向，避免反向进入时在门前就把门关上。
    private double crossingProgress(Vec3 position) {
        return (position.x - gate.getX() - 0.5D) * crossing.getStepX()
                + (position.z - gate.getZ() - 0.5D) * crossing.getStepZ();
    }
    private int turningTicks;
    private int plateTicks;
    private long retryAfter;
    private float travelYaw;
    private boolean turnBack;

    static boolean woodenDoor(BlockState state) {
        return state.is(BlockTags.WOODEN_DOORS) && state.getBlock() instanceof DoorBlock door
                && door.type().canOpenByHand();
    }

    static boolean hasUpperHalf(Level world, BlockPos pos, BlockState lower) {
        BlockState upper = world.getBlockState(pos.above());
        return lower.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER
                && upper.is(lower.getBlock()) && upper.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER;
    }

    boolean mustFinishCrossing(Vec3 target) {
        return gate != null && crossingProgress(target) > 0
                && (!woodenDoor(opened) || !new AABB(gate).inflate(0.3D, 0, 0.3D).contains(target));
    }

    // 返回 true 表示本 tick 停步转身，调用方暂缓到达判定和卡死计时。
    boolean afterCrossing(AngelFakePlayer player) {
        if (turnBack) {
            if (++turningTicks > 10 || GameInteractionHelper.smoothLookTowards(player, travelYaw, 0, 36, 30)) {
                clear();
            }
            return true;
        }
        if (gate == null) return false;
        if (level != player.level() || !level.isLoaded(gate) || level.getBlockState(gate) != opened
                || !GameInteractionHelper.isWithinBlockReach(player, gate)) {
            clear();
            return false;
        }
        AABB doorway = new AABB(gate).expandTowards(0, 0.5D, 0);
        if (player.getBoundingBox().intersects(doorway)) {
            entered = true;
            // 栅栏门允许人在门格内关门。中心越过门板后即可回身，不等碰撞箱离开整格。
            if (woodenDoor(opened) || crossingProgress(player.position()) <= 0) return false;
        }
        if (!entered) return false;
        if (turningTicks == 0) travelYaw = player.getYRot();
        if (++turningTicks > 20) {
            clear();
            return false;
        }
        if (!stopAndFace(player, gate)) return true;
        // 交互可能被保护插件拒绝；只在门仍保持自己打开时的状态才有限重试。
        if (turningTicks > 5 && turningTicks % 5 != 0) return true;
        useGate(player, gate);
        if (level.getBlockState(gate) == opened) return true;
        clear();
        turnBack = true;
        return true;
    }

    boolean openAhead(AngelFakePlayer player, Vec3 target) {
        if (gate != null || !player.onGround() || player.level().getGameTime() < retryAfter) return false;
        Vec3 offset = target.subtract(player.position()).multiply(1, 0, 1);
        double distance = offset.length();
        if (distance < 0.01D) return false;
        BlockPos pos = BlockPos.containing(player.position().add(offset.scale(Math.min(1, 1.1D / distance))));
        Level world = player.level();
        BlockState state = world.getBlockState(pos);
        boolean door = woodenDoor(state);
        if ((!door && !(state.getBlock() instanceof FenceGateBlock)) || state.getValue(BlockStateProperties.OPEN)
                || state.getValue(BlockStateProperties.POWERED)
                || (door ? !hasUpperHalf(world, pos, state)
                         : !world.getBlockState(pos.above()).getCollisionShape(world, pos.above()).isEmpty())
                || !GameInteractionHelper.isWithinBlockReach(player, pos)) {
            turningTicks = 0;
            plateTicks = 0;
            return false;
        }
        // 直走和异步寻路等待期间也可能遇到门，侧向经过时不要触发交互。
        Direction facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        if (!alignedForPassage(facing.getAxis() == Direction.Axis.X,
                player.getX() - pos.getX() - 0.5D, player.getZ() - pos.getZ() - 0.5D,
                offset.x, offset.z)) return false;
        // 只踩门边一步内的压力板。门已通电时上面的判断会直接放行，由红石自行关门。
        if (plateTicks < 12) {
            Vec3 plate = nearbyPlate(world, pos, player.position());
            if (plate != null) {
                plateTicks++;
                if (plate.distanceToSqr(player.position()) > 0.04D) {
                    GameInteractionHelper.stepTowards(player, plate, false);
                } else {
                    player.setDeltaMovement(0, player.getDeltaMovement().y, 0);
                }
                return true;
            }
        }
        if (++turningTicks > 12) {
            turningTicks = 0;
            retryAfter = world.getGameTime() + 40;
            return false;
        }
        if (!stopAndFace(player, pos)) return true;
        turningTicks = 0;
        useGate(player, pos);
        BlockState result = world.getBlockState(pos);
        if (result.is(state.getBlock()) && result.getValue(BlockStateProperties.OPEN)
                && !result.getValue(BlockStateProperties.POWERED)) {
            gate = pos;
            level = world;
            opened = result;
            crossing = facing;
            if (crossingProgress(player.position()) > 0) crossing = crossing.getOpposite();
            entered = player.getBoundingBox().intersects(new AABB(pos));
        } else {
            // 领地保护等拒绝交互时交还给正常的卡住检测。
            retryAfter = world.getGameTime() + 60;
        }
        return true;
    }

    static boolean alignedForPassage(boolean alongX, double x, double z, double dx, double dz) {
        double lateral = alongX ? z : x;
        double forward = alongX ? dx : dz;
        return Math.abs(lateral) <= 0.35D && Math.abs(forward) > Math.abs(alongX ? dz : dx)
                && (alongX ? x : z) * forward <= 0;
    }

    private static Vec3 nearbyPlate(Level world, BlockPos gate, Vec3 playerPos) {
        Vec3 nearest = null;
        double best = 1.1D * 1.1D;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos pos = gate.relative(dir);
            if (!world.isLoaded(pos) || !world.getBlockState(pos).is(BlockTags.PRESSURE_PLATES)) continue;
            Vec3 center = Vec3.atBottomCenterOf(pos);
            double distance = center.distanceToSqr(playerPos);
            if (distance < best) {
                best = distance;
                nearest = center;
            }
        }
        return nearest;
    }

    // 打开后木门贴在侧边，瞄准上半扇的实际形状，避免朝空门洞点击。
    private static Vec3 aimPoint(Level world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        if (!woodenDoor(state)) return Vec3.atCenterOf(pos);
        return state.getShape(world, pos).bounds().getCenter().add(pos.getX(), pos.getY() + 1, pos.getZ());
    }

    private static boolean stopAndFace(AngelFakePlayer player, BlockPos pos) {
        player.setSprinting(false);
        player.setDeltaMovement(0, player.getDeltaMovement().y, 0);
        float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), aimPoint(player.level(), pos));
        return GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 36, 30);
    }

    private static void useGate(AngelFakePlayer player, BlockPos pos) {
        var hit = player.level().clip(new ClipContext(player.getEyePosition(), aimPoint(player.level(), pos),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        if (hit.getType() != HitResult.Type.BLOCK) return;
        BlockState state = player.level().getBlockState(pos);
        if (woodenDoor(state)) {
            if (!hasUpperHalf(player.level(), pos, state) || !hit.getBlockPos().equals(pos.above())) return;
        } else if (!hit.getBlockPos().equals(pos)) return;
        boolean sneak = player.isShiftKeyDown();
        try {
            player.setShiftKeyDown(false);
            player.swing(InteractionHand.MAIN_HAND, true);
            player.gameMode.useItemOn(player, player.level(), player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        } finally {
            player.setShiftKeyDown(sneak);
        }
    }

    void clear() {
        turnBack = false;
        gate = null;
        level = null;
        opened = null;
        entered = false;
        crossing = null;
        turningTicks = 0;
        plateTicks = 0;
        retryAfter = 0;
    }
}
