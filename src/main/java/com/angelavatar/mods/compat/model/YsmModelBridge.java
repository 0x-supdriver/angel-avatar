package com.angelavatar.mods.compat.model;

import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * 正统 Yes Steve Model（{@code yes_steve_model}）软桥接实现。
 *
 * <p>零编译期硬依赖：不直接 import 闭源 YSM 内部类，而是通过服务端 {@code /ysm} 指令分发与目录扫描集成，
 * 具备极强的跨小版本兼容性；同时记录每个假人最近应用的模型，便于死亡实体重建后自动继承。
 */
public final class YsmModelBridge implements ModelLoaderBridge {

    public static final String MOD_ID = "yes_steve_model";
    private static final Logger LOGGER = LogUtils.getLogger();

    /** 记录各 player_id 当前已应用的 YSM 模型 ID，用于死亡重建或静默刷新后自动恢复。 */
    private final Map<String, String> appliedModels = new ConcurrentHashMap<>();

    @Override
    public String backendName() {
        return "Yes Steve Model";
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public List<String> listAvailableModels(MinecraftServer server) {
        if (server == null) {
            return List.of();
        }
        Set<String> names = new TreeSet<>();
        Path root = server.getServerDirectory().resolve("config").resolve("yes_steve_model");
        for (String sub : List.of("custom", "auth", "default")) {
            scanModelDir(root.resolve(sub), names);
        }
        return new ArrayList<>(names);
    }

    @Override
    public boolean applyModel(CommandSourceStack source, AngelFakePlayer fakePlayer, ModelEntry entry, String targetModel) {
        if (source == null || entry == null || targetModel == null || targetModel.isBlank()) {
            return false;
        }
        MinecraftServer server = source.getServer();
        String playerId = entry.playerId();
        String modelId = targetModel.trim();
        boolean ok = dispatchYsmModelSet(server, playerId, modelId);
        if (ok) {
            appliedModels.put(playerId, modelId);
        }
        return ok;
    }

    @Override
    public void onInitialSpawn(AngelFakePlayer player, ModelEntry model) {
        if (player == null || model == null) {
            return;
        }
        String desired = model.ysmModelName();
        if (desired == null || desired.isBlank()) {
            return;
        }
        MinecraftServer server = player.level().getServer();
        if (server == null) {
            return;
        }
        String trimmed = desired.trim();
        if (dispatchYsmModelSet(server, player.getPlayerId(), trimmed)) {
            appliedModels.put(player.getPlayerId(), trimmed);
        }
    }

    @Override
    public ModelSnapshot captureBeforeRespawn(AngelFakePlayer deadPlayer) {
        if (deadPlayer == null) {
            return ModelSnapshot.EMPTY;
        }
        String current = appliedModels.get(deadPlayer.getPlayerId());
        if (current != null && !current.isBlank()) {
            return new ModelSnapshot(current, "-", false);
        }
        return ModelSnapshot.EMPTY;
    }

    @Override
    public void restoreAfterRespawn(MinecraftServer server, AngelFakePlayer fresh, ModelEntry model, ModelSnapshot snapshot) {
        if (server == null || fresh == null) {
            return;
        }
        String keepModel = (snapshot != null && !snapshot.disabled()
                && snapshot.modelId() != null && !snapshot.modelId().isBlank())
                ? snapshot.modelId()
                : (model != null ? model.ysmModelName() : null);
        if (keepModel != null && !keepModel.isBlank()) {
            String trimmed = keepModel.trim();
            if (dispatchYsmModelSet(server, fresh.getPlayerId(), trimmed)) {
                appliedModels.put(fresh.getPlayerId(), trimmed);
            }
        }
    }

    @Override
    public void syncAfterSilentRefresh(MinecraftServer server, AngelFakePlayer fresh, String appliedModelId) {
        if (server == null || fresh == null) {
            return;
        }
        if (appliedModelId != null && !appliedModelId.isBlank()) {
            String trimmed = appliedModelId.trim();
            if (dispatchYsmModelSet(server, fresh.getPlayerId(), trimmed)) {
                appliedModels.put(fresh.getPlayerId(), trimmed);
            }
        } else {
            appliedModels.remove(fresh.getPlayerId());
        }
    }

    @Override
    public boolean playEmote(AngelFakePlayer player, String animName) {
        if (player == null || animName == null || animName.isBlank()) {
            return false;
        }
        MinecraftServer server = player.level().getServer();
        if (server == null) {
            return false;
        }
        var ysmNode = server.getCommands().getDispatcher().getRoot().getChild("ysm");
        if (ysmNode == null || ysmNode.getChild("play") == null) {
            LOGGER.debug("当前 YSM 版本未暴露 /ysm play 服务端指令，跳过播放动画: {}", animName);
            return false;
        }
        String cmd = "ysm play " + player.getPlayerId() + " " + formatArg(animName.trim());
        // P20：用假人自己的命令源（权限 0）而不是 server level 4 源，避免越权执行
        return executePlayerCommand(player, cmd);
    }

    @Override
    public void stopEmote(AngelFakePlayer player) {
        if (player == null) {
            return;
        }
        MinecraftServer server = player.level().getServer();
        if (server == null) {
            return;
        }
        var ysmNode = server.getCommands().getDispatcher().getRoot().getChild("ysm");
        if (ysmNode != null && ysmNode.getChild("play") != null) {
            executePlayerCommand(player, "ysm play " + player.getPlayerId() + " stop");
        }
    }

    private boolean dispatchYsmModelSet(MinecraftServer server, String playerId, String modelId) {
        if (server == null || playerId == null || playerId.isBlank() || modelId == null || modelId.isBlank()) {
            return false;
        }
        // YSM 管理员换模标准指令：/ysm model set <player> <model_id> <texture_id> [ignore_auth]
        String cmd = "ysm model set " + playerId + " " + formatArg(modelId) + " - true";
        return executeServerCommand(server, cmd);
    }

    /**
     * P20：以假人自身命令源执行指令（非 level 4），并且"返回值 0 不等于失败"——
     * 很多表情/动画指令成功时也返回 0，只有执行异常才算失败。
     */
    private boolean executePlayerCommand(AngelFakePlayer player, String commandNoSlash) {
        try {
            CommandSourceStack stack = player.createCommandSourceStack().withSuppressedOutput();
            player.level().getServer().getCommands().getDispatcher().execute(commandNoSlash, stack);
            return true;
        } catch (Exception e) {
            LOGGER.warn("以假人命令源执行 [/{}] 失败：{}", commandNoSlash, e.getMessage());
            return false;
        }
    }

    private boolean executeServerCommand(MinecraftServer server, String commandNoSlash) {
        try {
            CommandSourceStack stack = server.createCommandSourceStack().withSuppressedOutput();
            int res = server.getCommands().getDispatcher().execute(commandNoSlash, stack);
            return res > 0;
        } catch (Exception e) {
            LOGGER.warn("执行 YSM 指令 [/{}] 失败：{}", commandNoSlash, e.getMessage());
            return false;
        }
    }

    /**
     * P20：参数一律加引号并转义 {@code \} 与 {@code "}，不再"只有含空格才加引号"（否则特殊字符可夹带参数）。
     */
    private static String formatArg(String value) {
        if (value == null) {
            return "\"\"";
        }
        String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"");
        return "\"" + escaped + "\"";
    }

    private static void scanModelDir(Path dir, Set<String> out) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            stream.forEach(path -> {
                String fileName = path.getFileName().toString();
                if (fileName.startsWith(".")) {
                    return;
                }
                if (Files.isDirectory(path)) {
                    out.add(fileName);
                } else if (fileName.endsWith(".ysm")) {
                    String base = fileName.substring(0, fileName.length() - 4);
                    if (!base.isBlank()) {
                        out.add(base);
                    }
                }
            });
        } catch (IOException ignored) {
            // 忽略单个目录读取异常
        }
    }
}
