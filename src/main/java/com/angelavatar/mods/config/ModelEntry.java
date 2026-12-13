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
 * @param astrbotToken 本实例连接插件所用的 Bot Token
 */
public record ModelEntry(String displayName, String playerId, String ysmModelName,
                         String skinId, String astrbotUrl, String astrbotId, String astrbotToken,
                         Mode connectionMode, String serverToken, String listenHost) {

    public static final String LOCAL = "127.0.0.1";
    public static final String ALL_INTERFACES = "0.0.0.0";

    public enum Mode {
        MOD_TO_BOT_WS, MOD_TO_BOT_WSS, BOT_TO_MOD;

        public boolean inbound() {
            return this == BOT_TO_MOD;
        }

        public static Mode parse(String name) {
            return switch (name.toUpperCase(java.util.Locale.ROOT)) {
                case "BOT_TO_MOD_WS", "BOT_TO_MOD_WSS" -> BOT_TO_MOD;
                default -> valueOf(name.toUpperCase(java.util.Locale.ROOT));
            };
        }

        // 在预填协议头后粘贴完整 URL 时，以最后一个连续的协议头为准。
        public static String normalizePaste(String value) {
            return value.trim().replaceFirst("(?i)^(?:wss?://)+(?=wss?://)", "");
        }

        public String editorAddress(String value) {
            String host = normalizePaste(value).replaceFirst("(?i)^wss?://", "");
            return (this == MOD_TO_BOT_WSS ? "wss://" : "ws://") + host;
        }

        public String address(String input) {
            String url = editorAddress(input);
            return url.endsWith("://") ? "" : url;
        }
    }

    public ModelEntry(String displayName, String playerId, String ysmModelName, String skinId,
                      String astrbotUrl, String astrbotId, String astrbotToken) {
        this(displayName, playerId, ysmModelName, skinId, astrbotUrl, astrbotId, astrbotToken, null, "", LOCAL);
    }

    public ModelEntry(String displayName, String playerId, String ysmModelName,
                      String skinId, String astrbotUrl, String astrbotId) {
        this(displayName, playerId, ysmModelName, skinId, astrbotUrl, astrbotId, "");
    }

    public ModelEntry {
        astrbotUrl = astrbotUrl == null ? "" : astrbotUrl.trim();
        astrbotUrl = Mode.normalizePaste(astrbotUrl);
        listenHost = ALL_INTERFACES.equals(listenHost) ? ALL_INTERFACES : LOCAL;
        if (connectionMode == null) {
            connectionMode = astrbotUrl.regionMatches(true, 0, "wss://", 0, 6)
                    ? Mode.MOD_TO_BOT_WSS : Mode.MOD_TO_BOT_WS;
        }
        if (!connectionMode.inbound()) astrbotUrl = connectionMode.address(astrbotUrl);
        else if (astrbotUrl.matches("(?i)wss?://")) astrbotUrl = "";
        serverToken = serverToken == null ? "" : serverToken.trim();
        astrbotToken = astrbotToken == null ? "" : astrbotToken.trim();
    }

    /** astrbotUrl 与 astrbotId 的组合唯一标识一个 AstrBot。 */
    public String botKey() {
        return (astrbotUrl == null ? "" : astrbotUrl) + '|' + (astrbotId == null ? "" : astrbotId);
    }
}
