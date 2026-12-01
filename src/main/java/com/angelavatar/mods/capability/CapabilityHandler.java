package com.angelavatar.mods.capability;

import java.util.Map;

/**
 * 能力执行回调接口。
 *
 * <p>各能力子模块可将其实现设为模块私有，统一在初始化阶段注册进 {@link CapabilityRegistry}。
 */
@FunctionalInterface
public interface CapabilityHandler {

    /**
     * 启动一次能力执行。
     *
     * <ul>
     *   <li>瞬时动作直接返回 {@link CapabilityResult.Status#SUCCESS}（不会进入 {@code cur_task_q}）。</li>
     *   <li>持续性动作返回 {@link CapabilityResult.Status#ACCEPTED}，随后由 {@link RuntimeContext} 每 tick 调用 {@link #tick}。</li>
     * </ul>
     */
    CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args);

    /**
     * 持续性任务每 tick 推进一次。
     *
     * @return {@code true} 表示任务已完成并应从 {@code cur_task_q} 移除；{@code false} 表示继续运行。
     */
    default boolean tick(AvatarRuntimeContext ctx, Task task) {
        return true;
    }

    /** 任务被外部 {@code stop}、同通道抢占或到达 {@code end_time} 强制终止时触发的清理钩子。 */
    default void onCancel(AvatarRuntimeContext ctx, Task task) {
    }
}
