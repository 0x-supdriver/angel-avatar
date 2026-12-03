package com.angelavatar.mods.capability.modules;

import java.util.List;
import java.util.Map;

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
 * 0x7 预设复合动作子模块：shift_dance。
 */
public final class PresetCapabilities {

    public static final int SHIFT_DANCE = CapabilityId.encode(CapabilityId.MODULE_PRESET, 0x00);

    private PresetCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                SHIFT_DANCE,
                "shift_dance",
                "快速连续下蹲起身打招呼/庆祝演出动作",
                CapabilityChannel.LOCOMOTION,
                true,
                true,
                20,
                List.of(
                        ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 40, "10..200")
                ),
                new ShiftDanceHandler()
        ));
    }

    private static final class ShiftDanceHandler implements CapabilityHandler {
        private static final String KEY_END_TICK = "shift_dance_end";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            int duration = args.get("duration_ticks") instanceof Number n ? n.intValue() : 40;
            task.putState(KEY_END_TICK, ctx.gameTime() + duration);
            return CapabilityResult.accepted(task.uuid(), "开始 Shift 舞动演出（" + duration + " tick）。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            if (player == null || endTick == null || ctx.gameTime() >= endTick) {
                if (player != null) {
                    player.setShiftKeyDown(false);
                }
                return true;
            }
            player.setShiftKeyDown((ctx.gameTime() / 4L) % 2L == 0L);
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
