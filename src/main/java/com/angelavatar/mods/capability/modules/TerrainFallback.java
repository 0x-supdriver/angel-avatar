package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.capability.*;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import static com.angelavatar.mods.capability.modules.TerrainSearch.*;

/** 每条显式移动指令持有一个实例。规划、冷却和已下发的动作互相独立。 */
final class TerrainFallback {
    static final class Cooldown {
        private int failures;
        private long until;
        private BlockPos start, goal;

        boolean ready(long now, BlockPos from, BlockPos to) {
            if (start != null && (!from.equals(start) || goal.distSqr(to) > 16)) {
                if (failures > 0) until = now;
                failures = 0;
            }
            return now >= until;
        }

        void finish(long now, BlockPos from, BlockPos to, boolean success) {
            start = from;
            goal = to;
            until = now + (success ? 80 : Math.min(600, 80 << failures));
            failures = success ? 0 : Math.min(4, failures + 1);
        }
    }

    private final Cooldown cooldown = new Cooldown();
    private CompletableFuture<Plan> pending;
    private BlockPos start, goal;
    private Level level;
    private List<Step> steps = List.of();
    private int finished = -1;
    private long deadline;
    private boolean jumped;
    private BridgeStep bridge;
    private boolean partial;
    private boolean resuming;

    boolean needsContinuation(Vec3 last, Vec3 target) {
        return partial || last.distanceToSqr(target) > 1.5D;
    }
    boolean successfulCooldown() { return cooldown.failures == 0; }
    boolean resuming() { return resuming; }
    void resume() { resuming = true; }
    void resumed() { resuming = false; }

    private BlockPos mining;
    private final WorldCapabilities.MineHandler mine = new WorldCapabilities.MineHandler();

    private static boolean enabled(AvatarRuntimeContext ctx, int id) {
        return ctx.capabilitySet().entry(id).map(CapabilityEntry::enabled).orElse(false);
    }

    static boolean allowed(AngelFakePlayer player) {
        return AvatarConfig.effectiveBehavior(player.getPlayerId()).allowWorldModify();
    }

    boolean planning() { return pending != null; }
    boolean following() { return !steps.isEmpty(); }
    boolean needsAction(int index) {
        return index > finished && index < steps.size() && steps.get(index).action() != Action.WALK;
    }

    boolean waitingForRetry(AvatarRuntimeContext ctx, BlockPos target) {
        if (start == null || !ctx.fakePlayer().onGround()) return false;
        // 成功后的冷却不阻止另一段桥。连续失败已走完 4/8/16/30 秒退避后交回卡死处理。
        if (!ready(ctx, target)) return true;
        return cooldown.failures < 4 && !following();
    }

    boolean ready(AvatarRuntimeContext ctx, BlockPos target) {
        return cooldown.ready(ctx.gameTime(), ctx.fakePlayer().blockPosition(), target);
    }

    void begin(AvatarRuntimeContext ctx, BlockPos target, int drop, int blocks) {
        var player = ctx.fakePlayer();
        start = player.blockPosition().immutable();
        goal = target;
        level = player.level();
        pending = TerrainSnapshot.capture(player, goal, drop, enabled(ctx, WorldCapabilities.PLACE) ? blocks : 0,
                enabled(ctx, WorldCapabilities.MINE));
    }

    // null 表示尚未返回。回收 future 时立即启动 CD，即使搜索异常或计划已经失效。
    List<Vec3> poll(AvatarRuntimeContext ctx) {
        if (!pending.isDone()) return null;
        var player = ctx.fakePlayer();
        try {
            Plan plan = pending.join();
            if (level == player.level() && start.equals(player.blockPosition()) && allowed(player)) {
                steps = plan.steps();
                partial = !plan.complete() && !steps.isEmpty();
                finished = -1;
            }
            return steps.stream().map(Step::point).toList();
        } finally {
            pending = null;
            cooldown.finish(ctx.gameTime(), start, goal, !steps.isEmpty());
        }
    }

    void discard() {
        steps = List.of();
        bridge = null;
        partial = false;
        finished = -1;
        deadline = 0;
    }

    void cancel(AvatarRuntimeContext ctx, Task task) {
        if (pending != null) pending.cancel(false);
        pending = null;
        if (mining != null) mine.onCancel(ctx, task);
        mining = null;
        jumped = false;
        task.setTerrainStep(false);
        discard();
    }

    private boolean fail(AvatarRuntimeContext ctx, Task task, String reason) {
        cancel(ctx, task);
        ctx.fakePlayer().setShiftKeyDown(false);
        task.markFailed(reason);
        return true;
    }

    // 保持与 MoveHandler.tick 一致的语义。true 终止任务，false 在下一 tick 继续。
    boolean tick(AvatarRuntimeContext ctx, Task task, int index) {
        var player = ctx.fakePlayer();
        if (!player.isAlive() || level != player.level() || !allowed(player)) return fail(ctx, task, "改地形权限或维度已变化");
        // 徒手挖两块石头约需 300 tick，两块深板岩约需 600 tick。超时不能反过来加速挖掘。
        Step step = steps.get(index);
        if (deadline == 0) deadline = ctx.gameTime() + switch (step.action()) {
            case DIG_BOTH -> 680;
            case DIG_HEAD, DIG_FEET -> 380;
            default -> 200;
        };
        if (ctx.gameTime() >= deadline) return fail(ctx, task, "越障动作超时");
        BlockPos to = BlockPos.containing(step.point());
        BlockPos from = index == 0 ? start : BlockPos.containing(steps.get(index - 1).point());
        if (!task.terrainStep()) {
            Vec3 center = Vec3.atBottomCenterOf(from);
            if (!player.onGround() || player.position().distanceToSqr(center) > 0.08) {
                GameInteractionHelper.stepTowards(player, center, false);
                return false;
            }
            for (var running : ctx.capabilitySet().runtime().currentTasks()) {
                if (ctx.capabilitySet().registry().findById(running.capabilityId())
                        .map(c -> c.channel() == CapabilityChannel.HAND || c.channel() == CapabilityChannel.HEAD).orElse(false)) return false;
            }
            task.setTerrainStep(true);
        }
        player.setSprinting(false);
        player.setDeltaMovement(0, player.getDeltaMovement().y, 0);
        if (!level.isLoaded(to) || !GameInteractionHelper.isWithinBlockReach(player, to)
                || (step.action() != Action.BRIDGE && Math.hypot(player.getX() - from.getX() - 0.5, player.getZ() - from.getZ() - 0.5) > 0.45))
            return fail(ctx, task, "越障位置不可达");

        if (step.action() == Action.BRIDGE) {
            if (!enabled(ctx, WorldCapabilities.PLACE)) return fail(ctx, task, "放置能力已禁用");
            if (bridge == null) bridge = new BridgeStep(from, to);
            var result = bridge.tick(player);
            if (result == BridgeStep.Result.WAIT) return false;
            if (result == BridgeStep.Result.FAILED) return fail(ctx, task, "搭桥支撑、站位或材料已失效");
            bridge = null;
        } else if (step.action() == Action.PILLAR) {
            BlockPos support = to.below();
            if (!enabled(ctx, WorldCapabilities.PLACE) || !level.getBlockState(support).isAir())
                return fail(ctx, task, "越障放置点已失效");
            if (!jumped) {
                if (!level.getBlockState(to.above()).isAir()) return fail(ctx, task, "垫高净空不足");
                player.setShiftKeyDown(false);
                player.setDeltaMovement(0, 0.42, 0);
                player.setOnGround(false);
                jumped = true;
                return false;
            }
            if (player.getY() < support.getY() + 1.02) return false;
            if (!RealisticBlockHelper.placeBlockRealistically(player, support, LocomotionCapabilities::isLowValueBlockItem)
                    || level.getBlockState(support).isAir()) return fail(ctx, task, "越障方块放置失败");
        } else {
            if (!enabled(ctx, WorldCapabilities.MINE)) return fail(ctx, task, "挖掘能力已禁用");
            // 先验证整个门洞，再按上、下顺序复用 mine 的换工具、进度、权限与取消逻辑。
            if (mining == null) {
                for (int height = 1; height >= 0; height--) {
                    BlockPos pos = to.above(height);
                    if (level.getBlockState(pos).isAir()) continue;
                    if ((height == 1 && step.action() == Action.DIG_FEET)
                            || (height == 0 && step.action() == Action.DIG_HEAD)
                            || !TerrainSnapshot.mayDig(level, pos)) return fail(ctx, task, "破墙位置受保护或已变化");
                }
                BlockPos pos = !level.getBlockState(to.above()).isAir() ? to.above() : to;
                if (!level.getBlockState(pos).isAir()) {
                    var result = mine.start(ctx, task, Map.of("x", pos.getX(), "y", pos.getY(), "z", pos.getZ()));
                    if (!result.isOk()) return fail(ctx, task, result.message());
                    mining = pos;
                }
            }
            if (mining != null) {
                if (!mine.tick(ctx, task)) return false;
                if (task.isFailed()) return fail(ctx, task, task.failureReason());
                mining = null;
                if (!level.getBlockState(to).isAir() || !level.getBlockState(to.above()).isAir()) return false;
            }
        }
        task.setTerrainStep(false);
        finished = index;
        jumped = false;
        deadline = 0;
        return false;
    }
}
