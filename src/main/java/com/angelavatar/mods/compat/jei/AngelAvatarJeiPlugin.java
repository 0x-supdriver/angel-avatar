package com.angelavatar.mods.compat.jei;

import java.util.List;

import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.gui.handlers.IGuiProperties;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.Identifier;

import com.angelavatar.mods.AngelAvatarMod;
import com.angelavatar.mods.client.AvatarInventoryScreen;

/**
 * 可选 JEI 软兼容插件（仅当客户端安装 JEI 时由 JEI 注解扫描器加载，未安装 JEI 时完全不加载）：
 * <p>
 * 打开假人背包界面（{@link AvatarInventoryScreen}）时通过声明全屏 {@link IGuiProperties} 与排除区域，
 * 让 JEI 自动隐藏右侧物品栏、左侧书签与搜索框，避免遮挡假人状态侧栏与可折叠任务队列面板。
 */
@JeiPlugin
public final class AngelAvatarJeiPlugin implements IModPlugin {

    private static final Identifier PLUGIN_UID =
            Identifier.fromNamespaceAndPath(AngelAvatarMod.MODID, "jei_plugin");

    @Override
    public Identifier getPluginUid() {
        return PLUGIN_UID;
    }

    @Override
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGuiScreenHandler(AvatarInventoryScreen.class, screen -> new IGuiProperties() {
            @Override
            public Class<? extends Screen> screenClass() {
                return AvatarInventoryScreen.class;
            }

            @Override
            public int guiLeft() {
                return 0;
            }

            @Override
            public int guiTop() {
                return 0;
            }

            @Override
            public int guiXSize() {
                return Math.max(1, screen.width);
            }

            @Override
            public int guiYSize() {
                return Math.max(1, screen.height);
            }

            @Override
            public int screenWidth() {
                return Math.max(1, screen.width);
            }

            @Override
            public int screenHeight() {
                return Math.max(1, screen.height);
            }
        });

        registration.addGuiContainerHandler(AvatarInventoryScreen.class, new IGuiContainerHandler<>() {
            @Override
            public List<Rect2i> getGuiExtraAreas(AvatarInventoryScreen screen) {
                return List.of(new Rect2i(0, 0, Math.max(1, screen.width), Math.max(1, screen.height)));
            }
        });
    }
}
