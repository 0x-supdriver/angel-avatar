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
 * 0x2 视线与朝向子模块（Head）。
 *
 * <p>使用独立 {@link CapabilityChannel#HEAD} 通道，可与 {@code move} / {@code follow} 并行执行；
 * 全部采用原版生物角速度上限平滑转头，避免 1 tick 瞬间甩头。
 */
public final class HeadCapabilities {

    public static final int LOOK_AT = CapabilityId.encode(CapabilityId.MODULE_HEAD, 0x00);
    public static final int LOOK_DIR = CapabilityId.encode(CapabilityId.MODULE_HEAD, 0x01);

    private static final float MAX_YAW_STEP = 28.0F;
    private static final float MAX_PITCH_STEP = 22.0F;

    private HeadCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                LOOK_AT,
                "look_at",
                "平滑看向指定坐标或实体，支持 track=true 持续追踪（可与移动并行）",
                CapabilityChannel.HEAD,
                true,
                true,
                0,
                List.of(
                        ParamSchema.optional("target", ParamSchema.ParamType.STRING, ""),
                        ParamSchema.optional("x", ParamSchema.ParamType.FLOAT, null),
                        ParamSchema.optional("y", ParamSchema.ParamType.FLOAT, null),
                        ParamSchema.optional("z", ParamSchema.ParamType.FLOAT, null),
                        ParamSchema.optional("track", ParamSchema.ParamType.BOOL, false),
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 60, "0..72000")
                ),
                new LookAtHandler()
        ));

        registry.register(new Capability(
                LOOK_DIR,
                "look_dir",
                "按绝对或相对 yaw/pitch 角度平滑转向",
                CapabilityChannel.HEAD,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("yaw", ParamSchema.ParamType.FLOAT),
                        ParamSchema.required("pitch", ParamSchema.ParamType.FLOAT, "-90..90"),
                        ParamSchema.optional("relative", ParamSchema.ParamType.BOOL, false)
                ),
                new LookDirHandler()
        ));
    }

    private static final class LookDirHandler implements CapabilityHandler {
        private static final String KEY_YAW = "look_dir_yaw";
        private static final String KEY_PITCH = "look_dir_pitch";
        private static final String KEY_TICKS = "look_dir_ticks";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            float yaw = ((Number) args.get("yaw")).floatValue();
            float pitch = ((Number) args.get("pitch")).floatValue();
            boolean relative = Boolean.TRUE.equals(args.get("relative"));

            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.success(String.format("已转向 yaw=%.1f, pitch=%.1f。", yaw, pitch));
            }
            float targetYaw = relative ? player.getYRot() + yaw : yaw;
            float targetPitch = relative ? player.getXRot() + pitch : pitch;
            if (GameInteractionHelper.smoothLookTowards(player, targetYaw, targetPitch, MAX_YAW_STEP, MAX_PITCH_STEP)) {
                return CapabilityResult.success(String.format("已转向 yaw=%.1f, pitch=%.1f。", targetYaw, targetPitch));
            }
            task.putState(KEY_YAW, targetYaw);
            task.putState(KEY_PITCH, targetPitch);
            task.putState(KEY_TICKS, 0);
            return CapabilityResult.accepted(task.uuid(),
                    String.format("开始平滑转向 yaw=%.1f, pitch=%.1f。", targetYaw, targetPitch));
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            Float yaw = task.getState(KEY_YAW, Float.class);
            Float pitch = task.getState(KEY_PITCH, Float.class);
            if (player == null || yaw == null || pitch == null) {
                return true;
            }
            int ticks = Optional.ofNullable(task.getState(KEY_TICKS, Integer.class)).orElse(0) + 1;
            task.putState(KEY_TICKS, ticks);
            if (ticks > 20) {
                GameInteractionHelper.applyLook(player, yaw, pitch);
                return true;
            }
            return GameInteractionHelper.smoothLookTowards(player, yaw, pitch, MAX_YAW_STEP, MAX_PITCH_STEP);
        }
    }

    private static final class LookAtHandler implements CapabilityHandler {

        private static final String KEY_TARGET_NAME = "look_target_name";
        private static final String KEY_TARGET_POS = "look_target_pos";
        private static final String KEY_TRACK = "look_track";
        private static final String KEY_END_TICK = "look_end_tick";
        private static final String KEY_TICKS = "look_ticks";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            String targetName = args.getOrDefault("target", "").toString().trim();
            boolean hasCoords = args.get("x") instanceof Number
                    && args.get("y") instanceof Number
                    && args.get("z") instanceof Number;
            if (targetName.isEmpty() && !hasCoords) {
                return CapabilityResult.rejected("look_at 需要提供 target（实体名/UUID）或 x/y/z 坐标。");
            }

            Vec3 targetPos = hasCoords
                    ? new Vec3(((Number) args.get("x")).doubleValue(),
                    ((Number) args.get("y")).doubleValue(),
                    ((Number) args.get("z")).doubleValue())
                    : null;

            boolean track = Boolean.TRUE.equals(args.get("track"));
            int duration = Math.min(((Number) args.get("duration_ticks")).intValue(),
                    com.angelavatar.mods.config.AvatarConfig.limits.lookAtTrackMaxTicks());

            task.putState(KEY_TARGET_NAME, targetName);
            task.putState(KEY_TARGET_POS, targetPos);
            task.putState(KEY_TRACK, track);
            task.putState(KEY_TICKS, 0);

            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return track
                        ? CapabilityResult.accepted(task.uuid(), "开始持续注视目标。")
                        : CapabilityResult.success("已看向目标。");
            }

            Optional<Vec3> pointOpt = resolvePoint(task, player, targetName, targetPos);
            if (pointOpt.isEmpty()) {
                return CapabilityResult.rejected("未找到注视目标: " + targetName);
            }
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), pointOpt.get());
            boolean aligned = GameInteractionHelper.smoothLookTowards(
                    player, angles[0], angles[1], MAX_YAW_STEP, MAX_PITCH_STEP);

            if (!track && aligned) {
                return CapabilityResult.success("已看向目标。");
            }
            task.putState(KEY_END_TICK, track && duration > 0 ? ctx.gameTime() + duration : 0L);
            return CapabilityResult.accepted(task.uuid(),
                    track
                            ? ("开始持续平滑注视目标" + (duration > 0 ? "（" + duration + " tick）" : "") + "。")
                            : "开始平滑转向目标。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            boolean track = Boolean.TRUE.equals(task.getState(KEY_TRACK, Boolean.class));
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (track && endTick != null && endTick > 0L && ctx.gameTime() >= endTick) {
                return true;
            }
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return true;
            }
            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            Vec3 targetPos = task.getState(KEY_TARGET_POS, Vec3.class);
            Optional<Vec3> pointOpt = resolvePoint(task, player, targetName, targetPos);
            if (pointOpt.isEmpty()) {
                return !track;
            }
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), pointOpt.get());
            boolean aligned = GameInteractionHelper.smoothLookTowards(
                    player, angles[0], angles[1], MAX_YAW_STEP, MAX_PITCH_STEP);
            if (!track) {
                int ticks = Optional.ofNullable(task.getState(KEY_TICKS, Integer.class)).orElse(0) + 1;
                task.putState(KEY_TICKS, ticks);
                return aligned || ticks >= 20;
            }
            return false;
        }

        private static Optional<Vec3> resolvePoint(Task task, AngelFakePlayer player, String targetName, Vec3 fallbackPos) {
            if (targetName != null && !targetName.isEmpty()) {
                Optional<Entity> entityOpt = GameInteractionHelper.findEntity(player, targetName,
                        com.angelavatar.mods.config.AvatarConfig.limits.lookAtMaxDistanceBlocks());
                task.bindTarget(entityOpt.map(Entity::getUUID).orElse(null), player.getCapabilitySet().runtime());
                if (entityOpt.isPresent()) {
                    return Optional.of(entityOpt.get().getEyePosition());
                }
                return Optional.empty();
            }
            return Optional.ofNullable(fallbackPos);
        }
    }
}
