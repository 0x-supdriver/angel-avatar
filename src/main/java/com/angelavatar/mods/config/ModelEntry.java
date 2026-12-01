package com.angelavatar.mods.config;

/**
 * 一个假人实例的配置项，对应模型列表中的一条记录。
 *
 * @param displayName 游戏内显示名
 * @param playerId    Minecraft ID，用于派生假人 UUID
 * @param ysmModelName Fox 模型库中的模型名
 * @param skinId      自定义 2D 皮肤 ID（Minecraft ID）
 * @param astrbotUrl   AstrBot 插件服务地址
 * @param astrbotId    AstrBot 实例 ID
 * @param astrbotToken 实例级鉴权 Token（可选，未填时回退至 common.yml 全局默认）
 */
public record ModelEntry(String displayName, String playerId, String ysmModelName,
                         String skinId, String astrbotUrl, String astrbotId, String astrbotToken) {

    public ModelEntry(String displayName, String playerId, String ysmModelName,
                      String skinId, String astrbotUrl, String astrbotId) {
        this(displayName, playerId, ysmModelName, skinId, astrbotUrl, astrbotId, "");
    }

    public ModelEntry {
        astrbotToken = astrbotToken == null ? "" : astrbotToken.trim();
    }

    /** astrbotUrl 与 astrbotId 的组合唯一标识一个 AstrBot。 */
    public String botKey() {
        return (astrbotUrl == null ? "" : astrbotUrl) + '|' + (astrbotId == null ? "" : astrbotId);
    }
}
