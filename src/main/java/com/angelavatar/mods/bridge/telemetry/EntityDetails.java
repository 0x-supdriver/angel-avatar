package com.angelavatar.mods.bridge.telemetry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.item.alchemy.PotionContents;

import com.angelavatar.mods.entity.AngelFakePlayer;

import static com.angelavatar.mods.bridge.telemetry.TelemetryCollectors.round1;

/** 只为配额内实体追加详情。目标与乘客仅引用 UUID，不递归采集。 */
final class EntityDetails {
    private static final EquipmentSlot[] ARMOR = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    private EntityDetails() {}

    static void append(EntityChannel channel, Entity e, Map<String, Object> info) {
        if (e instanceof LivingEntity living) {
            info.put("hp", round1(living.getHealth()));
            info.put("max_hp", round1(living.getMaxHealth()));
        }
        if (e instanceof Mob mob) {
            var target = mob.getTarget();
            if (target != null) info.put("target_uuid", target.getStringUUID());
            info.put("baby", mob.isBaby());
        }
        // 狼、铁傀儡等可能优先命中其它通道。
        if (e instanceof NeutralMob neutral) info.put("angry", neutral.isAngry());
        if (e instanceof TamableAnimal pet) info.put("tamed", pet.isTame());
        if (e instanceof AbstractHorse horse) info.put("tamed", horse.isTamed());

        switch (channel) {
            case FAKE_PLAYER, PLAYER -> {
                if (e instanceof AngelFakePlayer avatar) info.put("player_id", avatar.getPlayerId());
                info.put("sneaking", e.isShiftKeyDown());
                equipment((LivingEntity) e, info);
            }
            case ARMOR_STAND -> {
                equipment((LivingEntity) e, info);
                hands((LivingEntity) e, info);
            }
            case ENDER_DRAGON -> {
                var phase = ((EnderDragon) e).getPhaseManager().getCurrentPhase().getPhase();
                info.put("dragon_phase", phase.getId());
            }
            case VEHICLE -> {
                info.put("empty", e.getPassengers().isEmpty());
                info.put("passengers", e.getPassengers().stream().map(Entity::getStringUUID).toList());
            }
            case PRIMED_TNT -> info.put("fuse_ticks", ((PrimedTnt) e).getFuse());
            case AREA_EFFECT_CLOUD -> cloud((AreaEffectCloud) e, info);
            case ITEM -> {
                var stack = ((ItemEntity) e).getItem();
                info.put("item", TelemetryIds.of(BuiltInRegistries.ITEM.getKey(stack.getItem())));
                info.put("count", stack.getCount());
            }
            case HOSTILE, NEUTRAL, GOLEM, PASSIVE -> {
                if (e instanceof Creeper creeper) {
                    info.put("charged", creeper.isPowered());
                    info.put("swelling", creeper.getSwellDir() > 0 || creeper.isIgnited());
                }
                if (e instanceof Slime slime) info.put("size", slime.getSize());
                if (e instanceof EnderMan enderman) info.put("stared_at", enderman.hasBeenStaredAt());
            }
        }
    }

    private static void equipment(LivingEntity entity, Map<String, Object> info) {
        Map<String, String> armor = new LinkedHashMap<>();
        for (EquipmentSlot slot : ARMOR) {
            var stack = entity.getItemBySlot(slot);
            if (!stack.isEmpty()) armor.put(slot.getName(), TelemetryIds.of(BuiltInRegistries.ITEM.getKey(stack.getItem())));
        }
        if (!armor.isEmpty()) info.put("equipment", armor);
    }

    static void hands(LivingEntity entity, Map<String, Object> info) {
        var main = entity.getMainHandItem();
        var off = entity.getOffhandItem();
        if (!main.isEmpty()) info.put("main_hand", TelemetryIds.of(BuiltInRegistries.ITEM.getKey(main.getItem())));
        if (!off.isEmpty()) info.put("off_hand", TelemetryIds.of(BuiltInRegistries.ITEM.getKey(off.getItem())));
    }

    private static void cloud(AreaEffectCloud cloud, Map<String, Object> info) {
        info.put("radius", round1(cloud.getRadius()));
        int duration = cloud.getDuration();
        info.put("remaining_ticks", duration < 0 ? -1 : Math.max(0, duration - Math.max(0, cloud.tickCount - cloud.getWaitTime())));
        var effects = new ArrayList<String>();
        for (var effect : cloud.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY).getAllEffects()) {
            effects.add(TelemetryIds.of(BuiltInRegistries.MOB_EFFECT.getKey(effect.getEffect().value())));
        }
        info.put("effects", effects);
    }
}
