package com.angelavatar.mods.capability;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 完成态任务精简记录（存入 {@link RuntimeContext} 的完成态队列，用于集中上报给 LLM）。
 *
 * <p>仅保留能力名、终态与完成 tick；仅在失败/被抢占时附带简短 {@code reason}，以控制上下文 token。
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
        TIMEOUT,
        SKIPPED,
        /** 被同通道新指令顶掉（P25：只做可观测性，不改变抢占策略）。 */
        PREEMPTED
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
