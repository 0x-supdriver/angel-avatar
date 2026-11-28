package com.angelavatar.mods.entity;

import java.util.List;
import java.util.UUID;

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

/** 按配置在主世界出生点生成假玩家。 */
public final class FakeAvatarSpawner {

    private static final Logger LOGGER = LogUtils.getLogger();

    private FakeAvatarSpawner() {
    }

    public static void spawn(MinecraftServer server, List<ModelEntry> models, int healthLimit) {
        ServerLevel overworld = server.overworld();
        var homePos = overworld.getRespawnData().pos();
        Vec3 home = new Vec3(homePos.getX() + 0.5D, homePos.getY(), homePos.getZ() + 0.5D);

        for (ModelEntry model : models) {
            UUID uuid = UUIDUtil.createOfflinePlayerUUID(model.playerId());
            GameProfile profile = new GameProfile(uuid, model.displayName());

            AngelFakePlayer player = new AngelFakePlayer(server, overworld, profile, ClientInformation.createDefault());
            player.setHome(home);

            server.getPlayerList()
                    .placeNewPlayer(new FakeClientConnection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND), player,
                            CommonListenerCookie.createInitial(profile, false));

            player.snapTo(home.x, home.y, home.z);
            player.setGameMode(GameType.SURVIVAL);
            player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(healthLimit);
            player.setHealth(healthLimit);

            LOGGER.info("已生成假人 {}（player_id={}）于 {}", model.displayName(), model.playerId(), homePos);
        }
    }
}
