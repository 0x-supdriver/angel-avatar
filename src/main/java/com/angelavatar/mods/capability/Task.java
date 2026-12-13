package com.angelavatar.mods.capability;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 运行时动作任务。
 *
 * <p>时间字段统一使用服务端 {@code gameTime}（tick）；{@code startTime == 0} 表示不校验过期，
 * {@code endTime == 0} 表示不限时。
 */
public final class Task {

    public enum State {
        RUNNING,
        IDLE,
        SUSPEND
    }

    private final UUID uuid;
    private final int capabilityId;
    private final Map<String, Object> args;
    private State state;
    private final long startTime;
    private final long endTime;
    private final boolean preempt;
    private UUID nextTaskUuid;
    private String failureReason;
    private UUID targetUuid;

    public UUID targetUuid() { return targetUuid; }

    /** 复用原语已经解析的目标，遥测不再按名称查找。 */
    public void bindTarget(UUID id, RuntimeContext runtime) {
        if (!java.util.Objects.equals(targetUuid, id)) {
            targetUuid = id;
            runtime.changed();
        }
    }

    /** 供持续性能力回调保存运行期步进状态（如路径缓存、计时等），不对外暴露。 */
    private final Map<String, Object> transientState = new HashMap<>();

    public Task(int capabilityId, Map<String, Object> args, long startTime, long endTime) {
        this(UUID.randomUUID(), capabilityId, args, startTime, endTime, true);
    }

    public Task(int capabilityId, Map<String, Object> args, long startTime, long endTime, boolean preempt) {
        this(UUID.randomUUID(), capabilityId, args, startTime, endTime, preempt);
    }

    public Task(UUID uuid, int capabilityId, Map<String, Object> args, long startTime, long endTime) {
        this(uuid, capabilityId, args, startTime, endTime, true);
    }

    public Task(UUID uuid, int capabilityId, Map<String, Object> args, long startTime, long endTime, boolean preempt) {
        this.uuid = uuid;
        this.capabilityId = capabilityId;
        this.args = args == null ? Map.of() : Collections.unmodifiableMap(new HashMap<>(args));
        this.state = State.IDLE;
        this.startTime = startTime;
        this.endTime = endTime;
        this.preempt = preempt;
    }

    public UUID uuid() {
        return uuid;
    }

    public int capabilityId() {
        return capabilityId;
    }

    public Map<String, Object> args() {
        return args;
    }

    public State state() {
        return state;
    }

    public void setState(State state) {
        this.state = state;
    }

    public long startTime() {
        return startTime;
    }

    public long endTime() {
        return endTime;
    }

    /** 是否允许抢占同通道正在运行的任务；{@code false} 时进入等待队列顺序执行。 */
    public boolean preempt() {
        return preempt;
    }

    public UUID nextTaskUuid() {
        return nextTaskUuid;
    }

    public void setNextTaskUuid(UUID nextTaskUuid) {
        this.nextTaskUuid = nextTaskUuid;
    }

    /** 标记任务在 tick 执行期间因业务条件（如卡死、目标丢失、超时）失败终止。 */
    public void markFailed(String reason) {
        this.failureReason = (reason == null || reason.isBlank()) ? "执行失败" : reason;
    }

    /** 清除失败标记（用于组合任务复用同一 Task 进行下一阶段执行）。 */
    public void clearFailure() {
        this.failureReason = null;
    }

    public String failureReason() {
        return failureReason;
    }

    public boolean isFailed() {
        return failureReason != null && !failureReason.isBlank();
    }

    public Map<String, Object> transientState() {
        return transientState;
    }

    @SuppressWarnings("unchecked")
    public <T> T getState(String key, Class<T> type) {
        Object value = transientState.get(key);
        return type.isInstance(value) ? (T) value : null;
    }

    public void putState(String key, Object value) {
        transientState.put(key, value);
    }
}
