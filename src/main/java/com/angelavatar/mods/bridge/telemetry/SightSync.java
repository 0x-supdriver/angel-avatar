package com.angelavatar.mods.bridge.telemetry;

import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.bridge.SendResult;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.vision.BlockSight;
import java.util.Map;

/** 每代连接独立调度。事件读取本地样本，只有显式 sight 动作可以提前上报。 */
public final class SightSync {
    private long nextSample = Long.MIN_VALUE;
    private long nextReport = Long.MIN_VALUE;
    private long sampled = Long.MIN_VALUE;
    private long reported = Long.MIN_VALUE;
    private String text;
    private boolean published;

    enum Step { CACHED, SAMPLE, REPORT, SAMPLE_AND_REPORT }

    Step step(long tick, boolean action) {
        boolean report = tick != reported && (action || tick >= nextReport);
        boolean sample = tick != sampled && (report || tick >= nextSample);
        if (sample) {
            sampled = tick;
            if (tick >= nextSample || tick >= nextReport) nextSample = tick + 10;
        }
        if (report) {
            reported = tick;
            if (tick >= nextReport) nextReport = tick + 20;
        }
        if (sample) return report ? Step.SAMPLE_AND_REPORT : Step.SAMPLE;
        return report ? Step.REPORT : Step.CACHED;
    }

    void invalidate() {
        text = null;
        nextSample = sampled = reported = Long.MIN_VALUE;
    }

    public String refresh(AngelFakePlayer fake, long tick, boolean action) {
        var config = AvatarConfig.telemetry.sight;
        if (!config.enabled()) {
            if (published && send(fake, "change", "")) published = false;
            invalidate();
            nextReport = Long.MIN_VALUE;
            return null;
        }
        Step step = step(tick, action);
        if (step == Step.SAMPLE || step == Step.SAMPLE_AND_REPORT) {
            text = null;
            try {
                var sample = BlockSight.scan(fake, config);
                text = sample.summary();
                if (!sample.ores().isEmpty() && fake.isAlive()) BridgeManager.reportOres(fake, sample.ores());
            } catch (RuntimeException e) {
                // 模组方块的形状回调失败时，聊天和其它状态仍须正常发送。
                com.angelavatar.mods.AngelAvatarMod.LOGGER.warn("假人 {} 视野采样失败", fake.getPlayerId(), e);
            }
        }
        if (text != null && (step == Step.REPORT || step == Step.SAMPLE_AND_REPORT)) {
            if (send(fake, action ? "change" : "periodic", text)) published = true;
            else reported = Long.MIN_VALUE;
        }
        return action && reported != tick ? null : text;
    }

    private static boolean send(AngelFakePlayer fake, String reason, String text) {
        return BridgeManager.sendStateReport(fake.getPlayerId(), "sight", reason,
                Map.of("summary", text)) == SendResult.ACCEPTED;
    }
}
