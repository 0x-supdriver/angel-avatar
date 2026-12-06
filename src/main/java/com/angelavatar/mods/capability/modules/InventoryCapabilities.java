package com.angelavatar.mods.capability.modules;

import java.util.List;
import java.util.Map;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import com.angelavatar.mods.capability.AvatarRuntimeContext;
import com.angelavatar.mods.capability.Capability;
import com.angelavatar.mods.capability.CapabilityChannel;
import com.angelavatar.mods.capability.CapabilityId;
import com.angelavatar.mods.capability.CapabilityRegistry;
import com.angelavatar.mods.capability.CapabilityResult;
import com.angelavatar.mods.capability.ParamSchema;
import com.angelavatar.mods.capability.Task;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * 0x4 物品栏与生存能力子模块：select_slot / drop_item / eat。
 */
public final class InventoryCapabilities {

    public static final int ID_SELECT_SLOT = CapabilityId.encode(CapabilityId.MODULE_INVENTORY, 0x00);
    public static final int ID_EQUIP = CapabilityId.encode(CapabilityId.MODULE_INVENTORY, 0x01);
    public static final int ID_DROP_ITEM = CapabilityId.encode(CapabilityId.MODULE_INVENTORY, 0x02);
    public static final int ID_EAT = CapabilityId.encode(CapabilityId.MODULE_INVENTORY, 0x03);
    public static final int ID_EAT_SLOT = CapabilityId.encode(CapabilityId.MODULE_INVENTORY, 0x04);

    private static final java.util.Set<String> HARMFUL_FOOD_IDS = java.util.Set.of(
            "minecraft:rotten_flesh",
            "minecraft:poisonous_potato",
            "minecraft:spider_eye",
            "minecraft:pufferfish",
            "minecraft:chicken"
    );

    private InventoryCapabilities() {
    }

    public static void registerAll(CapabilityRegistry registry) {
        registry.register(new Capability(
                ID_SELECT_SLOT,
                "select_slot",
                "按顺序轮询将指定序号格子（0-35）的物品切换至主手第 0 格",
                CapabilityChannel.HAND,
                true,
                true,
                5,
                List.of(
                        ParamSchema.required("slot", ParamSchema.ParamType.INT, "0..35")
                ),
                new SelectSlotHandler()
        ));

        registry.register(new Capability(
                ID_EQUIP,
                "equip",
                "拟真逐件穿戴背包中的护甲（带穿甲音效）或将指定槽位物品装备到副手",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("mode", ParamSchema.ParamType.ENUM, "armor", "armor|offhand"),
                        ParamSchema.optional("slot", ParamSchema.ParamType.INT, 0, "0..35")
                ),
                new EquipHandler()
        ));

        registry.register(new Capability(
                ID_DROP_ITEM,
                "drop_item",
                "丢弃当前主手物品（可选丢弃整组或单个）",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("all", ParamSchema.ParamType.BOOL, false, "true|false")
                ),
                InventoryCapabilities::handleDropItem
        ));

        registry.register(new Capability(
                ID_EAT,
                "eat",
                "安全进食：按顺序轮询切出安全食物并完整咀嚼吃完（跳过腐肉/毒马铃薯/河豚等有害食物）",
                CapabilityChannel.HAND,
                true,
                true,
                20,
                List.of(),
                new EatHandler(false)
        ));

        registry.register(new Capability(
                ID_EAT_SLOT,
                "eat_slot",
                "强制食用指定格子（0-35）的食物并完整咀嚼吃完（不做有害食物过滤，支持金苹果/腐肉等）",
                CapabilityChannel.HAND,
                true,
                true,
                20,
                List.of(
                        ParamSchema.required("slot", ParamSchema.ParamType.INT, "0..35")
                ),
                new EatHandler(true)
        ));
    }

    /** 统一轮询切主手处理器：按格子序号逐格翻找并把目标物品落位到主手第 0 格。 */
    private static final class SelectSlotHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_SWITCH = "select_switch";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            int slot = ((Number) args.get("slot")).intValue();
            HandItemSwitcher.Session session = HandItemSwitcher.beginBySlot(player, slot);
            if (session.isNotFound()) {
                return CapabilityResult.failed("无效的格子序号：" + slot + "。");
            }
            if (session.step(player, ctx.gameTime()) == HandItemSwitcher.Status.READY) {
                return CapabilityResult.success("已将槽位 " + slot + " 物品切至主手。");
            }
            task.putState(KEY_SWITCH, session);
            return CapabilityResult.accepted(task.uuid(), "正在轮询翻找槽位 " + slot + " 物品至主手...");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            HandItemSwitcher.Session session = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
            if (player == null || !player.isAlive() || session == null) {
                return true;
            }
            return session.step(player, ctx.gameTime()) != HandItemSwitcher.Status.ROLLING;
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            HandItemSwitcher.Session session = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
            if (session != null) {
                session.cancel(player);
            }
        }
    }

    /** 拟真装备处理器：副手即时切换并挥手；护甲按每 4 tick 逐件穿戴并播放原版穿甲音效。 */
    private static final class EquipHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_NEXT_TICK = "equip_next_tick";

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            String mode = String.valueOf(args.getOrDefault("mode", "armor"));
            Inventory inv = player.getInventory();
            if ("offhand".equalsIgnoreCase(mode)) {
                int slot = args.get("slot") instanceof Number n ? n.intValue() : inv.getSelectedSlot();
                ItemStack chosen = inv.getItem(slot);
                if (chosen.isEmpty()) {
                    return CapabilityResult.failed("槽位 " + slot + " 为空，无法装备到副手。");
                }
                ItemStack prevOff = player.getOffhandItem().copy();
                player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, chosen.copy());
                inv.setItem(slot, prevOff);
                player.swing(InteractionHand.OFF_HAND, true);
                return CapabilityResult.success("已将槽位 " + slot + " 物品装备到副手。");
            }

            if (!equipOneArmorPiece(player)) {
                return CapabilityResult.failed("背包中没有可穿戴的空余槽位护甲。");
            }
            if (!hasMoreArmorToEquip(player)) {
                return CapabilityResult.success("已穿戴护甲。");
            }
            task.putState(KEY_NEXT_TICK, ctx.gameTime() + 4L);
            return CapabilityResult.accepted(task.uuid(), "正在逐件穿戴护甲...");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            Long nextTick = task.getState(KEY_NEXT_TICK, Long.class);
            if (nextTick != null && ctx.gameTime() < nextTick) {
                return false;
            }
            boolean equipped = equipOneArmorPiece(player);
            if (!equipped || !hasMoreArmorToEquip(player)) {
                return true;
            }
            task.putState(KEY_NEXT_TICK, ctx.gameTime() + 4L);
            return false;
        }

        private static boolean equipOneArmorPiece(AngelFakePlayer player) {
            Inventory inv = player.getInventory();
            for (int i = 0; i < 36; i++) {
                ItemStack stack = inv.getItem(i);
                if (stack.isEmpty()) {
                    continue;
                }
                var eq = stack.get(DataComponents.EQUIPPABLE);
                if (eq != null && eq.slot().isArmor() && player.getItemBySlot(eq.slot()).isEmpty()) {
                    player.setItemSlot(eq.slot(), stack.copy());
                    inv.setItem(i, ItemStack.EMPTY);
                    player.swing(InteractionHand.MAIN_HAND, true);
                    player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
                            eq.equipSound().value(), net.minecraft.sounds.SoundSource.PLAYERS, 1.0F, 1.0F);
                    return true;
                }
            }
            return false;
        }

        private static boolean hasMoreArmorToEquip(AngelFakePlayer player) {
            Inventory inv = player.getInventory();
            for (int i = 0; i < 36; i++) {
                ItemStack stack = inv.getItem(i);
                if (stack.isEmpty()) {
                    continue;
                }
                var eq = stack.get(DataComponents.EQUIPPABLE);
                if (eq != null && eq.slot().isArmor() && player.getItemBySlot(eq.slot()).isEmpty()) {
                    return true;
                }
            }
            return false;
        }
    }

    private static CapabilityResult handleDropItem(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        if (player.getMainHandItem().isEmpty()) {
            return CapabilityResult.failed("主手为空，无法丢弃。");
        }
        boolean dropAll = Boolean.TRUE.equals(args.get("all"));
        player.drop(dropAll);
        return CapabilityResult.success(dropAll ? "已丢弃整组主手物品。" : "已丢弃 1 个主手物品。");
    }

    /**
     * 拟真进食处理器：
     * 1. 通过 {@link HandItemSwitcher} 按序号逐格轮询将目标食物切入主手 0 格（若副手已有安全食物则直接用副手）；
     * 2. 调用原版 {@code gameMode.useItem} 开始进食；
     * 3. 持续占用 HAND 通道直至 {@code player.isUsingItem()} 自然完成（完整约 32 tick 咀嚼粒子与音效），避免中途被打断。
     */
    private static final class EatHandler implements com.angelavatar.mods.capability.CapabilityHandler {
        private static final String KEY_SWITCH = "eat_switch";
        private static final String KEY_HAND = "eat_hand";
        private static final String KEY_EATING = "eat_started";
        private static final String KEY_DEADLINE = "eat_deadline";
        private static final long MAX_EAT_TICKS = 50L;

        private final boolean forceSlot;

        EatHandler(boolean forceSlot) {
            this.forceSlot = forceSlot;
        }

        @Override
        public CapabilityResult start(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null) {
                return CapabilityResult.failed("假人未上线。");
            }
            if (forceSlot) {
                int slot = ((Number) args.get("slot")).intValue();
                ItemStack stack = player.getInventory().getItem(slot);
                if (!isFood(stack)) {
                    return CapabilityResult.failed("槽位 " + slot + " 不是可食用食物。");
                }
                var food = stack.get(DataComponents.FOOD);
                boolean alwaysEat = food != null && food.canAlwaysEat();
                if (!player.canEat(alwaysEat)) {
                    return CapabilityResult.failed("当前饱食度已满且该食物不可强食。");
                }
                HandItemSwitcher.Session session = HandItemSwitcher.beginBySlot(player, slot);
                task.putState(KEY_SWITCH, session);
                task.putState(KEY_HAND, InteractionHand.MAIN_HAND);
                task.putState(KEY_EATING, false);
                task.putState(KEY_DEADLINE, ctx.gameTime() + MAX_EAT_TICKS + 20L);
                return CapabilityResult.accepted(task.uuid(), "正在轮询切出槽位 " + slot + " 食物并进食...");
            }

            if (!player.canEat(false)) {
                return CapabilityResult.failed("当前饱食度已满，无需进食。");
            }
            if (isSafeFood(player.getOffhandItem())) {
                task.putState(KEY_SWITCH, HandItemSwitcher.Session.ready());
                task.putState(KEY_HAND, InteractionHand.OFF_HAND);
                task.putState(KEY_EATING, false);
                task.putState(KEY_DEADLINE, ctx.gameTime() + MAX_EAT_TICKS);
                return CapabilityResult.accepted(task.uuid(), "正在食用副手安全食物...");
            }
            HandItemSwitcher.Session session = HandItemSwitcher.begin(player, InventoryCapabilities::isSafeFood);
            if (session.isNotFound()) {
                return CapabilityResult.failed("主副手及背包中未找到安全食物（已跳过有害食物）。");
            }
            task.putState(KEY_SWITCH, session);
            task.putState(KEY_HAND, InteractionHand.MAIN_HAND);
            task.putState(KEY_EATING, false);
            task.putState(KEY_DEADLINE, ctx.gameTime() + MAX_EAT_TICKS + 20L);
            return CapabilityResult.accepted(task.uuid(), "正在轮询切出安全食物并进食...");
        }

        @Override
        public boolean tick(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            if (player == null || !player.isAlive()) {
                return true;
            }
            Long deadline = task.getState(KEY_DEADLINE, Long.class);
            if (deadline != null && ctx.gameTime() >= deadline) {
                player.stopUsingItem();
                return true;
            }
            boolean eating = Boolean.TRUE.equals(task.getState(KEY_EATING, Boolean.class));
            InteractionHand hand = task.getState(KEY_HAND, InteractionHand.class);
            if (hand == null) {
                hand = InteractionHand.MAIN_HAND;
            }
            if (!eating) {
                HandItemSwitcher.Session session = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
                if (session != null) {
                    HandItemSwitcher.Status st = session.step(player, ctx.gameTime());
                    if (st == HandItemSwitcher.Status.ROLLING) {
                        return false;
                    }
                    if (st == HandItemSwitcher.Status.NOT_FOUND) {
                        return true;
                    }
                }
                ItemStack stack = player.getItemInHand(hand);
                if (!isFood(stack)) {
                    return true;
                }
                player.gameMode.useItem(player, player.level(), stack, hand);
                task.putState(KEY_EATING, true);
                task.putState(KEY_DEADLINE, ctx.gameTime() + MAX_EAT_TICKS);
                return !player.isUsingItem();
            }
            // 等待原版进食计数（约 32 tick）自然结束
            return !player.isUsingItem();
        }

        @Override
        public void onCancel(AvatarRuntimeContext ctx, Task task) {
            AngelFakePlayer player = ctx.fakePlayer();
            HandItemSwitcher.Session session = task.getState(KEY_SWITCH, HandItemSwitcher.Session.class);
            if (session != null) {
                session.cancel(player);
            }
            if (player != null && player.isUsingItem()) {
                player.stopUsingItem();
            }
        }
    }

    private static boolean isFood(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.has(DataComponents.FOOD);
    }

    private static boolean isSafeFood(ItemStack stack) {
        if (!isFood(stack)) {
            return false;
        }
        String itemId = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return !HARMFUL_FOOD_IDS.contains(itemId);
    }
}
