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
                "切换假人快捷栏选中的槽位（0-8）",
                CapabilityChannel.HAND,
                true,
                true,
                5,
                List.of(
                        ParamSchema.required("slot", ParamSchema.ParamType.INT, "0..8")
                ),
                InventoryCapabilities::handleSelectSlot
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
                "安全进食：自动从主副手或快捷栏寻找安全食物进食（跳过腐肉/毒马铃薯/河豚等有害食物）",
                CapabilityChannel.HAND,
                true,
                true,
                20,
                List.of(),
                InventoryCapabilities::handleEat
        ));

        registry.register(new Capability(
                ID_EAT_SLOT,
                "eat_slot",
                "强制食用指定快捷栏槽位（0-8）的食物（不做有害食物过滤，支持金苹果/腐肉等）",
                CapabilityChannel.HAND,
                true,
                true,
                20,
                List.of(
                        ParamSchema.required("slot", ParamSchema.ParamType.INT, "0..8")
                ),
                InventoryCapabilities::handleEatSlot
        ));
    }

    private static CapabilityResult handleSelectSlot(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        int slot = ((Number) args.get("slot")).intValue();
        player.getInventory().setSelectedSlot(slot);
        return CapabilityResult.success("已切换快捷栏至槽位 " + slot + "。");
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

    private static CapabilityResult handleEat(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        if (!player.canEat(false)) {
            return CapabilityResult.failed("当前饱食度已满，无需进食。");
        }
        if (isSafeFood(player.getMainHandItem())) {
            player.gameMode.useItem(player, player.level(), player.getMainHandItem(), InteractionHand.MAIN_HAND);
            return CapabilityResult.success("正在食用主手安全食物。");
        }
        if (isSafeFood(player.getOffhandItem())) {
            player.gameMode.useItem(player, player.level(), player.getOffhandItem(), InteractionHand.OFF_HAND);
            return CapabilityResult.success("正在食用副手安全食物。");
        }
        Inventory inv = player.getInventory();
        for (int i = 0; i < 9; i++) {
            ItemStack stack = inv.getItem(i);
            if (isSafeFood(stack)) {
                inv.setSelectedSlot(i);
                player.gameMode.useItem(player, player.level(), stack, InteractionHand.MAIN_HAND);
                return CapabilityResult.success("已切换至槽位 " + i + " 并开始进食安全食物。");
            }
        }
        return CapabilityResult.failed("主副手及快捷栏中未找到安全食物（已跳过有害食物）。");
    }

    private static CapabilityResult handleEatSlot(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
        AngelFakePlayer player = ctx.fakePlayer();
        if (player == null) {
            return CapabilityResult.failed("假人未上线。");
        }
        int slot = ((Number) args.get("slot")).intValue();
        Inventory inv = player.getInventory();
        ItemStack stack = inv.getItem(slot);
        if (!isFood(stack)) {
            return CapabilityResult.failed("槽位 " + slot + " 不是可食用食物。");
        }
        var food = stack.get(DataComponents.FOOD);
        boolean alwaysEat = food != null && food.canAlwaysEat();
        if (!player.canEat(alwaysEat)) {
            return CapabilityResult.failed("当前饱食度已满且该食物不可强食。");
        }
        inv.setSelectedSlot(slot);
        player.gameMode.useItem(player, player.level(), stack, InteractionHand.MAIN_HAND);
        return CapabilityResult.success("已强制食用槽位 " + slot + " 的食物。");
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
