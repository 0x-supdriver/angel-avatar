package com.angelavatar.mods.config;

/**
 * 模组全局配置项。
 */
public record ModSettings(int healthLimit, boolean enablePvp, boolean invulnerable,
                          int idleDuraMinu, String astrbotToken, boolean keepInventoryOnDeath) {

    public static final ModSettings DEFAULTS = new ModSettings(20, true, false, 10, "", false);

    public ModSettings(int healthLimit, boolean enablePvp, boolean invulnerable, int idleDuraMinu) {
        this(healthLimit, enablePvp, invulnerable, idleDuraMinu, "", false);
    }

    public ModSettings(int healthLimit, boolean enablePvp, boolean invulnerable, int idleDuraMinu, String astrbotToken) {
        this(healthLimit, enablePvp, invulnerable, idleDuraMinu, astrbotToken, false);
    }

    public ModSettings {
        astrbotToken = astrbotToken == null ? "" : astrbotToken.trim();
    }
}
