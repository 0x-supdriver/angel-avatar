package com.angelavatar.mods.capability;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** 已结束的任务。原语数据独立存放，不允许覆盖任务标识或终态。 */
public record CompletedTask(UUID taskId, Task.Source source, String action, Outcome outcome,
                            long finishedTick, UUID targetUuid, String message, Map<String, Object> result) {
    public enum Outcome {
        COMPLETED, FAILED, REJECTED, CANCELLED, PREEMPTED, SKIPPED
    }

    public static CompletedTask rejected(String action, Task.Source source, long tick, String reason) {
        return new CompletedTask(UUID.randomUUID(), source, action == null ? "" : action, Outcome.REJECTED,
                tick, null, reason, Map.of());
    }

    public String reason() {
        return outcome == Outcome.COMPLETED ? "" : message;
    }

    public Map<String, Object> toCompactMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("task_id", taskId.toString());
        if (source != null) {
            map.put("request_id", source.requestId());
            map.put("task_index", source.index());
        }
        map.put("action", action);
        map.put("status", outcome.name().toLowerCase(Locale.ROOT));
        map.put("tick", finishedTick);
        if (targetUuid != null) map.put("target_uuid", targetUuid.toString());
        if (!message.isEmpty()) map.put(outcome == Outcome.COMPLETED ? "message" : "reason", message);
        if (!result.isEmpty()) map.put("result", result);
        return map;
    }
}
