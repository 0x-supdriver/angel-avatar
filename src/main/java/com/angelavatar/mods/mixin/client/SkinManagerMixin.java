package com.angelavatar.mods.mixin.client;

import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mojang.authlib.GameProfile;

import net.minecraft.client.resources.SkinManager;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;

import com.angelavatar.mods.client.ClientFakeSkin;

/**
 * 命中无 Mojang 2D 皮肤贴图的假人时，用本模组内置问号人皮肤（{@code textures/entity/skin_unknown_fish.png}）替换默认 Alex/Steve。
 * 注意：{@link ClientAsset.ResourceTexture} 会自动拼接 {@code textures/} 前缀与 {@code .png} 后缀。
 */
@Mixin(SkinManager.class)
public abstract class SkinManagerMixin {

    @ModifyVariable(method = "createLookup", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private boolean angelavatar$allowInsecureForFake(boolean requireSecure, GameProfile profile) {
        if (profile != null && (profile.properties().containsKey("angelavatar_fake")
                || ClientFakeSkin.isFake(profile.id()))) {
            return false;
        }
        return requireSecure;
    }

    @Inject(method = "createLookup", at = @At("HEAD"), cancellable = true)
    private void angelavatar$builtinSkin(GameProfile profile, boolean requireSecure,
                                         CallbackInfoReturnable<Supplier<PlayerSkin>> callback) {
        if (profile == null) {
            return;
        }
        boolean hasCustomSkin = !profile.properties().get("textures").isEmpty();
        if (hasCustomSkin) {
            return;
        }
        boolean isFake = profile.properties().containsKey("angelavatar_fake")
                || ClientFakeSkin.isFake(profile.id());
        if (isFake) {
            callback.setReturnValue(() -> PlayerSkin.insecure(
                    new ClientAsset.ResourceTexture(Identifier.parse("angelavatar:entity/skin_unknown_fish")),
                    null, null, PlayerModelType.WIDE));
        }
    }
}
