package com.angelavatar.mods.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.SleepStatus;

import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 多人睡觉比例豁免：过滤掉 {@link AngelFakePlayer}，使其不计入全服睡觉人数统计。
 * 假人仍可正常右键床躺下演出，但既不阻塞真实玩家跳过夜晚，也不替真实玩家触发跳夜。
 */
@Mixin(SleepStatus.class)
public abstract class SleepStatusMixin {

    @ModifyVariable(method = "update", at = @At("HEAD"), argsOnly = true)
    private List<ServerPlayer> angelavatar$excludeFakePlayersFromSleepStatus(List<ServerPlayer> players) {
        if (players == null || players.isEmpty()) {
            return players;
        }
        boolean hasFake = false;
        for (ServerPlayer p : players) {
            if (p instanceof AngelFakePlayer) {
                hasFake = true;
                break;
            }
        }
        if (!hasFake) {
            return players;
        }
        return players.stream().filter(p -> {
            if (p instanceof AngelFakePlayer fake) {
                return !com.angelavatar.mods.config.AvatarConfig.effectiveBehavior(fake.getPlayerId()).exemptFromSleepRatio();
            }
            return true;
        }).toList();
    }
}
