package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.capability.*;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.config.LimitConfig;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ChatRoomsTest {
    private final ChatRooms rooms = new ChatRooms();
    private final LimitConfig limits = LimitConfig.DEFAULTS;

    private CapabilityResult run(String who, String action, long now) {
        return rooms.execute(who, Map.of("action",action), limits, id -> true, now);
    }

    private CapabilityResult create(String owner, long now, int duration, String... ids) {
        return rooms.execute(owner, Map.of("action","create","duration_seconds",duration,"members",List.of(ids)),
                limits,id -> !id.equals("offline"),now);
    }

    @Test void createValidatesWholeRosterBeforeReservingAnyone() {
        assertFalse(run("a","create",0).isOk());
        assertFalse(create("a",0,29,"b").isOk());
        assertFalse(create("a",0,301,"b").isOk());
        assertFalse(create("a",0,30,"a").isOk());
        assertFalse(create("a",0,30,"b","offline").isOk());
        assertTrue(create("a",0,30,"a","b","b").isOk());
        assertFalse(create("c",1,30,"b").isOk());
        assertTrue(create("c",1,300,"d").isOk());
        assertEquals(List.of("b"), rooms.broadcast("a", id -> true, 2).recipients());
        assertEquals(List.of("d"), rooms.broadcast("c", id -> true, 2).recipients());
        assertNull(rooms.broadcast("outsider", id -> true, 3));
    }

    @Test void deadlineCannotBeRenewedAndCooldownFollowsEachMember() {
        assertTrue(create("a",0,30,"b").isOk());
        assertFalse(create("a",29000,300,"b").isOk());
        assertFalse(rooms.execute("a", Map.of("action","status","duration_seconds",300),limits,id -> true,29000).isOk());
        assertNotNull(rooms.broadcast("b", id -> true,29999));
        assertNull(rooms.broadcast("a", id -> true,30000));
        assertEquals(120L,run("b","status",30000).data().get("cooldown_seconds"));
        assertFalse(create("c",149999,30,"b").isOk());
        assertFalse(create("a",149999,30,"c").isOk());
        assertTrue(create("b",150000,30,"a").isOk());
    }

    @Test void lastMessageIsDeliveredOnceAndEmptyAudienceCostsNothing() {
        assertTrue(create("a",0,300,"b","c").isOk());
        assertNull(rooms.broadcast("a", id -> false,1));
        for (int i=1; i<=30; i++) {
            var msg = rooms.broadcast("a",id -> true,i);
            assertEquals(List.of("b","c"),msg.recipients());
            assertEquals(30-i,msg.remaining());
        }
        assertNull(rooms.broadcast("c",id -> true,31));
        assertFalse(create("b",32,30,"d").isOk());
    }

    @Test void leaveEndAndOwnerExitEnforceCooldown() {
        assertTrue(create("a",0,30,"b","c").isOk());
        assertFalse(run("b","end",1).isOk());
        assertTrue(run("b","leave",2).isOk());
        assertFalse(create("b",2,30,"d").isOk());
        assertEquals(List.of("c"), rooms.broadcast("a", id -> true,3).recipients());
        assertTrue(run("c","leave",4).isOk());
        assertNull(rooms.broadcast("a", id -> true,5));
        assertTrue(create("d",6,30,"e","f").isOk());
        assertTrue(run("d","leave",7).isOk());
        assertNull(rooms.broadcast("e", id -> true,8));
        assertTrue(create("g",9,30,"h").isOk());
        assertTrue(run("g","end",10).isOk());
        assertFalse(create("h",11,30,"j").isOk());
    }

    @Test void exportsRulesAndValidatesJsonMembers() {
        var registry = new CapabilityRegistry();
        SocialCapabilities.registerAll(registry);
        var room = registry.findByName("chatroom").orElseThrow();
        assertTrue(registry.findByName("say").orElseThrow().description().contains("chatroom"));
        assertTrue(registry.findByName("coop").orElseThrow().description().contains("定向"));
        var args = ParamSchema.validateAndNormalize(room.paramsSchema(),Map.of("action","create",
                "members", List.of("a","b"),"duration_seconds",60.0));
        assertEquals(List.of("a","b"),args.get("members"));
        assertThrows(IllegalArgumentException.class, () -> ParamSchema.validateAndNormalize(
                room.paramsSchema(), Map.of("action","create","members",List.of(3))));
        assertThrows(IllegalArgumentException.class, () -> ParamSchema.validateAndNormalize(
                room.paramsSchema(), Map.of("action","renew")));
        var old = AvatarConfig.limits;
        try {
            AvatarConfig.limits = LimitConfig.fromMap(Map.of("chatroom_min_seconds",5,"chatroom_max_seconds",12,
                    "chatroom_cooldown_seconds",17,"chatroom_max_messages",2));
            String description = (String)room.toJsonSchema().get("description");
            for (String part : List.of("5..12", "17 秒", "2 条", "不可续期", "duration_seconds","members")) {
                assertTrue(description.contains(part),part);
            }
            assertTrue(rooms.execute("a",Map.of("action","create","duration_seconds",6,"members",List.of("b")),
                    AvatarConfig.limits,id -> true,0).isOk());
        } finally {
            AvatarConfig.limits = old;
        }
        assertEquals(1,rooms.broadcast("a",id -> true,1).remaining());
        assertEquals(0,rooms.broadcast("b",id -> true,2).remaining());
        assertEquals(17L,run("a","status",3).data().get("cooldown_seconds"));
    }
}
