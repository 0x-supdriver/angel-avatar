package com.angelavatar.mods.client;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import com.google.gson.reflect.TypeToken;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import com.angelavatar.mods.config.AvatarBehaviorOverride;
import com.angelavatar.mods.config.BehaviorConfig;
import com.angelavatar.mods.config.CollectorPolicy;
import com.angelavatar.mods.config.ModSettings;
import com.angelavatar.mods.config.NetworkConfig;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.config.TelemetryConfig;
import com.angelavatar.mods.network.AngelNetwork;

/**
 * AngelAvatar 原生双模式配置界面（0 第三方依赖，键位设置页风格滚轮滚动 + 分类标题）：
 * <ul>
 *   <li><b>独立单实例模式</b>（点击假人背包齿轮图标进入）：仅展示当前假人的全部 19 项可覆写配置，不混入任何全局 Tab；</li>
 *   <li><b>全局配置模式</b>（点击地球仪齿轮 / {@code /angela ui} / {@code Mods -> Config} 进入）：
 *       顶部 4 个全局配置文件 Tab（通用 / 行为 / 采集 / 假人列表），每个配置页均支持分类标题 + 滚轮上下滚动。</li>
 * </ul>
 */
public final class AngelConfigScreen extends Screen {

    private static final Type MODEL_LIST_TYPE = new TypeToken<List<ModelEntry>>() {}.getType();
    private static final String[] COLLECTOR_NAMES = {
            "pose", "vitals", "runtime", "hands", "hotbar", "inventory", "world_env", "entities", "sight_player"
    };

    private final Screen parent;
    private final boolean offlinePreview;
    /** true = 纯单实例覆盖模式；false = 纯全局配置模式（4 个配置文件 Tab）。 */
    private boolean perAvatarMode;
    private int globalTab; // 0=common, 1=behavior, 2=telemetry, 3=models
    private String focusPlayerId;

    private ModSettings commonDraft;
    private BehaviorConfig globalDraft;
    private TelemetryConfig.SnapshotDto telemetryDraft;
    private AvatarBehaviorOverride overrideDraft;
    private List<ModelEntry> modelsList;

    // 滚动视口状态（类 MC 键位设置页 KeyBindsList）
    private int scrollY = 0;
    private int contentHeight = 0;
    private int listTop = 44;
    private int listBottom = 200;
    private int panelLeft = 0;
    private int panelWidth = 390;

    private record ScrollWidget(AbstractWidget widget, int baseY) {}
    private record ScrollText(int x, int baseY, String text, int color, boolean centered) {}

    private final List<ScrollWidget> scrollWidgets = new ArrayList<>();
    private final List<ScrollText> scrollTexts = new ArrayList<>();

    private ModelEntry.Mode mode = ModelEntry.Mode.MOD_TO_BOT_WS;
    private final Button[] modeButtons = new Button[ModelEntry.Mode.values().length];
    private NetworkConfig network = NetworkConfig.disabled();
    private String listenerStatus = "";
    private List<String> connectedIds = List.of();
    private String originalId = "";
    private boolean editingModel;
    private int selectedModelIdx = -1;
    private EditBox boxDisplayName;
    private EditBox boxPlayerId;
    private EditBox boxYsmModel;
    private EditBox boxSkin2d;
    private EditBox boxAstrbotUrl;
    private EditBox boxAstrbotId;
    private EditBox boxAstrbotToken;

    private String statusBanner = "";

    public static AngelConfigScreen offline(Screen parent) {
        return new AngelConfigScreen(
                parent, true, false, 0, "",
                ModSettings.DEFAULTS, BehaviorConfig.DEFAULTS,
                TelemetryConfig.DEFAULTS.toSnapshotDto(),
                new AvatarBehaviorOverride(), List.of()
        );
    }

    public static AngelConfigScreen fromSnapshot(Screen parent, AngelNetwork.ConfigSnapshotPayload payload) {
        ModSettings common = AngelNetwork.GSON.fromJson(payload.commonJson(), ModSettings.class);
        if (common == null) common = ModSettings.DEFAULTS;
        BehaviorConfig global = AngelNetwork.GSON.fromJson(payload.globalBehaviorJson(), BehaviorConfig.class);
        if (global == null) global = BehaviorConfig.DEFAULTS;
        TelemetryConfig.SnapshotDto tel = AngelNetwork.GSON.fromJson(payload.telemetryJson(), TelemetryConfig.SnapshotDto.class);
        if (tel == null) tel = TelemetryConfig.DEFAULTS.toSnapshotDto();
        AvatarBehaviorOverride ov = AngelNetwork.GSON.fromJson(payload.overrideJson(), AvatarBehaviorOverride.class);
        if (ov == null) ov = new AvatarBehaviorOverride();
        List<ModelEntry> models = AngelNetwork.GSON.fromJson(payload.modelsJson(), MODEL_LIST_TYPE);
        if (models == null) models = new ArrayList<>();

        boolean isPerAvatar = payload.focusTab() == 4 && payload.focusPlayerId() != null && !payload.focusPlayerId().isEmpty();
        int gTab = isPerAvatar ? 0 : Math.max(0, Math.min(4, payload.focusTab()));
        var screen = new AngelConfigScreen(parent, false, isPerAvatar, gTab, payload.focusPlayerId(),
                common, global, tel, ov, models);
        screen.network = AngelNetwork.GSON.fromJson(payload.networkJson(), NetworkConfig.class);
        screen.listenerStatus = payload.listenerStatus();
        screen.connectedIds = List.of(payload.connectedIds().split(","));
        return screen;
    }

    private AngelConfigScreen(Screen parent, boolean offlinePreview, boolean perAvatarMode, int globalTab,
                              String focusPlayerId, ModSettings commonDraft, BehaviorConfig globalDraft,
                              TelemetryConfig.SnapshotDto telemetryDraft,
                              AvatarBehaviorOverride overrideDraft, List<ModelEntry> models) {
        super(Component.literal("AngelAvatar 配置"));
        this.parent = parent;
        this.offlinePreview = offlinePreview;
        this.perAvatarMode = perAvatarMode;
        this.globalTab = globalTab;
        this.focusPlayerId = focusPlayerId != null ? focusPlayerId : "";
        this.commonDraft = commonDraft;
        this.globalDraft = globalDraft;
        this.telemetryDraft = telemetryDraft;
        this.overrideDraft = overrideDraft;
        this.modelsList = new ArrayList<>(models);
        syncSelectedModelIdx();
    }

    public void applySnapshot(AngelNetwork.ConfigSnapshotPayload payload) {
        ModSettings common = AngelNetwork.GSON.fromJson(payload.commonJson(), ModSettings.class);
        if (common != null) this.commonDraft = common;
        BehaviorConfig global = AngelNetwork.GSON.fromJson(payload.globalBehaviorJson(), BehaviorConfig.class);
        if (global != null) this.globalDraft = global;
        TelemetryConfig.SnapshotDto tel = AngelNetwork.GSON.fromJson(payload.telemetryJson(), TelemetryConfig.SnapshotDto.class);
        if (tel != null) this.telemetryDraft = tel;
        AvatarBehaviorOverride ov = AngelNetwork.GSON.fromJson(payload.overrideJson(), AvatarBehaviorOverride.class);
        if (ov != null) this.overrideDraft = ov;
        List<ModelEntry> models = AngelNetwork.GSON.fromJson(payload.modelsJson(), MODEL_LIST_TYPE);
        if (models != null) this.modelsList = new ArrayList<>(models);

        network = AngelNetwork.GSON.fromJson(payload.networkJson(), NetworkConfig.class);
        listenerStatus = payload.listenerStatus();
        connectedIds = List.of(payload.connectedIds().split(","));
        boolean nextPerAvatar = payload.focusTab() == 4 && payload.focusPlayerId() != null && !payload.focusPlayerId().isEmpty();
        if (nextPerAvatar != this.perAvatarMode) {
            this.scrollY = 0;
        }
        this.perAvatarMode = nextPerAvatar;
        if (!nextPerAvatar) {
            this.globalTab = Math.max(0, Math.min(4, payload.focusTab()));
        }
        if (payload.focusPlayerId() != null && !payload.focusPlayerId().isEmpty()) {
            this.focusPlayerId = payload.focusPlayerId();
        }
        syncSelectedModelIdx();
        this.statusBanner = "§a已同步服务端配置";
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

    private String resolveAvatarDisplayName() {
        for (ModelEntry m : modelsList) {
            if (m.playerId().equals(focusPlayerId)) {
                return m.displayName() + " (" + m.playerId() + ")";
            }
        }
        return focusPlayerId;
    }

    @Override
    protected void init() {
        super.init();
        scrollWidgets.clear();
        scrollTexts.clear();
        boxDisplayName = null;

        panelWidth = Math.min(400, this.width - 24);
        panelLeft = (this.width - panelWidth) / 2;
        listBottom = this.height - 44;

        if (offlinePreview) {
            this.addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose())
                    .bounds(this.width / 2 - 50, this.height / 2 + 24, 100, 20).build());
            return;
        }

        if (perAvatarMode) {
            // 纯单实例覆盖模式：顶部不显示任何全局 Tab
            listTop = 34;
            buildPerAvatarScrollList(panelLeft, panelWidth - 10);
            this.addRenderableWidget(Button.builder(Component.literal("§a保存当前假人配置"), b -> {
                ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                        AngelNetwork.SaveConfigPayload.KIND_OVERRIDE, focusPlayerId, AngelNetwork.GSON.toJson(overrideDraft)));
                statusBanner = "§e正在保存...";
            }).bounds(panelLeft, this.height - 26, 126, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal("§e全部恢复继承全局"), b -> {
                overrideDraft = new AvatarBehaviorOverride();
                ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                        AngelNetwork.SaveConfigPayload.KIND_OVERRIDE, focusPlayerId, AngelNetwork.GSON.toJson(overrideDraft)));
                statusBanner = "§e已恢复继承全局默认...";
            }).bounds(panelLeft + 132, this.height - 26, 126, 20).build());
        } else {
            listTop = 46;
            String[] tabNames = {"通用", "行为", "采集", "假人列表", "网络"};
            int gap = 4;
            int tabW = (panelWidth - gap * 4) / 5;
            for (int i = 0; i < tabNames.length; i++) {
                final int idx = i;
                String label = (globalTab == i ? "§e[" + tabNames[i] + "]" : tabNames[i]);
                this.addRenderableWidget(Button.builder(Component.literal(label), b -> {
                    if (globalTab != idx) {
                        globalTab = idx;
                        scrollY = 0;
                        rebuildWidgets();
                    }
                }).bounds(panelLeft + i * (tabW + gap), 20, tabW, 18).build());
            }

            switch (globalTab) {
                case 0 -> buildGlobalCommonScrollList(panelLeft, panelWidth - 10);
                case 1 -> buildGlobalBehaviorScrollList(panelLeft, panelWidth - 10);
                case 2 -> buildGlobalTelemetryScrollList(panelLeft, panelWidth - 10);
                case 4 -> initNetworkTab(panelLeft, panelWidth - 10);
                case 3 -> initModelsTab(panelLeft, listTop + 2, panelWidth);
            }
        }

        this.addRenderableWidget(Button.builder(Component.literal("关闭"), b -> onClose())
                .bounds(panelLeft + panelWidth - 58, this.height - 26, 58, 20).build());

        clampScrollAndSyncWidgets();
    }

    // ==================== 滚动列表：单实例全量 19 项配置 ====================

    private void buildPerAvatarScrollList(int left, int w) {
        int y = 4;
        int half = (w - 8) / 2;
        int row = 22;

        y = addSectionHeader(left, y, w, "── 生存与保命反射 ──");
        addScrollTriToggle(left, y, half, "低血保命反射", overrideDraft.survivalReflexEnabled, globalDraft.survivalReflexEnabled(),
                v -> overrideDraft.survivalReflexEnabled = v);
        addScrollTriToggle(left + half + 8, y, half, "允许修改地形", overrideDraft.allowWorldModify, globalDraft.allowWorldModify(),
                v -> overrideDraft.allowWorldModify = v);
        y += row;

        double curLowHp = overrideDraft.lowHealthRatio != null ? overrideDraft.lowHealthRatio : globalDraft.lowHealthRatio();
        addScrollOverrideNumeric(left, y, w, "保命血量阈值", overrideDraft.lowHealthRatio != null,
                String.format(Locale.ROOT, "%.0f%%", curLowHp * 100),
                () -> overrideDraft.lowHealthRatio = clamp(curLowHp - 0.05D, 0.05D, 0.90D),
                () -> overrideDraft.lowHealthRatio = clamp(curLowHp + 0.05D, 0.05D, 0.90D),
                () -> overrideDraft.lowHealthRatio = null);
        y += row;

        double curCd = overrideDraft.reflexCooldownSeconds != null ? overrideDraft.reflexCooldownSeconds : globalDraft.reflexCooldownSeconds();
        addScrollOverrideNumeric(left, y, w, "保命反射冷却", overrideDraft.reflexCooldownSeconds != null,
                String.format(Locale.ROOT, "%.1f 秒", curCd),
                () -> overrideDraft.reflexCooldownSeconds = Math.max(1.0D, curCd - 1.0D),
                () -> overrideDraft.reflexCooldownSeconds = Math.min(60.0D, curCd + 1.0D),
                () -> overrideDraft.reflexCooldownSeconds = null);
        y += row + 4;

        y = addSectionHeader(left, y, w, "── 寻路与战斗 ──");
        addScrollTriToggle(left, y, w, "悬崖自动潜行", overrideDraft.edgeAutoSneak, globalDraft.edgeAutoSneak(),
                v -> overrideDraft.edgeAutoSneak = v);
        y += row;

        int curExp = overrideDraft.pathfindingMaxExpansions != null ? overrideDraft.pathfindingMaxExpansions : globalDraft.pathfindingMaxExpansions();
        addScrollOverrideNumeric(left, y, w, "A* 最大扩展节点", overrideDraft.pathfindingMaxExpansions != null,
                String.valueOf(curExp),
                () -> overrideDraft.pathfindingMaxExpansions = Math.max(500, curExp - 500),
                () -> overrideDraft.pathfindingMaxExpansions = Math.min(10000, curExp + 500),
                () -> overrideDraft.pathfindingMaxExpansions = null);
        y += row;

        int curDrop = overrideDraft.maxDropBonus != null ? overrideDraft.maxDropBonus : globalDraft.maxDropBonus();
        addScrollOverrideNumeric(left, y, w, "额外安全落差加成", overrideDraft.maxDropBonus != null,
                curDrop + " 格",
                () -> overrideDraft.maxDropBonus = Math.max(0, curDrop - 1),
                () -> overrideDraft.maxDropBonus = Math.min(3, curDrop + 1),
                () -> overrideDraft.maxDropBonus = null);
        y += row;

        double curBias = overrideDraft.kiteDistanceBias != null ? overrideDraft.kiteDistanceBias : globalDraft.kiteDistanceBias();
        addScrollOverrideNumeric(left, y, w, "放风筝距离偏移", overrideDraft.kiteDistanceBias != null,
                String.format(Locale.ROOT, "%+.1f 格", curBias),
                () -> overrideDraft.kiteDistanceBias = clamp(curBias - 0.1D, -1.0D, 1.5D),
                () -> overrideDraft.kiteDistanceBias = clamp(curBias + 0.1D, -1.0D, 1.5D),
                () -> overrideDraft.kiteDistanceBias = null);
        y += row;

        double curKaSpin = overrideDraft.killAuraSpinSpeed != null ? overrideDraft.killAuraSpinSpeed : globalDraft.killAuraSpinSpeed();
        addScrollOverrideNumeric(left, y, w, "杀戮光环转速", overrideDraft.killAuraSpinSpeed != null,
                String.format(Locale.ROOT, "%.0f°/t", curKaSpin),
                () -> overrideDraft.killAuraSpinSpeed = clamp(curKaSpin - 5.0D, 15.0D, 165.0D),
                () -> overrideDraft.killAuraSpinSpeed = clamp(curKaSpin + 5.0D, 15.0D, 165.0D),
                () -> overrideDraft.killAuraSpinSpeed = null);
        y += row;

        int curKaInterval = overrideDraft.killAuraClickIntervalTicks != null ? overrideDraft.killAuraClickIntervalTicks : globalDraft.killAuraClickIntervalTicks();
        addScrollOverrideNumeric(left, y, w, "杀戮光环攻击间隔", overrideDraft.killAuraClickIntervalTicks != null,
                curKaInterval + " tick",
                () -> overrideDraft.killAuraClickIntervalTicks = Math.max(1, curKaInterval - 1),
                () -> overrideDraft.killAuraClickIntervalTicks = Math.min(10, curKaInterval + 1),
                () -> overrideDraft.killAuraClickIntervalTicks = null);
        y += row;

        double curKaDmg = overrideDraft.killAuraDamageScale != null ? overrideDraft.killAuraDamageScale : globalDraft.killAuraDamageScale();
        addScrollOverrideNumeric(left, y, w, "杀戮光环伤害倍率", overrideDraft.killAuraDamageScale != null,
                String.format(Locale.ROOT, "%.0f%%", curKaDmg * 100.0D),
                () -> overrideDraft.killAuraDamageScale = round2(clamp(curKaDmg - 0.1D, 0.1D, 1.0D)),
                () -> overrideDraft.killAuraDamageScale = round2(clamp(curKaDmg + 0.1D, 0.1D, 1.0D)),
                () -> overrideDraft.killAuraDamageScale = null);
        y += row + 4;

        y = addSectionHeader(left, y, w, "── 交互与权限 ──");
        addScrollTriToggle(left, y, w, "睡觉人数豁免", overrideDraft.exemptFromSleepRatio, globalDraft.exemptFromSleepRatio(),
                v -> overrideDraft.exemptFromSleepRatio = v);
        y += row;
        addScrollTriToggle(left, y, w, "合成自动递归前置", overrideDraft.craftAutoDeps, globalDraft.craftAutoDeps(),
                v -> overrideDraft.craftAutoDeps = v);
        y += row;
        addScrollTriToggle(left, y, w, "假人互听协作", overrideDraft.avatarChatEnabled, globalDraft.avatarChatEnabled(),
                v -> overrideDraft.avatarChatEnabled = v);
        y += row;
        addScrollTriToggle(left, y, w, "死亡不掉落", overrideDraft.keepInventoryOnDeath, commonDraft.keepInventoryOnDeath(),
                v -> overrideDraft.keepInventoryOnDeath = v);
        y += row;
        addScrollTriToggle(left, y, w, "允许假人 PVP", overrideDraft.enablePvp, commonDraft.enablePvp(),
                v -> overrideDraft.enablePvp = v);
        y += row;
        addScrollCycleBtn(left, y, w,
                "普通玩家背包权限: " + (overrideDraft.playerInventoryAccess == null
                        ? "§7继承(" + accessLabel(globalDraft.playerInventoryAccess()) + ")"
                        : "§e" + accessLabel(overrideDraft.playerInventoryAccess)),
                () -> {
                    if (overrideDraft.playerInventoryAccess == null) overrideDraft.playerInventoryAccess = BehaviorConfig.INV_READ_WRITE;
                    else if (BehaviorConfig.INV_READ_WRITE.equals(overrideDraft.playerInventoryAccess)) overrideDraft.playerInventoryAccess = BehaviorConfig.INV_READ_ONLY;
                    else if (BehaviorConfig.INV_READ_ONLY.equals(overrideDraft.playerInventoryAccess)) overrideDraft.playerInventoryAccess = BehaviorConfig.INV_OP_ONLY;
                    else overrideDraft.playerInventoryAccess = null;
                });
        y += row + 4;

        y = addSectionHeader(left, y, w, "── IDLE 待机小动作 ──");
        addScrollTriToggle(left, y, half, "待机总开关", overrideDraft.idleFidgetEnabled, globalDraft.idleFidgetEnabled(),
                v -> overrideDraft.idleFidgetEnabled = v);
        addScrollTriToggle(left + half + 8, y, half, "低头翻背包", overrideDraft.idleFidgetBag, globalDraft.idleFidgetBag(),
                v -> overrideDraft.idleFidgetBag = v);
        y += row;

        addScrollTriToggle(left, y, half, "四处张望", overrideDraft.idleLookAround, globalDraft.idleLookAround(),
                v -> overrideDraft.idleLookAround = v);
        addScrollTriToggle(left + half + 8, y, half, "翻箱倒柜", overrideDraft.idlePeekContainer, globalDraft.idlePeekContainer(),
                v -> overrideDraft.idlePeekContainer = v);
        y += row;

        double curChance = overrideDraft.idleFidgetChance != null ? overrideDraft.idleFidgetChance : globalDraft.idleFidgetChance();
        addScrollOverrideNumeric(left, y, w, "待机触发概率", overrideDraft.idleFidgetChance != null,
                String.format(Locale.ROOT, "%.0f%%", curChance * 100),
                () -> overrideDraft.idleFidgetChance = clamp(curChance - 0.05D, 0.0D, 1.0D),
                () -> overrideDraft.idleFidgetChance = clamp(curChance + 0.05D, 0.0D, 1.0D),
                () -> overrideDraft.idleFidgetChance = null);
        y += row;

        double curIntMin = overrideDraft.idleFidgetIntervalMinSeconds != null ? overrideDraft.idleFidgetIntervalMinSeconds : globalDraft.idleFidgetIntervalMinSeconds();
        addScrollOverrideNumeric(left, y, w, "检查最小间隔", overrideDraft.idleFidgetIntervalMinSeconds != null,
                String.format(Locale.ROOT, "%.1f 秒", curIntMin),
                () -> overrideDraft.idleFidgetIntervalMinSeconds = Math.max(1.0D, curIntMin - 1.0D),
                () -> overrideDraft.idleFidgetIntervalMinSeconds = Math.min(120.0D, curIntMin + 1.0D),
                () -> overrideDraft.idleFidgetIntervalMinSeconds = null);
        y += row;

        double curIntMax = overrideDraft.idleFidgetIntervalMaxSeconds != null ? overrideDraft.idleFidgetIntervalMaxSeconds : globalDraft.idleFidgetIntervalMaxSeconds();
        addScrollOverrideNumeric(left, y, w, "检查最大间隔", overrideDraft.idleFidgetIntervalMaxSeconds != null,
                String.format(Locale.ROOT, "%.1f 秒", curIntMax),
                () -> overrideDraft.idleFidgetIntervalMaxSeconds = Math.max(1.0D, curIntMax - 2.0D),
                () -> overrideDraft.idleFidgetIntervalMaxSeconds = Math.min(300.0D, curIntMax + 2.0D),
                () -> overrideDraft.idleFidgetIntervalMaxSeconds = null);
        y += row;

        double curDurMin = overrideDraft.idleFidgetDurationMinSeconds != null ? overrideDraft.idleFidgetDurationMinSeconds : globalDraft.idleFidgetDurationMinSeconds();
        addScrollOverrideNumeric(left, y, w, "翻找最小时长", overrideDraft.idleFidgetDurationMinSeconds != null,
                String.format(Locale.ROOT, "%.1f 秒", curDurMin),
                () -> overrideDraft.idleFidgetDurationMinSeconds = clamp(curDurMin - 0.2D, 0.2D, 5.0D),
                () -> overrideDraft.idleFidgetDurationMinSeconds = clamp(curDurMin + 0.2D, 0.2D, 5.0D),
                () -> overrideDraft.idleFidgetDurationMinSeconds = null);
        y += row;

        double curDurMax = overrideDraft.idleFidgetDurationMaxSeconds != null ? overrideDraft.idleFidgetDurationMaxSeconds : globalDraft.idleFidgetDurationMaxSeconds();
        addScrollOverrideNumeric(left, y, w, "翻找最大时长", overrideDraft.idleFidgetDurationMaxSeconds != null,
                String.format(Locale.ROOT, "%.1f 秒", curDurMax),
                () -> overrideDraft.idleFidgetDurationMaxSeconds = clamp(curDurMax - 0.5D, 0.2D, 10.0D),
                () -> overrideDraft.idleFidgetDurationMaxSeconds = clamp(curDurMax + 0.5D, 0.2D, 10.0D),
                () -> overrideDraft.idleFidgetDurationMaxSeconds = null);
        y += row + 6;

        contentHeight = y;
    }

    // ==================== 滚动列表：全局 common.yml ====================

    private void buildGlobalCommonScrollList(int left, int w) {
        int y = 4;
        int half = (w - 8) / 2;
        int row = 22;

        y = addSectionHeader(left, y, w, "── 基础规则 (common.yml) ──");
        addScrollToggle(left, y, half, "允许假人 PVP", commonDraft.enablePvp(),
                v -> commonDraft = new ModSettings(commonDraft.healthLimit(), v, commonDraft.invulnerable(),
                        commonDraft.idleDuraMinu(), commonDraft.keepInventoryOnDeath(), commonDraft.compatTeleportEnabled()));
        addScrollToggle(left + half + 8, y, half, "假人无敌模式", commonDraft.invulnerable(),
                v -> commonDraft = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(), v,
                        commonDraft.idleDuraMinu(), commonDraft.keepInventoryOnDeath(), commonDraft.compatTeleportEnabled()));
        y += row;

        addScrollToggle(left, y, w, "死亡不掉落", commonDraft.keepInventoryOnDeath(),
                v -> commonDraft = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), commonDraft.idleDuraMinu(), v,
                        commonDraft.compatTeleportEnabled()));
        y += row;

        addScrollToggle(left, y, w, "允许第三方传送兼容 (tpa/warp)", commonDraft.compatTeleportEnabled(),
                v -> commonDraft = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), commonDraft.idleDuraMinu(),
                        commonDraft.keepInventoryOnDeath(), v));
        y += row;

        addScrollNumeric(left, y, w, "血量上限 (health_limit)", commonDraft.healthLimit() + " HP",
                () -> commonDraft = new ModSettings(Math.max(2, commonDraft.healthLimit() - 2), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), commonDraft.idleDuraMinu(), commonDraft.keepInventoryOnDeath(), commonDraft.compatTeleportEnabled()),
                () -> commonDraft = new ModSettings(Math.min(200, commonDraft.healthLimit() + 2), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), commonDraft.idleDuraMinu(), commonDraft.keepInventoryOnDeath(), commonDraft.compatTeleportEnabled()));
        y += row;

        addScrollNumeric(left, y, w, "无人自动离线 (idle_dura_minu)",
                commonDraft.idleDuraMinu() == 0 ? "0（不自动离线）" : (commonDraft.idleDuraMinu() + " 分钟"),
                () -> commonDraft = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), Math.max(0, commonDraft.idleDuraMinu() - 5), commonDraft.keepInventoryOnDeath(), commonDraft.compatTeleportEnabled()),
                () -> commonDraft = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), Math.min(720, commonDraft.idleDuraMinu() + 5), commonDraft.keepInventoryOnDeath(), commonDraft.compatTeleportEnabled()));
        y += row + 4;

        contentHeight = y;

        this.addRenderableWidget(Button.builder(Component.literal("§a保存 common.yml"), b -> {
            ModSettings toSave = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(),
                    commonDraft.invulnerable(), commonDraft.idleDuraMinu(), commonDraft.keepInventoryOnDeath(), commonDraft.compatTeleportEnabled());
            commonDraft = toSave;
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_COMMON, "", AngelNetwork.GSON.toJson(toSave)));
            statusBanner = "§e正在保存 common.yml...";
        }).bounds(left, this.height - 26, 130, 20).build());
    }

    // ==================== 滚动列表：全局 behavior.yml（全量 19 项） ====================

    private void buildGlobalBehaviorScrollList(int left, int w) {
        int y = 4;
        int half = (w - 8) / 2;
        int row = 22;

        y = addSectionHeader(left, y, w, "── 生存与保命反射 ──");
        addScrollToggle(left, y, half, "低血保命反射", globalDraft.survivalReflexEnabled(),
                v -> globalDraft = withGlobal(v, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));
        addScrollToggle(left + half + 8, y, half, "允许修改地形", globalDraft.allowWorldModify(),
                v -> globalDraft = withGlobal(null, null, v, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));
        y += row;

        addScrollNumeric(left, y, w, "保命血量阈值",
                String.format(Locale.ROOT, "%.0f%%", globalDraft.lowHealthRatio() * 100),
                () -> globalDraft = withGlobal(null, clamp(globalDraft.lowHealthRatio() - 0.05D, 0.05D, 0.90D), null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                () -> globalDraft = withGlobal(null, clamp(globalDraft.lowHealthRatio() + 0.05D, 0.05D, 0.90D), null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));
        y += row;

        addScrollNumeric(left, y, w, "保命反射冷却",
                String.format(Locale.ROOT, "%.1f 秒", globalDraft.reflexCooldownSeconds()),
                () -> globalDraft = withGlobal(null, null, null, Math.max(1.0D, globalDraft.reflexCooldownSeconds() - 1.0D), null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                () -> globalDraft = withGlobal(null, null, null, Math.min(60.0D, globalDraft.reflexCooldownSeconds() + 1.0D), null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));
        y += row + 4;

        y = addSectionHeader(left, y, w, "── 寻路与战斗 ──");
        addScrollToggle(left, y, w, "悬崖自动潜行", globalDraft.edgeAutoSneak(),
                v -> globalDraft = withGlobal(null, null, null, null, v, null, null, null, null, null, null, null, null, null, null, null, null, null, null));
        y += row;

        addScrollNumeric(left, y, w, "A* 最大扩展节点",
                String.valueOf(globalDraft.pathfindingMaxExpansions()),
                () -> globalDraft = withGlobal(null, null, null, null, null, Math.max(500, globalDraft.pathfindingMaxExpansions() - 500), null, null, null, null, null, null, null, null, null, null, null, null, null),
                () -> globalDraft = withGlobal(null, null, null, null, null, Math.min(10000, globalDraft.pathfindingMaxExpansions() + 500), null, null, null, null, null, null, null, null, null, null, null, null, null));
        y += row;

        addScrollNumeric(left, y, w, "额外安全落差加成",
                globalDraft.maxDropBonus() + " 格",
                () -> globalDraft = withGlobal(null, null, null, null, null, null, Math.max(0, globalDraft.maxDropBonus() - 1), null, null, null, null, null, null, null, null, null, null, null, null),
                () -> globalDraft = withGlobal(null, null, null, null, null, null, Math.min(3, globalDraft.maxDropBonus() + 1), null, null, null, null, null, null, null, null, null, null, null, null));
        y += row;

        addScrollNumeric(left, y, w, "放风筝距离偏移",
                String.format(Locale.ROOT, "%+.1f 格", globalDraft.kiteDistanceBias()),
                () -> globalDraft = withGlobal(null, null, null, null, null, null, null, clamp(globalDraft.kiteDistanceBias() - 0.1D, -1.0D, 1.5D), null, null, null, null, null, null, null, null, null, null, null),
                () -> globalDraft = withGlobal(null, null, null, null, null, null, null, clamp(globalDraft.kiteDistanceBias() + 0.1D, -1.0D, 1.5D), null, null, null, null, null, null, null, null, null, null, null));
        y += row;

        addScrollNumeric(left, y, w, "杀戮光环转速",
                String.format(Locale.ROOT, "%.0f°/t", globalDraft.killAuraSpinSpeed()),
                () -> globalDraft = withKillAura(clamp(globalDraft.killAuraSpinSpeed() - 5.0D, 15.0D, 165.0D),
                        globalDraft.killAuraClickIntervalTicks(), globalDraft.killAuraDamageScale()),
                () -> globalDraft = withKillAura(clamp(globalDraft.killAuraSpinSpeed() + 5.0D, 15.0D, 165.0D),
                        globalDraft.killAuraClickIntervalTicks(), globalDraft.killAuraDamageScale()));
        y += row;

        addScrollNumeric(left, y, w, "杀戮光环攻击间隔",
                globalDraft.killAuraClickIntervalTicks() + " tick",
                () -> globalDraft = withKillAura(globalDraft.killAuraSpinSpeed(),
                        Math.max(1, globalDraft.killAuraClickIntervalTicks() - 1), globalDraft.killAuraDamageScale()),
                () -> globalDraft = withKillAura(globalDraft.killAuraSpinSpeed(),
                        Math.min(10, globalDraft.killAuraClickIntervalTicks() + 1), globalDraft.killAuraDamageScale()));
        y += row;

        addScrollNumeric(left, y, w, "杀戮光环伤害倍率",
                String.format(Locale.ROOT, "%.0f%%", globalDraft.killAuraDamageScale() * 100.0D),
                () -> globalDraft = withKillAura(globalDraft.killAuraSpinSpeed(),
                        globalDraft.killAuraClickIntervalTicks(), round2(clamp(globalDraft.killAuraDamageScale() - 0.1D, 0.1D, 1.0D))),
                () -> globalDraft = withKillAura(globalDraft.killAuraSpinSpeed(),
                        globalDraft.killAuraClickIntervalTicks(), round2(clamp(globalDraft.killAuraDamageScale() + 0.1D, 0.1D, 1.0D))));
        y += row + 4;

        y = addSectionHeader(left, y, w, "── 交互与权限 ──");
        addScrollToggle(left, y, w, "睡觉人数豁免", globalDraft.exemptFromSleepRatio(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, v, null, null, null));
        y += row;
        addScrollToggle(left, y, w, "合成自动递归前置", globalDraft.craftAutoDeps(),
                v -> globalDraft = withCraftAutoDeps(v));
        y += row;
        addScrollToggle(left, y, w, "假人互听协作", globalDraft.avatarChatEnabled(),
                v -> globalDraft = withAvatarChat(v, globalDraft.avatarChatFenceLimit(),
                        globalDraft.avatarChatFenceDecaySeconds(), globalDraft.avatarChatLeaderResetDecaySeconds()));
        y += row;
        addScrollNumeric(left, y, w, "互聊围栏上限",
                globalDraft.avatarChatFenceLimit() + " 条",
                () -> globalDraft = withAvatarChat(globalDraft.avatarChatEnabled(), Math.max(2, globalDraft.avatarChatFenceLimit() - 1),
                        globalDraft.avatarChatFenceDecaySeconds(), globalDraft.avatarChatLeaderResetDecaySeconds()),
                () -> globalDraft = withAvatarChat(globalDraft.avatarChatEnabled(), Math.min(30, globalDraft.avatarChatFenceLimit() + 1),
                        globalDraft.avatarChatFenceDecaySeconds(), globalDraft.avatarChatLeaderResetDecaySeconds()));
        y += row;
        addScrollNumeric(left, y, w, "围栏平滑恢复",
                globalDraft.avatarChatFenceDecaySeconds() + " 秒/次",
                () -> globalDraft = withAvatarChat(globalDraft.avatarChatEnabled(), globalDraft.avatarChatFenceLimit(),
                        Math.max(1, globalDraft.avatarChatFenceDecaySeconds() - 5), globalDraft.avatarChatLeaderResetDecaySeconds()),
                () -> globalDraft = withAvatarChat(globalDraft.avatarChatEnabled(), globalDraft.avatarChatFenceLimit(),
                        Math.min(300, globalDraft.avatarChatFenceDecaySeconds() + 5), globalDraft.avatarChatLeaderResetDecaySeconds()));
        y += row;
        addScrollNumeric(left, y, w, "队长额度恢复",
                globalDraft.avatarChatLeaderResetDecaySeconds() + " 秒/次",
                () -> globalDraft = withAvatarChat(globalDraft.avatarChatEnabled(), globalDraft.avatarChatFenceLimit(),
                        globalDraft.avatarChatFenceDecaySeconds(), Math.max(5, globalDraft.avatarChatLeaderResetDecaySeconds() - 15)),
                () -> globalDraft = withAvatarChat(globalDraft.avatarChatEnabled(), globalDraft.avatarChatFenceLimit(),
                        globalDraft.avatarChatFenceDecaySeconds(), Math.min(1800, globalDraft.avatarChatLeaderResetDecaySeconds() + 15)));
        y += row;
        addScrollCycleBtn(left, y, w,
                "普通玩家背包权限: " + accessLabel(globalDraft.playerInventoryAccess()),
                () -> {
                    String next = switch (globalDraft.playerInventoryAccess()) {
                        case BehaviorConfig.INV_READ_WRITE -> BehaviorConfig.INV_READ_ONLY;
                        case BehaviorConfig.INV_READ_ONLY -> BehaviorConfig.INV_OP_ONLY;
                        default -> BehaviorConfig.INV_READ_WRITE;
                    };
                    globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, next, null, null, null, null);
                });
        y += row + 4;

        y = addSectionHeader(left, y, w, "── IDLE 待机小动作 ──");
        addScrollToggle(left, y, half, "IDLE 待机总开关", globalDraft.idleFidgetEnabled(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, v, null, null, null, null, null, null, null, null, null, null));
        addScrollToggle(left + half + 8, y, half, "低头翻背包", globalDraft.idleFidgetBag(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, v, null, null));
        y += row;

        addScrollToggle(left, y, half, "四处张望", globalDraft.idleLookAround(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, v, null));
        addScrollToggle(left + half + 8, y, half, "翻箱倒柜", globalDraft.idlePeekContainer(),
                v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, v));
        y += row;

        addScrollNumeric(left, y, w, "待机触发概率",
                String.format(Locale.ROOT, "%.0f%%", globalDraft.idleFidgetChance() * 100),
                () -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, clamp(globalDraft.idleFidgetChance() - 0.05D, 0.0D, 1.0D), null, null, null, null, null, null, null),
                () -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, clamp(globalDraft.idleFidgetChance() + 0.05D, 0.0D, 1.0D), null, null, null, null, null, null, null));
        y += row;

        addScrollNumeric(left, y, w, "检查最小间隔",
                String.format(Locale.ROOT, "%.1f 秒", globalDraft.idleFidgetIntervalMinSeconds()),
                () -> {
                    double n = Math.max(1.0D, globalDraft.idleFidgetIntervalMinSeconds() - 1.0D);
                    globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, n, Math.max(n, globalDraft.idleFidgetIntervalMaxSeconds()), null, null, null, null, null, null, null, null);
                },
                () -> {
                    double n = Math.min(120.0D, globalDraft.idleFidgetIntervalMinSeconds() + 1.0D);
                    globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, n, Math.max(n, globalDraft.idleFidgetIntervalMaxSeconds()), null, null, null, null, null, null, null, null);
                });
        y += row;

        addScrollNumeric(left, y, w, "检查最大间隔",
                String.format(Locale.ROOT, "%.1f 秒", globalDraft.idleFidgetIntervalMaxSeconds()),
                () -> {
                    double n = Math.max(globalDraft.idleFidgetIntervalMinSeconds(), globalDraft.idleFidgetIntervalMaxSeconds() - 2.0D);
                    globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, n, null, null, null, null, null, null, null, null);
                },
                () -> {
                    double n = Math.min(300.0D, globalDraft.idleFidgetIntervalMaxSeconds() + 2.0D);
                    globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, n, null, null, null, null, null, null, null, null);
                });
        y += row;

        addScrollNumeric(left, y, w, "翻找最小时长",
                String.format(Locale.ROOT, "%.1f 秒", globalDraft.idleFidgetDurationMinSeconds()),
                () -> {
                    double n = clamp(globalDraft.idleFidgetDurationMinSeconds() - 0.2D, 0.2D, 5.0D);
                    globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, n, Math.max(n, globalDraft.idleFidgetDurationMaxSeconds()), null, null, null, null, null);
                },
                () -> {
                    double n = clamp(globalDraft.idleFidgetDurationMinSeconds() + 0.2D, 0.2D, 5.0D);
                    globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, n, Math.max(n, globalDraft.idleFidgetDurationMaxSeconds()), null, null, null, null, null);
                });
        y += row;

        addScrollNumeric(left, y, w, "翻找最大时长",
                String.format(Locale.ROOT, "%.1f 秒", globalDraft.idleFidgetDurationMaxSeconds()),
                () -> {
                    double n = Math.max(globalDraft.idleFidgetDurationMinSeconds(), clamp(globalDraft.idleFidgetDurationMaxSeconds() - 0.5D, 0.2D, 10.0D));
                    globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, n, null, null, null, null, null);
                },
                () -> {
                    double n = clamp(globalDraft.idleFidgetDurationMaxSeconds() + 0.5D, 0.2D, 10.0D);
                    globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, n, null, null, null, null, null);
                });
        y += row + 6;
        contentHeight = y;

        this.addRenderableWidget(Button.builder(Component.literal("§a保存 behavior.yml"), b -> {
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_GLOBAL, "", AngelNetwork.GSON.toJson(globalDraft)));
            statusBanner = "§e正在保存 behavior.yml...";
        }).bounds(left, this.height - 26, 136, 20).build());
    }

    // ==================== 滚动列表：全局 telemetry.yml（全部采集器整页可滚） ====================

    private void buildGlobalTelemetryScrollList(int left, int w) {
        int y = 4;
        int half = (w - 8) / 2;
        int row = 22;

        y = addSectionHeader(left, y, w, "── 全局采集与退避 (telemetry.yml) ──");
        addScrollToggle(left, y, half, "采集调试日志", telemetryDraft.debug(),
                v -> telemetryDraft = withTelemetry(v, null, null, null, null, null));
        addScrollToggle(left + half + 8, y, half, "空闲指数退避", telemetryDraft.backoffEnabled(),
                v -> telemetryDraft = withTelemetry(null, null, v, null, null, null));
        y += row;

        addScrollNumeric(left, y, w, "专有采集与视野事件最小间隔",
                String.format(Locale.ROOT, "%.2f 秒", telemetryDraft.minReportIntervalSeconds()),
                () -> telemetryDraft = withTelemetry(null, Math.max(0.0D, round2(telemetryDraft.minReportIntervalSeconds() - 0.1D)), null, null, null, null),
                () -> telemetryDraft = withTelemetry(null, Math.min(10.0D, round2(telemetryDraft.minReportIntervalSeconds() + 0.1D)), null, null, null, null));
        y += row;

        addScrollNumeric(left, y, w, "退避倍率",
                String.format(Locale.ROOT, "%.1fx", telemetryDraft.backoffMultiplier()),
                () -> telemetryDraft = withTelemetry(null, null, null, Math.max(1.0D, round2(telemetryDraft.backoffMultiplier() - 0.5D)), null, null),
                () -> telemetryDraft = withTelemetry(null, null, null, Math.min(5.0D, round2(telemetryDraft.backoffMultiplier() + 0.5D)), null, null));
        y += row;

        addScrollNumeric(left, y, w, "最大退避周期",
                String.format(Locale.ROOT, "%.1f 秒", telemetryDraft.maxBackoffIntervalSeconds()),
                () -> telemetryDraft = withTelemetry(null, null, null, null, Math.max(5.0D, telemetryDraft.maxBackoffIntervalSeconds() - 5.0D), null),
                () -> telemetryDraft = withTelemetry(null, null, null, null, Math.min(120.0D, telemetryDraft.maxBackoffIntervalSeconds() + 5.0D), null));
        y += row + 4;

        for (String name : COLLECTOR_NAMES) {
            y = addSectionHeader(left, y, w, ("sight_player".equals(name) ? "── 事件: " : "── 采集器: ") + name + " ──");
            CollectorPolicy pol = telemetryDraft.collectors().getOrDefault(
                    name, new CollectorPolicy(false, false, true, 5.0D, 0.5D));
            addScrollToggle(left, y, half, "定期上报", pol.periodic(),
                    v -> updateCollector(name, new CollectorPolicy(v, pol.onChange(), pol.queryable(), pol.intervalSeconds(), pol.debounceSeconds())));
            addScrollToggle(left + half + 8, y, half, "变化上报", pol.onChange(),
                    v -> updateCollector(name, new CollectorPolicy(pol.periodic(), v, pol.queryable(), pol.intervalSeconds(), pol.debounceSeconds())));
            y += row;

            addScrollToggle(left, y, half, "允许主动查询", pol.queryable(),
                    v -> updateCollector(name, new CollectorPolicy(pol.periodic(), pol.onChange(), v, pol.intervalSeconds(), pol.debounceSeconds())));
            y += row;

            addScrollNumeric(left, y, w, "entities".equals(name) ? "实体扫描周期 (interval)" : "上报周期 (interval)",
                    String.format(Locale.ROOT, "%.2f 秒", pol.intervalSeconds()),
                    () -> updateCollector(name, new CollectorPolicy(pol.periodic(), pol.onChange(), pol.queryable(), Math.max(0.05D, round2(pol.intervalSeconds() - (pol.intervalSeconds() <= 1 ? 0.05D : 1.0D))), pol.debounceSeconds())),
                    () -> updateCollector(name, new CollectorPolicy(pol.periodic(), pol.onChange(), pol.queryable(), Math.min(120.0D, round2(pol.intervalSeconds() + (pol.intervalSeconds() < 1 ? 0.05D : 1.0D))), pol.debounceSeconds())));
            y += row;

            addScrollNumeric(left, y, w, "防抖窗口 (debounce)",
                    String.format(Locale.ROOT, "%.2f 秒", pol.debounceSeconds()),
                    () -> updateCollector(name, new CollectorPolicy(pol.periodic(), pol.onChange(), pol.queryable(), pol.intervalSeconds(), Math.max(0.0D, round2(pol.debounceSeconds() - 0.1D)))),
                    () -> updateCollector(name, new CollectorPolicy(pol.periodic(), pol.onChange(), pol.queryable(), pol.intervalSeconds(), Math.min(10.0D, round2(pol.debounceSeconds() + 0.1D)))));
            y += row + 4;
        }
        contentHeight = y + 4;

        this.addRenderableWidget(Button.builder(Component.literal("§a保存 telemetry.yml"), b -> {
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_TELEMETRY, "", AngelNetwork.GSON.toJson(telemetryDraft)));
            statusBanner = "§e正在保存 telemetry.yml...";
        }).bounds(left, this.height - 26, 144, 20).build());
    }

    private void updateCollector(String name, CollectorPolicy next) {
        Map<String, CollectorPolicy> copy = new LinkedHashMap<>(telemetryDraft.collectors());
        copy.put(name, next);
        telemetryDraft = withTelemetry(null, null, null, null, null, copy);
    }

    // ==================== 全局 Tab 3：models.yml（假人管理） ====================

    private EditBox networkField(int left, int y, int w, String label, String value) {
        scrollTexts.add(new ScrollText(left, y + 4, label, 0xFFE8E8E8, false));
        EditBox box = new EditBox(this.font, left + 118, listTop + y, w - 118, 16, Component.literal(label));
        box.setMaxLength(256);
        box.setValue(value);
        addScrollWidget(box, y);
        return box;
    }

    private void initNetworkTab(int left, int w) {
        int y = addSectionHeader(left, 0, w, "Bot → Mod · " + listenerStatus);
        boolean[] enabled = {network.enabled()};
        boolean[] local = {network.host().equals(ModelEntry.LOCAL)};
        var toggle = Button.builder(Component.empty(), button -> {
            enabled[0] = !enabled[0];
            button.setMessage(Component.literal(enabled[0] ? "监听服务 §a开" : "监听服务 §c关"));
        }).bounds(left, listTop + y, w, 18).build();
        toggle.setMessage(Component.literal(enabled[0] ? "监听服务 §a开" : "监听服务 §c关"));
        addScrollWidget(toggle, y);
        y += 21;
        Button[] hosts = new Button[2];
        Runnable update = () -> {
            hosts[0].setMessage(Component.literal((local[0] ? "§a● " : "○ ") + "本地 (127.0.0.1)"));
            hosts[1].setMessage(Component.literal((local[0] ? "○ " : "§a● ") + "无限制 (0.0.0.0)"));
        };
        for (int i = 0; i < 2; i++) {
            boolean loopback = i == 0;
            hosts[i] = Button.builder(Component.empty(), btn -> {
                local[0] = loopback;
                update.run();
            }).tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(loopback
                    ? "仅本机或同机反代可访问" : "供局域网或其他主机反代使用，勿直接把明文端口映射到公网")))
                    .bounds(left + i * (w / 2), listTop + y, w / 2 - 1, 18).build();
            addScrollWidget(hosts[i], y);
        }
        update.run();
        var port = networkField(left, y += 22, w, "监听端口", "" + network.port());
        String[] token = {network.serverToken()};
        scrollTexts.add(new ScrollText(left, y += 24, "Server Token", 0xFFE8E8E8, false));
        addScrollWidget(Button.builder(Component.literal("复制"), btn -> {
            this.minecraft.keyboardHandler.setClipboard(token[0]);
            statusBanner = "§a已复制 Server Token";
        }).bounds(left + 118, listTop + y, 62, 18).build(), y);
        addScrollWidget(Button.builder(Component.literal("重新生成"), btn -> {
            token[0] = NetworkConfig.generateToken();
            statusBanner = "§e保存后旧 Token 将失效，请复制新值并更新插件";
        }).bounds(left + 184, listTop + y, 86, 18).build(), y);
        var beat = networkField(left, y += 24, w, "心跳间隔（秒）", "" + network.heartbeat());
        var timeout = networkField(left, y += 21, w, "超时（秒）", "" + network.timeout());
        var retry = networkField(left, y += 21, w, "重连间隔（秒）", "" + network.retry());
        var max = networkField(left, y += 21, w, "最大退避（秒）", "" + network.maxRetry());
        contentHeight = y + 24;
        addRenderableWidget(Button.builder(Component.literal("保存网络配置"), btn -> {
            try {
                var next = new NetworkConfig(enabled[0], local[0] ? ModelEntry.LOCAL : ModelEntry.ALL_INTERFACES,
                        Integer.parseInt(port.getValue()), token[0], Integer.parseInt(beat.getValue()),
                        Integer.parseInt(timeout.getValue()), Integer.parseInt(retry.getValue()), Integer.parseInt(max.getValue()));
                ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                        AngelNetwork.SaveConfigPayload.KIND_NETWORK, "", AngelNetwork.GSON.toJson(next)));
            } catch (IllegalArgumentException invalid) {
                statusBanner = "§c请检查端口和间隔，超时应大于心跳，最大退避应不小于重连间隔";
            }
        }).bounds(left, this.height - 26, 108, 20).build());
        addRenderableWidget(Button.builder(Component.literal("刷新状态"), btn ->
                ClientPacketDistributor.sendToServer(new AngelNetwork.RequestConfigPayload(4, "")))
                .bounds(left + 112, this.height - 26, 80, 20).build());
    }

    private void initModelsTab(int left, int y, int w) {
        contentHeight = 0;
        int listW = 114;
        int formX = left + listW + 10;
        int formW = w - listW - 10;

        this.addRenderableWidget(Button.builder(Component.literal("§a+ 新增假人"), b -> {
            selectedModelIdx = -1;
            int nextNum = modelsList.size() + 1;
            String newId = String.format(Locale.ROOT, "angel_avatar_%03d", nextNum);
            fillModelBoxes(new ModelEntry("天使" + nextNum + "号机", newId, "default", "", "", "", ""));
            statusBanner = "§e已新建草稿，填写后点击【保存并上线】";
        }).bounds(left, y, listW, 18).build());

        int maxVisible = Math.min(modelsList.size(), 7);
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

        int labelW = 64;
        int boxX = formX + labelW;
        int boxW = formW - labelW;
        boxDisplayName = addLabeledBox(boxX, y, boxW, "显示名");
        boxPlayerId = addLabeledBox(boxX, y + 18, boxW, "PlayerID");
        boxYsmModel = addLabeledBox(boxX, y + 36, boxW, "3D模型名");
        boxSkin2d = addLabeledBox(boxX, y + 54, boxW, "2D皮肤名");
        boxAstrbotUrl = addLabeledBox(boxX, y + 72, boxW, "WS地址");
        boxAstrbotId = addLabeledBox(boxX, y + 90, boxW, "BotID");
        boxAstrbotToken = addLabeledBox(boxX, y + 108, boxW, "Token");

        boxPlayerId.setResponder(value -> validateDraft());
        boxAstrbotId.setResponder(value -> validateDraft());
        boxAstrbotUrl.setMaxLength(2048);
        boxAstrbotToken.setMaxLength(256);
        boxAstrbotUrl.setResponder(value -> {
            if (mode.inbound()) return;
            validateDraft();
            String url = ModelEntry.Mode.normalizePaste(value);
            if (!url.equals(value.trim())) {
                boxAstrbotUrl.setValue(url);
                return;
            }
            if (url.regionMatches(true, 0, "wss://", 0, 6)) selectProtocol(ModelEntry.Mode.MOD_TO_BOT_WSS);
            else if (url.regionMatches(true, 0, "ws://", 0, 5)) selectProtocol(ModelEntry.Mode.MOD_TO_BOT_WS);
        });
        int buttonW = formW / modeButtons.length;
        for (var choice : ModelEntry.Mode.values()) {
            String hint = switch (choice) {
                case MOD_TO_BOT_WS -> "Mod → Bot WS · 适合局域网或内网直连。";
                case MOD_TO_BOT_WSS -> "Mod → Bot WSS · Bot 部署在公网时，模组通过 TLS 直连。";
                case BOT_TO_MOD -> "Bot → Mod · 仅提供本地或内网明文 WS，公网 WSS 需由外部反代终止 TLS。接入路径按 Player ID 选择假人。";
            };
            modeButtons[choice.ordinal()] = this.addRenderableWidget(Button.builder(Component.empty(), button -> {
                showMode(choice);
            }).tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(hint)))
                    .bounds(formX + buttonW * choice.ordinal(), y + 127, buttonW - 1, 17).build());
        }

        if (selectedModelIdx >= 0 && selectedModelIdx < modelsList.size()) {
            fillModelBoxes(modelsList.get(selectedModelIdx));
        } else {
            fillModelBoxes(new ModelEntry("新假人", "angel_avatar_new", "default", "", "", "", ""));
        }

        this.addRenderableWidget(Button.builder(Component.literal("§a保存配置"), b -> {
            String pid = boxPlayerId.getValue().trim();
            if (pid.isEmpty()) {
                statusBanner = "§cPlayerID 不能为空！";
                return;
            }
            ModelEntry entry = new ModelEntry(
                    boxDisplayName.getValue().trim().isEmpty() ? pid : boxDisplayName.getValue().trim(),
                    pid, boxYsmModel.getValue().trim(), boxSkin2d.getValue().trim(),
                    boxAstrbotUrl.getValue().trim(), boxAstrbotId.getValue().trim(), boxAstrbotToken.getValue().trim(), mode
            );
            if (!validateDraft()) return;
            focusPlayerId = pid;
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_MODEL_SAVE, originalId, AngelNetwork.GSON.toJson(entry)));
            statusBanner = "§e正在保存 " + entry.displayName() + " 的配置...";
        }).bounds(left, this.height - 26, 52, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("§b上线假人"), b -> {
            String pid = boxPlayerId.getValue().trim();
            if (pid.isEmpty()) {
                statusBanner = "§cPlayerID 不能为空！";
                return;
            }
            focusPlayerId = pid;
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_MODEL_ONLINE, pid, ""));
            statusBanner = "§b正在上线假人 " + pid + "...";
        }).bounds(left + 55, this.height - 26, 52, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("§e下线假人"), b -> {
            String pid = boxPlayerId.getValue().trim();
            if (!pid.isEmpty()) {
                ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                        AngelNetwork.SaveConfigPayload.KIND_MODEL_OFFLINE, pid, ""));
                statusBanner = "§e正在下线假人 " + pid + "...";
            }
        }).bounds(left + 110, this.height - 26, 52, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("§d刷新皮肤"), b -> {
            String pid = boxPlayerId.getValue().trim();
            if (pid.isEmpty()) {
                statusBanner = "§cPlayerID 不能为空！";
                return;
            }
            ModelEntry entry = new ModelEntry(
                    boxDisplayName.getValue().trim().isEmpty() ? pid : boxDisplayName.getValue().trim(),
                    pid, boxYsmModel.getValue().trim(), boxSkin2d.getValue().trim(),
                    boxAstrbotUrl.getValue().trim(), boxAstrbotId.getValue().trim(), boxAstrbotToken.getValue().trim(), mode
            );
            if (!validateDraft()) return;
            focusPlayerId = pid;
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_MODEL_REFRESH_SKIN, originalId, AngelNetwork.GSON.toJson(entry)));
            statusBanner = "§d正在刷新假人 " + pid + " 的皮肤...";
        }).bounds(left + 165, this.height - 26, 52, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("独立配置"), b -> {
            if (selectedModelIdx >= 0 && selectedModelIdx < modelsList.size()) {
                focusPlayerId = modelsList.get(selectedModelIdx).playerId();
                ClientPacketDistributor.sendToServer(new AngelNetwork.RequestConfigPayload(4, focusPlayerId));
            }
        }).bounds(left + 220, this.height - 26, 52, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("§c删除假人"), b -> {
            String pid = boxPlayerId.getValue().trim();
            if (!pid.isEmpty()) {
                ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                        AngelNetwork.SaveConfigPayload.KIND_MODEL_DELETE, pid, ""));
                statusBanner = "§e正在移除假人 " + pid + "...";
            }
        }).bounds(left + 275, this.height - 26, 52, 20).build());
    }

    // ==================== 滚动列表基础构建工具 ====================

    private int addSectionHeader(int left, int baseY, int w, String title) {
        scrollTexts.add(new ScrollText(left + w / 2, baseY + 4, title, 0xFFFFFF55, true));
        return baseY + 18;
    }

    private void addScrollWidget(AbstractWidget w, int baseY) {
        this.addRenderableWidget(w);
        scrollWidgets.add(new ScrollWidget(w, baseY));
    }

    private void addScrollToggle(int x, int baseY, int w, String label, boolean cur, Consumer<Boolean> setter) {
        Button btn = Button.builder(
                Component.literal(label + ": " + (cur ? "§a开" : "§c关")),
                b -> { setter.accept(!cur); rebuildWidgets(); }
        ).bounds(x, listTop + baseY, w, 18).build();
        addScrollWidget(btn, baseY);
    }

    private void addScrollTriToggle(int x, int baseY, int w, String label, Boolean ov, boolean globalVal, Consumer<Boolean> setter) {
        String stateText = (ov == null)
                ? "§7继承(" + (globalVal ? "开" : "关") + ")"
                : (ov ? "§e覆写:§a开" : "§e覆写:§c关");
        Button btn = Button.builder(
                Component.literal(label + ": " + stateText),
                b -> {
                    Boolean next = (ov == null) ? Boolean.TRUE : (ov ? Boolean.FALSE : null);
                    setter.accept(next);
                    rebuildWidgets();
                }
        ).bounds(x, listTop + baseY, w, 18).build();
        addScrollWidget(btn, baseY);
    }

    private void addScrollCycleBtn(int x, int baseY, int w, String text, Runnable action) {
        Button btn = Button.builder(Component.literal(text), b -> {
            action.run();
            rebuildWidgets();
        }).bounds(x, listTop + baseY, w, 18).build();
        addScrollWidget(btn, baseY);
    }

    private void addScrollNumeric(int left, int baseY, int w, String label, String valText, Runnable onMinus, Runnable onPlus) {
        scrollTexts.add(new ScrollText(left + 2, baseY + 5, label, 0xFFE8E8E8, false));
        int plusX = left + w - 22;
        int minusX = plusX - 24;
        scrollTexts.add(new ScrollText(minusX - 92, baseY + 5, valText, 0xFFFFFF88, false));
        addScrollWidget(Button.builder(Component.literal("-"), b -> { onMinus.run(); rebuildWidgets(); })
                .bounds(minusX, listTop + baseY, 22, 18).build(), baseY);
        addScrollWidget(Button.builder(Component.literal("+"), b -> { onPlus.run(); rebuildWidgets(); })
                .bounds(plusX, listTop + baseY, 22, 18).build(), baseY);
    }

    private void addScrollOverrideNumeric(int left, int baseY, int w, String label, boolean overridden, String valText,
                                          Runnable onMinus, Runnable onPlus, Runnable onReset) {
        scrollTexts.add(new ScrollText(left + 2, baseY + 5, label, 0xFFE8E8E8, false));
        int resetW = 34;
        int resetX = left + w - resetW;
        int plusX = resetX - 24;
        int minusX = plusX - 24;
        String prefix = overridden ? "§e" : "§7";
        scrollTexts.add(new ScrollText(minusX - 80, baseY + 5, prefix + valText, 0xFFFFFFFF, false));
        addScrollWidget(Button.builder(Component.literal("-"), b -> { onMinus.run(); rebuildWidgets(); })
                .bounds(minusX, listTop + baseY, 22, 18).build(), baseY);
        addScrollWidget(Button.builder(Component.literal("+"), b -> { onPlus.run(); rebuildWidgets(); })
                .bounds(plusX, listTop + baseY, 22, 18).build(), baseY);
        Button resetBtn = Button.builder(Component.literal("重置"), b -> { onReset.run(); rebuildWidgets(); })
                .bounds(resetX, listTop + baseY, resetW, 18).build();
        resetBtn.active = overridden;
        addScrollWidget(resetBtn, baseY);
    }

    private int maxScroll() {
        int viewH = Math.max(1, listBottom - listTop);
        return Math.max(0, contentHeight - viewH);
    }

    private void clampScrollAndSyncWidgets() {
        scrollY = Math.max(0, Math.min(maxScroll(), scrollY));
        for (ScrollWidget sw : scrollWidgets) {
            int screenY = listTop + sw.baseY() - scrollY;
            sw.widget().setY(screenY);
            boolean inside = screenY >= listTop - 2 && (screenY + sw.widget().getHeight()) <= listBottom + 2;
            sw.widget().visible = inside;
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollDeltaY) {
        if (maxScroll() > 0 && mouseY >= listTop && mouseY <= listBottom) {
            scrollY -= (int) Math.round(scrollDeltaY * 22.0D);
            clampScrollAndSyncWidgets();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollDeltaY);
    }

    private EditBox addLabeledBox(int x, int y, int w, String hint) {
        EditBox box = new EditBox(this.font, x, y, w, 16, Component.literal(hint));
        box.setMaxLength(128);
        this.addRenderableWidget(box);
        return box;
    }

    private void fillModelBoxes(ModelEntry m) {
        if (boxDisplayName == null) return;
        editingModel = false;
        originalId = selectedModelIdx < 0 ? "" : m.playerId();
        boxDisplayName.setValue(m.displayName());
        boxPlayerId.setValue(m.playerId());
        boxYsmModel.setValue(m.ysmModelName());
        boxSkin2d.setValue(m.skinId());
        mode = m.connectionMode();
        boxAstrbotUrl.setValue(m.astrbotUrl());
        boxAstrbotId.setValue(m.astrbotId());
        boxAstrbotToken.setValue(m.astrbotToken());
        showMode(m.connectionMode());
        editingModel = true;
    }

    private boolean validateDraft() {
        if (!editingModel) return true;
        var entry = new ModelEntry("", boxPlayerId.getValue().trim(), "", "",
                boxAstrbotUrl.getValue(), boxAstrbotId.getValue(), "", mode);
        String error = AvatarConfig.validateBinding(modelsList, originalId, entry);
        statusBanner = error == null ? "" : "§c" + error;
        return error == null;
    }

    private void selectProtocol(ModelEntry.Mode choice) {
        mode = choice;
        for (var option : ModelEntry.Mode.values()) {
            String label = switch (option) {
                case MOD_TO_BOT_WS -> "Mod→Bot WS";
                case MOD_TO_BOT_WSS -> "Mod→Bot WSS";
                case BOT_TO_MOD -> "Bot→Mod";
            };
            modeButtons[option.ordinal()].setMessage(Component.literal((choice == option ? "§a" : "") + label));
        }
    }

    private void showMode(ModelEntry.Mode choice) {
        selectProtocol(choice);
        boxAstrbotToken.visible = !mode.inbound();
        if (mode.inbound()) setFocused(boxAstrbotId);
        boxAstrbotUrl.visible = !mode.inbound();
        if (!mode.inbound()) boxAstrbotUrl.setValue(mode.editorAddress(boxAstrbotUrl.getValue()));
        validateDraft();
    }

    private static String accessLabel(String access) {
        if (BehaviorConfig.INV_READ_ONLY.equals(access)) return "仅查看";
        if (BehaviorConfig.INV_OP_ONLY.equals(access)) return "仅管理员";
        return "可读可写";
    }

    private static double clamp(double v, double min, double max) {
        return Math.round(Math.max(min, Math.min(max, v)) * 100.0D) / 100.0D;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0D) / 100.0D;
    }

    private BehaviorConfig withGlobal(
            Boolean reflex, Double lowHp, Boolean worldMod, Double reflexCd, Boolean edgeSneak,
            Integer maxExp, Integer dropBonus, Double kiteBias,
            Boolean idleEn, Double intMin, Double intMax, Double idleChance, Double durMin, Double durMax,
            String invAccess, Boolean sleepExempt,
            Boolean bag, Boolean look, Boolean peek
    ) {
        BehaviorConfig g = globalDraft;
        return new BehaviorConfig(
                reflex != null ? reflex : g.survivalReflexEnabled(),
                lowHp != null ? lowHp : g.lowHealthRatio(),
                worldMod != null ? worldMod : g.allowWorldModify(),
                reflexCd != null ? reflexCd : g.reflexCooldownSeconds(),
                edgeSneak != null ? edgeSneak : g.edgeAutoSneak(),
                maxExp != null ? maxExp : g.pathfindingMaxExpansions(),
                dropBonus != null ? dropBonus : g.maxDropBonus(),
                kiteBias != null ? kiteBias : g.kiteDistanceBias(),
                idleEn != null ? idleEn : g.idleFidgetEnabled(),
                intMin != null ? intMin : g.idleFidgetIntervalMinSeconds(),
                intMax != null ? intMax : g.idleFidgetIntervalMaxSeconds(),
                idleChance != null ? idleChance : g.idleFidgetChance(),
                durMin != null ? durMin : g.idleFidgetDurationMinSeconds(),
                durMax != null ? durMax : g.idleFidgetDurationMaxSeconds(),
                invAccess != null ? invAccess : g.playerInventoryAccess(),
                sleepExempt != null ? sleepExempt : g.exemptFromSleepRatio(),
                bag != null ? bag : g.idleFidgetBag(),
                look != null ? look : g.idleLookAround(),
                peek != null ? peek : g.idlePeekContainer(),
                g.craftAutoDeps(),
                g.avatarChatEnabled(),
                g.avatarChatFenceLimit(),
                g.avatarChatFenceDecaySeconds(),
                g.avatarChatLeaderResetDecaySeconds(),
                g.killAuraSpinSpeed(),
                g.killAuraClickIntervalTicks(),
                g.killAuraDamageScale()
        );
    }

    private BehaviorConfig withCraftAutoDeps(boolean craftAutoDeps) {
        BehaviorConfig g = globalDraft;
        return new BehaviorConfig(
                g.survivalReflexEnabled(), g.lowHealthRatio(), g.allowWorldModify(), g.reflexCooldownSeconds(),
                g.edgeAutoSneak(), g.pathfindingMaxExpansions(), g.maxDropBonus(), g.kiteDistanceBias(),
                g.idleFidgetEnabled(), g.idleFidgetIntervalMinSeconds(), g.idleFidgetIntervalMaxSeconds(),
                g.idleFidgetChance(), g.idleFidgetDurationMinSeconds(), g.idleFidgetDurationMaxSeconds(),
                g.playerInventoryAccess(), g.exemptFromSleepRatio(),
                g.idleFidgetBag(), g.idleLookAround(), g.idlePeekContainer(),
                craftAutoDeps,
                g.avatarChatEnabled(), g.avatarChatFenceLimit(),
                g.avatarChatFenceDecaySeconds(), g.avatarChatLeaderResetDecaySeconds(),
                g.killAuraSpinSpeed(), g.killAuraClickIntervalTicks(), g.killAuraDamageScale()
        );
    }

    private BehaviorConfig withKillAura(double spinSpeed, int clickIntervalTicks, double damageScale) {
        BehaviorConfig g = globalDraft;
        return new BehaviorConfig(
                g.survivalReflexEnabled(), g.lowHealthRatio(), g.allowWorldModify(), g.reflexCooldownSeconds(),
                g.edgeAutoSneak(), g.pathfindingMaxExpansions(), g.maxDropBonus(), g.kiteDistanceBias(),
                g.idleFidgetEnabled(), g.idleFidgetIntervalMinSeconds(), g.idleFidgetIntervalMaxSeconds(),
                g.idleFidgetChance(), g.idleFidgetDurationMinSeconds(), g.idleFidgetDurationMaxSeconds(),
                g.playerInventoryAccess(), g.exemptFromSleepRatio(),
                g.idleFidgetBag(), g.idleLookAround(), g.idlePeekContainer(),
                g.craftAutoDeps(),
                g.avatarChatEnabled(), g.avatarChatFenceLimit(),
                g.avatarChatFenceDecaySeconds(), g.avatarChatLeaderResetDecaySeconds(),
                clamp(spinSpeed, 15.0D, 165.0D),
                Math.max(1, Math.min(10, clickIntervalTicks)),
                round2(clamp(damageScale, 0.1D, 1.0D))
        );
    }

    private BehaviorConfig withAvatarChat(boolean enabled, int fenceLimit, int fenceDecaySeconds, int leaderResetDecaySeconds) {
        BehaviorConfig g = globalDraft;
        return new BehaviorConfig(
                g.survivalReflexEnabled(), g.lowHealthRatio(), g.allowWorldModify(), g.reflexCooldownSeconds(),
                g.edgeAutoSneak(), g.pathfindingMaxExpansions(), g.maxDropBonus(), g.kiteDistanceBias(),
                g.idleFidgetEnabled(), g.idleFidgetIntervalMinSeconds(), g.idleFidgetIntervalMaxSeconds(),
                g.idleFidgetChance(), g.idleFidgetDurationMinSeconds(), g.idleFidgetDurationMaxSeconds(),
                g.playerInventoryAccess(), g.exemptFromSleepRatio(),
                g.idleFidgetBag(), g.idleLookAround(), g.idlePeekContainer(),
                g.craftAutoDeps(),
                enabled, Math.max(2, Math.min(30, fenceLimit)),
                Math.max(1, Math.min(300, fenceDecaySeconds)),
                Math.max(5, Math.min(1800, leaderResetDecaySeconds)),
                g.killAuraSpinSpeed(), g.killAuraClickIntervalTicks(), g.killAuraDamageScale()
        );
    }

    private TelemetryConfig.SnapshotDto withTelemetry(
            Boolean debug, Double minInt, Boolean backoffEn, Double backoffMult, Double maxBackoff,
            Map<String, CollectorPolicy> collectors
    ) {
        TelemetryConfig.SnapshotDto t = telemetryDraft;
        return new TelemetryConfig.SnapshotDto(
                debug != null ? debug : t.debug(),
                minInt != null ? minInt : t.minReportIntervalSeconds(),
                backoffEn != null ? backoffEn : t.backoffEnabled(),
                backoffMult != null ? backoffMult : t.backoffMultiplier(),
                maxBackoff != null ? maxBackoff : t.maxBackoffIntervalSeconds(),
                collectors != null ? collectors : t.collectors()
        );
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);

        String headerTitle = perAvatarMode
                ? (resolveAvatarDisplayName() + " 独立配置")
                : "AngelAvatar 全局配置";
        graphics.centeredText(this.font, headerTitle, this.width / 2, 6, 0xFFFFFFFF);

        if (offlinePreview) {
            graphics.centeredText(this.font, "请进入世界后使用配置中心", this.width / 2, this.height / 2 - 14, 0xFFFFFF55);
            graphics.centeredText(this.font, "游戏内可通过 Mods->Config、/angela ui 或假人背包图标进入", this.width / 2, this.height / 2 + 2, 0xFFCCCCCC);
            return;
        }

        if (perAvatarMode) {
            graphics.centeredText(this.font, "§7灰色=继承全局默认 | §e金色=单实例覆写 | 滚轮上下滚动", this.width / 2, 20, 0xFFFFFFFF);
        }

        // 绘制滚动区域内的文本行（仅在视口范围内渲染，不溢出）
        if (!scrollTexts.isEmpty()) {
            graphics.fill(panelLeft - 2, listTop - 2, panelLeft + panelWidth + 2, listTop - 1, 0x80FFFFFF);
            graphics.fill(panelLeft - 2, listBottom + 1, panelLeft + panelWidth + 2, listBottom + 2, 0x80FFFFFF);
            for (ScrollText st : scrollTexts) {
                int sy = listTop + st.baseY() - scrollY;
                if (sy >= listTop - 2 && sy <= listBottom - 8) {
                    if (st.centered()) {
                        graphics.centeredText(this.font, st.text(), st.x(), sy, st.color());
                    } else {
                        graphics.text(this.font, st.text(), st.x(), sy, st.color(), false);
                    }
                }
            }
            // 右侧滚轮进度条
            int maxS = maxScroll();
            if (maxS > 0) {
                int barX = panelLeft + panelWidth - 4;
                int trackH = listBottom - listTop;
                graphics.fill(barX, listTop, barX + 4, listBottom, 0x80000000);
                int thumbH = Math.max(18, (int) ((long) trackH * trackH / Math.max(1, contentHeight)));
                int thumbY = listTop + (int) ((long) scrollY * (trackH - thumbH) / maxS);
                graphics.fill(barX, thumbY, barX + 4, thumbY + thumbH, 0xFFC0C0C0);
            }
        } else if (!perAvatarMode && globalTab == 3) {
            int formX = panelLeft + 124;
            String[] labels = {"显示名", "PlayerID", "3D模型名", "2D皮肤名", mode.inbound() ? "" : "Bot 地址", "BotID", mode.inbound() ? "" : "Bot Token"};
            if (mode.inbound()) {
                graphics.text(this.font, listenerStatus + (connectedIds.contains(boxPlayerId.getValue().trim()) ? " · 已连接" : " · 未连接"), formX, listTop + 78, 0xFF92D6FA, false);
                graphics.text(this.font, "/avatar/" + boxPlayerId.getValue().trim(), formX, listTop + 114, 0xFF92D6FA, false);
            }
            for (int i = 0; i < labels.length; i++) {
                graphics.text(this.font, labels[i], formX, listTop + 6 + i * 18, 0xFFE0E0E0, false);
            }
        }

        if (!statusBanner.isEmpty()) {
            graphics.text(this.font, statusBanner, panelLeft, this.height - 38, 0xFFFFFFFF, false);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }
}
