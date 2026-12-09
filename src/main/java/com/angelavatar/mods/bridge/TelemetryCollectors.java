package com.angelavatar.mods.bridge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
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

    public static final List<String> PERIODIC_OR_CHANGE_TARGETS = List.of(
            "pose", "vitals", "runtime", "hands", "hotbar", "inventory", "world_env", "surroundings"
    );

    private static final double DEFAULT_SURROUNDINGS_RADIUS = 8.0D;
    private static final double SIGHT_PLAYER_RADIUS = 16.0D;

    private TelemetryCollectors() {
    }

    /** 统一主动查询入口（供 {@link AvatarBridgeClient} 路由 {@code type="query"}）。 */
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
            case "surroundings" -> collectSurroundings(fake, params);
            case "sight_player" -> collectSightPlayers(fake);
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
        pose.put("dim", fake.level().dimension().identifier().toString());
        return pose;
    }

    public static Map<String, Object> collectVitals(AngelFakePlayer fake) {
        Map<String, Object> vitals = new LinkedHashMap<>();
        vitals.put("hp", round1(fake.getHealth()));
        vitals.put("max_hp", round1(fake.getMaxHealth()));
        vitals.put("food", fake.getFoodData().getFoodLevel());
        vitals.put("armor", fake.getArmorValue());
        if (fake.isUnderWater() || fake.getAirSupply() < fake.getMaxAirSupply()) {
            vitals.put("air", fake.getAirSupply());
            vitals.put("max_air", fake.getMaxAirSupply());
        }
        return vitals;
    }

    public static Map<String, Object> collectHands(AngelFakePlayer fake) {
        Map<String, Object> hands = new LinkedHashMap<>();
        hands.put("main_hand", describeStack(fake.getMainHandItem()));
        hands.put("off_hand", describeStack(fake.getOffhandItem()));
        appendReturningLoyaltyTridents(fake, hands);
        return hands;
    }

    public static Map<String, Object> collectHotbar(AngelFakePlayer fake) {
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
        appendReturningLoyaltyTridents(fake, hotbar);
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

    public static Map<String, Object> collectWorldEnv(AngelFakePlayer fake) {
        Level level = fake.level();
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("day_time", level.getGameTime() % 24000L);
        env.put("is_day", level.isBrightOutside());
        env.put("raining", level.isRaining());
        env.put("thundering", level.isThundering());
        var biomeKey = level.getBiome(fake.blockPosition()).unwrapKey();
        env.put("biome", biomeKey.map(k -> k.identifier().toString()).orElse("unknown"));
        return env;
    }

    public static Map<String, Object> collectSurroundings(AngelFakePlayer fake, Map<String, Object> params) {
        double radius = DEFAULT_SURROUNDINGS_RADIUS;
        if (params != null && params.get("radius") instanceof Number n) {
            radius = Math.max(1.0D, Math.min(24.0D, n.doubleValue()));
        }
        AABB box = fake.getBoundingBox().inflate(radius);
        List<Entity> entities = fake.level().getEntities(fake, box);
        List<Map<String, Object>> list = new ArrayList<>();
        for (Entity e : entities) {
            if (list.size() >= 24) {
                break;
            }
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("name", e.getName().getString());
            info.put("type", BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString());
            info.put("dist", round1(Math.sqrt(e.distanceToSqr(fake))));
            info.put("x", round1(e.getX()));
            info.put("y", round1(e.getY()));
            info.put("z", round1(e.getZ()));
            if (!fake.hasLineOfSight(e)) {
                info.put("blocked", true);
            }
            if (e instanceof Player otherPlayer) {
                if (!otherPlayer.getMainHandItem().isEmpty()) {
                    info.put("main_hand", BuiltInRegistries.ITEM.getKey(otherPlayer.getMainHandItem().getItem()).toString());
                }
                if (!otherPlayer.getOffhandItem().isEmpty()) {
                    info.put("off_hand", BuiltInRegistries.ITEM.getKey(otherPlayer.getOffhandItem().getItem()).toString());
                }
                if (otherPlayer instanceof net.minecraft.server.level.ServerPlayer sp) {
                    var gm = sp.gameMode.getGameModeForPlayer();
                    if (gm != net.minecraft.world.level.GameType.SURVIVAL) {
                        info.put("game_mode", gm.getName());
                    }
                }
            }
            list.add(info);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("radius", radius);
        out.put("entities", list);

        // 仅在 6 格内存在非空或正在燃烧的熔炉时附带精简熔炉状态，零额外空转 token
        List<Map<String, Object>> furnaces = new ArrayList<>();
        var origin = fake.blockPosition();
        var level = fake.level();
        for (int dx = -6; dx <= 6 && furnaces.size() < 4; dx++) {
            for (int dy = -2; dy <= 2 && furnaces.size() < 4; dy++) {
                for (int dz = -6; dz <= 6 && furnaces.size() < 4; dz++) {
                    var pos = origin.offset(dx, dy, dz);
                    var be = level.getBlockEntity(pos);
                    if (be instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace) {
                        boolean hasAny = !furnace.getItem(0).isEmpty()
                                || !furnace.getItem(1).isEmpty()
                                || !furnace.getItem(2).isEmpty();
                        var bs = level.getBlockState(pos);
                        boolean lit = bs.hasProperty(net.minecraft.world.level.block.AbstractFurnaceBlock.LIT)
                                && Boolean.TRUE.equals(bs.getValue(net.minecraft.world.level.block.AbstractFurnaceBlock.LIT));
                        if (hasAny || lit) {
                            furnaces.add(com.angelavatar.mods.capability.modules.WorldCapabilities.describeFurnace(bs, furnace, pos));
                        }
                    }
                }
            }
        }
        if (!furnaces.isEmpty()) {
            out.put("furnaces", furnaces);
        }
        return out;
    }

    public static Map<String, Object> collectSightPlayers(AngelFakePlayer fake) {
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
                held.put("main_hand", BuiltInRegistries.ITEM.getKey(p.getMainHandItem().getItem()).toString());
            }
            if (!p.getOffhandItem().isEmpty()) {
                held.put("off_hand", BuiltInRegistries.ITEM.getKey(p.getOffhandItem().getItem()).toString());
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

    private static Map<String, Object> describeStack(ItemStack stack) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (stack == null || stack.isEmpty()) {
            map.put("item", "minecraft:air");
            map.put("count", 0);
            return map;
        }
        map.put("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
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
                    .map(k -> k.identifier().getPath())
                    .orElseGet(() -> entry.getKey().getRegisteredName());
            out.put(key, entry.getIntValue());
        }
    }

    private static void appendReturningLoyaltyTridents(AngelFakePlayer fake, Map<String, Object> target) {
        int count = countReturningLoyaltyTridents(fake);
        if (count > 0) {
            target.put("returning_loyalty_tridents", count);
            target.put("hint", "有 " + count + " 把忠诚附魔三叉戟正在飞行/返回途中，并未丢失，稍候会自动回到背包。");
        }
    }

    private static int countReturningLoyaltyTridents(AngelFakePlayer fake) {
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
                    .map(k -> k.identifier().getPath())
                    .orElseGet(() -> entry.getKey().getRegisteredName());
            if ("loyalty".equals(key)) {
                return true;
            }
        }
        return false;
    }

    private static double round1(double val) {
        return Math.round(val * 10.0D) / 10.0D;
    }

    private static double roundHalf(double val) {
        return Math.round(val * 2.0D) / 2.0D;
    }
}
