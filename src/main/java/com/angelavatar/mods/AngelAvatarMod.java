package com.angelavatar.mods;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.bridge.GameEventForwarder;
import com.angelavatar.mods.capability.modules.BuiltinCapabilities;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.entity.AvatarManager;
import com.angelavatar.mods.entity.FakeAvatarSpawner;

@Mod(AngelAvatarMod.MODID)
public class AngelAvatarMod {

    public static final String MODID = "angelavatar";
    public static final Logger LOGGER = LogUtils.getLogger();

    private final String modVersion;

    public AngelAvatarMod(IEventBus modEventBus, ModContainer modContainer) {
        modVersion = modContainer.getModInfo().getVersion().toString();
        // 双端注册自定义 MenuType 与配置同步网络包，保证客户端/服务端注册表完全一致
        com.angelavatar.mods.menu.AvatarMenus.MENUS.register(modEventBus);
        modEventBus.addListener(com.angelavatar.mods.network.AngelNetwork::register);

        // 同时支持专用服务端与单人集成服务端
        NeoForge.EVENT_BUS.register(this);
        NeoForge.EVENT_BUS.register(new com.angelavatar.mods.capability.modules.SurvivalReflex());
        NeoForge.EVENT_BUS.register(new GameEventForwarder());
        NeoForge.EVENT_BUS.addListener(com.angelavatar.mods.command.AngelAvatarCommands::register);
        com.angelavatar.mods.compat.CuriosKeepCompat.registerIfLoaded();

        if (FMLEnvironment.getDist() == Dist.CLIENT) {
            com.angelavatar.mods.client.AngelAvatarClient.init(modEventBus, modContainer);
        }
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        BuiltinCapabilities.registerDefaults();
        AvatarConfig.load(FMLPaths.CONFIGDIR.get());
        FakeAvatarSpawner.spawn(event.getServer(), AvatarConfig.models, AvatarConfig.settings.healthLimit());
        BridgeManager.startAll(event.getServer(), modVersion);
        LOGGER.info("天使化身：已加载 {} 个假人配置，注册 {} 项内置能力。",
                AvatarConfig.models.size(), com.angelavatar.mods.capability.CapabilityRegistry.global().size());
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        com.angelavatar.mods.entity.AvatarStateStore.saveAllOnline(event.getServer());
        BridgeManager.stopAll();
        com.angelavatar.mods.capability.modules.AvatarCoopCoordinator.resetAll();
        AvatarManager.clear();
    }
}
