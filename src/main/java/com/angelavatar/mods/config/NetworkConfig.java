package com.angelavatar.mods.config;

import java.io.IOException;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.LoaderOptions;
import com.mojang.logging.LogUtils;

/** 全局监听参数。首次创建文件时生成一次凭据，读取失败绝不回退到开放监听。 */
public record NetworkConfig(boolean enabled, String host, int port, String serverToken,
                            int heartbeat, int timeout, int retry, int maxRetry) {
    public NetworkConfig {
        if (!ModelEntry.LOCAL.equals(host) && !ModelEntry.ALL_INTERFACES.equals(host)
                || port < 1 || port > 65535 || heartbeat < 1 || timeout <= heartbeat
                || retry < 1 || maxRetry < retry || timeout > 86400 || maxRetry > 86400
                || serverToken == null || serverToken.length() > 256
                || (enabled && serverToken.isBlank()) || !serverToken.matches("[!-~]*")) {
            throw new IllegalArgumentException("网络设置无效，请检查监听地址、端口、Token、超时和重连间隔");
        }
    }

    public static NetworkConfig disabled() {
        return new NetworkConfig(false, ModelEntry.LOCAL, 6200, "", 10, 30, 2, 60);
    }

    public static String generateToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record LoadResult(NetworkConfig config, String error) {
        public boolean ok() { return error == null; }
    }

    public static NetworkConfig load(Path path) {
        return loadWithResult(path).config();
    }

    public static LoadResult loadWithResult(Path path) {
        try {
            if (Files.notExists(path)) {
                var first = new NetworkConfig(true, ModelEntry.LOCAL, 6200, generateToken(), 10, 30, 2, 60);
                first.save(path);
                return new LoadResult(first, null);
            }
            Map<String, Object> root = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(path));
            var l = (Map<?, ?>) root.get("listener");
            var h = (Map<?, ?>) root.getOrDefault("heartbeat", Map.of());
            var r = (Map<?, ?>) root.getOrDefault("reconnect", Map.of());
            return new LoadResult(new NetworkConfig(Boolean.TRUE.equals(l.get("enabled")), (String) l.get("host"),
                    number(l, "port", 6200), (String) l.get("server_token"),
                    number(h, "interval_seconds", 10), number(h, "timeout_seconds", 30),
                    number(r, "initial_delay_seconds", 2), number(r, "max_delay_seconds", 60)), null);
        } catch (IOException | RuntimeException ex) {
            LogUtils.getLogger().error("无法加载 {}，已关闭监听，请检查文件与配置参数", path);
            String reason = ex.getMessage() != null && !ex.getMessage().isBlank() ? ex.getMessage() : ex.getClass().getSimpleName();
            return new LoadResult(disabled(), reason);
        }
    }

    private static int number(Map<?, ?> map, String key, int fallback) {
        return map.containsKey(key) ? Integer.parseInt(String.valueOf(map.get(key))) : fallback;
    }

    public void save(Path path) throws IOException {
        Files.createDirectories(path.getParent());
        var temp = Files.createTempFile(path.getParent(), "network-", ".tmp");
        try {
            Files.writeString(temp, """
                    listener:
                      enabled: %s
                      host: '%s'
                      port: %d
                      server_token: '%s'
                    heartbeat:
                      interval_seconds: %d
                      timeout_seconds: %d
                    reconnect:
                      initial_delay_seconds: %d
                      max_delay_seconds: %d
                    """.formatted(enabled, host, port, serverToken.replace("'", "''"), heartbeat, timeout, retry, maxRetry));
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override public String toString() { return host + ":" + port; }
}
