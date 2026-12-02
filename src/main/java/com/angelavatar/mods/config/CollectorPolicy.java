package com.angelavatar.mods.config;

/**
 * 单个数据采集项的策略配置。
 *
 * <p>{@code periodic}、{@code onChange}、{@code queryable} 三个开关互不互斥，可自由组合。
 */
public record CollectorPolicy(
        boolean periodic,
        boolean onChange,
        boolean queryable,
        double intervalSeconds,
        double debounceSeconds
) {
    /** 将秒（支持小数）对齐换算为服务端 tick（1 秒 = 20 ticks，最小 1 tick）。 */
    public int intervalTicks() {
        return Math.max(1, (int) Math.round(intervalSeconds * 20.0D));
    }

    /** 将防抖秒数对齐换算为服务端 tick（最小 0 tick）。 */
    public int debounceTicks() {
        return Math.max(0, (int) Math.round(debounceSeconds * 20.0D));
    }
}
