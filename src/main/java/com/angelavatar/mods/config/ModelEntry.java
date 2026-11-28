package com.angelavatar.mods.config;

/**
 * 一个假人实例的配置项，对应模型列表中的一条记录。
 *
 * @param displayName 游戏内显示名
 * @param playerId    Minecraft ID，用于派生假人 UUID
 * @param ysmModelName Fox 模型库中的模型名
 * @param skinId      自定义 2D 皮肤 ID（Minecraft ID）
 * @param astrbotUrl  AstrBot 插件服务地址
 * @param astrbotId   AstrBot 实例 ID
 */
public record ModelEntry(String displayName, String playerId, String ysmModelName,
                         String skinId, String astrbotUrl, String astrbotId) {

    /** astrbotUrl 与 astrbotId 的组合唯一标识一个 AstrBot。 */
    public String botKey() {
        return (astrbotUrl == null ? "" : astrbotUrl) + '|' + (astrbotId == null ? "" : astrbotId);
    }
}
