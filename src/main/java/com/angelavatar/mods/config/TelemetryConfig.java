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

    /** 每秒一次的周期固定，按需刷新与周期共享同 tick 的样本。 */
    public record Sight(boolean enabled, double focusRange, double fanRange, int columns, int maxKinds) {
        public static final Sight DEFAULT = new Sight(true, 12, 9, 5, 4);

        public Sight {
            focusRange = Double.isFinite(focusRange) ? Math.clamp(focusRange, 1, 24) : 12;
            fanRange = Double.isFinite(fanRange) ? Math.clamp(fanRange, 1, 24) : 9;
            columns = Math.clamp(columns, 5, 7);
            maxKinds = Math.clamp(maxKinds, 1, 4);
        }
    }

    public final Sight sight;
    private volatile boolean debug;
    private final Map<String, CollectorPolicy> collectors;

    public TelemetryConfig(boolean debug, Map<String, CollectorPolicy> collectors) {
        this(debug, collectors, Sight.DEFAULT);
    }

    private TelemetryConfig(boolean debug, Map<String, CollectorPolicy> collectors, Sight sight) {
        this.sight = sight == null ? Sight.DEFAULT : sight;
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
                new CollectorPolicy(false, false, 5.0D, 0.5D)
        );
    }

    /** 用于网络同步的扁平 JSON 传输对象。 */
    public record SnapshotDto(boolean debug, Map<String, CollectorPolicy> collectors, Sight sight) {
        public TelemetryConfig toConfig() {
            Map<String, CollectorPolicy> merged = new LinkedHashMap<>(DEFAULTS.collectors);
            if (collectors != null) {
                collectors.forEach((key, policy) -> merged.replace(key, policy));
            }
            return new TelemetryConfig(debug, merged, sight);
        }
    }

    public SnapshotDto toSnapshotDto() {
        return new SnapshotDto(debug, new LinkedHashMap<>(collectors), sight);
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
        sb.append("\n# 第一人称方块感知，每 20 tick 同步，sight 动作及聊天、受伤、死亡可提前刷新\n");
        sb.append("sight:\n  enabled: ").append(sight.enabled());
        sb.append("\n  focus_range: ").append(sight.focusRange());
        sb.append("\n  fan_range: ").append(sight.fanRange());
        sb.append("\n  columns: ").append(sight.columns()).append(" # 5..7，每列三条射线");
        sb.append("\n  max_kinds: ").append(sight.maxKinds()).append(" # 1..4\n");
        sb.append("\ncollectors:\n");
        for (Map.Entry<String, CollectorPolicy> e : collectors.entrySet()) {
            CollectorPolicy p = e.getValue();
            sb.append("  ").append(e.getKey()).append(":\n");
            sb.append("    periodic: ").append(p.periodic()).append('\n');
            sb.append("    on_change: ").append(p.onChange()).append('\n');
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
        Sight sight = Sight.DEFAULT;
        if (root.get("sight") instanceof Map<?, ?> s) {
            sight = new Sight(asBoolean(s.get("enabled"), sight.enabled()),
                    asDouble(s.get("focus_range"), sight.focusRange()),
                    asDouble(s.get("fan_range"), sight.fanRange()),
                    (int) asDouble(s.get("columns"), sight.columns()),
                    (int) asDouble(s.get("max_kinds"), sight.maxKinds()));
        }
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
                        asDouble(pm.get("interval_seconds"), base.intervalSeconds()),
                        asDouble(pm.get("debounce_seconds"), base.debounceSeconds())
                ));
            }
        }
        return new TelemetryConfig(debug, merged, sight);
    }

    private static TelemetryConfig createDefaults() {
        Map<String, CollectorPolicy> map = new LinkedHashMap<>();
        map.put("pose", new CollectorPolicy(true, true, 20.0D, 0.0D));
        map.put("vitals", new CollectorPolicy(false, true, 1.0D, 0.0D));
        map.put("runtime", new CollectorPolicy(false, true, 0.05D, 0.0D));
        map.put("hands", new CollectorPolicy(false, true, 2.0D, 0.0D));
        map.put("hotbar", new CollectorPolicy(false, true, 5.0D, 0.0D));
        map.put("inventory", new CollectorPolicy(false, true, 10.0D, 0.0D));
        map.put("world_env", new CollectorPolicy(true, true, 1.0D, 0.0D));
        map.put("entities", new CollectorPolicy(true, false, 0.15D, 0.0D));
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
