package com.angelavatar.mods.capability;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 单次原语执行。持续时间由具体原语管理。 */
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
    /** 下行批次及原始位置，仅用于结果关联。 */
    public record Source(String requestId, int index) {}

    private final Source source;
    private CapabilityResult terminalResult;
    private final boolean preempt;
    private UUID nextTaskUuid;
    private String failureReason;
    private UUID targetUuid;
    // 移动任务执行一个原子改地形步骤期间临时占用 HAND 和 HEAD，同通道抢占推迟到步骤结束。
    private boolean terrainStep;
    public boolean terrainStep() { return terrainStep; }
    public void setTerrainStep(boolean active) { terrainStep = active; }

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

    Task(int capabilityId, Map<String, Object> args, boolean preempt, Source source) {
        this.uuid = UUID.randomUUID();
        this.source = source;
        this.capabilityId = capabilityId;
        this.args = args == null ? Map.of() : Collections.unmodifiableMap(new HashMap<>(args));
        this.state = State.IDLE;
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

    public void setSuspended(boolean suspended, RuntimeContext runtime) {
        State next = suspended ? State.SUSPEND : State.RUNNING;
        if (state != next) {
            state = next;
            runtime.changed();
        }
    }

    public Source source() { return source; }

    /** 多阶段原语在最后一次 tick 交回完整结果。此前仍可用 markFailed 表示简单失败。 */
    public boolean finishWith(CapabilityResult result) {
        if (result.status() == CapabilityResult.Status.ACCEPTED) {
            throw new IllegalArgumentException("运行中的任务没有终态结果");
        }
        terminalResult = result;
        return true;
    }

    CapabilityResult terminalResult() {
        if (terminalResult != null) return terminalResult;
        return isFailed() ? CapabilityResult.failed(failureReason) : CapabilityResult.success("");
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
