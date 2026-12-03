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

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * 假人原地上下线位置持久化存储（{@code <world>/angelavatar/avatars.json}）。
 */
public final class AvatarStateStore {

    private static final Logger LOGGER = AngelAvatarMod.LOGGER;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type MAP_TYPE = new TypeToken<Map<String, SavedPose>>() {
    }.getType();

    public record SavedPose(String dim, double x, double y, double z, float yaw, float pitch) {
    }

    private AvatarStateStore() {
    }

    public static Optional<SavedPose> loadPose(MinecraftServer server, String playerId) {
        Map<String, SavedPose> all = loadAll(stateFile(server));
        return Optional.ofNullable(all.get(playerId));
    }

    public static void savePose(MinecraftServer server, AngelFakePlayer player) {
        if (server == null || player == null) {
            return;
        }
        Path file = stateFile(server);
        Map<String, SavedPose> all = loadAll(file);
        all.put(player.getPlayerId(), new SavedPose(
                player.level().dimension().identifier().toString(),
                player.getX(),
                player.getY(),
                player.getZ(),
                player.getYRot(),
                player.getXRot()
        ));
        writeAll(file, all);
    }

    public static void saveAllOnline(MinecraftServer server) {
        if (server == null) {
            return;
        }
        Path file = stateFile(server);
        Map<String, SavedPose> all = loadAll(file);
        for (AngelFakePlayer player : AvatarManager.all()) {
            all.put(player.getPlayerId(), new SavedPose(
                    player.level().dimension().identifier().toString(),
                    player.getX(),
                    player.getY(),
                    player.getZ(),
                    player.getYRot(),
                    player.getXRot()
            ));
        }
        writeAll(file, all);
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

    private static void writeAll(Path file, Map<String, SavedPose> all) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, GSON.toJson(all), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("保存假人位置持久化文件失败：{}", e.toString());
        }
    }
}
