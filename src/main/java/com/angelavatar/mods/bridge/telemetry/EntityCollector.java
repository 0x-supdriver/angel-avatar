package com.angelavatar.mods.bridge.telemetry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import com.angelavatar.mods.entity.AngelFakePlayer;

import static com.angelavatar.mods.bridge.telemetry.TelemetryCollectors.round1;

/** 主动同步和按需查询共用的实体采集器。仅在配额筛选后计算视线和物品信息。 */
final class EntityCollector {
    private static final double DEFAULT_RADIUS = 16.0D;

    private EntityCollector() {}

    static Map<String, Object> collect(AngelFakePlayer fake, Map<String, Object> params) {
        double radius = DEFAULT_RADIUS;
        if (params != null && params.get("radius") instanceof Number n) {
            radius = Math.max(1.0D, Math.min(24.0D, n.doubleValue()));
        }
        AABB box = fake.getBoundingBox().inflate(radius);
        List<Entity> picked = EntityReporter.scan(fake, box);
        List<Map<String, Object>> list = new ArrayList<>(picked.size());
        for (Entity e : picked) {
            list.add(describeSurroundingEntity(e, fake));
        }
        return Map.of("radius", radius, "entities", list);
    }

    /** 单条周边实体的上报字段（管线与受击原路共用，名称统一走 {@link TelemetryIds}）。 */
    static Map<String, Object> describeSurroundingEntity(Entity e, AngelFakePlayer fake) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", e.getName().getString());
        info.put("type", TelemetryIds.of(e.getType()));
        info.put("dist", round1(Math.sqrt(e.distanceToSqr(fake))));
        info.put("x", round1(e.getX()));
        info.put("y", round1(e.getY()));
        info.put("z", round1(e.getZ()));
        if (!fake.hasLineOfSight(e)) {
            info.put("blocked", true);
        }
        if (e instanceof Player otherPlayer) {
            if (!otherPlayer.getMainHandItem().isEmpty()) {
                info.put("main_hand", TelemetryIds.of(BuiltInRegistries.ITEM.getKey(otherPlayer.getMainHandItem().getItem())));
            }
            if (!otherPlayer.getOffhandItem().isEmpty()) {
                info.put("off_hand", TelemetryIds.of(BuiltInRegistries.ITEM.getKey(otherPlayer.getOffhandItem().getItem())));
            }
            if (otherPlayer instanceof net.minecraft.server.level.ServerPlayer sp) {
                var gm = sp.gameMode.getGameModeForPlayer();
                if (gm != net.minecraft.world.level.GameType.SURVIVAL) {
                    info.put("game_mode", gm.getName());
                }
            }
        }
        return info;
    }

}
