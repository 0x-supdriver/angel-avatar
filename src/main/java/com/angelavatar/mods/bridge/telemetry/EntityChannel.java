package com.angelavatar.mods.bridge.telemetry;

import java.util.Optional;

import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.ambient.AmbientCreature;
import net.minecraft.world.entity.animal.fish.WaterAnimal;
import net.minecraft.world.entity.animal.golem.AbstractGolem;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.VehicleEntity;

import net.neoforged.neoforge.common.util.FakePlayer;

import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 实体上报通道（严格白名单）。
 *
 * <p>枚举声明顺序即分类优先级：从具体到抽象逐条判定，首个命中即归属该通道；未命中任何通道的实体
 * 一律丢弃（投射物、经验球、下落方块、悬挂/展示实体、闪电、交互/Marker 等都不在名单内）。
 *
 * <p>通道分两类，对应 {@link EntityReporter} 的两阶段配额：
 * <ul>
 *   <li>阶段 1（硬编码上限）：{@code hardCap >= 0}，按 {@link #phase1()} 的固定顺序分配；</li>
 *   <li>阶段 2（权重配额）：{@code weight > 0}，权重和为 {@link #WEIGHT_SUM}，按权重从高到低分配。</li>
 * </ul>
 */
public enum EntityChannel {

    /** 假人（本模组 {@link AngelFakePlayer} 继承 ServerPlayer，不是 NeoForge FakePlayer，两者都要认）。 */
    FAKE_PLAYER(3, 0, AngelFakePlayer.class, FakePlayer.class),

    /** 真实玩家。 */
    PLAYER(-1, 10, Player.class),

    /** 末影龙（必须先于 Enemy 判定）。 */
    ENDER_DRAGON(1, 0, EnderDragon.class),

    /** 盔甲架。 */
    ARMOR_STAND(1, 0, ArmorStand.class),

    /** 载具类（矿车、船等）。 */
    VEHICLE(1, 0, VehicleEntity.class),

    /** 傀儡类（铁傀儡、雪傀儡等）。 */
    GOLEM(1, 0, AbstractGolem.class),

    /** 点燃的 TNT。 */
    PRIMED_TNT(1, 0, PrimedTnt.class),

    /** 滞留效果类（滞留药水云、龙息等）。 */
    AREA_EFFECT_CLOUD(1, 0, AreaEffectCloud.class),

    /** 掉落物。 */
    ITEM(-1, 5, ItemEntity.class),

    /** 中立生物（必须先于 HOSTILE / PASSIVE，末影人与狼同时命中多个接口）。 */
    NEUTRAL(-1, 3, NeutralMob.class),

    /** 敌对生物（Enemy 已涵盖 Monster、Slime、FlyingMob 等）。 */
    HOSTILE(-1, 8, Enemy.class),

    /** 被动生物。 */
    PASSIVE(-1, 2, AgeableMob.class, WaterAnimal.class, AmbientCreature.class);

    /** 动态通道权重总和，阶段 2 的配额分母。 */
    public static final int WEIGHT_SUM = 28;

    private static final EntityChannel[] PRIORITY = values();
    private static final EntityChannel[] PHASE1 = {
            FAKE_PLAYER, ENDER_DRAGON, ARMOR_STAND, VEHICLE, GOLEM, PRIMED_TNT, AREA_EFFECT_CLOUD
    };
    private static final EntityChannel[] PHASE2 = {
            PLAYER, HOSTILE, ITEM, NEUTRAL, PASSIVE
    };

    private final int hardCap;
    private final int weight;
    private final Class<?>[] types;

    EntityChannel(int hardCap, int weight, Class<?>... types) {
        this.hardCap = hardCap;
        this.weight = weight;
        this.types = types;
    }

    /** 阶段 1 的硬编码上限；动态通道返回 {@code -1}。 */
    public int hardCap() {
        return hardCap;
    }

    /** 阶段 2 的权重；阶段 1 通道返回 {@code 0}。 */
    public int weight() {
        return weight;
    }

    // 白名单只依赖 Java 类型。正负结果按实际类缓存，避免将同为 PLAYER 类型的假人和真人混淆。
    private static final ClassValue<Optional<EntityChannel>> CACHE = new ClassValue<>() {
        @Override
        protected Optional<EntityChannel> computeValue(Class<?> type) {
            if (net.neoforged.neoforge.entity.PartEntity.class.isAssignableFrom(type)) return Optional.empty();
            for (EntityChannel channel : PRIORITY) {
                for (Class<?> base : channel.types) {
                    if (base.isAssignableFrom(type)) return Optional.of(channel);
                }
            }
            return Optional.empty();
        }
    };

    public static EntityChannel classify(Entity entity) {
        return entity == null ? null : classifyType(entity.getClass());
    }

    static EntityChannel classifyType(Class<? extends Entity> type) {
        return CACHE.get(type).orElse(null);
    }

    /** 通道总数（数组下标用）。 */
    static int channelCount() {
        return PRIORITY.length;
    }

    /** 阶段 1 通道，固定分配顺序。 */
    static EntityChannel[] phase1() {
        return PHASE1;
    }

    /** 阶段 2 通道，按权重从高到低。 */
    static EntityChannel[] phase2() {
        return PHASE2;
    }
}
