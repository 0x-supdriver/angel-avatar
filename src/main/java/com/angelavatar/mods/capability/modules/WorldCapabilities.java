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
    public static final int FISH = CapabilityId.encode(CapabilityId.MODULE_WORLD, 0x02);

    private WorldCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                MINE,
                "mine",
                "拟真挖掘指定坐标的方块（5 格内可破坏方块，含切工具、挥手与方块裂纹进度）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.required("y", ParamSchema.ParamType.INT, "-64..320"),
                        ParamSchema.required("z", ParamSchema.ParamType.INT, "-30000000..30000000")
                ),
                new MineHandler()
        ));

        registry.register(new Capability(
                PLACE,
                "place",
                "拟真在指定坐标放置方块（5 格内，走原版右键支撑面；若悬空则自动先搭临时支架再挖除还原）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.required("y", ParamSchema.ParamType.INT, "-64..320"),
                        ParamSchema.required("z", ParamSchema.ParamType.INT, "-30000000..30000000")
                ),
                new PlaceHandler()
        ));

        registry.register(new Capability(
                FISH,
                "fish",
                "自动钓鱼（支持岸上与船上）：自动切换鱼竿抛竿，本地监测浮标咬钩并自动收杆",
                CapabilityChannel.HAND,
                true,
                true,
                20,
                List.of(
                        ParamSchema.optional("max_duration_ticks", ParamSchema.ParamType.INT, 600, "100..2400")
                ),
                new FishHandler()
        ));
    }

    /** 拟真逐帧挖掘处理器：转头看向方块、自动切换快捷栏最佳工具、按原版硬度累计裂纹并挥手。 */
    private static final class MineHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_POS = "mine_pos";
        private static final String KEY_PROGRESS = "mine_progress";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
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
            task.putState(KEY_POS, pos);
            task.putState(KEY_PROGRESS, 0.0F);
            return CapabilityResult.accepted(task.uuid(), "开始拟真挖掘方块 (" + x + ", " + y + ", " + z + ")。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            BlockPos pos = task.getState(KEY_POS, BlockPos.class);
            if (player == null || !player.isAlive() || pos == null) {
                return true;
            }
            Level level = player.level();
            if (player.distanceToSqr(Vec3.atCenterOf(pos)) > 25.0D) {
                level.destroyBlockProgress(player.getId(), pos, -1);
                return true;
            }
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.getDestroySpeed(level, pos) < 0.0F) {
                level.destroyBlockProgress(player.getId(), pos, -1);
                return true;
            }
            SurvivalCapabilities.lookAtPos(player, Vec3.atCenterOf(pos));
            SurvivalCapabilities.selectBestToolInHotbar(player, state);
            if (ctx.gameTime() % 4L == 0L) {
                player.swing(InteractionHand.MAIN_HAND, true);
            }
            float step = Math.max(0.015F, state.getDestroyProgress(player, level, pos));
            Float prev = task.getState(KEY_PROGRESS, Float.class);
            float next = (prev == null ? 0.0F : prev) + step;
            if (next >= 1.0F) {
                level.destroyBlockProgress(player.getId(), pos, -1);
                level.destroyBlock(pos, true, player);
                return true;
            }
            level.destroyBlockProgress(player.getId(), pos, Math.min(9, (int) (next * 10.0F)));
            task.putState(KEY_PROGRESS, next);
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            BlockPos pos = task.getState(KEY_POS, BlockPos.class);
            if (player != null && pos != null) {
                player.level().destroyBlockProgress(player.getId(), pos, -1);
            }
        }
    }

    /**
     * 拟真方块放置处理器：
     * <ul>
     *   <li>若目标坐标已有真实相邻支撑面，直接切方块到主手并通过原版 {@code gameMode.useItemOn} 右键放置。</li>
     *   <li>若目标悬空（6 面均无支撑），自动执行多 tick 延伸支架流程：先放临时支架 → 放目标方块 → 拟真挖除临时支架。</li>
     * </ul>
     */
    private static final class PlaceHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_TARGET = "place_target";
        private static final String KEY_SCAFFOLD = "place_scaffold";
        private static final String KEY_STAGE = "place_stage"; // 0=放目标, 1=拆支架
        private static final String KEY_NEXT_TICK = "place_next_tick";
        private static final String KEY_DIG_PROGRESS = "place_dig_progress";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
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
            // 优先直接依托相邻支撑面放置
            if (RealisticBlockHelper.findSupportFace(level, pos).isPresent()) {
                boolean ok = RealisticBlockHelper.placeBlockRealistically(player, pos, RealisticBlockHelper::isSolidBlockItem);
                return ok
                        ? CapabilityResult.success("已在 (" + x + ", " + y + ", " + z + ") 放置方块。")
                        : CapabilityResult.failed("背包中没有可放置的实心方块或放置被拦截。");
            }
            // 目标悬空：寻找单跳临时支架位，模拟真人搭支架延伸后拆掉支架
            var scaffoldOpt = RealisticBlockHelper.findScaffoldSpot(player, pos);
            if (scaffoldOpt.isEmpty()) {
                return CapabilityResult.failed("目标位置悬空且附近无可用支撑面，无法放置。");
            }
            BlockPos scaffoldPos = scaffoldOpt.get();
            if (!RealisticBlockHelper.placeBlockRealistically(player, scaffoldPos, RealisticBlockHelper::isSolidBlockItem)) {
                return CapabilityResult.failed("背包中没有可用于延伸支架的实心方块。");
            }
            task.putState(KEY_TARGET, pos);
            task.putState(KEY_SCAFFOLD, scaffoldPos);
            task.putState(KEY_STAGE, 0);
            task.putState(KEY_NEXT_TICK, ctx.gameTime() + 4L);
            task.putState(KEY_DIG_PROGRESS, 0.0F);
            return CapabilityResult.accepted(task.uuid(),
                    "目标悬空，已放置临时支架并准备延伸放置 (" + x + ", " + y + ", " + z + ")。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            BlockPos target = task.getState(KEY_TARGET, BlockPos.class);
            BlockPos scaffold = task.getState(KEY_SCAFFOLD, BlockPos.class);
            Integer stage = task.getState(KEY_STAGE, Integer.class);
            if (player == null || !player.isAlive() || target == null || scaffold == null || stage == null) {
                return true;
            }
            Long nextTick = task.getState(KEY_NEXT_TICK, Long.class);
            if (nextTick != null && ctx.gameTime() < nextTick) {
                return false;
            }
            Level level = player.level();
            if (stage == 0) {
                RealisticBlockHelper.placeBlockRealistically(player, target, RealisticBlockHelper::isSolidBlockItem);
                task.putState(KEY_STAGE, 1);
                task.putState(KEY_NEXT_TICK, ctx.gameTime() + 3L);
                return false;
            }
            // stage == 1：拟真挖除临时支架
            BlockState scState = level.getBlockState(scaffold);
            if (scState.isAir() || scState.getDestroySpeed(level, scaffold) < 0.0F) {
                level.destroyBlockProgress(player.getId(), scaffold, -1);
                return true;
            }
            SurvivalCapabilities.lookAtPos(player, Vec3.atCenterOf(scaffold));
            SurvivalCapabilities.selectBestToolInHotbar(player, scState);
            if (ctx.gameTime() % 4L == 0L) {
                player.swing(InteractionHand.MAIN_HAND, true);
            }
            float step = Math.max(0.02F, scState.getDestroyProgress(player, level, scaffold));
            Float prev = task.getState(KEY_DIG_PROGRESS, Float.class);
            float next = (prev == null ? 0.0F : prev) + step;
            if (next >= 1.0F) {
                level.destroyBlockProgress(player.getId(), scaffold, -1);
                level.destroyBlock(scaffold, true, player);
                return true;
            }
            level.destroyBlockProgress(player.getId(), scaffold, Math.min(9, (int) (next * 10.0F)));
            task.putState(KEY_DIG_PROGRESS, next);
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            BlockPos scaffold = task.getState(KEY_SCAFFOLD, BlockPos.class);
            if (player != null && scaffold != null) {
                player.level().destroyBlockProgress(player.getId(), scaffold, -1);
            }
        }
    }

    private static final class FishHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_END_TICK = "fish_end_tick";
        private static final String KEY_CAST_TICK = "fish_cast_tick";
        private static final String KEY_HAND = "fish_hand";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            InteractionHand hand = selectFishingRod(player);
            if (hand == null) {
                return CapabilityResult.failed("主副手及快捷栏中未找到钓鱼竿。");
            }
            int maxDur = args.get("max_duration_ticks") instanceof Number n ? n.intValue() : 600;
            task.putState(KEY_END_TICK, ctx.gameTime() + maxDur);
            task.putState(KEY_CAST_TICK, ctx.gameTime());
            task.putState(KEY_HAND, hand);

            if (player.fishing == null) {
                player.swing(hand, true);
                player.gameMode.useItem(player, player.level(), player.getItemInHand(hand), hand);
            }
            return CapabilityResult.accepted(task.uuid(), "已抛竿，等待浮标咬钩（最长 " + maxDur + " tick）。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            InteractionHand hand = task.getState(KEY_HAND, InteractionHand.class);
            if (hand == null) {
                hand = InteractionHand.MAIN_HAND;
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            Long castTick = task.getState(KEY_CAST_TICK, Long.class);
            var hook = player.fishing;
            if (hook == null) {
                return true;
            }
            if (endTick != null && ctx.gameTime() >= endTick) {
                reelIn(player, hand);
                return true;
            }
            long elapsed = castTick != null ? (ctx.gameTime() - castTick) : 0L;
            boolean hookedEntity = hook.getHookedIn() != null;
            boolean bobberBite = elapsed >= 40L && hook.isInWater() && hook.getDeltaMovement().y < -0.08D;
            if (hookedEntity || bobberBite) {
                reelIn(player, hand);
                return true;
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null && player.fishing != null) {
                InteractionHand hand = task.getState(KEY_HAND, InteractionHand.class);
                reelIn(player, hand != null ? hand : InteractionHand.MAIN_HAND);
            }
        }

        private static void reelIn(AngelFakePlayer player, InteractionHand hand) {
            ItemStack rod = player.getItemInHand(hand);
            if (rod.getItem() instanceof net.minecraft.world.item.FishingRodItem) {
                player.swing(hand, true);
                player.gameMode.useItem(player, player.level(), rod, hand);
            }
        }

        private static InteractionHand selectFishingRod(AngelFakePlayer player) {
            if (player.getMainHandItem().getItem() instanceof net.minecraft.world.item.FishingRodItem) {
                return InteractionHand.MAIN_HAND;
            }
            if (player.getOffhandItem().getItem() instanceof net.minecraft.world.item.FishingRodItem) {
                return InteractionHand.OFF_HAND;
            }
            Inventory inv = player.getInventory();
            for (int i = 0; i < 9; i++) {
                if (inv.getItem(i).getItem() instanceof net.minecraft.world.item.FishingRodItem) {
                    inv.setSelectedSlot(i);
                    return InteractionHand.MAIN_HAND;
                }
            }
            return null;
        }
    }
}
