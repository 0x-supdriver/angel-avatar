package com.angelavatar.mods.capability;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 完成态任务精简记录（用于本地诊断与 task_finished 事件）。
 *
 * <p>仅保留能力名、终态与完成 tick；在失败或中断时附带简短 {@code reason}，以控制上下文 token。
 */
public record CompletedTask(
        String action,
        Outcome outcome,
        long finishedTick,
        String reason
) {
    public enum Outcome {
        COMPLETED,
        FAILED,
        CANCELLED,
        PREEMPTED,
        TIMEOUT,
        SKIPPED
    }

    public CompletedTask {
        action = action == null ? "" : action;
        reason = reason == null ? "" : reason;
    }

    public Map<String, Object> toCompactMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("action", action);
        map.put("status", outcome.name().toLowerCase(Locale.ROOT));
        map.put("tick", finishedTick);
        if (!reason.isEmpty()) {
            map.put("reason", reason);
        }
        return map;
    }
}
