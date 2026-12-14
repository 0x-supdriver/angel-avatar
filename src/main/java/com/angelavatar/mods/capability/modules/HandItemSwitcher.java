package com.angelavatar.mods.capability.modules;

import com.angelavatar.mods.entity.AngelFakePlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * “火柴人 vs Minecraft” 风格的统一主手轮询切物品钩子。
 *
 * <p>核心约束：
 * <ul>
 *   <li>假人主手永远锁定在快捷栏第 0 格（{@code selectedSlot = 0}），其余 1..35 格（快捷栏+背包）统一归一化为带序号的格子；</li>
 *   <li>切目标物品时不再瞬间把远端格子替换进主手，而是每隔 {@value #STEP_INTERVAL_TICKS} tick 按序号逐个与主手 0 格交换展示，
 *       直到翻到目标物品并正式落位到主手 0 格；</li>
 *   <li>每一步均为严格守恒的两格互换（先归位上一个临时预览格，再换入下一个格），任何时刻取消或中断都不会丢物品或复制物品。</li>
 * </ul>
 */
public final class HandItemSwitcher {

    public static final int MAIN_HAND_SLOT = 0;
    public static final long STEP_INTERVAL_TICKS = 2L;
    private static final int MAX_INTERMEDIATE_PREVIEWS = 5;

    public enum Status {
        /** 正在逐格轮询翻找中，调用方本 tick 继续等待。 */
        ROLLING,
        /** 目标物品已就位到主手第 0 格，可执行后续动作。 */
        READY,
        /** 背包 0..35 格中未找到符合条件的物品。 */
        NOT_FOUND
    }

    /** 一次主手轮询切换的状态会话（可存入 Task state）。 */
    public static final class Session {
        private final List<Integer> sequence;
        private int cursor = 0;
        private int activePreviewSlot = -1;
        private long nextStepTick = 0L;
        private boolean ready;
        private boolean notFound;

        private Session(List<Integer> sequence, boolean ready, boolean notFound) {
            this.sequence = sequence;
            this.ready = ready;
            this.notFound = notFound;
        }

        public static Session ready() {
            return new Session(List.of(), true, false);
        }

        public static Session notFound() {
            return new Session(List.of(), false, true);
        }

        public static Session rolling(List<Integer> sequence) {
            return new Session(sequence, false, false);
        }

        public boolean isNotFound() {
            return notFound;
        }

        public boolean isReady() {
            return ready;
        }

        /**
         * 推进一次轮询步进。
         *
         * @return {@link Status#READY} 表示目标物品已在主手 0 格就绪；
         *         {@link Status#ROLLING} 表示仍在翻找过程中；
         *         {@link Status#NOT_FOUND} 表示无匹配物品。
         */
        public Status step(AngelFakePlayer player, long gameTime) {
            if (notFound || player == null) {
                return Status.NOT_FOUND;
            }
            Inventory inv = player.getInventory();
            inv.setSelectedSlot(MAIN_HAND_SLOT);
            if (ready) {
                return Status.READY;
            }
            if (gameTime < nextStepTick) {
                return Status.ROLLING;
            }
            // 先归位上一格临时预览物品，保证 36 格严格守恒、不乱序
            if (activePreviewSlot > 0) {
                swapSlots(inv, MAIN_HAND_SLOT, activePreviewSlot);
                activePreviewSlot = -1;
                player.setHandPreviewUntil(Long.MIN_VALUE);
            }
            if (cursor >= sequence.size()) {
                ready = true;
                return Status.READY;
            }
            int slot = sequence.get(cursor++);
            swapSlots(inv, MAIN_HAND_SLOT, slot);
            if (cursor >= sequence.size()) {
                // 到达目标格：目标物品正式落位到 0 格，原 0 格物品落位到 targetSlot，不再归位
                activePreviewSlot = -1;
                player.setHandPreviewUntil(Long.MIN_VALUE);
                ready = true;
                return Status.READY;
            }
            // 仅为中间翻页预览格：下一次步进时会先归位再翻下一格
            activePreviewSlot = slot;
            nextStepTick = gameTime + STEP_INTERVAL_TICKS;
            player.setHandPreviewUntil(player.level().getGameTime() + STEP_INTERVAL_TICKS + 1);
            return Status.ROLLING;
        }

        /** 任务中途被取消时归位临时预览格，防止背包顺序残留临时态。 */
        public void cancel(AngelFakePlayer player) {
            if (player != null && activePreviewSlot > 0 && !ready) {
                swapSlots(player.getInventory(), MAIN_HAND_SLOT, activePreviewSlot);
                activePreviewSlot = -1;
                player.setHandPreviewUntil(Long.MIN_VALUE);
            }
        }
    }

    private HandItemSwitcher() {
    }

    /** 按自定义物品匹配条件开启一次主手轮询切换（覆盖 0..35 全部格子）。 */
    public static Session begin(AngelFakePlayer player, Predicate<ItemStack> matcher) {
        if (player == null || matcher == null) {
            return Session.notFound();
        }
        Inventory inv = player.getInventory();
        inv.setSelectedSlot(MAIN_HAND_SLOT);
        if (matcher.test(inv.getItem(MAIN_HAND_SLOT))) {
            return Session.ready();
        }
        int targetSlot = -1;
        for (int i = 1; i < 36; i++) {
            if (matcher.test(inv.getItem(i))) {
                targetSlot = i;
                break;
            }
        }
        if (targetSlot < 0) {
            return Session.notFound();
        }
        return beginBySlot(player, targetSlot);
    }

    /** 按指定目标格子序号（0..35）开启一次主手轮询切换。 */
    public static Session beginBySlot(AngelFakePlayer player, int targetSlot) {
        if (player == null || targetSlot < 0 || targetSlot >= 36) {
            return Session.notFound();
        }
        Inventory inv = player.getInventory();
        inv.setSelectedSlot(MAIN_HAND_SLOT);
        if (targetSlot == MAIN_HAND_SLOT) {
            return Session.ready();
        }
        List<Integer> nonEmptyBetween = new ArrayList<>();
        for (int i = 1; i < targetSlot; i++) {
            if (!inv.getItem(i).isEmpty()) {
                nonEmptyBetween.add(i);
            }
        }
        List<Integer> seq = buildRollSequence(nonEmptyBetween, targetSlot, MAX_INTERMEDIATE_PREVIEWS);
        return Session.rolling(seq);
    }

    /** 先满足采收要求，再比较挖速。不能用金镐的高速度掩盖其采收等级不足。 */
    public static Session beginBestTool(AngelFakePlayer player, BlockState targetBlock) {
        if (player == null || targetBlock == null) return Session.ready();
        return beginBySlot(player, bestToolSlot(player.getInventory(), targetBlock, MAIN_HAND_SLOT, 36));
    }

    static int bestToolSlot(Inventory inv, BlockState state, int initial, int slots) {
        int best = initial;
        boolean harvest = canHarvest(inv.getItem(best), state);
        double speed = toolSpeed(inv.getItem(best), state);
        for (int i = 0; i < slots; i++) {
            ItemStack candidate = inv.getItem(i);
            if (i == initial || candidate.isEmpty()) continue;
            boolean eligible = canHarvest(candidate, state);
            double candidateSpeed = toolSpeed(candidate, state);
            if (preferTool(eligible, candidateSpeed, harvest, speed)) {
                best = i;
                harvest = eligible;
                speed = candidateSpeed;
            }
        }
        return best;
    }

    static boolean preferTool(boolean eligible, double speed, boolean currentEligible, double currentSpeed) {
        return eligible != currentEligible ? eligible : speed > currentSpeed;
    }

    private static boolean canHarvest(ItemStack stack, BlockState state) {
        return !state.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(state);
    }

    // 背包候选只估算主手效率加成。实际进度由落位后的原版 getDestroyProgress 决定。
    private static double toolSpeed(ItemStack stack, BlockState state) {
        float base = stack.getDestroySpeed(state);
        if (base <= 1) return base;
        double[] bonus = {0};
        stack.forEachModifier(EquipmentSlot.MAINHAND, (attribute, modifier) -> {
            if (attribute.equals(Attributes.MINING_EFFICIENCY)
                    && modifier.operation() == AttributeModifier.Operation.ADD_VALUE) bonus[0] += modifier.amount();
        });
        return base + bonus[0];
    }

    /**
     * 纯 Java 轮询路径构建器（便于离线单元测试）：
     * 从 {@code nonEmptyBetween} 中按序号均匀采样最多 {@code maxPreviews} 个非空预览格，末尾追加 {@code targetSlot}。
     */
    public static List<Integer> buildRollSequence(List<Integer> nonEmptyBetween, int targetSlot, int maxPreviews) {
        List<Integer> seq = new ArrayList<>();
        if (nonEmptyBetween != null && !nonEmptyBetween.isEmpty() && maxPreviews > 0) {
            int n = nonEmptyBetween.size();
            if (n <= maxPreviews) {
                seq.addAll(nonEmptyBetween);
            } else {
                for (int k = 0; k < maxPreviews; k++) {
                    int idx = (int) Math.floor((double) k * n / maxPreviews);
                    seq.add(nonEmptyBetween.get(idx));
                }
            }
        }
        seq.add(targetSlot);
        return seq;
    }

    /** 两格严格守恒互换（同时同步快捷栏选中第 0 格）。 */
    public static void swapSlots(Inventory inv, int a, int b) {
        if (a == b) {
            return;
        }
        ItemStack stackA = inv.getItem(a).copy();
        ItemStack stackB = inv.getItem(b).copy();
        inv.setItem(a, stackB);
        inv.setItem(b, stackA);
    }
}
