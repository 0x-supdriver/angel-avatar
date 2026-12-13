package com.angelavatar.mods.bridge.telemetry;

import com.angelavatar.mods.bridge.BridgeManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import com.angelavatar.mods.config.TelemetryConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;

/** 每连接独立的视野事件检测器。沿用原配置键和按需查询接口，不参与状态同步。 */
final class SightPlayerEvent {
    private static final double SIGHT_PLAYER_RADIUS = 16.0D;
    private final TelemetryScheduler scheduler = new TelemetryScheduler();

    void tick(AngelFakePlayer fake, long tick, TelemetryConfig config) {
        var policy = config.policy("sight_player");
        if (!policy.periodic() && !policy.onChange()) return;
        var data = collect(fake);
        if (scheduler.evaluate(fake.getPlayerId(), "sight_player", tick, policy, config, data) != null) {
            BridgeManager.sendGameEvent(fake.getPlayerId(), "sight_player", data);
        }
    }

    static Map<String, Object> collect(AngelFakePlayer fake) {
        AABB box = fake.getBoundingBox().inflate(SIGHT_PLAYER_RADIUS);
        List<Player> players = fake.level().getEntitiesOfClass(
                Player.class,
                box,
                p -> p != fake && !(p instanceof AngelFakePlayer)
        );
        players.sort(java.util.Comparator.comparing(p -> p.getName().getString()));
        List<String> names = new ArrayList<>(players.size());
        Map<String, Map<String, String>> playerHands = new LinkedHashMap<>();
        for (Player p : players) {
            String name = p.getName().getString();
            names.add(name);
            Map<String, String> held = new LinkedHashMap<>();
            if (!p.getMainHandItem().isEmpty()) {
                held.put("main_hand", TelemetryIds.of(BuiltInRegistries.ITEM.getKey(p.getMainHandItem().getItem())));
            }
            if (!p.getOffhandItem().isEmpty()) {
                held.put("off_hand", TelemetryIds.of(BuiltInRegistries.ITEM.getKey(p.getOffhandItem().getItem())));
            }
            if (!held.isEmpty()) {
                playerHands.put(name, held);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("players", names);
        if (!playerHands.isEmpty()) {
            out.put("player_hands", playerHands);
        }
        return out;
    }
}
