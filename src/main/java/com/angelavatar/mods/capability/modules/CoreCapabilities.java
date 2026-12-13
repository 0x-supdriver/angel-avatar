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
import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.vision.BlockPanorama;

/**
 * 0x0 通用与流控子模块（Core）。
 */
public final class CoreCapabilities {

    public static final int WAIT = CapabilityId.encode(CapabilityId.MODULE_CORE, 0x01);
    public static final int STOP_ALL = CapabilityId.encode(CapabilityId.MODULE_CORE, 0x02);
    /**
     * 0x03 原 {@code run_command} 槽位。裸指令入口已按决策 §5 移除，
     * 同一槽位改为只读范围查询，替代"逐格 execute if block"探测。
     */
    public static final int QUERY_BLOCKS = CapabilityId.encode(CapabilityId.MODULE_CORE, 0x03);

    public static final int SIGHT = CapabilityId.encode(CapabilityId.MODULE_CORE, 0x04);

    /** query_blocks 每假人上次成功查询的 tick（冷却判定）。 */
    private static final Map<String, Long> LAST_QUERY_BLOCKS_TICK = new java.util.concurrent.ConcurrentHashMap<>();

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
                QUERY_BLOCKS,
                "query_blocks",
                "360° 环视周围可见方块，返回数量统计及各类最近样本相对脚下的坐标，遮挡后的方块不计入",
                CapabilityChannel.NONE,
                true,
                true,
                0,
                List.of(
                        ParamSchema.optional("radius", ParamSchema.ParamType.INT, 2, "1..4")
                ),
                CoreCapabilities::handleQueryBlocks
        ));

        registry.register(new Capability(
                SIGHT, "sight", "立即刷新当前朝向的视野短句，结果通过 sight 状态同步",
                CapabilityChannel.NONE, true, true, 0, List.of(),
                (ctx, task, args) -> ctx.fakePlayer() != null && BridgeManager.requestSight(ctx.fakePlayer())
                        ? CapabilityResult.success("视野状态已提交。")
                        : CapabilityResult.failed("视野采集未开启或连接不可用。")
        ));
    }

    private static CapabilityResult handleStopAll(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        int stopped = ctx.capabilitySet().runtime().stopAll(ctx.capabilitySet(), ctx);
        return CapabilityResult.success("已中止全部任务（共 " + stopped + " 个）。");
    }

    private static CapabilityResult handleQueryBlocks(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        var player = ctx.fakePlayer();
        if (player == null || player.level() == null) {
            return CapabilityResult.failed("假人未上线或世界不可用。");
        }
        // 冷却由 limits.yml 的 query_blocks_cooldown_ticks 控制（0 = 无冷却），动态生效
        int cooldown = com.angelavatar.mods.config.AvatarConfig.limits.queryBlocksCooldownTicks();
        if (cooldown > 0) {
            long now = ctx.gameTime();
            Long last = LAST_QUERY_BLOCKS_TICK.get(player.getPlayerId());
            if (last != null && now - last < cooldown) {
                long remain = cooldown - (now - last);
                return CapabilityResult.rejected("query_blocks 冷却中（剩余 " + remain + " tick）。");
            }
            LAST_QUERY_BLOCKS_TICK.put(player.getPlayerId(), now);
        }
        int radius = ((Number) args.getOrDefault("radius", 2)).intValue();
        radius = Math.max(1, Math.min(4, radius));

        var data = BlockPanorama.scan(player, radius);
        return CapabilityResult.success("半径 " + radius + " 内可见 " + data.get("non_air_blocks")
                + " 个非空气方块，" + data.get("block_types") + " 种。", data);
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
