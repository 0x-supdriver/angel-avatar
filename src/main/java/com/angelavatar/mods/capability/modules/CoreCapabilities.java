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

/**
 * 0x0 通用与流控子模块（Core）。
 */
public final class CoreCapabilities {

    public static final int WAIT = CapabilityId.encode(CapabilityId.MODULE_CORE, 0x01);
    public static final int STOP_ALL = CapabilityId.encode(CapabilityId.MODULE_CORE, 0x02);
    public static final int RUN_COMMAND = CapabilityId.encode(CapabilityId.MODULE_CORE, 0x03);

    private CoreCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                WAIT,
                "wait",
                "等待指定 tick，用于任务队列间隔控制",
                CapabilityChannel.NONE,
                true,
                true,
                0,
                List.of(ParamSchema.optional("duration_ticks", ParamSchema.ParamType.INT, 20, "1..72000")),
                new WaitHandler()
        ));

        registry.register(new Capability(
                STOP_ALL,
                "stop_all",
                "中止当前假人所有运行中与排队中的任务，立即恢复空闲",
                CapabilityChannel.NONE,
                true,
                true,
                0,
                List.of(),
                CoreCapabilities::handleStopAll
        ));

        registry.register(new Capability(
                RUN_COMMAND,
                "run_command",
                "以假人身份执行一条 Minecraft 指令（无需带前导斜杠）",
                CapabilityChannel.NONE,
                false,
                true,
                10,
                List.of(
                        ParamSchema.required("command", ParamSchema.ParamType.STRING, "len:1..256")
                ),
                CoreCapabilities::handleRunCommand
        ));
    }

    private static CapabilityResult handleRunCommand(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        var player = ctx.fakePlayer();
        if (player == null || player.level().getServer() == null) {
            return CapabilityResult.failed("假人未上线或服务端不可用。");
        }
        String cmd = String.valueOf(args.get("command")).trim();
        if (cmd.startsWith("/")) {
            cmd = cmd.substring(1);
        }
        if (cmd.isEmpty()) {
            return CapabilityResult.failed("指令不能为空。");
        }
        player.level().getServer().getCommands().performPrefixedCommand(player.createCommandSourceStack(), cmd);
        return CapabilityResult.success("已执行指令：/" + cmd);
    }

    private static CapabilityResult handleStopAll(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        int stopped = ctx.capabilitySet().runtime().stopAll(ctx.capabilitySet(), ctx);
        return CapabilityResult.success("已中止全部任务（共 " + stopped + " 个）。");
    }

    private static final class WaitHandler implements CapabilityHandler {

        private static final String KEY_END_TICK = "wait_end_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            int duration = ((Number) args.get("duration_ticks")).intValue();
            task.putState(KEY_END_TICK, ctx.gameTime() + duration);
            return CapabilityResult.accepted(task.uuid(), "开始等待 " + duration + " tick。");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            Long endTick = task.getState(KEY_END_TICK, Long.class);
            return endTick == null || ctx.gameTime() >= endTick;
        }
    }
}
