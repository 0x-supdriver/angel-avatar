package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.config.LimitConfig;

import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** 服务端主线程持有。所有入口使用同一单调时钟，过期判定不依赖本 tick 的清理顺序。 */
final class ChatRooms {
    private static final class Room {
        final String owner, topic;
        final Set<String> members;
        final long expires, cooldown;
        int remaining;

        Room(String owner, String topic, Set<String> members, long expires, LimitConfig limits) {
            this.owner = owner;
            this.topic = topic;
            this.members = members;
            this.expires = expires;
            cooldown = limits.chatroomCooldownSeconds() * 1000L;
            remaining = limits.chatroomMaxMessages();
        }

        Map<String, Object> status(long now) {
            return Map.of("active", true, "owner_id", owner, "topic", topic,
                    "members", List.copyOf(members), "remaining_seconds", (expires - now + 999) / 1000,
                    "remaining_messages", remaining);
        }
    }

    record Delivery(List<String> recipients, String topic, int remaining, long seconds) {}

    private final Map<String, Room> byMember = new HashMap<>();
    private final Map<String, Long> cooldowns = new HashMap<>();

    void clear() {
        byMember.clear();
        cooldowns.clear();
    }

    void expire(long now) {
        if (!byMember.isEmpty()) {
            byMember.entrySet().removeIf(entry -> {
                Room room = entry.getValue();
                if (now < room.expires) return false;
                cooldowns.put(entry.getKey(), room.expires + room.cooldown);
                return true;
            });
        }
        if (!cooldowns.isEmpty()) cooldowns.values().removeIf(until -> now >= until);
    }

    private void close(Room room, long now) {
        for (String id : room.members) {
            byMember.remove(id);
            cooldowns.put(id, now + room.cooldown);
        }
    }

    CapabilityResult execute(String self, Map<String, Object> args, LimitConfig limits,
                             Predicate<String> eligible, long now) {
        expire(now);
        Room room = byMember.get(self);
        String action = (String) args.get("action");
        if ("create".equals(action)) {
            if (!(args.get("duration_seconds") instanceof Number duration)
                    || duration.intValue() < limits.chatroomMinSeconds() || duration.intValue() > limits.chatroomMaxSeconds()) {
                return CapabilityResult.rejected("创建时必须指定 duration_seconds，范围 "
                        + limits.chatroomMinSeconds() + ".." + limits.chatroomMaxSeconds());
            }
            if (!(args.get("members") instanceof List<?> ids)) return CapabilityResult.rejected("创建时必须指定 members");
            Set<String> members = new LinkedHashSet<>();
            members.add(self);
            for (Object id : ids) members.add((String) id);
            if (members.size() < 2) return CapabilityResult.rejected("至少需要一名其他假人");
            for (String id : members) {
                if (byMember.containsKey(id)) return CapabilityResult.rejected(id + " 已在聊天室，不能续期或重复加入");
                if (cooldowns.containsKey(id)) return CapabilityResult.rejected(id + " 仍在聊天室冷却期");
                if (!eligible.test(id)) return CapabilityResult.rejected(id + " 离线、超出范围、不同队或互听已关闭");
            }
            String topic = ((String) args.getOrDefault("topic", "")).replaceAll("\\p{Cntrl}", "").trim();
            Room created = new Room(self, topic, members, now + duration.longValue() * 1000L, limits);
            for (String id : members) byMember.put(id, created);
            return CapabilityResult.success("聊天室已创建，使用无目标 say 在公屏交谈", created.status(now));
        }
        if (args.containsKey("duration_seconds") || args.containsKey("members") || args.containsKey("topic")) {
            return CapabilityResult.rejected("仅 create 接受建房参数，聊天室不可续期或追加成员");
        }
        if ("status".equals(action)) {
            return room == null ? CapabilityResult.success("未加入聊天室", Map.of("active", false,
                    "cooldown_seconds", (cooldowns.getOrDefault(self, now) - now + 999) / 1000))
                    : CapabilityResult.success("当前聊天室", room.status(now));
        }
        if (room == null) return CapabilityResult.rejected("未加入聊天室");
        if ("end".equals(action) && !room.owner.equals(self)) return CapabilityResult.rejected("只有创建者可解散聊天室");
        if (!"leave".equals(action) && !"end".equals(action)) return CapabilityResult.rejected("未知聊天室操作");
        if (room.owner.equals(self) || room.members.size() == 2) {
            close(room, now);
            return CapabilityResult.success("聊天室已解散");
        }
        room.members.remove(self);
        byMember.remove(self);
        cooldowns.put(self, now + room.cooldown);
        return CapabilityResult.success("已退出聊天室");
    }

    // 每次完整 say 只扣一条，收件人数和游戏内拆段都不影响预算。
    Delivery broadcast(String self, Predicate<String> reachable, long now) {
        expire(now);
        Room room = byMember.get(self);
        if (room == null) return null;
        var recipients = room.members.stream().filter(id -> !id.equals(self)).filter(reachable).toList();
        if (recipients.isEmpty()) return null;
        if (--room.remaining == 0) close(room, now);
        return new Delivery(recipients, room.topic, room.remaining, (room.expires - now + 999) / 1000);
    }
}
