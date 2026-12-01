package com.angelavatar.mods.command;

import java.util.Collections;
import java.util.Locale;
import java.util.Map;

/**
 * 解析后的统一指令请求（内存对象，供指令分发器消费）。
 */
public record AvatarCommand(
        String playerId,
        String action,
        Act act,
        Map<String, Object> args,
        Source source,
        int permissionLevel
) {
    public enum Act {
        ACT,
        STOP,
        ENABLE,
        DISABLE,
        STATUS;

        public static Act parse(String raw) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalArgumentException("act 不能为空");
            }
            try {
                return Act.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("不支持的操作 act=" + raw + "，仅允许 act|stop|enable|disable|status");
            }
        }
    }

    public enum Source {
        MINECRAFT_COMMAND,
        ASTRBOT,
        INTERNAL
    }

    public AvatarCommand {
        args = args == null ? Map.of() : Collections.unmodifiableMap(args);
    }
}
