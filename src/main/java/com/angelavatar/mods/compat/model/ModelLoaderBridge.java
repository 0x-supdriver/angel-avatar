package com.angelavatar.mods.compat.model;

import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.entity.AngelFakePlayer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;

import java.util.List;

/**
 * 可选 3D 模型加载器软桥接抽象。
 *
 * <p>核心原则：模型渲染属于可选视觉增强能力；未安装任何 3D 模型加载器时，
 * 模组通过 {@link NoopModelBridge} 优雅降级为 2D 皮肤 / 内置兜底皮肤，绝不触发类加载失败。
 *
 * <p>优先级：{@code yes_steve_model}（主推正统 YSM） → {@code foxmodelloader}（可选向后兼容） → 无加载器降级。
 */
public interface ModelLoaderBridge {

    /** 返回当前生效的模型加载器名称，用于指令提示与日志。 */
    String backendName();

    /** 是否实际接入了可用的 3D 模型加载器。 */
    boolean isAvailable();

    /** 列出服务端当前可用的模型 ID（升序）。 */
    List<String> listAvailableModels(MinecraftServer server);

    /**
     * 通过 {@code /angela set <player_id> apply_model [model_name]} 应用模型。
     *
     * @return 是否应用成功
     */
    boolean applyModel(CommandSourceStack source, AngelFakePlayer fakePlayer, ModelEntry entry, String targetModel);

    /** 假人首次生成上线时的模型初始化或默认覆盖降级处理。 */
    void onInitialSpawn(AngelFakePlayer player, ModelEntry model);

    /** 假人死亡重建前捕获当前模型状态。 */
    ModelSnapshot captureBeforeRespawn(AngelFakePlayer deadPlayer);

    /** 假人死亡重建后恢复模型状态。 */
    void restoreAfterRespawn(MinecraftServer server, AngelFakePlayer fresh, ModelEntry model, ModelSnapshot snapshot);

    /** 原地静默刷新假人实体后同步目标模型。 */
    void syncAfterSilentRefresh(MinecraftServer server, AngelFakePlayer fresh, String appliedModelId);

    /** 触发假人表情/动画（不支持或未加载时返回 false）。 */
    boolean playEmote(AngelFakePlayer player, String animName);

    /** 停止假人当前表情/动画。 */
    void stopEmote(AngelFakePlayer player);

    /** 跨实体重建传递的模型快照。 */
    record ModelSnapshot(String modelId, String textureId, boolean disabled) {
        public static final ModelSnapshot EMPTY = new ModelSnapshot(null, null, false);
    }
}
