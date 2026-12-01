package com.angelavatar.mods.capability.modules;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.world.entity.Entity;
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
 * 0x1 移动与寻路子模块（Locomotion）。
 *
 * <p>v0.2 首批实现：{@code 0x10 move}、{@code 0x11 follow}、{@code 0x13 posture}；
 * {@code 0x12 wander} 与 {@code 0x14 flee} 码段预留至后续迭代。
 */
public final class LocomotionCapabilities {

    public static final int MOVE = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x00);
    public static final int FOLLOW = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x01);
    public static final int WANDER = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x02);
    public static final int POSTURE = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x03);
    public static final int FLEE = CapabilityId.encode(CapabilityId.MODULE_LOCOMOTION, 0x04);

    private static final double ARRIVAL_EPSILON = 0.35D;
    private static final int MAX_STUCK_TICKS = 40;

    private LocomotionCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                MOVE,
                "move",
                "移动到目标坐标，支持步行/疾跑、自动跳跃越障与摔落伤害规避",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("x", ParamSchema.ParamType.FLOAT),
                        ParamSchema.required("y", ParamSchema.ParamType.FLOAT),
                        ParamSchema.required("z", ParamSchema.ParamType.FLOAT),
                        ParamSchema.optional("mode", ParamSchema.ParamType.ENUM, "walk", "walk|sprint")
                ),
                new MoveHandler()
        ));

        registry.register(new Capability(
                FOLLOW,
                "follow",
                "持续跟随指定生物（含玩家），带默认安全间距范围且支持动态调整",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("target", ParamSchema.ParamType.STRING),
                        ParamSchema.optional("min_dist", ParamSchema.ParamType.FLOAT, 2.0D, "0.5..32"),
                        ParamSchema.optional("max_dist", ParamSchema.ParamType.FLOAT, 4.0D, "1..64"),
                        ParamSchema.optional("mode", ParamSchema.ParamType.ENUM, "walk", "walk|sprint"),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 0, "0..72000")
                ),
                new FollowHandler()
        ));

        registry.register(new Capability(
                POSTURE,
                "posture",
                "原子身体姿态控制：站立(stand)、潜行(sneak)、跳跃(jump)",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("pose", ParamSchema.ParamType.ENUM, "stand|sneak|jump"),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 20, "1..72000")
                ),
                new PostureHandler()
        ));
    }

    private static final class MoveHandler implements CapabilityHandler {

        private static final String KEY_TARGET = "move_target";
        private static final String KEY_SPRINT = "move_sprint";
        private static final String KEY_STUCK = "move_stuck_ticks";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            double x = ((Number) args.get("x")).doubleValue();
            double y = ((Number) args.get("y")).doubleValue();
            double z = ((Number) args.get("z")).doubleValue();
            boolean sprint = "sprint".equals(args.get("mode"));
            task.putState(KEY_TARGET, new Vec3(x, y, z));
            task.putState(KEY_SPRINT, sprint);
            task.putState(KEY_STUCK, 0);
            return CapabilityResult.accepted(task.uuid(),
                    String.format("开始%s移动至 (%.1f, %.1f, %.1f)。", sprint ? "疾跑" : "步行", x, y, z));
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            Vec3 target = task.getState(KEY_TARGET, Vec3.class);
            if (player == null || target == null) {
                return true;
            }
            double dist = Math.hypot(target.x - player.getX(), target.z - player.getZ());
            if (dist <= ARRIVAL_EPSILON) {
                player.setSprinting(false);
                return true;
            }
            boolean sprint = Boolean.TRUE.equals(task.getState(KEY_SPRINT, Boolean.class));
            boolean moved = GameInteractionHelper.stepTowards(player, target, sprint);
            if (!moved) {
                int stuck = Optional.ofNullable(task.getState(KEY_STUCK, Integer.class)).orElse(0) + 1;
                task.putState(KEY_STUCK, stuck);
                if (stuck >= MAX_STUCK_TICKS) {
                    player.setSprinting(false);
                    return true;
                }
            } else {
                task.putState(KEY_STUCK, 0);
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                player.setSprinting(false);
                player.setDeltaMovement(Vec3.ZERO);
            }
        }
    }

    private static final class FollowHandler implements CapabilityHandler {

        private static final String KEY_TARGET_NAME = "follow_target";
        private static final String KEY_MIN_DIST = "follow_min_dist";
        private static final String KEY_MAX_DIST = "follow_max_dist";
        private static final String KEY_SPRINT = "follow_sprint";
        private static final String KEY_END_TICK = "follow_end_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            String target = args.get("target").toString();
            double minDist = ((Number) args.get("min_dist")).doubleValue();
            double maxDist = Math.max(minDist + 0.5D, ((Number) args.get("max_dist")).doubleValue());
            boolean sprint = "sprint".equals(args.get("mode"));
            int duration = ((Number) args.get("duration_ticks")).intValue();

            task.putState(KEY_TARGET_NAME, target);
            task.putState(KEY_MIN_DIST, minDist);
            task.putState(KEY_MAX_DIST, maxDist);
            task.putState(KEY_SPRINT, sprint);
            task.putState(KEY_END_TICK, duration > 0 ? ctx.gameTime() + duration : 0L);
            return CapabilityResult.accepted(task.uuid(),
                    String.format("开始跟随 %s（间距 %.1f~%.1f 格）。", target, minDist, maxDist));
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick != null && endTick > 0L && ctx.gameTime() >= endTick) {
                onCancel(ctx, task);
                return true;
            }
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return false;
            }
            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            Optional<Entity> targetOpt = GameInteractionHelper.findEntity(player, targetName);
            if (targetOpt.isEmpty()) {
                player.setSprinting(false);
                return false;
            }
            Entity target = targetOpt.get();
            double dist = player.position().distanceTo(target.position());
            double maxDist = Optional.ofNullable(task.getState(KEY_MAX_DIST, Double.class)).orElse(4.0D);
            double minDist = Optional.ofNullable(task.getState(KEY_MIN_DIST, Double.class)).orElse(2.0D);
            boolean sprint = Boolean.TRUE.equals(task.getState(KEY_SPRINT, Boolean.class));

            if (dist > maxDist) {
                GameInteractionHelper.stepTowards(player, target.position(), sprint || dist > maxDist + 4.0D);
            } else if (dist > minDist) {
                GameInteractionHelper.stepTowards(player, target.position(), false);
            } else {
                player.setSprinting(false);
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                player.setSprinting(false);
                player.setDeltaMovement(Vec3.ZERO);
            }
        }
    }

    private static final class PostureHandler implements CapabilityHandler {

        private static final String KEY_POSE = "posture_pose";
        private static final String KEY_END_TICK = "posture_end_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            String pose = args.get("pose").toString();
            int duration = ((Number) args.get("duration_ticks")).intValue();
            AngelFakePlayer player = ctx.fakePlayer();

            if ("stand".equals(pose)) {
                if (player != null) {
                    player.setShiftKeyDown(false);
                    player.setSprinting(false);
                }
                return CapabilityResult.success("已切换为站立姿态。");
            }
            if ("jump".equals(pose)) {
                if (player != null && player.onGround()) {
                    player.jumpFromGround();
                }
                return CapabilityResult.success("已执行跳跃。");
            }

            // sneak 持续姿态
            if (player != null) {
                player.setShiftKeyDown(true);
            }
            task.putState(KEY_POSE, pose);
            task.putState(KEY_END_TICK, ctx.gameTime() + duration);
            return CapabilityResult.accepted(task.uuid(), "开始保持潜行姿态 " + duration + " tick。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                player.setShiftKeyDown(true);
            }
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick == null || ctx.gameTime() >= endTick) {
                onCancel(ctx, task);
                return true;
            }
            return false;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player != null) {
                player.setShiftKeyDown(false);
            }
        }
    }
}
