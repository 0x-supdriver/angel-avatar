package com.angelavatar.mods.capability;

import java.util.Map;

/**
 * 能力执行回调接口。
 *
 * <p>各能力子模块可将其实现设为模块私有，统一在初始化阶段注册进 {@link CapabilityRegistry}。
 */
@FunctionalInterface
public interface CapabilityHandler {

    /** 导出能力清单时补充当前服的配置限制。 */
    default String describe(String description) { return description; }

    /** 非 HEAD 原语如需控制视角，实现此接口即可让观察自动转向让路。原有通道互斥规则不变。 */
    @FunctionalInterface
    interface ControlsLook extends CapabilityHandler {}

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
     * @return {@code true} 表示任务已完成，可通过 {@link Task#finishWith} 返回完整结果并应从 {@code cur_task_q} 移除；{@code false} 表示继续运行。
     */
    default boolean tick(AvatarRuntimeContext ctx, Task task) {
        return true;
    }

    /** 任务因外部 {@code stop}、同通道抢占等原因被强制终止时触发的清理钩子。 */
    default void onCancel(AvatarRuntimeContext ctx, Task task) {
    }

    /**
     * 判断任务进入终态时是否需要通过统一任务结束事件接口（{@code task_finished}）主动通知外部代理。
     *
     * <p>默认返回 {@code false}（普通结束只缓存，失败由运行时请求唤醒）。
     * 仅需要主动唤醒假人重新决策的原语才应重写此方法，并可按 {@link CompletedTask#outcome()} 精细过滤。
     */
    default boolean shouldNotifyOnFinish(Task task, CompletedTask completedTask) {
        return false;
    }

    /**
     * 当 {@link #shouldNotifyOnFinish(Task, CompletedTask)} 返回 {@code true} 时，
     * 附加该原语特有的事件上下文字段（例如目标名、人类可读摘要 {@code text} 等）。
     * 核心字段（{@code action}、{@code task_id}、{@code status}、{@code tick}、{@code reason}）由运行时统一填充。
     */
    default Map<String, Object> buildFinishEventData(AvatarRuntimeContext ctx, Task task, CompletedTask completedTask) {
        return Map.of();
    }
}
