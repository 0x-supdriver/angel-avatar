package com.angelavatar.mods.vision;

import net.minecraft.util.Mth;

/**
 * 每个假人只有一个观察转向目标。新观察覆盖旧方向，实际转动由主线程在原语调度后推进。
 * 观察只产生动画，不进入任务队列，也不产生任务回执。
 */
public final class VisionTurn {
    @FunctionalInterface
    public interface Step {
        /** 向目标水平角转动一步，返回是否已经对准。 */
        boolean turn(float yaw);
    }

    private final Step step;
    private float targetYaw;
    private long requestedAt;
    private long lastStep = Long.MIN_VALUE;
    private boolean pending;

    public VisionTurn(Step step) {
        this.step = step;
    }

    public void request(double bearing, long tick) {
        if (!Double.isFinite(bearing)) throw new IllegalArgumentException("观察方位角须为有限数值");
        // 罗盘正北 0°，MC 正南 yaw=0°，两者正方向一致。
        targetYaw = (float) Mth.wrapDegrees(bearing - 180.0);
        requestedAt = tick;
        pending = true;
    }

    public void cancel() {
        pending = false;
    }

    public void tick(long tick, long lastLookTick) {
        if (!pending) return;
        if (lastLookTick >= requestedAt || tick < requestedAt) {
            cancel();
            return;
        }
        if (lastStep == tick) return;
        lastStep = tick;
        if (step.turn(targetYaw)) cancel();
    }
}
