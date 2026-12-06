package com.angelavatar.mods.menu;

import java.util.function.Supplier;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredRegister;

import com.angelavatar.mods.AngelAvatarMod;

/**
 * 模组容器菜单注册表（双端注册，保证客户端/服务端 MenuType 同步一致）。
 */
public final class AvatarMenus {

    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(Registries.MENU, AngelAvatarMod.MODID);

    public static final Supplier<MenuType<AvatarMenu>> AVATAR_INVENTORY =
            MENUS.register("avatar_inventory", () -> IMenuTypeExtension.create(AvatarMenu::new));

    private AvatarMenus() {
    }
}
