package com.angelavatar.mods.entity;

import org.slf4j.Logger;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.phys.Vec3;

/**
 * 天使化身假玩家。类名包含 {@code fakeplayer}，供 Fox Model Loader 自动识别渲染。
 */
public class AngelFakePlayer extends ServerPlayer {

    private static final Logger LOGGER = LogUtils.getLogger();

    private Vec3 home = Vec3.ZERO;

    public AngelFakePlayer(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation clientInformation) {
        super(server, level, profile, clientInformation);
    }

    public void setHome(Vec3 home) {
        this.home = home;
    }

    public Vec3 getHome() {
        return this.home;
    }

    @Override
    public void tick() {
        if (this.tickCount % 10 == 0) {
            this.connection.resetPosition();
            this.level().getChunkSource().move(this);
        }
        try {
            super.tick();
        } catch (RuntimeException e) {
            // 假人没有真实客户端，容忍单人逻辑中的空指针。
            LOGGER.warn("假人 {} tick 异常：{}", this.getGameProfile().name(), e.toString());
        }
    }

    @Override
    public void die(DamageSource source) {
        super.die(source);
        // 自动复活：回满生命并回到生成位置。
        this.setHealth(this.getMaxHealth());
        this.setPos(this.home);
        this.connection.resetPosition();
        LOGGER.info("假人 {} 已自动复活。", this.getGameProfile().name());
    }

    @Override
    public String getIpAddress() {
        return "127.0.0.1";
    }
}
