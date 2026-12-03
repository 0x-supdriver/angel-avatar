package com.angelavatar.mods.capability.modules;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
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
 * 0x3 交互与战斗能力子模块：interact_block / attack / use_item。
 */
public final class InteractionCapabilities {

    public static final int ID_INTERACT_BLOCK = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x00);
    public static final int ID_INTERACT_ENTITY = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x01);
    public static final int ID_USE_ITEM = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x02);
    public static final int ID_ATTACK = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x03);
    public static final int ID_KITE = CapabilityId.encode(CapabilityId.MODULE_INTERACTION, 0x04);

    private InteractionCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                ID_INTERACT_BLOCK,
                "interact_block",
                "交互/右键点击指定坐标的方块（如门、按钮、拉杆等）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.INT, "-30000000..30000000"),
                        ParamSchema.required("y", ParamSchema.ParamType.INT, "-64..320"),
                        ParamSchema.required("z", ParamSchema.ParamType.INT, "-30000000..30000000")
                ),
                InteractionCapabilities::handleInteractBlock
        ));

        registry.register(new Capability(
                ID_INTERACT_ENTITY,
                "interact_entity",
                "右键交互指定名称或 4.5 格内最近的实体（如村民、动物、船只等）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64")
                ),
                InteractionCapabilities::handleInteractEntity
        ));

        registry.register(new Capability(
                ID_ATTACK,
                "attack",
                "攻击指定名称或 4.5 格内距离最近的生物实体（可选开启自动跳劈暴击）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64"),
                        ParamSchema.optional("jump_crit", ParamSchema.ParamType.BOOL, false, "true|false")
                ),
                new AttackHandler()
        ));

        registry.register(new Capability(
                ID_USE_ITEM,
                "use_item",
                "右键使用主手或副手当前持有的物品",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("hand", ParamSchema.ParamType.ENUM, "main", "main|off")
                ),
                InteractionCapabilities::handleUseItem
        ));

        registry.register(new Capability(
                ID_KITE,
                "kite",
                "自动放风筝战斗：根据敌怪速度一边后退拉扯一边攻击",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                20,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64"),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 100, "20..600"),
                        ParamSchema.optional("jump_crit", ParamSchema.ParamType.BOOL, false, "true|false")
                ),
                new KiteHandler()
        ));
    }

    private static CapabilityResult handleInteractBlock(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        int x = ((Number) args.get("x")).intValue();
        int y = ((Number) args.get("y")).intValue();
        int z = ((Number) args.get("z")).intValue();
        BlockPos pos = new BlockPos(x, y, z);
        if (player.distanceToSqr(Vec3.atCenterOf(pos)) > 36.0D) {
            return CapabilityResult.failed("目标方块距离过远（超过 6 格）。");
        }
        Level level = player.level();
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        player.swing(InteractionHand.MAIN_HAND, true);
        player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        return CapabilityResult.success("已交互方块 (" + x + ", " + y + ", " + z + ")。");
    }

    private static CapabilityResult handleInteractEntity(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
        var chosen = player.level().getEntities(player, player.getBoundingBox().inflate(4.5D), e -> e.isAlive())
                .stream()
                .filter(e -> targetName.isEmpty() || e.getName().getString().equalsIgnoreCase(targetName))
                .min(Comparator.comparingDouble(e -> e.distanceToSqr(player)))
                .orElse(null);
        if (chosen == null) {
            return CapabilityResult.failed("4.5 格内未找到可交互的实体。");
        }
        player.swing(InteractionHand.MAIN_HAND, true);
        player.interactOn(chosen, InteractionHand.MAIN_HAND, Vec3.ZERO);
        return CapabilityResult.success("已交互实体 " + chosen.getName().getString() + "。");
    }

    private static final class AttackHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_TARGET_NAME = "atk_target_name";
        private static final String KEY_START_TICK = "atk_start_tick";
        private static final String KEY_JUMP_CRIT = "atk_jump_crit";
        private static final String KEY_JUMPED = "atk_jumped";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
            boolean jumpCrit = Boolean.TRUE.equals(args.get("jump_crit"));

            LivingEntity chosen = findTarget(player, 4.5D, targetName);
            if (chosen == null) {
                return CapabilityResult.failed("4.5 格内未找到可攻击的目标" + (targetName.isEmpty() ? "" : "：" + targetName) + "。");
            }
            if (!com.angelavatar.mods.config.AvatarConfig.settings.enablePvp()
                    && chosen instanceof net.minecraft.world.entity.player.Player
                    && !(chosen instanceof AngelFakePlayer)) {
                return CapabilityResult.failed("服务端已关闭假人 PVP（enable_pvp=false），拒绝攻击玩家。");
            }

            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), chosen.getEyePosition());
            boolean aimed = GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 35.0F, 25.0F);
            if (!jumpCrit && aimed) {
                player.swing(InteractionHand.MAIN_HAND, true);
                player.attack(chosen);
                return CapabilityResult.success("已攻击 " + chosen.getName().getString() + "。");
            }

            task.putState(KEY_TARGET_NAME, targetName);
            task.putState(KEY_START_TICK, ctx.gameTime());
            task.putState(KEY_JUMP_CRIT, jumpCrit);
            boolean jumped = false;
            if (jumpCrit && aimed && player.onGround()) {
                player.jumpFromGround();
                jumped = true;
            }
            task.putState(KEY_JUMPED, jumped);
            return CapabilityResult.accepted(task.uuid(),
                    (jumpCrit ? "瞄准并准备跳劈 " : "正在转向攻击 ") + chosen.getName().getString() + "。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            Long startTick = task.getState(KEY_START_TICK, Long.class);
            long elapsed = startTick != null ? (ctx.gameTime() - startTick) : 0L;
            if (elapsed > 25L) {
                return true;
            }
            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            LivingEntity chosen = findTarget(player, 4.5D, targetName);
            if (chosen == null) {
                return true;
            }
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), chosen.getEyePosition());
            boolean aimed = GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 35.0F, 25.0F);

            boolean jumpCrit = Boolean.TRUE.equals(task.getState(KEY_JUMP_CRIT, Boolean.class));
            boolean jumped = Boolean.TRUE.equals(task.getState(KEY_JUMPED, Boolean.class));
            if (!jumpCrit) {
                if (aimed || elapsed >= 6L) {
                    player.swing(InteractionHand.MAIN_HAND, true);
                    player.attack(chosen);
                    return true;
                }
                return false;
            }

            if (!jumped) {
                if (aimed || elapsed >= 6L) {
                    if (player.onGround()) {
                        player.jumpFromGround();
                    }
                    task.putState(KEY_JUMPED, true);
                }
                return false;
            }

            if ((player.fallDistance > 0.0F && !player.onGround()) || (elapsed > 10L && player.onGround())) {
                player.swing(InteractionHand.MAIN_HAND, true);
                player.attack(chosen);
                return true;
            }
            return false;
        }
    }

    private static LivingEntity findTarget(AngelFakePlayer player, double radius, String targetName) {
        AABB box = player.getBoundingBox().inflate(radius);
        boolean allowPvp = com.angelavatar.mods.config.AvatarConfig.settings.enablePvp();
        return player.level().getEntitiesOfClass(
                        LivingEntity.class,
                        box,
                        e -> e != player && e.isAlive()
                                && (allowPvp || !(e instanceof net.minecraft.world.entity.player.Player) || (e instanceof AngelFakePlayer))
                ).stream()
                .filter(e -> targetName == null || targetName.isEmpty()
                        || e.getName().getString().equalsIgnoreCase(targetName))
                .min(Comparator.comparingDouble(e -> e.distanceToSqr(player)))
                .orElse(null);
    }

    private static CapabilityResult handleUseItem(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        String handStr = String.valueOf(args.getOrDefault("hand", "main"));
        InteractionHand hand = "off".equalsIgnoreCase(handStr) ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        player.swing(hand, true);
        player.gameMode.useItem(player, player.level(), player.getItemInHand(hand), hand);
        return CapabilityResult.success("已使用 " + (hand == InteractionHand.OFF_HAND ? "副手" : "主手") + " 物品。");
    }

    private static final class KiteHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_TARGET_NAME = "kite_target_name";
        private static final String KEY_END_TICK = "kite_end_tick";
        private static final String KEY_JUMP_CRIT = "kite_jump_crit";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
            int duration = args.get("duration_ticks") instanceof Number n ? n.intValue() : 100;
            boolean jumpCrit = Boolean.TRUE.equals(args.get("jump_crit"));
            task.putState(KEY_TARGET_NAME, targetName);
            task.putState(KEY_END_TICK, ctx.gameTime() + duration);
            task.putState(KEY_JUMP_CRIT, jumpCrit);
            return CapabilityResult.accepted(task.uuid(),
                    "开始自动放风筝战斗（持续 " + duration + " tick" + (jumpCrit ? "，含跳劈暴击" : "") + "）。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick != null && ctx.gameTime() >= endTick) {
                return true;
            }
            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            LivingEntity target = findTarget(player, 8.0D, targetName);
            if (target == null) {
                return true;
            }

            double dx = player.getX() - target.getX();
            double dz = player.getZ() - target.getZ();
            double dist = Math.hypot(dx, dz);
            double mobSpeed = target.getDeltaMovement().horizontalDistance();
            double bias = com.angelavatar.mods.config.AvatarConfig.behavior.kiteDistanceBias();
            double idealDist = Math.max(2.2D, Math.min(4.5D, 2.5D + mobSpeed * 4.0D + bias));

            // 平滑面向目标
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), target.getEyePosition());
            GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 35.0F, 25.0F);

            // 根据敌怪速度自适应拉扯移动（附带身后悬崖/熔岩安全检测，不安全时尝试侧移绕开）
            int maxSafeFall = GameInteractionHelper.safeFallHeight(player);
            if (dist < idealDist && dist > 0.01D) {
                double retreatSpeed = Math.max(0.18D, Math.min(0.28D, mobSpeed * 1.15D + 0.10D));
                double nx = dx / dist;
                double nz = dz / dist;
                double nextX = player.getX() + nx * retreatSpeed;
                double nextZ = player.getZ() + nz * retreatSpeed;
                if (GameInteractionHelper.isSafeStep(player.level(), nextX, player.getY(), nextZ, maxSafeFall)) {
                    player.setDeltaMovement(nx * retreatSpeed, player.getDeltaMovement().y, nz * retreatSpeed);
                } else {
                    // 身后危险：尝试向左或向右横移
                    double lx = -nz * retreatSpeed;
                    double lz = nx * retreatSpeed;
                    if (GameInteractionHelper.isSafeStep(player.level(), player.getX() + lx, player.getY(), player.getZ() + lz, maxSafeFall)) {
                        player.setDeltaMovement(lx, player.getDeltaMovement().y, lz);
                    } else if (GameInteractionHelper.isSafeStep(player.level(), player.getX() - lx, player.getY(), player.getZ() - lz, maxSafeFall)) {
                        player.setDeltaMovement(-lx, player.getDeltaMovement().y, -lz);
                    }
                }
                if (player.horizontalCollision && player.onGround()) {
                    player.jumpFromGround();
                }
            } else if (dist > 4.8D && dist > 0.01D) {
                double nx = -dx / dist;
                double nz = -dz / dist;
                if (GameInteractionHelper.isSafeStep(player.level(),
                        player.getX() + nx * 0.22D, player.getY(), player.getZ() + nz * 0.22D, maxSafeFall)) {
                    player.setDeltaMovement(nx * 0.22D, player.getDeltaMovement().y, nz * 0.22D);
                }
            }

            // 按原版武器攻击蓄力条（getAttackStrengthScale >= 0.9）触发挥砍；开启 jump_crit 时下落暴击
            boolean jumpCrit = Boolean.TRUE.equals(task.getState(KEY_JUMP_CRIT, Boolean.class));
            float charge = player.getAttackStrengthScale(0.5F);
            if (dist <= 4.0D && charge >= 0.9F) {
                if (jumpCrit && player.onGround()) {
                    player.jumpFromGround();
                } else if (!jumpCrit || (player.fallDistance > 0.0F && !player.onGround())) {
                    player.swing(InteractionHand.MAIN_HAND, true);
                    player.attack(target);
                }
            }
            return false;
        }
    }
}
