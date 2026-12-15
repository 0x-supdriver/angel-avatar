package com.angelavatar.mods.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import com.angelavatar.mods.bridge.event.EventRegistry;
import com.angelavatar.mods.bridge.event.EventRegistry.Group;
import com.mojang.logging.LogUtils;

/** 独立的 events.yml。整份校验成功才替换，热重载错误保留上一份有效策略。 */
public record EventConfig(int normalPerSecond, Map<EventRegistry, Rule> rules) {
    public record Rule(boolean enabled, int cooldownTicks, int dedupTicks) {}
    public static final EventConfig DEFAULTS = parse(Map.of());

    public EventConfig {
        rules = Map.copyOf(rules);
    }

    public record LoadResult(EventConfig config, String error) {
        public boolean ok() { return error == null; }
    }

    public static EventConfig load(Path file, EventConfig previous) {
        return loadWithResult(file, previous).config();
    }

    public static LoadResult loadWithResult(Path file, EventConfig previous) {
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, defaultYaml());
                return new LoadResult(DEFAULTS, null);
            }
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            try (var input = Files.newInputStream(file)) {
                Object root = new Yaml(new SafeConstructor(options)).load(input);
                if (!(root instanceof Map<?, ?> map)) throw new IllegalArgumentException("需要 YAML 映射");
                return new LoadResult(parse(map), null);
            }
        } catch (IOException | RuntimeException ex) {
            LogUtils.getLogger().warn("事件配置 {} 无效，保留原策略：{}", file, ex.getMessage());
            String reason = ex.getMessage() != null && !ex.getMessage().isBlank() ? ex.getMessage() : ex.getClass().getSimpleName();
            return new LoadResult(previous, reason);
        }
    }

    public static EventConfig parse(Map<?, ?> root) {
        checkKeys(root, Set.of("normal_per_second", "events"));
        int limit = number(root, "normal_per_second", 4, 1, 256);
        Map<?, ?> entries = Map.of();
        if (root.containsKey("events")) {
            if (!(root.get("events") instanceof Map<?, ?> map)) throw new IllegalArgumentException("events");
            entries = map;
        }
        var rules = new EnumMap<EventRegistry, Rule>(EventRegistry.class);
        for (var type : EventRegistry.values()) {
            rules.put(type, new Rule(true, type.cooldownTicks, type.dedupTicks));
        }
        for (var entry : entries.entrySet()) {
            var type = EventRegistry.find(String.valueOf(entry.getKey()));
            if (type == null || type.group == Group.ACK || !(entry.getValue() instanceof Map<?, ?> fields))
                throw new IllegalArgumentException("未知或不可配置的事件 " + entry.getKey());
            boolean limited = type.group == Group.NORMAL || type.group == Group.DAMAGE;
            checkKeys(fields, limited ? Set.of("enabled", "cooldown_ticks", "dedup_ticks") : Set.of("enabled"));
            if (fields.containsKey("enabled") && !(fields.get("enabled") instanceof Boolean))
                throw new IllegalArgumentException(type.key + ".enabled");
            rules.put(type, new Rule(!Boolean.FALSE.equals(fields.get("enabled")),
                    number(fields, "cooldown_ticks", type.cooldownTicks, 0, 72000),
                    number(fields, "dedup_ticks", type.dedupTicks, 0, 72000)));
        }
        return new EventConfig(limit, rules);
    }

    private static void checkKeys(Map<?, ?> map, Set<String> keys) {
        for (var key : map.keySet()) {
            if (!(key instanceof String s) || !keys.contains(s)) throw new IllegalArgumentException("未知配置 " + key);
        }
    }

    private static int number(Map<?, ?> map, String key, int fallback, int min, int max) {
        if (!map.containsKey(key)) return fallback;
        if (map.get(key) instanceof Integer n && n >= min && n <= max) return n;
        throw new IllegalArgumentException(key + " 应为 " + min + " 到 " + max + " 的整数");
    }

    public static String defaultYaml() {
        var out = new StringBuilder("""
                # 每个假人在滑动 20 ticks 内的普通事件额度。聊天、假人自身死亡、受伤和任务结果独立。
                normal_per_second: 4
                # cooldown_ticks 按事件类型，dedup_ticks 按同一来源去重，0 关闭。task_finished 由 ACK 管理。
                events:
                """);
        for (var type : EventRegistry.values()) {
            if (type.group == Group.ACK) continue;
            out.append("  ").append(type.key).append(": {enabled: true");
            if (type.group == Group.NORMAL || type.group == Group.DAMAGE) {
                out.append(", cooldown_ticks: ").append(type.cooldownTicks)
                        .append(", dedup_ticks: ").append(type.dedupTicks);
            }
            out.append("}\n");
        }
        return out.toString();
    }
}
