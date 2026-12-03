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
                "从背包自动穿戴护甲或将指定槽位物品装备到副手",
                CapabilityChannel.HAND,
                true,
                true,
                10,
                List.of(
                        ParamSchema.optional("mode", ParamSchema.ParamType.ENUM, "armor", "armor|offhand"),
                        ParamSchema.optional("slot", ParamSchema.ParamType.INT, 0, "0..35")
                ),
                InventoryCapabilities::handleEquip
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
                "从主副手或快捷栏寻找食物并进食",
                CapabilityChannel.HAND,
                true,
                true,
                20,
                List.of(),
                InventoryCapabilities::handleEat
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

    private static CapabilityResult handleEquip(AvatarRuntimeContext ctx, Task task, Map<String, Object> args) {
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
            return CapabilityResult.success("已将槽位 " + slot + " 物品装备到副手。");
        }

        int equipped = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            var eq = stack.get(DataComponents.EQUIPPABLE);
            if (eq != null && eq.slot().isArmor() && player.getItemBySlot(eq.slot()).isEmpty()) {
                player.setItemSlot(eq.slot(), stack.copy());
                inv.setItem(i, ItemStack.EMPTY);
                equipped++;
            }
        }
        return equipped > 0
                ? CapabilityResult.success("已自动穿戴 " + equipped + " 件护甲。")
                : CapabilityResult.failed("背包中没有可穿戴的空余槽位护甲。");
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
        if (isFood(player.getMainHandItem())) {
            player.gameMode.useItem(player, player.level(), player.getMainHandItem(), InteractionHand.MAIN_HAND);
            return CapabilityResult.success("正在食用主手食物。");
        }
        if (isFood(player.getOffhandItem())) {
            player.gameMode.useItem(player, player.level(), player.getOffhandItem(), InteractionHand.OFF_HAND);
            return CapabilityResult.success("正在食用副手食物。");
        }
        Inventory inv = player.getInventory();
        for (int i = 0; i < 9; i++) {
            ItemStack stack = inv.getItem(i);
            if (isFood(stack)) {
                inv.setSelectedSlot(i);
                player.gameMode.useItem(player, player.level(), stack, InteractionHand.MAIN_HAND);
                return CapabilityResult.success("已切换至槽位 " + i + " 并开始进食。");
            }
        }
        return CapabilityResult.failed("主副手及快捷栏中未找到食物。");
    }

    private static boolean isFood(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.has(DataComponents.FOOD);
    }
}
