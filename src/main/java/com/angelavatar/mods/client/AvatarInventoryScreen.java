package com.angelavatar.mods.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.SpriteIconButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import com.angelavatar.mods.AngelAvatarMod;
import com.angelavatar.mods.menu.AvatarMenu;
import com.angelavatar.mods.network.AngelNetwork;

/**
 * 假人专属原生背包与装备界面（0 第三方依赖，纯原生绘制）：
 * <ul>
 *   <li>顶部独立 4 个护甲槽 + 副手槽，直接复用 Minecraft 原版装备槽底图图标；</li>
 *   <li>右上角 OP2 快捷图标按钮：普通齿轮（配置当前假人）与地球仪+齿轮（修改全局配置），带鼠标悬浮提示；</li>
 *   <li>假人主背包 3x9 与假人快捷栏 1x9 清晰分隔，首格（0 号主手格）金色边框高亮；</li>
 *   <li>底部为观察者玩家背包与快捷栏。</li>
 * </ul>
 */
public final class AvatarInventoryScreen extends AbstractContainerScreen<AvatarMenu> {

    private static final Identifier ICON_GEAR =
            Identifier.fromNamespaceAndPath(AngelAvatarMod.MODID, "icon/gear");
    private static final Identifier ICON_GLOBAL_GEAR =
            Identifier.fromNamespaceAndPath(AngelAvatarMod.MODID, "icon/global_gear");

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
            // 按钮 1：普通齿轮图标 -> 配置当前假人（单实例覆盖）
            SpriteIconButton localBtn = SpriteIconButton.builder(
                            Component.literal("配置当前假人"),
                            btn -> ClientPacketDistributor.sendToServer(
                                    new AngelNetwork.RequestConfigPayload(4, this.menu.avatarPlayerId())),
                            true)
                    .width(20)
                    .sprite(ICON_GEAR, 16, 16)
                    .build();
            localBtn.setPosition(this.leftPos + 124, this.topPos + 16);
            localBtn.setTooltip(Tooltip.create(Component.literal("配置当前假人")));
            this.addRenderableWidget(localBtn);

            // 按钮 2：地球仪+齿轮图标 -> 修改全局配置
            SpriteIconButton globalBtn = SpriteIconButton.builder(
                            Component.literal("修改全局配置"),
                            btn -> ClientPacketDistributor.sendToServer(
                                    new AngelNetwork.RequestConfigPayload(0, "")),
                            true)
                    .width(20)
                    .sprite(ICON_GLOBAL_GEAR, 16, 16)
                    .build();
            globalBtn.setPosition(this.leftPos + 148, this.topPos + 16);
            globalBtn.setTooltip(Tooltip.create(Component.literal("修改全局配置")));
            this.addRenderableWidget(globalBtn);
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

        // 绘制所有槽位凹陷底框（装备与副手空槽由原版 Slot.getNoItemIcon() 自动渲染精美底图）
        for (int i = 0; i < this.menu.slots.size(); i++) {
            Slot slot = this.menu.slots.get(i);
            int sx = x + slot.x - 1;
            int sy = y + slot.y - 1;
            drawSlotFrame(graphics, sx, sy, i == 32); // slot 32 为假人主手 0 号格，金色高亮
        }

        // 右侧实时状态栏：显示假人血量、盔甲值与饱食度
        drawStatusSidebar(graphics, x + w + 4, y);
    }

    private void drawStatusSidebar(GuiGraphicsExtractor graphics, int sx, int sy) {
        int sw = 88;
        int sh = 104;
        // 经典 MC 浅灰侧边面板
        graphics.fill(sx, sy, sx + sw, sy + sh, 0xFFC6C6C6);
        graphics.fill(sx, sy, sx + sw - 1, sy + 2, 0xFFFFFFFF);
        graphics.fill(sx, sy, sx + 2, sy + sh - 1, 0xFFFFFFFF);
        graphics.fill(sx + 1, sy + sh - 2, sx + sw, sy + sh, 0xFF555555);
        graphics.fill(sx + sw - 2, sy + 1, sx + sw, sy + sh, 0xFF555555);

        graphics.text(this.font, Component.literal("假人状态"), sx + 7, sy + 6, 0xFF303030, false);
        graphics.fill(sx + 6, sy + 17, sx + sw - 6, sy + 18, 0xFF8B8B8B);

        float hp = this.menu.health();
        float maxHp = Math.max(1.0F, this.menu.maxHealth());
        int armor = this.menu.armorValue();
        int food = this.menu.foodLevel();

        String hpText = String.format(java.util.Locale.ROOT, "%.1f/%.0f", hp, maxHp);
        drawStatBar(graphics, sx + 7, sy + 23, sw - 14, "血量", hpText, hp / maxHp, 0xFFD93838);
        drawStatBar(graphics, sx + 7, sy + 49, sw - 14, "盔甲", armor + "/20", armor / 20.0F, 0xFF5FA8D3);
        drawStatBar(graphics, sx + 7, sy + 75, sw - 14, "饱食", food + "/20", food / 20.0F, 0xFFD4882A);
    }

    private void drawStatBar(GuiGraphicsExtractor graphics, int x, int y, int barW,
                             String label, String valueText, float ratio, int fillColor) {
        graphics.text(this.font, Component.literal(label), x, y, 0xFF303030, false);
        int valW = this.font.width(valueText);
        graphics.text(this.font, Component.literal(valueText), x + barW - valW, y, 0xFF202020, false);

        int by = y + 11;
        int bh = 8;
        // 凹陷进度条底槽
        graphics.fill(x, by, x + barW, by + bh, 0xFF3B3B3B);
        graphics.fill(x, by, x + barW - 1, by + 1, 0xFF222222);
        graphics.fill(x, by, x + 1, by + bh - 1, 0xFF222222);
        graphics.fill(x + 1, by + bh - 1, x + barW, by + bh, 0xFFEAEAEA);
        graphics.fill(x + barW - 1, by + 1, x + barW, by + bh, 0xFFEAEAEA);

        float clamped = Math.max(0.0F, Math.min(1.0F, ratio));
        int innerW = Math.round((barW - 2) * clamped);
        if (innerW > 0) {
            graphics.fill(x + 1, by + 1, x + 1 + innerW, by + bh - 1, fillColor);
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
