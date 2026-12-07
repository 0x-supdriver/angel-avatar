package com.angelavatar.mods.compat;

import java.lang.reflect.Method;
import java.util.function.Consumer;
import java.util.function.Predicate;

import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;

import com.angelavatar.mods.AngelAvatarMod;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * Curios API 软兼容：仅在检测到 {@code curios} 模组已加载时注册监听。
 *
 * <p>当 {@code common.yml} 中 {@code keep_inventory_on_death: true} 时，通过反射响应
 * {@code DropRulesEvent} 为 {@link AngelFakePlayer} 设置 {@code ALWAYS_KEEP}，
 * 使假人死亡时饰品栏也一并保留（不影响真实玩家，未安装 Curios 时零开销）。
 */
public final class CuriosKeepCompat {

    private static final String MOD_ID = "curios";
    private static final String DROP_RULES_EVENT_CLASS = "top.theillusivec4.curios.api.event.DropRulesEvent";
    /** Curios 15+ (MC 26.1.x) 将 DropRule 迁移至 api.common.DropRule，旧版位于 ICurio$DropRule。 */
    private static final String[] DROP_RULE_ENUM_CANDIDATES = {
            "top.theillusivec4.curios.api.common.DropRule",
            "top.theillusivec4.curios.api.type.capability.ICurio$DropRule"
    };

    private CuriosKeepCompat() {
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void registerIfLoaded() {
        try {
            if (ModList.get() == null || !ModList.get().isLoaded(MOD_ID)) {
                return;
            }
            Class<? extends Event> eventClass = (Class<? extends Event>) Class.forName(DROP_RULES_EVENT_CLASS);
            Class<? extends Enum> dropRuleClass = resolveDropRuleClass();
            Object alwaysKeep = Enum.valueOf(dropRuleClass, "ALWAYS_KEEP");

            Method getEntity = eventClass.getMethod("getEntity");
            Method addOverride = eventClass.getMethod("addOverride", Predicate.class, dropRuleClass);
            Predicate<ItemStack> matchAll = stack -> true;

            Consumer<Event> listener = event -> {
                try {
                    Object entity = getEntity.invoke(event);
                    if (entity instanceof AngelFakePlayer fake
                            && AvatarConfig.effectiveKeepInventoryOnDeath(fake.getPlayerId())) {
                        addOverride.invoke(event, matchAll, alwaysKeep);
                    }
                } catch (Throwable e) {
                    AngelAvatarMod.LOGGER.debug("Curios DropRulesEvent 回调执行失败：{}", e.toString());
                }
            };

            NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, false, (Class) eventClass, listener);
            AngelAvatarMod.LOGGER.info("检测到 Curios API，已启用假人死亡保留饰品软兼容（受 keep_inventory_on_death 控制）。");
        } catch (Throwable e) {
            AngelAvatarMod.LOGGER.warn("尝试挂载 Curios 软兼容失败，已自动跳过：{}", e.toString());
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Class<? extends Enum> resolveDropRuleClass() throws ClassNotFoundException {
        ClassNotFoundException last = null;
        for (String name : DROP_RULE_ENUM_CANDIDATES) {
            try {
                return (Class<? extends Enum>) Class.forName(name);
            } catch (ClassNotFoundException e) {
                last = e;
            }
        }
        throw last != null ? last : new ClassNotFoundException(DROP_RULE_ENUM_CANDIDATES[0]);
    }
}
