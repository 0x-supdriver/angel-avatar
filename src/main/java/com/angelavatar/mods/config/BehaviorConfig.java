package com.angelavatar.mods.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.slf4j.Logger;
import org.yaml.snakeyaml.Yaml;

import com.angelavatar.mods.AngelAvatarMod;

/**
 * 本地自主 AI 行为策略配置（{@code config/angelavatar/behavior.yml}）。
 */
public record BehaviorConfig(
        boolean survivalReflexEnabled,
        double lowHealthRatio,
        boolean allowWorldModify,
        double reflexCooldownSeconds,
        boolean edgeAutoSneak,
        int pathfindingMaxExpansions,
        int maxDropBonus,
        double kiteDistanceBias
) {
    private static final Logger LOGGER = AngelAvatarMod.LOGGER;

    public static final BehaviorConfig DEFAULTS = new BehaviorConfig(
            true, 0.35D, true, 5.0D,
            true, 2500, 0,
            0.0D
    );

    public long reflexCooldownTicks() {
        return Math.max(20L, Math.round(reflexCooldownSeconds * 20.0D));
    }

    @SuppressWarnings("unchecked")
    public static BehaviorConfig loadOrCreate(Path file) {
        if (!Files.isRegularFile(file)) {
            writeDefaultYaml(file);
            return DEFAULTS;
        }
        try (InputStream in = Files.newInputStream(file)) {
            Object loaded = new Yaml().load(in);
            if (!(loaded instanceof Map<?, ?> raw)) {
                LOGGER.warn("行为策略配置 {} 格式非法，使用默认配置。", file);
                return DEFAULTS;
            }
            return fromMap((Map<String, Object>) raw);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("读取行为策略配置 {} 失败（{}），使用默认配置。", file, e.toString());
            return DEFAULTS;
        }
    }

    @SuppressWarnings("unchecked")
    public static BehaviorConfig fromMap(Map<String, Object> root) {
        boolean reflexEnabled = DEFAULTS.survivalReflexEnabled;
        double lowHpRatio = DEFAULTS.lowHealthRatio;
        boolean allowModify = DEFAULTS.allowWorldModify;
        double reflexCd = DEFAULTS.reflexCooldownSeconds;

        if (root.get("survival_reflex") instanceof Map<?, ?> srRaw) {
            Map<String, Object> sr = (Map<String, Object>) srRaw;
            reflexEnabled = asBoolean(sr.get("enabled"), reflexEnabled);
            lowHpRatio = clamp(asDouble(sr.get("low_health_ratio"), lowHpRatio), 0.05D, 0.90D);
            allowModify = asBoolean(sr.get("allow_world_modify"), allowModify);
            reflexCd = Math.max(1.0D, asDouble(sr.get("cooldown_seconds"), reflexCd));
        }

        boolean edgeSneak = DEFAULTS.edgeAutoSneak;
        int maxExpansions = DEFAULTS.pathfindingMaxExpansions;
        int dropBonus = DEFAULTS.maxDropBonus;
        if (root.get("pathfinding") instanceof Map<?, ?> pfRaw) {
            Map<String, Object> pf = (Map<String, Object>) pfRaw;
            edgeSneak = asBoolean(pf.get("edge_auto_sneak"), edgeSneak);
            maxExpansions = Math.max(500, Math.min(10000, asInt(pf.get("max_expansions"), maxExpansions)));
            dropBonus = Math.max(0, Math.min(3, asInt(pf.get("max_drop_bonus"), dropBonus)));
        }

        double kiteBias = DEFAULTS.kiteDistanceBias;
        if (root.get("combat") instanceof Map<?, ?> cbRaw) {
            Map<String, Object> cb = (Map<String, Object>) cbRaw;
            kiteBias = clamp(asDouble(cb.get("kite_distance_bias"), kiteBias), -1.0D, 1.5D);
        }

        return new BehaviorConfig(
                reflexEnabled, lowHpRatio, allowModify, reflexCd,
                edgeSneak, maxExpansions, dropBonus, kiteBias
        );
    }

    private static void writeDefaultYaml(Path file) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, defaultYamlText(), StandardCharsets.UTF_8);
            LOGGER.info("已生成默认行为策略配置：{}", file);
        } catch (IOException e) {
            LOGGER.warn("写入默认行为策略配置 {} 失败：{}", file, e.toString());
        }
    }

    public static String defaultYamlText() {
        return """
                # AngelAvatar 本地自主 AI 行为策略配置
                #
                # 推荐策略参考（修改下方数值即可切换风格）：
                #   1. 均衡模式（当前默认）：兼顾生存与探索，适合常规生存服。
                #   2. 保守模式（怕死/保装备）：low_health_ratio=0.45, max_drop_bonus=0, kite_distance_bias=0.5
                #   3. 激进模式（强攻/冒险）：low_health_ratio=0.20, max_drop_bonus=1, kite_distance_bias=-0.3
                #   4. 建筑服防破坏模式：allow_world_modify=false（禁止保命时挖地/垫方块/堵洞）

                survival_reflex:
                  # 是否开启低血量受击本地自主保命反射
                  enabled: true
                  # 触发保命的血量比例阈值（0.05 ~ 0.90，保守推荐 0.45，激进推荐 0.20）
                  low_health_ratio: 0.35
                  # 是否允许保命反射自动挖三填一/垫方块/堵洞（建筑服建议 false）
                  allow_world_modify: true
                  # 保命反射触发冷却时间（秒）
                  cooldown_seconds: 5.0

                pathfinding:
                  # 悬崖/深坑边缘行走且无需跳下时，是否自动潜行防滑落
                  edge_auto_sneak: true
                  # 异步 3D A* 最大节点扩展数（默认 2500；多核高配服可调至 4000~5000）
                  max_expansions: 2500
                  # 在安全跌落高度基础上允许额外多跳下的格数（保守 0，激进 1）
                  max_drop_bonus: 0

                combat:
                  # 放风筝（kite）安全拉扯距离偏移（保守 +0.5 更早后退，激进 -0.3 贴脸抢输出）
                  kite_distance_bias: 0.0
                """;
    }

    private static boolean asBoolean(Object obj, boolean def) {
        return obj instanceof Boolean b ? b : def;
    }

    private static double asDouble(Object obj, double def) {
        return obj instanceof Number n ? n.doubleValue() : def;
    }

    private static int asInt(Object obj, int def) {
        return obj instanceof Number n ? n.intValue() : def;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
