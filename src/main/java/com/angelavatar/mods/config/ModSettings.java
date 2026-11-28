package com.angelavatar.mods.config;

/**
 * 模组配置项。0.1 只让 healthLimit 生效，其余字段解析保留、留待后续版本。
 */
public record ModSettings(int healthLimit, boolean enablePvp, boolean invulnerable, int idleDuraMinu) {

    public static final ModSettings DEFAULTS = new ModSettings(20, true, false, 10);
}
