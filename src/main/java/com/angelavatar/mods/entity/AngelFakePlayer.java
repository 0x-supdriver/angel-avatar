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

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilitySet;

/**
 * 天使化身假玩家。类名包含 {@code fakeplayer}，供 Fox Model Loader 自动识别渲染。
 */
public class AngelFakePlayer extends ServerPlayer {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final String playerId;
    private final String displayName;
    private final CapabilitySet capabilitySet;
    private Vec3 home = Vec3.ZERO;
    private Vec3 pendingExternalMotion;

    public AngelFakePlayer(MinecraftServer server, ServerLevel level, GameProfile profile,
                           ClientInformation clientInformation, String playerId, String displayName) {
        super(server, level, profile, clientInformation);
        this.playerId = playerId;
        this.displayName = (displayName == null || displayName.isBlank()) ? playerId : displayName;
        this.capabilitySet = new CapabilitySet(playerId, CapabilityRegistry.global());
    }

    @Override
    public net.minecraft.network.chat.Component getDisplayName() {
        return net.minecraft.network.chat.Component.literal(this.displayName);
    }

    @Override
    public net.minecraft.network.chat.Component getTabListDisplayName() {
        return net.minecraft.network.chat.Component.literal(this.displayName);
    }

    public String getPlayerId() {
        return this.playerId;
    }

    public CapabilitySet getCapabilitySet() {
        return this.capabilitySet;
    }

    public AvatarRuntimeContext createRuntimeContext() {
        return new AvatarRuntimeContext() {
            @Override
            public String playerId() {
                return AngelFakePlayer.this.playerId;
            }

            @Override
            public long gameTime() {
                return AngelFakePlayer.this.level().getGameTime();
            }

            @Override
            public AngelFakePlayer fakePlayer() {
                return AngelFakePlayer.this;
            }

            @Override
            public CapabilitySet capabilitySet() {
                return AngelFakePlayer.this.capabilitySet;
            }
        };
    }

    public void setHome(Vec3 home) {
        this.home = home;
    }

    public Vec3 getHome() {
        return this.home;
    }

    /** 记录来自原版攻击击退/爆炸等服务端速度包的待应用动量。 */
    public void queueExternalMotion(Vec3 motion) {
        if (motion != null) {
            this.pendingExternalMotion = motion;
        }
    }

    @Override
    public void tick() {
        if (this.pendingExternalMotion != null) {
            this.setDeltaMovement(this.pendingExternalMotion);
            this.pendingExternalMotion = null;
            this.hurtMarked = false;
        }
        if (this.tickCount % 10 == 0) {
            if (!this.isPassenger()) {
                this.connection.resetPosition();
            }
            this.level().getChunkSource().move(this);
        }
        try {
            this.capabilitySet.tick(this.level().getGameTime(), createRuntimeContext());
        } catch (RuntimeException e) {
            LOGGER.warn("假人 {} 能力调度 tick 异常：{}", this.playerId, e.toString());
        }
        try {
            super.tick();
            this.doTick();
        } catch (RuntimeException e) {
            // 假人没有真实客户端，容忍单人逻辑中的空指针。
            LOGGER.warn("假人 {} tick 异常：{}", this.getGameProfile().name(), e.toString());
        }
    }

    @Override
    public void die(DamageSource source) {
        this.capabilitySet.runtime().stopAll(this.capabilitySet, createRuntimeContext());
        boolean keepInv = com.angelavatar.mods.config.AvatarConfig.settings.keepInventoryOnDeath();
        java.util.List<net.minecraft.world.item.ItemStack> savedSlots = null;
        if (keepInv) {
            var inv = this.getInventory();
            savedSlots = new java.util.ArrayList<>(inv.getContainerSize());
            for (int i = 0; i < inv.getContainerSize(); i++) {
                savedSlots.add(inv.getItem(i).copy());
            }
            inv.clearContent();
        }
        super.die(source);
        if (savedSlots != null) {
            var inv = this.getInventory();
            for (int i = 0; i < savedSlots.size(); i++) {
                inv.setItem(i, savedSlots.get(i));
            }
        }
        // 自动复活：彻底重置死亡标志与姿态（避免 dead=true 导致复活后无法再受击），回满生命/饱食/氧气并回到出生点。
        this.dead = false;
        this.deathTime = 0;
        this.hurtTime = 0;
        this.invulnerableTime = 0;
        this.setPose(net.minecraft.world.entity.Pose.STANDING);
        this.setHealth(this.getMaxHealth());
        this.getFoodData().setFoodLevel(20);
        this.getFoodData().setSaturation(5.0F);
        this.setAirSupply(this.getMaxAirSupply());
        this.clearFire();
        this.removeAllEffects();
        this.fallDistance = 0.0F;
        this.setDeltaMovement(Vec3.ZERO);
        this.pendingExternalMotion = null;
        this.teleportTo(this.home.x, this.home.y, this.home.z);
        this.connection.resetPosition();
        LOGGER.info("假人 {} 已自动复活。", this.getGameProfile().name());
    }

    @Override
    public String getIpAddress() {
        return "127.0.0.1";
    }
}
