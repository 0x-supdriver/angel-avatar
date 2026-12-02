package com.angelavatar.mods.bridge;

import java.util.LinkedHashMap;
import java.util.Map;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.entity.AvatarManager;

/**
 * 服务端游戏事件与低频状态转发器。
 *
 * <p>捕获聊天、假人受击/死亡、玩家进出事件，以及按低频节流上报 {@code pose}/{@code vitals}/{@code runtime}。
 */
public final class GameEventForwarder {

    /** 每 20 tick（1 秒）检查一次运行态/位置/生命节流上报。 */
    private static final int REPORT_INTERVAL_TICKS = 20;
    private long tickCounter = 0L;

    @SubscribeEvent
    public void onServerChat(ServerChatEvent event) {
        if (event.getPlayer() instanceof AngelFakePlayer) {
            return; // 过滤假人自身发言，避免回环
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sender_name", event.getPlayer().getGameProfile().name());
        data.put("sender_id", event.getPlayer().getUUID().toString());
        data.put("text", event.getRawText());
        data.put("channel", "global");
        BridgeManager.broadcastGameEvent("chat", data);
    }

    @SubscribeEvent
    public void onLivingDamage(LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof AngelFakePlayer fake)) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("amount", Math.round(event.getOriginalDamage() * 10.0F) / 10.0F);
        data.put("health_after", Math.round(fake.getHealth() * 10.0F) / 10.0F);
        var attacker = event.getSource().getEntity();
        data.put("source", attacker != null ? attacker.getName().getString() : event.getSource().getMsgId());
        BridgeManager.sendGameEvent(fake.getPlayerId(), "damage", data);
    }

    @SubscribeEvent
    public void onLivingDeath(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof AngelFakePlayer fake)) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("message", event.getSource().getLocalizedDeathMessage(fake).getString());
        BridgeManager.sendGameEvent(fake.getPlayerId(), "death", data);
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof AngelFakePlayer) {
            return;
        }
        BridgeManager.broadcastGameEvent("join", Map.of("player_name", event.getEntity().getName().getString()));
    }

    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof AngelFakePlayer) {
            return;
        }
        BridgeManager.broadcastGameEvent("leave", Map.of("player_name", event.getEntity().getName().getString()));
    }

    @SubscribeEvent
    public void onServerTickPost(ServerTickEvent.Post event) {
        tickCounter++;
        if (tickCounter % REPORT_INTERVAL_TICKS != 0) {
            return;
        }
        for (AngelFakePlayer fake : AvatarManager.all()) {
            String playerId = fake.getPlayerId();
            if (BridgeManager.findClient(playerId).map(c -> c.state() != AvatarBridgeClient.State.CONNECTED).orElse(true)) {
                continue;
            }
            long gameTime = fake.level().getGameTime();
            // 1. 运行态与完成态队列（消费式清空 done_task_q）
            Map<String, Object> runtimeState = fake.getCapabilitySet().exportRuntimeStateForModel(gameTime, true);
            BridgeManager.sendStateReport(playerId, "runtime", "periodic", runtimeState);

            // 2. 精简坐标与生命（保留 1 位小数，节省 token）
            Map<String, Object> pose = new LinkedHashMap<>();
            pose.put("x", round1(fake.getX()));
            pose.put("y", round1(fake.getY()));
            pose.put("z", round1(fake.getZ()));
            pose.put("yaw", round1(fake.getYRot()));
            pose.put("pitch", round1(fake.getXRot()));
            pose.put("dim", fake.level().dimension().identifier().toString());
            BridgeManager.sendStateReport(playerId, "pose", "periodic", pose);

            Map<String, Object> vitals = new LinkedHashMap<>();
            vitals.put("hp", round1(fake.getHealth()));
            vitals.put("max_hp", round1(fake.getMaxHealth()));
            vitals.put("food", fake.getFoodData().getFoodLevel());
            vitals.put("armor", fake.getArmorValue());
            if (fake.isUnderWater() || fake.getAirSupply() < fake.getMaxAirSupply()) {
                vitals.put("air", fake.getAirSupply());
                vitals.put("max_air", fake.getMaxAirSupply());
            }
            BridgeManager.sendStateReport(playerId, "vitals", "periodic", vitals);
        }
    }

    private static double round1(double val) {
        return Math.round(val * 10.0D) / 10.0D;
    }
}
