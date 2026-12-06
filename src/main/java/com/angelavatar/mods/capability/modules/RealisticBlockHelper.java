package com.angelavatar.mods.capability.modules;

import java.util.Optional;
import java.util.function.Predicate;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 拟真方块放置引擎：
 * <ul>
 *   <li>绝不凭空 {@code setBlock}，始终查找真实相邻支撑面并调用原版 {@code gameMode.useItemOn}。</li>
 *   <li>若目标方块位于背包 9–35 格，自动交换到快捷栏并切换主手选中，客户端可真实看到手持方块。</li>
 *   <li>当目标位置悬空（6 面均无支撑）时，提供单跳临时支架位置搜索，供调用方实现“先搭支架 → 放目标 → 拆支架”。</li>
 * </ul>
 */
public final class RealisticBlockHelper {

    /** 寻找相邻支撑面的优先级：先踩底面，再靠四侧，最后挂顶面。 */
    private static final Direction[] SUPPORT_PRIORITY = {
            Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP
    };

    private RealisticBlockHelper() {
    }

    public record SupportFace(BlockPos supportPos, Direction clickFace, Vec3 hitLocation) {
    }

    /** 查找 {@code targetPos} 的一个真实非可替换相邻支撑面。 */
    public static Optional<SupportFace> findSupportFace(Level level, BlockPos targetPos) {
        for (Direction offset : SUPPORT_PRIORITY) {
            BlockPos neighbor = targetPos.relative(offset);
            BlockState state = level.getBlockState(neighbor);
            if (!state.isAir() && !state.canBeReplaced() && !state.getCollisionShape(level, neighbor).isEmpty()) {
                Direction clickFace = offset.getOpposite();
                Vec3 center = Vec3.atCenterOf(neighbor);
                Vec3 hitPos = center.add(
                        clickFace.getStepX() * 0.5D,
                        clickFace.getStepY() * 0.5D,
                        clickFace.getStepZ() * 0.5D
                );
                return Optional.of(new SupportFace(neighbor, clickFace, hitPos));
            }
        }
        return Optional.empty();
    }

    /**
     * 当 {@code targetPos} 悬空（无直接支撑面）时，在紧邻 6 个方向中寻找一个可作为临时支架的过渡格
     * （该过渡格本身可替换、不与假人身体重叠、且自身拥有真实相邻支撑面）。
     */
    public static Optional<BlockPos> findScaffoldSpot(AngelFakePlayer player, BlockPos targetPos) {
        Level level = player.level();
        BlockPos feet = player.blockPosition();
        BlockPos head = feet.above();
        for (Direction dir : SUPPORT_PRIORITY) {
            BlockPos candidate = targetPos.relative(dir);
            if (candidate.equals(feet) || candidate.equals(head)) {
                continue;
            }
            if (!level.getBlockState(candidate).canBeReplaced()) {
                continue;
            }
            if (!GameInteractionHelper.isWithinBlockReach(player, candidate)) {
                continue;
            }
            if (findSupportFace(level, candidate).isPresent()) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    /**
     * 将满足条件的方块物品从背包（0–35 格）切至主手第 0 格（与 {@link HandItemSwitcher} 统一主手槽位约定）。
     *
     * @return 主手槽位（0），未找到返回 {@code -1}
     */
    public static int bringBlockToMainHand(AngelFakePlayer player, Predicate<ItemStack> matcher) {
        Inventory inv = player.getInventory();
        inv.setSelectedSlot(HandItemSwitcher.MAIN_HAND_SLOT);
        if (matcher.test(inv.getItem(HandItemSwitcher.MAIN_HAND_SLOT))) {
            return HandItemSwitcher.MAIN_HAND_SLOT;
        }
        for (int i = 1; i < 36; i++) {
            if (matcher.test(inv.getItem(i))) {
                HandItemSwitcher.swapSlots(inv, HandItemSwitcher.MAIN_HAND_SLOT, i);
                return HandItemSwitcher.MAIN_HAND_SLOT;
            }
        }
        return -1;
    }

    /** 通用实心整块方块匹配器（排除栅栏/墙等 1.5 格高碰撞箱、床/门/容器以及会下落的沙砾）。 */
    public static boolean isSolidBlockItem(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) {
            return false;
        }
        var block = blockItem.getBlock();
        BlockState state = block.defaultBlockState();
        return state.blocksMotion()
                && !state.hasBlockEntity()
                && !(block instanceof net.minecraft.world.level.block.FenceBlock)
                && !(block instanceof net.minecraft.world.level.block.WallBlock)
                && !(block instanceof net.minecraft.world.level.block.FenceGateBlock)
                && !(block instanceof net.minecraft.world.level.block.BedBlock)
                && !(block instanceof net.minecraft.world.level.block.DoorBlock)
                && !(block instanceof net.minecraft.world.level.block.FallingBlock);
    }

    /**
     * 在主手第 0 格已就绪目标方块的前提下，直接对真实相邻支撑面调用原版 {@code gameMode.useItemOn} 放置。
     */
    public static boolean placeMainHandOnSupport(AngelFakePlayer player, BlockPos targetPos) {
        Level level = player.level();
        if (!level.getBlockState(targetPos).canBeReplaced()) {
            return false;
        }
        Optional<SupportFace> supportOpt = findSupportFace(level, targetPos);
        if (supportOpt.isEmpty()) {
            return false;
        }
        SupportFace support = supportOpt.get();
        player.getInventory().setSelectedSlot(HandItemSwitcher.MAIN_HAND_SLOT);
        ItemStack mainHand = player.getMainHandItem();
        if (mainHand.isEmpty()) {
            return false;
        }
        BlockHitResult hit = new BlockHitResult(support.hitLocation(), support.clickFace(), support.supportPos(), false);
        player.swing(InteractionHand.MAIN_HAND, true);
        InteractionResult res = player.gameMode.useItemOn(player, level, mainHand, InteractionHand.MAIN_HAND, hit);
        return res.consumesAction() || !level.getBlockState(targetPos).canBeReplaced();
    }

    /**
     * 通过原版 {@code gameMode.useItemOn} 拟真放置方块：
     * 切方块到主手第 0 格 → 查找真实相邻支撑面 → 转头看向点击面 → 挥手右键放置。
     */
    public static boolean placeBlockRealistically(
            AngelFakePlayer player,
            BlockPos targetPos,
            Predicate<ItemStack> blockMatcher
    ) {
        Level level = player.level();
        if (!level.getBlockState(targetPos).canBeReplaced()) {
            return false;
        }
        Optional<SupportFace> supportOpt = findSupportFace(level, targetPos);
        if (supportOpt.isEmpty()) {
            return false;
        }
        int hotbarSlot = bringBlockToMainHand(player, blockMatcher);
        if (hotbarSlot < 0) {
            return false;
        }
        SupportFace support = supportOpt.get();
        float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), support.hitLocation());
        GameInteractionHelper.applyLook(player, angles[0], angles[1]);

        return placeMainHandOnSupport(player, targetPos);
    }

    private static int findEmptyHotbarSlot(Inventory inv) {
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).isEmpty()) {
                return i;
            }
        }
        return -1;
    }
}
