package com.angelavatar.mods.capability;

import java.util.Map;

/**
 * 任务结束事件统一回调接口。
 *
 * <p>当运行中或即时任务进入终态（{@code COMPLETED / FAILED / TIMEOUT / PREEMPTED / CANCELLED / SKIPPED}），
 * 除 IDLE 外均记录，notify 控制唤醒。
 * 由 {@link RuntimeContext} 统一构造标准事件载荷并回调此接口。
 *
 * <p>该接口将能力运行时与外部桥接层解耦，便于单测注入及后续扩展。
 */
@FunctionalInterface
public interface TaskFinishListener {

    /**
     * 非待机任务进入终态时调用。
     *
     * @param playerId      所属假人标识
     * @param capability    对应的能力定义
     * @param task          结束的任务实例
     * @param completedTask 对应的完成记录
     * @param eventData     统一组装的标准事件数据（可直接作为 {@code task_finished} 事件的 {@code data} 字段）
     */
    void onTaskFinished(String playerId, Capability capability, Task task,
                        CompletedTask completedTask, Map<String, Object> eventData);
}
