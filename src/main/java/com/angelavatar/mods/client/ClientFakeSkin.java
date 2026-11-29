package com.angelavatar.mods.client;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import net.minecraft.core.UUIDUtil;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLPaths;

import com.angelavatar.mods.AngelAvatarMod;
import com.angelavatar.mods.config.AvatarConfig;

/** 客户端内置默认皮肤：收集假人 UUID，供渲染层覆盖皮肤使用。 */
@EventBusSubscriber(modid = AngelAvatarMod.MODID, value = Dist.CLIENT)
public final class ClientFakeSkin {

    private static Set<UUID> fakeIds = Set.of();

    private ClientFakeSkin() {
    }

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        AvatarConfig.load(FMLPaths.CONFIGDIR.get());
        fakeIds = AvatarConfig.models.stream()
                .map(model -> UUIDUtil.createOfflinePlayerUUID(model.playerId()))
                .collect(Collectors.toSet());
    }

    public static boolean isFake(UUID id) {
        return fakeIds.contains(id);
    }
}
