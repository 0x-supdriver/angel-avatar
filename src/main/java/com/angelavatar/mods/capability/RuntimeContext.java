package com.angelavatar.mods.capability;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

/**
 * 假人运行时任务调度上下文。
 *
 * <p>维护等待队列 {@code task_q} 与并行运行队列 {@code cur_task_q}，在 MC 服务端主线程每 tick 推进。
 */
public final class RuntimeContext {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** P07：每客户端等待队列上限，满时拒绝入队并回传错误，避免无限堆积。 */
    private static final int MAX_QUEUE_SIZE = 64;

    private final LinkedList<Task> taskQ = new LinkedList<>();
    private final List<Task> curTaskQ = new ArrayList<>();
    private final TaskCompletions completions;

    RuntimeContext(TaskCompletions completions) {
        this.completions = completions;
    }

    private long revision;
    private long lastLookTick = Long.MIN_VALUE;

    /** 保留当 tick 的视角占用，包含瞬时完成及刚刚结束的原语。 */
    public long lastLookTick() { return lastLookTick; }

    public long revision() { return revision; }
    void changed() { revision++; }

    public List<Task> taskQueue() {
        return Collections.unmodifiableList(taskQ);
    }

    /** 并行任务锁定同一个目标时仍只保留一份实体。 */
    public UUID singleTarget() {
        UUID target = null;
        for (Task task : curTaskQ) {
            if (task.state() == Task.State.SUSPEND || task.targetUuid() == null) continue;
            if (target != null && !target.equals(task.targetUuid())) return null;
            target = task.targetUuid();
        }
        return target;
    }

    public List<Task> currentTasks() {
        return Collections.unmodifiableList(curTaskQ);
    }

    public List<CompletedTask> completedTasks() { return completions.snapshot(); }

    public List<CompletedTask> drainCompletedTasks() { return completions.drain(); }

    /**
     * 将任务加入等待队列并刷新 {@code next_task_uuid} 链。
     *
     * @return 入队成功返回 true；队列已达上限（64）时返回 false（P07）
     */
    public boolean enqueue(Task task) {
        if (taskQ.size() >= MAX_QUEUE_SIZE) {
            LOGGER.warn("任务队列已满（上限 {}），拒绝入队：{}", MAX_QUEUE_SIZE, CapabilityId.formatHex(task.capabilityId()));
            return false;
        }
        task.setState(Task.State.IDLE);
        taskQ.addLast(task);
        changed();
        refreshNextLinks();
        return true;
    }

    /** 断线仍按原策略丢弃等待任务，明确记录中断原因。 */
    public void clearQueuedTasks(CapabilitySet set, AvatarRuntimeContext ctx) {
        while (!taskQ.isEmpty()) {
            Task task = taskQ.removeFirst();
            changed();
            var cap = set.registry().findById(task.capabilityId()).orElse(null);
            completions.finish(cap, task, CompletedTask.Outcome.CANCELLED, ctx.gameTime(), "连接断开", ctx);
        }
    }

    /** 当前等待队列长度（供上限断言/状态上报）。 */
    public int queuedCount() {
        return taskQ.size();
    }

    /**
     * 立即尝试启动任务；若同通道冲突且不可打断，则入队等待。
     */
    public CapabilityResult submit(Capability capability, Task task, CapabilitySet set, AvatarRuntimeContext ctx) {
        // IDLE 通道为最低优先级待机通道：忙碌时直接跳过；任意非 IDLE 任务提交时立刻打断正在运行的 IDLE 任务
        if (capability.channel() == CapabilityChannel.IDLE) {
            if (!curTaskQ.isEmpty() || !taskQ.isEmpty()) {
                return CapabilityResult.rejected("假人当前忙碌，跳过待机动作。");
            }
        } else {
            cancelIdleTasks(set, ctx);
        }

        Task conflict = findChannelConflict(capability.channel(), set.registry());
        if (conflict != null) {
            Capability conflictCap = set.registry().findById(conflict.capabilityId()).orElse(null);
            boolean conflictProtected = conflict.terrainStep() || (conflictCap != null && !conflictCap.interruptible());
            if (!task.preempt() || conflictProtected) {
                if (!enqueue(task)) {
                    return completions.reject(capability, capability.name(), task.source(), ctx, "任务队列已满（上限 " + MAX_QUEUE_SIZE + "），请稍后重试。");
                }
                if (capability.channel() != CapabilityChannel.IDLE) {
                    LOGGER.debug("假人 {} 任务 {} ({}) 入队等待（通道={}，运行={}，排队={}）",
                            set.ownerPlayerId(), task.uuid(), capability.name(),
                            capability.channel(), curTaskQ.size(), taskQ.size());
                }
                return CapabilityResult.accepted(task.uuid(),
                        "通道 " + capability.channel() + " 忙碌，任务已按顺序入队等待。");
            }
            cancelRunningTask(conflict, set, ctx, "被同通道新任务抢占");
        } else if (!task.preempt() && hasQueuedChannelTask(capability.channel(), set.registry())) {
            if (!enqueue(task)) {
                return completions.reject(capability, capability.name(), task.source(), ctx, "任务队列已满（上限 " + MAX_QUEUE_SIZE + "），请稍后重试。");
            }
            if (capability.channel() != CapabilityChannel.IDLE) {
                LOGGER.debug("假人 {} 任务 {} ({}) 入队等待（通道={}，运行={}，排队={}）",
                        set.ownerPlayerId(), task.uuid(), capability.name(),
                        capability.channel(), curTaskQ.size(), taskQ.size());
            }
            return CapabilityResult.accepted(task.uuid(),
                    "通道 " + capability.channel() + " 已有排队任务，已按顺序入队等待。");
        }

        return startTaskNow(capability, task, set, ctx);
    }

    /** 每 tick 推进运行中任务，并尝试从 {@code task_q} 调度就绪任务。 */
    public void tick(long gameTime, CapabilitySet set, AvatarRuntimeContext ctx) {
        // 1. 推进 cur_task_q
        Iterator<Task> runningIt = curTaskQ.iterator();
        while (runningIt.hasNext()) {
            Task task = runningIt.next();
            Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
            if (cap == null) {
                runningIt.remove();
                changed();
                completions.finish(null, task, CompletedTask.Outcome.FAILED, gameTime, "能力已移除", ctx);
                continue;
            }
            CapabilityResult result;
            try {
                if (cap.controlsLook()) lastLookTick = gameTime;
                if (!cap.handler().tick(ctx, task)) continue;
                result = task.terminalResult();
            } catch (RuntimeException e) {
                LOGGER.warn("假人 {} 能力 {} tick 执行异常", set.ownerPlayerId(), cap.name(), e);
                safeCancel(cap, task, ctx);
                result = CapabilityResult.failed("执行异常: " + e.getMessage());
            }
            runningIt.remove();
            changed();
            complete(cap, task, result, gameTime, set, ctx);
        }

        // 2. 从 task_q 调度可并行或已释放通道的任务
        boolean queueChanged = false;
        Iterator<Task> pendingIt = taskQ.iterator();
        while (pendingIt.hasNext()) {
            Task task = pendingIt.next();
            Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
            if (cap == null) {
                pendingIt.remove();
                changed();
                queueChanged = true;
                completions.finish(null, task, CompletedTask.Outcome.SKIPPED, gameTime, "能力已移除", ctx);
                continue;
            }
            CapabilityEntry entry = set.entry(cap.id()).orElse(null);
            if (entry == null || !entry.enabled()) {
                pendingIt.remove();
                changed();
                queueChanged = true;
                completions.finish(cap, task, CompletedTask.Outcome.SKIPPED, gameTime, "能力已禁用", ctx);
                continue;
            }
            entry.refreshCooldown(gameTime);
            if (entry.state() == CapabilityEntry.State.COOLDOWN) {
                continue;
            }
            // 已进入 task_q 的任务严格按 FIFO 等待同通道完全空闲，绝不在同 tick 内相互抢占
            Task conflict = findChannelConflict(cap.channel(), set.registry());
            if (conflict != null) {
                continue;
            }

            pendingIt.remove();
            changed();
            queueChanged = true;
            startTaskNow(cap, task, set, ctx);
        }
        if (queueChanged) {
            refreshNextLinks();
        }
    }

    /** 中止指定能力 ID 的所有运行中与排队中任务。 */
    public int stopByCapability(int capabilityId, CapabilitySet set, AvatarRuntimeContext ctx) {
        return stopByCapability(capabilityId, set, ctx, "指定动作被中止");
    }

    public int stopByCapability(int capabilityId, CapabilitySet set, AvatarRuntimeContext ctx, String reason) {
        int stopped = 0;
        Capability cap = set.registry().findById(capabilityId).orElse(null);
        Iterator<Task> runningIt = curTaskQ.iterator();
        while (runningIt.hasNext()) {
            Task task = runningIt.next();
            if (task.capabilityId() == capabilityId) {
                if (cap != null) {
                    safeCancel(cap, task, ctx);
                    finishEntry(set, cap, ctx.gameTime(), false, null);
                }
                task.setState(Task.State.IDLE);
                runningIt.remove();
                changed();
                completions.finish(cap, task, CompletedTask.Outcome.CANCELLED, ctx.gameTime(), reason, ctx);
                stopped++;
            }
        }
        Iterator<Task> pendingIt = taskQ.iterator();
        boolean queueChanged = false;
        while (pendingIt.hasNext()) {
            Task pending = pendingIt.next();
            if (pending.capabilityId() == capabilityId) {
                pendingIt.remove();
                changed();
                queueChanged = true;
                completions.finish(cap, pending, CompletedTask.Outcome.CANCELLED, ctx.gameTime(), reason, ctx);
                stopped++;
            }
        }
        if (queueChanged) {
            refreshNextLinks();
        }
        return stopped;
    }

    /** 中止所有运行中与排队中的任务。 */
    public int stopAll(CapabilitySet set, AvatarRuntimeContext ctx) {
        return stopAll(set, ctx, "全部任务被中止");
    }

    public int stopAll(CapabilitySet set, AvatarRuntimeContext ctx, String reason) {
        int stopped = curTaskQ.size() + taskQ.size();
        long now = ctx.gameTime();
        List<Task> runningSnapshot = new ArrayList<>(curTaskQ);
        List<Task> pendingSnapshot = new ArrayList<>(taskQ);
        if (stopped > 0) changed();
        curTaskQ.clear();
        taskQ.clear();
        for (Task task : runningSnapshot) {
            Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
            if (cap != null) {
                safeCancel(cap, task, ctx);
                finishEntry(set, cap, now, false, null);
            }
            task.setState(Task.State.IDLE);
            completions.finish(cap, task, CompletedTask.Outcome.CANCELLED, now, reason, ctx);
        }
        for (Task task : pendingSnapshot) {
            Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
            completions.finish(cap, task, CompletedTask.Outcome.CANCELLED, now, reason, ctx);
        }
        return stopped;
    }

    private CapabilityResult startTaskNow(Capability capability, Task task, CapabilitySet set, AvatarRuntimeContext ctx) {
        long now = ctx.gameTime();
        CapabilityResult result;
        try {
            result = java.util.Objects.requireNonNull(capability.handler().start(ctx, task, task.args()));
        } catch (RuntimeException e) {
            LOGGER.warn("假人 {} 能力 {} 启动异常", set.ownerPlayerId(), capability.name(), e);
            result = CapabilityResult.failed("执行异常: " + e.getMessage());
        }
        if (capability.controlsLook() && result.isOk()) lastLookTick = now;
        if (result.status() == CapabilityResult.Status.ACCEPTED) {
            if (task.state() == Task.State.IDLE) task.setState(Task.State.RUNNING);
            curTaskQ.add(task);
            changed();
            set.entry(capability.id()).ifPresent(entry -> {
                entry.setState(CapabilityEntry.State.RUNNING);
                entry.setActiveTaskUuid(task.uuid());
                entry.setLastError("");
            });
        } else {
            complete(capability, task, result, now, set, ctx);
        }
        return new CapabilityResult(result.status(), task.uuid(), result.message(), result.data());
    }

    private void complete(Capability cap, Task task, CapabilityResult result, long tick,
                          CapabilitySet set, AvatarRuntimeContext ctx) {
        boolean failed = result.status() == CapabilityResult.Status.FAILED;
        if (task.state() == Task.State.RUNNING || result.isOk() || failed) {
            finishEntry(set, cap, tick, failed, result.message());
        }
        task.setState(Task.State.IDLE);
        completions.finish(cap, task, result, tick, ctx);
    }

    private void cancelIdleTasks(CapabilitySet set, AvatarRuntimeContext ctx) {
        List<Task> idleTasks = new ArrayList<>();
        for (Task running : curTaskQ) {
            Optional<Capability> cap = set.registry().findById(running.capabilityId());
            if (cap.isPresent() && cap.get().channel() == CapabilityChannel.IDLE) {
                idleTasks.add(running);
            }
        }
        for (Task idle : idleTasks) {
            cancelRunningTask(idle, set, ctx, "被高优先级任务打断");
        }
    }

    private Task findChannelConflict(CapabilityChannel channel, CapabilityRegistry registry) {
        if (channel == CapabilityChannel.NONE) {
            return null;
        }
        for (Task running : curTaskQ) {
            Optional<Capability> cap = registry.findById(running.capabilityId());
            if ((channel == CapabilityChannel.HAND || channel == CapabilityChannel.HEAD) && running.terrainStep()) return running;
            if (cap.isPresent() && cap.get().channel() == channel) {
                return running;
            }
        }
        return null;
    }

    private boolean hasQueuedChannelTask(CapabilityChannel channel, CapabilityRegistry registry) {
        if (channel == CapabilityChannel.NONE) {
            return false;
        }
        for (Task pending : taskQ) {
            Optional<Capability> cap = registry.findById(pending.capabilityId());
            if (cap.isPresent() && cap.get().channel() == channel) {
                return true;
            }
        }
        return false;
    }

    private void cancelRunningTask(Task task, CapabilitySet set, AvatarRuntimeContext ctx, String reason) {
        curTaskQ.remove(task);
        changed();
        Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
        if (cap != null) {
            safeCancel(cap, task, ctx);
            finishEntry(set, cap, ctx.gameTime(), false, null);
        }
        task.setState(Task.State.IDLE);
        completions.finish(cap, task, CompletedTask.Outcome.PREEMPTED, ctx.gameTime(), reason, ctx);
        LOGGER.debug("假人 {} 任务 {} 已取消：{}", set.ownerPlayerId(), task.uuid(), reason);
    }

    private void safeCancel(Capability cap, Task task, AvatarRuntimeContext ctx) {
        try {
            cap.handler().onCancel(ctx, task);
        } catch (RuntimeException e) {
            LOGGER.warn("假人 {} 能力 {} onCancel 异常：{}", ctx.playerId(), cap.name(), e.toString());
        }
    }

    private void finishEntry(CapabilitySet set, Capability cap, long now, boolean error, String errorMsg) {
        set.entry(cap.id()).ifPresent(entry -> {
            entry.setActiveTaskUuid(null);
            if (!entry.enabled()) {
                entry.setState(CapabilityEntry.State.DISABLED);
                return;
            }
            if (error) {
                entry.setState(CapabilityEntry.State.ERROR);
                entry.setLastError(errorMsg == null ? "未知异常" : errorMsg);
                return;
            }
            entry.setLastError("");
            if (cap.cooldownTicks() > 0) {
                entry.setState(CapabilityEntry.State.COOLDOWN);
                entry.setCooldownUntilTick(now + cap.cooldownTicks());
            } else {
                entry.setState(CapabilityEntry.State.IDLE);
                entry.setCooldownUntilTick(0L);
            }
        });
    }

    private void refreshNextLinks() {
        for (int i = 0; i < taskQ.size(); i++) {
            UUID next = (i + 1 < taskQ.size()) ? taskQ.get(i + 1).uuid() : null;
            taskQ.get(i).setNextTaskUuid(next);
        }
    }
}
