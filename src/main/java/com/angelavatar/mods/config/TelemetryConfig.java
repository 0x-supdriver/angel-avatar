package com.angelavatar.mods.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.yaml.snakeyaml.Yaml;

import com.angelavatar.mods.AngelAvatarMod;

/**
 * 数据采集与上报配置（{@code config/angelavatar/telemetry.yml}）。
 */
public final class TelemetryConfig {

    private static final Logger LOGGER = AngelAvatarMod.LOGGER;

    public static final TelemetryConfig DEFAULTS = createDefaults();

    private volatile boolean debug;
    private final double minReportIntervalSeconds;
    private final boolean backoffEnabled;
    private final double backoffMultiplier;
    private final double maxBackoffIntervalSeconds;
    private final Map<String, CollectorPolicy> collectors;

    public TelemetryConfig(
            boolean debug,
            double minReportIntervalSeconds,
            boolean backoffEnabled,
            double backoffMultiplier,
            double maxBackoffIntervalSeconds,
            Map<String, CollectorPolicy> collectors
    ) {
        this.debug = debug;
        this.minReportIntervalSeconds = Math.max(0.0D, minReportIntervalSeconds);
        this.backoffEnabled = backoffEnabled;
        this.backoffMultiplier = Math.max(1.0D, backoffMultiplier);
        this.maxBackoffIntervalSeconds = Math.max(1.0D, maxBackoffIntervalSeconds);
        this.collectors = Collections.unmodifiableMap(new LinkedHashMap<>(collectors));
    }

    public boolean debug() {
        return debug;
    }

    public void setDebug(boolean debug) {
        this.debug = debug;
    }

    public double minReportIntervalSeconds() {
        return minReportIntervalSeconds;
    }

    public int minReportIntervalTicks() {
        return Math.max(0, (int) Math.round(minReportIntervalSeconds * 20.0D));
    }

    public boolean backoffEnabled() {
        return backoffEnabled;
    }

    public double backoffMultiplier() {
        return backoffMultiplier;
    }

    public double maxBackoffIntervalSeconds() {
        return maxBackoffIntervalSeconds;
    }

    public int maxBackoffIntervalTicks() {
        return Math.max(20, (int) Math.round(maxBackoffIntervalSeconds * 20.0D));
    }

    public Map<String, CollectorPolicy> collectors() {
        return collectors;
    }

    public CollectorPolicy policy(String name) {
        CollectorPolicy p = collectors.get(name);
        if (p != null) {
            return p;
        }
        return DEFAULTS.collectors.getOrDefault(
                name,
                new CollectorPolicy(false, false, true, 5.0D, 0.5D)
        );
    }

    /** 用于网络同步的扁平 JSON 传输对象。 */
    public record SnapshotDto(
            boolean debug,
            double minReportIntervalSeconds,
            boolean backoffEnabled,
            double backoffMultiplier,
            double maxBackoffIntervalSeconds,
            Map<String, CollectorPolicy> collectors
    ) {
        public TelemetryConfig toConfig() {
            Map<String, CollectorPolicy> merged = new LinkedHashMap<>(DEFAULTS.collectors);
            if (collectors != null) {
                merged.putAll(collectors);
            }
            return new TelemetryConfig(
                    debug, minReportIntervalSeconds,
                    backoffEnabled, backoffMultiplier, maxBackoffIntervalSeconds,
                    merged
            );
        }
    }

    public SnapshotDto toSnapshotDto() {
        return new SnapshotDto(
                debug, minReportIntervalSeconds,
                backoffEnabled, backoffMultiplier, maxBackoffIntervalSeconds,
                new LinkedHashMap<>(collectors)
        );
    }

    public void save(Path file) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, toYamlText(), StandardCharsets.UTF_8);
            LOGGER.info("已保存数据采集配置：{}", file);
        } catch (IOException e) {
            LOGGER.warn("保存数据采集配置 {} 失败：{}", file, e.toString());
        }
    }

    public String toYamlText() {
        StringBuilder sb = new StringBuilder();
        sb.append("# AngelAvatar 数据采集与上报配置（支持 OP2 游戏内实时热更新）\n");
        sb.append("global:\n");
        sb.append("  debug: ").append(debug).append('\n');
        sb.append(String.format(java.util.Locale.ROOT, "  min_report_interval_seconds: %.2f\n", minReportIntervalSeconds));
        sb.append("  backoff:\n");
        sb.append("    enabled: ").append(backoffEnabled).append('\n');
        sb.append(String.format(java.util.Locale.ROOT, "    multiplier: %.2f\n", backoffMultiplier));
        sb.append(String.format(java.util.Locale.ROOT, "    max_interval_seconds: %.1f\n", maxBackoffIntervalSeconds));
        sb.append("\ncollectors:\n");
        for (Map.Entry<String, CollectorPolicy> e : collectors.entrySet()) {
            CollectorPolicy p = e.getValue();
            sb.append("  ").append(e.getKey()).append(":\n");
            sb.append("    periodic: ").append(p.periodic()).append('\n');
            sb.append("    on_change: ").append(p.onChange()).append('\n');
            sb.append("    queryable: ").append(p.queryable()).append('\n');
            sb.append(String.format(java.util.Locale.ROOT, "    interval_seconds: %.1f\n", p.intervalSeconds()));
            sb.append(String.format(java.util.Locale.ROOT, "    debounce_seconds: %.2f\n", p.debounceSeconds()));
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    public static TelemetryConfig loadOrCreate(Path file) {
        if (!Files.isRegularFile(file)) {
            writeDefaultYaml(file);
            return DEFAULTS;
        }
        try (InputStream in = Files.newInputStream(file)) {
            Object loaded = new Yaml().load(in);
            if (!(loaded instanceof Map<?, ?> raw)) {
                LOGGER.warn("数据采集配置 {} 格式非法，使用默认配置。", file);
                return DEFAULTS;
            }
            return fromMap((Map<String, Object>) raw);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("读取数据采集配置 {} 失败（{}），使用默认配置。", file, e.toString());
            return DEFAULTS;
        }
    }

    @SuppressWarnings("unchecked")
    public static TelemetryConfig fromMap(Map<String, Object> root) {
        boolean debug = DEFAULTS.debug;
        double minInterval = DEFAULTS.minReportIntervalSeconds;
        boolean backoffEnabled = DEFAULTS.backoffEnabled;
        double backoffMultiplier = DEFAULTS.backoffMultiplier;
        double maxBackoff = DEFAULTS.maxBackoffIntervalSeconds;

        Object globalObj = root.get("global");
        if (globalObj instanceof Map<?, ?> globalRaw) {
            Map<String, Object> global = (Map<String, Object>) globalRaw;
            debug = asBoolean(global.get("debug"), debug);
            minInterval = asDouble(global.get("min_report_interval_seconds"), minInterval);
            Object backoffObj = global.get("backoff");
            if (backoffObj instanceof Map<?, ?> backoffRaw) {
                Map<String, Object> backoff = (Map<String, Object>) backoffRaw;
                backoffEnabled = asBoolean(backoff.get("enabled"), backoffEnabled);
                backoffMultiplier = asDouble(backoff.get("multiplier"), backoffMultiplier);
                maxBackoff = asDouble(backoff.get("max_interval_seconds"), maxBackoff);
            }
        }

        Map<String, CollectorPolicy> merged = new LinkedHashMap<>(DEFAULTS.collectors);
        Object collectorsObj = root.get("collectors");
        if (collectorsObj instanceof Map<?, ?> collectorsRaw) {
            for (Map.Entry<?, ?> entry : collectorsRaw.entrySet()) {
                if (entry.getKey() == null || !(entry.getValue() instanceof Map<?, ?> rawPolicy)) {
                    continue;
                }
                String key = entry.getKey().toString();
                CollectorPolicy base = merged.getOrDefault(
                        key,
                        new CollectorPolicy(false, false, true, 5.0D, 0.5D)
                );
                Map<String, Object> pm = (Map<String, Object>) rawPolicy;
                merged.put(key, new CollectorPolicy(
                        asBoolean(pm.get("periodic"), base.periodic()),
                        asBoolean(pm.get("on_change"), base.onChange()),
                        asBoolean(pm.get("queryable"), base.queryable()),
                        asDouble(pm.get("interval_seconds"), base.intervalSeconds()),
                        asDouble(pm.get("debounce_seconds"), base.debounceSeconds())
                ));
            }
        }
        return new TelemetryConfig(debug, minInterval, backoffEnabled, backoffMultiplier, maxBackoff, merged);
    }

    private static TelemetryConfig createDefaults() {
        Map<String, CollectorPolicy> map = new LinkedHashMap<>();
        map.put("pose", new CollectorPolicy(true, false, true, 1.0D, 0.0D));
        map.put("vitals", new CollectorPolicy(true, false, true, 1.0D, 0.0D));
        map.put("runtime", new CollectorPolicy(true, false, true, 1.0D, 0.0D));
        map.put("hands", new CollectorPolicy(true, true, true, 2.0D, 0.3D));
        map.put("hotbar", new CollectorPolicy(false, true, true, 5.0D, 0.5D));
        map.put("inventory", new CollectorPolicy(false, false, true, 10.0D, 0.5D));
        map.put("world_env", new CollectorPolicy(true, false, true, 15.0D, 0.0D));
        map.put("surroundings", new CollectorPolicy(false, false, true, 5.0D, 0.5D));
        map.put("sight_player", new CollectorPolicy(false, true, false, 1.0D, 0.5D));
        return new TelemetryConfig(false, 0.2D, true, 2.0D, 30.0D, map);
    }

    private static void writeDefaultYaml(Path file) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, defaultYamlText(), StandardCharsets.UTF_8);
            LOGGER.info("已生成默认数据采集配置：{}", file);
        } catch (IOException e) {
            LOGGER.warn("写入默认数据采集配置 {} 失败：{}", file, e.toString());
        }
    }

    public static String defaultYamlText() {
        return """
                # AngelAvatar 数据采集与上报配置
                # 模组会自动将秒数（支持小数）对齐换算为服务端 tick（1秒 = 20 ticks）

                global:
                  debug: false
                  min_report_interval_seconds: 0.2
                  backoff:
                    enabled: true
                    multiplier: 2.0
                    max_interval_seconds: 30.0

                collectors:
                  pose:
                    periodic: true
                    on_change: false
                    queryable: true
                    interval_seconds: 1.0
                    debounce_seconds: 0.0
                  vitals:
                    periodic: true
                    on_change: false
                    queryable: true
                    interval_seconds: 1.0
                    debounce_seconds: 0.0
                  runtime:
                    periodic: true
                    on_change: false
                    queryable: true
                    interval_seconds: 1.0
                    debounce_seconds: 0.0
                  hands:
                    periodic: true
                    on_change: true
                    queryable: true
                    interval_seconds: 2.0
                    debounce_seconds: 0.3
                  hotbar:
                    periodic: false
                    on_change: true
                    queryable: true
                    interval_seconds: 5.0
                    debounce_seconds: 0.5
                  inventory:
                    periodic: false
                    on_change: false
                    queryable: true
                    interval_seconds: 10.0
                    debounce_seconds: 0.5
                  world_env:
                    periodic: true
                    on_change: false
                    queryable: true
                    interval_seconds: 15.0
                    debounce_seconds: 0.0
                  surroundings:
                    periodic: false
                    on_change: false
                    queryable: true
                    interval_seconds: 5.0
                    debounce_seconds: 0.5
                  sight_player:
                    periodic: false
                    on_change: true
                    queryable: false
                    interval_seconds: 1.0
                    debounce_seconds: 0.5
                """;
    }

    private static boolean asBoolean(Object obj, boolean def) {
        if (obj instanceof Boolean b) {
            return b;
        }
        return def;
    }

    private static double asDouble(Object obj, double def) {
        if (obj instanceof Number n) {
            return n.doubleValue();
        }
        return def;
    }
}
