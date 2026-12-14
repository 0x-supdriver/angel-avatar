package com.angelavatar.mods.bridge;

import com.angelavatar.mods.bridge.event.EventRegistry;
import com.angelavatar.mods.bridge.event.EventSignal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.bridge.telemetry.TelemetryIds;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.entity.AvatarManager;

/**
 * 服务端游戏事件与低频状态转发器。
 *
 * <p>捕获聊天、假人受击/死亡、玩家进出事件，以及按可配置策略上报各类游戏状态。
 */
public final class GameEventForwarder {

    /** 插件自动播报的固定前缀：这些行不是真人发言，转发给 AI 只会被复读（实测 [CursorFule] call. found）。 */
    private static final List<String> PLUGIN_AUTO_MESSAGE_PREFIXES = List.of("[CursorFule]");

    private final Map<java.util.UUID, ShiftBurstTracker> shiftTrackers = new java.util.concurrent.ConcurrentHashMap<>();
    private long tickCounter = 0L;
    private long noRealPlayerTicks = 0L;
    private boolean idleDespawned = false;

    private static final long CROUCH_WINDOW_TICKS = 40L;   // 2 秒滑窗
    private static final int CROUCH_MIN_PRESSES = 3;       // 2 秒内至少连按 3 次 Shift
    private static final double CROUCH_NOTIFY_RADIUS = 16.0D;

    private static final class ShiftBurstTracker {
        boolean lastSneaking = false;
        final java.util.ArrayDeque<Long> pressTicks = new java.util.ArrayDeque<>();
    }

    @SubscribeEvent
    public void onServerChat(ServerChatEvent event) {
        if (event.getPlayer() instanceof AngelFakePlayer) {
            return; // 过滤假人自身发言，避免回环
        }
        if (isPluginAutoMessage(event.getRawText())) {
            return; // 插件自动消息不是玩家在说话，别喂给 AI
        }
        com.angelavatar.mods.capability.modules.AvatarCoopCoordinator.onHumanChat();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sender_name", event.getPlayer().getGameProfile().name());
        data.put("sender_id", event.getPlayer().getUUID().toString());
        data.put("sender_is_avatar", false);
        data.put("text", event.getRawText());
        data.put("channel", "global");
        BridgeManager.broadcastGameEvent(EventSignal.of(EventRegistry.CHAT_GLOBAL, data));
    }

    /** 聊天文本是否以插件自动播报前缀开头（匹配列表见 {@link #PLUGIN_AUTO_MESSAGE_PREFIXES}）。 */
    public static boolean isPluginAutoMessage(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String trimmed = text.stripLeading();
        for (String prefix : PLUGIN_AUTO_MESSAGE_PREFIXES) {
            if (trimmed.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    @SubscribeEvent
    public void onLivingDamagePre(LivingDamageEvent.Pre event) {
        var attacker = event.getSource().getEntity();
        // P12：PvP 关闭时假人不能对真人造成任何伤害。这里按"伤害事件"统一闸门，
        // 一处覆盖近战/横扫/箭矢/三叉戟/投掷药水，避免只挡目标选择被坐标瞄准绕过。
        // 拍板口径：只挡"假人本体直接造成"的近战/横扫；箭、投掷三叉戟、投掷药水等远程攻击保留友伤
        boolean directMelee = event.getSource().getDirectEntity() instanceof net.minecraft.world.entity.player.Player;
        if (directMelee
                && attacker instanceof AngelFakePlayer fakeAttacker
                && event.getEntity() instanceof net.minecraft.world.entity.player.Player victim
                && !(victim instanceof AngelFakePlayer)
                && !AvatarConfig.effectiveEnablePvp(fakeAttacker.getPlayerId())) {
            if (event.getNewDamage() > 0.0F) {
                event.setNewDamage(0.0F);
            }
            return;
        }
        if (attacker instanceof AngelFakePlayer fake) {
            Float scale = com.angelavatar.mods.capability.modules.InteractionCapabilities
                    .getActiveKillAuraDamageScale(fake.getUUID());
            if (scale != null && scale < 0.999F) {
                event.setNewDamage(Math.max(0.0F, event.getNewDamage() * scale));
            }
        }
    }

    @SubscribeEvent
    public void onLivingDamage(LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof AngelFakePlayer fake)) {
            return;
        }
        BridgeManager.sendGameEvent(fake.getPlayerId(), new EventSignal(EventRegistry.DAMAGE, event.getSource().getMsgId(), () -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("amount", Math.round(event.getOriginalDamage() * 10.0F) / 10.0F);
            data.put("health_after", Math.round(fake.getHealth() * 10.0F) / 10.0F);
            data.put("max_hp", Math.round(fake.getMaxHealth() * 10.0F) / 10.0F);
            data.put("food", fake.getFoodData().getFoodLevel());
            data.put("armor", fake.getArmorValue());
            var source = event.getSource();
            var attacker = source.getEntity();
            // source 对 AI 只表达"谁/什么弄伤的"：有实体攻击者给实体名；环境伤害把原版伤害消息 id
            // 映射成中文并标上"环境"，例如 inWall → 环境(窒息)。避免把 inWall/fall 拟人化成偷袭者，
            // 也不额外加字段（插件侧格式化成"受到来自 环境(窒息) 的 1 点伤害"即可读）。
            data.put("source", attacker != null
                    ? attacker.getName().getString()
                    : environmentSource(source));
            var nearby = BridgeManager.damageNearby(fake);
            if (!nearby.isEmpty()) {
                data.put("nearby", nearby);
            }
            return data;
        }));
    }

    /**
     * 无实体攻击者的伤害在 {@code damage.source} 里的展示名。
     *
     * <p>按伤害类型的注册命名空间分流：原版机制给 {@code 环境(窒息)}，模组自定义类型给
     * {@code 模组(<msgId>)}——模组伤害不该被说成"环境"，那会让 AI 以为是世界机制而不是模组内容。
     * 保留前缀是为了让 AI 一眼分清"被实体打""踩到世界机制""吃模组效果"，避免把 id 拟人化成偷袭者。
     */
    public static String environmentSource(DamageSource source) {
        return describeFallbackSource(source.getMsgId(), isModdedDamageType(source));
    }

    /** 可单测的核心：原版走 {@code 环境(<中文名>)}，模组走 {@code 模组(<原 id>)}。 */
    public static String describeFallbackSource(String msgId, boolean modded) {
        if (modded) {
            return "模组(" + (msgId == null || msgId.isBlank() ? "未知" : msgId) + ")";
        }
        return "环境(" + describeDamageType(msgId) + ")";
    }

    /** 伤害类型是否来自非 {@code minecraft} 命名空间（模组自定义）。 */
    static boolean isModdedDamageType(DamageSource source) {
        try {
            return source.typeHolder().unwrapKey()
                    .map(key -> !"minecraft".equals(key.identifier().getNamespace()))
                    .orElse(false);
        } catch (RuntimeException e) {
            // 动态构造、不在注册表里的伤害类型按原版口径处理，别因为取 key 失败把事件吞掉
            return false;
        }
    }

    /**
     * 把原版伤害消息 id（{@code DamageSource#getMsgId()}）翻译成中文短名。
     *
     * <p>只用于 {@code damage.source} 里"环境(...)"括号内的展示；未知 id 原样返回，保留排查信息。
     */
    static String describeDamageType(String msgId) {
        if (msgId == null || msgId.isBlank()) {
            return "未知";
        }
        return switch (msgId) {
            case "inWall" -> "窒息";
            case "cramming" -> "挤压";
            case "drown" -> "溺水";
            case "starve" -> "饥饿";
            case "cactus" -> "仙人掌";
            case "fall" -> "摔落";
            case "flyIntoWall" -> "动能撞击";
            case "outOfWorld" -> "虚空";
            case "magic" -> "魔法";
            case "indirectMagic" -> "间接魔法";
            case "wither" -> "凋零";
            case "dragonBreath" -> "龙息";
            case "dryOut" -> "干涸";
            case "sweetBerryBush" -> "甜浆果丛";
            case "freeze" -> "冰冻";
            case "stalagmite" -> "石笋";
            case "fallingBlock" -> "掉落方块";
            case "fallingAnvil" -> "铁砧";
            case "onFire" -> "着火";
            case "inFire" -> "火焰";
            case "lava" -> "岩浆";
            case "hotFloor" -> "岩浆块";
            case "campfire" -> "营火";
            case "lightningBolt" -> "雷击";
            case "fireworks" -> "烟花";
            case "sting" -> "蛰伤";
            case "thorns" -> "荆棘反伤";
            case "explosion" -> "爆炸";
            case "sonicBoom" -> "音爆";
            case "outsideBorder" -> "世界边界";
            case "spit" -> "龙息弹";
            case "badRespawnPoint" -> "重生点爆炸";
            case "generic", "genericKill" -> "未知";
            default -> msgId;
        };
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onLivingDeath(LivingDeathEvent event) {
        var victim = event.getEntity();
        var source = event.getSource();
        var killer = resolveKiller(source, victim);

        // 1. 假人自身死亡：保留原有 death 事件并补齐击杀者与是否被玩家击杀的结构化字段
        if (victim instanceof AngelFakePlayer fake) {
            BridgeManager.sendGameEvent(fake.getPlayerId(), new EventSignal(EventRegistry.DEATH, "", () -> {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("message", source.getLocalizedDeathMessage(victim).getString());
                data.put("damage_source", source.getMsgId());
                if (killer != null && killer != fake) {
                    boolean killerIsPlayer = killer instanceof net.minecraft.world.entity.player.Player;
                    boolean killerIsAvatar = killer instanceof AngelFakePlayer;
                    data.put("killer_name", killer.getName().getString());
                    data.put("killer_type", TelemetryIds.of(killer.getType()));
                    data.put("killer_is_player", killerIsPlayer);
                    data.put("killer_is_avatar", killerIsAvatar);
                    data.put("killed_by_player", killerIsPlayer);
                } else {
                    data.put("killed_by_player", false);
                }
                return data;
            }));
        }

        // 击杀者沿用 kill_player，避免一次死亡对同一假人投递两条事件。
        if (victim instanceof ServerPlayer player && !(player instanceof AngelFakePlayer)
                && !(player instanceof FakePlayer)) {
            var signal = new EventSignal(EventRegistry.NEARBY_PLAYER_DEATH, player.getStringUUID(),
                    () -> playerDeathData(player, source));
            for (var observer : AvatarManager.all()) {
                if (receivesNearbyDeath(observer.isAlive(), observer.level() == player.level(),
                        observer == killer, observer.distanceToSqr(player))) {
                    BridgeManager.sendGameEvent(observer.getPlayerId(), signal);
                }
            }
        }

        // 2. 假人击杀玩家（真人或另一假人）：单独向击杀方假人上报 kill_player 事件，增强互动性
        if (victim instanceof net.minecraft.world.entity.player.Player victimPlayer
                && killer instanceof AngelFakePlayer fakeKiller
                && victim != fakeKiller) {
            BridgeManager.sendGameEvent(fakeKiller.getPlayerId(), new EventSignal(EventRegistry.KILL_PLAYER, victimPlayer.getStringUUID(), () -> {
                var killData = playerDeathData(victimPlayer, source);
                killData.put("victim_is_avatar", victimPlayer instanceof AngelFakePlayer);
                var weapon = fakeKiller.getMainHandItem();
                if (!weapon.isEmpty()) {
                    killData.put("weapon", TelemetryIds.of(net.minecraft.core.registries.BuiltInRegistries.ITEM
                            .getKey(weapon.getItem())));
                }
                return killData;
            }));
        }
    }

    static boolean receivesNearbyDeath(boolean alive, boolean sameLevel, boolean killer, double distanceSquared) {
        return alive && sameLevel && !killer && distanceSquared <= 16 * 16;
    }

    private static Map<String, Object> playerDeathData(Player victim, DamageSource source) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("victim_name", victim.getName().getString());
        data.put("victim_id", victim.getStringUUID());
        data.put("message", source.getLocalizedDeathMessage(victim).getString());
        data.put("damage_source", source.getMsgId());
        var pos = victim.blockPosition();
        data.put("dim", TelemetryIds.of(victim.level().dimension().identifier()));
        data.put("x", pos.getX());
        data.put("y", pos.getY());
        data.put("z", pos.getZ());
        return data;
    }

    private static net.minecraft.world.entity.Entity resolveKiller(
            DamageSource source,
            net.minecraft.world.entity.LivingEntity victim
    ) {
        if (source != null && source.getEntity() != null) {
            return source.getEntity();
        }
        return victim != null ? victim.getKillCredit() : null;
    }

    @SubscribeEvent
    public void onDimensionChanged(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (!(event.getEntity() instanceof AngelFakePlayer fake) || event.getFrom().equals(event.getTo())) return;
        String from = TelemetryIds.of(event.getFrom().identifier());
        String to = TelemetryIds.of(event.getTo().identifier());
        BridgeManager.sendGameEvent(fake.getPlayerId(), new EventSignal(EventRegistry.DIMENSION_CHANGED,
                from + ">" + to, () -> Map.of("from", from, "to", to)));
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof AngelFakePlayer) {
            return;
        }
        noRealPlayerTicks = 0L;
        if (idleDespawned && event.getEntity().level().getServer() != null) {
            idleDespawned = false;
            AvatarConfig.load(net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get());
            com.angelavatar.mods.entity.FakeAvatarSpawner.spawn(
                    event.getEntity().level().getServer(),
                    AvatarConfig.models,
                    AvatarConfig.settings.healthLimit()
            );
        }
        BridgeManager.broadcastGameEvent(new EventSignal(EventRegistry.JOIN, event.getEntity().getStringUUID(),
                () -> Map.of("player_name", event.getEntity().getName().getString())));
    }

    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof AngelFakePlayer) {
            return;
        }
        shiftTrackers.remove(event.getEntity().getUUID());
        BridgeManager.broadcastGameEvent(new EventSignal(EventRegistry.LEAVE, event.getEntity().getStringUUID(),
                () -> Map.of("player_name", event.getEntity().getName().getString())));
    }

    @SubscribeEvent
    public void onPlayerChangeGameMode(PlayerEvent.PlayerChangeGameModeEvent event) {
        if (event.getEntity() instanceof AngelFakePlayer) {
            return;
        }
        String playerName = event.getEntity().getName().getString();
        String oldMode = event.getCurrentGameMode() != null ? event.getCurrentGameMode().getName() : "unknown";
        String newMode = event.getNewGameMode() != null ? event.getNewGameMode().getName() : "unknown";
        if (oldMode.equals(newMode)) {
            return;
        }
        BridgeManager.broadcastGameEvent(new EventSignal(EventRegistry.GAME_MODE_CHANGE, playerName + "/" + newMode, () -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("player_name", playerName);
            data.put("old_mode", oldMode);
            data.put("new_mode", newMode);
            data.put("text", "玩家 " + playerName + " 将游戏模式从 " + oldMode + " 切换为 " + newMode);
            return data;
        }));
    }

    @SubscribeEvent
    public void onPlayerInteractAvatar(PlayerInteractEvent.EntityInteract event) {
        // 客户端侧拦截对假人的右键交互，防止右键开背包时穿透触发主/副手三叉戟、弓、盾牌或食物蓄力
        if (event.getLevel().isClientSide()) {
            if (event.getTarget() instanceof net.minecraft.world.entity.player.Player targetPlayer
                    && targetPlayer.isAlive()
                    && targetPlayer.getGameProfile().properties().containsKey("angelavatar_fake")) {
                event.getEntity().stopUsingItem();
                event.setCanceled(true);
                event.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
            }
            return;
        }
        if (event.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND) {
            if (event.getTarget() instanceof AngelFakePlayer) {
                event.setCanceled(true);
                event.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
            }
            return;
        }
        if (!(event.getEntity() instanceof net.minecraft.server.level.ServerPlayer viewer)
                || viewer instanceof AngelFakePlayer) {
            return;
        }
        if (!(event.getTarget() instanceof AngelFakePlayer targetAvatar) || !targetAvatar.isAlive()) {
            return;
        }
        boolean isOp2 = com.angelavatar.mods.network.AngelNetwork.isOp2(viewer);
        String access = AvatarConfig.effectiveBehavior(targetAvatar.getPlayerId()).playerInventoryAccess();
        if (!isOp2 && com.angelavatar.mods.config.BehaviorConfig.INV_OP_ONLY.equals(access)) {
            viewer.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "§e[AngelAvatar] 当前仅 OP2 管理员可查看该假人背包。"));
            event.setCanceled(true);
            event.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
            return;
        }
        boolean canEdit = isOp2 || !com.angelavatar.mods.config.BehaviorConfig.INV_READ_ONLY.equals(access);
        var container = new com.angelavatar.mods.entity.AvatarInventoryContainer(targetAvatar);
        String pid = targetAvatar.getPlayerId();
        String dname = targetAvatar.getDisplayName().getString();
        var title = net.minecraft.network.chat.Component.literal(
                dname + (canEdit ? " 的背包与装备" : " 的背包与装备（只读）"));
        var statsData = new net.minecraft.world.inventory.ContainerData() {
            @Override
            public int get(int index) {
                return switch (index) {
                    case 0 -> Math.round(targetAvatar.getHealth() * 10.0F);
                    case 1 -> Math.max(10, Math.round(targetAvatar.getMaxHealth() * 10.0F));
                    case 2 -> targetAvatar.getFoodData().getFoodLevel();
                    case 3 -> targetAvatar.getArmorValue();
                    default -> 0;
                };
            }

            @Override
            public void set(int index, int value) {
                // 只读状态同步，不允许客户端反向修改
            }

            @Override
            public int getCount() {
                return 4;
            }
        };
        viewer.stopUsingItem();
        var curiosResult = com.angelavatar.mods.compat.CuriosInventoryHelper.createCuriosContainer(targetAvatar);
        viewer.openMenu(
                new net.minecraft.world.SimpleMenuProvider(
                        (syncId, playerInv, p) -> new com.angelavatar.mods.menu.AvatarMenu(
                                syncId, playerInv, container, pid, dname, canEdit, isOp2, statsData,
                                curiosResult.container(), curiosResult.slotTypes()),
                        title
                ),
                buf -> {
                    buf.writeUtf(pid, 64);
                    buf.writeUtf(dname, 64);
                    buf.writeBoolean(canEdit);
                    buf.writeBoolean(isOp2);
                    buf.writeVarInt(curiosResult.slotTypes().size());
                    for (String st : curiosResult.slotTypes()) {
                        buf.writeUtf(st, 64);
                    }
                }
        );
        event.setCanceled(true);
        event.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
    }

    @SubscribeEvent
    public void onServerTickPost(ServerTickEvent.Post event) {
        tickCounter++;
        BridgeManager.expireTaskResults();
        com.angelavatar.mods.capability.modules.AvatarCoopCoordinator.tick(event.getServer());
        int idleMin = AvatarConfig.settings.idleDuraMinu();
        if (idleMin > 0 && !idleDespawned && !AvatarManager.all().isEmpty()) {
            long realPlayers = event.getServer().getPlayerList().getPlayers().stream()
                    .filter(p -> !(p instanceof AngelFakePlayer))
                    .count();
            if (realPlayers == 0) {
                noRealPlayerTicks++;
                if (noRealPlayerTicks >= idleMin * 60L * 20L) {
                    idleDespawned = true;
                    for (AngelFakePlayer fake : java.util.List.copyOf(AvatarManager.all())) {
                        com.angelavatar.mods.entity.FakeAvatarSpawner.despawn(event.getServer(), fake.getPlayerId());
                    }
                    return;
                }
            } else {
                noRealPlayerTicks = 0L;
            }
        }
        detectPlayerCrouchSpam(event.getServer());
        for (AngelFakePlayer fake : AvatarManager.all()) BridgeManager.tick(fake, tickCounter);
    }

    /**
     * 检测真实玩家在短时间内连续按 Shift 蹲起（2 秒内 >= 3 次），汇总为单条 {@code player_crouch_spam} 事件
     * 通知 16 格内的在线假人（每玩家 5 秒冷却），避免裸 Shift 事件风暴拖垮 LLM。
     */
    private void detectPlayerCrouchSpam(net.minecraft.server.MinecraftServer server) {
        if (server == null || AvatarManager.all().isEmpty()
                || !AvatarConfig.events.rules().get(EventRegistry.PLAYER_CROUCH_SPAM).enabled()) {
            shiftTrackers.clear();
            return;
        }
        for (var sp : server.getPlayerList().getPlayers()) {
            if (sp instanceof AngelFakePlayer || !sp.isAlive()) {
                continue;
            }
            ShiftBurstTracker tracker = shiftTrackers.computeIfAbsent(sp.getUUID(), k -> new ShiftBurstTracker());
            boolean sneaking = sp.isShiftKeyDown();
            if (sneaking && !tracker.lastSneaking) {
                tracker.pressTicks.addLast(tickCounter);
            }
            tracker.lastSneaking = sneaking;

            while (!tracker.pressTicks.isEmpty() && (tickCounter - tracker.pressTicks.peekFirst()) > CROUCH_WINDOW_TICKS) {
                tracker.pressTicks.removeFirst();
            }
            if (tracker.pressTicks.size() < CROUCH_MIN_PRESSES) {
                continue;
            }
            int count = tracker.pressTicks.size();
            tracker.pressTicks.clear();

            String playerName = sp.getName().getString();
            var lookVec = sp.getLookAngle().normalize();
            for (AngelFakePlayer fake : AvatarManager.all()) {
                if (!fake.isAlive() || fake.level() != sp.level()) {
                    continue;
                }
                double dist = sp.distanceTo(fake);
                if (dist > CROUCH_NOTIFY_RADIUS) {
                    continue;
                }
                BridgeManager.sendGameEvent(fake.getPlayerId(), new EventSignal(EventRegistry.PLAYER_CROUCH_SPAM, sp.getStringUUID(), () -> {
                    var toFake = fake.getEyePosition().subtract(sp.getEyePosition());
                    boolean facing = toFake.lengthSqr() > 1.0e-4 && lookVec.dot(toFake.normalize()) > 0.55D;
                    double distRounded = Math.round(dist * 10.0D) / 10.0D;

                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("player", playerName);
                    data.put("count", count);
                    data.put("distance", distRounded);
                    data.put("facing_you", facing);
                    data.put("text", "玩家 " + playerName + " 在你附近（" + distRounded + " 格"
                            + (facing ? "，正面对着你" : "") + "）短时间内连续蹲起了 " + count + " 次（可能是打招呼或挑衅嘲讽）。");
                    return data;
                }));
            }
        }
    }
}
