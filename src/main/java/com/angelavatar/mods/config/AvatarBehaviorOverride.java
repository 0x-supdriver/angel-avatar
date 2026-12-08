package com.angelavatar.mods.config;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import com.angelavatar.mods.AngelAvatarMod;

/**
 * 单假人实例的全量 19 项稀疏行为覆盖配置（Override-Only）。
 *
 * <p>所有字段均可为 {@code null}；{@code null} 代表继承全局 {@link BehaviorConfig} 默认值，
 * 持久化至 {@code config/angelavatar/overrides.json} 时仅写出非空覆盖项，避免配置文件膨胀。
 */
public final class AvatarBehaviorOverride {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type STORE_TYPE = new TypeToken<Map<String, AvatarBehaviorOverride>>() {}.getType();

    public Boolean survivalReflexEnabled;
    public Double lowHealthRatio;
    public Boolean allowWorldModify;
    public Double reflexCooldownSeconds;
    public Boolean edgeAutoSneak;
    public Integer pathfindingMaxExpansions;
    public Integer maxDropBonus;
    public Double kiteDistanceBias;
    public Boolean idleFidgetEnabled;
    public Double idleFidgetIntervalMinSeconds;
    public Double idleFidgetIntervalMaxSeconds;
    public Double idleFidgetChance;
    public Double idleFidgetDurationMinSeconds;
    public Double idleFidgetDurationMaxSeconds;
    public String playerInventoryAccess;
    public Boolean exemptFromSleepRatio;
    public Boolean idleFidgetBag;
    public Boolean idleLookAround;
    public Boolean idlePeekContainer;
    public Boolean craftAutoDeps;
    public Boolean avatarChatEnabled;
    public Boolean keepInventoryOnDeath;
    public Boolean enablePvp;
    public Double killAuraSpinSpeed;
    public Integer killAuraClickIntervalTicks;
    public Double killAuraDamageScale;

    public boolean isEmpty() {
        return survivalReflexEnabled == null
                && lowHealthRatio == null
                && allowWorldModify == null
                && reflexCooldownSeconds == null
                && edgeAutoSneak == null
                && pathfindingMaxExpansions == null
                && maxDropBonus == null
                && kiteDistanceBias == null
                && idleFidgetEnabled == null
                && idleFidgetIntervalMinSeconds == null
                && idleFidgetIntervalMaxSeconds == null
                && idleFidgetChance == null
                && idleFidgetDurationMinSeconds == null
                && idleFidgetDurationMaxSeconds == null
                && playerInventoryAccess == null
                && exemptFromSleepRatio == null
                && idleFidgetBag == null
                && idleLookAround == null
                && idlePeekContainer == null
                && craftAutoDeps == null
                && avatarChatEnabled == null
                && keepInventoryOnDeath == null
                && enablePvp == null
                && killAuraSpinSpeed == null
                && killAuraClickIntervalTicks == null
                && killAuraDamageScale == null;
    }

    /** 将本稀疏覆盖层合并到全局默认配置，生成该假人最终生效的 {@link BehaviorConfig}。 */
    public BehaviorConfig resolve(BehaviorConfig g) {
        double intMin = idleFidgetIntervalMinSeconds != null ? idleFidgetIntervalMinSeconds : g.idleFidgetIntervalMinSeconds();
        double intMax = idleFidgetIntervalMaxSeconds != null ? idleFidgetIntervalMaxSeconds : g.idleFidgetIntervalMaxSeconds();
        if (intMax < intMin) intMax = intMin;
        double durMin = idleFidgetDurationMinSeconds != null ? idleFidgetDurationMinSeconds : g.idleFidgetDurationMinSeconds();
        double durMax = idleFidgetDurationMaxSeconds != null ? idleFidgetDurationMaxSeconds : g.idleFidgetDurationMaxSeconds();
        if (durMax < durMin) durMax = durMin;
        return new BehaviorConfig(
                survivalReflexEnabled != null ? survivalReflexEnabled : g.survivalReflexEnabled(),
                lowHealthRatio != null ? lowHealthRatio : g.lowHealthRatio(),
                allowWorldModify != null ? allowWorldModify : g.allowWorldModify(),
                reflexCooldownSeconds != null ? reflexCooldownSeconds : g.reflexCooldownSeconds(),
                edgeAutoSneak != null ? edgeAutoSneak : g.edgeAutoSneak(),
                pathfindingMaxExpansions != null ? pathfindingMaxExpansions : g.pathfindingMaxExpansions(),
                maxDropBonus != null ? maxDropBonus : g.maxDropBonus(),
                kiteDistanceBias != null ? kiteDistanceBias : g.kiteDistanceBias(),
                idleFidgetEnabled != null ? idleFidgetEnabled : g.idleFidgetEnabled(),
                intMin,
                intMax,
                idleFidgetChance != null ? idleFidgetChance : g.idleFidgetChance(),
                durMin,
                durMax,
                playerInventoryAccess != null
                        ? BehaviorConfig.normalizeInventoryAccess(playerInventoryAccess, g.playerInventoryAccess())
                        : g.playerInventoryAccess(),
                exemptFromSleepRatio != null ? exemptFromSleepRatio : g.exemptFromSleepRatio(),
                idleFidgetBag != null ? idleFidgetBag : g.idleFidgetBag(),
                idleLookAround != null ? idleLookAround : g.idleLookAround(),
                idlePeekContainer != null ? idlePeekContainer : g.idlePeekContainer(),
                craftAutoDeps != null ? craftAutoDeps : g.craftAutoDeps(),
                avatarChatEnabled != null ? avatarChatEnabled : g.avatarChatEnabled(),
                g.avatarChatFenceLimit(),
                g.avatarChatFenceDecaySeconds(),
                g.avatarChatLeaderResetDecaySeconds(),
                killAuraSpinSpeed != null ? Math.max(15.0D, Math.min(165.0D, killAuraSpinSpeed)) : g.killAuraSpinSpeed(),
                killAuraClickIntervalTicks != null ? Math.max(1, Math.min(10, killAuraClickIntervalTicks)) : g.killAuraClickIntervalTicks(),
                killAuraDamageScale != null ? Math.max(0.1D, Math.min(1.0D, killAuraDamageScale)) : g.killAuraDamageScale()
        );
    }

    public static Map<String, AvatarBehaviorOverride> loadAll(Path file) {
        Map<String, AvatarBehaviorOverride> map = new ConcurrentHashMap<>();
        if (!Files.isRegularFile(file)) {
            return map;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Map<String, AvatarBehaviorOverride> loaded = GSON.fromJson(json, STORE_TYPE);
            if (loaded != null) {
                loaded.forEach((k, v) -> {
                    if (k != null && !k.isBlank() && v != null && !v.isEmpty()) {
                        map.put(k, v);
                    }
                });
            }
        } catch (IOException | RuntimeException e) {
            AngelAvatarMod.LOGGER.warn("读取单实例行为覆盖配置 {} 失败：{}", file, e.toString());
        }
        return map;
    }

    public static void saveAll(Path file, Map<String, AvatarBehaviorOverride> overrides) {
        Map<String, AvatarBehaviorOverride> clean = new LinkedHashMap<>();
        overrides.forEach((k, v) -> {
            if (k != null && !k.isBlank() && v != null && !v.isEmpty()) {
                clean.put(k, v);
            }
        });
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, GSON.toJson(clean), StandardCharsets.UTF_8);
        } catch (IOException e) {
            AngelAvatarMod.LOGGER.warn("保存单实例行为覆盖配置 {} 失败：{}", file, e.toString());
        }
    }
}
