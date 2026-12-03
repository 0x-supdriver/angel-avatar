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

    private FakeAvatarSpawner() {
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
            GameProfile profile = new GameProfile(uuid, model.playerId());
            server.execute(() -> place(server, overworld, home, model, profile, healthLimit));
        } else {
            CompletableFuture.supplyAsync(() -> resolveSkin(server, model, uuid))
                    .orTimeout(SKIN_FETCH_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
                    .handle((profile, error) -> {
                        if (error != null) {
                            LOGGER.warn("拉取账号 {} 的皮肤超时或失败，假人 {} 改用内置占位皮肤。",
                                    model.skinId(), model.displayName());
                            return new GameProfile(uuid, model.playerId());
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
        player.discardNametagDisplay();
        AvatarManager.unregister(playerId);
        server.getPlayerList().remove(player);
        LOGGER.info("假人 {}（player_id={}）已下线并保存原地坐标。", player.getDisplayName().getString(), playerId);
        return true;
    }

    /** 按 Minecraft ID 拉取对应账号的皮肤属性，写入假人 GameProfile。 */
    private static GameProfile resolveSkin(MinecraftServer server, ModelEntry model, UUID uuid) {
        GameProfile profile = new GameProfile(uuid, model.playerId());
        var resolved = server.services().profileResolver().fetchByName(model.skinId());
        if (resolved.isPresent()) {
            profile.properties().putAll(resolved.get().properties());
            LOGGER.info("已为假人 {} 应用账号 {} 的皮肤。", model.displayName(), model.skinId());
        } else {
            LOGGER.warn("无法拉取账号 {} 的皮肤，假人 {} 改用内置占位皮肤。", model.skinId(), model.displayName());
        }
        return profile;
    }

    private static void place(MinecraftServer server, ServerLevel overworld, Vec3 home,
                              ModelEntry model, GameProfile profile, int healthLimit) {
        if (AvatarManager.findByPlayerId(model.playerId()).isPresent()) {
            return;
        }
        AngelFakePlayer player = new AngelFakePlayer(server, overworld, profile,
                ClientInformation.createDefault(), model.playerId(), model.displayName());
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
        hideVanillaNametag(server, player);
        player.attachNametagDisplay();
        AvatarManager.register(player);

        LOGGER.info("已生成假人 {}（player_id={}）于 ({}, {}, {})",
                model.displayName(), model.playerId(),
                Math.round(player.getX() * 10.0D) / 10.0D,
                Math.round(player.getY() * 10.0D) / 10.0D,
                Math.round(player.getZ() * 10.0D) / 10.0D);
    }

    /** 将假人加入隐藏名牌的记分板队伍，避免原版英文 player_id 名牌与中文 TextDisplay 重叠。 */
    private static void hideVanillaNametag(MinecraftServer server, AngelFakePlayer player) {
        var scoreboard = server.getScoreboard();
        var team = scoreboard.getPlayerTeam("angelavatar_hide_name");
        if (team == null) {
            team = scoreboard.addPlayerTeam("angelavatar_hide_name");
        }
        team.setNameTagVisibility(net.minecraft.world.scores.Team.Visibility.NEVER);
        scoreboard.addPlayerToTeam(player.getScoreboardName(), team);
    }
}
