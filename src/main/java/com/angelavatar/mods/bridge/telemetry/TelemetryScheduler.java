package com.angelavatar.mods.bridge.telemetry;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import com.angelavatar.mods.config.CollectorPolicy;
import com.angelavatar.mods.config.TelemetryConfig;

/**
 * 采集调度器：统一处理定时上报、变更上报、防抖、全局限速、无变化退避降级与去重。
 */
public final class TelemetryScheduler {

    private static final class ChannelState {
        long lastPeriodicTick = -1L;
        long lastSentTick = -1L;
        int currentIntervalTicks = -1;
        long pendingChangeSinceTick = -1L;
        Map<String, Object> lastSentData;
        Map<String, Object> lastObservedData;
    }

    private final Map<String, ChannelState> channels = new ConcurrentHashMap<>();
    private final Map<String, Long> playerLastReportTick = new ConcurrentHashMap<>();

    public void clearPlayer(String playerId) {
        String prefix = playerId + ":";
        channels.keySet().removeIf(k -> k.startsWith(prefix));
        playerLastReportTick.remove(playerId);
    }

    /**
     * 评估在当前 tick 是否应该触发上报（自动合并 periodic 与 on_change，并做去重、防抖、限速与退避）。
     *
     * @return 触发原因（{@code "periodic"} / {@code "change"}），若不应上报则返回 {@code null}
     */
    public String evaluate(
            String playerId,
            String name,
            long tick,
            CollectorPolicy policy,
            TelemetryConfig config,
            Map<String, Object> currentData
    ) {
        if (currentData == null || (!policy.periodic() && !policy.onChange())) {
            return null;
        }
        ChannelState st = channels.computeIfAbsent(playerId + ":" + name, k -> new ChannelState());
        int baseInterval = policy.intervalTicks();
        if (st.currentIntervalTicks <= 0) {
            st.currentIntervalTicks = baseInterval;
        }

        // 全局限速检查
        int minGap = config.minReportIntervalTicks();
        long lastGlobal = playerLastReportTick.getOrDefault(playerId, -10000L);
        if (minGap > 0 && (tick - lastGlobal) < minGap) {
            return null;
        }

        boolean changed = !equalsIgnoringVolatileKeys(st.lastSentData, currentData);

        // 1. 变更上报（含防抖）
        if (policy.onChange()) {
            if (changed) {
                if (!equalsIgnoringVolatileKeys(st.lastObservedData, currentData)) {
                    st.lastObservedData = new LinkedHashMap<>(currentData);
                    st.pendingChangeSinceTick = tick;
                }
                int debounce = policy.debounceTicks();
                if ((tick - st.pendingChangeSinceTick) >= debounce) {
                    markSent(playerId, st, tick, baseInterval, currentData);
                    return "change";
                }
            } else {
                st.pendingChangeSinceTick = -1L;
                st.lastObservedData = null;
            }
        }

        // 2. 定时上报（含无变化退避降级）
        if (policy.periodic()) {
            if (st.lastPeriodicTick < 0 || (tick - st.lastPeriodicTick) >= st.currentIntervalTicks) {
                if (changed) {
                    st.currentIntervalTicks = baseInterval;
                } else if (config.backoffEnabled()) {
                    int next = (int) Math.round(st.currentIntervalTicks * config.backoffMultiplier());
                    st.currentIntervalTicks = Math.min(config.maxBackoffIntervalTicks(), Math.max(baseInterval, next));
                }
                markSent(playerId, st, tick, st.currentIntervalTicks, currentData);
                return "periodic";
            }
        }

        return null;
    }

    private static final java.util.Set<String> VOLATILE_KEYS = java.util.Set.of("tick", "day_time");

    /** 比较状态快照时忽略纯时钟字段（tick / day_time），避免空闲退避与变更去重被时间戳破坏。 */
    private static boolean equalsIgnoringVolatileKeys(Map<String, Object> a, Map<String, Object> b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        for (Map.Entry<String, Object> entry : a.entrySet()) {
            if (VOLATILE_KEYS.contains(entry.getKey())) {
                continue;
            }
            if (!Objects.equals(entry.getValue(), b.get(entry.getKey()))) {
                return false;
            }
        }
        for (String key : b.keySet()) {
            if (!VOLATILE_KEYS.contains(key) && !a.containsKey(key)) {
                return false;
            }
        }
        return true;
    }

    private void markSent(
            String playerId,
            ChannelState st,
            long tick,
            int nextIntervalTicks,
            Map<String, Object> data
    ) {
        st.lastPeriodicTick = tick;
        st.lastSentTick = tick;
        st.currentIntervalTicks = nextIntervalTicks;
        st.pendingChangeSinceTick = -1L;
        st.lastObservedData = null;
        st.lastSentData = new LinkedHashMap<>(data);
        playerLastReportTick.put(playerId, tick);
    }
}
