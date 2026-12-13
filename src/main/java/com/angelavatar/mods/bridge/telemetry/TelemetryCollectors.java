package com.angelavatar.mods.bridge.telemetry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.config.CollectorPolicy;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.entity.AvatarManager;

/**
 * 游戏数据采集器集合与统一主动查询路由。
 */
public final class TelemetryCollectors {

    private TelemetryCollectors() {
    }

    /** 统一主动查询入口（供 BridgeRouter 路由 {@code type="query"}）。 */
    public static Map<String, Object> handleQuery(String playerId, String target, Map<String, Object> params) {
        Map<String, Object> resp = new LinkedHashMap<>();
        if (target == null || target.isBlank()) {
            resp.put("ok", false);
            resp.put("error", "missing_target");
            return resp;
        }
        CollectorPolicy policy = AvatarConfig.telemetry.policy(target);
        if (!policy.queryable()) {
            resp.put("ok", false);
            resp.put("error", "query_disabled");
            return resp;
        }
        AngelFakePlayer fake = AvatarManager.findByPlayerId(playerId).orElse(null);
        if (fake == null) {
            resp.put("ok", false);
            resp.put("error", "avatar_offline");
            return resp;
        }
        Map<String, Object> data = collect(fake, target, params, false);
        if (data == null) {
            resp.put("ok", false);
            resp.put("error", "unknown_target");
            return resp;
        }
        resp.put("ok", true);
        resp.put("data", data);
        if (AvatarConfig.telemetry.debug()) {
            com.angelavatar.mods.AngelAvatarMod.LOGGER.info(
                    "[Telemetry-Debug] query player={} target={} ok=true", playerId, target);
        }
        return resp;
    }

    public static Map<String, Object> collect(
            AngelFakePlayer fake,
            String target,
            Map<String, Object> params,
            boolean consumeDoneTasks
    ) {
        return switch (target) {
            case "pose" -> collectPose(fake);
            case "vitals" -> collectVitals(fake);
            case "runtime" -> collectRuntime(fake, consumeDoneTasks);
            case "hands" -> collectHands(fake);
            case "hotbar" -> collectHotbar(fake);
            case "inventory" -> collectInventory(fake);
            case "world_env" -> collectWorldEnv(fake);
            case "entities" -> EntityCollector.collect(fake, params);
            case "sight_player" -> SightPlayerEvent.collect(fake);
            default -> null;
        };
    }

    public static Map<String, Object> collectRuntime(AngelFakePlayer fake, boolean consumeDoneTasks) {
        Map<String, Object> state = new LinkedHashMap<>(
                fake.getCapabilitySet().exportRuntimeStateForModel(fake.level().getGameTime(), consumeDoneTasks));
        // 若当前运行中的动作原语带有 target（玩家或生物），随高频 runtime 上报同步刷新目标实时坐标、距离、高度差与视线状态
        List<Map<String, Object>> activeTargets = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (var task : fake.getCapabilitySet().runtime().currentTasks()) {
            Object rawTarget = task.args().get("target");
            if (rawTarget == null) {
                rawTarget = task.args().get("target_player");
            }
            if (rawTarget == null) {
                continue;
            }
            String targetKey = String.valueOf(rawTarget).trim();
            if (targetKey.isEmpty() || !seen.add(targetKey.toLowerCase())) {
                continue;
            }
            // P18：只上报 64 格内目标，且不再下发绝对坐标（pos 等于跨墙透视/远程雷达）
            var entityOpt = com.angelavatar.mods.capability.modules.GameInteractionHelper.findEntity(fake, targetKey, 64.0D);
            if (entityOpt.isPresent()) {
                Entity e = entityOpt.get();
                if (e.isAlive() && e.level() == fake.level() && e.distanceTo(fake) <= 64.0D) {
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("name", e.getName().getString());
                    info.put("pos", List.of(roundHalf(e.getX()), roundHalf(e.getY()), roundHalf(e.getZ())));
                    info.put("dist", roundHalf(e.distanceTo(fake)));
                    info.put("dy", roundHalf(e.getY() - fake.getY()));
                    info.put("los", fake.hasLineOfSight(e));
                    activeTargets.add(info);
                }
            }
        }
        if (!activeTargets.isEmpty()) {
            state.put("active_targets", activeTargets);
        }
        return state;
    }

    public static Map<String, Object> collectPose(AngelFakePlayer fake) {
        Map<String, Object> pose = new LinkedHashMap<>();
        pose.put("x", round1(fake.getX()));
        pose.put("y", round1(fake.getY()));
        pose.put("z", round1(fake.getZ()));
        pose.put("yaw", round1(fake.getYRot()));
        pose.put("pitch", round1(fake.getXRot()));
        pose.put("dim", TelemetryIds.of(fake.level().dimension().identifier()));
        return pose;
    }

    record Vitals(double hp, double maxHp, int food, int armor, int air, int maxAir) {
        static Vitals read(AngelFakePlayer fake, Vitals last) {
            double hp = round1(fake.getHealth());
            double maxHp = round1(fake.getMaxHealth());
            int food = fake.getFoodData().getFoodLevel();
            int armor = fake.getArmorValue();
            int air = fake.getAirSupply();
            int maxAir = fake.getMaxAirSupply();
            if (!fake.isUnderWater() && air >= maxAir) {
                air = 0;
                maxAir = 0;
            }
            if (last != null && last.hp == hp && last.maxHp == maxHp && last.food == food
                    && last.armor == armor && last.air == air && last.maxAir == maxAir) return last;
            return new Vitals(hp, maxHp, food, armor, air, maxAir);
        }

        Map<String, Object> snapshot() {
            if (maxAir == 0) return Map.of("hp", hp, "max_hp", maxHp, "food", food, "armor", armor);
            return Map.of("hp", hp, "max_hp", maxHp, "food", food, "armor", armor, "air", air, "max_air", maxAir);
        }
    }

    public static Map<String, Object> collectVitals(AngelFakePlayer fake) {
        return Vitals.read(fake, null).snapshot();
    }

    public static Map<String, Object> collectHands(AngelFakePlayer fake) {
        return collectHands(fake, countReturningLoyaltyTridents(fake));
    }

    static Map<String, Object> collectHands(AngelFakePlayer fake, int returning) {
        Map<String, Object> hands = new LinkedHashMap<>();
        hands.put("main_hand", describeStack(fake.getMainHandItem()));
        hands.put("off_hand", describeStack(fake.getOffhandItem()));
        appendReturningLoyaltyTridents(returning, hands);
        return hands;
    }

    public static Map<String, Object> collectHotbar(AngelFakePlayer fake) {
        return collectHotbar(fake, countReturningLoyaltyTridents(fake));
    }

    static Map<String, Object> collectHotbar(AngelFakePlayer fake, int returning) {
        Inventory inv = fake.getInventory();
        Map<String, Object> hotbar = new LinkedHashMap<>();
        hotbar.put("selected_slot", inv.getSelectedSlot());
        List<Map<String, Object>> slots = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty()) {
                Map<String, Object> item = describeStack(stack);
                item.put("slot", i);
                slots.add(item);
            }
        }
        hotbar.put("slots", slots);
        appendReturningLoyaltyTridents(returning, hotbar);
        return hotbar;
    }

    public static Map<String, Object> collectInventory(AngelFakePlayer fake) {
        Inventory inv = fake.getInventory();
        Map<String, Object> data = new LinkedHashMap<>();
        List<Map<String, Object>> armor = new ArrayList<>();
        for (EquipmentSlot slot : List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)) {
            ItemStack stack = fake.getItemBySlot(slot);
            if (!stack.isEmpty()) {
                Map<String, Object> item = describeStack(stack);
                item.put("slot", slot.getName());
                armor.add(item);
            }
        }
        data.put("armor", armor);
        data.put("off_hand", describeStack(fake.getOffhandItem()));
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty()) {
                Map<String, Object> item = describeStack(stack);
                item.put("slot", i);
                items.add(item);
            }
        }
        data.put("items", items);
        return data;
    }

    /** 判变只看环境，发送时再读时钟，避免时间自然流逝导致每 tick 上报。 */
    record Environment(boolean day, boolean raining, boolean thundering, String biome) {
        Map<String, Object> snapshot(Level level) {
            return Map.of("day_time", Math.floorMod(level.getOverworldClockTime(), 24000L),
                    "is_day", day, "raining", raining, "thundering", thundering, "biome", biome);
        }
    }

    static Environment environment(AngelFakePlayer fake) {
        Level level = fake.level();
        var biome = level.getBiome(fake.blockPosition()).unwrapKey();
        return new Environment(level.isBrightOutside(), level.isRaining(), level.isThundering(),
                biome.map(k -> TelemetryIds.of(k.identifier())).orElse("unknown"));
    }

    public static Map<String, Object> collectWorldEnv(AngelFakePlayer fake) {
        return environment(fake).snapshot(fake.level());
    }

    /**
     * 受击事件用的原始附近实体（不进通道/配额管线）：保持 {@code getEntities} 原顺序，最多 {@code limit} 条。
     */
    public static List<Map<String, Object>> collectNearbyForDamage(AngelFakePlayer fake, double radius, int limit) {
        AABB box = fake.getBoundingBox().inflate(radius);
        List<Entity> entities = fake.level().getEntities(fake, box);
        int take = Math.min(entities.size(), Math.max(0, limit));
        List<Map<String, Object>> list = new ArrayList<>(take);
        for (int i = 0; i < take; i++) {
            list.add(EntityCollector.describeSurroundingEntity(entities.get(i), fake));
        }
        return list;
    }

    private static Map<String, Object> describeStack(ItemStack stack) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (stack == null || stack.isEmpty()) {
            map.put("item", "air");
            map.put("count", 0);
            return map;
        }
        map.put("item", TelemetryIds.of(BuiltInRegistries.ITEM.getKey(stack.getItem())));
        map.put("count", stack.getCount());
        Map<String, Integer> enchants = collectEnchantments(stack);
        if (!enchants.isEmpty()) {
            map.put("enchantments", enchants);
        }
        return map;
    }

    private static Map<String, Integer> collectEnchantments(ItemStack stack) {
        Map<String, Integer> out = new LinkedHashMap<>();
        appendEnchantments(stack.get(DataComponents.ENCHANTMENTS), out);
        appendEnchantments(stack.get(DataComponents.STORED_ENCHANTMENTS), out);
        return out;
    }

    private static void appendEnchantments(ItemEnchantments enchants, Map<String, Integer> out) {
        if (enchants == null || enchants.isEmpty()) {
            return;
        }
        for (var entry : enchants.entrySet()) {
            String key = entry.getKey().unwrapKey()
                    .map(k -> TelemetryIds.of(k.identifier()))
                    .orElseGet(() -> TelemetryIds.strip(entry.getKey().getRegisteredName()));
            out.put(key, entry.getIntValue());
        }
    }

    private static void appendReturningLoyaltyTridents(int count, Map<String, Object> target) {
        if (count > 0) {
            target.put("returning_loyalty_tridents", count);
            target.put("hint", "有 " + count + " 把忠诚附魔三叉戟正在飞行/返回途中，并未丢失，稍候会自动回到背包。");
        }
    }

    static int countReturningLoyaltyTridents(AngelFakePlayer fake) {
        if (fake == null) {
            return 0;
        }
        var pos = fake.position();
        var box = new AABB(pos, pos).inflate(64.0D);
        var tridents = fake.level().getEntitiesOfClass(
                net.minecraft.world.entity.projectile.arrow.ThrownTrident.class,
                box,
                t -> t.isAlive() && t.getOwner() == fake && hasLoyaltyEnchant(t.getPickupItemStackOrigin())
        );
        return tridents.size();
    }

    private static boolean hasLoyaltyEnchant(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        ItemEnchantments enchants = stack.get(DataComponents.ENCHANTMENTS);
        if (enchants == null || enchants.isEmpty()) {
            return false;
        }
        for (var entry : enchants.entrySet()) {
            if (entry.getIntValue() <= 0) {
                continue;
            }
            String key = entry.getKey().unwrapKey()
                    .map(k -> TelemetryIds.of(k.identifier()))
                    .orElseGet(() -> TelemetryIds.strip(entry.getKey().getRegisteredName()));
            if ("loyalty".equals(key)) {
                return true;
            }
        }
        return false;
    }

    static double round1(double val) {
        return Math.round(val * 10.0D) / 10.0D;
    }

    private static double roundHalf(double val) {
        return Math.round(val * 2.0D) / 2.0D;
    }
}
