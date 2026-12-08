package com.angelavatar.mods.capability;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;

/**
 * 假人运行时任务调度上下文。
 *
 * <p>维护等待队列 {@code task_q} 与并行运行队列 {@code cur_task_q}，在 MC 服务端主线程每 tick 推进。
 */
public final class RuntimeContext {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int MAX_DONE_QUEUE_SIZE = 32;

    private final LinkedList<Task> taskQ = new LinkedList<>();
    private final List<Task> curTaskQ = new ArrayList<>();
    private final Deque<CompletedTask> doneTaskQ = new ArrayDeque<>();

    public List<Task> taskQueue() {
        return Collections.unmodifiableList(taskQ);
    }

    public List<Task> currentTasks() {
        return Collections.unmodifiableList(curTaskQ);
    }

    /** 只读查看当前缓存的完成态任务队列（按完成顺序排列，最多保留最近 32 条）。 */
    public List<CompletedTask> completedTasks() {
        return List.copyOf(doneTaskQ);
    }

    /** 取出并清空完成态任务队列（供上报给 LLM 时消费，避免重复上报）。 */
    public List<CompletedTask> drainCompletedTasks() {
        if (doneTaskQ.isEmpty()) {
            return List.of();
        }
        List<CompletedTask> drained = new ArrayList<>(doneTaskQ);
        doneTaskQ.clear();
        return drained;
    }

    private void recordDone(String actionName, CompletedTask.Outcome outcome, long tick, String reason) {
        if (doneTaskQ.size() >= MAX_DONE_QUEUE_SIZE) {
            doneTaskQ.pollFirst();
        }
        String compactReason = outcome == CompletedTask.Outcome.FAILED ? reason : "";
        doneTaskQ.addLast(new CompletedTask(actionName, outcome, tick, compactReason));
    }

    private static String resolveActionName(int capabilityId, CapabilityRegistry registry) {
        return registry.findById(capabilityId)
                .map(Capability::name)
                .orElse(CapabilityId.formatHex(capabilityId));
    }

    /** 将任务加入等待队列并刷新 {@code next_task_uuid} 链。 */
    public void enqueue(Task task) {
        task.setState(Task.State.IDLE);
        taskQ.addLast(task);
        refreshNextLinks();
    }

    /**
     * 立即尝试启动任务；若同通道冲突且不可打断，则入队等待。
     */
    public CapabilityResult submit(Capability capability, Task task, CapabilitySet set, AvatarRuntimeContext ctx) {
        long now = ctx.gameTime();
        if (task.startTime() > 0 && now > task.startTime()) {
            return CapabilityResult.rejected("任务已超过 start_time，跳过执行。");
        }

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
            boolean conflictProtected = conflictCap != null && !conflictCap.interruptible();
            if (!task.preempt() || conflictProtected) {
                enqueue(task);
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
            enqueue(task);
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
                continue;
            }
            // 超时强制终止
            if (task.endTime() > 0 && gameTime >= task.endTime()) {
                safeCancel(cap, task, ctx);
                task.setState(Task.State.IDLE);
                runningIt.remove();
                finishEntry(set, cap, gameTime, false, null);
                if (cap.channel() != CapabilityChannel.IDLE) {
                    recordDone(cap.name(), CompletedTask.Outcome.TIMEOUT, gameTime, "");
                }
                continue;
            }
            // 正常 tick 推进
            try {
                boolean done = cap.handler().tick(ctx, task);
                if (done) {
                    task.setState(Task.State.IDLE);
                    runningIt.remove();
                    if (task.isFailed()) {
                        String reason = task.failureReason();
                        finishEntry(set, cap, gameTime, true, reason);
                        if (cap.channel() != CapabilityChannel.IDLE) {
                            recordDone(cap.name(), CompletedTask.Outcome.FAILED, gameTime, reason);
                            LOGGER.debug("假人 {} 任务 {} ({}) 失败结束：{}",
                                    set.ownerPlayerId(), task.uuid(), cap.name(), reason);
                        }
                    } else {
                        finishEntry(set, cap, gameTime, false, null);
                        if (cap.channel() != CapabilityChannel.IDLE) {
                            recordDone(cap.name(), CompletedTask.Outcome.COMPLETED, gameTime, "");
                            LOGGER.debug("假人 {} 任务 {} ({}) 完成",
                                    set.ownerPlayerId(), task.uuid(), cap.name());
                        }
                    }
                }
            } catch (RuntimeException e) {
                LOGGER.warn("假人 {} 能力 {} tick 执行异常：{}", set.ownerPlayerId(), cap.name(), e.toString());
                safeCancel(cap, task, ctx);
                task.setState(Task.State.IDLE);
                runningIt.remove();
                finishEntry(set, cap, gameTime, true, e.getMessage());
                recordDone(cap.name(), CompletedTask.Outcome.FAILED, gameTime, e.getMessage());
            }
        }

        // 2. 从 task_q 调度可并行或已释放通道的任务
        boolean queueChanged = false;
        Iterator<Task> pendingIt = taskQ.iterator();
        while (pendingIt.hasNext()) {
            Task task = pendingIt.next();
            // 过期跳过
            if (task.startTime() > 0 && gameTime > task.startTime()) {
                pendingIt.remove();
                queueChanged = true;
                recordDone(resolveActionName(task.capabilityId(), set.registry()),
                        CompletedTask.Outcome.SKIPPED, gameTime, "");
                continue;
            }
            Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
            if (cap == null) {
                pendingIt.remove();
                queueChanged = true;
                continue;
            }
            CapabilityEntry entry = set.entry(cap.id()).orElse(null);
            if (entry == null || !entry.enabled()) {
                pendingIt.remove();
                queueChanged = true;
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
            queueChanged = true;
            startTaskNow(cap, task, set, ctx);
        }
        if (queueChanged) {
            refreshNextLinks();
        }
    }

    /** 中止指定能力 ID 的所有运行中与排队中任务。 */
    public int stopByCapability(int capabilityId, CapabilitySet set, AvatarRuntimeContext ctx) {
        int stopped = 0;
        String actionName = resolveActionName(capabilityId, set.registry());
        Iterator<Task> runningIt = curTaskQ.iterator();
        while (runningIt.hasNext()) {
            Task task = runningIt.next();
            if (task.capabilityId() == capabilityId) {
                Capability cap = set.registry().findById(capabilityId).orElse(null);
                if (cap != null) {
                    safeCancel(cap, task, ctx);
                    finishEntry(set, cap, ctx.gameTime(), false, null);
                }
                task.setState(Task.State.IDLE);
                runningIt.remove();
                recordDone(actionName, CompletedTask.Outcome.CANCELLED, ctx.gameTime(), "");
                stopped++;
            }
        }
        Iterator<Task> pendingIt = taskQ.iterator();
        boolean queueChanged = false;
        while (pendingIt.hasNext()) {
            if (pendingIt.next().capabilityId() == capabilityId) {
                pendingIt.remove();
                queueChanged = true;
                recordDone(actionName, CompletedTask.Outcome.CANCELLED, ctx.gameTime(), "");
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
        int stopped = curTaskQ.size() + taskQ.size();
        long now = ctx.gameTime();
        for (Task task : new ArrayList<>(curTaskQ)) {
            Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
            if (cap != null) {
                safeCancel(cap, task, ctx);
                finishEntry(set, cap, now, false, null);
            }
            task.setState(Task.State.IDLE);
            recordDone(resolveActionName(task.capabilityId(), set.registry()),
                    CompletedTask.Outcome.CANCELLED, now, "");
        }
        for (Task task : taskQ) {
            recordDone(resolveActionName(task.capabilityId(), set.registry()),
                    CompletedTask.Outcome.CANCELLED, now, "");
        }
        curTaskQ.clear();
        taskQ.clear();
        return stopped;
    }

    private CapabilityResult startTaskNow(Capability capability, Task task, CapabilitySet set, AvatarRuntimeContext ctx) {
        long now = ctx.gameTime();
        try {
            CapabilityResult result = capability.handler().start(ctx, task, task.args());
            if (result.status() == CapabilityResult.Status.ACCEPTED) {
                task.setState(Task.State.RUNNING);
                curTaskQ.add(task);
                set.entry(capability.id()).ifPresent(entry -> {
                    entry.setState(CapabilityEntry.State.RUNNING);
                    entry.setActiveTaskUuid(task.uuid());
                    entry.setLastError("");
                });
                if (capability.channel() != CapabilityChannel.IDLE) {
                    LOGGER.debug("假人 {} 任务 {} ({}) 开始运行（运行={}，排队={}）",
                            set.ownerPlayerId(), task.uuid(), capability.name(), curTaskQ.size(), taskQ.size());
                }
            } else if (result.status() == CapabilityResult.Status.SUCCESS) {
                task.setState(Task.State.IDLE);
                finishEntry(set, capability, now, false, null);
                recordDone(capability.name(), CompletedTask.Outcome.COMPLETED, now, "");
                if (capability.channel() != CapabilityChannel.IDLE) {
                    LOGGER.debug("假人 {} 任务 {} ({}) 即时完成",
                            set.ownerPlayerId(), task.uuid(), capability.name());
                }
            } else if (result.status() == CapabilityResult.Status.FAILED) {
                task.setState(Task.State.IDLE);
                finishEntry(set, capability, now, true, result.message());
                recordDone(capability.name(), CompletedTask.Outcome.FAILED, now, result.message());
                if (capability.channel() != CapabilityChannel.IDLE) {
                    LOGGER.debug("假人 {} 任务 {} ({}) 启动失败：{}",
                            set.ownerPlayerId(), task.uuid(), capability.name(), result.message());
                }
            }
            return result;
        } catch (RuntimeException e) {
            LOGGER.warn("假人 {} 能力 {} 启动异常：{}", set.ownerPlayerId(), capability.name(), e.toString());
            finishEntry(set, capability, now, true, e.getMessage());
            recordDone(capability.name(), CompletedTask.Outcome.FAILED, now, e.getMessage());
            return CapabilityResult.failed("执行异常: " + e.getMessage());
        }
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
        Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
        if (cap != null) {
            safeCancel(cap, task, ctx);
            finishEntry(set, cap, ctx.gameTime(), false, null);
        }
        task.setState(Task.State.IDLE);
        if (cap == null || cap.channel() != CapabilityChannel.IDLE) {
            recordDone(resolveActionName(task.capabilityId(), set.registry()),
                    CompletedTask.Outcome.CANCELLED, ctx.gameTime(), "");
        }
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

    /**
     * 导出面向 LLM 的精简运行时状态（仅含当前 tick、运行中/排队中/完成态任务的能力名及时序，不重复能力定义）。
     */
    public Map<String, Object> exportStateForModel(CapabilityRegistry registry, long currentTick) {
        return exportStateForModel(registry, currentTick, false);
    }

    /**
     * 导出面向 LLM 的精简运行时状态；{@code drainDone=true} 时会消费清空 {@code done_task_q}，避免重复上报。
     */
    public Map<String, Object> exportStateForModel(CapabilityRegistry registry, long currentTick, boolean drainDone) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("tick", currentTick);

        List<Map<String, Object>> running = new ArrayList<>(curTaskQ.size());
        for (Task task : curTaskQ) {
            running.add(compactTaskSummary(task, registry, false));
        }
        state.put("running", running);

        List<Map<String, Object>> queued = new ArrayList<>(taskQ.size());
        for (Task task : taskQ) {
            queued.add(compactTaskSummary(task, registry, true));
        }
        state.put("queued", queued);

        List<CompletedTask> doneList = drainDone ? drainCompletedTasks() : completedTasks();
        if (!doneList.isEmpty()) {
            List<Map<String, Object>> done = new ArrayList<>(doneList.size());
            for (CompletedTask item : doneList) {
                done.add(item.toCompactMap());
            }
            state.put("done", done);
        }
        return state;
    }

    /** 将运行时状态序列化为面向 LLM 的紧凑单行 JSON 字符串（默认不清空完成态队列）。 */
    public String formatStateForModel(CapabilityRegistry registry, long currentTick) {
        return formatStateForModel(registry, currentTick, false);
    }

    /** 将运行时状态序列化为紧凑单行 JSON；{@code drainDone=true} 时同时消费清空完成态队列。 */
    public String formatStateForModel(CapabilityRegistry registry, long currentTick, boolean drainDone) {
        return COMPACT_GSON.toJson(exportStateForModel(registry, currentTick, drainDone));
    }

    private static Map<String, Object> compactTaskSummary(Task task, CapabilityRegistry registry, boolean includeStartTime) {
        Map<String, Object> item = new LinkedHashMap<>();
        String actionName = registry.findById(task.capabilityId())
                .map(Capability::name)
                .orElse(CapabilityId.formatHex(task.capabilityId()));
        item.put("action", actionName);
        if (includeStartTime && task.startTime() > 0L) {
            item.put("start_time", task.startTime());
        }
        if (task.endTime() > 0L) {
            item.put("end_time", task.endTime());
        }
        return item;
    }

    private void refreshNextLinks() {
        for (int i = 0; i < taskQ.size(); i++) {
            UUID next = (i + 1 < taskQ.size()) ? taskQ.get(i + 1).uuid() : null;
            taskQ.get(i).setNextTaskUuid(next);
        }
    }
}
