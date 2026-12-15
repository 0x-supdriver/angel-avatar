package com.angelavatar.mods.bridge.event;

import java.util.HashMap;
import java.util.Map;

/**
 * 内置事件的唯一注册表。声明来源、策略组和线上名称，检测器只负责识别信号及收件人。
 * chat.* 继承聊天优先级和同一个线上事件名，保留各来源原有的 data.channel。
 */
public enum EventRegistry {
    CHAT_GLOBAL("chat.global", Source.NATIVE, Group.CHAT),
    CHAT_WHISPER("chat.whisper", Source.NATIVE, Group.CHAT),
    CHAT_TEAM("chat.team", Source.NATIVE, Group.CHAT),
    CHAT_TPA("chat.tpa", Source.INTERNAL, Group.CHAT),
    CHAT_ROOM("chat.chatroom", Source.INTERNAL, Group.CHAT),
    CHAT_COOP("chat.coop", Source.INTERNAL, Group.CHAT),
    CHAT_COOP_SYSTEM("chat.coop_system", Source.INTERNAL, Group.CHAT),
    CHAT_COOP_POLL("chat.coop_poll", Source.INTERNAL, Group.CHAT),
    CHAT_DEBUG("chat.debug", Source.INTERNAL, Group.CHAT),
    DAMAGE("damage", Source.NATIVE, Group.DAMAGE, 10, 0),
    DEATH("death", Source.NATIVE, Group.CRITICAL),
    NEARBY_PLAYER_DEATH("nearby_player_death", Source.NATIVE, Group.NORMAL),
    ORE_SPOTTED("ore_spotted", Source.DERIVED, Group.NORMAL),
    KILL_PLAYER("kill_player", Source.NATIVE, Group.NORMAL),
    JOIN("join", Source.NATIVE, Group.NORMAL, 0, 1),
    LEAVE("leave", Source.NATIVE, Group.NORMAL, 0, 1),
    GAME_MODE_CHANGE("game_mode_change", Source.NATIVE, Group.NORMAL, 0, 1),
    DIMENSION_CHANGED("dimension_changed", Source.NATIVE, Group.NORMAL),
    STRUCTURE_CHANGED("structure_changed", Source.DERIVED, Group.NORMAL),
    ENVIRONMENT_CHANGED("environment_changed", Source.DERIVED, Group.NORMAL),
    INVENTORY_CHANGED("inventory_changed", Source.DERIVED, Group.NORMAL),
    PLAYER_CROUCH_SPAM("player_crouch_spam", Source.DERIVED, Group.NORMAL, 0, 100),
    TASK_FINISHED("task_finished", Source.INTERNAL, Group.ACK);

    public enum Source { NATIVE, DERIVED, INTERNAL }
    public enum Group { CHAT, CRITICAL, DAMAGE, NORMAL, ACK }

    public final String key;
    public final Source source;
    public final Group group;
    public final int cooldownTicks;
    public final int dedupTicks;

    EventRegistry(String key, Source source, Group group) {
        this(key, source, group, 0, 0);
    }

    EventRegistry(String key, Source source, Group group, int cooldownTicks, int dedupTicks) {
        this.key = key;
        this.source = source;
        this.group = group;
        this.cooldownTicks = cooldownTicks;
        this.dedupTicks = dedupTicks;
    }

    public String wireName() { return group == Group.CHAT ? "chat" : key; }

    private static final Map<String, EventRegistry> BY_KEY = new HashMap<>();
    static {
        for (var type : values()) {
            if (BY_KEY.put(type.key, type) != null) throw new IllegalStateException(type.key);
        }
    }

    public static EventRegistry find(String key) { return BY_KEY.get(key); }

    /** 旧门面的字符串入口也必须通过注册表。 */
    public static EventRegistry resolve(String name, Map<String, Object> data) {
        if (!"chat".equals(name)) return find(name);
        if (Boolean.TRUE.equals(data.get("debug"))) return CHAT_DEBUG;
        return switch (String.valueOf(data.get("channel"))) {
            case "team" -> CHAT_TEAM;
            case "whisper" -> CHAT_WHISPER;
            case "system" -> CHAT_TPA;
            case "chatroom" -> CHAT_ROOM;
            case "avatar_coop" -> CHAT_COOP;
            case "coop_system" -> CHAT_COOP_SYSTEM;
            case "system_coop_poll" -> CHAT_COOP_POLL;
            default -> CHAT_GLOBAL;
        };
    }
}
