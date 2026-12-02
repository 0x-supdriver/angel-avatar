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

    public static final int ID_INTERACT_BLOCK = 0x00300001;
    public static final int ID_ATTACK = 0x00300002;
    public static final int ID_USE_ITEM = 0x00300003;
    public static final int ID_KITE = 0x00300004;
    public static final int ID_JUMP_ATTACK = 0x00300005;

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
                ID_ATTACK,
                "attack",
                "攻击指定名称或 4.5 格内距离最近的生物实体",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64")
                ),
                InteractionCapabilities::handleAttack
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
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 100, "20..600")
                ),
                new KiteHandler()
        ));

        registry.register(new Capability(
                ID_JUMP_ATTACK,
                "jump_attack",
                "主动跳劈：起跳并在下落瞬间攻击目标以触发暴击",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                15,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, "", "len:0..64")
                ),
                new JumpAttackHandler()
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

    private static CapabilityResult handleAttack(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        Object rawTarget = args.get("target");
        String targetName = rawTarget != null ? String.valueOf(rawTarget).trim() : "";

        AABB box = player.getBoundingBox().inflate(4.5D);
        List<LivingEntity> candidates = player.level().getEntitiesOfClass(
                LivingEntity.class,
                box,
                e -> e != player && e.isAlive()
        );
        LivingEntity chosen = candidates.stream()
                .filter(e -> targetName.isEmpty() || e.getName().getString().equalsIgnoreCase(targetName))
                .min(Comparator.comparingDouble(e -> e.distanceToSqr(player)))
                .orElse(null);

        if (chosen == null) {
            return CapabilityResult.failed("4.5 格内未找到可攻击的目标" + (targetName.isEmpty() ? "" : "：" + targetName) + "。");
        }
        player.swing(InteractionHand.MAIN_HAND, true);
        player.attack(chosen);
        return CapabilityResult.success("已攻击 " + chosen.getName().getString() + "。");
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
        private static final String KEY_LAST_ATTACK = "kite_last_attack";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
            int duration = args.get("duration_ticks") instanceof Number n ? n.intValue() : 100;
            task.putState(KEY_TARGET_NAME, targetName);
            task.putState(KEY_END_TICK, ctx.gameTime() + duration);
            task.putState(KEY_LAST_ATTACK, ctx.gameTime() - 20L);
            return CapabilityResult.accepted(task.uuid(), "开始自动放风筝战斗（持续 " + duration + " tick）。");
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
            LivingEntity target = player.level().getEntitiesOfClass(
                            LivingEntity.class,
                            player.getBoundingBox().inflate(8.0D),
                            e -> e != player && e.isAlive()
                    ).stream()
                    .filter(e -> targetName == null || targetName.isEmpty()
                            || e.getName().getString().equalsIgnoreCase(targetName))
                    .min(Comparator.comparingDouble(e -> e.distanceToSqr(player)))
                    .orElse(null);

            if (target == null) {
                return true;
            }

            double dx = player.getX() - target.getX();
            double dz = player.getZ() - target.getZ();
            double dist = Math.hypot(dx, dz);
            double mobSpeed = target.getDeltaMovement().horizontalDistance();
            double idealDist = Math.max(2.6D, Math.min(4.0D, 2.5D + mobSpeed * 4.0D));

            // 面向目标
            float yaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)) + 180.0D);
            player.setYRot(yaw);
            player.setYHeadRot(yaw);

            // 根据敌怪速度自适应拉扯移动
            if (dist < idealDist && dist > 0.01D) {
                double retreatSpeed = Math.max(0.22D, Math.min(0.32D, mobSpeed * 1.15D + 0.12D));
                double nx = dx / dist;
                double nz = dz / dist;
                player.setDeltaMovement(nx * retreatSpeed, player.getDeltaMovement().y, nz * retreatSpeed);
                if (player.horizontalCollision && player.onGround()) {
                    player.jumpFromGround();
                }
            } else if (dist > 4.8D && dist > 0.01D) {
                double nx = -dx / dist;
                double nz = -dz / dist;
                player.setDeltaMovement(nx * 0.22D, player.getDeltaMovement().y, nz * 0.22D);
            }

            // 攻击冷却就绪且在攻击距离内则挥手攻击
            Long lastAttack = task.getState(KEY_LAST_ATTACK, Long.class);
            if (dist <= 4.0D && (lastAttack == null || (ctx.gameTime() - lastAttack) >= 12L)) {
                player.swing(InteractionHand.MAIN_HAND, true);
                player.attack(target);
                task.putState(KEY_LAST_ATTACK, ctx.gameTime());
            }
            return false;
        }
    }

    private static final class JumpAttackHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_TARGET_NAME = "jump_atk_target";
        private static final String KEY_START_TICK = "jump_atk_start";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String targetName = args.get("target") != null ? String.valueOf(args.get("target")).trim() : "";
            task.putState(KEY_TARGET_NAME, targetName);
            task.putState(KEY_START_TICK, ctx.gameTime());
            if (player.onGround()) {
                player.jumpFromGround();
            }
            return CapabilityResult.accepted(task.uuid(), "起跳准备跳劈。");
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
            LivingEntity target = player.level().getEntitiesOfClass(
                            LivingEntity.class,
                            player.getBoundingBox().inflate(4.5D),
                            e -> e != player && e.isAlive()
                    ).stream()
                    .filter(e -> targetName == null || targetName.isEmpty()
                            || e.getName().getString().equalsIgnoreCase(targetName))
                    .min(Comparator.comparingDouble(e -> e.distanceToSqr(player)))
                    .orElse(null);

            if (target == null) {
                return true;
            }

            if ((player.fallDistance > 0.0F && !player.onGround()) || (elapsed > 5L && player.onGround())) {
                double dx = player.getX() - target.getX();
                double dz = player.getZ() - target.getZ();
                float yaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)) + 180.0D);
                player.setYRot(yaw);
                player.setYHeadRot(yaw);
                player.swing(InteractionHand.MAIN_HAND, true);
                player.attack(target);
                return true;
            }
            return false;
        }
    }
}
