package com.angelavatar.mods.compat.model;

import com.mojang.logging.LogUtils;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;

/**
 * 可选 3D 模型加载器桥接入口（按优先级懒解析并隔离第三方类加载）。
 *
 * <p>解析顺序：
 * <ol>
 *   <li>{@code yes_steve_model}（正统 Yes Steve Model，主推）</li>
 *   <li>{@code foxmodelloader}（Fox Model Loader: Revival，可选向后兼容）</li>
 *   <li>{@link NoopModelBridge}（未安装模型加载器，自动降级为 2D 皮肤 / 内置兜底皮肤）</li>
 * </ol>
 */
public final class ModelLoaderBridges {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile ModelLoaderBridge cached;

    private ModelLoaderBridges() {
    }

    /** 获取当前环境生效的模型加载器桥接实例（线程安全、永不返回 null）。 */
    public static ModelLoaderBridge active() {
        ModelLoaderBridge bridge = cached;
        if (bridge != null) {
            return bridge;
        }
        synchronized (ModelLoaderBridges.class) {
            if (cached != null) {
                return cached;
            }
            cached = resolveBridge();
            LOGGER.info("AngelAvatar 模型加载器桥接已初始化：{}", cached.backendName());
            return cached;
        }
    }

    private static ModelLoaderBridge resolveBridge() {
        if (isModLoaded(YsmModelBridge.MOD_ID)) {
            return new YsmModelBridge();
        }
        if (isModLoaded(FoxModelBridge.MOD_ID)) {
            try {
                // 通过反射延迟加载 FoxModelBridge，确保无 Fox 时不会在类校验阶段触发 LinkageError
                return (ModelLoaderBridge) Class.forName("com.angelavatar.mods.compat.model.FoxModelBridge")
                        .getDeclaredConstructor()
                        .newInstance();
            } catch (Throwable t) {
                LOGGER.warn("检测到 foxmodelloader 但初始化 FoxModelBridge 失败，已降级为 2D 皮肤：{}", t.toString());
            }
        }
        return NoopModelBridge.INSTANCE;
    }

    private static boolean isModLoaded(String modId) {
        try {
            ModList modList = ModList.get();
            return modList != null && modList.isLoaded(modId);
        } catch (Throwable ignored) {
            // 离线单元测试环境无 ModList 时安全降级
            return false;
        }
    }
}
