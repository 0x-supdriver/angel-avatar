package com.angelavatar.mods.capability.modules;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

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
    /**
     * 0x03 原 {@code run_command} 槽位。裸指令入口已按决策 §5 移除，
     * 同一槽位改为只读范围查询，替代"逐格 execute if block"探测。
     */
    public static final int QUERY_BLOCKS = CapabilityId.encode(CapabilityId.MODULE_CORE, 0x03);

    /** query_blocks 单次最多返回的不同方块种类，避免刷屏与上下文膨胀。 */
    private static final int QUERY_BLOCKS_MAX_TYPES = 24;
    /** query_blocks 返回的样本坐标上限。 */
    private static final int QUERY_BLOCKS_MAX_SAMPLES = 16;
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
                "一次性查询假人周围较小半径内的方块分布（按方块 id 汇总 + 少量样本坐标），用于替代逐格探测",
                CapabilityChannel.NONE,
                true,
                true,
                0,
                List.of(
                        ParamSchema.optional("radius", ParamSchema.ParamType.INT, 2, "1..4")
                ),
                CoreCapabilities::handleQueryBlocks
        ));
    }

    private static CapabilityResult handleStopAll(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        int stopped = ctx.capabilitySet().runtime().stopAll(ctx.capabilitySet(), ctx);
        return CapabilityResult.success("已中止全部任务（共 " + stopped + " 个）。");
    }

    /**
     * 只读扫描假人周围 radius 格立方体内的非空气方块，按方块 id 汇总。
     *
     * <p>半径钳制在 1..4（schema 已限制），只读本地已加载区块，不触发新区块加载。
     */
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

        BlockPos center = player.blockPosition();
        Map<String, Integer> counts = new LinkedHashMap<>();
        List<Map<String, Object>> samples = new ArrayList<>();
        int nonAir = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= radius; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    BlockState state = player.level().getBlockState(pos);
                    if (state.isAir()) {
                        continue;
                    }
                    nonAir++;
                    String id = blockId(state);
                    counts.merge(id, 1, Integer::sum);
                    if (samples.size() < QUERY_BLOCKS_MAX_SAMPLES) {
                        Map<String, Object> sample = new LinkedHashMap<>();
                        sample.put("dx", dx);
                        sample.put("dy", dy);
                        sample.put("dz", dz);
                        sample.put("block", id);
                        samples.add(sample);
                    }
                }
            }
        }

        List<Map<String, Object>> top = new ArrayList<>();
        counts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(QUERY_BLOCKS_MAX_TYPES)
                .forEach(e -> {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("block", e.getKey());
                    entry.put("count", e.getValue());
                    top.add(entry);
                });

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("radius", radius);
        data.put("center", Map.of("x", center.getX(), "y", center.getY(), "z", center.getZ()));
        data.put("non_air_blocks", nonAir);
        data.put("block_types", counts.size());
        data.put("counts", top);
        data.put("samples", samples);
        return CapabilityResult.success(
                "半径 " + radius + " 内共 " + nonAir + " 个非空气方块，" + counts.size() + " 种。", data);
    }

    private static String blockId(BlockState state) {
        try {
            return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        } catch (Throwable ignored) {
            return state.getBlock().getName().getString();
        }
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
