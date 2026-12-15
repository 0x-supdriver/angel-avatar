package com.angelavatar.mods.entity;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;

import com.angelavatar.mods.AngelAvatarMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;

/**
 * 假人原地上下线位置与个人床/重生锚复活点持久化存储（{@code <world>/angelavatar/avatars.json}）。
 */
public final class AvatarStateStore {

    private static final Logger LOGGER = AngelAvatarMod.LOGGER;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type MAP_TYPE = new TypeToken<Map<String, SavedPose>>() {
    }.getType();

    public record SavedPose(
            String dim,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String respawnDim,
            Integer respawnX,
            Integer respawnY,
            Integer respawnZ,
            Float respawnYaw,
            Float respawnPitch,
            Boolean respawnForced
    ) {
        public static SavedPose fromPlayer(AngelFakePlayer player) {
            ServerPlayer.RespawnConfig rc = player.getRespawnConfig();
            String rDim = null;
            Integer rx = null;
            Integer ry = null;
            Integer rz = null;
            Float rYaw = null;
            Float rPitch = null;
            Boolean rForced = null;
            if (rc != null && rc.respawnData() != null && rc.respawnData().globalPos() != null) {
                GlobalPos gp = rc.respawnData().globalPos();
                rDim = gp.dimension().identifier().toString();
                rx = gp.pos().getX();
                ry = gp.pos().getY();
                rz = gp.pos().getZ();
                rYaw = rc.respawnData().yaw();
                rPitch = rc.respawnData().pitch();
                rForced = rc.forced();
            }
            return new SavedPose(
                    player.level().dimension().identifier().toString(),
                    player.getX(),
                    player.getY(),
                    player.getZ(),
                    player.getYRot(),
                    player.getXRot(),
                    rDim, rx, ry, rz, rYaw, rPitch, rForced
            );
        }

        public boolean hasRespawnPoint() {
            return respawnDim != null && !respawnDim.isBlank()
                    && respawnX != null && respawnY != null && respawnZ != null;
        }
    }

    private AvatarStateStore() {
    }

    public static Optional<SavedPose> loadPose(MinecraftServer server, String playerId) {
        Map<String, SavedPose> all = loadAll(stateFile(server));
        return Optional.ofNullable(all.get(playerId));
    }

    public static boolean savePose(MinecraftServer server, AngelFakePlayer player) {
        if (server == null || player == null) {
            return true;
        }
        Path file = stateFile(server);
        Map<String, SavedPose> all = loadAll(file);
        all.put(player.getPlayerId(), SavedPose.fromPlayer(player));
        return writeAll(file, all);
    }

    public static void saveAllOnline(MinecraftServer server) {
        if (server == null) {
            return;
        }
        Path file = stateFile(server);
        Map<String, SavedPose> all = loadAll(file);
        for (AngelFakePlayer player : AvatarManager.all()) {
            all.put(player.getPlayerId(), SavedPose.fromPlayer(player));
        }
        writeAll(file, all);
    }

    /** 若持久化记录中包含个人床/重生锚复活点，则恢复到假人实体上。 */
    public static void restoreRespawnConfig(MinecraftServer server, AngelFakePlayer player, SavedPose saved) {
        if (server == null || player == null || saved == null || !saved.hasRespawnPoint()) {
            return;
        }
        ServerLevel targetLevel = null;
        for (ServerLevel lvl : server.getAllLevels()) {
            if (lvl.dimension().identifier().toString().equals(saved.respawnDim())) {
                targetLevel = lvl;
                break;
            }
        }
        if (targetLevel == null) {
            return;
        }
        GlobalPos gp = GlobalPos.of(targetLevel.dimension(),
                new BlockPos(saved.respawnX(), saved.respawnY(), saved.respawnZ()));
        float yaw = saved.respawnYaw() != null ? saved.respawnYaw() : 0.0F;
        float pitch = saved.respawnPitch() != null ? saved.respawnPitch() : 0.0F;
        boolean forced = Boolean.TRUE.equals(saved.respawnForced());
        LevelData.RespawnData data = new LevelData.RespawnData(gp, yaw, pitch);
        player.setRespawnPosition(new ServerPlayer.RespawnConfig(data, forced), false);
    }

    private static Path stateFile(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("angelavatar").resolve("avatars.json");
    }

    private static Map<String, SavedPose> loadAll(Path file) {
        if (!Files.isRegularFile(file)) {
            return new LinkedHashMap<>();
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Map<String, SavedPose> parsed = GSON.fromJson(json, MAP_TYPE);
            return parsed != null ? new LinkedHashMap<>(parsed) : new LinkedHashMap<>();
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("读取假人位置持久化文件失败：{}", e.toString());
            return new LinkedHashMap<>();
        }
    }

    private static boolean writeAll(Path file, Map<String, SavedPose> all) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, GSON.toJson(all), StandardCharsets.UTF_8);
            return true;
        } catch (IOException e) {
            LOGGER.warn("保存假人位置持久化文件失败：{}", e.toString());
            return false;
        }
    }
}
