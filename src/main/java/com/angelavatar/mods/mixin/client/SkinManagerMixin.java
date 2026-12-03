package com.angelavatar.mods.mixin.client;

import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mojang.authlib.GameProfile;

import net.minecraft.client.resources.SkinManager;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;

import com.angelavatar.mods.client.ClientFakeSkin;

/** 命中假人 UUID 时，用本模组内置皮肤替换其玩家皮肤。 */
@Mixin(SkinManager.class)
public abstract class SkinManagerMixin {

    @Inject(method = "createLookup", at = @At("HEAD"), cancellable = true)
    private void angelavatar$builtinSkin(GameProfile profile, boolean requireSecure,
                                         CallbackInfoReturnable<Supplier<PlayerSkin>> callback) {
        if (profile != null && ClientFakeSkin.isFake(profile.id())) {
            callback.setReturnValue(() -> PlayerSkin.insecure(
                    new ClientAsset.ResourceTexture(Identifier.parse("angelavatar:textures/entity/skin_unknown_fish")),
                    null, null, PlayerModelType.WIDE));
        }
    }
}
