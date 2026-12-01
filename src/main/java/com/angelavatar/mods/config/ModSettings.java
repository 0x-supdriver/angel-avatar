package com.angelavatar.mods.config;

/**
 * 模组全局配置项。
 */
public record ModSettings(int healthLimit, boolean enablePvp, boolean invulnerable,
                          int idleDuraMinu, String astrbotToken) {

    public static final ModSettings DEFAULTS = new ModSettings(20, true, false, 10, "");

    public ModSettings(int healthLimit, boolean enablePvp, boolean invulnerable, int idleDuraMinu) {
        this(healthLimit, enablePvp, invulnerable, idleDuraMinu, "");
    }

    public ModSettings {
        astrbotToken = astrbotToken == null ? "" : astrbotToken.trim();
    }
}
