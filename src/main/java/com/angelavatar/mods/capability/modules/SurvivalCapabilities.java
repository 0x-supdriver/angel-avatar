package com.angelavatar.mods.capability.modules;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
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
 * 0x9 应急生存与保命能力子模块：bury_shelter（挖三填一）/ pillar_up（原地垫高）/ seal_entrance（堵洞）。
 *
 * <p>全部采用多 tick 拟真状态机实现：模拟真人转头看目标、切工具/方块、逐帧挖掘裂纹与挥手、真实起跳垫脚与放置音效。
 */
public final class SurvivalCapabilities {

    public static final int BURY_SHELTER = CapabilityId.encode(CapabilityId.MODULE_SURVIVAL, 0x00);
    public static final int PILLAR_UP = CapabilityId.encode(CapabilityId.MODULE_SURVIVAL, 0x01);
    public static final int SEAL_ENTRANCE = CapabilityId.encode(CapabilityId.MODULE_SURVIVAL, 0x02);
    public static final int SHIELD_CREEPER = CapabilityId.encode(CapabilityId.MODULE_SURVIVAL, 0x03);
    public static final int SHIELD_BLOCK = CapabilityId.encode(CapabilityId.MODULE_SURVIVAL, 0x04);

    private static final Direction[] HORIZONTAL_DIRS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };

    private SurvivalCapabilities() {
    }

    /** P13：保命类世界修改（挖三填一/堵洞）同样受 behavior.allow_world_modify 约束。 */
    private static boolean worldModifyAllowed(AngelFakePlayer player) {
        return com.angelavatar.mods.config.AvatarConfig.effectiveBehavior(player.getPlayerId()).allowWorldModify();
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                BURY_SHELTER,
                "bury_shelter",
                "应急保命挖三填一：逐格向下拟真挖掘 3 格落入坑中并在头顶封 1 格实心方块",
                CapabilityChannel.LOCOMOTION,
                false,
                true,
                60,
                List.of(),
                new BuryShelterHandler()
        ));

        registry.register(new Capability(
                PILLAR_UP,
                "pillar_up",
                "应急保命原地垫高/爬出深坑：循环原地真实起跳并在脚下垫实心整块方块以脱离近战围攻或爬出深坑/竖井（若头顶有封顶方块请先 mine 挖开再垫高）",
                CapabilityChannel.LOCOMOTION,
                false,
                true,
                60,
                List.of(
                        ParamSchema.optional("height", ParamSchema.ParamType.INT, 3, "2..16")
                ),
                new PillarUpHandler()
        ));

        registry.register(new Capability(
                SEAL_ENTRANCE,
                "seal_entrance",
                "应急保命堵洞：检测附近宽度小于 3 格的通道入口并逐格拟真封堵",
                CapabilityChannel.LOCOMOTION,
                false,
                true,
                40,
                List.of(
                        ParamSchema.optional("max_range", ParamSchema.ParamType.INT, 4, "1..6")
                ),
                new SealEntranceHandler()
        ));

        registry.register(new Capability(
                SHIELD_CREEPER,
                "shield_creeper",
                "应急保命防爆举盾：立刻切出盾牌（优先副手/主手，背包有盾自动切至副手）并持续朝向最近的苦力怕一直举盾格挡，直至苦力怕爆炸/死亡或远离安全距离",
                CapabilityChannel.HAND,
                false,
                true,
                20,
                List.of(
                        ParamSchema.optional("max_ticks", ParamSchema.ParamType.INT, 100, "20..200"),
                        ParamSchema.optional("radius", ParamSchema.ParamType.FLOAT, 8.0, "3..12")
                ),
                new ShieldCreeperHandler()
        ));

        registry.register(new Capability(
                SHIELD_BLOCK,
                "shield_block",
                "通用举盾格挡：自动切出盾牌（优先副手/主手，背包有盾自动切至副手）持续举盾指定时长；指定 target 时会平视并持续追踪目标保持正面格挡，不走投掷物抛物线；支持 stop_on_hit 在格挡一次攻击后立即收盾",
                CapabilityChannel.HAND,
                false,
                true,
                10,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "目标实体名称/玩家名/类型/UUID（可选，留空保持当前朝向举盾）"),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 60, "10..200"),
                        ParamSchema.optional("stop_on_hit", ParamSchema.ParamType.BOOL, false, "格挡或受击一次后是否立即收盾")
                ),
                new ShieldBlockHandler()
        ));
    }

    /** 拟真挖三填一状态机：低头逐格挖掘 p1 → p2 → p3（含裂纹与挥手），自然落坑后抬头封顶 p1。 */
    private static final class BuryShelterHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_TARGETS = "bury_targets";
        private static final String KEY_STAGE = "bury_stage"; // 0,1,2=挖第1/2/3格, 3=等待落坑封顶
        private static final String KEY_PROGRESS = "bury_progress";
        private static final String KEY_WAIT_TICKS = "bury_wait_ticks";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            if (!worldModifyAllowed(player)) {
                return CapabilityResult.failed("已禁用修改地形（allow_world_modify=false），拒绝挖三填一。");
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
            if (player.isPassenger()) {
                player.stopRiding();
            }
            // 对齐当前格中心，防止落坑时卡在边缘
            player.setPos(feet.getX() + 0.5D, player.getY(), feet.getZ() + 0.5D);
            player.setDeltaMovement(Vec3.ZERO);
            task.putState(KEY_TARGETS, List.of(p1, p2, p3));
            task.putState(KEY_STAGE, 0);
            task.putState(KEY_PROGRESS, new MiningProgress());
            task.putState(KEY_WAIT_TICKS, 0);
            return CapabilityResult.accepted(task.uuid(), "开始拟真挖三填一保命掩体。");
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            List<BlockPos> targets = task.getState(KEY_TARGETS, List.class);
            Integer stage = task.getState(KEY_STAGE, Integer.class);
            if (targets == null || stage == null || targets.size() < 3) {
                return true;
            }
            Level level = player.level();
            BlockPos p1 = targets.get(0);
            BlockPos p3 = targets.get(2);

            // 保持在竖井中心，避免下落过程中蹭到侧壁卡住
            double cx = p1.getX() + 0.5D;
            double cz = p1.getZ() + 0.5D;
            if (Math.abs(player.getX() - cx) > 0.12D || Math.abs(player.getZ() - cz) > 0.12D) {
                player.setPos(cx, player.getY(), cz);
            }

            if (stage < 3) {
                // 挖第 2、3 格前先等待假人自然落入上一格空位，保证挖掘距离与动画完全真实
                if (stage > 0) {
                    BlockPos prevDug = targets.get(stage - 1);
                    if (player.getY() > prevDug.getY() + 0.2D) {
                        int waited = Optional.ofNullable(task.getState(KEY_WAIT_TICKS, Integer.class)).orElse(0) + 1;
                        task.putState(KEY_WAIT_TICKS, waited);
                        if (waited < 25) {
                            return false;
                        }
                    }
                }
                BlockPos digPos = targets.get(stage);
                lookAtPos(player, Vec3.atCenterOf(digPos));
                BlockState state = level.getBlockState(digPos);
                if (state.isAir() || state.canBeReplaced()) {
                    level.destroyBlockProgress(player.getId(), digPos, -1);
                    task.putState(KEY_STAGE, stage + 1);
                    task.putState(KEY_PROGRESS, new MiningProgress());
                    task.putState(KEY_WAIT_TICKS, 0);
                    return false;
                }
                if (!isSafeToDig(level, digPos)) {
                    level.destroyBlockProgress(player.getId(), digPos, -1);
                    return true;
                }
                selectBestToolInHotbar(player, state);
                if (ctx.gameTime() % 4L == 0L) {
                    player.swing(InteractionHand.MAIN_HAND, true);
                }
                float step = state.getDestroyProgress(player, level, digPos);
                if (!(step > 0)) {
                    onCancel(ctx, task);
                    task.markFailed("denied: 自救挖掘进度为零");
                    return true;
                }
                float next = task.getState(KEY_PROGRESS, MiningProgress.class).advance(state.getBlock(), step);
                if (next >= 1.0F) {
                    level.destroyBlockProgress(player.getId(), digPos, -1);
                    if (!player.gameMode.destroyBlock(digPos) || level.getBlockState(digPos).is(state.getBlock())) {
                        task.markFailed("denied: 自救挖掘失败");
                        return true;
                    }
                    task.putState(KEY_STAGE, stage + 1);
                    task.putState(KEY_PROGRESS, new MiningProgress());
                    task.putState(KEY_WAIT_TICKS, 0);
                } else {
                    int crackStage = Math.min(9, (int) (next * 10.0F));
                    level.destroyBlockProgress(player.getId(), digPos, crackStage);
                }
                return false;
            }

            // stage == 3：等待假人完全落到坑底 p3（头部完全离开 p1 碰撞箱）再抬头右键封顶
            int waited = Optional.ofNullable(task.getState(KEY_WAIT_TICKS, Integer.class)).orElse(0) + 1;
            task.putState(KEY_WAIT_TICKS, waited);
            if ((player.getY() > p3.getY() + 0.15D || !player.onGround()) && waited < 30) {
                return false;
            }
            lookAtPos(player, Vec3.atCenterOf(p1));
            placeSolidBlockFromInventory(player, p1);
            return true;
        }

        @Override
        @SuppressWarnings("unchecked")
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            List<BlockPos> targets = task.getState(KEY_TARGETS, List.class);
            if (player != null && targets != null) {
                for (BlockPos pos : targets) {
                    player.level().destroyBlockProgress(player.getId(), pos, -1);
                }
            }
        }
    }

    /** 拟真堵洞状态机：逐格转头看向目标口并每隔 4 tick 放置 1 个实心方块。 */
    private static final class SealEntranceHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_CELLS = "seal_cells";
        private static final String KEY_INDEX = "seal_index";
        private static final String KEY_NEXT_TICK = "seal_next_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            if (!worldModifyAllowed(player)) {
                return CapabilityResult.failed("已禁用修改地形（allow_world_modify=false），拒绝堵洞。");
            }
            int maxRange = args.get("max_range") instanceof Number n ? n.intValue() : 4;
            Optional<List<BlockPos>> entranceOpt = findNarrowEntrance(player, maxRange);
            if (entranceOpt.isEmpty()) {
                return CapabilityResult.failed("附近 " + maxRange + " 格内未发现宽度小于 3 格的可封堵入口。");
            }
            if (findSolidBlockSlot(player) < 0) {
                return CapabilityResult.failed("背包中没有可用于堵洞的实心方块。");
            }
            task.putState(KEY_CELLS, entranceOpt.get());
            task.putState(KEY_INDEX, 0);
            task.putState(KEY_NEXT_TICK, ctx.gameTime());
            return CapabilityResult.accepted(task.uuid(), "开始拟真封堵通道入口（共 " + entranceOpt.get().size() + " 格）。");
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            List<BlockPos> cells = task.getState(KEY_CELLS, List.class);
            Integer idx = task.getState(KEY_INDEX, Integer.class);
            Long nextTick = task.getState(KEY_NEXT_TICK, Long.class);
            if (cells == null || idx == null || idx >= cells.size()) {
                return true;
            }
            if (nextTick != null && ctx.gameTime() < nextTick) {
                return false;
            }
            if (findSolidBlockSlot(player) < 0) {
                return true;
            }
            BlockPos pos = cells.get(idx);
            lookAtPos(player, Vec3.atCenterOf(pos));
            placeSolidBlockFromInventory(player, pos);
            int nextIdx = idx + 1;
            task.putState(KEY_INDEX, nextIdx);
            task.putState(KEY_NEXT_TICK, ctx.gameTime() + 4L);
            return nextIdx >= cells.size();
        }
    }

    /** 拟真原地垫高状态机：低头看脚下，真实起跳（vy=0.42）并在跳起至最高点附近放置脚下方块。 */
    private static final class PillarUpHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_TARGET_HEIGHT = "pillar_target_height";
        private static final String KEY_PLACED = "pillar_placed";
        private static final String KEY_PHASE = "pillar_phase"; // 0=准备起跳, 1=空中等待放置
        private static final String KEY_PLACE_POS = "pillar_place_pos";
        private static final String KEY_COOLDOWN_TICK = "pillar_cooldown_tick";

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
            if (player.isPassenger()) {
                player.stopRiding();
            }
            task.putState(KEY_TARGET_HEIGHT, height);
            task.putState(KEY_PLACED, 0);
            task.putState(KEY_PHASE, 0);
            task.putState(KEY_COOLDOWN_TICK, ctx.gameTime());
            return CapabilityResult.accepted(task.uuid(), "开始拟真原地垫高 " + height + " 格。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            Integer targetHeight = task.getState(KEY_TARGET_HEIGHT, Integer.class);
            Integer placed = task.getState(KEY_PLACED, Integer.class);
            Integer phase = task.getState(KEY_PHASE, Integer.class);
            if (targetHeight == null || placed == null || phase == null || placed >= targetHeight) {
                return true;
            }
            Level level = player.level();
            player.setXRot(85.0F); // 低头看脚下

            if (phase == 0) {
                Long cd = task.getState(KEY_COOLDOWN_TICK, Long.class);
                if (cd != null && ctx.gameTime() < cd) {
                    return false;
                }
                if (!player.onGround()) {
                    return false;
                }
                BlockPos feet = player.blockPosition();
                // 起跳前先平滑走近当前方块正中心附近，避免偏边起跳放歪或卡脚
                double cx = feet.getX() + 0.5D;
                double cz = feet.getZ() + 0.5D;
                double dx = cx - player.getX();
                double dz = cz - player.getZ();
                double off = Math.hypot(dx, dz);
                if (off > 0.14D) {
                    double step = Math.min(0.14D, off);
                    player.setDeltaMovement((dx / off) * step, player.getDeltaMovement().y, (dz / off) * step);
                    return false;
                }
                player.setDeltaMovement(0.0D, player.getDeltaMovement().y, 0.0D);
                if (!level.getBlockState(feet.above(2)).canBeReplaced()) {
                    return true; // 头顶受阻
                }
                if (findSolidBlockSlot(player) < 0) {
                    return true;
                }
                // 真实起跳
                player.setDeltaMovement(0.0D, 0.42D, 0.0D);
                player.setOnGround(false);
                task.putState(KEY_PLACE_POS, feet);
                task.putState(KEY_PHASE, 1);
                return false;
            }

            // phase == 1：空中等待脚底完全离开目标方块碰撞箱（>= +1.02D）后右键放置，避免被原版 BlockItem 碰撞检测拦截
            BlockPos placePos = task.getState(KEY_PLACE_POS, BlockPos.class);
            if (placePos == null) {
                return true;
            }
            if (player.getY() >= placePos.getY() + 1.02D) {
                if (placeSolidBlockFromInventory(player, placePos)) {
                    int nextPlaced = placed + 1;
                    task.putState(KEY_PLACED, nextPlaced);
                    task.putState(KEY_PHASE, 0);
                    task.putState(KEY_COOLDOWN_TICK, ctx.gameTime() + 3L);
                    return nextPlaced >= targetHeight;
                }
            }
            // 若落地仍未放上则中止
            if (player.onGround() && player.getY() < placePos.getY() + 0.5D) {
                return true;
            }
            return false;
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

                if (span.size() >= 3) {
                    continue;
                }
                BlockPos leftWall = center.relative(left, leftOpen + 1);
                BlockPos rightWall = center.relative(right, rightOpen + 1);
                if (!isSolidWall(level, leftWall) || !isSolidWall(level, rightWall)) {
                    continue;
                }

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

    static void lookAtPos(AngelFakePlayer player, Vec3 target) {
        Vec3 eye = player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
        float pitch = (float) -(Math.atan2(dy, horiz) * (180.0D / Math.PI));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(Math.max(-90.0F, Math.min(90.0F, pitch)));
    }

    static void selectBestToolInHotbar(AngelFakePlayer player, BlockState state) {
        Inventory inv = player.getInventory();
        inv.setSelectedSlot(HandItemSwitcher.bestToolSlot(inv, state, inv.getSelectedSlot(), 9));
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
            if (RealisticBlockHelper.isSolidBlockItem(inv.getItem(i))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean placeSolidBlockFromInventory(AngelFakePlayer player, BlockPos pos) {
        return RealisticBlockHelper.placeBlockRealistically(player, pos, RealisticBlockHelper::isSolidBlockItem);
    }

    /** 检查假人副手、主手或背包（0-35）是否持有盾牌。 */
    public static boolean hasShieldInInventory(AngelFakePlayer player) {
        if (player == null) {
            return false;
        }
        if (player.getOffhandItem().is(net.minecraft.world.item.Items.SHIELD)
                || player.getMainHandItem().is(net.minecraft.world.item.Items.SHIELD)) {
            return true;
        }
        Inventory inv = player.getInventory();
        for (int i = 0; i < 36; i++) {
            if (inv.getItem(i).is(net.minecraft.world.item.Items.SHIELD)) {
                return true;
            }
        }
        return false;
    }

    /** 查找范围内最近的存活苦力怕。 */
    public static Optional<net.minecraft.world.entity.monster.Creeper> findNearestCreeper(
            AngelFakePlayer player, double radius) {
        if (player == null) {
            return Optional.empty();
        }
        Vec3 pos = player.position();
        var box = new net.minecraft.world.phys.AABB(pos, pos).inflate(radius);
        return player.level().getEntitiesOfClass(
                        net.minecraft.world.entity.monster.Creeper.class,
                        box,
                        c -> c.isAlive() && c.distanceToSqr(player) <= radius * radius)
                .stream()
                .min(java.util.Comparator.comparingDouble(c -> c.distanceToSqr(player)));
    }

    /** 将盾牌切到可用手位（优先保留副手盾；其次主手盾；否则直接将背包中的盾牌换入副手）。 */
    private static InteractionHand ensureShieldReady(AngelFakePlayer player) {
        if (player.getOffhandItem().is(net.minecraft.world.item.Items.SHIELD)) {
            return InteractionHand.OFF_HAND;
        }
        if (player.getMainHandItem().is(net.minecraft.world.item.Items.SHIELD)) {
            return InteractionHand.MAIN_HAND;
        }
        Inventory inv = player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.is(net.minecraft.world.item.Items.SHIELD)) {
                ItemStack prevOff = player.getOffhandItem().copy();
                player.setItemInHand(InteractionHand.OFF_HAND, stack.copy());
                inv.setItem(i, prevOff);
                inv.setChanged();
                return InteractionHand.OFF_HAND;
            }
        }
        return null;
    }

    /** 苦力怕贴脸防爆举盾状态机：瞬间切盾并持续锁头面向最近苦力怕举盾格挡。 */
    private static final class ShieldCreeperHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_HAND = "sc_hand";
        private static final String KEY_END_TICK = "sc_end_tick";
        private static final String KEY_RADIUS = "sc_radius";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            double radius = args.get("radius") instanceof Number n ? Math.max(3.0D, Math.min(12.0D, n.doubleValue())) : 8.0D;
            int maxTicks = args.get("max_ticks") instanceof Number n ? Math.max(20, Math.min(200, n.intValue())) : 100;

            InteractionHand hand = ensureShieldReady(player);
            if (hand == null) {
                return CapabilityResult.failed("身上没有盾牌，无法发动苦力怕防爆举盾。");
            }
            var creeperOpt = findNearestCreeper(player, radius);
            if (creeperOpt.isEmpty()) {
                return CapabilityResult.failed("附近没有苦力怕威胁，无需举盾。");
            }

            var creeper = creeperOpt.get();
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), creeper.getEyePosition());
            GameInteractionHelper.applyLook(player, angles[0], angles[1]);
            raiseShield(player, hand);

            task.putState(KEY_HAND, hand);
            task.putState(KEY_RADIUS, radius);
            task.putState(KEY_END_TICK, ctx.gameTime() + maxTicks);
            return CapabilityResult.accepted(task.uuid(), "检测到苦力怕贴脸！已立刻切盾面向苦力怕举盾格挡...");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick != null && ctx.gameTime() >= endTick) {
                if (player.isUsingItem()) {
                    player.stopUsingItem();
                }
                return true;
            }
            Double radiusObj = task.getState(KEY_RADIUS, Double.class);
            double radius = radiusObj != null ? radiusObj : 8.0D;
            var creeperOpt = findNearestCreeper(player, radius);
            if (creeperOpt.isEmpty()) {
                if (player.isUsingItem()) {
                    player.stopUsingItem();
                }
                return true;
            }
            InteractionHand hand = task.getState(KEY_HAND, InteractionHand.class);
            if (hand == null || !player.getItemInHand(hand).is(net.minecraft.world.item.Items.SHIELD)) {
                hand = ensureShieldReady(player);
                if (hand == null) {
                    if (player.isUsingItem()) {
                        player.stopUsingItem();
                    }
                    return true;
                }
                task.putState(KEY_HAND, hand);
            }
            var creeper = creeperOpt.get();
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), creeper.getEyePosition());
            GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 75.0F, 50.0F);
            player.setSprinting(false);
            raiseShield(player, hand);
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null && player.isUsingItem()) {
                player.stopUsingItem();
            }
        }

        private static void raiseShield(AngelFakePlayer player, InteractionHand hand) {
            ItemStack stack = player.getItemInHand(hand);
            if (!stack.is(net.minecraft.world.item.Items.SHIELD) || player.getCooldowns().isOnCooldown(stack)) {
                return;
            }
            if (!player.isUsingItem()) {
                player.gameMode.useItem(player, player.level(), stack, hand);
                if (!player.isUsingItem()) {
                    player.startUsingItem(hand);
                }
            }
        }
    }

    /** 通用举盾格挡状态机：自动切盾并持续举盾；若指定 target 则平视持续锁头追踪。 */
    private static final class ShieldBlockHandler implements CapabilityHandler.ControlsLook {
        private static final String KEY_HAND = "sb_hand";
        private static final String KEY_END_TICK = "sb_end_tick";
        private static final String KEY_START_TICK = "sb_start_tick";
        private static final String KEY_TARGET_NAME = "sb_target_name";
        private static final String KEY_STOP_ON_HIT = "sb_stop_on_hit";
        private static final String KEY_SHIELD_DAMAGE = "sb_shield_damage";
        private static final double TARGET_SEARCH_RADIUS = 24.0D;

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
            int duration = args.get("duration_ticks") instanceof Number n
                    ? Math.max(10, Math.min(200, n.intValue())) : 60;
            boolean stopOnHit = Boolean.TRUE.equals(args.get("stop_on_hit"));

            net.minecraft.world.entity.LivingEntity target = null;
            if (!targetName.isEmpty()) {
                target = findDefensiveTarget(player, TARGET_SEARCH_RADIUS, targetName, null);
                if (target == null) {
                    return CapabilityResult.failed("附近 24 格内未找到举盾目标：" + targetName);
                }
            }

            InteractionHand hand = ensureShieldReady(player);
            if (hand == null) {
                return CapabilityResult.failed("身上没有盾牌，无法举盾格挡。");
            }

            if (target != null) {
                float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), target.getEyePosition());
                GameInteractionHelper.applyLook(player, angles[0], angles[1]);
                task.bindTarget(target.getUUID(), ctx.capabilitySet().runtime());
            }

            player.setSprinting(false);
            ShieldCreeperHandler.raiseShield(player, hand);

            ItemStack shieldStack = player.getItemInHand(hand);
            task.putState(KEY_HAND, hand);
            task.putState(KEY_START_TICK, ctx.gameTime());
            task.putState(KEY_END_TICK, ctx.gameTime() + duration);
            task.putState(KEY_TARGET_NAME, targetName);
            task.putState(KEY_STOP_ON_HIT, stopOnHit);
            task.putState(KEY_SHIELD_DAMAGE, shieldStack.getDamageValue());

            String msg = target != null
                    ? "已举盾面向 " + target.getName().getString() + " 格挡（持续 " + duration + " tick）..."
                    : "已举盾保持当前朝向格挡（持续 " + duration + " tick）...";
            return CapabilityResult.accepted(task.uuid(), msg);
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick != null && ctx.gameTime() >= endTick) {
                stopShield(player);
                return true;
            }
            InteractionHand hand = task.getState(KEY_HAND, InteractionHand.class);
            if (hand == null || !player.getItemInHand(hand).is(net.minecraft.world.item.Items.SHIELD)) {
                hand = ensureShieldReady(player);
                if (hand == null) {
                    stopShield(player);
                    return true;
                }
                task.putState(KEY_HAND, hand);
            }

            ItemStack shieldStack = player.getItemInHand(hand);
            Boolean stopOnHit = task.getState(KEY_STOP_ON_HIT, Boolean.class);
            Long startTick = task.getState(KEY_START_TICK, Long.class);
            if (Boolean.TRUE.equals(stopOnHit) && startTick != null && ctx.gameTime() > startTick) {
                Integer initDmg = task.getState(KEY_SHIELD_DAMAGE, Integer.class);
                boolean blocked = (initDmg != null && shieldStack.getDamageValue() > initDmg)
                        || player.getCooldowns().isOnCooldown(shieldStack)
                        || player.hurtTime > 0;
                if (blocked) {
                    stopShield(player);
                    return true;
                }
            }

            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            if (targetName != null && !targetName.isEmpty()) {
                java.util.UUID targetUuid = task.targetUuid();
                var target = findDefensiveTarget(player, TARGET_SEARCH_RADIUS, targetName, targetUuid);
                if (target == null) {
                    stopShield(player);
                    return true;
                }
                task.bindTarget(target.getUUID(), ctx.capabilitySet().runtime());
                float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), target.getEyePosition());
                GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 75.0F, 50.0F);
            }

            player.setSprinting(false);
            ShieldCreeperHandler.raiseShield(player, hand);
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                stopShield(player);
            }
        }

        private static void stopShield(AngelFakePlayer player) {
            if (player.isUsingItem()) {
                player.stopUsingItem();
            }
        }

        private static net.minecraft.world.entity.LivingEntity findDefensiveTarget(
                AngelFakePlayer player,
                double radius,
                String targetName,
                java.util.UUID preferredUuid
        ) {
            Vec3 eye = player.getEyePosition();
            var box = new net.minecraft.world.phys.AABB(eye, eye).inflate(radius + 1.5D);
            var candidates = player.level().getEntitiesOfClass(
                    net.minecraft.world.entity.LivingEntity.class,
                    box,
                    e -> e != player && e.isAlive() && e.distanceTo(player) <= radius
            );
            if (preferredUuid != null) {
                for (var e : candidates) {
                    if (preferredUuid.equals(e.getUUID())) {
                        return e;
                    }
                }
            }
            String norm = targetName.trim().toLowerCase(java.util.Locale.ROOT);
            return candidates.stream()
                    .filter(e -> matchesDefensiveTarget(e, norm))
                    .min(java.util.Comparator.comparingDouble(e -> e.distanceToSqr(player)))
                    .orElse(null);
        }

        private static boolean matchesDefensiveTarget(net.minecraft.world.entity.LivingEntity e, String norm) {
            if (norm.isEmpty()) {
                return true;
            }
            if (e.getUUID().toString().equalsIgnoreCase(norm)) {
                return true;
            }
            String name = e.getName().getString().toLowerCase(java.util.Locale.ROOT);
            if (name.equals(norm) || name.contains(norm)) {
                return true;
            }
            String display = e.getDisplayName().getString().toLowerCase(java.util.Locale.ROOT);
            if (display.equals(norm) || display.contains(norm)) {
                return true;
            }
            String typeKey = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                    .getKey(e.getType()).toString().toLowerCase(java.util.Locale.ROOT);
            return typeKey.equals(norm) || typeKey.endsWith(":" + norm) || typeKey.contains(norm);
        }
    }
}
