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
    private net.minecraft.world.entity.Display.TextDisplay nametagDisplay;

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

    /** 挂载纯服务端中文头顶名牌（TextDisplay 乘骑假人，原版客户端也可见）。 */
    public void attachNametagDisplay() {
        discardNametagDisplay();
        if (!(this.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        var display = new net.minecraft.world.entity.Display.TextDisplay(
                net.minecraft.world.entity.EntityType.TEXT_DISPLAY, serverLevel);
        display.setPos(this.getX(), this.getY() + this.getBbHeight(), this.getZ());
        display.setNoGravity(true);
        display.setInvulnerable(true);
        display.setSilent(true);
        display.addTag("angelavatar_nametag");

        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        tag.putString("text", this.displayName);
        tag.putString("billboard", "center");
        tag.putBoolean("default_background", true);

        net.minecraft.nbt.CompoundTag transform = new net.minecraft.nbt.CompoundTag();
        net.minecraft.nbt.ListTag translation = new net.minecraft.nbt.ListTag();
        translation.add(net.minecraft.nbt.FloatTag.valueOf(0.0F));
        translation.add(net.minecraft.nbt.FloatTag.valueOf(0.25F));
        translation.add(net.minecraft.nbt.FloatTag.valueOf(0.0F));
        transform.put("translation", translation);
        net.minecraft.nbt.ListTag identRot = new net.minecraft.nbt.ListTag();
        identRot.add(net.minecraft.nbt.FloatTag.valueOf(0.0F));
        identRot.add(net.minecraft.nbt.FloatTag.valueOf(0.0F));
        identRot.add(net.minecraft.nbt.FloatTag.valueOf(0.0F));
        identRot.add(net.minecraft.nbt.FloatTag.valueOf(1.0F));
        transform.put("left_rotation", identRot);
        transform.put("right_rotation", identRot.copy());
        net.minecraft.nbt.ListTag scale = new net.minecraft.nbt.ListTag();
        scale.add(net.minecraft.nbt.FloatTag.valueOf(1.0F));
        scale.add(net.minecraft.nbt.FloatTag.valueOf(1.0F));
        scale.add(net.minecraft.nbt.FloatTag.valueOf(1.0F));
        transform.put("scale", scale);
        tag.put("transformation", transform);

        display.load(net.minecraft.world.level.storage.TagValueInput.create(
                net.minecraft.util.ProblemReporter.DISCARDING, serverLevel.registryAccess(), tag));
        if (serverLevel.addFreshEntity(display)) {
            display.startRiding(this, true, false);
            this.nametagDisplay = display;
        }
    }

    /** 移除头顶中文名牌实体，避免假人下线或关服时残留悬空文字。 */
    public void discardNametagDisplay() {
        if (this.nametagDisplay != null) {
            if (!this.nametagDisplay.isRemoved()) {
                this.nametagDisplay.discard();
            }
            this.nametagDisplay = null;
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
        if (this.tickCount % 20 == 0 && (this.nametagDisplay == null || this.nametagDisplay.isRemoved()
                || this.nametagDisplay.getVehicle() != this)) {
            attachNametagDisplay();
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
        this.attachNametagDisplay();
        LOGGER.info("假人 {} 已自动复活。", this.getGameProfile().name());
    }

    @Override
    public String getIpAddress() {
        return "127.0.0.1";
    }
}
