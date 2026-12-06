package com.angelavatar.mods.entity;

import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * 供真实玩家右键打开的假人背包与装备实时同步容器（45 格 / 5 行，原生 {@code GENERIC_9x5} 兼容，无需客户端自定义 Screen）：
 * <ul>
 *   <li>第 1 行（0..4）：头盔 / 胸甲 / 护腿 / 靴子 / 副手（5..8 为留白不可放入）；</li>
 *   <li>第 2~4 行（9..35）：假人主背包（inv 9..35）；</li>
 *   <li>第 5 行（36..44）：假人快捷栏（inv 0..8，第 1 格即假人主手）。</li>
 * </ul>
 */
public final class AvatarInventoryContainer implements Container {

    public static final int ROWS = 5;
    public static final int SIZE = ROWS * 9;

    private static final EquipmentSlot[] EQUIP_SLOTS = {
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET,
            EquipmentSlot.OFFHAND
    };

    private final AngelFakePlayer avatar;

    public AvatarInventoryContainer(AngelFakePlayer avatar) {
        this.avatar = avatar;
    }

    @Override
    public int getContainerSize() {
        return SIZE;
    }

    @Override
    public boolean isEmpty() {
        for (int i = 0; i < SIZE; i++) {
            if (!getItem(i).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public ItemStack getItem(int slot) {
        if (slot >= 0 && slot < EQUIP_SLOTS.length) {
            return avatar.getItemBySlot(EQUIP_SLOTS[slot]);
        }
        if (slot >= 5 && slot <= 8) {
            return ItemStack.EMPTY;
        }
        if (slot >= 9 && slot < 36) {
            return avatar.getInventory().getItem(slot);
        }
        if (slot >= 36 && slot < 45) {
            return avatar.getInventory().getItem(slot - 36);
        }
        return ItemStack.EMPTY;
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        if (slot >= 0 && slot < EQUIP_SLOTS.length) {
            ItemStack cur = avatar.getItemBySlot(EQUIP_SLOTS[slot]);
            if (cur.isEmpty() || amount <= 0) {
                return ItemStack.EMPTY;
            }
            ItemStack split = cur.split(amount);
            if (cur.isEmpty()) {
                avatar.setItemSlot(EQUIP_SLOTS[slot], ItemStack.EMPTY);
            }
            setChanged();
            return split;
        }
        if (slot >= 9 && slot < 36) {
            ItemStack out = avatar.getInventory().removeItem(slot, amount);
            setChanged();
            return out;
        }
        if (slot >= 36 && slot < 45) {
            ItemStack out = avatar.getInventory().removeItem(slot - 36, amount);
            setChanged();
            return out;
        }
        return ItemStack.EMPTY;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        ItemStack prev = getItem(slot);
        if (prev.isEmpty()) {
            return ItemStack.EMPTY;
        }
        setItem(slot, ItemStack.EMPTY);
        return prev;
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        if (slot >= 0 && slot < EQUIP_SLOTS.length) {
            avatar.setItemSlot(EQUIP_SLOTS[slot], stack);
            setChanged();
            return;
        }
        if (slot >= 9 && slot < 36) {
            avatar.getInventory().setItem(slot, stack);
            setChanged();
            return;
        }
        if (slot >= 36 && slot < 45) {
            avatar.getInventory().setItem(slot - 36, stack);
            setChanged();
        }
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        return !(slot >= 5 && slot <= 8);
    }

    @Override
    public void setChanged() {
        avatar.getInventory().setChanged();
    }

    @Override
    public boolean stillValid(Player player) {
        return avatar.isAlive() && !avatar.isRemoved() && player.distanceToSqr(avatar) <= 64.0D;
    }

    @Override
    public void clearContent() {
        for (EquipmentSlot eq : EQUIP_SLOTS) {
            avatar.setItemSlot(eq, ItemStack.EMPTY);
        }
        avatar.getInventory().clearContent();
    }
}
