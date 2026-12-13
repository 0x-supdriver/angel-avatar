package com.angelavatar.mods.bridge.telemetry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import com.angelavatar.mods.entity.AngelFakePlayer;

import static com.angelavatar.mods.bridge.telemetry.TelemetryCollectors.round1;

/** 主动同步和按需查询共用的实体采集器。仅在配额筛选后计算视线和物品信息。 */
final class EntityCollector {
    private static final double DEFAULT_RADIUS = 16.0D;

    private EntityCollector() {}

    record Snapshot(double radius, List<Map<String, Object>> entities) {
        Map<String, Object> payload() { return Map.of("radius", radius, "entities", entities); }

        /** 按已上报的距离选最近五个，只投影事件需要的字段，避免重复扫描和视线测试。 */
        List<Map<String, Object>> damageNearby() {
            return entities.stream()
                    .filter(e -> distance(e) <= 8.0)
                    .sorted(java.util.Comparator.comparingDouble(Snapshot::distance))
                    .limit(5)
                    .map(Snapshot::compact)
                    .toList();
        }

        private static double distance(Map<String, Object> entity) {
            return ((Number) entity.get("dist")).doubleValue();
        }

        private static final List<String> DAMAGE_KEYS = List.of("uuid", "channel", "name", "type", "dist",
                "x", "y", "z", "blocked", "main_hand", "off_hand", "game_mode");

        private static Map<String, Object> compact(Map<String, Object> entity) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (String key : DAMAGE_KEYS) {
                if (entity.containsKey(key)) result.put(key, entity.get(key));
            }
            return result;
        }
    }

    static Snapshot collect(AngelFakePlayer fake, Map<String, Object> params) {
        double radius = DEFAULT_RADIUS;
        if (params != null && params.get("radius") instanceof Number n) {
            radius = Math.max(1.0D, Math.min(24.0D, n.doubleValue()));
        }
        AABB box = fake.getBoundingBox().inflate(radius);
        List<Entity> picked = EntityReporter.scan(fake, box);
        List<Map<String, Object>> list = new ArrayList<>(picked.size());
        Vec3 observerSpeed = fake.getKnownSpeed();
        for (Entity e : picked) {
            var info = describeSurroundingEntity(e, fake);
            info.put("uuid", e.getStringUUID());
            EntityChannel channel = EntityChannel.classify(e);
            info.put("channel", channel.name());
            Vec3 speed = e.getKnownSpeed();
            relativeMotion(info, e.getX() - fake.getX(), e.getZ() - fake.getZ(),
                    speed.x - observerSpeed.x, speed.y - observerSpeed.y, speed.z - observerSpeed.z,
                    e instanceof LivingEntity ? e.getYHeadRot() : e.getYRot());
            EntityDetails.append(channel, e, info);
            list.add(info);
        }
        return new Snapshot(radius, list);
    }

    /** 水平极坐标。+X 转向 +Z 为正，速度单位为格/tick。水平重合时没有径向基。 */
    static void relativeMotion(Map<String, Object> info, double dx, double dz,
                               double vx, double vy, double vz, double yaw) {
        info.put("vertical_speed", roundSpeed(vy));
        double radius = Math.sqrt(dx * dx + dz * dz);
        if (radius < 1e-6) return;
        double ux = dx / radius;
        double uz = dz / radius;
        info.put("radial_speed", roundSpeed(ux * vx + uz * vz));
        info.put("tangential_speed", roundSpeed(ux * vz - uz * vx));
        // Minecraft 的 yaw=0 指向 +Z，朝向假人的 yaw 由反向半径决定。
        double offset = round1(yaw - Math.toDegrees(Math.atan2(dx, -dz))) % 360;
        if (offset >= 180) offset -= 360;
        if (offset < -180) offset += 360;
        info.put("facing_deg", round1(offset));
    }

    private static double roundSpeed(double speed) {
        return Math.round(speed * 1000) / 1000.0;
    }

    /** 单条周边实体的上报字段（名称统一走 {@link TelemetryIds}）。 */
    private static Map<String, Object> describeSurroundingEntity(Entity e, AngelFakePlayer fake) {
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
            EntityDetails.hands(otherPlayer, info);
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
