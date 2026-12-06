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
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import com.angelavatar.mods.config.AvatarBehaviorOverride;
import com.angelavatar.mods.config.BehaviorConfig;
import com.angelavatar.mods.config.CollectorPolicy;
import com.angelavatar.mods.config.ModSettings;
import com.angelavatar.mods.config.ModelEntry;
import com.angelavatar.mods.config.TelemetryConfig;
import com.angelavatar.mods.network.AngelNetwork;

/**
 * AngelAvatar 原生全功能配置中心（0 第三方依赖，严格 OP2 权限校验）：
 * <ul>
 *   <li>覆盖全部 4 个配置文件（common.yml / behavior.yml / telemetry.yml / models.yml）+ 单实例稀疏覆盖（overrides.json）；</li>
 *   <li>行为、采集与单实例配置均采用分子 Tab 结构，并严格遵循“一行最多 2 个开关 / 一行 1 个数值”的清爽排版。</li>
 * </ul>
 */
public final class AngelConfigScreen extends Screen {

    private static final Type MODEL_LIST_TYPE = new TypeToken<List<ModelEntry>>() {}.getType();
    private static final String[] COLLECTOR_NAMES = {
            "pose", "vitals", "runtime", "hands", "hotbar", "inventory", "world_env", "surroundings", "sight_player"
    };

    private final Screen parent;
    private final boolean offlinePreview;
    private int activeTab; // 0=common, 1=behavior, 2=telemetry, 3=models, 4=override
    private int behaviorSubTab = 0; // 0=生存与寻路, 1=交互与权限, 2=IDLE待机
    private int telemetrySubTab = 0; // 0=全局与退避, 1=采集器策略
    private int overrideSubTab = 0; // 0=生存与交互, 1=IDLE待机
    private int selectedCollectorIdx = 0;
    private String focusPlayerId;

    // 4 个配置文件 + 单实例覆盖的工作副本
    private ModSettings commonDraft;
    private BehaviorConfig globalDraft;
    private TelemetryConfig.SnapshotDto telemetryDraft;
    private AvatarBehaviorOverride overrideDraft;
    private List<ModelEntry> modelsList;

    // common.yml Token 输入框
    private EditBox boxGlobalToken;

    // models.yml 假人表单输入框
    private int selectedModelIdx = -1;
    private EditBox boxDisplayName;
    private EditBox boxPlayerId;
    private EditBox boxYsmModel;
    private EditBox boxSkin2d;
    private EditBox boxAstrbotUrl;
    private EditBox boxAstrbotId;
    private EditBox boxAstrbotToken;

    // 数值行居中文本渲染队列（每帧随 init 刷新）
    private final List<RowText> rowTexts = new ArrayList<>();
    private String statusBanner = "";

    private record RowText(int x, int y, String text, int color) {}

    public static AngelConfigScreen offline(Screen parent) {
        return new AngelConfigScreen(
                parent, true, 0, "",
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
        return new AngelConfigScreen(parent, false, payload.focusTab(), payload.focusPlayerId(),
                common, global, tel, ov, models);
    }

    private AngelConfigScreen(Screen parent, boolean offlinePreview, int activeTab, String focusPlayerId,
                              ModSettings commonDraft, BehaviorConfig globalDraft,
                              TelemetryConfig.SnapshotDto telemetryDraft,
                              AvatarBehaviorOverride overrideDraft, List<ModelEntry> models) {
        super(Component.literal("AngelAvatar 配置中心（OP2）"));
        this.parent = parent;
        this.offlinePreview = offlinePreview;
        this.activeTab = Math.max(0, Math.min(4, activeTab));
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
        if (payload.focusPlayerId() != null && !payload.focusPlayerId().isEmpty()) {
            this.focusPlayerId = payload.focusPlayerId();
        }
        this.activeTab = Math.max(0, Math.min(4, payload.focusTab()));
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
        rowTexts.clear();
        int panelW = Math.min(410, this.width - 16);
        int left = (this.width - panelW) / 2;

        if (offlinePreview) {
            this.addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose())
                    .bounds(this.width / 2 - 50, this.height / 2 + 26, 100, 20).build());
            return;
        }

        // 顶层 5 个主 Tab（4 个配置文件 + 单实例覆盖）
        String[] tabNames = {
                "通用(common)",
                "行为(behavior)",
                "采集(telemetry)",
                "假人(" + modelsList.size() + ")",
                "单实例覆盖"
        };
        int gap = 4;
        int tabW = (panelW - gap * (tabNames.length - 1)) / tabNames.length;
        for (int i = 0; i < tabNames.length; i++) {
            final int idx = i;
            String label = (activeTab == i ? "§e[" + tabNames[i] + "]" : tabNames[i]);
            this.addRenderableWidget(Button.builder(Component.literal(label), b -> {
                activeTab = idx;
                if (idx == 4 && !focusPlayerId.isEmpty()) {
                    ClientPacketDistributor.sendToServer(new AngelNetwork.RequestConfigPayload(4, focusPlayerId));
                } else {
                    rebuildWidgets();
                }
            }).bounds(left + i * (tabW + gap), 20, tabW, 18).build());
        }

        int contentTop = 44;
        switch (activeTab) {
            case 0 -> initCommonTab(left, contentTop, panelW);
            case 1 -> initBehaviorTab(left, contentTop, panelW);
            case 2 -> initTelemetryTab(left, contentTop, panelW);
            case 3 -> initModelsTab(left, contentTop, panelW);
            case 4 -> initOverrideTab(left, contentTop, panelW);
        }

        this.addRenderableWidget(Button.builder(Component.literal("关闭"), b -> onClose())
                .bounds(left + panelW - 58, this.height - 26, 58, 20).build());
    }

    // ==================== Tab 0：common.yml ====================

    private void initCommonTab(int left, int y, int w) {
        int half = (w - 8) / 2;
        int row = 22;

        // 开关类：一行最多 2 个
        addToggleBtn(left, y, half, "允许假人 PVP", commonDraft.enablePvp(),
                v -> commonDraft = new ModSettings(commonDraft.healthLimit(), v, commonDraft.invulnerable(),
                        commonDraft.idleDuraMinu(), currentToken(), commonDraft.keepInventoryOnDeath()));
        addToggleBtn(left + half + 8, y, half, "假人无敌模式", commonDraft.invulnerable(),
                v -> commonDraft = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(), v,
                        commonDraft.idleDuraMinu(), currentToken(), commonDraft.keepInventoryOnDeath()));

        addToggleBtn(left, y + row, half, "死亡不掉落", commonDraft.keepInventoryOnDeath(),
                v -> commonDraft = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), commonDraft.idleDuraMinu(), currentToken(), v));

        // 数值类：一行 1 个
        addNumericRow(left, y + row * 2, w, "血量上限 (health_limit)", commonDraft.healthLimit() + " HP",
                () -> commonDraft = new ModSettings(Math.max(2, commonDraft.healthLimit() - 2), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), commonDraft.idleDuraMinu(), currentToken(), commonDraft.keepInventoryOnDeath()),
                () -> commonDraft = new ModSettings(Math.min(200, commonDraft.healthLimit() + 2), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), commonDraft.idleDuraMinu(), currentToken(), commonDraft.keepInventoryOnDeath()));

        addNumericRow(left, y + row * 3, w, "无人自动离线 (idle_dura_minu)",
                commonDraft.idleDuraMinu() == 0 ? "0（不自动离线）" : (commonDraft.idleDuraMinu() + " 分钟"),
                () -> commonDraft = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), Math.max(0, commonDraft.idleDuraMinu() - 5), currentToken(), commonDraft.keepInventoryOnDeath()),
                () -> commonDraft = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(),
                        commonDraft.invulnerable(), Math.min(720, commonDraft.idleDuraMinu() + 5), currentToken(), commonDraft.keepInventoryOnDeath()));

        rowTexts.add(new RowText(left, y + row * 4 + 5, "全局默认 Token:", 0xFFE0E0E0));
        boxGlobalToken = new EditBox(this.font, left + 92, y + row * 4, w - 92, 18, Component.literal("astrbot_token"));
        boxGlobalToken.setMaxLength(128);
        boxGlobalToken.setValue(commonDraft.astrbotToken());
        this.addRenderableWidget(boxGlobalToken);

        this.addRenderableWidget(Button.builder(Component.literal("§a保存 common.yml"), b -> {
            ModSettings toSave = new ModSettings(commonDraft.healthLimit(), commonDraft.enablePvp(),
                    commonDraft.invulnerable(), commonDraft.idleDuraMinu(), currentToken(), commonDraft.keepInventoryOnDeath());
            commonDraft = toSave;
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_COMMON, focusPlayerId, AngelNetwork.GSON.toJson(toSave)));
            statusBanner = "§e正在保存 common.yml...";
        }).bounds(left, this.height - 26, 130, 20).build());
    }

    private String currentToken() {
        return boxGlobalToken != null ? boxGlobalToken.getValue().trim() : commonDraft.astrbotToken();
    }

    // ==================== Tab 1：behavior.yml（3 个子 Tab） ====================

    private void initBehaviorTab(int left, int y, int w) {
        addSubTabs(left, y, w, new String[]{"生存与寻路", "交互与权限", "IDLE 待机"}, behaviorSubTab,
                idx -> { behaviorSubTab = idx; rebuildWidgets(); });

        int sy = y + 24;
        int half = (w - 8) / 2;
        int row = 21;

        if (behaviorSubTab == 0) {
            // 开关类（最多 2 个/行）
            addToggleBtn(left, sy, half, "低血保命反射", globalDraft.survivalReflexEnabled(),
                    v -> globalDraft = withGlobal(v, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));
            addToggleBtn(left + half + 8, sy, half, "允许修改地形", globalDraft.allowWorldModify(),
                    v -> globalDraft = withGlobal(null, null, v, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

            addToggleBtn(left, sy + row, half, "悬崖自动潜行", globalDraft.edgeAutoSneak(),
                    v -> globalDraft = withGlobal(null, null, null, null, v, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

            // 数值类（1 个/行）
            addNumericRow(left, sy + row * 2, w, "保命血量阈值",
                    String.format(Locale.ROOT, "%.0f%%", globalDraft.lowHealthRatio() * 100),
                    () -> globalDraft = withGlobal(null, clamp(globalDraft.lowHealthRatio() - 0.05D, 0.05D, 0.90D), null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                    () -> globalDraft = withGlobal(null, clamp(globalDraft.lowHealthRatio() + 0.05D, 0.05D, 0.90D), null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

            addNumericRow(left, sy + row * 3, w, "保命反射冷却",
                    String.format(Locale.ROOT, "%.1f 秒", globalDraft.reflexCooldownSeconds()),
                    () -> globalDraft = withGlobal(null, null, null, Math.max(1.0D, globalDraft.reflexCooldownSeconds() - 1.0D), null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                    () -> globalDraft = withGlobal(null, null, null, Math.min(60.0D, globalDraft.reflexCooldownSeconds() + 1.0D), null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

            addNumericRow(left, sy + row * 4, w, "A* 最大扩展节点",
                    String.valueOf(globalDraft.pathfindingMaxExpansions()),
                    () -> globalDraft = withGlobal(null, null, null, null, null, Math.max(500, globalDraft.pathfindingMaxExpansions() - 500), null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                    () -> globalDraft = withGlobal(null, null, null, null, null, Math.min(10000, globalDraft.pathfindingMaxExpansions() + 500), null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

            addNumericRow(left, sy + row * 5, w, "额外安全落差加成",
                    globalDraft.maxDropBonus() + " 格",
                    () -> globalDraft = withGlobal(null, null, null, null, null, null, Math.max(0, globalDraft.maxDropBonus() - 1), null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                    () -> globalDraft = withGlobal(null, null, null, null, null, null, Math.min(3, globalDraft.maxDropBonus() + 1), null, null, null, null, null, null, null, null, null, null, null, null, null, null));

            addNumericRow(left, sy + row * 6, w, "放风筝距离偏移",
                    String.format(Locale.ROOT, "%+.1f 格", globalDraft.kiteDistanceBias()),
                    () -> globalDraft = withGlobal(null, null, null, null, null, null, null, clamp(globalDraft.kiteDistanceBias() - 0.1D, -1.0D, 1.5D), null, null, null, null, null, null, null, null, null, null, null, null, null),
                    () -> globalDraft = withGlobal(null, null, null, null, null, null, null, clamp(globalDraft.kiteDistanceBias() + 0.1D, -1.0D, 1.5D), null, null, null, null, null, null, null, null, null, null, null, null, null));
        } else if (behaviorSubTab == 1) {
            addToggleBtn(left, sy, half, "睡觉人数豁免", globalDraft.exemptFromSleepRatio(),
                    v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, v, null, null, null, null, null));
            addCycleBtn(left, sy + row, w,
                    "普通玩家右键假人背包权限: " + accessLabel(globalDraft.playerInventoryAccess()),
                    () -> {
                        String next = switch (globalDraft.playerInventoryAccess()) {
                            case BehaviorConfig.INV_READ_WRITE -> BehaviorConfig.INV_READ_ONLY;
                            case BehaviorConfig.INV_READ_ONLY -> BehaviorConfig.INV_OP_ONLY;
                            default -> BehaviorConfig.INV_READ_WRITE;
                        };
                        globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, next, null, null, null, null, null, null);
                    });
        } else {
            // IDLE 待机：开关一行最多 2 个
            addToggleBtn(left, sy, half, "IDLE 待机总开关", globalDraft.idleFidgetEnabled(),
                    v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, v, null, null, null, null, null, null, null, null, null, null, null, null));
            addToggleBtn(left + half + 8, sy, half, "待机·低头翻包", globalDraft.idleFidgetBag(),
                    v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, v, null, null, null, null));

            addToggleBtn(left, sy + row, half, "待机·四处张望", globalDraft.idleLookAround(),
                    v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, v, null, null, null));
            addToggleBtn(left + half + 8, sy + row, half, "待机·蹲起小跳", globalDraft.idleCrouchJump(),
                    v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, v, null, null));

            addToggleBtn(left, sy + row * 2, half, "待机·无害空挥", globalDraft.idleAirSwing(),
                    v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, v, null));
            addToggleBtn(left + half + 8, sy + row * 2, half, "待机·翻箱倒柜", globalDraft.idlePeekContainer(),
                    v -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, v));

            // 数值类：一行 1 个
            addNumericRow(left, sy + row * 3, w, "待机触发概率",
                    String.format(Locale.ROOT, "%.0f%%", globalDraft.idleFidgetChance() * 100),
                    () -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, clamp(globalDraft.idleFidgetChance() - 0.05D, 0.0D, 1.0D), null, null, null, null, null, null, null, null, null),
                    () -> globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, clamp(globalDraft.idleFidgetChance() + 0.05D, 0.0D, 1.0D), null, null, null, null, null, null, null, null, null));

            addNumericRow(left, sy + row * 4, w, "检查最小间隔",
                    String.format(Locale.ROOT, "%.1f 秒", globalDraft.idleFidgetIntervalMinSeconds()),
                    () -> {
                        double n = Math.max(1.0D, globalDraft.idleFidgetIntervalMinSeconds() - 1.0D);
                        globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, n, Math.max(n, globalDraft.idleFidgetIntervalMaxSeconds()), null, null, null, null, null, null, null, null, null, null);
                    },
                    () -> {
                        double n = Math.min(120.0D, globalDraft.idleFidgetIntervalMinSeconds() + 1.0D);
                        globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, n, Math.max(n, globalDraft.idleFidgetIntervalMaxSeconds()), null, null, null, null, null, null, null, null, null, null);
                    });

            addNumericRow(left, sy + row * 5, w, "检查最大间隔",
                    String.format(Locale.ROOT, "%.1f 秒", globalDraft.idleFidgetIntervalMaxSeconds()),
                    () -> {
                        double n = Math.max(globalDraft.idleFidgetIntervalMinSeconds(), globalDraft.idleFidgetIntervalMaxSeconds() - 2.0D);
                        globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, n, null, null, null, null, null, null, null, null, null, null);
                    },
                    () -> {
                        double n = Math.min(300.0D, globalDraft.idleFidgetIntervalMaxSeconds() + 2.0D);
                        globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, n, null, null, null, null, null, null, null, null, null, null);
                    });

            addNumericRow(left, sy + row * 6, w, "翻找最长时长 (2t/格)",
                    String.format(Locale.ROOT, "%.1f ~ %.1f 秒", globalDraft.idleFidgetDurationMinSeconds(), globalDraft.idleFidgetDurationMaxSeconds()),
                    () -> {
                        double n = Math.max(globalDraft.idleFidgetDurationMinSeconds(), globalDraft.idleFidgetDurationMaxSeconds() - 0.5D);
                        globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, n, null, null, null, null, null, null, null);
                    },
                    () -> {
                        double n = Math.min(8.0D, globalDraft.idleFidgetDurationMaxSeconds() + 0.5D);
                        globalDraft = withGlobal(null, null, null, null, null, null, null, null, null, null, null, null, null, n, null, null, null, null, null, null, null);
                    });
        }

        this.addRenderableWidget(Button.builder(Component.literal("§a保存 behavior.yml"), b -> {
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_GLOBAL, focusPlayerId, AngelNetwork.GSON.toJson(globalDraft)));
            statusBanner = "§e正在保存 behavior.yml...";
        }).bounds(left, this.height - 26, 136, 20).build());
    }

    // ==================== Tab 2：telemetry.yml（2 个子 Tab） ====================

    private void initTelemetryTab(int left, int y, int w) {
        addSubTabs(left, y, w, new String[]{"全局与退避", "采集器策略"}, telemetrySubTab,
                idx -> { telemetrySubTab = idx; rebuildWidgets(); });

        int sy = y + 24;
        int half = (w - 8) / 2;
        int row = 22;

        if (telemetrySubTab == 0) {
            addToggleBtn(left, sy, half, "采集调试日志", telemetryDraft.debug(),
                    v -> telemetryDraft = withTelemetry(v, null, null, null, null, null));
            addToggleBtn(left + half + 8, sy, half, "空闲指数退避", telemetryDraft.backoffEnabled(),
                    v -> telemetryDraft = withTelemetry(null, null, v, null, null, null));

            addNumericRow(left, sy + row, w, "最小上报间隔",
                    String.format(Locale.ROOT, "%.2f 秒", telemetryDraft.minReportIntervalSeconds()),
                    () -> telemetryDraft = withTelemetry(null, Math.max(0.0D, round2(telemetryDraft.minReportIntervalSeconds() - 0.1D)), null, null, null, null),
                    () -> telemetryDraft = withTelemetry(null, Math.min(10.0D, round2(telemetryDraft.minReportIntervalSeconds() + 0.1D)), null, null, null, null));

            addNumericRow(left, sy + row * 2, w, "退避倍率",
                    String.format(Locale.ROOT, "%.1fx", telemetryDraft.backoffMultiplier()),
                    () -> telemetryDraft = withTelemetry(null, null, null, Math.max(1.0D, round2(telemetryDraft.backoffMultiplier() - 0.5D)), null, null),
                    () -> telemetryDraft = withTelemetry(null, null, null, Math.min(5.0D, round2(telemetryDraft.backoffMultiplier() + 0.5D)), null, null));

            addNumericRow(left, sy + row * 3, w, "最大退避周期",
                    String.format(Locale.ROOT, "%.1f 秒", telemetryDraft.maxBackoffIntervalSeconds()),
                    () -> telemetryDraft = withTelemetry(null, null, null, null, Math.max(5.0D, telemetryDraft.maxBackoffIntervalSeconds() - 5.0D), null),
                    () -> telemetryDraft = withTelemetry(null, null, null, null, Math.min(120.0D, telemetryDraft.maxBackoffIntervalSeconds() + 5.0D), null));
        } else {
            String curName = COLLECTOR_NAMES[selectedCollectorIdx];
            addCycleBtn(left, sy, w,
                    "当前采集器 (" + (selectedCollectorIdx + 1) + "/" + COLLECTOR_NAMES.length + "): §e" + curName + " §7(点击切换)",
                    () -> selectedCollectorIdx = (selectedCollectorIdx + 1) % COLLECTOR_NAMES.length);

            CollectorPolicy pol = telemetryDraft.collectors().getOrDefault(
                    curName, new CollectorPolicy(false, false, true, 5.0D, 0.5D));

            addToggleBtn(left, sy + row, half, "定期上报 (periodic)", pol.periodic(),
                    v -> updateCollector(curName, new CollectorPolicy(v, pol.onChange(), pol.queryable(), pol.intervalSeconds(), pol.debounceSeconds())));
            addToggleBtn(left + half + 8, sy + row, half, "变化上报 (on_change)", pol.onChange(),
                    v -> updateCollector(curName, new CollectorPolicy(pol.periodic(), v, pol.queryable(), pol.intervalSeconds(), pol.debounceSeconds())));

            addToggleBtn(left, sy + row * 2, half, "主动查询 (queryable)", pol.queryable(),
                    v -> updateCollector(curName, new CollectorPolicy(pol.periodic(), pol.onChange(), v, pol.intervalSeconds(), pol.debounceSeconds())));

            addNumericRow(left, sy + row * 3, w, "上报周期 (interval)",
                    String.format(Locale.ROOT, "%.1f 秒", pol.intervalSeconds()),
                    () -> updateCollector(curName, new CollectorPolicy(pol.periodic(), pol.onChange(), pol.queryable(), Math.max(0.5D, round2(pol.intervalSeconds() - 1.0D)), pol.debounceSeconds())),
                    () -> updateCollector(curName, new CollectorPolicy(pol.periodic(), pol.onChange(), pol.queryable(), Math.min(120.0D, round2(pol.intervalSeconds() + 1.0D)), pol.debounceSeconds())));

            addNumericRow(left, sy + row * 4, w, "防抖窗口 (debounce)",
                    String.format(Locale.ROOT, "%.2f 秒", pol.debounceSeconds()),
                    () -> updateCollector(curName, new CollectorPolicy(pol.periodic(), pol.onChange(), pol.queryable(), pol.intervalSeconds(), Math.max(0.0D, round2(pol.debounceSeconds() - 0.1D)))),
                    () -> updateCollector(curName, new CollectorPolicy(pol.periodic(), pol.onChange(), pol.queryable(), pol.intervalSeconds(), Math.min(10.0D, round2(pol.debounceSeconds() + 0.1D)))));
        }

        this.addRenderableWidget(Button.builder(Component.literal("§a保存 telemetry.yml"), b -> {
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_TELEMETRY, focusPlayerId, AngelNetwork.GSON.toJson(telemetryDraft)));
            statusBanner = "§e正在保存 telemetry.yml...";
        }).bounds(left, this.height - 26, 144, 20).build());
    }

    private void updateCollector(String name, CollectorPolicy next) {
        Map<String, CollectorPolicy> copy = new LinkedHashMap<>(telemetryDraft.collectors());
        copy.put(name, next);
        telemetryDraft = withTelemetry(null, null, null, null, null, copy);
    }

    // ==================== Tab 3：models.yml（假人管理） ====================

    private void initModelsTab(int left, int y, int w) {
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
        String[] labels = {"显示名", "PlayerID", "3D模型名", "2D皮肤名", "WS地址", "BotID", "Token"};
        for (int i = 0; i < labels.length; i++) {
            rowTexts.add(new RowText(formX, y + i * 20 + 4, labels[i], 0xFFE0E0E0));
        }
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

        this.addRenderableWidget(Button.builder(Component.literal("§a保存并上线"), b -> {
            String pid = boxPlayerId.getValue().trim();
            if (pid.isEmpty()) {
                statusBanner = "§cPlayerID 不能为空！";
                return;
            }
            ModelEntry entry = new ModelEntry(
                    boxDisplayName.getValue().trim().isEmpty() ? pid : boxDisplayName.getValue().trim(),
                    pid, boxYsmModel.getValue().trim(), boxSkin2d.getValue().trim(),
                    boxAstrbotUrl.getValue().trim(), boxAstrbotId.getValue().trim(), boxAstrbotToken.getValue().trim()
            );
            focusPlayerId = pid;
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_MODEL_UPSERT, pid, AngelNetwork.GSON.toJson(entry)));
            statusBanner = "§e正在保存并上线 " + entry.displayName() + "...";
        }).bounds(left, this.height - 26, 84, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("配置此假人"), b -> {
            if (selectedModelIdx >= 0 && selectedModelIdx < modelsList.size()) {
                focusPlayerId = modelsList.get(selectedModelIdx).playerId();
                ClientPacketDistributor.sendToServer(new AngelNetwork.RequestConfigPayload(4, focusPlayerId));
            }
        }).bounds(left + 90, this.height - 26, 76, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("§c删除假人"), b -> {
            String pid = boxPlayerId.getValue().trim();
            if (!pid.isEmpty()) {
                ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                        AngelNetwork.SaveConfigPayload.KIND_MODEL_DELETE, pid, ""));
                statusBanner = "§e正在移除假人 " + pid + "...";
            }
        }).bounds(left + 172, this.height - 26, 68, 20).build());
    }

    // ==================== Tab 4：单实例稀疏覆盖（2 个子 Tab） ====================

    private void initOverrideTab(int left, int y, int w) {
        if (focusPlayerId.isEmpty()) {
            rowTexts.add(new RowText(left, y + 10, "§c请先在【假人】页选择假人，或点击假人背包右上角齿轮图标进入。", 0xFFFFFFFF));
            return;
        }
        rowTexts.add(new RowText(left, y + 2, "§b当前假人: " + focusPlayerId + " §7（灰色=继承全局，金色=单实例覆写）", 0xFFFFFFFF));
        addSubTabs(left, y + 16, w, new String[]{"生存与交互", "IDLE 待机"}, overrideSubTab,
                idx -> { overrideSubTab = idx; rebuildWidgets(); });

        int sy = y + 40;
        int half = (w - 8) / 2;
        int row = 22;

        if (overrideSubTab == 0) {
            addTriStateBtn(left, sy, half, "低血保命", overrideDraft.survivalReflexEnabled, globalDraft.survivalReflexEnabled(),
                    v -> overrideDraft.survivalReflexEnabled = v);
            addTriStateBtn(left + half + 8, sy, half, "修改地形", overrideDraft.allowWorldModify, globalDraft.allowWorldModify(),
                    v -> overrideDraft.allowWorldModify = v);

            addTriStateBtn(left, sy + row, half, "悬崖潜行", overrideDraft.edgeAutoSneak, globalDraft.edgeAutoSneak(),
                    v -> overrideDraft.edgeAutoSneak = v);
            addTriStateBtn(left + half + 8, sy + row, half, "睡觉豁免", overrideDraft.exemptFromSleepRatio, globalDraft.exemptFromSleepRatio(),
                    v -> overrideDraft.exemptFromSleepRatio = v);

            addCycleBtn(left, sy + row * 2, w,
                    "背包权限: " + (overrideDraft.playerInventoryAccess == null
                            ? "§7继承(" + accessLabel(globalDraft.playerInventoryAccess()) + ")"
                            : "§e覆写:" + accessLabel(overrideDraft.playerInventoryAccess)),
                    () -> {
                        if (overrideDraft.playerInventoryAccess == null) overrideDraft.playerInventoryAccess = BehaviorConfig.INV_READ_WRITE;
                        else if (BehaviorConfig.INV_READ_WRITE.equals(overrideDraft.playerInventoryAccess)) overrideDraft.playerInventoryAccess = BehaviorConfig.INV_READ_ONLY;
                        else if (BehaviorConfig.INV_READ_ONLY.equals(overrideDraft.playerInventoryAccess)) overrideDraft.playerInventoryAccess = BehaviorConfig.INV_OP_ONLY;
                        else overrideDraft.playerInventoryAccess = null;
                    });

            double curLowHp = overrideDraft.lowHealthRatio != null ? overrideDraft.lowHealthRatio : globalDraft.lowHealthRatio();
            addNumericRow(left, sy + row * 3, w, "保命血量阈值",
                    (overrideDraft.lowHealthRatio == null ? "§7继承 " : "§e覆写 ") + String.format(Locale.ROOT, "%.0f%%", curLowHp * 100),
                    () -> overrideDraft.lowHealthRatio = clamp(curLowHp - 0.05D, 0.05D, 0.90D),
                    () -> overrideDraft.lowHealthRatio = clamp(curLowHp + 0.05D, 0.05D, 0.90D));
        } else {
            addTriStateBtn(left, sy, half, "待机总控", overrideDraft.idleFidgetEnabled, globalDraft.idleFidgetEnabled(),
                    v -> overrideDraft.idleFidgetEnabled = v);
            addTriStateBtn(left + half + 8, sy, half, "低头翻包", overrideDraft.idleFidgetBag, globalDraft.idleFidgetBag(),
                    v -> overrideDraft.idleFidgetBag = v);

            addTriStateBtn(left, sy + row, half, "四处张望", overrideDraft.idleLookAround, globalDraft.idleLookAround(),
                    v -> overrideDraft.idleLookAround = v);
            addTriStateBtn(left + half + 8, sy + row, half, "蹲起小跳", overrideDraft.idleCrouchJump, globalDraft.idleCrouchJump(),
                    v -> overrideDraft.idleCrouchJump = v);

            addTriStateBtn(left, sy + row * 2, half, "无害空挥", overrideDraft.idleAirSwing, globalDraft.idleAirSwing(),
                    v -> overrideDraft.idleAirSwing = v);
            addTriStateBtn(left + half + 8, sy + row * 2, half, "翻箱倒柜", overrideDraft.idlePeekContainer, globalDraft.idlePeekContainer(),
                    v -> overrideDraft.idlePeekContainer = v);

            double curChance = overrideDraft.idleFidgetChance != null ? overrideDraft.idleFidgetChance : globalDraft.idleFidgetChance();
            addNumericRow(left, sy + row * 3, w, "待机触发概率",
                    (overrideDraft.idleFidgetChance == null ? "§7继承 " : "§e覆写 ") + String.format(Locale.ROOT, "%.0f%%", curChance * 100),
                    () -> overrideDraft.idleFidgetChance = clamp(curChance - 0.05D, 0.0D, 1.0D),
                    () -> overrideDraft.idleFidgetChance = clamp(curChance + 0.05D, 0.0D, 1.0D));
        }

        this.addRenderableWidget(Button.builder(Component.literal("§a保存单实例覆盖"), b -> {
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_OVERRIDE, focusPlayerId, AngelNetwork.GSON.toJson(overrideDraft)));
            statusBanner = "§e正在保存 " + focusPlayerId + " 的单实例覆盖...";
        }).bounds(left, this.height - 26, 118, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("§e全部恢复继承全局"), b -> {
            overrideDraft = new AvatarBehaviorOverride();
            ClientPacketDistributor.sendToServer(new AngelNetwork.SaveConfigPayload(
                    AngelNetwork.SaveConfigPayload.KIND_OVERRIDE, focusPlayerId, AngelNetwork.GSON.toJson(overrideDraft)));
            statusBanner = "§e已清空覆盖，恢复继承全局配置...";
        }).bounds(left + 124, this.height - 26, 126, 20).build());
    }

    // ==================== 通用组件构造 ====================

    private void addSubTabs(int left, int y, int w, String[] names, int active, Consumer<Integer> onPick) {
        int gap = 4;
        int sw = (w - gap * (names.length - 1)) / names.length;
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            String label = (active == i ? "§b▸ " + names[i] : "§7" + names[i]);
            this.addRenderableWidget(Button.builder(Component.literal(label), b -> onPick.accept(idx))
                    .bounds(left + i * (sw + gap), y, sw, 18).build());
        }
    }

    private void addNumericRow(int left, int y, int w, String label, String valText, Runnable onMinus, Runnable onPlus) {
        rowTexts.add(new RowText(left + 2, y + 5, label, 0xFFE8E8E8));
        int plusX = left + w - 22;
        int minusX = plusX - 24;
        rowTexts.add(new RowText(minusX - 108, y + 5, valText, 0xFFFFFF88));
        this.addRenderableWidget(Button.builder(Component.literal("-"), b -> { onMinus.run(); rebuildWidgets(); })
                .bounds(minusX, y, 22, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("+"), b -> { onPlus.run(); rebuildWidgets(); })
                .bounds(plusX, y, 22, 18).build());
    }

    private void addToggleBtn(int x, int y, int w, String label, boolean cur, Consumer<Boolean> setter) {
        this.addRenderableWidget(Button.builder(
                Component.literal(label + ": " + (cur ? "§a开" : "§c关")),
                b -> { setter.accept(!cur); rebuildWidgets(); }
        ).bounds(x, y, w, 18).build());
    }

    private void addTriStateBtn(int x, int y, int w, String label, Boolean ov, boolean globalVal, Consumer<Boolean> setter) {
        String stateText = (ov == null)
                ? "§7继承(" + (globalVal ? "开" : "关") + ")"
                : (ov ? "§e覆写:§a开" : "§e覆写:§c关");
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

    private static String accessLabel(String access) {
        if (BehaviorConfig.INV_READ_ONLY.equals(access)) return "仅查看";
        if (BehaviorConfig.INV_OP_ONLY.equals(access)) return "仅OP2";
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
            Boolean bag, Boolean look, Boolean crouch, Boolean swing, Boolean peek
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
                crouch != null ? crouch : g.idleCrouchJump(),
                swing != null ? swing : g.idleAirSwing(),
                peek != null ? peek : g.idlePeekContainer()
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
        int panelW = Math.min(410, this.width - 16);
        int left = (this.width - panelW) / 2;

        graphics.centeredText(this.font, this.title, this.width / 2, 6, 0xFFFFFFFF);
        if (offlinePreview) {
            graphics.centeredText(this.font, "请进入世界后使用（需 OP2 权限）", this.width / 2, this.height / 2 - 14, 0xFFFFFF55);
            graphics.centeredText(this.font, "游戏内可通过 Mods->Config、/angela ui 或假人背包齿轮图标打开", this.width / 2, this.height / 2 + 2, 0xFFCCCCCC);
            return;
        }
        for (RowText rt : rowTexts) {
            graphics.text(this.font, rt.text(), rt.x(), rt.y(), rt.color(), false);
        }
        if (!statusBanner.isEmpty()) {
            graphics.text(this.font, statusBanner, left, this.height - 40, 0xFFFFFFFF, false);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }
}
