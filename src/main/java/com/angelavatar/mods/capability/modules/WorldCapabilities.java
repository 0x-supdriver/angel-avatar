package com.angelavatar.mods.capability.modules;

import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.Capability;
import com.angelavatar.mods.capability.CapabilityChannel;
import com.angelavatar.mods.capability.CapabilityId;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.ParamSchema;
import com.angelavatar.mods.capability.Task;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 0x6 世界编辑与生产子模块：mine / place。
 */
public final class WorldCapabilities {

    public static final int MINE = CapabilityId.encode(CapabilityId.MODULE_WORLD, 0x00);
    public static final int PLACE = CapabilityId.encode(CapabilityId.MODULE_WORLD, 0x01);

    private WorldCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                MINE,
                "mine",
                "挖掘指定坐标的方块（5 格内可破坏方块）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.required("y", ParamSchema.ParamType.INT, "-64..320"),
                        ParamSchema.required("z", ParamSchema.ParamType.INT, "-30000000..30000000")
                ),
                WorldCapabilities::handleMine
        ));

        registry.register(new Capability(
                PLACE,
                "place",
                "在指定坐标放置背包中的实心方块（5 格内）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.required("y", ParamSchema.ParamType.INT, "-64..320"),
                        ParamSchema.required("z", ParamSchema.ParamType.INT, "-30000000..30000000")
                ),
                WorldCapabilities::handlePlace
        ));
    }

    private static CapabilityResult handleMine(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        int x = ((Number) args.get("x")).intValue();
        int y = ((Number) args.get("y")).intValue();
        int z = ((Number) args.get("z")).intValue();
        BlockPos pos = new BlockPos(x, y, z);
        if (player.distanceToSqr(Vec3.atCenterOf(pos)) > 25.0D) {
            return CapabilityResult.failed("目标方块距离超过 5 格。");
        }
        Level level = player.level();
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.getDestroySpeed(level, pos) < 0.0F) {
            return CapabilityResult.failed("目标位置为空气或不可破坏方块。");
        }
        player.swing(InteractionHand.MAIN_HAND, true);
        level.destroyBlock(pos, true, player);
        return CapabilityResult.success("已挖掘方块 (" + x + ", " + y + ", " + z + ")。");
    }

    private static CapabilityResult handlePlace(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        int x = ((Number) args.get("x")).intValue();
        int y = ((Number) args.get("y")).intValue();
        int z = ((Number) args.get("z")).intValue();
        BlockPos pos = new BlockPos(x, y, z);
        if (player.distanceToSqr(Vec3.atCenterOf(pos)) > 25.0D) {
            return CapabilityResult.failed("目标位置距离超过 5 格。");
        }
        Level level = player.level();
        if (!level.getBlockState(pos).canBeReplaced()) {
            return CapabilityResult.failed("目标位置已有非可替换方块。");
        }
        Inventory inv = player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.getItem() instanceof BlockItem blockItem) {
                player.swing(InteractionHand.MAIN_HAND, true);
                boolean ok = level.setBlock(pos, blockItem.getBlock().defaultBlockState(), Block.UPDATE_ALL);
                if (ok && !player.isCreative()) {
                    stack.shrink(1);
                }
                return ok
                        ? CapabilityResult.success("已在 (" + x + ", " + y + ", " + z + ") 放置方块。")
                        : CapabilityResult.failed("放置方块失败。");
            }
        }
        return CapabilityResult.failed("背包中没有可放置的方块。");
    }
}
