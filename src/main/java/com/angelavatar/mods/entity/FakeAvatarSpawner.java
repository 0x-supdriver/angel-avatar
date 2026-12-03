package com.angelavatar.mods.entity;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.slf4j.Logger;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;

import net.minecraft.core.UUIDUtil;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import com.angelavatar.mods.config.ModelEntry;

/** 按配置在主世界出生点生成假玩家，并按需拉取 2D 皮肤。 */
public final class FakeAvatarSpawner {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 2D 皮肤账号解析超时；超时按内置占位皮肤处理，不阻断假人生成。 */
    private static final long SKIN_FETCH_TIMEOUT_SECONDS = 10L;

    private static final ThreadLocal<Boolean> SUPPRESS_JOIN_BROADCAST = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private FakeAvatarSpawner() {
    }

    public static boolean isSuppressingJoinBroadcast() {
        return Boolean.TRUE.equals(SUPPRESS_JOIN_BROADCAST.get());
    }

    public static void spawn(MinecraftServer server, List<ModelEntry> models, int healthLimit) {
        ServerLevel overworld = server.overworld();
        var homePos = overworld.getRespawnData().pos();
        Vec3 home = new Vec3(homePos.getX() + 0.5D, homePos.getY(), homePos.getZ() + 0.5D);

        for (ModelEntry model : models) {
            spawnSingle(server, model, healthLimit);
        }
    }

    public static boolean spawnSingle(MinecraftServer server, ModelEntry model, int healthLimit) {
        if (AvatarManager.findByPlayerId(model.playerId()).isPresent()) {
            return false;
        }
        ServerLevel overworld = server.overworld();
        var homePos = overworld.getRespawnData().pos();
        Vec3 home = new Vec3(homePos.getX() + 0.5D, homePos.getY(), homePos.getZ() + 0.5D);
        UUID uuid = UUIDUtil.createOfflinePlayerUUID(model.playerId());
        if (model.skinId().isEmpty()) {
            GameProfile profile = createTaggedProfile(uuid, model.playerId());
            server.execute(() -> place(server, overworld, home, model, profile, healthLimit));
        } else {
            CompletableFuture.supplyAsync(() -> resolveSkin(server, model, uuid))
                    .orTimeout(SKIN_FETCH_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
                    .handle((profile, error) -> {
                        if (error != null) {
                            LOGGER.warn("拉取账号 {} 的皮肤超时或失败，假人 {} 改用内置占位皮肤。",
                                    model.skinId(), model.displayName());
                            return createTaggedProfile(uuid, model.playerId());
                        }
                        return profile;
                    })
                    .thenAcceptAsync(profile -> place(server, overworld, home, model, profile, healthLimit), server);
        }
        return true;
    }

    public static boolean despawn(MinecraftServer server, String playerId) {
        var opt = AvatarManager.findByPlayerId(playerId);
        if (opt.isEmpty()) {
            return false;
        }
        AngelFakePlayer player = opt.get();
        AvatarStateStore.savePose(server, player);
        player.getCapabilitySet().runtime().stopAll(player.getCapabilitySet(), player.createRuntimeContext());
        AvatarManager.unregister(playerId);
        server.getPlayerList().remove(player);
        LOGGER.info("假人 {}（player_id={}）已下线并保存原地坐标。", player.getDisplayName().getString(), playerId);
        return true;
    }

    /**
     * 死亡后的真正实体级复活：移除旧死亡实体并生成全新 {@code entityId} 的假人实例，
     * 保证客户端完整收到移除与重生包，彻底避免假人复活后无法被再次攻击的客户端状态脱同步。
     */
    public static void respawnAfterDeath(
            MinecraftServer server,
            AngelFakePlayer deadPlayer,
            Vec3 home,
            List<net.minecraft.world.item.ItemStack> restoredInventory
    ) {
        String playerId = deadPlayer.getPlayerId();
        var model = com.angelavatar.mods.config.AvatarConfig.findByPlayerId(playerId);
        if (model == null) {
            return;
        }
        GameProfile profile = deadPlayer.getGameProfile();
        AvatarManager.unregister(playerId);
        server.getPlayerList().remove(deadPlayer);

        int healthLimit = com.angelavatar.mods.config.AvatarConfig.settings.healthLimit();
        ServerLevel overworld = server.overworld();
        AngelFakePlayer fresh = new AngelFakePlayer(server, overworld, profile,
                createFullSkinClientInfo(), model.playerId(), model.displayName());
        fresh.setHome(home);

        FakeClientConnection fakeConn = new FakeClientConnection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        fakeConn.bindOwner(fresh);
        SUPPRESS_JOIN_BROADCAST.set(Boolean.TRUE);
        try {
            server.getPlayerList()
                    .placeNewPlayer(fakeConn, fresh, CommonListenerCookie.createInitial(profile, false));
        } finally {
            SUPPRESS_JOIN_BROADCAST.set(Boolean.FALSE);
        }

        fresh.snapTo(home.x, home.y, home.z);
        fresh.setGameMode(GameType.SURVIVAL);
        fresh.setInvulnerable(com.angelavatar.mods.config.AvatarConfig.settings.invulnerable());
        fresh.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(healthLimit);
        fresh.setHealth(healthLimit);
        fresh.getFoodData().setFoodLevel(20);
        fresh.getFoodData().setSaturation(5.0F);
        fresh.setAirSupply(fresh.getMaxAirSupply());
        if (restoredInventory != null) {
            var inv = fresh.getInventory();
            for (int i = 0; i < Math.min(restoredInventory.size(), inv.getContainerSize()); i++) {
                inv.setItem(i, restoredInventory.get(i));
            }
        }
        cleanupLegacyNametagTeam(server);
        applyFoxDefaultFallback(fresh, model);
        AvatarManager.register(fresh);
        LOGGER.info("假人 {}（player_id={}）已以新实体(id={})在出生点复活。",
                model.displayName(), playerId, fresh.getId());
    }

    /** 按 Minecraft ID 拉取对应账号的皮肤属性，写入假人 GameProfile（同时打上 angelavatar_fake 标记供客户端内置皮肤兜底识别）。 */
    private static GameProfile resolveSkin(MinecraftServer server, ModelEntry model, UUID uuid) {
        var builder = com.google.common.collect.ImmutableMultimap.<String, com.mojang.authlib.properties.Property>builder();
        builder.put("angelavatar_fake", new com.mojang.authlib.properties.Property("angelavatar_fake", "1"));
        var resolved = server.services().profileResolver().fetchByName(model.skinId());
        if (resolved.isPresent()) {
            builder.putAll(resolved.get().properties());
            LOGGER.info("已为假人 {} 应用账号 {} 的皮肤。", model.displayName(), model.skinId());
        } else {
            LOGGER.warn("无法拉取账号 {} 的皮肤，假人 {} 改用内置占位皮肤。", model.skinId(), model.displayName());
        }
        return new GameProfile(uuid, model.playerId(), new com.mojang.authlib.properties.PropertyMap(builder.build()));
    }

    private static GameProfile createTaggedProfile(UUID uuid, String playerId) {
        var builder = com.google.common.collect.ImmutableMultimap.<String, com.mojang.authlib.properties.Property>builder();
        builder.put("angelavatar_fake", new com.mojang.authlib.properties.Property("angelavatar_fake", "1"));
        return new GameProfile(uuid, playerId, new com.mojang.authlib.properties.PropertyMap(builder.build()));
    }

    private static void place(MinecraftServer server, ServerLevel overworld, Vec3 home,
                              ModelEntry model, GameProfile profile, int healthLimit) {
        if (AvatarManager.findByPlayerId(model.playerId()).isPresent()) {
            return;
        }
        AngelFakePlayer player = new AngelFakePlayer(server, overworld, profile,
                createFullSkinClientInfo(), model.playerId(), model.displayName());
        player.setHome(home);

        FakeClientConnection fakeConn = new FakeClientConnection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        fakeConn.bindOwner(player);
        server.getPlayerList()
                .placeNewPlayer(fakeConn, player,
                        CommonListenerCookie.createInitial(profile, false));

        var savedOpt = AvatarStateStore.loadPose(server, model.playerId());
        if (savedOpt.isPresent()) {
            AvatarStateStore.SavedPose saved = savedOpt.get();
            ServerLevel targetLevel = overworld;
            for (ServerLevel lvl : server.getAllLevels()) {
                if (lvl.dimension().identifier().toString().equals(saved.dim())) {
                    targetLevel = lvl;
                    break;
                }
            }
            if (targetLevel != overworld) {
                player.teleportTo(targetLevel, saved.x(), saved.y(), saved.z(), java.util.Set.of(), saved.yaw(), saved.pitch(), false);
            } else {
                player.snapTo(saved.x(), saved.y(), saved.z(), saved.yaw(), saved.pitch());
            }
        } else {
            player.snapTo(home.x, home.y, home.z);
        }
        player.setGameMode(GameType.SURVIVAL);
        player.setInvulnerable(com.angelavatar.mods.config.AvatarConfig.settings.invulnerable());
        player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(healthLimit);
        player.setHealth(healthLimit);
        cleanupLegacyNametagTeam(server);
        applyFoxDefaultFallback(player, model);
        AvatarManager.register(player);

        LOGGER.info("已生成假人 {}（player_id={}）于 ({}, {}, {})",
                model.displayName(), model.playerId(),
                Math.round(player.getX() * 10.0D) / 10.0D,
                Math.round(player.getY() * 10.0D) / 10.0D,
                Math.round(player.getZ() * 10.0D) / 10.0D);
    }

    /**
     * 若配置的 {@code ysm_model_name} 为空或服务端 Fox 模型库中不存在，则关闭 Fox 默认模型覆盖，
     * 使底层 2D 皮肤 / 内置问号人皮肤降级能够真正生效。
     */
    private static void applyFoxDefaultFallback(AngelFakePlayer player, ModelEntry model) {
        try {
            String desired = model.ysmModelName();
            boolean hasValidModel = desired != null && !desired.isBlank()
                    && com.micaftic.morpher.model.ServerModelManager.getModelDefinition(desired).isPresent();
            if (!hasValidModel) {
                com.micaftic.morpher.capability.ModelInfoCapability.get(player).ifPresent(cap -> {
                    cap.setDisabled(true);
                    cap.markDirty();
                });
            }
        } catch (Throwable ignored) {
            // 容忍离线单元测试或 Fox API 变动
        }
    }

    /** 构造开启全部 7 处皮肤外层（0x7F：帽子/外套/袖子/裤腿/披风）的客户端信息，确保 2D 皮肤第二层正常渲染。 */
    private static ClientInformation createFullSkinClientInfo() {
        return new ClientInformation(
                "zh_cn",
                8,
                net.minecraft.world.entity.player.ChatVisiblity.FULL,
                true,
                0x7F,
                net.minecraft.world.entity.player.Player.DEFAULT_MAIN_HAND,
                false,
                true,
                net.minecraft.server.level.ParticleStatus.ALL
        );
    }

    /** 清理旧版方案 A 遗留的隐藏名牌记分板队伍（改用客户端方案 B 显示中文名牌）。 */
    private static void cleanupLegacyNametagTeam(MinecraftServer server) {
        var scoreboard = server.getScoreboard();
        var team = scoreboard.getPlayerTeam("angelavatar_hide_name");
        if (team != null) {
            scoreboard.removePlayerTeam(team);
        }
    }
}
