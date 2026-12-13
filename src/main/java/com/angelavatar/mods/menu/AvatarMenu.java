package com.angelavatar.mods.menu;

import net.minecraft.core.component.DataComponents;
import java.util.List;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import net.neoforged.neoforge.common.util.FakePlayer;

import com.angelavatar.mods.bridge.BridgeManager;
import com.angelavatar.mods.entity.AngelFakePlayer;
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
    private final List<String> curioSlotTypes;
    private final net.minecraft.server.level.ServerPlayer viewerServerPlayer;
    private String lastSyncedQueueSignature = null;
    private InventoryEdits<?> edits;
    private int queueSyncTicks = 0;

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
                new SimpleContainerData(4),
                readCurioSlotTypes(extraData)
        );
    }

    private AvatarMenu(int syncId, Inventory viewerInv, Container avatarContainer,
                       String avatarPlayerId, String avatarDisplayName, boolean canEdit, boolean isOp2,
                       ContainerData statsData, List<String> curioSlotTypes) {
        this(syncId, viewerInv, avatarContainer, avatarPlayerId, avatarDisplayName, canEdit, isOp2,
                statsData, new SimpleContainer(curioSlotTypes.size()), curioSlotTypes);
    }

    private static List<String> readCurioSlotTypes(FriendlyByteBuf buf) {
        int count = Math.max(0, Math.min(64, buf.readVarInt()));
        List<String> list = new java.util.ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(buf.readUtf(64));
        }
        return List.copyOf(list);
    }

    /** 服务端构造函数。 */
    public AvatarMenu(int syncId, Inventory viewerInv, Container avatarContainer,
                      String avatarPlayerId, String avatarDisplayName, boolean canEdit, boolean isOp2,
                      ContainerData statsData, Container curiosContainer, List<String> curioSlotTypes) {
        super(AvatarMenus.AVATAR_INVENTORY.get(), syncId);
        this.avatarContainer = avatarContainer;
        this.avatarPlayerId = avatarPlayerId;
        this.avatarDisplayName = avatarDisplayName;
        this.canEdit = canEdit;
        this.isOp2 = isOp2;
        this.statsData = statsData;
        this.curioSlotTypes = curioSlotTypes == null ? List.of() : List.copyOf(curioSlotTypes);
        this.viewerServerPlayer = viewerInv.player instanceof net.minecraft.server.level.ServerPlayer sp ? sp : null;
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

        // 7. Curios 饰品栏（左侧扩展面板，动态槽位）
        int curioCount = this.curioSlotTypes.size();
        if (curioCount > 0 && curiosContainer != null) {
            int cols = curioCount > 8 ? 2 : 1;
            int panelW = cols * 18 + 12;
            int panelLeft = -panelW - 4;
            for (int i = 0; i < curioCount; i++) {
                final int slotIdx = i;
                final String slotType = this.curioSlotTypes.get(i);
                final net.minecraft.resources.Identifier emptyIcon =
                        com.angelavatar.mods.compat.CuriosInventoryHelper.getSlotIcon(slotType);
                int col = i % cols;
                int row = i / cols;
                addSlot(new Slot(curiosContainer, i, panelLeft + 6 + col * 18, 22 + row * 18) {
                    @Override
                    public boolean mayPlace(ItemStack stack) {
                        return canEdit && com.angelavatar.mods.compat.CuriosInventoryHelper
                                .isContainerSlotValid(curiosContainer, slotIdx, slotType, stack);
                    }

                    @Override
                    public boolean mayPickup(Player player) {
                        return canEdit;
                    }

                    @Override
                    public net.minecraft.resources.Identifier getNoItemIcon() {
                        return emptyIcon;
                    }
                });
            }
        }
    }

    public int curioSlotCount() {
        return curioSlotTypes.size();
    }

    public List<String> curioSlotTypes() {
        return curioSlotTypes;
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
    public void clicked(int index, int button, ContainerInput input, Player player) {
        if (!canEdit || viewerServerPlayer == null || player != viewerServerPlayer
                || player instanceof FakePlayer || player instanceof AngelFakePlayer) {
            super.clicked(index, button, input, player);
            return;
        }
        if (edits == null) {
            // 只追踪假人侧槽位（含装备和 Curios），排除观察者自己的背包。
            var avatarSlots = slots.stream().filter(slot -> slot.container != player.getInventory()).toList();
            edits = InventoryEdits.forSlots(avatarSlots.size(), i -> avatarSlots.get(i).getItem());
        }
        edits.beginClick();
        super.clicked(index, button, input, player);
        edits.endClick();
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        if (edits == null || player != viewerServerPlayer) return;
        var signal = edits.finish(viewerServerPlayer.getGameProfile().name(), viewerServerPlayer.getStringUUID());
        edits = null;
        if (signal != null) BridgeManager.sendGameEvent(avatarPlayerId, signal);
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
    public void broadcastChanges() {
        super.broadcastChanges();
        if (this.viewerServerPlayer == null) {
            return;
        }
        // 首次打开立刻推送，之后每 4 tick 检查一次队列变化并仅在变更时下发
        if (this.lastSyncedQueueSignature != null && (++this.queueSyncTicks % 4) != 0) {
            return;
        }
        var fakeOpt = com.angelavatar.mods.entity.AvatarManager.findByPlayerId(this.avatarPlayerId);
        java.util.List<String> running = new java.util.ArrayList<>();
        java.util.List<String> queued = new java.util.ArrayList<>();
        if (fakeOpt.isPresent()) {
            var capSet = fakeOpt.get().getCapabilitySet();
            var registry = capSet.registry();
            var rt = capSet.runtime();
            for (var task : rt.currentTasks()) {
                running.add(formatTaskSummary(task, registry));
            }
            for (var task : rt.taskQueue()) {
                queued.add(formatTaskSummary(task, registry));
            }
        }
        String sig = running.toString() + "|" + queued.toString();
        if (!sig.equals(this.lastSyncedQueueSignature)) {
            this.lastSyncedQueueSignature = sig;
            com.angelavatar.mods.network.AngelNetwork.sendTaskQueueSnapshot(
                    this.viewerServerPlayer, this.containerId, this.avatarPlayerId, running, queued);
        }
    }

    private static String formatTaskSummary(
            com.angelavatar.mods.capability.Task task,
            com.angelavatar.mods.capability.CapabilityRegistry registry
    ) {
        var capOpt = registry.findById(task.capabilityId());
        String name = capOpt.map(com.angelavatar.mods.capability.Capability::name)
                .orElse(com.angelavatar.mods.capability.CapabilityId.formatHex(task.capabilityId()));
        String channelLabel = capOpt.map(c -> switch (c.channel()) {
            case LOCOMOTION -> "移动";
            case HAND -> "手部";
            case HEAD -> "视角";
            case SPEECH -> "语音";
            case ANIMATION -> "动作";
            case IDLE -> "待机";
            default -> c.channel().name().toLowerCase(java.util.Locale.ROOT);
        }).orElse("");
        StringBuilder sb = new StringBuilder();
        sb.append(name);
        if (!channelLabel.isEmpty()) {
            sb.append(" [").append(channelLabel).append(']');
        }
        var args = task.args();
        if (args != null && !args.isEmpty()) {
            sb.append(' ');
            int shown = 0;
            for (var e : args.entrySet()) {
                if (e.getValue() == null) {
                    continue;
                }
                String v = String.valueOf(e.getValue()).trim();
                if (v.isEmpty()) {
                    continue;
                }
                if (shown > 0) {
                    sb.append(", ");
                }
                sb.append(e.getKey()).append('=').append(v.length() > 16 ? v.substring(0, 15) + "…" : v);
                if (++shown >= 3) {
                    break;
                }
            }
        }
        return sb.toString();
    }

    @Override
    public boolean stillValid(Player player) {
        return avatarContainer.stillValid(player);
    }
}
