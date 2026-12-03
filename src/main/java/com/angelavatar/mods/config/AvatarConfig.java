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
    public static ModSettings settings = ModSettings.DEFAULTS;
    public static TelemetryConfig telemetry = TelemetryConfig.DEFAULTS;
    public static BehaviorConfig behavior = BehaviorConfig.DEFAULTS;

    private AvatarConfig() {
    }

    @SuppressWarnings("unchecked")
    public static void load(Path configDir) {
        models.clear();
        Path dir = configDir.resolve("angelavatar");
        SettingsRead settingsRead = readCommon(dir.resolve("common.yml"));
        settings = settingsRead.settings;
        telemetry = TelemetryConfig.loadOrCreate(dir.resolve("telemetry.yml"));
        behavior = BehaviorConfig.loadOrCreate(dir.resolve("behavior.yml"));

        Path modelsFile = dir.resolve("models.yml");
        if (!Files.isRegularFile(modelsFile)) {
            LOGGER.warn("缺少模型列表配置 {}，未生成任何假人。", modelsFile);
            return;
        }
        Map<String, Object> root;
        try (InputStream in = Files.newInputStream(modelsFile)) {
            Object loaded = new Yaml().load(in);
            if (!(loaded instanceof Map<?, ?> raw)) {
                LOGGER.warn("模型列表格式非法：顶层应为映射。");
                return;
            }
            root = castMap(raw);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("读取模型列表失败：{}", e.toString());
            return;
        }

        Object listObj = root.get("models");
        if (!(listObj instanceof List<?> list)) {
            LOGGER.warn("模型列表缺少 models 列表。");
            return;
        }

        Map<String, Boolean> seenBots = new LinkedHashMap<>();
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
            if (!seenBots.containsKey(model.botKey())) {
                seenBots.put(model.botKey(), Boolean.TRUE);
                models.add(model);
            } else {
                LOGGER.warn("AstrBot（{}）已存在，跳过重复条目：{}", model.botKey(), model.displayName());
            }
        }
        LOGGER.info("已加载 {} 个假人模型配置。", models.size());
    }

    public static ModelEntry findByPlayerId(String playerId) {
        for (ModelEntry entry : models) {
            if (entry.playerId().equals(playerId)) {
                return entry;
            }
        }
        return null;
    }

    /** 解析指定假人的生效鉴权 Token：实例级 {@code models.yml} 优先，未填则回退 {@code common.yml} 全局默认。 */
    public static String resolveToken(ModelEntry model) {
        if (model != null && !model.astrbotToken().isEmpty()) {
            return model.astrbotToken();
        }
        return settings.astrbotToken();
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
        return new ModelEntry(displayName, playerId, ysmModelName, skinId, astrbotUrl, astrbotId, astrbotToken);
    }

    /** player_id 用于派生 UUID 并作为名字，规则与离线用户名一致。 */
    static boolean isValidPlayerId(String id) {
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
        String astrbotToken = str(root.get("astrbot_token"));
        boolean keepInventoryOnDeath = boolValue(root.get("keep_inventory_on_death"), ModSettings.DEFAULTS.keepInventoryOnDeath());
        return new SettingsRead(new ModSettings(healthLimit, enablePvp, invulnerable, idleDuraMinu, astrbotToken, keepInventoryOnDeath));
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
