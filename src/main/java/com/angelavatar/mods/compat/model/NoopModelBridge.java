package com.angelavatar.mods.compat.model;

import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.entity.AngelFakePlayer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;

import java.util.List;

/**
 * 未安装任何 3D 模型加载器时的零依赖兜底实现。
 * 假人自动使用 {@code 2d_skin_id} 对应的 Minecraft 2D 皮肤或内置兜底皮肤。
 */
public final class NoopModelBridge implements ModelLoaderBridge {

    public static final NoopModelBridge INSTANCE = new NoopModelBridge();

    private NoopModelBridge() {
    }

    @Override
    public String backendName() {
        return "None (2D Skin Fallback)";
    }

    @Override
    public boolean isAvailable() {
        return false;
    }

    @Override
    public List<String> listAvailableModels(MinecraftServer server) {
        return List.of();
    }

    @Override
    public boolean applyModel(CommandSourceStack source, AngelFakePlayer fakePlayer, ModelEntry entry, String targetModel) {
        return false;
    }

    @Override
    public void onInitialSpawn(AngelFakePlayer player, ModelEntry model) {
        // 无需处理，直接渲染 2D 皮肤
    }

    @Override
    public ModelSnapshot captureBeforeRespawn(AngelFakePlayer deadPlayer) {
        return ModelSnapshot.EMPTY;
    }

    @Override
    public void restoreAfterRespawn(MinecraftServer server, AngelFakePlayer fresh, ModelEntry model, ModelSnapshot snapshot) {
        // 无需处理
    }

    @Override
    public void syncAfterSilentRefresh(MinecraftServer server, AngelFakePlayer fresh, String appliedModelId) {
        // 无需处理
    }

    @Override
    public boolean playEmote(AngelFakePlayer player, String animName) {
        return false;
    }

    @Override
    public void stopEmote(AngelFakePlayer player) {
        // 无需处理
    }
}
