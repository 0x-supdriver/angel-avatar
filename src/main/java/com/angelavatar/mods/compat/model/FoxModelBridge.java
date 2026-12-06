package com.angelavatar.mods.compat.model;

import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.entity.AngelFakePlayer;
import com.angelavatar.mods.entity.FakeAvatarSpawner;
import com.micaftic.morpher.capability.ModelInfoCapability;
import com.micaftic.morpher.fakeplayer.FakePlayerAppearanceService;
import com.micaftic.morpher.model.ServerModelManager;
import com.micaftic.morpher.neoforge.NeoForgeCapabilityTypes;
import com.micaftic.morpher.network.NetworkHandler;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Fox Model Loader: Revival（{@code foxmodelloader}）可选兼容桥接实现。
 *
 * <p>类加载隔离：本类是整个模组唯一直接引用 {@code com.micaftic.morpher.*} 的位置，
 * 仅在 {@link ModelLoaderBridges} 确认已加载 {@code foxmodelloader} 时才会被实例化，
 * 未安装 Fox 时绝不会触发 {@link NoClassDefFoundError}。
 */
public final class FoxModelBridge implements ModelLoaderBridge {

    public static final String MOD_ID = "foxmodelloader";
    private static final Logger LOGGER = LogUtils.getLogger();

    @Override
    public String backendName() {
        return "Fox Model Loader: Revival";
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public List<String> listAvailableModels(MinecraftServer server) {
        List<String> ids = new ArrayList<>(ServerModelManager.getServerModelInfo().keySet());
        ids.sort(String::compareTo);
        return ids;
    }

    @Override
    public boolean applyModel(CommandSourceStack source, AngelFakePlayer fakePlayer, ModelEntry entry, String targetModel) {
        ServerPlayer actor = source.getPlayer();
        if (actor == null) {
            source.sendFailure(Component.literal("Fox Model Loader 后端下，该指令需由在线玩家执行。"));
            return false;
        }
        UUID targetUuid = UUIDUtil.createOfflinePlayerUUID(entry.playerId());
        if (fakePlayer != null) {
            ModelInfoCapability.get(fakePlayer).ifPresent(cap -> {
                cap.setMandatory(false);
                cap.setDisabled(false);
                cap.markDirty();
            });
        }
        boolean applied = FakePlayerAppearanceService.apply(actor, targetUuid, targetModel, "-");
        if (applied) {
            // 原地静默重建实体（不刷进出提示），确保客户端 Fox 渲染器立刻刷新为新模型
            FakeAvatarSpawner.silentRefreshInPlace(source.getServer(), entry.playerId(), targetModel);
        } else {
            FakeAvatarSpawner.silentRefreshInPlace(source.getServer(), entry.playerId(), "");
        }
        return applied;
    }

    @Override
    public void onInitialSpawn(AngelFakePlayer player, ModelEntry model) {
        try {
            String desired = model.ysmModelName();
            boolean hasValidModel = desired != null && !desired.isBlank()
                    && ServerModelManager.getModelDefinition(desired).isPresent();
            if (!hasValidModel) {
                ModelInfoCapability.get(player).ifPresent(cap -> {
                    cap.setDisabled(true);
                    cap.markDirty();
                });
            }
        } catch (Throwable ignored) {
            // 容忍离线单元测试或 Fox API 变动
        }
    }

    @Override
    public ModelSnapshot captureBeforeRespawn(AngelFakePlayer deadPlayer) {
        var oldCapOpt = ModelInfoCapability.get(deadPlayer);
        if (oldCapOpt.isEmpty()) {
            return ModelSnapshot.EMPTY;
        }
        var oldCap = oldCapOpt.get();
        return new ModelSnapshot(oldCap.getModelId(), oldCap.getSelectTexture(), oldCap.isDisabled());
    }

    @Override
    public void restoreAfterRespawn(MinecraftServer server, AngelFakePlayer fresh, ModelEntry model, ModelSnapshot snapshot) {
        if (snapshot != null && snapshot.disabled()) {
            ModelInfoCapability.get(fresh).ifPresent(cap -> {
                cap.setDisabled(true);
                cap.markDirty();
                fresh.syncData(NeoForgeCapabilityTypes.MODEL_INFO.get());
            });
            return;
        }
        if (snapshot != null && snapshot.modelId() != null && !snapshot.modelId().isBlank()) {
            final String keepModel = snapshot.modelId();
            final String keepTex = (snapshot.textureId() != null && !snapshot.textureId().isBlank())
                    ? snapshot.textureId()
                    : ServerModelManager.resolveTextureOrDefault(keepModel, "default");
            ModelInfoCapability.get(fresh).ifPresent(cap -> {
                cap.setModelAndTexture(keepModel, keepTex != null ? keepTex : "default");
                cap.setDisabled(false);
                cap.setMandatory(true);
                cap.markDirty();
                fresh.syncData(NeoForgeCapabilityTypes.MODEL_INFO.get());
                cap.createSyncMessage(fresh, true).ifPresent(NetworkHandler::sendToAll);
            });
            return;
        }
        onInitialSpawn(fresh, model);
    }

    @Override
    public void syncAfterSilentRefresh(MinecraftServer server, AngelFakePlayer fresh, String appliedModelId) {
        ModelInfoCapability.get(fresh).ifPresent(cap -> {
            if (appliedModelId != null && !appliedModelId.isBlank()) {
                String tex = ServerModelManager.resolveTextureOrDefault(appliedModelId, "default");
                cap.setModelAndTexture(appliedModelId, tex != null ? tex : "default");
                cap.setDisabled(false);
                cap.setMandatory(true);
            } else {
                cap.setDisabled(true);
            }
            cap.markDirty();
            fresh.syncData(NeoForgeCapabilityTypes.MODEL_INFO.get());
            cap.createSyncMessage(fresh, true).ifPresent(NetworkHandler::sendToAll);
        });
    }

    @Override
    public boolean playEmote(AngelFakePlayer player, String animName) {
        if (player == null || animName == null || animName.isBlank()) {
            return false;
        }
        try {
            ModelInfoCapability cap = player.getData(NeoForgeCapabilityTypes.MODEL_INFO);
            cap.playAnimation(player, animName);
            cap.markDirty();
            return true;
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("调用 Fox 播放动画 {} 失败：{}", animName, e.toString());
            return false;
        }
    }

    @Override
    public void stopEmote(AngelFakePlayer player) {
        if (player == null) {
            return;
        }
        try {
            ModelInfoCapability cap = player.getData(NeoForgeCapabilityTypes.MODEL_INFO);
            cap.stopAnimation(player);
            cap.markDirty();
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("调用 Fox 停止动画失败：{}", e.toString());
        }
    }
}
