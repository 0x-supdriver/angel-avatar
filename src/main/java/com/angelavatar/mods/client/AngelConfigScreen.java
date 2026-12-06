package com.angelavatar.mods.client;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.google.gson.reflect.TypeToken;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import com.angelavatar.mods.config.AvatarBehaviorOverride;
import com.angelavatar.mods.config.BehaviorConfig;
import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.network.AngelNetwork;

/**
 * AngelAvatar 原生双端配置与假人管理界面（0 第三方依赖，强制 OP2 权限校验）：
 * <ul>
 *   <li>Tab 0：全局行为配置（写回服务端 behavior.yml）</li>
 *   <li>Tab 1：假人管理（models.yml 可视化列表、新增、编辑、热上线与删除）</li>
 *   <li>Tab 2：单实例稀疏配置（仅覆写与全局不同项，未覆写项显示“继承全局”）</li>
 * </ul>
 */
public final class AngelConfigScreen extends Screen {

    private static final Type MODEL_LIST_TYPE = new TypeToken<List<ModelEntry>>() {}.getType();

    private final Screen parent;
    private final boolean offlinePreview;
    private int activeTab;
    private String focusPlayerId;

    // 服务端快照工作副本
    private BehaviorConfig globalDraft;
    private AvatarBehaviorOverride overrideDraft;
    private List<ModelEntry> modelsList;

    // Tab 1（假人管理）表单输入框
    private int selectedModelIdx = -1;
    private EditBox boxDisplayName;
    private EditBox boxPlayerId;
    private EditBox boxYsmModel;
    private EditBox boxSkin2d;
    private EditBox boxAstrbotUrl;
    private EditBox boxAstrbotId;
    private EditBox boxAstrbotToken;

    private String statusBanner = "";

    /** 离线/主菜单预览入口（由 Mods -> Config 调用）。 */
    public static AngelConfigScreen offline(Screen parent) {
        return new AngelConfigScreen(parent, true, 0, "", BehaviorConfig.DEFAULTS, new AvatarBehaviorOverride(), List.of());
    }

    /** 联机/单人世界实时快照入口（由 ConfigSnapshotPayload 调用）。 */
    public static AngelConfigScreen fromSnapshot(Screen parent, AngelNetwork.ConfigSnapshotPayload payload) {
        BehaviorConfig global = AngelNetwork.GSON.fromJson(payload.globalBehaviorJson(), BehaviorConfig.class);
        if (global == null) global = BehaviorConfig.DEFAULTS;
        AvatarBehaviorOverride ov = AngelNetwork.GSON.fromJson(payload.overrideJson(), AvatarBehaviorOverride.class);
        if (ov == null) ov = new AvatarBehaviorOverride();
        List<ModelEntry> models = AngelNetwork.GSON.fromJson(payload.modelsJson(), MODEL_LIST_TYPE);
        if (models == null) models = new ArrayList<>();
        return new AngelConfigScreen(parent, false, payload.focusTab(), payload.focusPlayerId(), global, ov, models);
    }

    private AngelConfigScreen(Screen parent, boolean offlinePreview, int activeTab, String focusPlayerId,
                              BehaviorConfig globalDraft, AvatarBehaviorOverride overrideDraft, List<ModelEntry> models) {
        super(Component.literal("AngelAvatar 配置中心（OP2）"));
        this.parent = parent;
        this.offlinePreview = offlinePreview;
        this.activeTab = Math.max(0, Math.min(2, activeTab));
        this.focusPlayerId = focusPlayerId != null ? focusPlayerId : "";
        this.globalDraft = globalDraft;
        this.overrideDraft = overrideDraft;
        this.modelsList = new ArrayList<>(models);
        syncSelectedModelIdx();
    }

    public void applySnapshot(AngelNetwork.ConfigSnapshotPayload payload) {
        BehaviorConfig global = AngelNetwork.GSON.fromJson(payload.globalBehaviorJson(), BehaviorConfig.class);
        if (global != null) this.globalDraft = global;
        AvatarBehaviorOverride ov = AngelNetwork.GSON.fromJson(payload.overrideJson(), AvatarBehaviorOverride.class);
        if (ov != null) this.overrideDraft = ov;
        List<ModelEntry> models = AngelNetwork.GSON.fromJson(payload.modelsJson(), MODEL_LIST_TYPE);
        if (models != null) this.modelsList = new ArrayList<>(models);
        if (payload.focusPlayerId() != null && !payload.focusPlayerId().isEmpty()) {
            this.focusPlayerId = payload.focusPlayerId();
        }
        this.activeTab = Math.max(0, Math.min(2, payload.focusTab()));
        syncSelectedModelIdx();
        this.statusBanner = "§a已同步服务端最新配置";
        this.rebuildWidgets();
    }

    private void syncSelectedModelIdx() {
        selectedModelIdx = -1;
        for (int i = 0; i < modelsList.size(); i++) {
            if (modelsList.get(i).playerId().equals(focusPlayerId)) {
                selectedModelIdx = i;
                return;
            }
        }
        if (!modelsList.isEmpty()) {
            selectedModelIdx = 0;
            if (focusPlayerId.isEmpty()) {
                focusPlayerId = modelsList.get(0).playerId();
            }
        }
    }

    @Override
    protected void init() {
        super.init();
        int panelW = Math.min(380, this.width - 20);
        int left = (this.width - panelW) / 2;
        int top = 16;

        if (offlinePreview) {
            this.addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose())
                    .bounds(this.width / 2 - 50, this.height / 2 + 24, 100, 20)
                    .build());
            return;
        }

        // 顶部 3 个标签页
        int tabW = (panelW - 12) / 3;
        this.addRenderableWidget(Button.builder(
                        Component.literal(activeTab == 0 ? "§e[全局行为配置]" : "全局行为配置"),
                        b -> { activeTab = 0; rebuildWidgets(); })
                .bounds(left, top + 16, tabW, 20).build());
        this.addRenderableWidget(Button.builder(
                        Component.literal(activeTab == 1 ? "§e[假人管理 (" + modelsList.size() + ")]" : "假人管理 (" + modelsList.size() + ")"),
                        b -> { activeTab = 1; rebuildWidgets(); })
                .bounds(left + tabW + 6, top + 16, tabW, 20).build());
        this.addRenderableWidget(Button.builder(
                        Component.literal(activeTab == 2 ? "§e[单实例覆盖]" : "单实例覆盖"),
                        b -> {
                            activeTab = 2;
                            if (!focusPlayerId.isEmpty()) {
                                ClientPacketDistributor.sendToServer(new AngelNetwork.RequestConfigPayload(2, focusPlayerId));
                            } else {
                                rebuildWidgets();
                            }
                        })
                .bounds(left + (tabW + 6) * 2, top + 16, tabW, 20).build());

        int contentTop = top + 44;
        switch (activeTab) {
            case 0 -> initGlobalTab(left, contentTop, panelW);
            case 1 -> initModelsTab(left, contentTop, panelW);
            case 2 -> initOverrideTab(left, contentTop, panelW);
        }

        // 底部关闭按钮
        this.addRenderableWidget(Button.builder(Component.literal("关闭"), b -> onClose())
                .bounds(left + panelW - 60, this.height - 28, 60, 20).build());
    }

    // ==================== Tab 0：全局行为配置 ====================

    private void initGlobalTab(int left, int y, int w) {
        int colW = (w - 8) / 2;
        int col2 = left + colW + 8;
        int rowH = 22;

        // 左列：生存与交互权限
        addToggleBtn(left, y, colW, "低血保命反射", globalDraft.survivalReflexEnabled(),
                v -> globalDraft = withGlobal(v, null, null, null, null, null, null, null, null, null, null, null, null, null, null));
        addToggleBtn(left, y + rowH, colW, "允许修改地形", globalDraft.allowWorldModify(),
                v -> globalDraft = withGlobal(null, null, v, null, null, null, null, null, null, null, null, null, null, null, null));
        addCycleBtn(left, y + rowH * 2, colW,
                "保命血量线: " + String.format(Locale.ROOT, "%.0f%%", globalDraft.lowHealthRatio() * 100),
                () -> {
                    double next = globalDraft.lowHealthRatio() + 0.10D;
                    if (next > 0.75D) next = 0.20D;
                    globalDraft = withGlobal(null, Math.round(next * 100.0D) / 100.0D, null, null, null, null, null, null, null, null, null, null, null, null, null);
                });
        addToggleBtn(left, y + rowH * 3, colW, "悬崖自动潜行", globalDraft.edgeAutoSneak(),
                v -> globalDraft = withGlobal(null, null, null, v, null, null, null, null, null, null, null, null, null, null, null));
        addCycleBtn(left, y + rowH * 4, colW,
                "玩家背包权限: " + accessLabel(globalDraft.playerInventoryAccess()),
                () -> {
                    String next = switch (globalDraft.playerInventoryAccess()) {
                        case BehaviorConfig.INV_READ_WRITE -> BehaviorConfig.INV_READ_ONLY;
                        case BehaviorConfig.INV_READ_ONLY -> BehaviorConfig.INV_OP_ONLY;
                        default -> BehaviorConfig.INV_READ_WRITE;
                    };
                    globalDraft = withGlobal(null, null, null, null, null, null, null, null, next, null, null, null, null, null, null);
                });
        addToggleBtn(left, y + rowH * 5, colW, "睡觉人数豁免", globalDraft.exemptFromSleepRatio(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, v, null, null, null, null, null));

        // 右列：IDLE 待机池总控与 5 项子开关
        addToggleBtn(col2, y, colW, "IDLE 待机总开关", globalDraft.idleFidgetEnabled(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, v, null, null, null, null, null, null, null, null));
        addCycleBtn(col2, y + rowH, colW,
                "待机触发概率: " + String.format(Locale.ROOT, "%.0f%%", globalDraft.idleFidgetChance() * 100),
                () -> {
                    double next = globalDraft.idleFidgetChance() + 0.15D;
                    if (next > 1.01D) next = 0.20D;
                    globalDraft = withGlobal(null, null, null, null, null, null, null, Math.min(1.0D, Math.round(next * 100.0D) / 100.0D), null, null, null, null, null, null, null);
                });
        addToggleBtn(col2, y + rowH * 2, colW, "待机·低头翻包", globalDraft.idleFidgetBag(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, v, null, null, null, null));
        addToggleBtn(col2, y + rowH * 3, colW, "待机·四处张望", globalDraft.idleLookAround(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, v, null, null, null));
        addToggleBtn(col2, y + rowH * 4, colW, "待机·蹲起小跳", globalDraft.idleCrouchJump(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, v, null, null));
        int halfW = (colW - 4) / 2;
        addToggleBtn(col2, y + rowH * 5, halfW, "空挥", globalDraft.idleAirSwing(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, v, null));
        addToggleBtn(col2 + halfW + 4, y + rowH * 5, halfW, "翻箱", globalDraft.idlePeekContainer(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, v));

        // 底部保存
        this.addRenderableWidget(Button.builder(Component.literal("§a保存全局配置（立即热生效）"), b -> {
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_GLOBAL, focusPlayerId, AngelNetwork.GSON.toJson(globalDraft)));
            this.statusBanner = "§e正在保存全局配置...";
        }).bounds(left, this.height - 28, 170, 20).build());
    }

    // ==================== Tab 1：假人管理（models.yml 增删改） ====================

    private void initModelsTab(int left, int y, int w) {
        int listW = 112;
        int formX = left + listW + 10;
        int formW = w - listW - 10;

        // 左侧：[+ 新增假人] + 已有假人按钮列表
        this.addRenderableWidget(Button.builder(Component.literal("§a+ 新增假人"), b -> {
            selectedModelIdx = -1;
            int nextNum = modelsList.size() + 1;
            String newId = String.format(Locale.ROOT, "angel_avatar_%03d", nextNum);
            fillModelBoxes(new ModelEntry("天使" + nextNum + "号机", newId, "default", "", "", "", ""));
            statusBanner = "§e已新建草稿，填写后点击下方【保存并上线】";
        }).bounds(left, y, listW, 18).build());

        int maxVisible = Math.min(modelsList.size(), 6);
        for (int i = 0; i < maxVisible; i++) {
            final int idx = i;
            ModelEntry m = modelsList.get(i);
            String label = (idx == selectedModelIdx ? "§e> " : "") + m.displayName();
            this.addRenderableWidget(Button.builder(Component.literal(label), b -> {
                selectedModelIdx = idx;
                focusPlayerId = m.playerId();
                fillModelBoxes(m);
                rebuildWidgets();
            }).bounds(left, y + 22 + i * 20, listW, 18).build());
        }

        // 右侧：7 个表单输入框
        int labelW = 66;
        int boxX = formX + labelW;
        int boxW = formW - labelW;
        boxDisplayName = addLabeledBox(boxX, y, boxW, "显示名");
        boxPlayerId = addLabeledBox(boxX, y + 20, boxW, "PlayerID");
        boxYsmModel = addLabeledBox(boxX, y + 40, boxW, "3D模型名");
        boxSkin2d = addLabeledBox(boxX, y + 60, boxW, "2D皮肤名");
        boxAstrbotUrl = addLabeledBox(boxX, y + 80, boxW, "WS地址");
        boxAstrbotId = addLabeledBox(boxX, y + 100, boxW, "BotID");
        boxAstrbotToken = addLabeledBox(boxX, y + 120, boxW, "Token");

        if (selectedModelIdx >= 0 && selectedModelIdx < modelsList.size()) {
            fillModelBoxes(modelsList.get(selectedModelIdx));
        } else {
            fillModelBoxes(new ModelEntry("新假人", "angel_avatar_new", "default", "", "", "", ""));
        }

        // 底部动作按钮
        this.addRenderableWidget(Button.builder(Component.literal("§a保存并上线"), b -> {
            String pid = boxPlayerId.getValue().trim();
            if (pid.isEmpty()) {
                statusBanner = "§cPlayerID 不能为空！";
                return;
            }
            ModelEntry entry = new ModelEntry(
                    boxDisplayName.getValue().trim().isEmpty() ? pid : boxDisplayName.getValue().trim(),
                    pid,
                    boxYsmModel.getValue().trim(),
                    boxSkin2d.getValue().trim(),
                    boxAstrbotUrl.getValue().trim(),
                    boxAstrbotId.getValue().trim(),
                    boxAstrbotToken.getValue().trim()
            );
            focusPlayerId = pid;
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_MODEL_UPSERT, pid, AngelNetwork.GSON.toJson(entry)));
            statusBanner = "§e正在保存并上线 " + entry.displayName() + "...";
        }).bounds(left, this.height - 28, 86, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("配置此假人"), b -> {
            if (selectedModelIdx >= 0 && selectedModelIdx < modelsList.size()) {
                focusPlayerId = modelsList.get(selectedModelIdx).playerId();
                ClientPacketDistributor.sendToServer(new AngelNetwork.RequestConfigPayload(2, focusPlayerId));
            }
        }).bounds(left + 92, this.height - 28, 78, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("§c删除假人"), b -> {
            String pid = boxPlayerId.getValue().trim();
            if (!pid.isEmpty()) {
                ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                        AngelNetwork.SaveConfigPayload.KIND_MODEL_DELETE, pid, ""));
                statusBanner = "§e正在移除假人 " + pid + "...";
            }
        }).bounds(left + 176, this.height - 28, 70, 20).build());
    }

    private EditBox addLabeledBox(int x, int y, int w, String hint) {
        EditBox box = new EditBox(this.font, x, y, w, 16, Component.literal(hint));
        box.setMaxLength(128);
        this.addRenderableWidget(box);
        return box;
    }

    private void fillModelBoxes(ModelEntry m) {
        if (boxDisplayName == null) return;
        boxDisplayName.setValue(m.displayName());
        boxPlayerId.setValue(m.playerId());
        boxYsmModel.setValue(m.ysmModelName());
        boxSkin2d.setValue(m.skinId());
        boxAstrbotUrl.setValue(m.astrbotUrl());
        boxAstrbotId.setValue(m.astrbotId());
        boxAstrbotToken.setValue(m.astrbotToken());
    }

    // ==================== Tab 2：单实例稀疏覆盖（Override-Only） ====================

    private void initOverrideTab(int left, int y, int w) {
        if (focusPlayerId.isEmpty()) {
            return;
        }
        int colW = (w - 8) / 2;
        int col2 = left + colW + 8;
        int rowH = 22;

        addTriStateBtn(left, y, colW, "低血保命", overrideDraft.survivalReflexEnabled, globalDraft.survivalReflexEnabled(),
                v -> overrideDraft.survivalReflexEnabled = v);
        addTriStateBtn(left, y + rowH, colW, "修改地形", overrideDraft.allowWorldModify, globalDraft.allowWorldModify(),
                v -> overrideDraft.allowWorldModify = v);
        addTriStateBtn(left, y + rowH * 2, colW, "悬崖潜行", overrideDraft.edgeAutoSneak, globalDraft.edgeAutoSneak(),
                v -> overrideDraft.edgeAutoSneak = v);
        addTriStateBtn(left, y + rowH * 3, colW, "睡觉豁免", overrideDraft.exemptFromSleepRatio, globalDraft.exemptFromSleepRatio(),
                v -> overrideDraft.exemptFromSleepRatio = v);
        addCycleBtn(left, y + rowH * 4, colW,
                "背包权限: " + (overrideDraft.playerInventoryAccess == null
                        ? "§7继承(" + accessLabel(globalDraft.playerInventoryAccess()) + ")"
                        : "§e" + accessLabel(overrideDraft.playerInventoryAccess)),
                () -> {
                    if (overrideDraft.playerInventoryAccess == null) {
                        overrideDraft.playerInventoryAccess = BehaviorConfig.INV_READ_WRITE;
                    } else if (BehaviorConfig.INV_READ_WRITE.equals(overrideDraft.playerInventoryAccess)) {
                        overrideDraft.playerInventoryAccess = BehaviorConfig.INV_READ_ONLY;
                    } else if (BehaviorConfig.INV_READ_ONLY.equals(overrideDraft.playerInventoryAccess)) {
                        overrideDraft.playerInventoryAccess = BehaviorConfig.INV_OP_ONLY;
                    } else {
                        overrideDraft.playerInventoryAccess = null;
                    }
                });

        addTriStateBtn(col2, y, colW, "待机总控", overrideDraft.idleFidgetEnabled, globalDraft.idleFidgetEnabled(),
                v -> overrideDraft.idleFidgetEnabled = v);
        addTriStateBtn(col2, y + rowH, colW, "待机·翻包", overrideDraft.idleFidgetBag, globalDraft.idleFidgetBag(),
                v -> overrideDraft.idleFidgetBag = v);
        addTriStateBtn(col2, y + rowH * 2, colW, "待机·张望", overrideDraft.idleLookAround, globalDraft.idleLookAround(),
                v -> overrideDraft.idleLookAround = v);
        addTriStateBtn(col2, y + rowH * 3, colW, "待机·蹲跳", overrideDraft.idleCrouchJump, globalDraft.idleCrouchJump(),
                v -> overrideDraft.idleCrouchJump = v);
        int halfW = (colW - 4) / 2;
        addTriStateBtn(col2, y + rowH * 4, halfW, "空挥", overrideDraft.idleAirSwing, globalDraft.idleAirSwing(),
                v -> overrideDraft.idleAirSwing = v);
        addTriStateBtn(col2 + halfW + 4, y + rowH * 4, halfW, "翻箱", overrideDraft.idlePeekContainer, globalDraft.idlePeekContainer(),
                v -> overrideDraft.idlePeekContainer = v);

        this.addRenderableWidget(Button.builder(Component.literal("§a保存单实例覆盖"), b -> {
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_OVERRIDE, focusPlayerId, AngelNetwork.GSON.toJson(overrideDraft)));
            statusBanner = "§e正在保存 " + focusPlayerId + " 的单实例覆盖...";
        }).bounds(left, this.height - 28, 116, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("§e全部恢复继承全局"), b -> {
            overrideDraft = new AvatarBehaviorOverride();
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_OVERRIDE, focusPlayerId, AngelNetwork.GSON.toJson(overrideDraft)));
            statusBanner = "§e已清空覆盖，恢复继承全局配置...";
        }).bounds(left + 122, this.height - 28, 126, 20).build());
    }

    private void addToggleBtn(int x, int y, int w, String label, boolean cur, java.util.function.Consumer<Boolean> setter) {
        this.addRenderableWidget(Button.builder(
                Component.literal(label + ": " + (cur ? "§a开" : "§c关")),
                b -> { setter.accept(!cur); rebuildWidgets(); }
        ).bounds(x, y, w, 18).build());
    }

    private void addTriStateBtn(int x, int y, int w, String label, Boolean ov, boolean globalVal,
                                java.util.function.Consumer<Boolean> setter) {
        String stateText;
        if (ov == null) {
            stateText = "§7继承(" + (globalVal ? "开" : "关") + ")";
        } else {
            stateText = ov ? "§e覆写:§a开" : "§e覆写:§c关";
        }
        this.addRenderableWidget(Button.builder(
                Component.literal(label + ": " + stateText),
                b -> {
                    Boolean next = (ov == null) ? Boolean.TRUE : (ov ? Boolean.FALSE : null);
                    setter.accept(next);
                    rebuildWidgets();
                }
        ).bounds(x, y, w, 18).build());
    }

    private void addCycleBtn(int x, int y, int w, String text, Runnable action) {
        this.addRenderableWidget(Button.builder(Component.literal(text), b -> {
            action.run();
            rebuildWidgets();
        }).bounds(x, y, w, 18).build());
    }

    private static String accessLabel(String access) {
        if (BehaviorConfig.INV_READ_ONLY.equals(access)) return "仅查看";
        if (BehaviorConfig.INV_OP_ONLY.equals(access)) return "仅OP2";
        return "可读可写";
    }

    private BehaviorConfig withGlobal(
            Boolean reflex, Double lowHp, Boolean worldMod, Boolean edgeSneak,
            Integer dropBonus, Double kiteBias, Boolean idleEn, Double idleChance,
            String invAccess, Boolean sleepExempt,
            Boolean bag, Boolean look, Boolean crouch, Boolean swing, Boolean peek
    ) {
        BehaviorConfig g = globalDraft;
        return new BehaviorConfig(
                reflex != null ? reflex : g.survivalReflexEnabled(),
                lowHp != null ? lowHp : g.lowHealthRatio(),
                worldMod != null ? worldMod : g.allowWorldModify(),
                g.reflexCooldownSeconds(),
                edgeSneak != null ? edgeSneak : g.edgeAutoSneak(),
                g.pathfindingMaxExpansions(),
                dropBonus != null ? dropBonus : g.maxDropBonus(),
                kiteBias != null ? kiteBias : g.kiteDistanceBias(),
                idleEn != null ? idleEn : g.idleFidgetEnabled(),
                g.idleFidgetIntervalMinSeconds(),
                g.idleFidgetIntervalMaxSeconds(),
                idleChance != null ? idleChance : g.idleFidgetChance(),
                g.idleFidgetDurationMinSeconds(),
                g.idleFidgetDurationMaxSeconds(),
                invAccess != null ? invAccess : g.playerInventoryAccess(),
                sleepExempt != null ? sleepExempt : g.exemptFromSleepRatio(),
                bag != null ? bag : g.idleFidgetBag(),
                look != null ? look : g.idleLookAround(),
                crouch != null ? crouch : g.idleCrouchJump(),
                swing != null ? swing : g.idleAirSwing(),
                peek != null ? peek : g.idlePeekContainer()
        );
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        int panelW = Math.min(380, this.width - 20);
        int left = (this.width - panelW) / 2;

        graphics.centeredText(this.font, this.title, this.width / 2, 6, 0xFFFFFFFF);
        if (offlinePreview) {
            graphics.centeredText(this.font, "请进入世界后使用（需 OP2 权限）", this.width / 2, this.height / 2 - 14, 0xFFFFFF55);
            graphics.centeredText(this.font, "游戏内可通过 Mods->Config、/angela ui 或右键假人打开", this.width / 2, this.height / 2 + 2, 0xFFCCCCCC);
            return;
        }
        if (activeTab == 1) {
            int formX = left + 122;
            String[] labels = {"显示名", "PlayerID", "3D模型名", "2D皮肤名", "WS地址", "BotID", "Token"};
            for (int i = 0; i < labels.length; i++) {
                graphics.text(this.font, labels[i], formX, 64 + i * 20, 0xFFE0E0E0, false);
            }
        } else if (activeTab == 2) {
            String hint = focusPlayerId.isEmpty()
                    ? "§c请先在【假人管理】选择一个假人，或右键游戏内假人进入"
                    : "§b当前编辑假人: " + focusPlayerId + " §7（未覆写项自动继承全局默认）";
            graphics.text(this.font, hint, left, 48, 0xFFFFFFFF, false);
        }
        if (!statusBanner.isEmpty()) {
            graphics.text(this.font, statusBanner, left, this.height - 42, 0xFFFFFFFF, false);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }
}
