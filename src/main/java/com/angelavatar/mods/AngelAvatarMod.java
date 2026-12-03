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
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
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

    public AngelAvatarMod(IEventBus modEventBus, ModContainer modContainer) {
        if (FMLEnvironment.getDist() == Dist.DEDICATED_SERVER) {
            NeoForge.EVENT_BUS.register(this);
            NeoForge.EVENT_BUS.register(new com.angelavatar.mods.capability.modules.SurvivalReflex());
            NeoForge.EVENT_BUS.register(new GameEventForwarder());
            NeoForge.EVENT_BUS.addListener(com.angelavatar.mods.command.AngelAvatarCommands::register);
            com.angelavatar.mods.compat.CuriosKeepCompat.registerIfLoaded();
        }
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        BuiltinCapabilities.registerDefaults();
        AvatarConfig.load(FMLPaths.CONFIGDIR.get());
        FakeAvatarSpawner.spawn(event.getServer(), AvatarConfig.models, AvatarConfig.settings.healthLimit());
        BridgeManager.startAll(event.getServer(), AvatarConfig.models, "1.0.0");
        LOGGER.info("天使化身：已加载 {} 个假人配置，注册 {} 项内置能力。",
                AvatarConfig.models.size(), com.angelavatar.mods.capability.CapabilityRegistry.global().size());
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        for (var fake : AvatarManager.all()) {
            fake.discardNametagDisplay();
        }
    }

    @SubscribeEvent
    public void onServerStopped(ServerStoppedEvent event) {
        com.angelavatar.mods.entity.AvatarStateStore.saveAllOnline(event.getServer());
        for (var fake : AvatarManager.all()) {
            fake.discardNametagDisplay();
        }
        BridgeManager.stopAll();
        AvatarManager.clear();
    }
}
