package com.angelavatar.mods.mixin;

import net.minecraft.network.chat.Component;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.angelavatar.mods.entity.FakeAvatarSpawner;

/**
 * 假人死亡后以新实体重建复活期间，静默拦截 {@code PlayerList.placeNewPlayer} 触发的
 * {@code joined the game} 系统广播，避免复活刷屏。
 */
@Mixin(PlayerList.class)
public abstract class PlayerListJoinSilenceMixin {

    @Inject(method = "broadcastSystemMessage(Lnet/minecraft/network/chat/Component;Z)V", at = @At("HEAD"), cancellable = true)
    private void angelavatar$suppressJoinDuringRespawn(Component message, boolean bypassHiddenChat, CallbackInfo ci) {
        if (FakeAvatarSpawner.isSuppressingJoinBroadcast()) {
            ci.cancel();
        }
    }
}
