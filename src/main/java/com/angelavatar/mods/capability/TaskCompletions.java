package com.angelavatar.mods.capability;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import com.mojang.logging.LogUtils;

/** 每个假人独立的完成记录及通知策略。清空诊断历史不消费网络层待确认结果。 */
final class TaskCompletions {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int LIMIT = 32;
    private final ArrayDeque<CompletedTask> history = new ArrayDeque<>();
    private final String owner;
    private TaskFinishListener listener;

    TaskCompletions(String owner) { this.owner = owner; }

    void setListener(TaskFinishListener listener) { this.listener = listener; }

    List<CompletedTask> snapshot() { return List.copyOf(history); }

    List<CompletedTask> drain() {
        var copy = snapshot();
        history.clear();
        return copy;
    }

    CapabilityResult reject(Capability cap, String action, Task.Source source, AvatarRuntimeContext ctx, String reason) {
        var rejected = CompletedTask.rejected(action, source, ctx.gameTime(), reason);
        if (cap == null || cap.channel() != CapabilityChannel.IDLE) publish(rejected, null, null, ctx);
        return new CapabilityResult(CapabilityResult.Status.REJECTED, rejected.taskId(), reason, Map.of());
    }

    void finish(Capability cap, Task task, CompletedTask.Outcome outcome, long tick, String reason, AvatarRuntimeContext ctx) {
        String action = cap == null ? CapabilityId.formatHex(task.capabilityId()) : cap.name();
        record(cap, task, action, outcome, tick, reason, Map.of(), ctx);
    }

    void finish(Capability cap, Task task, CapabilityResult result, long tick, AvatarRuntimeContext ctx) {
        var outcome = switch (result.status()) {
            case SUCCESS -> CompletedTask.Outcome.COMPLETED;
            case FAILED -> CompletedTask.Outcome.FAILED;
            case REJECTED -> CompletedTask.Outcome.REJECTED;
            case CANCELLED -> CompletedTask.Outcome.CANCELLED;
            case ACCEPTED -> throw new IllegalArgumentException("任务仍在运行");
        };
        record(cap, task, cap.name(), outcome, tick, result.message(), result.data(), ctx);
    }

    private void record(Capability cap, Task task, String action, CompletedTask.Outcome outcome,
                        long tick, String message, Map<String, Object> result, AvatarRuntimeContext ctx) {
        if (cap != null && cap.channel() == CapabilityChannel.IDLE) return;
        var completed = new CompletedTask(task.uuid(), task.source(), action == null ? "" : action, outcome,
                tick, task.targetUuid(), message == null ? "" : message, result);
        publish(completed, cap, task, ctx);
    }

    private void publish(CompletedTask completed, Capability cap, Task task, AvatarRuntimeContext ctx) {
        if (history.size() == LIMIT) history.removeFirst();
        history.addLast(completed);
        if (listener == null) return;
        var data = completed.toCompactMap();
        boolean notify = completed.outcome() == CompletedTask.Outcome.FAILED;
        try {
            if (cap != null && completed.outcome() != CompletedTask.Outcome.REJECTED && cap.handler().shouldNotifyOnFinish(task, completed)) {
                notify = true;
                var extra = cap.handler().buildFinishEventData(ctx, task, completed);
                if (extra != null) extra.forEach((key, value) -> {
                    if (key != null && value != null) data.putIfAbsent(key, value);
                });
            }
        } catch (RuntimeException e) {
            LOGGER.warn("任务 {} 结束附加信息异常，保留基本结果", completed.taskId(), e);
        }
        data.put("notify", notify);
        try {
            listener.onTaskFinished(owner, completed, Map.copyOf(data));
        } catch (RuntimeException e) {
            LOGGER.warn("任务 {} 结束事件提交异常", completed.taskId(), e);
        }
    }

}
