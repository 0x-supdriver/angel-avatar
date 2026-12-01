package com.angelavatar.mods.command;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 游戏内指令 {@code [args...]} 键值对解析器。
 *
 * <p>支持 {@code key=value} 形式以及双引号字符串（例如 {@code text="你好 世界"}、{@code x=10 y=64 z=-5 mode=sprint}）。
 */
public final class CommandArgsParser {

    private CommandArgsParser() {
    }

    /**
     * 解析空格分隔的 {@code key=value} 参数串。
     *
     * @throws IllegalArgumentException 语法不合法（如缺少 {@code =} 或引号未闭合）时抛出
     */
    public static Map<String, Object> parse(String raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return result;
        }

        int len = raw.length();
        int i = 0;
        while (i < len) {
            while (i < len && Character.isWhitespace(raw.charAt(i))) {
                i++;
            }
            if (i >= len) {
                break;
            }

            // 读取 key
            int keyStart = i;
            while (i < len && raw.charAt(i) != '=' && !Character.isWhitespace(raw.charAt(i))) {
                i++;
            }
            String key = raw.substring(keyStart, i).trim();
            if (key.isEmpty() || i >= len || raw.charAt(i) != '=') {
                throw new IllegalArgumentException("参数格式应为 key=value，无法解析位置 " + keyStart + " 附近内容: " + raw);
            }
            i++; // 跳过 '='

            // 读取 value（支持双引号包裹与转义）
            String value;
            if (i < len && raw.charAt(i) == '"') {
                i++; // 跳过起始 '"'
                StringBuilder sb = new StringBuilder();
                boolean closed = false;
                while (i < len) {
                    char c = raw.charAt(i++);
                    if (c == '\\' && i < len) {
                        sb.append(raw.charAt(i++));
                    } else if (c == '"') {
                        closed = true;
                        break;
                    } else {
                        sb.append(c);
                    }
                }
                if (!closed) {
                    throw new IllegalArgumentException("参数 " + key + " 的双引号未闭合。");
                }
                value = sb.toString();
            } else {
                int valStart = i;
                while (i < len && !Character.isWhitespace(raw.charAt(i))) {
                    i++;
                }
                value = raw.substring(valStart, i);
            }
            result.put(key, value);
        }
        return result;
    }
}
