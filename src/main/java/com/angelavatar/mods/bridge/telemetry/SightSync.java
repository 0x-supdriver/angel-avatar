package com.angelavatar.mods.bridge.telemetry;

import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.bridge.SendResult;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.vision.BlockSight;
import java.util.Map;

/** 每代连接共用一个周期时钟。提前刷新不推迟下一次定时校准。 */
public final class SightSync {
    private long next = Long.MIN_VALUE;
    private long sampled = Long.MIN_VALUE;
    private String text;
    private boolean accepted;

    boolean due(long tick, boolean request) {
        if (tick == sampled || (!request && tick < next)) return false;
        if (tick >= next) next = tick + 20;
        sampled = tick;
        return true;
    }

    public String refresh(AngelFakePlayer fake, long tick, boolean request) {
        var config = AvatarConfig.telemetry.sight;
        if (!config.enabled()) {
            if (text != null && send(fake, "change", "")) text = null;
            next = Long.MIN_VALUE;
            return null;
        }
        if (due(tick, request)) {
            accepted = false;
            try {
                text = BlockSight.scan(fake, config);
                accepted = send(fake, request ? "change" : "periodic", text);
            } catch (RuntimeException e) {
                // 模组方块的形状回调失败时，聊天和其它状态仍须正常发送。
                com.angelavatar.mods.AngelAvatarMod.LOGGER.warn("假人 {} 视野采样失败", fake.getPlayerId(), e);
            }
        }
        return accepted ? text : null;
    }

    private static boolean send(AngelFakePlayer fake, String reason, String text) {
        return BridgeManager.sendStateReport(fake.getPlayerId(), "sight", reason,
                Map.of("summary", text)) == SendResult.ACCEPTED;
    }
}
