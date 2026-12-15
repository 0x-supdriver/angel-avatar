package com.angelavatar.mods.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.yaml.snakeyaml.Yaml;

import com.angelavatar.mods.AngelAvatarMod;

/** 读取 config/angelavatar/ 下的双 YAML 配置。 */
public final class AvatarConfig {

    private static final Logger LOGGER = AngelAvatarMod.LOGGER;

    public static final List<ModelEntry> models = new ArrayList<>();
    public static final Map<String, AvatarBehaviorOverride> overrides = new java.util.concurrent.ConcurrentHashMap<>();
    public static ModSettings settings = ModSettings.DEFAULTS;
    public static EventConfig events = EventConfig.DEFAULTS;
    public static TelemetryConfig telemetry = TelemetryConfig.DEFAULTS;
    public static BehaviorConfig behavior = BehaviorConfig.DEFAULTS;
    public static LimitConfig limits = LimitConfig.DEFAULTS;
    private static volatile Path lastConfigDir;

    private AvatarConfig() {
    }

    /** 返回指定假人生效的行为配置（全局默认 + 该假人稀疏覆盖层）。 */
    public static BehaviorConfig effectiveBehavior(String playerId) {
        if (playerId == null || playerId.isBlank()) {
            return behavior;
        }
        AvatarBehaviorOverride ov = overrides.get(playerId);
        return ov != null ? ov.resolve(behavior) : behavior;
    }

    public static AvatarBehaviorOverride getOverrideOrEmpty(String playerId) {
        AvatarBehaviorOverride ov = overrides.get(playerId);
        return ov != null ? ov : new AvatarBehaviorOverride();
    }

    public static void saveCommon(ModSettings next) {
        if (next == null) {
            return;
        }
        settings = next;
        if (lastConfigDir != null) {
            Path file = lastConfigDir.resolve("angelavatar").resolve("common.yml");
            String text = "# AngelAvatar 通用基础配置（支持 OP2 游戏内实时热更新）\n"
                    + "health_limit: " + next.healthLimit() + "\n"
                    + "enable_pvp: " + next.enablePvp() + "\n"
                    + "invulnerable: " + next.invulnerable() + "\n"
                    + "keep_inventory_on_death: " + next.keepInventoryOnDeath() + "\n"
                    + "compat_teleport_enabled: " + next.compatTeleportEnabled() + "\n"
                    + "idle_dura_minu: " + next.idleDuraMinu() + "\n";
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, text, java.nio.charset.StandardCharsets.UTF_8);
                LOGGER.info("已保存通用配置至 {}", file);
            } catch (IOException e) {
                LOGGER.warn("保存 common.yml 失败：{}", e.toString());
            }
        }
    }

    public static void saveTelemetry(TelemetryConfig next) {
        if (next == null) {
            return;
        }
        telemetry = next;
        if (lastConfigDir != null) {
            next.save(lastConfigDir.resolve("angelavatar").resolve("telemetry.yml"));
        }
    }

    public static void saveBehavior(BehaviorConfig next) {
        if (next == null) {
            return;
        }
        behavior = next;
        if (lastConfigDir != null) {
            next.save(lastConfigDir.resolve("angelavatar").resolve("behavior.yml"));
        }
    }

    public static void saveOverride(String playerId, AvatarBehaviorOverride override) {
        if (playerId == null || playerId.isBlank()) {
            return;
        }
        if (override == null || override.isEmpty()) {
            overrides.remove(playerId);
        } else {
            overrides.put(playerId, override);
        }
        if (lastConfigDir != null) {
            AvatarBehaviorOverride.saveAll(lastConfigDir.resolve("angelavatar").resolve("overrides.json"), overrides);
        }
    }

    public static void saveModels(List<ModelEntry> updated) {
        models.clear();
        models.addAll(updated);
        if (lastConfigDir == null) {
            return;
        }
        Path file = lastConfigDir.resolve("angelavatar").resolve("models.yml");
        StringBuilder sb = new StringBuilder();
        sb.append("# AngelAvatar 假人模型与桥接配置（支持 OP2 在游戏内配置界面实时增删改）\n");
        if (models.isEmpty()) {
            sb.append("models: []\n");
        } else {
            sb.append("models:\n");
            for (ModelEntry m : models) {
                sb.append("  - display_name: ").append(yamlQuote(m.displayName())).append('\n');
                sb.append("    player_id: ").append(yamlQuote(m.playerId())).append('\n');
                sb.append("    ysm_model_name: ").append(yamlQuote(m.ysmModelName())).append('\n');
                sb.append("    2d_skin_id: ").append(yamlQuote(m.skinId())).append('\n');
                sb.append("    astrbot_url: ").append(yamlQuote(m.astrbotUrl())).append('\n');
                sb.append("    astrbot_id: ").append(yamlQuote(m.astrbotId())).append('\n');
                sb.append("    connection_mode: ").append(m.connectionMode().name()).append('\n');
                sb.append("    astrbot_token: ").append(yamlQuote(m.astrbotToken())).append('\n');
            }
        }
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, sb.toString(), java.nio.charset.StandardCharsets.UTF_8);
            LOGGER.info("已保存 {} 个假人配置至 {}", models.size(), file);
        } catch (IOException e) {
            LOGGER.warn("保存 models.yml 失败：{}", e.toString());
        }
    }

    public static NetworkConfig network = NetworkConfig.disabled();

    public static void saveNetwork(NetworkConfig next) throws java.io.IOException {
        next.save(lastConfigDir.resolve("angelavatar/network.yml"));
        network = next;
    }

    private static String yamlQuote(String v) {
        if (v == null || v.isEmpty()) {
            return "\"\"";
        }
        String escaped = v.replace("\\", "\\\\").replace("\"", "\\\"");
        return "\"" + escaped + "\"";
    }

    public static void load(Path configDir) {
        loadWithIssues(configDir);
    }

    @SuppressWarnings("unchecked")
    public static List<String> loadWithIssues(Path configDir) {
        List<String> issues = new ArrayList<>();
        if (!configDir.equals(lastConfigDir)) models.clear();
        Path dir = configDir.resolve("angelavatar");
        EventConfig.LoadResult eventResult = EventConfig.loadWithResult(
                dir.resolve("events.yml"),
                configDir.equals(lastConfigDir) ? events : EventConfig.DEFAULTS);
        events = eventResult.config();
        if (!eventResult.ok()) {
            issues.add("events.yml 无效（" + eventResult.error() + "），已保留原策略");
        }
        lastConfigDir = configDir;
        NetworkConfig.LoadResult networkResult = NetworkConfig.loadWithResult(dir.resolve("network.yml"));
        network = networkResult.config();
        if (!networkResult.ok()) {
            issues.add("network.yml 无效（" + networkResult.error() + "），已关闭监听");
        }
        SettingsRead settingsRead = readCommon(dir.resolve("common.yml"));
        settings = settingsRead.settings;
        telemetry = TelemetryConfig.loadOrCreate(dir.resolve("telemetry.yml"));
        behavior = BehaviorConfig.loadOrCreate(dir.resolve("behavior.yml"));
        limits = LimitConfig.loadOrCreate(dir.resolve("limits.yml"));
        overrides.clear();
        overrides.putAll(AvatarBehaviorOverride.loadAll(dir.resolve("overrides.json")));

        Path modelsFile = dir.resolve("models.yml");
        if (!Files.isRegularFile(modelsFile)) {
            models.clear();
            try {
                Files.createDirectories(dir);
                Files.writeString(modelsFile,
                        "# AngelAvatar 假人配置（默认空列表，OP2 可在游戏内通过 /angela ui 或 Mods->Config 新增假人）\nmodels: []\n",
                        java.nio.charset.StandardCharsets.UTF_8);
                LOGGER.info("已生成默认空假人配置 {}，可在游戏内通过配置界面新增假人。", modelsFile);
            } catch (IOException e) {
                LOGGER.warn("创建默认 models.yml 失败：{}", e.toString());
                issues.add("models.yml 创建失败");
            }
            return issues;
        }
        Map<String, Object> root;
        try (InputStream in = Files.newInputStream(modelsFile)) {
            Object loaded = new Yaml().load(in);
            if (!(loaded instanceof Map<?, ?> raw)) {
                LOGGER.warn("模型列表格式非法：顶层应为映射。");
                issues.add("models.yml 格式非法（顶层应为映射），已保留原有列表");
                return issues;
            }
            root = castMap(raw);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("读取模型列表失败：{}", e.toString());
            issues.add("models.yml 读取失败，已保留原有列表");
            return issues;
        }

        Object listObj = root.get("models");
        if (!(listObj instanceof List<?> list)) {
            LOGGER.warn("模型列表缺少 models 列表。");
            issues.add("models.yml 缺少 models 列表，已保留原有列表");
            return issues;
        }


        var parsedModels = new ArrayList<ModelEntry>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> rawEntry)) {
                LOGGER.warn("跳过非映射的模型条目。");
                continue;
            }
            Map<String, Object> entry = castMap(rawEntry);
            ModelEntry model = parse(entry);
            if (model == null) {
                continue;
            }
            String error = validateBinding(parsedModels, "", model);
            if (error != null) {
                LOGGER.warn("假人 {} 配置冲突，{}，保留原有列表", model.playerId(), error);
                issues.add("models.yml 假人 " + model.playerId() + " 配置冲突（" + error + "），已保留原有列表");
                return issues;
            }
            parsedModels.add(model);
        }
        models.clear();
        models.addAll(parsedModels);
        LOGGER.info("已加载 {} 个假人模型配置。", models.size());
        return issues;
    }

    /** original 为空表示新增，编辑时只豁免原记录。 */
    public static String validateBinding(List<ModelEntry> entries, String original, ModelEntry candidate) {
        if (candidate.playerId() == null || !isValidPlayerId(candidate.playerId())) return "Player ID 需为 1–16 位英文、数字或下划线";
        if (candidate.astrbotId().isBlank()) return "Bot ID 不能为空";
        for (var other : entries) {
            if (other.playerId().equals(original)) continue;
            if (other.playerId().equalsIgnoreCase(candidate.playerId())) return "Player ID 已存在";
            if (!candidate.connectionMode().inbound() && !other.connectionMode().inbound()
                    && other.botKey().equals(candidate.botKey())) return "该 Bot 地址与 ID 已绑定";
        }
        return null;
    }

    public static ModelEntry findByPlayerId(String playerId) {
        for (ModelEntry entry : models) {
            if (entry.playerId().equals(playerId)) {
                return entry;
            }
        }
        return null;
    }



    /** 解析指定假人的生效死亡不掉落策略：单实例覆盖优先，未覆写则继承全局 {@code common.yml}。 */
    public static boolean effectiveKeepInventoryOnDeath(String playerId) {
        if (playerId != null) {
            AvatarBehaviorOverride ov = overrides.get(playerId);
            if (ov != null && ov.keepInventoryOnDeath != null) {
                return ov.keepInventoryOnDeath;
            }
        }
        return settings.keepInventoryOnDeath();
    }

    /** 解析指定假人的生效 PVP 开关：单实例覆盖优先，未覆写则继承全局 {@code common.yml}。 */
    public static boolean effectiveEnablePvp(String playerId) {
        if (playerId != null) {
            AvatarBehaviorOverride ov = overrides.get(playerId);
            if (ov != null && ov.enablePvp != null) {
                return ov.enablePvp;
            }
        }
        return settings.enablePvp();
    }

    private static ModelEntry parse(Map<String, Object> entry) {
        String displayName = str(entry.get("display_name"));
        String playerId = str(entry.get("player_id"));
        String ysmModelName = str(entry.get("ysm_model_name"));
        String skinId = str(entry.get("2d_skin_id"));
        String astrbotUrl = str(entry.get("astrbot_url"));
        String astrbotId = str(entry.get("astrbot_id"));
        String astrbotToken = str(entry.get("astrbot_token"));

        if (displayName.isEmpty() || playerId.isEmpty()) {
            LOGGER.warn("跳过非法模型条目：display_name、player_id 不能为空。");
            return null;
        }
        if (!isValidPlayerId(playerId)) {
            LOGGER.warn("跳过非法模型条目：player_id 只能包含英文、数字、下划线，且长度 1-16：{}", playerId);
            return null;
        }
        if (!skinId.isEmpty() && !isValidMinecraftName(skinId)) {
            LOGGER.warn("跳过非法模型条目：2d_skin_id 不是合法 Minecraft ID：{}", skinId);
            return null;
        }
        String mode = str(entry.get("connection_mode"));
        try {
            return new ModelEntry(displayName, playerId, ysmModelName, skinId, astrbotUrl, astrbotId, astrbotToken,
                    mode.isBlank() ? null : ModelEntry.Mode.parse(mode));
        } catch (IllegalArgumentException invalid) {
            LOGGER.warn("假人 {} 的 connection_mode 无效，跳过此项", playerId);
            return null;
        }
    }

    /** player_id 用于派生 UUID 并作为名字，规则与离线用户名一致。 */
    public static boolean isValidPlayerId(String id) {
        return !id.isEmpty() && id.length() <= 16
                && id.chars().allMatch(c -> (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_');
    }

    /** Minecraft 账号名规则。 */
    static boolean isValidMinecraftName(String name) {
        return name.length() >= 3 && name.length() <= 16
                && name.chars().allMatch(c -> Character.isLetterOrDigit(c) || c == '_');
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            out.put(String.valueOf(e.getKey()), e.getValue());
        }
        return out;
    }

    private record SettingsRead(ModSettings settings) {
    }

    @SuppressWarnings("unchecked")
    private static SettingsRead readCommon(Path file) {
        if (!Files.isRegularFile(file)) {
            LOGGER.warn("缺少模组配置 {}，使用默认值。", file);
            return new SettingsRead(ModSettings.DEFAULTS);
        }
        Map<String, Object> root;
        try (InputStream in = Files.newInputStream(file)) {
            Object loaded = new Yaml().load(in);
            if (!(loaded instanceof Map<?, ?> raw)) {
                LOGGER.warn("模组配置格式非法：顶层应为映射。");
                return new SettingsRead(ModSettings.DEFAULTS);
            }
            root = castMap(raw);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("读取模组配置失败：{}", e.toString());
            return new SettingsRead(ModSettings.DEFAULTS);
        }
        int healthLimit = intValue(root.get("health_limit"), ModSettings.DEFAULTS.healthLimit());
        boolean enablePvp = boolValue(root.get("enable_pvp"), ModSettings.DEFAULTS.enablePvp());
        boolean invulnerable = boolValue(root.get("invulnerable"), ModSettings.DEFAULTS.invulnerable());
        int idleDuraMinu = Math.max(0, intValue(root.get("idle_dura_minu"), ModSettings.DEFAULTS.idleDuraMinu()));
        boolean keepInventoryOnDeath = boolValue(root.get("keep_inventory_on_death"), ModSettings.DEFAULTS.keepInventoryOnDeath());
        boolean compatTeleportEnabled = boolValue(root.get("compat_teleport_enabled"),
                ModSettings.DEFAULTS.compatTeleportEnabled());
        return new SettingsRead(new ModSettings(healthLimit, enablePvp, invulnerable, idleDuraMinu,
                keepInventoryOnDeath, compatTeleportEnabled));
    }

    private static int intValue(Object o, int fallback) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        return fallback;
    }

    private static boolean boolValue(Object o, boolean fallback) {
        if (o instanceof Boolean b) {
            return b;
        }
        return fallback;
    }
}
