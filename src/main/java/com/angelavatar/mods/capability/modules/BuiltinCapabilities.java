package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.capability.CapabilityRegistry;

/**
 * 内置能力子模块统一注册入口。
 *
 * <p>各能力子模块平级，按码段顺序注册到全局 {@link CapabilityRegistry}。
 */
public final class BuiltinCapabilities {

    private static volatile boolean initialized = false;

    private BuiltinCapabilities() {
    }

    public static synchronized void registerDefaults() {
        if (initialized) {
            return;
        }
        registerAll(CapabilityRegistry.global());
        initialized = true;
    }

    public static void registerAll(CapabilityRegistry registry) {
        CoreCapabilities.registerAll(registry);
        LocomotionCapabilities.registerAll(registry);
        HeadCapabilities.registerAll(registry);
        SocialCapabilities.registerAll(registry);
        InteractionCapabilities.registerAll(registry);
        InventoryCapabilities.registerAll(registry);
        WorldCapabilities.registerAll(registry);
        PresetCapabilities.registerAll(registry);
        CompatCapabilities.registerAll(registry);
        SurvivalCapabilities.registerAll(registry);
    }
}
