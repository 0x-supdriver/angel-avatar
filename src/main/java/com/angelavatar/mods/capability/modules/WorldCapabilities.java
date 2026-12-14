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
import com.angelavatar.mods.capability.CapabilityHandler;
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
    public static final int STORE_ITEMS = CapabilityId.encode(CapabilityId.MODULE_WORLD, 0x03);
    public static final int USE_FURNACE = CapabilityId.encode(CapabilityId.MODULE_WORLD, 0x04);
    public static final int CRAFT = CapabilityId.encode(CapabilityId.MODULE_WORLD, 0x05);

    private WorldCapabilities() {
    }

    /** P13：显式世界修改（mine/place/容器写入）一律受 behavior.allow_world_modify 约束。 */
    private static boolean worldModifyAllowed(AngelFakePlayer player) {
        return com.angelavatar.mods.config.AvatarConfig.effectiveBehavior(player.getPlayerId()).allowWorldModify();
    }

    private static CapabilityResult worldModifyDenied() {
        return CapabilityResult.failed("已禁用修改地形（allow_world_modify=false），拒绝该世界修改操作。");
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

        registry.register(new Capability(
                STORE_ITEMS,
                "store_items",
                "向指定坐标的箱子/木桶存入物品（仅支持存入，不支持翻拿；交互玩家容器前建议先征求玩家同意）",
                CapabilityChannel.HAND,
                true,
                true,
                5,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.required("y", ParamSchema.ParamType.INT, "-64..320"),
                        ParamSchema.required("z", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.optional("item", ParamSchema.ParamType.STRING, ""),
                        ParamSchema.optional("count", ParamSchema.ParamType.INT, 0, "0..64")
                ),
                new StoreItemsHandler()
        ));

        registry.register(new Capability(
                USE_FURNACE,
                "use_furnace",
                "交互熔炉/高炉/烟熏炉（put_input 放原料不做可烧校验 / take_input 取回原料 / put_fuel 放燃料 / take_output 取成品 / inspect 看燃烧进度）。"
                        + "常见燃料热值(可烧物品数)：地毯 0.33、木质工具 1、木板 1.5、煤炭/木炭 8、煤炭块 80、岩浆桶 100；交互前建议先询问玩家。",
                CapabilityChannel.HAND,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.required("y", ParamSchema.ParamType.INT, "-64..320"),
                        ParamSchema.required("z", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.required("action", ParamSchema.ParamType.ENUM, "put_input|take_input|put_fuel|take_output|inspect"),
                        ParamSchema.optional("item", ParamSchema.ParamType.STRING, ""),
                        ParamSchema.optional("count", ParamSchema.ParamType.INT, 0, "0..64")
                ),
                (CapabilityHandler.ControlsLook) WorldCapabilities::handleUseFurnace
        ));

        registry.register(new Capability(
                CRAFT,
                "craft",
                "动态检索服务端原版/模组配方并自动合成（支持 2x2 手搓、3x3 工作台、切石机、锻造台；"
                        + "自动探测附近可达工作站，无需手动摆格子；材料不足或缺少工作站时会返回缺失清单与目标完整配方。"
                        + "count 为合成次数；auto_craft_deps 可选开启自动递归合成前置材料，默认跟随配置关闭）",
                CapabilityChannel.HAND,
                true,
                true,
                5,
                List.of(
                        ParamSchema.optional("item", ParamSchema.ParamType.STRING, ""),
                        ParamSchema.optional("count", ParamSchema.ParamType.INT, 1, "1..64"),
                        ParamSchema.optional("station", ParamSchema.ParamType.ENUM, "auto", "auto|hand|crafting_table|stonecutter|smithing"),
                        ParamSchema.optional("recipe_id", ParamSchema.ParamType.STRING, ""),
                        ParamSchema.optional("auto_craft_deps", ParamSchema.ParamType.BOOL, null),
                        ParamSchema.optional("x", ParamSchema.ParamType.INT, null, "-30000000..30000000"),
                        ParamSchema.optional("y", ParamSchema.ParamType.INT, null, "-64..320"),
                        ParamSchema.optional("z", ParamSchema.ParamType.INT, null, "-30000000..30000000")
                ),
                CraftingEngine.createHandler()
        ));
    }

    /** 拟真逐帧挖掘处理器：轮询切出最佳工具、平滑转头看向方块、按原版硬度累计裂纹并挥手。 */
    static final class MineHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_POS = "mine_pos";
        private static final String KEY_PROGRESS = "mine_progress";
        private static final String KEY_SWITCH = "mine_switch";
        private static final String KEY_BLOCK = "mine_block";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            if (!worldModifyAllowed(player)) {
                return worldModifyDenied();
            }
            int x = ((Number) args.get("x")).intValue();
            int y = ((Number) args.get("y")).intValue();
            int z = ((Number) args.get("z")).intValue();
            BlockPos pos = new BlockPos(x, y, z);
            if (!GameInteractionHelper.isWithinBlockReach(player, pos)) {
                return CapabilityResult.failed("目标方块超出原版触及距离（4.5 格），请先用 move 走近。");
            }
            Level level = player.level();
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.getDestroySpeed(level, pos) < 0.0F) {
                return CapabilityResult.failed("目标位置为空气或不可破坏方块。");
            }
            task.putState(KEY_POS, pos);
            task.putState(KEY_BLOCK, state.getBlock());
            task.putState(KEY_PROGRESS, new MiningProgress());
            task.putState(KEY_SWITCH, HandItemSwitcher.beginBestTool(player, state));
            return CapabilityResult.accepted(task.uuid(), "开始拟真挖掘方块 (" + x + ", " + y + ", " + z + ")。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            BlockPos pos = task.getState(KEY_POS, BlockPos.class);
            if (player == null || !player.isAlive() || pos == null) {
                onCancel(ctx, task);
                task.markFailed("挖掘中断：假人或目标不可用");
                return true;
            }
            Level level = player.level();
            boolean allowed = worldModifyAllowed(player);
            if (!allowed || !GameInteractionHelper.isWithinBlockReach(player, pos)) {
                onCancel(ctx, task);
                task.markFailed(!allowed ? "denied: 已禁止修改地形" : "out_of_reach: 目标方块超出触及距离");
                return true;
            }
            BlockState state = level.getBlockState(pos);
            float hardness = state.getDestroySpeed(level, pos);
            if (state.getBlock() != task.getState(KEY_BLOCK, Block.class) || hardness < 0) {
                onCancel(ctx, task);
                task.markFailed("block_lost: 目标方块已变化或不可破坏");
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
            float step = state.getDestroyProgress(player, level, pos);
            if (!(step > 0)) {
                onCancel(ctx, task);
                task.markFailed("denied: 当前挖掘进度为零");
                return true;
            }
            float next = task.getState(KEY_PROGRESS, MiningProgress.class).advance(state.getBlock(), step);
            if (next >= 1.0F) {
                level.destroyBlockProgress(player.getId(), pos, -1);
                if (task.terrainStep() && !TerrainSnapshot.mayDig(level, pos)) {
                    task.markFailed("越障挖掘区域已受保护");
                    return true;
                }
                boolean harvestable = state.canHarvestBlock(level, pos, player);
                boolean destroyed = player.gameMode.destroyBlock(pos);
                if (!destroyed || level.getBlockState(pos).is(state.getBlock())) {
                    // 破坏返回 false（不可破坏方块/无权限/被其他机制拦截）不能算"完成"
                    task.markFailed("denied: 方块无法破坏 (" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + ")");
                } else if (!task.terrainStep()) {
                    return task.finishWith(CapabilityResult.success(
                            harvestable ? "已破坏方块" : "已破坏方块，工具不符合采收要求",
                            Map.of("hardness", hardness, "harvestable", harvestable)));
                }
                return true;
            }
            level.destroyBlockProgress(player.getId(), pos, Math.min(9, (int) (next * 10.0F)));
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
    private static final class PlaceHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_POS = "place_pos";
        private static final String KEY_SWITCH = "place_switch";
        private static final String KEY_AIM_START = "place_aim_start";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            if (!worldModifyAllowed(player)) {
                return worldModifyDenied();
            }
            int x = ((Number) args.get("x")).intValue();
            int y = ((Number) args.get("y")).intValue();
            int z = ((Number) args.get("z")).intValue();
            BlockPos pos = new BlockPos(x, y, z);
            if (!GameInteractionHelper.isWithinBlockReach(player, pos)) {
                return CapabilityResult.failed("目标位置超出原版触及距离（4.5 格），请先用 move 走近。");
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
            if (!GameInteractionHelper.isWithinBlockReach(player, pos)) {
                task.markFailed("out_of_reach: 目标位置已超出 4.5 格触及距离");
                return true;
            }
            if (!level.getBlockState(pos).canBeReplaced()) {
                task.markFailed("blocked: 目标位置已被其他方块占用");
                return true;
            }
            var supportOpt = RealisticBlockHelper.findSupportFace(level, pos);
            if (supportOpt.isEmpty()) {
                task.markFailed("no_support: 目标位置失去相邻支撑面");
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
            boolean placed = RealisticBlockHelper.placeMainHandOnSupport(player, pos);
            if (!placed) {
                // 放置返回 false（目标被占用/无权限）不能记成 completed
                task.markFailed("place_failed: 放置未生效（目标不可替换或被服务端拒绝）");
            }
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

    private static final class FishHandler implements CapabilityHandler.ControlsLook {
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

    /** 仅存不取：向指定箱子/木桶存入指定物品或主手物品（带完整开箱动画 -> 停留 10t 存入 -> 关箱动画）。 */
    private static final class StoreItemsHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_POS = "store_pos";
        private static final String KEY_CLOSE_TICK = "store_close_tick";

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
            if (!GameInteractionHelper.isWithinBlockReach(player, pos)) {
                return CapabilityResult.failed("目标容器超出原版触及距离（4.5 格），请先用 move 走近。");
            }
            var be = player.level().getBlockEntity(pos);
            // P11：只允许箱子/木桶；漏斗、发射器、酿酒台、熔炉等一律拒绝（写入范围与文档一致）
            if (!(be instanceof net.minecraft.world.level.block.entity.ChestBlockEntity)
                    && !(be instanceof net.minecraft.world.level.block.entity.BarrelBlockEntity)) {
                return CapabilityResult.failed("不支持该容器：仅允许箱子或木桶，漏斗/发射器/熔炉等不允许直写。");
            }
            if (!(be instanceof net.minecraft.world.Container container)) {
                return CapabilityResult.failed("不可用：目标容器类型不受支持。");
            }
            if (!container.stillValid(player)) {
                return CapabilityResult.failed("不可用：目标容器已失效或被破坏。");
            }
            if (be instanceof net.minecraft.world.RandomizableContainer lootContainer) {
                // 首次交互未开启过的地牢/村庄等战利品箱时先触发战利品表生成，避免误判为空箱
                lootContainer.unpackLootTable(player);
            }
            String query = args.get("item") != null ? String.valueOf(args.get("item")).trim().toLowerCase() : "";
            int reqCount = args.get("count") instanceof Number n ? Math.max(0, n.intValue()) : 0;

            Inventory inv = player.getInventory();
            int slot = query.isEmpty() ? inv.getSelectedSlot() : findMatchingSlot(inv, query);
            if (slot < 0 || inv.getItem(slot).isEmpty()) {
                return CapabilityResult.failed(query.isEmpty() ? "主手为空，无法存入。" : "背包中未找到匹配 \"" + query + "\" 的物品。");
            }

            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), Vec3.atCenterOf(pos));
            GameInteractionHelper.applyLook(player, angles[0], angles[1]);
            player.swing(InteractionHand.MAIN_HAND, true);

            ItemStack src = inv.getItem(slot);
            int toMove = (reqCount <= 0 || reqCount >= src.getCount()) ? src.getCount() : reqCount;
            ItemStack moving = src.split(toMove);
            String itemName = moving.getHoverName().getString();

            ItemStack leftover = insertIntoContainer(container, moving);
            container.setChanged();

            int moved = toMove - leftover.getCount();
            if (!leftover.isEmpty()) {
                if (src.isEmpty()) {
                    inv.setItem(slot, leftover);
                } else {
                    src.grow(leftover.getCount());
                }
            }
            inv.setChanged();
            if (moved <= 0) {
                return CapabilityResult.failed("目标容器已满，无法存入 " + itemName + "。");
            }

            // 播放原版开箱动画与音效，10 tick 后自动合上箱盖
            playContainerVisual(player.level(), pos, true);
            task.putState(KEY_POS, pos);
            task.putState(KEY_CLOSE_TICK, ctx.gameTime() + 10L);
            return CapabilityResult.accepted(task.uuid(),
                    "已向 (" + x + "," + y + "," + z + ") 存入 " + itemName + " x" + moved + "。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            Long closeTick = task.getState(KEY_CLOSE_TICK, Long.class);
            if (player == null || closeTick == null || ctx.gameTime() >= closeTick) {
                close(player, task);
                return true;
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            close(ctx.fakePlayer(), task);
        }

        private static void close(AngelFakePlayer player, Task task) {
            if (player == null) {
                return;
            }
            BlockPos pos = task.getState(KEY_POS, BlockPos.class);
            if (pos != null) {
                playContainerVisual(player.level(), pos, false);
                task.putState(KEY_POS, null);
            }
        }

        private static void playContainerVisual(Level level, BlockPos pos, boolean open) {
            BlockState state = level.getBlockState(pos);
            Block block = state.getBlock();
            if (block instanceof net.minecraft.world.level.block.BarrelBlock) {
                if (state.hasProperty(net.minecraft.world.level.block.BarrelBlock.OPEN)) {
                    level.setBlock(pos, state.setValue(net.minecraft.world.level.block.BarrelBlock.OPEN, open), 3);
                }
                level.playSound(null, pos,
                        open ? net.minecraft.sounds.SoundEvents.BARREL_OPEN : net.minecraft.sounds.SoundEvents.BARREL_CLOSE,
                        net.minecraft.sounds.SoundSource.BLOCKS, 0.5F, level.getRandom().nextFloat() * 0.1F + 0.9F);
            } else {
                level.blockEvent(pos, block, 1, open ? 1 : 0);
                level.playSound(null, pos,
                        open ? net.minecraft.sounds.SoundEvents.CHEST_OPEN : net.minecraft.sounds.SoundEvents.CHEST_CLOSE,
                        net.minecraft.sounds.SoundSource.BLOCKS, 0.5F, level.getRandom().nextFloat() * 0.1F + 0.9F);
            }
        }
    }

    /** 熔炉交互（原料不校验，模拟萌新自由尝试；上报燃烧状态与烧制进度）。 */
    private static CapabilityResult handleUseFurnace(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        int x = ((Number) args.get("x")).intValue();
        int y = ((Number) args.get("y")).intValue();
        int z = ((Number) args.get("z")).intValue();
        BlockPos pos = new BlockPos(x, y, z);
        if (!GameInteractionHelper.isWithinBlockReach(player, pos)) {
            return CapabilityResult.failed("目标熔炉超出原版触及距离（4.5 格），请先用 move 走近。");
        }
        var be = player.level().getBlockEntity(pos);
        if (!(be instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace)) {
            return CapabilityResult.failed("不支持：目标位置不是熔炉/高炉/烟熏炉。");
        }
        String action = String.valueOf(args.get("action")).trim().toLowerCase();
        // P11：熔炉写入（放/取）属于容器改动，受 allow_world_modify 约束；inspect 只读始终允许
        if (!"inspect".equals(action) && !worldModifyAllowed(player)) {
            return CapabilityResult.failed("已禁用修改地形（allow_world_modify=false），熔炉仅允许 inspect。");
        }
        String query = args.get("item") != null ? String.valueOf(args.get("item")).trim().toLowerCase() : "";
        int reqCount = args.get("count") instanceof Number n ? Math.max(0, n.intValue()) : 0;

        float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), Vec3.atCenterOf(pos));
        GameInteractionHelper.applyLook(player, angles[0], angles[1]);
        player.swing(InteractionHand.MAIN_HAND, true);

        Inventory inv = player.getInventory();
        String actionSummary;
        switch (action) {
            case "put_input" -> {
                int slot = query.isEmpty() ? inv.getSelectedSlot() : findMatchingSlot(inv, query);
                if (slot < 0 || inv.getItem(slot).isEmpty()) {
                    return CapabilityResult.failed(query.isEmpty() ? "主手为空，无法放入原料。" : "背包未找到匹配 \"" + query + "\" 的物品。");
                }
                // 故意不做可烧配方校验，允许 AI 像萌新一样把任意物品塞进原料槽尝试
                ItemStack src = inv.getItem(slot);
                int toMove = (reqCount <= 0 || reqCount >= src.getCount()) ? src.getCount() : reqCount;
                ItemStack moving = src.split(toMove);
                String name = moving.getHoverName().getString();
                ItemStack leftover = insertIntoSingleSlot(furnace, 0, moving);
                int moved = toMove - leftover.getCount();
                if (!leftover.isEmpty()) {
                    if (src.isEmpty()) inv.setItem(slot, leftover);
                    else src.grow(leftover.getCount());
                }
                furnace.setChanged();
                inv.setChanged();
                if (moved <= 0) {
                    return CapabilityResult.failed("熔炉原料槽已满或存在其他物品，无法放入 " + name + "。");
                }
                actionSummary = "已往熔炉原料槽放入 " + name + " x" + moved;
            }
            case "put_fuel" -> {
                int slot = query.isEmpty() ? inv.getSelectedSlot() : findMatchingSlot(inv, query);
                if (slot < 0 || inv.getItem(slot).isEmpty()) {
                    return CapabilityResult.failed(query.isEmpty() ? "主手为空，无法放入燃料。" : "背包未找到匹配 \"" + query + "\" 的燃料。");
                }
                ItemStack src = inv.getItem(slot);
                int toMove = (reqCount <= 0 || reqCount >= src.getCount()) ? src.getCount() : reqCount;
                ItemStack moving = src.split(toMove);
                String name = moving.getHoverName().getString();
                ItemStack leftover = insertIntoSingleSlot(furnace, 1, moving);
                int moved = toMove - leftover.getCount();
                if (!leftover.isEmpty()) {
                    if (src.isEmpty()) inv.setItem(slot, leftover);
                    else src.grow(leftover.getCount());
                }
                furnace.setChanged();
                inv.setChanged();
                if (moved <= 0) {
                    return CapabilityResult.failed("熔炉燃料槽已满或存在其他燃料，无法放入 " + name + "。");
                }
                actionSummary = "已往熔炉燃料槽放入 " + name + " x" + moved;
            }
            case "take_input" -> {
                ItemStack in = furnace.getItem(0);
                if (in.isEmpty()) {
                    return CapabilityResult.failed("熔炉原料槽为空。");
                }
                String name = in.getHoverName().getString();
                int count = in.getCount();
                if (!inv.add(in.copy())) {
                    return CapabilityResult.failed("假人背包已满，无法取回 " + name + "。");
                }
                furnace.setItem(0, ItemStack.EMPTY);
                furnace.setChanged();
                inv.setChanged();
                actionSummary = "已从熔炉原料槽取回 " + name + " x" + count;
            }
            case "take_output" -> {
                ItemStack out = furnace.getItem(2);
                if (out.isEmpty()) {
                    return CapabilityResult.failed("熔炉产物槽为空。");
                }
                String name = out.getHoverName().getString();
                int count = out.getCount();
                ItemStack copy = out.copy();
                if (!inv.add(copy)) {
                    return CapabilityResult.failed("假人背包已满，无法取出 " + name + "。");
                }
                furnace.setItem(2, ItemStack.EMPTY);
                furnace.setChanged();
                inv.setChanged();
                actionSummary = "已从熔炉取出成品 " + name + " x" + count;
            }
            case "inspect" -> actionSummary = "已查看熔炉状态";
            default -> {
                return CapabilityResult.failed("不支持的熔炉动作: " + action);
            }
        }

        Map<String, Object> status = describeFurnace(player.level().getBlockState(pos), furnace, pos);
        return CapabilityResult.success(
                actionSummary + " | 燃烧=" + status.get("lit")
                        + ", 原料=" + status.get("input")
                        + ", 燃料=" + status.get("fuel")
                        + ", 成品=" + status.get("output")
                        + ", 进度=" + status.get("cook_progress"),
                status
        );
    }

    public static Map<String, Object> describeFurnace(
            BlockState state,
            net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace,
            BlockPos pos
    ) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("x", pos.getX());
        m.put("y", pos.getY());
        m.put("z", pos.getZ());
        boolean lit = state.hasProperty(net.minecraft.world.level.block.AbstractFurnaceBlock.LIT)
                && Boolean.TRUE.equals(state.getValue(net.minecraft.world.level.block.AbstractFurnaceBlock.LIT));
        m.put("lit", lit);
        m.put("input", compactStackLabel(furnace.getItem(0)));
        m.put("fuel", compactStackLabel(furnace.getItem(1)));
        m.put("output", compactStackLabel(furnace.getItem(2)));
        // 通过标准 ContainerData 槽位（0=litTime, 1=litDuration, 2=cookTime, 3=cookTotal）读取精确进度
        int litRemain = 0;
        int cookTime = 0;
        int cookTotal = 0;
        try {
            var field = net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.class.getDeclaredField("dataAccess");
            field.setAccessible(true);
            if (field.get(furnace) instanceof net.minecraft.world.inventory.ContainerData cd && cd.getCount() >= 4) {
                litRemain = cd.get(0);
                cookTime = cd.get(2);
                cookTotal = cd.get(3);
            }
        } catch (ReflectiveOperationException ignored) {
        }
        m.put("lit_ticks_remaining", litRemain);
        m.put("cook_progress", cookTotal > 0 ? (cookTime + "/" + cookTotal) : "0/0");
        return m;
    }

    private static String compactStackLabel(ItemStack stack) {
        if (stack.isEmpty()) {
            return "empty";
        }
        String id = com.angelavatar.mods.bridge.telemetry.TelemetryIds.of(
                net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()));
        return id + "x" + stack.getCount();
    }

    private static int findMatchingSlot(Inventory inv, String query) {
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(s.getItem())
                    .toString().toLowerCase(java.util.Locale.ROOT);
            String name = s.getHoverName().getString().toLowerCase(java.util.Locale.ROOT);
            if (id.equals(query) || id.endsWith(":" + query) || id.contains(query) || name.contains(query)) {
                return i;
            }
        }
        return -1;
    }

    private static ItemStack insertIntoContainer(net.minecraft.world.Container container, ItemStack stack) {
        ItemStack rem = stack.copy();
        int size = container.getContainerSize();
        for (int i = 0; i < size && !rem.isEmpty(); i++) {
            ItemStack cur = container.getItem(i);
            if (!cur.isEmpty() && ItemStack.isSameItemSameComponents(cur, rem)) {
                int space = Math.min(cur.getMaxStackSize(), container.getMaxStackSize()) - cur.getCount();
                if (space > 0) {
                    int add = Math.min(space, rem.getCount());
                    cur.grow(add);
                    rem.shrink(add);
                }
            }
        }
        for (int i = 0; i < size && !rem.isEmpty(); i++) {
            if (container.getItem(i).isEmpty() && container.canPlaceItem(i, rem)) {
                int add = Math.min(rem.getMaxStackSize(), Math.min(container.getMaxStackSize(), rem.getCount()));
                container.setItem(i, rem.split(add));
            }
        }
        return rem;
    }

    private static ItemStack insertIntoSingleSlot(net.minecraft.world.Container container, int slot, ItemStack stack) {
        ItemStack rem = stack.copy();
        ItemStack cur = container.getItem(slot);
        if (cur.isEmpty()) {
            int add = Math.min(rem.getMaxStackSize(), Math.min(container.getMaxStackSize(), rem.getCount()));
            container.setItem(slot, rem.split(add));
        } else if (ItemStack.isSameItemSameComponents(cur, rem)) {
            int space = Math.min(cur.getMaxStackSize(), container.getMaxStackSize()) - cur.getCount();
            if (space > 0) {
                int add = Math.min(space, rem.getCount());
                cur.grow(add);
                rem.shrink(add);
            }
        }
        return rem;
    }
}
