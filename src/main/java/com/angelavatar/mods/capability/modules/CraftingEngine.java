package com.angelavatar.mods.capability.modules;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.mojang.datafixers.util.Pair;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.SmithingTableBlock;
import net.minecraft.world.level.block.StonecutterBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.EventHooks;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.CapabilityHandler;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.Task;
import com.angelavatar.mods.config.AvatarConfig;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 服务端无头合成引擎（零内置合成表、零客户端/JEI 依赖）。
 *
 * <p>直接读取 MC 服务端 {@link RecipeMap} 中的全部原版与模组配方，统一支持：
 * <ul>
 *   <li>2x2 背包手搓（{@code hand}）</li>
 *   <li>3x3 工作台（{@code crafting_table}）</li>
 *   <li>切石机（{@code stonecutter}）</li>
 *   <li>锻造台（{@code smithing}，含升级变换与盔甲纹饰）</li>
 * </ul>
 * <p>核心特性：
 * <ul>
 *   <li>单原语 {@code craft}：直接尝试合成；若材料不足或缺少工作站，返回清晰缺失清单并附带该目标配方的完整配方信息。</li>
 *   <li>虚拟背包预演 + 可选递归前置合成（默认关闭，支持配置/GUI 与单次参数覆盖，防环路且原子执行）。</li>
 * </ul>
 */
public final class CraftingEngine {

    private static final int MAX_RECURSION_DEPTH = 4;
    private static final int MAX_PLAN_STEPS = 24;
    private static final int WORKSTATION_SCAN_RADIUS = 5;

    /** 拟真合成演出节拍（tick）：打开工作站停顿 + 原料逐一过手展示 + 合成后手持成品。 */
    private static final int OPEN_STATION_TICKS = 8;
    private static final int OPEN_HAND_TICKS = 4;
    private static final int PREVIEW_PER_INGREDIENT_TICKS = 5;
    private static final int MAX_PREVIEW_INGREDIENTS = 4;
    private static final String STATE_SESSION = "craft_session";

    private CraftingEngine() {
    }

    /**
     * 创建支持拟真多 tick 演出（打开工作台时差 + 原料手里过一遍 + 合成完手持成品）的 {@link CapabilityHandler}。
     */
    public static CapabilityHandler createHandler() {
        return new CraftHandler();
    }

    public enum StationType {
        HAND("hand"),
        CRAFTING_TABLE("crafting_table"),
        STONECUTTER("stonecutter"),
        SMITHING("smithing");

        private final String id;

        StationType(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public static StationType parseFilter(String raw) {
            if (raw == null || raw.isBlank() || "auto".equalsIgnoreCase(raw.trim())) {
                return null;
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            for (StationType t : values()) {
                if (t.id.equals(norm)) {
                    return t;
                }
            }
            return null;
        }
    }

    /** 统一包装后的配方条目。 */
    private record RecipeEntry(
            String recipeId,
            StationType station,
            RecipeHolder<?> holder,
            ItemStack previewOutput,
            List<Ingredient> ingredients
    ) {
        String outputId() {
            if (previewOutput.isEmpty()) {
                return "";
            }
            return BuiltInRegistries.ITEM.getKey(previewOutput.getItem()).toString();
        }

        int outputCount() {
            return previewOutput.isEmpty() ? 1 : Math.max(1, previewOutput.getCount());
        }
    }

    /** 合并同标签/同物品后的原料需求汇总（用于清晰展示完整配方与缺失）。 */
    private record IngredientRequirement(
            String label,
            Ingredient representative,
            int required,
            int have
    ) {
        int missing() {
            return Math.max(0, required - have);
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ingredient", label);
            m.put("required", required);
            m.put("have", have);
            if (missing() > 0) {
                m.put("missing", missing());
            }
            return m;
        }
    }

    /** 规划好的单步合成任务。 */
    private record CraftStep(RecipeEntry entry, int batches) {
    }

    /** 多 tick 拟真合成会话状态：打开工作站停顿 -> 原料手里逐一过一遍 -> 真正合成并手持成品。 */
    private static final class CraftSession {
        final RecipeEntry mainTarget;
        final int mainBatches;
        final List<CraftStep> plan;
        final Map<StationType, BlockPos> stations;
        final boolean allowRecursion;
        final List<ItemStack> previewIngredients;
        final int openTicks;
        final BlockPos primaryStationPos;

        int elapsedTicks = 0;
        int lastShownIndex = -1;
        boolean visualOverridden = false;

        CraftSession(
                RecipeEntry mainTarget,
                int mainBatches,
                List<CraftStep> plan,
                Map<StationType, BlockPos> stations,
                boolean allowRecursion,
                List<ItemStack> previewIngredients
        ) {
            this.mainTarget = mainTarget;
            this.mainBatches = mainBatches;
            this.plan = plan;
            this.stations = stations;
            this.allowRecursion = allowRecursion;
            this.previewIngredients = previewIngredients;
            this.primaryStationPos = findPrimaryStationPos(mainTarget, plan, stations);
            this.openTicks = this.primaryStationPos != null ? OPEN_STATION_TICKS : OPEN_HAND_TICKS;
        }
    }

    /** 拟真多 tick 合成处理器。 */
    private static final class CraftHandler implements CapabilityHandler.ControlsLook {

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            return startInternal(ctx, task, args, true);
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            CraftSession session = task.getState(STATE_SESSION, CraftSession.class);
            if (session == null) {
                return task.finishWith(CapabilityResult.failed("合成会话丢失"));
            }
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive() || !(player.level() instanceof ServerLevel level)) {
                return task.finishWith(CapabilityResult.failed("假人离线或不可用"));
            }

            // 持续校验工作站仍在交互范围内
            if (session.primaryStationPos != null && !GameInteractionHelper.isWithinBlockReach(player, session.primaryStationPos)) {
                restoreVisualMainHand(player, level, session);
                return task.finishWith(CapabilityResult.failed("工作站已离开交互范围"));
            }

            // 保持看向工作站（或手搓时略微低头看手）
            if (session.primaryStationPos != null) {
                float[] angles = GameInteractionHelper.computeLookAngles(
                        player.getEyePosition(), Vec3.atCenterOf(session.primaryStationPos));
                GameInteractionHelper.smoothLookTowards(player, angles[0], angles[1], 32.0F, 3.0F);
            } else {
                GameInteractionHelper.smoothLookTowards(player, player.getYRot(), 24.0F, 12.0F, 3.0F);
            }

            int t = session.elapsedTicks++;
            int previewTotalTicks = session.previewIngredients.size() * PREVIEW_PER_INGREDIENT_TICKS;

            // 阶段 1：打开工作站 / 背包后的自然停顿（真人打开界面的时差）
            if (t < session.openTicks) {
                return false;
            }

            // 阶段 2：将本次合成涉及的原料依次在主手里过一遍（纯视觉包，零背包竞态风险）
            int previewElapsed = t - session.openTicks;
            if (previewElapsed < previewTotalTicks) {
                int idx = previewElapsed / PREVIEW_PER_INGREDIENT_TICKS;
                if (idx != session.lastShownIndex && idx < session.previewIngredients.size()) {
                    session.lastShownIndex = idx;
                    ItemStack sample = session.previewIngredients.get(idx);
                    broadcastVisualMainHand(player, level, sample);
                    session.visualOverridden = true;
                    player.swing(InteractionHand.MAIN_HAND, true);
                }
                return false;
            }

            // 阶段 3：真正执行合成，并将成品切到主手拿稳
            session.visualOverridden = false;
            CapabilityResult res = executePlan(
                    player, level, session.mainTarget, session.mainBatches,
                    session.plan, session.stations, session.allowRecursion
            );
            if (!res.isOk()) {
                // 若等待期间背包材料被外力拿走导致失败，确保恢复真实主手视觉
                broadcastVisualMainHand(player, level, player.getMainHandItem().copy());
            }
            return task.finishWith(res);
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            CraftSession session = task.getState(STATE_SESSION, CraftSession.class);
            AngelFakePlayer player = ctx.fakePlayer();
            if (session != null && player != null && player.level() instanceof ServerLevel level) {
                restoreVisualMainHand(player, level, session);
            }
        }
    }

    /**
     * 执行 {@code craft} 原语主入口（同步立即执行版，保留给测试或内部直接调用）。
     */
    public static CapabilityResult execute(AvatarRuntimeContext ctx, Map<String, Object> args) {
        return startInternal(ctx, null, args, false);
    }

    private static CapabilityResult startInternal(
            AvatarRuntimeContext ctx,
            Task task,
            Map<String, Object> args,
            boolean realisticAsync
    ) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null || !player.isAlive() || !(player.level() instanceof ServerLevel level)) {
            return CapabilityResult.failed("假人实体离线或未就绪，无法合成");
        }

        String rawItem = String.valueOf(args.getOrDefault("item", "")).trim();
        String rawRecipeId = String.valueOf(args.getOrDefault("recipe_id", "")).trim();
        if (rawItem.isEmpty() && rawRecipeId.isEmpty()) {
            return CapabilityResult.failed("请提供目标物品名称/ID（item）或配方 ID（recipe_id）");
        }

        int batches = args.get("count") instanceof Number n ? Math.max(1, Math.min(64, n.intValue())) : 1;
        String stationRaw = String.valueOf(args.getOrDefault("station", "auto")).trim();
        StationType stationFilter = StationType.parseFilter(stationRaw);

        boolean defaultAutoDeps = AvatarConfig.effectiveBehavior(ctx.playerId()).craftAutoDeps();
        boolean allowRecursion = args.get("auto_craft_deps") instanceof Boolean b ? b : defaultAutoDeps;

        BlockPos explicitPos = null;
        if (args.get("x") instanceof Number nx && args.get("y") instanceof Number ny && args.get("z") instanceof Number nz) {
            explicitPos = new BlockPos(nx.intValue(), ny.intValue(), nz.intValue());
        }

        Map<StationType, BlockPos> stations = findAvailableStations(player, level, explicitPos);
        List<RecipeEntry> allRecipes = collectAllRecipes(level);
        List<RecipeEntry> candidates = matchCandidates(allRecipes, rawItem, rawRecipeId, stationFilter);

        if (candidates.isEmpty()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("reason", "recipe_not_found");
            data.put("query", !rawRecipeId.isEmpty() ? rawRecipeId : rawItem);
            data.put("station_filter", stationRaw);
            return CapabilityResult.failed(
                    "未找到匹配 \"" + (!rawRecipeId.isEmpty() ? rawRecipeId : rawItem) + "\" 的合成配方"
                            + (stationFilter != null ? "（限定工作站: " + stationFilter.id() + "）" : ""),
                    data
            );
        }

        List<ItemStack> currentInv = snapshotInventory(player.getInventory());

        // 对候选配方按可执行性评分：直接可合成 > 允许递归可合成 > 工作站就绪且缺料最少 > 2x2优先 > 原版优先
        RecipeEntry bestRunnable = null;
        List<CraftStep> bestPlan = null;
        RecipeEntry bestFallback = null;
        int bestFallbackScore = Integer.MAX_VALUE;

        // 按索引建产物 -> 配方映射，供递归规划使用
        Map<Item, List<RecipeEntry>> byOutputItem = indexByOutputItem(allRecipes);

        for (RecipeEntry candidate : candidates) {
            boolean stationReady = isStationReady(candidate.station(), stations);
            if (stationReady) {
                // 先尝试不递归直接合成
                List<ItemStack> simDirect = copyStacks(currentInv);
                List<CraftStep> directPlan = new ArrayList<>();
                if (planCraft(candidate, batches, simDirect, 0, new HashSet<>(), false, stations, byOutputItem, directPlan)) {
                    bestRunnable = candidate;
                    bestPlan = directPlan;
                    break;
                }
                // 若允许递归且还没有找到直接可执行的，尝试递归规划
                if (allowRecursion && bestPlan == null) {
                    List<ItemStack> simRec = copyStacks(currentInv);
                    List<CraftStep> recPlan = new ArrayList<>();
                    if (planCraft(candidate, batches, simRec, 0, new HashSet<>(), true, stations, byOutputItem, recPlan)) {
                        bestRunnable = candidate;
                        bestPlan = recPlan;
                        // 继续看后面有没有无需递归直接可合的配方
                    }
                }
            }

            // 计算失败回退展示的最优目标配方（展示完整配方 + 缺失）
            List<IngredientRequirement> reqs = summarizeRequirements(candidate, batches, currentInv);
            int totalMissing = reqs.stream().mapToInt(IngredientRequirement::missing).sum();
            int score = (stationReady ? 0 : 10000) + totalMissing * 10 + candidate.station().ordinal();
            if (score < bestFallbackScore) {
                bestFallbackScore = score;
                bestFallback = candidate;
            }
        }

        if (bestRunnable != null && bestPlan != null) {
            if (realisticAsync && task != null) {
                List<ItemStack> previews = collectPreviewIngredients(bestPlan, currentInv);
                CraftSession session = new CraftSession(
                        bestRunnable, batches, bestPlan, stations, allowRecursion, previews
                );
                task.putState(STATE_SESSION, session);
                // 模拟真人右键打开工作站（转头瞄准 + 挥手）或低头手搓
                if (session.primaryStationPos != null) {
                    float[] angles = GameInteractionHelper.computeLookAngles(
                            player.getEyePosition(), Vec3.atCenterOf(session.primaryStationPos));
                    GameInteractionHelper.applyLook(player, angles[0], angles[1]);
                    player.swing(InteractionHand.MAIN_HAND, true);
                } else {
                    GameInteractionHelper.applyLook(player, player.getYRot(), 24.0F);
                }
                String outName = (bestRunnable.holder().value() instanceof SmithingTrimRecipe || bestRunnable.outputId().isEmpty())
                        ? bestRunnable.recipeId()
                        : bestRunnable.outputId();
                StringBuilder msg = new StringBuilder();
                msg.append("开始在 ").append(bestRunnable.station().id())
                        .append(" 合成 ").append(outName)
                        .append(" x").append(bestRunnable.outputCount() * batches);
                if (bestPlan.size() > 1) {
                    msg.append("（含 ").append(bestPlan.size() - 1).append(" 步自动前置合成）");
                }
                return CapabilityResult.accepted(task.uuid(), msg.toString());
            }
            return executePlan(player, level, bestRunnable, batches, bestPlan, stations, allowRecursion);
        }

        // 无法合成：返回失败原因 + 目标配方的完整配方信息 + 缺失列表 + 少量备选配方
        RecipeEntry target = bestFallback != null ? bestFallback : candidates.getFirst();
        boolean stationReady = isStationReady(target.station(), stations);
        List<IngredientRequirement> reqs = summarizeRequirements(target, batches, currentInv);
        List<Map<String, Object>> missingList = new ArrayList<>();
        List<String> missingSummary = new ArrayList<>();
        List<String> fullRecipeSummary = new ArrayList<>();

        for (IngredientRequirement req : reqs) {
            fullRecipeSummary.add(req.label() + " x" + req.required());
            if (req.missing() > 0) {
                missingList.add(req.toMap());
                missingSummary.add(req.label() + " x" + req.missing());
            }
        }

        String reason = !stationReady ? "missing_station" : "missing_ingredients";
        Map<String, Object> recipeMap = buildRecipeMap(target, batches, stationReady, reqs);

        List<Map<String, Object>> altList = new ArrayList<>();
        for (RecipeEntry alt : candidates) {
            if (alt == target) {
                continue;
            }
            Map<String, Object> am = new LinkedHashMap<>();
            am.put("recipe_id", alt.recipeId());
            am.put("station", alt.station().id());
            am.put("output", alt.outputId().isEmpty() ? alt.recipeId() : alt.outputId());
            am.put("output_count", alt.outputCount());
            altList.add(am);
            if (altList.size() >= 3) {
                break;
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reason", reason);
        data.put("auto_craft_deps", allowRecursion);
        data.put("batches", batches);
        data.put("recipe", recipeMap);
        data.put("missing", missingList);
        if (!altList.isEmpty()) {
            data.put("alternatives", altList);
        }

        StringBuilder msg = new StringBuilder();
        String outName = target.outputId().isEmpty() ? target.recipeId() : target.outputId();
        msg.append("合成 ").append(outName);
        if (batches > 1) {
            msg.append(" (x").append(batches).append("批)");
        }
        msg.append(" 失败：");
        if (!stationReady) {
            msg.append("附近可达范围内缺少工作站 ").append(target.station().id());
            if (!missingSummary.isEmpty()) {
                msg.append("，且缺少材料 [").append(String.join(", ", missingSummary)).append("]");
            }
        } else {
            msg.append("缺少材料 [").append(String.join(", ", missingSummary)).append("]");
        }
        msg.append("。完整配方(").append(target.recipeId()).append(", 工作站=")
                .append(target.station().id()).append(")：产出 ")
                .append(outName).append(" x").append(target.outputCount() * batches)
                .append("，需要 [").append(String.join(", ", fullRecipeSummary)).append("]");
        if (!allowRecursion && !missingSummary.isEmpty()) {
            msg.append("（当前未开启递归合成前置，如需自动合成前置材料可传 auto_craft_deps=true）");
        }

        return CapabilityResult.failed(msg.toString(), data);
    }

    /**
     * 按规划好的有序步骤执行真实合成。
     */
    private static CapabilityResult executePlan(
            AngelFakePlayer player,
            ServerLevel level,
            RecipeEntry mainTarget,
            int mainBatches,
            List<CraftStep> plan,
            Map<StationType, BlockPos> stations,
            boolean allowRecursion
    ) {
        List<Map<String, Object>> executedSteps = new ArrayList<>();
        int mainProducedTotal = 0;
        String mainProducedId = mainTarget.outputId();
        Item mainProducedItem = mainTarget.previewOutput().isEmpty() ? null : mainTarget.previewOutput().getItem();
        int droppedOverflow = 0;

        for (CraftStep step : plan) {
            RecipeEntry entry = step.entry();
            BlockPos stationPos = stations.get(entry.station());
            if (entry.station() != StationType.HAND) {
                if (stationPos == null || !GameInteractionHelper.isWithinBlockReach(player, stationPos)) {
                    return CapabilityResult.failed("工作站 " + entry.station().id() + " 已不在交互范围内，合成中止");
                }
                float[] angles = GameInteractionHelper.computeLookAngles(player.getEyePosition(), Vec3.atCenterOf(stationPos));
                GameInteractionHelper.applyLook(player, angles[0], angles[1]);
            }
            player.swing(InteractionHand.MAIN_HAND, true);

            int stepProduced = 0;
            String stepOutputId = entry.outputId();
            Item stepOutputItem = entry.previewOutput().isEmpty() ? null : entry.previewOutput().getItem();

            for (int b = 0; b < step.batches(); b++) {
                SingleBatchResult batchRes = executeSingleBatch(player, level, entry, stationPos);
                if (!batchRes.success()) {
                    return CapabilityResult.failed(
                            "执行合成步骤 " + entry.recipeId() + " 时失败：" + batchRes.error(),
                            Map.of("executed_steps", executedSteps)
                    );
                }
                stepProduced += batchRes.producedCount();
                if (!batchRes.producedItemId().isEmpty()) {
                    stepOutputId = batchRes.producedItemId();
                }
                if (batchRes.producedItem() != null) {
                    stepOutputItem = batchRes.producedItem();
                }
                droppedOverflow += batchRes.droppedCount();
            }

            Map<String, Object> stepInfo = new LinkedHashMap<>();
            stepInfo.put("recipe_id", entry.recipeId());
            stepInfo.put("station", entry.station().id());
            stepInfo.put("batches", step.batches());
            stepInfo.put("output", stepOutputId);
            stepInfo.put("produced", stepProduced);
            executedSteps.add(stepInfo);

            if (entry == mainTarget) {
                mainProducedTotal += stepProduced;
                if (!stepOutputId.isEmpty()) {
                    mainProducedId = stepOutputId;
                }
                if (stepOutputItem != null) {
                    mainProducedItem = stepOutputItem;
                }
            }
        }

        // 合成完成后将成品拿到主手上并同步视觉
        if (mainProducedItem != null) {
            equipResultToMainHand(player, level, mainProducedItem);
        } else {
            player.getInventory().setChanged();
            broadcastVisualMainHand(player, level, player.getMainHandItem().copy());
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recipe_id", mainTarget.recipeId());
        data.put("station", mainTarget.station().id());
        data.put("output", mainProducedId);
        data.put("crafted_count", mainProducedTotal);
        data.put("batches", mainBatches);
        data.put("auto_craft_deps", allowRecursion);
        data.put("steps", executedSteps);
        if (droppedOverflow > 0) {
            data.put("dropped_overflow", droppedOverflow);
        }

        StringBuilder msg = new StringBuilder();
        msg.append("已合成 ").append(mainProducedId).append(" x").append(mainProducedTotal)
                .append("（工作站: ").append(mainTarget.station().id()).append("）");
        if (executedSteps.size() > 1) {
            msg.append("，含 ").append(executedSteps.size() - 1).append(" 步自动前置合成");
        }
        if (droppedOverflow > 0) {
            msg.append("，背包已满掉落 ").append(droppedOverflow).append(" 件到脚边");
        }

        return CapabilityResult.success(msg.toString(), data);
    }

    private record SingleBatchResult(
            boolean success,
            Item producedItem,
            String producedItemId,
            int producedCount,
            int droppedCount,
            String error
    ) {
        static SingleBatchResult ok(Item item, String id, int count, int dropped) {
            return new SingleBatchResult(true, item, id, count, dropped, "");
        }

        static SingleBatchResult fail(String err) {
            return new SingleBatchResult(false, null, "", 0, 0, err);
        }
    }

    private static SingleBatchResult executeSingleBatch(
            AngelFakePlayer player,
            ServerLevel level,
            RecipeEntry entry,
            BlockPos stationPos
    ) {
        Inventory inv = player.getInventory();
        Recipe<?> rawRecipe = entry.holder().value();

        if (rawRecipe instanceof CraftingRecipe craftingRecipe) {
            return executeCraftingBatch(player, level, inv, craftingRecipe);
        }
        if (rawRecipe instanceof StonecutterRecipe stonecutterRecipe) {
            return executeStonecutterBatch(player, level, inv, stonecutterRecipe, stationPos);
        }
        if (rawRecipe instanceof SmithingRecipe smithingRecipe) {
            return executeSmithingBatch(player, level, inv, smithingRecipe, stationPos);
        }
        return SingleBatchResult.fail("不支持的配方类型: " + rawRecipe.getClass().getSimpleName());
    }

    private static SingleBatchResult executeCraftingBatch(
            AngelFakePlayer player,
            ServerLevel level,
            Inventory inv,
            CraftingRecipe recipe
    ) {
        int gridW;
        int gridH;
        List<ItemStack> gridItems;
        List<Integer> consumedSlots = new ArrayList<>();

        if (recipe instanceof ShapedRecipe shaped) {
            gridW = shaped.pattern.width();
            gridH = shaped.pattern.height();
            List<Optional<Ingredient>> pat = shaped.pattern.ingredients();
            gridItems = new ArrayList<>(gridW * gridH);
            // 先预检并锁定要消耗的槽位（支持同一槽位扣多件）
            int[] pendingDeduct = new int[36];
            for (int i = 0; i < gridW * gridH; i++) {
                Optional<Ingredient> opt = i < pat.size() ? pat.get(i) : Optional.empty();
                if (opt.isEmpty() || opt.get().isEmpty()) {
                    gridItems.add(ItemStack.EMPTY);
                } else {
                    int slot = findMatchingSlot(inv, opt.get(), pendingDeduct);
                    if (slot < 0) {
                        return SingleBatchResult.fail("背包原料不足");
                    }
                    pendingDeduct[slot]++;
                    consumedSlots.add(slot);
                    ItemStack single = inv.getItem(slot).copyWithCount(1);
                    gridItems.add(single);
                }
            }
        } else {
            List<Ingredient> ings = recipe.placementInfo().ingredients();
            int side = ings.size() <= 4 ? 2 : 3;
            gridW = side;
            gridH = side;
            gridItems = new ArrayList<>(side * side);
            int[] pendingDeduct = new int[36];
            for (Ingredient ing : ings) {
                int slot = findMatchingSlot(inv, ing, pendingDeduct);
                if (slot < 0) {
                    return SingleBatchResult.fail("背包原料不足");
                }
                pendingDeduct[slot]++;
                consumedSlots.add(slot);
                gridItems.add(inv.getItem(slot).copyWithCount(1));
            }
            while (gridItems.size() < side * side) {
                gridItems.add(ItemStack.EMPTY);
            }
        }

        CraftingInput input = CraftingInput.of(gridW, gridH, gridItems);
        if (!recipe.matches(input, level)) {
            return SingleBatchResult.fail("配方校验未通过（可能存在组件/NBT 约束不匹配）");
        }

        ItemStack result = recipe.assemble(input);
        if (result.isEmpty()) {
            return SingleBatchResult.fail("配方产物为空");
        }

        NonNullList<ItemStack> remainingItems = recipe.getRemainingItems(input);

        // 真正扣减原料
        for (int slot : consumedSlots) {
            inv.getItem(slot).shrink(1);
        }

        // 触发原版与 NeoForge 合成事件
        result.onCraftedBy(player, result.getCount());
        SimpleContainer craftMatrix = new SimpleContainer(gridItems.toArray(ItemStack[]::new));
        EventHooks.firePlayerCraftingEvent(player, result, craftMatrix);

        Item producedItem = result.getItem();
        String producedId = BuiltInRegistries.ITEM.getKey(producedItem).toString();
        int producedCount = result.getCount();
        int dropped = giveOrDrop(player, result);

        // 返还残余物品（如牛奶桶 -> 空桶，或模组耐久工具）
        for (ItemStack rem : remainingItems) {
            if (!rem.isEmpty()) {
                dropped += giveOrDrop(player, rem.copy());
            }
        }

        return SingleBatchResult.ok(producedItem, producedId, producedCount, dropped);
    }

    private static SingleBatchResult executeStonecutterBatch(
            AngelFakePlayer player,
            ServerLevel level,
            Inventory inv,
            StonecutterRecipe recipe,
            BlockPos stationPos
    ) {
        int[] pending = new int[36];
        int slot = findMatchingSlot(inv, recipe.input(), pending);
        if (slot < 0) {
            return SingleBatchResult.fail("切石机原料不足");
        }

        ItemStack single = inv.getItem(slot).copyWithCount(1);
        SingleRecipeInput input = new SingleRecipeInput(single);
        if (!recipe.matches(input, level)) {
            return SingleBatchResult.fail("切石机配方校验未通过");
        }

        ItemStack result = recipe.assemble(input);
        if (result.isEmpty()) {
            return SingleBatchResult.fail("切石机产物为空");
        }

        inv.getItem(slot).shrink(1);
        result.onCraftedBy(player, result.getCount());
        if (stationPos != null) {
            level.playSound(null, stationPos, SoundEvents.UI_STONECUTTER_TAKE_RESULT, SoundSource.BLOCKS, 1.0F, 1.0F);
        }

        Item producedItem = result.getItem();
        String producedId = BuiltInRegistries.ITEM.getKey(producedItem).toString();
        int producedCount = result.getCount();
        int dropped = giveOrDrop(player, result);
        return SingleBatchResult.ok(producedItem, producedId, producedCount, dropped);
    }

    private static SingleBatchResult executeSmithingBatch(
            AngelFakePlayer player,
            ServerLevel level,
            Inventory inv,
            SmithingRecipe recipe,
            BlockPos stationPos
    ) {
        int[] pending = new int[36];
        int templateSlot = -1;
        int baseSlot;
        int additionSlot = -1;

        if (recipe.templateIngredient().isPresent()) {
            templateSlot = findMatchingSlot(inv, recipe.templateIngredient().get(), pending);
            if (templateSlot < 0) {
                return SingleBatchResult.fail("缺少锻造模板");
            }
            pending[templateSlot]++;
        }

        baseSlot = findMatchingSlot(inv, recipe.baseIngredient(), pending);
        if (baseSlot < 0) {
            return SingleBatchResult.fail("缺少锻造基础装备");
        }
        pending[baseSlot]++;

        if (recipe.additionIngredient().isPresent()) {
            additionSlot = findMatchingSlot(inv, recipe.additionIngredient().get(), pending);
            if (additionSlot < 0) {
                return SingleBatchResult.fail("缺少锻造附加材料");
            }
            pending[additionSlot]++;
        }

        ItemStack templateStack = templateSlot >= 0 ? inv.getItem(templateSlot).copyWithCount(1) : ItemStack.EMPTY;
        ItemStack baseStack = inv.getItem(baseSlot).copyWithCount(1);
        ItemStack additionStack = additionSlot >= 0 ? inv.getItem(additionSlot).copyWithCount(1) : ItemStack.EMPTY;

        SmithingRecipeInput input = new SmithingRecipeInput(templateStack, baseStack, additionStack);
        if (!recipe.matches(input, level)) {
            return SingleBatchResult.fail("锻造台配方校验未通过");
        }

        ItemStack result = recipe.assemble(input);
        if (result.isEmpty()) {
            return SingleBatchResult.fail("锻造台产物为空");
        }

        if (templateSlot >= 0) {
            inv.getItem(templateSlot).shrink(1);
        }
        inv.getItem(baseSlot).shrink(1);
        if (additionSlot >= 0) {
            inv.getItem(additionSlot).shrink(1);
        }

        result.onCraftedBy(player, result.getCount());
        if (stationPos != null) {
            level.levelEvent(1044, stationPos, 0);
        }

        Item producedItem = result.getItem();
        String producedId = BuiltInRegistries.ITEM.getKey(producedItem).toString();
        int producedCount = result.getCount();
        int dropped = giveOrDrop(player, result);
        return SingleBatchResult.ok(producedItem, producedId, producedCount, dropped);
    }

    /**
     * 虚拟背包模拟规划（支持可选递归前置合成，防环路且绝不修改真实背包）。
     */
    private static boolean planCraft(
            RecipeEntry target,
            int batches,
            List<ItemStack> virtualInv,
            int depth,
            Set<Item> visitedOutputs,
            boolean allowRecursion,
            Map<StationType, BlockPos> stations,
            Map<Item, List<RecipeEntry>> byOutputItem,
            List<CraftStep> planOut
    ) {
        if (batches <= 0 || planOut.size() >= MAX_PLAN_STEPS) {
            return false;
        }
        if (!isStationReady(target.station(), stations)) {
            return false;
        }

        Item outItem = target.previewOutput().isEmpty() ? null : target.previewOutput().getItem();
        if (outItem != null && !visitedOutputs.add(outItem)) {
            return false; // 防止循环配方（如铁锭 <-> 铁块）
        }

        try {
            // 逐个原料需求检查，按 batches 倍数需要满足
            for (int b = 0; b < batches; b++) {
                for (Ingredient ing : target.ingredients()) {
                    if (consumeVirtual(virtualInv, ing)) {
                        continue;
                    }
                    if (!allowRecursion || depth >= MAX_RECURSION_DEPTH) {
                        return false;
                    }
                    // 尝试递归合成该原料对应的某一种子物品
                    if (!tryCraftDependency(ing, virtualInv, depth + 1, visitedOutputs, stations, byOutputItem, planOut)) {
                        return false;
                    }
                    if (!consumeVirtual(virtualInv, ing)) {
                        return false;
                    }
                }
            }

            // 将本步骤产物加入虚拟背包（供上层递归使用多余零头）
            if (!target.previewOutput().isEmpty()) {
                int totalOut = target.outputCount() * batches;
                addVirtual(virtualInv, target.previewOutput().copyWithCount(totalOut));
            }
            // 合并连续相同配方的步骤，避免输出过于零碎
            if (!planOut.isEmpty() && planOut.getLast().entry() == target) {
                CraftStep prev = planOut.removeLast();
                planOut.add(new CraftStep(target, prev.batches() + batches));
            } else {
                planOut.add(new CraftStep(target, batches));
            }
            return true;
        } finally {
            if (outItem != null) {
                visitedOutputs.remove(outItem);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean tryCraftDependency(
            Ingredient ing,
            List<ItemStack> virtualInv,
            int nextDepth,
            Set<Item> visitedOutputs,
            Map<StationType, BlockPos> stations,
            Map<Item, List<RecipeEntry>> byOutputItem,
            List<CraftStep> planOut
    ) {
        List<Item> candidateItems = ing.items().map(Holder::value).distinct().toList();
        for (Item item : candidateItems) {
            if (visitedOutputs.contains(item)) {
                continue;
            }
            List<RecipeEntry> subRecipes = byOutputItem.get(item);
            if (subRecipes == null || subRecipes.isEmpty()) {
                continue;
            }
            for (RecipeEntry sub : subRecipes) {
                if (!isStationReady(sub.station(), stations)) {
                    continue;
                }
                // 使用隔离副本试算，失败不影响当前 virtualInv 和 planOut
                List<ItemStack> simInv = copyStacks(virtualInv);
                List<CraftStep> simPlan = new ArrayList<>(planOut);
                if (planCraft(sub, 1, simInv, nextDepth, visitedOutputs, true, stations, byOutputItem, simPlan)) {
                    virtualInv.clear();
                    virtualInv.addAll(simInv);
                    planOut.clear();
                    planOut.addAll(simPlan);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 收集服务端全部受支持配方（2x2/3x3 工作台、切石机、锻造台）。
     */
    private static List<RecipeEntry> collectAllRecipes(ServerLevel level) {
        RecipeMap recipeMap = level.recipeAccess().recipeMap();
        ContextMap displayCtx = SlotDisplayContext.fromLevel(level);
        List<RecipeEntry> result = new ArrayList<>();

        // 1. 工作台 / 2x2 手搓
        Collection<RecipeHolder<CraftingRecipe>> craftingRecipes = recipeMap.byType(RecipeType.CRAFTING);
        for (RecipeHolder<CraftingRecipe> holder : craftingRecipes) {
            CraftingRecipe recipe = holder.value();
            if (recipe.isSpecial()) {
                continue;
            }
            PlacementInfo placement = recipe.placementInfo();
            if (placement.isImpossibleToPlace() || placement.ingredients().isEmpty()) {
                continue;
            }
            ItemStack output = resolvePreviewOutput(recipe.display(), displayCtx, () -> recipe.assemble(CraftingInput.EMPTY));
            if (output.isEmpty()) {
                continue;
            }
            StationType station = isFitsIn2x2(recipe, placement) ? StationType.HAND : StationType.CRAFTING_TABLE;
            result.add(new RecipeEntry(holder.id().identifier().toString(), station, holder, output, placement.ingredients()));
        }

        // 2. 切石机
        Collection<RecipeHolder<StonecutterRecipe>> stonecutterRecipes = recipeMap.byType(RecipeType.STONECUTTING);
        for (RecipeHolder<StonecutterRecipe> holder : stonecutterRecipes) {
            StonecutterRecipe recipe = holder.value();
            ItemStack output = resolvePreviewOutput(recipe.display(), displayCtx, () -> recipe.assemble(new SingleRecipeInput(ItemStack.EMPTY)));
            if (output.isEmpty() || recipe.input().isEmpty()) {
                continue;
            }
            result.add(new RecipeEntry(holder.id().identifier().toString(), StationType.STONECUTTER, holder, output, List.of(recipe.input())));
        }

        // 3. 锻造台
        Collection<RecipeHolder<SmithingRecipe>> smithingRecipes = recipeMap.byType(RecipeType.SMITHING);
        for (RecipeHolder<SmithingRecipe> holder : smithingRecipes) {
            SmithingRecipe recipe = holder.value();
            List<Ingredient> ings = new ArrayList<>(3);
            recipe.templateIngredient().filter(i -> !i.isEmpty()).ifPresent(ings::add);
            if (!recipe.baseIngredient().isEmpty()) {
                ings.add(recipe.baseIngredient());
            }
            recipe.additionIngredient().filter(i -> !i.isEmpty()).ifPresent(ings::add);
            if (ings.isEmpty()) {
                continue;
            }
            ItemStack preview = resolvePreviewOutput(
                    recipe.display(),
                    displayCtx,
                    () -> recipe.assemble(new SmithingRecipeInput(ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY))
            );
            result.add(new RecipeEntry(holder.id().identifier().toString(), StationType.SMITHING, holder, preview, ings));
        }

        return result;
    }

    private static ItemStack resolvePreviewOutput(
            List<RecipeDisplay> displays,
            ContextMap ctx,
            java.util.function.Supplier<ItemStack> fallbackAssembler
    ) {
        if (displays != null) {
            for (RecipeDisplay d : displays) {
                try {
                    ItemStack stack = d.result().resolveForFirstStack(ctx);
                    if (stack != null && !stack.isEmpty()) {
                        return stack;
                    }
                } catch (RuntimeException ignored) {
                    // 部分动态展示在空上下文下可能抛出异常，转入兜底
                }
            }
        }
        try {
            ItemStack assembled = fallbackAssembler.get();
            if (assembled != null && !assembled.isEmpty()) {
                return assembled;
            }
        } catch (RuntimeException ignored) {
            // 某些配方（如 TransmuteRecipe / SmithingTrimRecipe）在空输入下会越界或返回空，忽略即可
        }
        return ItemStack.EMPTY;
    }

    private static boolean isFitsIn2x2(CraftingRecipe recipe, PlacementInfo placement) {
        if (recipe instanceof ShapedRecipe shaped) {
            return shaped.pattern.width() <= 2 && shaped.pattern.height() <= 2;
        }
        return placement.ingredients().size() <= 4;
    }

    private static List<RecipeEntry> matchCandidates(
            List<RecipeEntry> allRecipes,
            String rawItem,
            String rawRecipeId,
            StationType stationFilter
    ) {
        String normRecipeId = normalizeId(rawRecipeId);
        String normItem = normalizeId(rawItem);
        String lowerRaw = rawItem.toLowerCase(Locale.ROOT);

        record Scored(RecipeEntry entry, int tier) {
        }

        List<Scored> matched = new ArrayList<>();
        for (RecipeEntry e : allRecipes) {
            if (stationFilter != null && e.station() != stationFilter) {
                continue;
            }

            if (!normRecipeId.isEmpty()) {
                if (e.recipeId().equalsIgnoreCase(normRecipeId) || e.recipeId().equalsIgnoreCase(rawRecipeId)) {
                    matched.add(new Scored(e, 0));
                }
                continue;
            }

            String outId = e.outputId().toLowerCase(Locale.ROOT);
            String outPath = outId.contains(":") ? outId.substring(outId.indexOf(':') + 1) : outId;
            String recIdLower = e.recipeId().toLowerCase(Locale.ROOT);
            String recPath = recIdLower.contains(":") ? recIdLower.substring(recIdLower.indexOf(':') + 1) : recIdLower;

            int tier = -1;
            if (!outId.isEmpty() && outId.equals(normItem)) {
                tier = 1; // 产物精确 ID 命中
            } else if (!outPath.isEmpty() && outPath.equals(lowerRaw)) {
                tier = 2; // 跨模组产物 path 精确命中
            } else if (recIdLower.equals(normItem) || recPath.equals(lowerRaw)) {
                tier = 3; // 配方 ID 精确命中（含锻造纹饰）
            } else if (!outId.isEmpty() && (outId.contains(lowerRaw)
                    || e.previewOutput().getHoverName().getString().toLowerCase(Locale.ROOT).contains(lowerRaw))) {
                tier = 4; // 产物模糊匹配
            } else if (recIdLower.contains(lowerRaw)) {
                tier = 5; // 配方 ID 模糊匹配
            }

            if (tier >= 0) {
                matched.add(new Scored(e, tier));
            }
        }

        matched.sort(Comparator
                .comparingInt(Scored::tier)
                .thenComparingInt(s -> s.entry().station().ordinal())
                .thenComparing(s -> s.entry().recipeId().startsWith("minecraft:") ? 0 : 1)
                .thenComparing(s -> s.entry().recipeId()));

        // 若存在精确命中（tier <= 3），不混入大量无关的模糊匹配
        int bestTier = matched.isEmpty() ? 99 : matched.getFirst().tier();
        List<RecipeEntry> out = new ArrayList<>();
        for (Scored s : matched) {
            if (bestTier <= 3 && s.tier() > 3) {
                break;
            }
            out.add(s.entry());
            if (out.size() >= 32) {
                break;
            }
        }
        return out;
    }

    private static Map<Item, List<RecipeEntry>> indexByOutputItem(List<RecipeEntry> allRecipes) {
        Map<Item, List<RecipeEntry>> map = new HashMap<>();
        for (RecipeEntry e : allRecipes) {
            if (e.previewOutput().isEmpty()) {
                continue;
            }
            map.computeIfAbsent(e.previewOutput().getItem(), k -> new ArrayList<>()).add(e);
        }
        // 优先手搓、工作台，原版配方靠前
        for (List<RecipeEntry> list : map.values()) {
            list.sort(Comparator
                    .comparingInt((RecipeEntry e) -> e.station().ordinal())
                    .thenComparing(e -> e.recipeId().startsWith("minecraft:") ? 0 : 1)
                    .thenComparingInt(e -> e.ingredients().size()));
        }
        return map;
    }

    private static Map<StationType, BlockPos> findAvailableStations(
            AngelFakePlayer player,
            ServerLevel level,
            BlockPos explicitPos
    ) {
        Map<StationType, BlockPos> map = new LinkedHashMap<>();
        if (explicitPos != null) {
            if (GameInteractionHelper.isWithinBlockReach(player, explicitPos)) {
                StationType t = classifyStationBlock(level.getBlockState(explicitPos));
                if (t != null) {
                    map.put(t, explicitPos);
                }
            }
            return map;
        }

        BlockPos center = player.blockPosition();
        Map<StationType, Double> bestDistSq = new HashMap<>();
        Vec3 eye = player.getEyePosition();

        for (int dx = -WORKSTATION_SCAN_RADIUS; dx <= WORKSTATION_SCAN_RADIUS; dx++) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dz = -WORKSTATION_SCAN_RADIUS; dz <= WORKSTATION_SCAN_RADIUS; dz++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    BlockState state = level.getBlockState(pos);
                    StationType type = classifyStationBlock(state);
                    if (type == null) {
                        continue;
                    }
                    if (!GameInteractionHelper.isWithinBlockReach(player, pos)) {
                        continue;
                    }
                    double dSq = eye.distanceToSqr(Vec3.atCenterOf(pos));
                    if (dSq < bestDistSq.getOrDefault(type, Double.MAX_VALUE)) {
                        bestDistSq.put(type, dSq);
                        map.put(type, pos.immutable());
                    }
                }
            }
        }
        return map;
    }

    private static StationType classifyStationBlock(BlockState state) {
        if (state.is(Blocks.SMITHING_TABLE) || state.getBlock() instanceof SmithingTableBlock) {
            return StationType.SMITHING;
        }
        if (state.is(Blocks.STONECUTTER) || state.getBlock() instanceof StonecutterBlock) {
            return StationType.STONECUTTER;
        }
        if (state.is(Blocks.CRAFTING_TABLE) || state.getBlock() instanceof CraftingTableBlock) {
            return StationType.CRAFTING_TABLE;
        }
        return null;
    }

    private static boolean isStationReady(StationType station, Map<StationType, BlockPos> stations) {
        return station == StationType.HAND || stations.containsKey(station);
    }

    /**
     * 汇总某条配方在 batches 批下的完整原料需求与当前背包拥有量（用于失败时返回完整配方与缺失）。
     */
    private static List<IngredientRequirement> summarizeRequirements(
            RecipeEntry entry,
            int batches,
            List<ItemStack> currentInv
    ) {
        Map<String, Ingredient> labelToIng = new LinkedHashMap<>();
        Map<String, Integer> labelToReq = new LinkedHashMap<>();

        for (Ingredient ing : entry.ingredients()) {
            String label = describeIngredient(ing);
            labelToIng.putIfAbsent(label, ing);
            labelToReq.merge(label, batches, Integer::sum);
        }

        // 用虚拟背包逐项扣减来精确统计每项“实际可分配拥有量”，避免两项同 Tag 原料重复计数
        List<ItemStack> simInv = copyStacks(currentInv);
        List<IngredientRequirement> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : labelToReq.entrySet()) {
            String label = e.getKey();
            int req = e.getValue();
            Ingredient ing = labelToIng.get(label);
            int have = 0;
            for (int i = 0; i < req; i++) {
                if (consumeVirtual(simInv, ing)) {
                    have++;
                } else {
                    break;
                }
            }
            out.add(new IngredientRequirement(label, ing, req, have));
        }
        return out;
    }

    private static Map<String, Object> buildRecipeMap(
            RecipeEntry entry,
            int batches,
            boolean stationReady,
            List<IngredientRequirement> reqs
    ) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("recipe_id", entry.recipeId());
        map.put("station", entry.station().id());
        map.put("station_ready", stationReady);
        map.put("output_item", entry.outputId().isEmpty() ? entry.recipeId() : entry.outputId());
        map.put("output_count", entry.outputCount() * batches);
        List<Map<String, Object>> ingList = new ArrayList<>();
        for (IngredientRequirement req : reqs) {
            ingList.add(req.toMap());
        }
        map.put("ingredients", ingList);
        return map;
    }

    @SuppressWarnings("deprecation")
    private static String describeIngredient(Ingredient ing) {
        List<String> ids = ing.items()
                .map(h -> BuiltInRegistries.ITEM.getKey(h.value()).toString())
                .distinct()
                .toList();
        if (ids.size() == 1) {
            return ids.getFirst();
        }
        SlotDisplay display = ing.display();
        if (display instanceof SlotDisplay.TagSlotDisplay tagDisplay) {
            String tag = "#" + tagDisplay.tag().location();
            return ids.isEmpty() ? tag : tag + "(例:" + ids.getFirst() + ")";
        }
        if (ids.isEmpty()) {
            return "unknown_ingredient";
        }
        if (ids.size() <= 3) {
            return String.join("|", ids);
        }
        return ids.get(0) + "|" + ids.get(1) + "...(共" + ids.size() + "种)";
    }

    private static int findMatchingSlot(Inventory inv, Ingredient ing, int[] pendingDeduct) {
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.getCount() - pendingDeduct[i] > 0 && ing.test(stack)) {
                return i;
            }
        }
        return -1;
    }

    private static List<ItemStack> snapshotInventory(Inventory inv) {
        List<ItemStack> list = new ArrayList<>(36);
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty()) {
                list.add(s.copy());
            }
        }
        return list;
    }

    private static List<ItemStack> copyStacks(List<ItemStack> src) {
        List<ItemStack> copy = new ArrayList<>(src.size());
        for (ItemStack s : src) {
            if (!s.isEmpty()) {
                copy.add(s.copy());
            }
        }
        return copy;
    }

    private static boolean consumeVirtual(List<ItemStack> virtualInv, Ingredient ing) {
        for (int i = 0; i < virtualInv.size(); i++) {
            ItemStack s = virtualInv.get(i);
            if (!s.isEmpty() && ing.test(s)) {
                s.shrink(1);
                if (s.isEmpty()) {
                    virtualInv.remove(i);
                }
                return true;
            }
        }
        return false;
    }

    private static void addVirtual(List<ItemStack> virtualInv, ItemStack toAdd) {
        if (toAdd.isEmpty()) {
            return;
        }
        for (ItemStack existing : virtualInv) {
            if (ItemStack.isSameItemSameComponents(existing, toAdd)) {
                existing.grow(toAdd.getCount());
                return;
            }
        }
        virtualInv.add(toAdd);
    }

    private static int giveOrDrop(AngelFakePlayer player, ItemStack stack) {
        if (stack.isEmpty()) {
            return 0;
        }
        int dropped = 0;
        Inventory inv = player.getInventory();
        if (!inv.add(stack) && !stack.isEmpty()) {
            dropped = stack.getCount();
            player.drop(stack, false);
        }
        return dropped;
    }

    private static BlockPos findPrimaryStationPos(
            RecipeEntry mainTarget,
            List<CraftStep> plan,
            Map<StationType, BlockPos> stations
    ) {
        if (mainTarget.station() != StationType.HAND) {
            BlockPos pos = stations.get(mainTarget.station());
            if (pos != null) {
                return pos;
            }
        }
        for (CraftStep step : plan) {
            if (step.entry().station() != StationType.HAND) {
                BlockPos pos = stations.get(step.entry().station());
                if (pos != null) {
                    return pos;
                }
            }
        }
        return null;
    }

    /**
     * 收集本次合成演出要“在手里过一遍”的去重原料样本（优先取真实背包中的物品，递归中间产物也纳入展示，最多 4 种）。
     */
    private static List<ItemStack> collectPreviewIngredients(List<CraftStep> plan, List<ItemStack> currentInv) {
        List<ItemStack> previews = new ArrayList<>();
        Set<Item> seen = new HashSet<>();

        for (CraftStep step : plan) {
            for (Ingredient ing : step.entry().ingredients()) {
                for (ItemStack invStack : currentInv) {
                    if (!invStack.isEmpty() && ing.test(invStack) && seen.add(invStack.getItem())) {
                        previews.add(invStack.copyWithCount(1));
                        break;
                    }
                }
                if (previews.size() >= MAX_PREVIEW_INGREDIENTS) {
                    return previews;
                }
            }
            // 如果是递归前置步骤，也展示一下刚合出来的中间产物（例如木板 / 木棍）
            if (step != plan.getLast() && !step.entry().previewOutput().isEmpty()) {
                Item mid = step.entry().previewOutput().getItem();
                if (seen.add(mid) && previews.size() < MAX_PREVIEW_INGREDIENTS) {
                    previews.add(step.entry().previewOutput().copyWithCount(1));
                }
            }
        }
        return previews;
    }

    private static void broadcastVisualMainHand(AngelFakePlayer player, ServerLevel level, ItemStack stack) {
        ClientboundSetEquipmentPacket pkt = new ClientboundSetEquipmentPacket(
                player.getId(),
                List.of(Pair.of(EquipmentSlot.MAINHAND, stack == null ? ItemStack.EMPTY : stack.copy()))
        );
        level.getChunkSource().sendToTrackingPlayers(player, pkt);
    }

    private static void restoreVisualMainHand(AngelFakePlayer player, ServerLevel level, CraftSession session) {
        if (session.visualOverridden) {
            session.visualOverridden = false;
            broadcastVisualMainHand(player, level, player.getMainHandItem().copy());
        }
    }

    /**
     * 将最终合成产物真正切到假人主手上并同步给周围玩家（快捷栏已有则直接选中；在背包主区则优先换入空快捷栏或当前主手槽）。
     */
    private static void equipResultToMainHand(AngelFakePlayer player, ServerLevel level, Item targetItem) {
        Inventory inv = player.getInventory();
        int hotbarMatch = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.is(targetItem)) {
                hotbarMatch = i;
                break;
            }
        }
        if (hotbarMatch >= 0) {
            inv.setSelectedSlot(hotbarMatch);
        } else {
            int mainMatch = -1;
            for (int i = 9; i < 36; i++) {
                ItemStack s = inv.getItem(i);
                if (!s.isEmpty() && s.is(targetItem)) {
                    mainMatch = i;
                    break;
                }
            }
            if (mainMatch >= 0) {
                int targetHotbar = inv.getSelectedSlot();
                if (targetHotbar < 0 || targetHotbar >= 9) {
                    targetHotbar = 0;
                }
                for (int i = 0; i < 9; i++) {
                    if (inv.getItem(i).isEmpty()) {
                        targetHotbar = i;
                        break;
                    }
                }
                ItemStack prevHotbar = inv.getItem(targetHotbar).copy();
                ItemStack crafted = inv.getItem(mainMatch).copy();
                inv.setItem(targetHotbar, crafted);
                inv.setItem(mainMatch, prevHotbar);
                inv.setSelectedSlot(targetHotbar);
            }
        }
        inv.setChanged();
        broadcastVisualMainHand(player, level, player.getMainHandItem().copy());
    }

    private static String normalizeId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.contains(":")) {
            return trimmed;
        }
        Identifier parsed = Identifier.tryParse("minecraft:" + trimmed);
        return parsed != null ? parsed.toString() : trimmed;
    }
}
