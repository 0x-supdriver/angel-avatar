package com.angelavatar.mods.capability.modules;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.Capability;
import com.angelavatar.mods.capability.CapabilityChannel;
import com.angelavatar.mods.capability.CapabilityHandler;
import com.angelavatar.mods.capability.CapabilityId;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.ParamSchema;
import com.angelavatar.mods.capability.Task;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 0x9 应急生存与保命能力子模块：bury_shelter（挖三填一）/ pillar_up（原地垫高）/ seal_entrance（堵洞）。
 *
 * <p>既可由本地自主保命反射层（{@code SurvivalReflex}）在突发濒危时自动触发，也可由 LLM 主动调用。
 */
public final class SurvivalCapabilities {

    public static final int BURY_SHELTER = CapabilityId.encode(CapabilityId.MODULE_SURVIVAL, 0x00);
    public static final int PILLAR_UP = CapabilityId.encode(CapabilityId.MODULE_SURVIVAL, 0x01);
    public static final int SEAL_ENTRANCE = CapabilityId.encode(CapabilityId.MODULE_SURVIVAL, 0x02);

    private static final Direction[] HORIZONTAL_DIRS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };

    private SurvivalCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                BURY_SHELTER,
                "bury_shelter",
                "应急保命挖三填一：向下挖 3 格落入坑中并在头顶封 1 格实心方块",
                CapabilityChannel.LOCOMOTION,
                false,
                true,
                60,
                List.of(),
                SurvivalCapabilities::handleBuryShelter
        ));

        registry.register(new Capability(
                PILLAR_UP,
                "pillar_up",
                "应急保命原地垫高：循环原地起跳并在脚下垫实心方块以脱离近战围攻",
                CapabilityChannel.LOCOMOTION,
                false,
                true,
                60,
                List.of(
                        ParamSchema.optional("height", ParamSchema.ParamType.INT, 3, "2..6")
                ),
                new PillarUpHandler()
        ));

        registry.register(new Capability(
                SEAL_ENTRANCE,
                "seal_entrance",
                "应急保命堵洞：检测附近宽度小于 3 格的通道入口并用实心方块封堵",
                CapabilityChannel.LOCOMOTION,
                false,
                true,
                40,
                List.of(
                        ParamSchema.optional("max_range", ParamSchema.ParamType.INT, 4, "1..6")
                ),
                SurvivalCapabilities::handleSealEntrance
        ));
    }

    private static CapabilityResult handleBuryShelter(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        Level level = player.level();
        if (findSolidBlockSlot(player) < 0) {
            return CapabilityResult.failed("背包中没有可用于封顶的实心方块。");
        }
        BlockPos feet = player.blockPosition();
        BlockPos p1 = feet.below(1);
        BlockPos p2 = feet.below(2);
        BlockPos p3 = feet.below(3);
        if (!isSafeToDig(level, p1) || !isSafeToDig(level, p2) || !isSafeToDig(level, p3)) {
            return CapabilityResult.failed("脚下 3 格存在不可挖掘方块或液体，取消挖三填一。");
        }

        // 向下挖三格
        player.swing(InteractionHand.MAIN_HAND, true);
        level.destroyBlock(p1, true, player);
        level.destroyBlock(p2, true, player);
        level.destroyBlock(p3, true, player);

        // 落入坑底（脚在 p3，头在 p2，头顶封口在 p1）
        if (player.isPassenger()) {
            player.stopRiding();
        }
        player.setPos(p3.getX() + 0.5D, p3.getY(), p3.getZ() + 0.5D);
        player.setDeltaMovement(0.0D, 0.0D, 0.0D);

        if (placeSolidBlockFromInventory(player, p1)) {
            return CapabilityResult.success("已完成挖三填一保命掩体。");
        }
        return CapabilityResult.failed("已向下挖三格，但封顶方块放置失败。");
    }

    private static CapabilityResult handleSealEntrance(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        int maxRange = args.get("max_range") instanceof Number n ? n.intValue() : 4;
        Optional<List<BlockPos>> entranceOpt = findNarrowEntrance(player, maxRange);
        if (entranceOpt.isEmpty()) {
            return CapabilityResult.failed("附近 " + maxRange + " 格内未发现宽度小于 3 格的可封堵入口。");
        }
        if (findSolidBlockSlot(player) < 0) {
            return CapabilityResult.failed("背包中没有可用于堵洞的实心方块。");
        }

        int placed = 0;
        for (BlockPos pos : entranceOpt.get()) {
            if (placeSolidBlockFromInventory(player, pos)) {
                placed++;
            }
        }
        if (placed == 0) {
            return CapabilityResult.failed("未能成功放置堵洞方块。");
        }
        return CapabilityResult.success("已用 " + placed + " 个方块封堵通道入口。");
    }

    private static final class PillarUpHandler implements CapabilityHandler {
        private static final String KEY_TARGET_HEIGHT = "pillar_target_height";
        private static final String KEY_PLACED = "pillar_placed";
        private static final String KEY_LAST_STEP_TICK = "pillar_last_step_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            if (findSolidBlockSlot(player) < 0) {
                return CapabilityResult.failed("背包中没有可用于垫高的实心方块。");
            }
            int height = args.get("height") instanceof Number n ? n.intValue() : 3;
            task.putState(KEY_TARGET_HEIGHT, height);
            task.putState(KEY_PLACED, 0);
            task.putState(KEY_LAST_STEP_TICK, ctx.gameTime() - 4L);
            return CapabilityResult.accepted(task.uuid(), "开始原地垫高 " + height + " 格。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            int targetHeight = task.getState(KEY_TARGET_HEIGHT, Integer.class);
            int placed = task.getState(KEY_PLACED, Integer.class);
            if (placed >= targetHeight) {
                return true;
            }
            Long lastTick = task.getState(KEY_LAST_STEP_TICK, Long.class);
            if (lastTick != null && (ctx.gameTime() - lastTick) < 4L) {
                return false;
            }
            Level level = player.level();
            BlockPos feet = player.blockPosition();
            if (!level.getBlockState(feet.above(2)).canBeReplaced()) {
                return true; // 头顶受阻，提前结束
            }
            if (findSolidBlockSlot(player) < 0) {
                return true; // 方块耗尽
            }

            // 起跳抬升并在原脚下放置方块
            if (player.isPassenger()) {
                player.stopRiding();
            }
            player.setPos(feet.getX() + 0.5D, feet.getY() + 1.05D, feet.getZ() + 0.5D);
            player.setDeltaMovement(0.0D, 0.0D, 0.0D);
            if (placeSolidBlockFromInventory(player, feet)) {
                task.putState(KEY_PLACED, placed + 1);
                task.putState(KEY_LAST_STEP_TICK, ctx.gameTime());
                return (placed + 1) >= targetHeight;
            }
            return true;
        }
    }

    /**
     * 检测假人周围是否存在宽度小于 3 格（1 格或 2 格宽）的窄通道入口，供 {@code seal_entrance} 与 {@code SurvivalReflex} 共用。
     */
    public static Optional<List<BlockPos>> findNarrowEntrance(AngelFakePlayer player, int maxRange) {
        Level level = player.level();
        BlockPos origin = player.blockPosition();
        int clampedRange = Math.max(1, Math.min(6, maxRange));

        for (int dist = 1; dist <= clampedRange; dist++) {
            for (Direction dir : HORIZONTAL_DIRS) {
                BlockPos center = origin.relative(dir, dist);
                if (!isPassableCell(level, center)) {
                    continue;
                }
                Direction left = dir.getCounterClockWise();
                Direction right = dir.getClockWise();

                // 扫描垂直于通道方向的连通开口宽度
                List<BlockPos> span = new ArrayList<>();
                span.add(center);

                int leftOpen = 0;
                for (int i = 1; i <= 2; i++) {
                    BlockPos p = center.relative(left, i);
                    if (isPassableCell(level, p)) {
                        span.add(p);
                        leftOpen++;
                    } else {
                        break;
                    }
                }
                int rightOpen = 0;
                for (int i = 1; i <= 2; i++) {
                    BlockPos p = center.relative(right, i);
                    if (isPassableCell(level, p)) {
                        span.add(p);
                        rightOpen++;
                    } else {
                        break;
                    }
                }

                // 宽度必须小于 3 格（1 或 2 格），且两侧均有实心墙体夹持
                if (span.size() >= 3) {
                    continue;
                }
                BlockPos leftWall = center.relative(left, leftOpen + 1);
                BlockPos rightWall = center.relative(right, rightOpen + 1);
                if (!isSolidWall(level, leftWall) || !isSolidWall(level, rightWall)) {
                    continue;
                }

                // 收集脚部与头部待封堵坐标（避开假人自身当前位置）
                List<BlockPos> cellsToFill = new ArrayList<>();
                for (BlockPos base : span) {
                    if (!base.equals(origin)) {
                        cellsToFill.add(base);
                        if (level.getBlockState(base.above()).canBeReplaced()) {
                            cellsToFill.add(base.above());
                        }
                    }
                }
                if (!cellsToFill.isEmpty()) {
                    return Optional.of(cellsToFill);
                }
            }
        }
        return Optional.empty();
    }

    public static boolean hasSolidBlockInInventory(AngelFakePlayer player) {
        return findSolidBlockSlot(player) >= 0;
    }

    public static boolean canBuryHere(AngelFakePlayer player) {
        Level level = player.level();
        BlockPos feet = player.blockPosition();
        return isSafeToDig(level, feet.below(1))
                && isSafeToDig(level, feet.below(2))
                && isSafeToDig(level, feet.below(3));
    }

    public static boolean canPillarHere(AngelFakePlayer player) {
        Level level = player.level();
        BlockPos feet = player.blockPosition();
        return level.getBlockState(feet.above(2)).canBeReplaced()
                && level.getBlockState(feet.above(3)).canBeReplaced();
    }

    private static boolean isPassableCell(Level level, BlockPos pos) {
        return level.getBlockState(pos).canBeReplaced()
                && level.getBlockState(pos.above()).canBeReplaced();
    }

    private static boolean isSolidWall(Level level, BlockPos pos) {
        BlockState lower = level.getBlockState(pos);
        BlockState upper = level.getBlockState(pos.above());
        return !lower.canBeReplaced() || !upper.canBeReplaced();
    }

    private static boolean isSafeToDig(Level level, BlockPos pos) {
        if (pos.getY() <= level.getMinY() + 2) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (!state.getFluidState().isEmpty()) {
            return false;
        }
        float speed = state.getDestroySpeed(level, pos);
        return speed >= 0.0F;
    }

    private static int findSolidBlockSlot(AngelFakePlayer player) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.getItem() instanceof BlockItem blockItem) {
                Block block = blockItem.getBlock();
                if (block.defaultBlockState().blocksMotion()) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean placeSolidBlockFromInventory(AngelFakePlayer player, BlockPos pos) {
        Level level = player.level();
        if (!level.getBlockState(pos).canBeReplaced()) {
            return false;
        }
        int slot = findSolidBlockSlot(player);
        if (slot < 0) {
            return false;
        }
        Inventory inv = player.getInventory();
        ItemStack stack = inv.getItem(slot);
        if (!(stack.getItem() instanceof BlockItem blockItem)) {
            return false;
        }
        player.swing(InteractionHand.MAIN_HAND, true);
        boolean ok = level.setBlock(pos, blockItem.getBlock().defaultBlockState(), Block.UPDATE_ALL);
        if (ok && !player.isCreative()) {
            stack.shrink(1);
        }
        return ok;
    }
}
