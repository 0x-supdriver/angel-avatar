package com.angelavatar.mods.entity;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端假人实例注册表（按 {@code player_id} 索引）。
 */
public final class AvatarManager {

    private static final Map<String, AngelFakePlayer> BY_PLAYER_ID = new ConcurrentHashMap<>();

    private AvatarManager() {
    }

    public static void register(AngelFakePlayer player) {
        if (player != null && player.getPlayerId() != null && !player.getPlayerId().isEmpty()) {
            BY_PLAYER_ID.put(player.getPlayerId(), player);
        }
    }

    public static void unregister(String playerId) {
        if (playerId != null) {
            BY_PLAYER_ID.remove(playerId);
        }
    }

    public static Optional<AngelFakePlayer> findByPlayerId(String playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_PLAYER_ID.get(playerId));
    }

    public static Collection<AngelFakePlayer> all() {
        return Collections.unmodifiableCollection(BY_PLAYER_ID.values());
    }

    public static void clear() {
        BY_PLAYER_ID.clear();
    }
}
