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
                "拟真在指定坐标放置方块（5 格内，轮询切方块到主手、平滑转头瞄准相邻实心支撑面并右键放置）",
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

    /** 拟真逐帧挖掘处理器：轮询切出最佳工具、平滑转头看向方块、按原版硬度累计裂纹并挥手。 */
    private static final class MineHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_POS = "mine_pos";
        private static final String KEY_PROGRESS = "mine_progress";
        private static final String KEY_SWITCH = "mine_switch";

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
            task.putState(KEY_SWITCH, HandItemSwitcher.beginBestTool(player, state));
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
            HandItemSwitcher.Session switcher = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
            if (switcher != null && switcher.step(player, ctx.gameTime()) == HandItemSwitcher.Status.ROLLING) {
                float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), Vec3.atCenterOf(pos));
                GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 32.0F, 24.0F);
                return false;
            }
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), Vec3.atCenterOf(pos));
            GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 36.0F, 28.0F);
            if (ctx.gameTime() % 4L == 0L) {
                player.swing(InteractionHand.MAIN_HAND, true);
            }
            float step = Math.max(0.015F, state.getDestroyProgress(player, level, pos));
            Float prev = task.getState(KEY_PROGRESS, Float.class);
            float next = (prev == null ? 0.0F : prev) + step;
            if (next >= 1.0F) {
                level.destroyBlockProgress(player.getId(), pos, -1);
                player.gameMode.destroyBlock(pos);
                return true;
            }
            level.destroyBlockProgress(player.getId(), pos, Math.min(9, (int) (next * 10.0F)));
            task.putState(KEY_PROGRESS, next);
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            HandItemSwitcher.Session switcher = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
            if (switcher != null) {
                switcher.cancel(player);
            }
            BlockPos pos = task.getState(KEY_POS, BlockPos.class);
            if (player != null && pos != null) {
                player.level().destroyBlockProgress(player.getId(), pos, -1);
            }
        }
    }

    /**
     * 拟真方块放置处理器：
     * 1. 通过 {@link HandItemSwitcher} 按序号轮询切出实心方块到主手第 0 格；
     * 2. 平滑转头瞄准相邻实心支撑面的点击点；
     * 3. 挥手调用原版 {@code gameMode.useItemOn} 放置。
     */
    private static final class PlaceHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_POS = "place_pos";
        private static final String KEY_SWITCH = "place_switch";
        private static final String KEY_AIM_START = "place_aim_start";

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
            if (RealisticBlockHelper.findSupportFace(level, pos).isEmpty()) {
                return CapabilityResult.failed("目标位置无相邻实心支撑面，无法放置。");
            }
            HandItemSwitcher.Session switcher = HandItemSwitcher.begin(player, RealisticBlockHelper::isSolidBlockItem);
            if (switcher.isNotFound()) {
                return CapabilityResult.failed("背包中没有可放置的实心方块。");
            }
            task.putState(KEY_POS, pos);
            task.putState(KEY_SWITCH, switcher);
            return CapabilityResult.accepted(task.uuid(), "正在轮询切出方块并瞄准放置 (" + x + ", " + y + ", " + z + ")...");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            BlockPos pos = task.getState(KEY_POS, BlockPos.class);
            if (player == null || !player.isAlive() || pos == null) {
                return true;
            }
            Level level = player.level();
            if (player.distanceToSqr(Vec3.atCenterOf(pos)) > 25.0D || !level.getBlockState(pos).canBeReplaced()) {
                return true;
            }
            var supportOpt = RealisticBlockHelper.findSupportFace(level, pos);
            if (supportOpt.isEmpty()) {
                return true;
            }
            Vec3 hitLoc = supportOpt.get().hitLocation();
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), hitLoc);
            boolean aimed = GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 42.0F, 34.0F);

            HandItemSwitcher.Session switcher = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
            if (switcher != null) {
                HandItemSwitcher.Status st = switcher.step(player, ctx.gameTime());
                if (st == HandItemSwitcher.Status.ROLLING) {
                    return false;
                }
                if (st == HandItemSwitcher.Status.NOT_FOUND) {
                    return true;
                }
            }
            Long aimStart = task.getState(KEY_AIM_START, Long.class);
            if (aimStart == null) {
                task.putState(KEY_AIM_START, ctx.gameTime());
                aimStart = ctx.gameTime();
            }
            if (!aimed && ctx.gameTime() - aimStart < 10L) {
                return false;
            }
            // 快速转头对准后停顿 6 tick（0.3s）模拟真人确认落点，再挥手放置
            Integer holdTicks = task.getState("place_aim_hold", Integer.class);
            int nextHold = (holdTicks == null ? 0 : holdTicks) + 1;
            if (nextHold < 6) {
                task.putState("place_aim_hold", nextHold);
                return false;
            }
            RealisticBlockHelper.placeMainHandOnSupport(player, pos);
            return true;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            HandItemSwitcher.Session switcher = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
            if (switcher != null) {
                switcher.cancel(player);
            }
        }
    }

    private static final class FishHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_END_TICK = "fish_end_tick";
        private static final String KEY_CAST_TICK = "fish_cast_tick";
        private static final String KEY_HAND = "fish_hand";
        private static final String KEY_SWITCH = "fish_switch";
        private static final String KEY_CASTED = "fish_casted";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            int maxDur = args.get("max_duration_ticks") instanceof Number n ? n.intValue() : 600;
            if (player.getOffhandItem().getItem() instanceof net.minecraft.world.item.FishingRodItem) {
                task.putState(KEY_HAND, InteractionHand.OFF_HAND);
                task.putState(KEY_SWITCH, HandItemSwitcher.Session.ready());
            } else {
                HandItemSwitcher.Session switcher = HandItemSwitcher.begin(
                        player, s -> s.getItem() instanceof net.minecraft.world.item.FishingRodItem);
                if (switcher.isNotFound()) {
                    return CapabilityResult.failed("主副手及背包中未找到钓鱼竿。");
                }
                task.putState(KEY_HAND, InteractionHand.MAIN_HAND);
                task.putState(KEY_SWITCH, switcher);
            }
            task.putState(KEY_END_TICK, ctx.gameTime() + maxDur);
            task.putState(KEY_CASTED, player.fishing != null);
            if (player.fishing != null) {
                task.putState(KEY_CAST_TICK, ctx.gameTime());
            }
            return CapabilityResult.accepted(task.uuid(), "正在轮询切出鱼竿并抛竿等待浮标咬钩（最长 " + maxDur + " tick）。");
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
            boolean casted = Boolean.TRUE.equals(task.getState(KEY_CASTED, Boolean.class));
            if (!casted) {
                HandItemSwitcher.Session switcher = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
                if (switcher != null) {
                    HandItemSwitcher.Status st = switcher.step(player, ctx.gameTime());
                    if (st == HandItemSwitcher.Status.ROLLING) {
                        return false;
                    }
                    if (st == HandItemSwitcher.Status.NOT_FOUND) {
                        return true;
                    }
                }
                if (player.fishing == null) {
                    player.swing(hand, true);
                    player.gameMode.useItem(player, player.level(), player.getItemInHand(hand), hand);
                }
                task.putState(KEY_CASTED, true);
                task.putState(KEY_CAST_TICK, ctx.gameTime());
                return false;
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
            HandItemSwitcher.Session switcher = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
            if (switcher != null) {
                switcher.cancel(player);
            }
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
    }
}
