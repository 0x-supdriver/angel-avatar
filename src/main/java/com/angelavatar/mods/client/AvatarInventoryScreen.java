package com.angelavatar.mods.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import com.angelavatar.mods.menu.AvatarMenu;
import com.angelavatar.mods.network.AngelNetwork;

/**
 * 假人专属原生背包与装备界面（0 第三方依赖，纯原生绘制）：
 * <ul>
 *   <li>顶部独立 4 个护甲槽（标示头/胸/腿/靴）+ 独立副手槽（标示副）；</li>
 *   <li>右上角 OP2 快捷按钮：[本机配置] / [全局配置]；</li>
 *   <li>假人主背包 3x9 与假人快捷栏 1x9 清晰分隔，首格（0 号主手格）金色边框高亮；</li>
 *   <li>底部为观察者玩家背包与快捷栏。</li>
 * </ul>
 */
public final class AvatarInventoryScreen extends AbstractContainerScreen<AvatarMenu> {

    private static final String[] EQUIP_HINTS = {"头", "胸", "腿", "靴", "副"};

    public AvatarInventoryScreen(AvatarMenu menu, Inventory viewerInv, Component title) {
        super(menu, viewerInv, title, AvatarMenu.IMAGE_WIDTH, AvatarMenu.IMAGE_HEIGHT);
        this.titleLabelX = 8;
        this.titleLabelY = 6;
        this.inventoryLabelX = 8;
        this.inventoryLabelY = 127;
    }

    @Override
    protected void init() {
        super.init();
        if (this.menu.isOp2()) {
            // 右上角 OP2 快捷配置入口
            this.addRenderableWidget(Button.builder(Component.literal("本机"), btn ->
                            ClientPacketDistributor.sendToServer(
                                    new AngelNetwork.RequestConfigPayload(2, this.menu.avatarPlayerId())))
                    .bounds(this.leftPos + 114, this.topPos + 17, 28, 18)
                    .build());
            this.addRenderableWidget(Button.builder(Component.literal("全局"), btn ->
                            ClientPacketDistributor.sendToServer(
                                    new AngelNetwork.RequestConfigPayload(0, this.menu.avatarPlayerId())))
                    .bounds(this.leftPos + 144, this.topPos + 17, 26, 18)
                    .build());
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        int x = this.leftPos;
        int y = this.topPos;
        int w = this.imageWidth;
        int h = this.imageHeight;

        // 经典 MC 浅灰面板 + 立体高光/阴影边框
        graphics.fill(x, y, x + w, y + h, 0xFFC6C6C6);
        graphics.fill(x, y, x + w - 1, y + 2, 0xFFFFFFFF);
        graphics.fill(x, y, x + 2, y + h - 1, 0xFFFFFFFF);
        graphics.fill(x + 1, y + h - 2, x + w, y + h, 0xFF555555);
        graphics.fill(x + w - 2, y + 1, x + w, y + h, 0xFF555555);

        // 分区底纹与分隔线
        graphics.fill(x + 6, y + 38, x + w - 6, y + 39, 0xFF8B8B8B);
        graphics.fill(x + 6, y + 102, x + w - 6, y + 103, 0xFF9E9E9E);
        graphics.fill(x + 6, y + 125, x + w - 6, y + 126, 0xFF777777);

        // 绘制所有槽位凹陷底框
        for (int i = 0; i < this.menu.slots.size(); i++) {
            Slot slot = this.menu.slots.get(i);
            int sx = x + slot.x - 1;
            int sy = y + slot.y - 1;
            drawSlotFrame(graphics, sx, sy, i == 32); // slot 32 为假人主手 0 号格，金色高亮
            if (i < EQUIP_HINTS.length && !slot.hasItem()) {
                graphics.text(this.font, EQUIP_HINTS[i], sx + 5, sy + 5, 0xFF6B6B6B, false);
            }
        }
    }

    private static void drawSlotFrame(GuiGraphicsExtractor graphics, int sx, int sy, boolean highlightMainHand) {
        int borderDark = highlightMainHand ? 0xFFB8860B : 0xFF373737;
        int borderLight = highlightMainHand ? 0xFFFFD700 : 0xFFFFFFFF;
        int bg = highlightMainHand ? 0xFFA69A68 : 0xFF8B8B8B;
        graphics.fill(sx, sy, sx + 18, sy + 18, bg);
        graphics.fill(sx, sy, sx + 17, sy + 1, borderDark);
        graphics.fill(sx, sy, sx + 1, sy + 17, borderDark);
        graphics.fill(sx + 1, sy + 17, sx + 18, sy + 18, borderLight);
        graphics.fill(sx + 17, sy + 1, sx + 18, sy + 18, borderLight);
    }

    @Override
    protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        graphics.text(this.font, this.title, this.titleLabelX, this.titleLabelY, 0xFF303030, false);
        graphics.text(this.font, Component.literal("背包（底行首格金框=主手）"), 8, 39, 0xFF505050, false);
        graphics.text(this.font, this.playerInventoryTitle, this.inventoryLabelX, this.inventoryLabelY, 0xFF303030, false);
    }
}
