package com.angelavatar.mods.capability;

/**
 * 能力互斥通道。
 *
 * <p>同通道任务互斥；不同通道可在 {@code cur_task_q} 中并行执行（例如 {@code move} + {@code look_at} + {@code say}）。
 */
public enum CapabilityChannel {
    LOCOMOTION,
    HEAD,
    HAND,
    SPEECH,
    ANIMATION,
    NONE
}
