package com.angelavatar.mods.capability;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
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
    /** P07：每客户端等待队列上限，满时拒绝入队并回传错误，避免无限堆积。 */
    private static final int MAX_QUEUE_SIZE = 64;

    private final LinkedList<Task> taskQ = new LinkedList<>();
    private final List<Task> curTaskQ = new ArrayList<>();
    private final Deque<CompletedTask> doneTaskQ = new ArrayDeque<>();
    private TaskFinishListener taskFinishListener;

    /** 注册任务结束事件统一监听器（仅对 {@link CapabilityHandler#shouldNotifyOnFinish} 返回 true 的任务触发）。 */
    public void setTaskFinishListener(TaskFinishListener listener) {
        this.taskFinishListener = listener;
    }

    public TaskFinishListener taskFinishListener() {
        return taskFinishListener;
    }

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

    private CompletedTask recordDone(String actionName, CompletedTask.Outcome outcome, long tick, String reason) {
        if (doneTaskQ.size() >= MAX_DONE_QUEUE_SIZE) {
            doneTaskQ.pollFirst();
        }
        String compactReason = outcome == CompletedTask.Outcome.FAILED ? reason : "";
        CompletedTask completed = new CompletedTask(actionName, outcome, tick, compactReason);
        doneTaskQ.addLast(completed);
        return completed;
    }

    /**
     * 统一收口任务终态：写入 {@code doneTaskQ}，并按 {@link CapabilityHandler#shouldNotifyOnFinish} 决定是否触发统一结束事件。
     * <p>注意：{@link CapabilityChannel#IDLE} 通道（如后台空闲小动作）有意在 {@code recordDone} 之前直接短路，
     * 既不写入 {@code doneTaskQ} 也不发结束事件，避免低优先级后台空闲动作污染给 LLM 的完成队列。</p>
     */
    private void finishAndNotify(Capability cap, Task task, CompletedTask.Outcome outcome,
                                 long tick, String reason, CapabilitySet set, AvatarRuntimeContext ctx) {
        // IDLE 通道对 LLM 透明：有意跳过 doneTaskQ 记录与事件通知（非漏写）
        if (cap != null && cap.channel() == CapabilityChannel.IDLE) {
            return;
        }
        String actionName = cap != null ? cap.name() : resolveActionName(task.capabilityId(), set.registry());
        CompletedTask completed = recordDone(actionName, outcome, tick, reason);
        TaskFinishListener listener = this.taskFinishListener;
        if (cap == null || listener == null) {
            return;
        }
        try {
            if (!cap.handler().shouldNotifyOnFinish(task, completed)) {
                return;
            }
            Map<String, Object> data = buildFinishEventPayload(cap, task, completed, ctx);
            listener.onTaskFinished(set.ownerPlayerId(), cap, task, completed, data);
        } catch (RuntimeException e) {
            LOGGER.warn("假人 {} 能力 {} 任务结束事件通知异常：{}", set.ownerPlayerId(), cap.name(), e.toString());
        }
    }

    private static Map<String, Object> buildFinishEventPayload(Capability cap, Task task,
                                                               CompletedTask completed, AvatarRuntimeContext ctx) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("action", completed.action());
        data.put("task_id", task.uuid().toString());
        data.put("status", completed.outcome().name().toLowerCase(Locale.ROOT));
        data.put("tick", completed.finishedTick());
        if (!completed.reason().isEmpty()) {
            data.put("reason", completed.reason());
        }
        if (completed.outcome() == CompletedTask.Outcome.PREEMPTED) {
            String preemptedBy = task.getState("preempted_by", String.class);
            if (preemptedBy != null && !preemptedBy.isBlank()) {
                data.put("preempted_by", preemptedBy);
            }
        }
        Map<String, Object> extra = cap.handler().buildFinishEventData(ctx, task, completed);
        if (extra != null && !extra.isEmpty()) {
            for (Map.Entry<String, Object> entry : extra.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    data.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
        }
        return data;
    }

    private static String resolveActionName(int capabilityId, CapabilityRegistry registry) {
        return registry.findById(capabilityId)
                .map(Capability::name)
                .orElse(CapabilityId.formatHex(capabilityId));
    }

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
        refreshNextLinks();
        return true;
    }

    /** 断线/重连时清空等待队列，返回被清掉的任务数（P07）。 */
    public int clearQueuedTasks() {
        int cleared = taskQ.size();
        taskQ.clear();
        refreshNextLinks();
        return cleared;
    }

    /** 当前等待队列长度（供上限断言/状态上报）。 */
    public int queuedCount() {
        return taskQ.size();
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
                if (!enqueue(task)) {
                    return CapabilityResult.rejected("任务队列已满（上限 " + MAX_QUEUE_SIZE + "），请稍后重试。");
                }
                if (capability.channel() != CapabilityChannel.IDLE) {
                    LOGGER.debug("假人 {} 任务 {} ({}) 入队等待（通道={}，运行={}，排队={}）",
                            set.ownerPlayerId(), task.uuid(), capability.name(),
                            capability.channel(), curTaskQ.size(), taskQ.size());
                }
                return CapabilityResult.accepted(task.uuid(),
                        "通道 " + capability.channel() + " 忙碌，任务已按顺序入队等待。");
            }
            cancelRunningTask(conflict, set, ctx, "被同通道新任务抢占", capability.name());
        } else if (!task.preempt() && hasQueuedChannelTask(capability.channel(), set.registry())) {
            if (!enqueue(task)) {
                return CapabilityResult.rejected("任务队列已满（上限 " + MAX_QUEUE_SIZE + "），请稍后重试。");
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
                continue;
            }
            // 超时强制终止
            if (task.endTime() > 0 && gameTime >= task.endTime()) {
                safeCancel(cap, task, ctx);
                task.setState(Task.State.IDLE);
                runningIt.remove();
                finishEntry(set, cap, gameTime, false, null);
                finishAndNotify(cap, task, CompletedTask.Outcome.TIMEOUT, gameTime, "", set, ctx);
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
                        finishAndNotify(cap, task, CompletedTask.Outcome.FAILED, gameTime, reason, set, ctx);
                        if (cap.channel() != CapabilityChannel.IDLE) {
                            LOGGER.debug("假人 {} 任务 {} ({}) 失败结束：{}",
                                    set.ownerPlayerId(), task.uuid(), cap.name(), reason);
                        }
                    } else {
                        finishEntry(set, cap, gameTime, false, null);
                        finishAndNotify(cap, task, CompletedTask.Outcome.COMPLETED, gameTime, "", set, ctx);
                        if (cap.channel() != CapabilityChannel.IDLE) {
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
                finishAndNotify(cap, task, CompletedTask.Outcome.FAILED, gameTime, e.getMessage(), set, ctx);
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
                Capability skippedCap = set.registry().findById(task.capabilityId()).orElse(null);
                finishAndNotify(skippedCap, task, CompletedTask.Outcome.SKIPPED, gameTime, "", set, ctx);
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
                finishAndNotify(cap, task, CompletedTask.Outcome.CANCELLED, ctx.gameTime(), "", set, ctx);
                stopped++;
            }
        }
        Iterator<Task> pendingIt = taskQ.iterator();
        boolean queueChanged = false;
        while (pendingIt.hasNext()) {
            Task pending = pendingIt.next();
            if (pending.capabilityId() == capabilityId) {
                pendingIt.remove();
                queueChanged = true;
                finishAndNotify(cap, pending, CompletedTask.Outcome.CANCELLED, ctx.gameTime(), "", set, ctx);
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
        List<Task> runningSnapshot = new ArrayList<>(curTaskQ);
        List<Task> pendingSnapshot = new ArrayList<>(taskQ);
        curTaskQ.clear();
        taskQ.clear();
        for (Task task : runningSnapshot) {
            Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
            if (cap != null) {
                safeCancel(cap, task, ctx);
                finishEntry(set, cap, now, false, null);
            }
            task.setState(Task.State.IDLE);
            finishAndNotify(cap, task, CompletedTask.Outcome.CANCELLED, now, "", set, ctx);
        }
        for (Task task : pendingSnapshot) {
            Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
            finishAndNotify(cap, task, CompletedTask.Outcome.CANCELLED, now, "", set, ctx);
        }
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
                finishAndNotify(capability, task, CompletedTask.Outcome.COMPLETED, now, "", set, ctx);
                if (capability.channel() != CapabilityChannel.IDLE) {
                    LOGGER.debug("假人 {} 任务 {} ({}) 即时完成",
                            set.ownerPlayerId(), task.uuid(), capability.name());
                }
            } else if (result.status() == CapabilityResult.Status.FAILED) {
                task.setState(Task.State.IDLE);
                finishEntry(set, capability, now, true, result.message());
                finishAndNotify(capability, task, CompletedTask.Outcome.FAILED, now, result.message(), set, ctx);
                if (capability.channel() != CapabilityChannel.IDLE) {
                    LOGGER.debug("假人 {} 任务 {} ({}) 启动失败：{}",
                            set.ownerPlayerId(), task.uuid(), capability.name(), result.message());
                }
            }
            return result;
        } catch (RuntimeException e) {
            LOGGER.warn("假人 {} 能力 {} 启动异常：{}", set.ownerPlayerId(), capability.name(), e.toString());
            finishEntry(set, capability, now, true, e.getMessage());
            finishAndNotify(capability, task, CompletedTask.Outcome.FAILED, now, e.getMessage(), set, ctx);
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
            cancelRunningTask(idle, set, ctx, "被高优先级任务打断", null);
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

    private void cancelRunningTask(Task task, CapabilitySet set, AvatarRuntimeContext ctx, String reason,
                                   String preemptedBy) {
        curTaskQ.remove(task);
        Capability cap = set.registry().findById(task.capabilityId()).orElse(null);
        if (cap != null) {
            safeCancel(cap, task, ctx);
            finishEntry(set, cap, ctx.gameTime(), false, null);
        }
        task.setState(Task.State.IDLE);
        if (preemptedBy != null && !preemptedBy.isBlank()) {
            // P25：谁被顶掉、被谁顶掉，必须让调用方可观测（不改变抢占策略）
            String detail = "被 " + preemptedBy + " 抢占";
            task.putState("preempted_by", preemptedBy);
            finishAndNotify(cap, task, CompletedTask.Outcome.PREEMPTED, ctx.gameTime(), detail, set, ctx);
        } else {
            finishAndNotify(cap, task, CompletedTask.Outcome.CANCELLED, ctx.gameTime(), "", set, ctx);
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
