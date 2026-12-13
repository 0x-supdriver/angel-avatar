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
    private final Map<String, CollectorPolicy> collectors;

    public TelemetryConfig(boolean debug, Map<String, CollectorPolicy> collectors) {
        this.debug = debug;
        this.collectors = Collections.unmodifiableMap(new LinkedHashMap<>(collectors));
    }

    public boolean debug() {
        return debug;
    }

    public void setDebug(boolean debug) {
        this.debug = debug;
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
    public record SnapshotDto(boolean debug, Map<String, CollectorPolicy> collectors) {
        public TelemetryConfig toConfig() {
            Map<String, CollectorPolicy> merged = new LinkedHashMap<>(DEFAULTS.collectors);
            if (collectors != null) {
                collectors.forEach((key, policy) -> merged.replace(key, policy));
            }
            return new TelemetryConfig(debug, merged);
        }
    }

    public SnapshotDto toSnapshotDto() {
        return new SnapshotDto(debug, new LinkedHashMap<>(collectors));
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
        sb.append("\ncollectors:\n");
        for (Map.Entry<String, CollectorPolicy> e : collectors.entrySet()) {
            CollectorPolicy p = e.getValue();
            sb.append("  ").append(e.getKey()).append(":\n");
            sb.append("    periodic: ").append(p.periodic()).append('\n');
            sb.append("    on_change: ").append(p.onChange()).append('\n');
            sb.append("    queryable: ").append(p.queryable()).append('\n');
            sb.append(String.format(java.util.Locale.ROOT, "    interval_seconds: %.2f\n", p.intervalSeconds()));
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
        if (root.get("global") instanceof Map<?, ?> global) {
            debug = asBoolean(global.get("debug"), debug);
        }

        Map<String, CollectorPolicy> merged = new LinkedHashMap<>(DEFAULTS.collectors);
        Object collectorsObj = root.get("collectors");
        if (collectorsObj instanceof Map<?, ?> collectorsRaw) {
            for (Map.Entry<?, ?> entry : collectorsRaw.entrySet()) {
                if (entry.getKey() == null || !(entry.getValue() instanceof Map<?, ?> rawPolicy)) {
                    continue;
                }
                String key = entry.getKey().toString();
                CollectorPolicy base = merged.get(key);
                if (base == null) continue;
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
        return new TelemetryConfig(debug, merged);
    }

    private static TelemetryConfig createDefaults() {
        Map<String, CollectorPolicy> map = new LinkedHashMap<>();
        map.put("pose", new CollectorPolicy(true, true, true, 20.0D, 0.0D));
        map.put("vitals", new CollectorPolicy(false, true, true, 1.0D, 0.0D));
        map.put("runtime", new CollectorPolicy(false, true, true, 0.05D, 0.0D));
        map.put("hands", new CollectorPolicy(false, true, true, 2.0D, 0.0D));
        map.put("hotbar", new CollectorPolicy(false, true, true, 5.0D, 0.0D));
        map.put("inventory", new CollectorPolicy(false, true, true, 10.0D, 0.0D));
        map.put("world_env", new CollectorPolicy(true, true, true, 1.0D, 0.0D));
        map.put("entities", new CollectorPolicy(true, false, true, 0.15D, 0.0D));
        return new TelemetryConfig(false, map);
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
        return DEFAULTS.toYamlText();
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
