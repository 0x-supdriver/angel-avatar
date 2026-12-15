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
        double kiteDistanceBias,
        boolean idleFidgetEnabled,
        double idleFidgetIntervalMinSeconds,
        double idleFidgetIntervalMaxSeconds,
        double idleFidgetChance,
        double idleFidgetDurationMinSeconds,
        double idleFidgetDurationMaxSeconds,
        String playerInventoryAccess,
        boolean exemptFromSleepRatio,
        boolean idleFidgetBag,
        boolean idleLookAround,
        boolean idlePeekContainer,
        boolean craftAutoDeps,
        boolean avatarChatEnabled,
        int avatarChatFenceLimit,
        int avatarChatFenceDecaySeconds,
        int avatarChatLeaderResetDecaySeconds,
        double killAuraSpinSpeed,
        int killAuraClickIntervalTicks,
        double killAuraDamageScale
) {
    private static final Logger LOGGER = AngelAvatarMod.LOGGER;

    public static final String INV_READ_WRITE = "read_write";
    public static final String INV_READ_ONLY = "read_only";
    public static final String INV_OP_ONLY = "op_only";

    public static final BehaviorConfig DEFAULTS = new BehaviorConfig(
            true, 0.35D, true, 5.0D,
            true, 2500, 0,
            0.0D,
            true, 8.0D, 18.0D, 0.65D, 0.5D, 2.0D,
            INV_READ_WRITE, true,
            true, true, true,
            false,
            true, 10, 15, 120,
            75.0D, 1, 0.5D
    );

    public long reflexCooldownTicks() {
        return Math.max(20L, Math.round(reflexCooldownSeconds * 20.0D));
    }

    public int idleFidgetIntervalMinTicks() {
        return (int) Math.max(20L, Math.round(idleFidgetIntervalMinSeconds * 20.0D));
    }

    public int idleFidgetIntervalMaxTicks() {
        return Math.max(idleFidgetIntervalMinTicks(), (int) Math.round(idleFidgetIntervalMaxSeconds * 20.0D));
    }

    public int idleFidgetDurationMinTicks() {
        return (int) Math.max(4L, Math.round(idleFidgetDurationMinSeconds * 20.0D));
    }

    public int idleFidgetDurationMaxTicks() {
        return Math.max(idleFidgetDurationMinTicks(), (int) Math.round(idleFidgetDurationMaxSeconds * 20.0D));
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
        double killAuraSpin = DEFAULTS.killAuraSpinSpeed;
        int killAuraClickInterval = DEFAULTS.killAuraClickIntervalTicks;
        double killAuraDmgScale = DEFAULTS.killAuraDamageScale;
        if (root.get("combat") instanceof Map<?, ?> cbRaw) {
            Map<String, Object> cb = (Map<String, Object>) cbRaw;
            kiteBias = clamp(asDouble(cb.get("kite_distance_bias"), kiteBias), -1.0D, 1.5D);
            killAuraSpin = clamp(asDouble(cb.get("kill_aura_spin_speed"), killAuraSpin), 15.0D, 165.0D);
            killAuraClickInterval = Math.max(1, Math.min(10, asInt(cb.get("kill_aura_click_interval_ticks"), killAuraClickInterval)));
            killAuraDmgScale = clamp(asDouble(cb.get("kill_aura_damage_scale"), killAuraDmgScale), 0.1D, 1.0D);
        }

        boolean fidgetEnabled = DEFAULTS.idleFidgetEnabled;
        double fidgetIntMin = DEFAULTS.idleFidgetIntervalMinSeconds;
        double fidgetIntMax = DEFAULTS.idleFidgetIntervalMaxSeconds;
        double fidgetChance = DEFAULTS.idleFidgetChance;
        double fidgetDurMin = DEFAULTS.idleFidgetDurationMinSeconds;
        double fidgetDurMax = DEFAULTS.idleFidgetDurationMaxSeconds;
        boolean fidgetBag = DEFAULTS.idleFidgetBag;
        boolean lookAround = DEFAULTS.idleLookAround;
        boolean peekContainer = DEFAULTS.idlePeekContainer;
        if (root.get("idle_fidget") instanceof Map<?, ?> ifRaw) {
            Map<String, Object> idf = (Map<String, Object>) ifRaw;
            fidgetEnabled = asBoolean(idf.get("enabled"), fidgetEnabled);
            fidgetIntMin = Math.max(1.0D, asDouble(idf.get("interval_min_seconds"), fidgetIntMin));
            fidgetIntMax = Math.max(fidgetIntMin, asDouble(idf.get("interval_max_seconds"), fidgetIntMax));
            fidgetChance = clamp(asDouble(idf.get("chance"), fidgetChance), 0.0D, 1.0D);
            fidgetDurMin = clamp(asDouble(idf.get("duration_min_seconds"), fidgetDurMin), 0.2D, 10.0D);
            fidgetDurMax = Math.max(fidgetDurMin, clamp(asDouble(idf.get("duration_max_seconds"), fidgetDurMax), 0.2D, 10.0D));
            fidgetBag = asBoolean(idf.get("allow_fidget_bag"), fidgetBag);
            lookAround = asBoolean(idf.get("allow_look_around"), lookAround);
            peekContainer = asBoolean(idf.get("allow_peek_container"), peekContainer);
        }

        String invAccess = DEFAULTS.playerInventoryAccess;
        boolean sleepExempt = DEFAULTS.exemptFromSleepRatio;
        boolean craftAutoDeps = DEFAULTS.craftAutoDeps;
        boolean avatarChatEnabled = DEFAULTS.avatarChatEnabled;
        int avatarChatFenceLimit = DEFAULTS.avatarChatFenceLimit;
        int avatarChatFenceDecaySeconds = DEFAULTS.avatarChatFenceDecaySeconds;
        int avatarChatLeaderResetDecaySeconds = DEFAULTS.avatarChatLeaderResetDecaySeconds;
        if (root.get("interaction") instanceof Map<?, ?> itRaw) {
            Map<String, Object> it = (Map<String, Object>) itRaw;
            invAccess = normalizeInventoryAccess(it.get("player_inventory_access"), invAccess);
            sleepExempt = asBoolean(it.get("exempt_from_sleep_ratio"), sleepExempt);
            craftAutoDeps = asBoolean(it.get("craft_auto_deps"), craftAutoDeps);
            avatarChatEnabled = asBoolean(it.get("avatar_chat_enabled"), avatarChatEnabled);
            avatarChatFenceLimit = Math.max(2, Math.min(30, asInt(it.get("avatar_chat_fence_limit"), avatarChatFenceLimit)));
            avatarChatFenceDecaySeconds = Math.max(1, Math.min(300, asInt(it.get("avatar_chat_fence_decay_seconds"), avatarChatFenceDecaySeconds)));
            avatarChatLeaderResetDecaySeconds = Math.max(5, Math.min(1800, asInt(it.get("avatar_chat_leader_reset_decay_seconds"), avatarChatLeaderResetDecaySeconds)));
        }

        return new BehaviorConfig(
                reflexEnabled, lowHpRatio, allowModify, reflexCd,
                edgeSneak, maxExpansions, dropBonus, kiteBias,
                fidgetEnabled, fidgetIntMin, fidgetIntMax, fidgetChance, fidgetDurMin, fidgetDurMax,
                invAccess, sleepExempt,
                fidgetBag, lookAround, peekContainer,
                craftAutoDeps,
                avatarChatEnabled, avatarChatFenceLimit,
                avatarChatFenceDecaySeconds, avatarChatLeaderResetDecaySeconds,
                killAuraSpin, killAuraClickInterval, killAuraDmgScale
        );
    }

    public static String normalizeInventoryAccess(Object obj, String def) {
        if (obj == null) {
            return def;
        }
        String s = String.valueOf(obj).trim().toLowerCase();
        if (INV_READ_WRITE.equals(s) || INV_READ_ONLY.equals(s) || INV_OP_ONLY.equals(s)) {
            return s;
        }
        return def;
    }

    public void save(Path file) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, toYamlText(), StandardCharsets.UTF_8);
            LOGGER.info("已保存行为策略配置：{}", file);
        } catch (IOException e) {
            LOGGER.warn("保存行为策略配置 {} 失败：{}", file, e.toString());
        }
    }

    public String toYamlText() {
        return String.format(java.util.Locale.ROOT, """
                # AngelAvatar 本地自主 AI 行为策略配置（支持游戏内 OP2 界面实时热更新）

                survival_reflex:
                  enabled: %s
                  low_health_ratio: %.2f
                  allow_world_modify: %s
                  cooldown_seconds: %.1f

                pathfinding:
                  edge_auto_sneak: %s
                  max_expansions: %d
                  max_drop_bonus: %d

                combat:
                  kite_distance_bias: %.2f
                  # 杀戮光环默认旋转速度（度/tick，15..165）
                  kill_aura_spin_speed: %.1f
                  # 杀戮光环默认攻击/挥手间隔（tick，1..10；1=每tick连点）
                  kill_aura_click_interval_ticks: %d
                  # 杀戮光环每刀伤害倍率（0.1..1.0，用于压低每刀伤害）
                  kill_aura_damage_scale: %.2f

                interaction:
                  # 普通玩家右键假人背包的权限：read_write(可读可写) | read_only(仅查看) | op_only(仅OP2)
                  player_inventory_access: %s
                  # 假人是否豁免多人睡觉人数比例统计（true=不卡全服跳夜，仍可躺床演出）
                  exempt_from_sleep_ratio: %s
                  # 合成原语默认是否自动递归合成缺失前置材料（false=默认关闭，AI 仍可单次显式传参开启）
                  craft_auto_deps: %s
                  # 是否启用假人互听（coop 定向协作与 chatroom 限时公屏）
                  avatar_chat_enabled: %s
                  # 无人类玩家插话时，单个假人连续协作私聊触发围栏通知队长的消息条数上限（2..30）
                  avatar_chat_fence_limit: %d
                  # 互聊围栏计数平滑恢复间隔（秒，1..300）：每经过该时间自动回落 1 次计数
                  avatar_chat_fence_decay_seconds: %d
                  # 队长放行额度平滑恢复间隔（秒，5..1800）：每经过该时间自动恢复 1 次放行额度
                  avatar_chat_leader_reset_decay_seconds: %d

                idle_fidget:
                  enabled: %s
                  interval_min_seconds: %.1f
                  interval_max_seconds: %.1f
                  chance: %.2f
                  duration_min_seconds: %.1f
                  duration_max_seconds: %.1f
                  allow_fidget_bag: %s
                  allow_look_around: %s
                  allow_peek_container: %s
                """,
                survivalReflexEnabled, lowHealthRatio, allowWorldModify, reflexCooldownSeconds,
                edgeAutoSneak, pathfindingMaxExpansions, maxDropBonus,
                kiteDistanceBias, killAuraSpinSpeed, killAuraClickIntervalTicks, killAuraDamageScale,
                playerInventoryAccess, exemptFromSleepRatio, craftAutoDeps, avatarChatEnabled, avatarChatFenceLimit,
                avatarChatFenceDecaySeconds, avatarChatLeaderResetDecaySeconds,
                idleFidgetEnabled, idleFidgetIntervalMinSeconds, idleFidgetIntervalMaxSeconds,
                idleFidgetChance, idleFidgetDurationMinSeconds, idleFidgetDurationMaxSeconds,
                idleFidgetBag, idleLookAround, idlePeekContainer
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
        return DEFAULTS.toYamlText();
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
