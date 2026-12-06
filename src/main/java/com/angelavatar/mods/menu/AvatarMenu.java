package com.angelavatar.mods.menu;

import net.minecraft.core.component.DataComponents;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import com.angelavatar.mods.entity.AvatarInventoryContainer;

/**
 * 假人专属背包与装备容器菜单（41 假人槽 + 36 观察者槽）：
 * <ul>
 *   <li>0..3：头盔 / 胸甲 / 护腿 / 靴子（带原版 Equippable 护甲槽位校验）</li>
 *   <li>4：副手</li>
 *   <li>5..31：假人主背包 3x9（对应 AvatarInventoryContainer 9..35）</li>
 *   <li>32..40：假人快捷栏 1x9（对应 AvatarInventoryContainer 36..44，首格为主手 0 号格）</li>
 * </ul>
 */
public final class AvatarMenu extends AbstractContainerMenu {

    public static final int AVATAR_SLOT_COUNT = 41;
    public static final int IMAGE_WIDTH = 176;
    public static final int IMAGE_HEIGHT = 222;

    private static final EquipmentSlot[] ARMOR_SLOTS = {
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET
    };
    private static final net.minecraft.resources.Identifier[] ARMOR_EMPTY_ICONS = {
            net.minecraft.world.inventory.InventoryMenu.EMPTY_ARMOR_SLOT_HELMET,
            net.minecraft.world.inventory.InventoryMenu.EMPTY_ARMOR_SLOT_CHESTPLATE,
            net.minecraft.world.inventory.InventoryMenu.EMPTY_ARMOR_SLOT_LEGGINGS,
            net.minecraft.world.inventory.InventoryMenu.EMPTY_ARMOR_SLOT_BOOTS
    };

    private final Container avatarContainer;
    private final String avatarPlayerId;
    private final String avatarDisplayName;
    private final boolean canEdit;
    private final boolean isOp2;
    private final ContainerData statsData;

    /** 客户端反序列化构造函数（由 {@code IMenuTypeExtension} 调用）。 */
    public AvatarMenu(int syncId, Inventory viewerInv, FriendlyByteBuf extraData) {
        this(
                syncId,
                viewerInv,
                new SimpleContainer(AvatarInventoryContainer.SIZE),
                extraData.readUtf(64),
                extraData.readUtf(64),
                extraData.readBoolean(),
                extraData.readBoolean(),
                new SimpleContainerData(4)
        );
    }

    /** 服务端构造函数。 */
    public AvatarMenu(int syncId, Inventory viewerInv, Container avatarContainer,
                      String avatarPlayerId, String avatarDisplayName, boolean canEdit, boolean isOp2,
                      ContainerData statsData) {
        super(AvatarMenus.AVATAR_INVENTORY.get(), syncId);
        this.avatarContainer = avatarContainer;
        this.avatarPlayerId = avatarPlayerId;
        this.avatarDisplayName = avatarDisplayName;
        this.canEdit = canEdit;
        this.isOp2 = isOp2;
        this.statsData = statsData;
        addDataSlots(statsData);

        // 1. 顶部 4 个护甲槽（容器槽 0..3，x=8,26,44,62, y=18，复用原版护甲槽底图图标）
        for (int i = 0; i < 4; i++) {
            final EquipmentSlot reqSlot = ARMOR_SLOTS[i];
            final net.minecraft.resources.Identifier emptyIcon = ARMOR_EMPTY_ICONS[i];
            addSlot(new Slot(avatarContainer, i, 8 + i * 18, 18) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    if (!canEdit) return false;
                    var eq = stack.get(DataComponents.EQUIPPABLE);
                    return eq != null && eq.slot() == reqSlot;
                }

                @Override
                public boolean mayPickup(Player player) {
                    return canEdit;
                }

                @Override
                public int getMaxStackSize() {
                    return 1;
                }

                @Override
                public net.minecraft.resources.Identifier getNoItemIcon() {
                    return emptyIcon;
                }
            });
        }

        // 2. 顶部副手槽（容器槽 4，x=90, y=18，复用原版副手盾牌底图图标）
        addSlot(new Slot(avatarContainer, 4, 90, 18) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return canEdit;
            }

            @Override
            public boolean mayPickup(Player player) {
                return canEdit;
            }

            @Override
            public net.minecraft.resources.Identifier getNoItemIcon() {
                return net.minecraft.world.inventory.InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD;
            }
        });

        // 3. 假人主背包 3x9（容器槽 9..35，y=46..82）
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                int containerIdx = 9 + row * 9 + col;
                addSlot(new Slot(avatarContainer, containerIdx, 8 + col * 18, 46 + row * 18) {
                    @Override
                    public boolean mayPlace(ItemStack stack) {
                        return canEdit;
                    }

                    @Override
                    public boolean mayPickup(Player player) {
                        return canEdit;
                    }
                });
            }
        }

        // 4. 假人快捷栏 1x9（容器槽 36..44，与主背包间隔 6px，y=106）
        for (int col = 0; col < 9; col++) {
            int containerIdx = 36 + col;
            addSlot(new Slot(avatarContainer, containerIdx, 8 + col * 18, 106) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return canEdit;
                }

                @Override
                public boolean mayPickup(Player player) {
                    return canEdit;
                }
            });
        }

        // 5. 观察者玩家主背包 3x9（y=138..174）
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(viewerInv, 9 + row * 9 + col, 8 + col * 18, 138 + row * 18));
            }
        }

        // 6. 观察者玩家快捷栏 1x9（y=196）
        for (int col = 0; col < 9; col++) {
            addSlot(new Slot(viewerInv, col, 8 + col * 18, 196));
        }
    }

    public String avatarPlayerId() {
        return avatarPlayerId;
    }

    public String avatarDisplayName() {
        return avatarDisplayName;
    }

    public boolean canEdit() {
        return canEdit;
    }

    public boolean isOp2() {
        return isOp2;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        if (!canEdit) {
            return ItemStack.EMPTY;
        }
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();
        if (index < AVATAR_SLOT_COUNT) {
            // 从假人移到观察者背包
            if (!this.moveItemStackTo(stack, AVATAR_SLOT_COUNT, this.slots.size(), true)) {
                return ItemStack.EMPTY;
            }
        } else {
            // 从观察者背包移到假人（先尝试护甲槽，再进假人主背包+快捷栏）
            var eq = stack.get(DataComponents.EQUIPPABLE);
            if (eq != null && eq.slot().isArmor()) {
                int armorIdx = switch (eq.slot()) {
                    case HEAD -> 0;
                    case CHEST -> 1;
                    case LEGS -> 2;
                    case FEET -> 3;
                    default -> -1;
                };
                if (armorIdx >= 0 && !this.slots.get(armorIdx).hasItem()
                        && this.moveItemStackTo(stack, armorIdx, armorIdx + 1, false)) {
                    slot.onTake(player, stack);
                    return copy;
                }
            }
            if (!this.moveItemStackTo(stack, 5, AVATAR_SLOT_COUNT, false)) {
                return ItemStack.EMPTY;
            }
        }
        if (stack.isEmpty()) {
            slot.set(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        return copy;
    }

    public float health() {
        return statsData.get(0) / 10.0F;
    }

    public float maxHealth() {
        return Math.max(1.0F, statsData.get(1) / 10.0F);
    }

    public int foodLevel() {
        return statsData.get(2);
    }

    public int armorValue() {
        return statsData.get(3);
    }

    @Override
    public boolean stillValid(Player player) {
        return avatarContainer.stillValid(player);
    }
}
