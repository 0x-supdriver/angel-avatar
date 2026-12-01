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
 * <p>使用独立 {@link CapabilityChannel#HEAD} 通道，可与 {@code move} / {@code follow} 并行执行。
 */
public final class HeadCapabilities {

    public static final int LOOK_AT = CapabilityId.encode(CapabilityId.MODULE_HEAD, 0x00);
    public static final int LOOK_DIR = CapabilityId.encode(CapabilityId.MODULE_HEAD, 0x01);

    private HeadCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                LOOK_AT,
                "look_at",
                "看向指定坐标或实体，支持 track=true 持续追踪（可与移动并行）",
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
                "按绝对或相对 yaw/pitch 角度转向",
                CapabilityChannel.HEAD,
                true,
                true,
                0,
                List.of(
                        ParamSchema.required("yaw", ParamSchema.ParamType.FLOAT),
                        ParamSchema.required("pitch", ParamSchema.ParamType.FLOAT, "-90..90"),
                        ParamSchema.optional("relative", ParamSchema.ParamType.BOOL, false)
                ),
                HeadCapabilities::handleLookDir
        ));
    }

    private static CapabilityResult handleLookDir(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        float yaw = ((Number) args.get("yaw")).floatValue();
        float pitch = ((Number) args.get("pitch")).floatValue();
        boolean relative = Boolean.TRUE.equals(args.get("relative"));

        AngelFakePlayer player = ctx.fakePlayer();
        if (player != null) {
            float targetYaw = relative ? player.getYRot() + yaw : yaw;
            float targetPitch = relative ? player.getXRot() + pitch : pitch;
            GameInteractionHelper.applyLook(player, targetYaw, targetPitch);
        }
        return CapabilityResult.success(String.format("已转向 yaw=%.1f, pitch=%.1f。", yaw, pitch));
    }

    private static final class LookAtHandler implements CapabilityHandler {

        private static final String KEY_TARGET_NAME = "look_target_name";
        private static final String KEY_TARGET_POS = "look_target_pos";
        private static final String KEY_END_TICK = "look_end_tick";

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

            task.putState(KEY_TARGET_NAME, targetName);
            task.putState(KEY_TARGET_POS, targetPos);

            boolean applied = lookOnce(ctx.fakePlayer(), targetName, targetPos);
            boolean track = Boolean.TRUE.equals(args.get("track"));
            int duration = ((Number) args.get("duration_ticks")).intValue();

            if (!track) {
                return applied
                        ? CapabilityResult.success("已看向目标。")
                        : CapabilityResult.rejected("未找到注视目标: " + targetName);
            }

            task.putState(KEY_END_TICK, duration > 0 ? ctx.gameTime() + duration : 0L);
            return CapabilityResult.accepted(task.uuid(),
                    "开始持续注视目标" + (duration > 0 ? "（" + duration + " tick）" : "") + "。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (endTick != null && endTick > 0L && ctx.gameTime() >= endTick) {
                return true;
            }
            String targetName = task.getState(KEY_TARGET_NAME, String.class);
            Vec3 targetPos = task.getState(KEY_TARGET_POS, Vec3.class);
            lookOnce(ctx.fakePlayer(), targetName, targetPos);
            return false;
        }

        private static boolean lookOnce(AngelFakePlayer player, String targetName, Vec3 fallbackPos) {
            if (player == null) {
                return true;
            }
            Vec3 point = fallbackPos;
            if (targetName != null && !targetName.isEmpty()) {
                Optional<Entity> entityOpt = GameInteractionHelper.findEntity(player, targetName);
                if (entityOpt.isEmpty()) {
                    return false;
                }
                point = entityOpt.get().getEyePosition();
            }
            if (point == null) {
                return false;
            }
            float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), point);
            GameInteractionHelper.applyLook(player, angles[0], angles[1]);
            return true;
        }
    }
}
