package com.angelavatar.mods.client.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 客户端头顶名牌适配（方案 B）：当服务端通过 Tab 列表同步了自定义 {@code display_name}（如中文昵称）时，
 * 头顶名牌直接使用该显示名，替代英文 {@code player_id}。
 */
@Mixin(Player.class)
public abstract class PlayerNametagMixin {

    @Inject(method = "getDisplayName", at = @At("HEAD"), cancellable = true)
    private void angelavatar$useTabListDisplayName(CallbackInfoReturnable<Component> cir) {
        if ((Object) this instanceof AbstractClientPlayer clientPlayer) {
            var connection = Minecraft.getInstance().getConnection();
            if (connection != null) {
                PlayerInfo info = connection.getPlayerInfo(clientPlayer.getUUID());
                if (info != null && info.getTabListDisplayName() != null) {
                    cir.setReturnValue(info.getTabListDisplayName());
                }
            }
        }
    }
}
