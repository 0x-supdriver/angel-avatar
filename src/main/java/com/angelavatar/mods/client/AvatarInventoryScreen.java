package com.angelavatar.mods.client;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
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

    private static final int QUEUE_COLLAPSED_WIDTH = 88;
    private static final int QUEUE_EXPANDED_WIDTH = 148;
    private static final int QUEUE_PANEL_HEIGHT = 92;
    private static final int QUEUE_ROW_HEIGHT = 11;
    private static final int QUEUE_VISIBLE_ROWS = 6;

    /** 原语任务队列面板默认折叠关闭，点击按钮展开查看完整列表。 */
    private boolean queueExpanded = false;
    private int queueScroll = 0;
    private List<String> runningTasks = List.of();
    private List<String> queuedTasks = List.of();
    private Button queueToggleBtn;
    private String hoveredQueueFullLine = null;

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

        // 右侧状态栏下方：可折叠原语任务队列切换按钮（默认折叠）
        this.queueToggleBtn = Button.builder(
                        buildQueueToggleLabel(),
                        btn -> {
                            this.queueExpanded = !this.queueExpanded;
                            this.queueScroll = 0;
                            refreshQueueToggleButton();
                        })
                .bounds(this.leftPos + this.imageWidth + 4, this.topPos + 108,
                        this.queueExpanded ? QUEUE_EXPANDED_WIDTH : QUEUE_COLLAPSED_WIDTH, 20)
                .build();
        this.queueToggleBtn.setTooltip(Tooltip.create(Component.literal("展开或收起假人当前原语任务队列")));
        this.addRenderableWidget(this.queueToggleBtn);
    }

    public void applyTaskQueueSnapshot(AngelNetwork.TaskQueueSnapshotPayload payload) {
        if (payload == null) {
            return;
        }
        this.runningTasks = payload.runningTasks() == null ? List.of() : payload.runningTasks();
        this.queuedTasks = payload.queuedTasks() == null ? List.of() : payload.queuedTasks();
        int totalRows = buildQueueDisplayRows().size();
        int maxScroll = Math.max(0, totalRows - QUEUE_VISIBLE_ROWS);
        if (this.queueScroll > maxScroll) {
            this.queueScroll = maxScroll;
        }
        refreshQueueToggleButton();
    }

    private Component buildQueueToggleLabel() {
        int total = this.runningTasks.size() + this.queuedTasks.size();
        String arrow = this.queueExpanded ? "▼ " : "▶ ";
        return Component.literal(arrow + "任务队列 (" + total + ")");
    }

    private void refreshQueueToggleButton() {
        if (this.queueToggleBtn != null) {
            this.queueToggleBtn.setMessage(buildQueueToggleLabel());
            this.queueToggleBtn.setWidth(this.queueExpanded ? QUEUE_EXPANDED_WIDTH : QUEUE_COLLAPSED_WIDTH);
        }
    }

    private record QueueRow(boolean running, String displayText, String fullText) {
    }

    private List<QueueRow> buildQueueDisplayRows() {
        List<QueueRow> rows = new ArrayList<>(this.runningTasks.size() + this.queuedTasks.size());
        for (String line : this.runningTasks) {
            rows.add(new QueueRow(true, "● " + line, "运行中: " + line));
        }
        for (int i = 0; i < this.queuedTasks.size(); i++) {
            String line = this.queuedTasks.get(i);
            rows.add(new QueueRow(false, "#" + (i + 1) + " " + line, "排队 #" + (i + 1) + ": " + line));
        }
        return rows;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollDeltaY) {
        if (this.queueExpanded) {
            int px = this.leftPos + this.imageWidth + 4;
            int py = this.topPos + 130;
            if (mouseX >= px && mouseX <= px + QUEUE_EXPANDED_WIDTH
                    && mouseY >= py && mouseY <= py + QUEUE_PANEL_HEIGHT) {
                int totalRows = buildQueueDisplayRows().size();
                int maxScroll = Math.max(0, totalRows - QUEUE_VISIBLE_ROWS);
                if (maxScroll > 0) {
                    int delta = scrollDeltaY > 0 ? -1 : 1;
                    this.queueScroll = Math.max(0, Math.min(maxScroll, this.queueScroll + delta));
                    return true;
                }
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollDeltaY);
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

        int curioCount = this.menu.curioSlotCount();
        if (curioCount > 0) {
            int cols = curioCount > 8 ? 2 : 1;
            int rows = (curioCount + cols - 1) / cols;
            int panelW = cols * 18 + 12;
            int panelH = rows * 18 + 28;
            int panelX = x - panelW - 4;
            graphics.fill(panelX, y, panelX + panelW, y + panelH, 0xFFC6C6C6);
            graphics.fill(panelX, y, panelX + panelW, y + 1, 0xFFFFFFFF);
            graphics.fill(panelX, y, panelX + 1, y + panelH, 0xFFFFFFFF);
            graphics.fill(panelX, y + panelH - 1, panelX + panelW, y + panelH, 0xFF555555);
            graphics.fill(panelX + panelW - 1, y, panelX + panelW, y + panelH, 0xFF555555);
            graphics.text(this.font, Component.literal("饰品"), panelX + 6, y + 8, 0xFF404040, false);
        }

        // 绘制所有槽位凹陷底框（装备与副手空槽由原版 Slot.getNoItemIcon() 自动渲染精美底图）
        for (int i = 0; i < this.menu.slots.size(); i++) {
            Slot slot = this.menu.slots.get(i);
            int sx = x + slot.x - 1;
            int sy = y + slot.y - 1;
            drawSlotFrame(graphics, sx, sy, i == 32); // slot 32 为假人主手 0 号格，金色高亮
        }

        // 右侧实时状态栏：显示假人血量、盔甲值与饱食度
        drawStatusSidebar(graphics, x + w + 4, y);

        // 展开态时绘制假人原语任务队列完整列表面板（支持滚轮滚动与悬浮完整参数预览）
        this.hoveredQueueFullLine = null;
        if (this.queueExpanded) {
            drawTaskQueuePanel(graphics, x + w + 4, y + 130, mouseX, mouseY);
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        if (this.queueExpanded && this.hoveredQueueFullLine != null && !this.hoveredQueueFullLine.isEmpty()) {
            String tip = this.hoveredQueueFullLine;
            int tw = this.font.width(tip) + 8;
            int th = 14;
            int tx = Math.min(mouseX + 10, this.width - tw - 4);
            int ty = Math.max(4, mouseY - 16);
            graphics.fill(tx - 1, ty - 1, tx + tw + 1, ty + th + 1, 0xFF100010);
            graphics.fill(tx, ty, tx + tw, ty + th, 0xF0181822);
            graphics.text(this.font, Component.literal(tip), tx + 4, ty + 3, 0xFFF0F0F0, false);
        }
    }

    private void drawTaskQueuePanel(GuiGraphicsExtractor graphics, int px, int py, int mouseX, int mouseY) {
        int pw = QUEUE_EXPANDED_WIDTH;
        int ph = QUEUE_PANEL_HEIGHT;
        // 经典 MC 浅灰立体面板
        graphics.fill(px, py, px + pw, py + ph, 0xFFC6C6C6);
        graphics.fill(px, py, px + pw - 1, py + 2, 0xFFFFFFFF);
        graphics.fill(px, py, px + 2, py + ph - 1, 0xFFFFFFFF);
        graphics.fill(px + 1, py + ph - 2, px + pw, py + ph, 0xFF555555);
        graphics.fill(px + pw - 2, py + 1, px + pw, py + ph, 0xFF555555);

        String header = "运行 " + this.runningTasks.size() + " · 排队 " + this.queuedTasks.size();
        graphics.text(this.font, Component.literal(header), px + 6, py + 5, 0xFF303030, false);
        graphics.fill(px + 5, py + 16, px + pw - 5, py + 17, 0xFF8B8B8B);

        // 内嵌暗色列表底框
        int listX = px + 5;
        int listY = py + 19;
        int listW = pw - 10;
        int listH = ph - 24;
        graphics.fill(listX, listY, listX + listW, listY + listH, 0xFF2B2B2B);

        List<QueueRow> rows = buildQueueDisplayRows();
        if (rows.isEmpty()) {
            graphics.text(this.font, Component.literal("当前空闲（无任务）"), listX + 6, listY + 6, 0xFF9E9E9E, false);
            return;
        }

        int maxScroll = Math.max(0, rows.size() - QUEUE_VISIBLE_ROWS);
        if (this.queueScroll > maxScroll) {
            this.queueScroll = maxScroll;
        }
        boolean hasScrollbar = maxScroll > 0;
        int textMaxW = listW - (hasScrollbar ? 12 : 6);

        int end = Math.min(rows.size(), this.queueScroll + QUEUE_VISIBLE_ROWS);
        for (int i = this.queueScroll; i < end; i++) {
            int visualIdx = i - this.queueScroll;
            int ry = listY + 2 + visualIdx * QUEUE_ROW_HEIGHT;
            QueueRow row = rows.get(i);
            boolean hovered = mouseX >= listX && mouseX <= listX + textMaxW + 4
                    && mouseY >= ry && mouseY < ry + QUEUE_ROW_HEIGHT;
            if (hovered) {
                graphics.fill(listX + 1, ry - 1, listX + listW - (hasScrollbar ? 6 : 1), ry + QUEUE_ROW_HEIGHT - 1, 0xFF3D3D4A);
                this.hoveredQueueFullLine = row.fullText();
            }
            String clipped = this.font.plainSubstrByWidth(row.displayText(), textMaxW);
            if (clipped.length() < row.displayText().length() && clipped.length() > 1) {
                clipped = clipped.substring(0, clipped.length() - 1) + "…";
            }
            int color = row.running() ? 0xFF7CFC7C : 0xFFFFD27D;
            graphics.text(this.font, Component.literal(clipped), listX + 3, ry, color, false);
        }

        // 列表超出可视行数时绘制右侧滚动条
        if (hasScrollbar) {
            int sbX = listX + listW - 5;
            int sbY = listY + 2;
            int sbH = listH - 4;
            graphics.fill(sbX, sbY, sbX + 3, sbY + sbH, 0xFF1A1A1A);
            int thumbH = Math.max(10, Math.round((float) sbH * QUEUE_VISIBLE_ROWS / rows.size()));
            int thumbY = sbY + Math.round((float) (sbH - thumbH) * this.queueScroll / maxScroll);
            graphics.fill(sbX, thumbY, sbX + 3, thumbY + thumbH, 0xFFB0B0B0);
        }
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
