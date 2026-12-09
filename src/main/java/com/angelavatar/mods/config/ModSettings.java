package com.angelavatar.mods.config;

/**
 * 模组全局配置项。
 */
public record ModSettings(int healthLimit, boolean enablePvp, boolean invulnerable,
                          int idleDuraMinu, String astrbotToken, boolean keepInventoryOnDeath,
                          boolean compatTeleportEnabled) {

    public static final ModSettings DEFAULTS = new ModSettings(20, true, false, 10, "", false, true);

    public ModSettings(int healthLimit, boolean enablePvp, boolean invulnerable, int idleDuraMinu) {
        this(healthLimit, enablePvp, invulnerable, idleDuraMinu, "", false, true);
    }

    public ModSettings(int healthLimit, boolean enablePvp, boolean invulnerable, int idleDuraMinu, String astrbotToken) {
        this(healthLimit, enablePvp, invulnerable, idleDuraMinu, astrbotToken, false, true);
    }

    public ModSettings(int healthLimit, boolean enablePvp, boolean invulnerable, int idleDuraMinu,
                       String astrbotToken, boolean keepInventoryOnDeath) {
        this(healthLimit, enablePvp, invulnerable, idleDuraMinu, astrbotToken, keepInventoryOnDeath, true);
    }

    public ModSettings {
        astrbotToken = astrbotToken == null ? "" : astrbotToken.trim();
    }
}
