package com.angelavatar.mods.compat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;

import com.angelavatar.mods.AngelAvatarMod;
import com.angelavatar.mods.entity.AngelFakePlayer;

/**
 * Curios API 软兼容：通过反射读写 {@link AngelFakePlayer} 的饰品栏槽位，供假人背包界面展示与编辑。
 * 未安装 Curios 时返回空容器，零依赖零开销。
 */
public final class CuriosInventoryHelper {

    private static final String MOD_ID = "curios";
    private static final java.util.Map<String, net.minecraft.resources.Identifier> SLOT_ICON_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    public record CuriosContainerResult(Container container, List<String> slotTypes) {
        public static final CuriosContainerResult EMPTY = new CuriosContainerResult(new SimpleContainer(0), List.of());
    }

    private record CurioSlotHandle(
            String slotType,
            int index,
            Object dynamicHandler,
            Method getStackMethod,
            Method setStackMethod,
            LivingEntity owner
    ) {
        ItemStack getStack() {
            try {
                Object res = getStackMethod.invoke(dynamicHandler, index);
                return res instanceof ItemStack stack ? stack : ItemStack.EMPTY;
            } catch (Throwable ignored) {
                return ItemStack.EMPTY;
            }
        }

        void setStack(ItemStack stack) {
            try {
                setStackMethod.invoke(dynamicHandler, index, stack == null ? ItemStack.EMPTY : stack);
            } catch (Throwable ignored) {
            }
        }
    }

    private CuriosInventoryHelper() {
    }

    public static boolean isLoaded() {
        return ModList.get().isLoaded(MOD_ID);
    }

    public static CuriosContainerResult createCuriosContainer(AngelFakePlayer avatar) {
        if (avatar == null || !isLoaded()) {
            return CuriosContainerResult.EMPTY;
        }
        try {
            Class<?> curiosApiClass = Class.forName("top.theillusivec4.curios.api.CuriosApi");
            Method getCuriosInv = curiosApiClass.getMethod("getCuriosInventory", LivingEntity.class);
            Object optObj = getCuriosInv.invoke(null, avatar);
            if (!(optObj instanceof Optional<?> opt) || opt.isEmpty()) {
                return CuriosContainerResult.EMPTY;
            }
            Object handler = opt.get();
            Method getCuriosMap = handler.getClass().getMethod("getCurios");
            Object mapObj = getCuriosMap.invoke(handler);
            if (!(mapObj instanceof Map<?, ?> curiosMap) || curiosMap.isEmpty()) {
                return CuriosContainerResult.EMPTY;
            }

            List<CurioSlotHandle> handles = new ArrayList<>();
            List<String> slotTypes = new ArrayList<>();
            for (Map.Entry<?, ?> entry : curiosMap.entrySet()) {
                if (!(entry.getKey() instanceof String slotType) || entry.getValue() == null) {
                    continue;
                }
                Object stacksHandler = entry.getValue();
                Method getStacks = stacksHandler.getClass().getMethod("getStacks");
                Object dynHandler = getStacks.invoke(stacksHandler);
                if (dynHandler == null) {
                    continue;
                }
                Method getSlots = dynHandler.getClass().getMethod("getSlots");
                Method getStackInSlot = dynHandler.getClass().getMethod("getStackInSlot", int.class);
                Method setStackInSlot = dynHandler.getClass().getMethod("setStackInSlot", int.class, ItemStack.class);
                int count = ((Number) getSlots.invoke(dynHandler)).intValue();
                for (int i = 0; i < count; i++) {
                    handles.add(new CurioSlotHandle(slotType, i, dynHandler, getStackInSlot, setStackInSlot, avatar));
                    slotTypes.add(slotType);
                }
            }
            if (handles.isEmpty()) {
                return CuriosContainerResult.EMPTY;
            }
            return new CuriosContainerResult(new CuriosContainer(handles), List.copyOf(slotTypes));
        } catch (Throwable t) {
            AngelAvatarMod.LOGGER.warn("读取假人 {} Curios 饰品栏失败：{}", avatar.getPlayerId(), t.toString());
            return CuriosContainerResult.EMPTY;
        }
    }

    public static boolean isContainerSlotValid(Container container, int slot, ItemStack stack) {
        return isContainerSlotValid(container, slot, "", stack);
    }

    public static boolean isContainerSlotValid(Container container, int slot, String slotType, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return true;
        }
        if (container instanceof CuriosContainer cc && slot >= 0 && slot < cc.handles.size()) {
            CurioSlotHandle h = cc.handles.get(slot);
            return isStackValidForCurio(h.owner(), h.slotType(), h.index(), stack);
        }
        if (slotType != null && !slotType.isBlank() && isLoaded()) {
            return isStackValidForSlotType(slotType, stack);
        }
        return false;
    }

    /** 客户端兜底校验：通过 CuriosApi.getItemStackSlots(stack, true) 判断物品是否允许放入指定槽位类型。 */
    public static boolean isStackValidForSlotType(String slotType, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return true;
        }
        if (slotType == null || slotType.isBlank() || !isLoaded()) {
            return false;
        }
        try {
            Class<?> curiosApiClass = Class.forName("top.theillusivec4.curios.api.CuriosApi");
            Method getSlots = curiosApiClass.getMethod("getItemStackSlots", ItemStack.class, boolean.class);
            Object mapObj = getSlots.invoke(null, stack, true);
            if (mapObj instanceof java.util.Map<?, ?> map) {
                return map.containsKey(slotType) || map.containsKey("curio");
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 从 CuriosApi.getSlot(slotType, true) 读取真实的空槽位图标，避免部分模组槽位路径非 empty_<type>_slot 导致黑紫方块。 */
    public static net.minecraft.resources.Identifier getSlotIcon(String slotType) {
        if (slotType == null || slotType.isBlank()) {
            return net.minecraft.resources.Identifier.fromNamespaceAndPath("curios", "slot/empty_curio_slot");
        }
        return SLOT_ICON_CACHE.computeIfAbsent(slotType, type -> {
            if (isLoaded()) {
                try {
                    Class<?> curiosApiClass = Class.forName("top.theillusivec4.curios.api.CuriosApi");
                    Method getSlot = curiosApiClass.getMethod("getSlot", String.class, boolean.class);
                    Object optObj = getSlot.invoke(null, type, true);
                    if (optObj instanceof java.util.Optional<?> opt && opt.isPresent()) {
                        Object slotTypeObj = opt.get();
                        Method getIcon = slotTypeObj.getClass().getMethod("getIcon");
                        Object iconObj = getIcon.invoke(slotTypeObj);
                        if (iconObj instanceof net.minecraft.resources.Identifier id) {
                            return id;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return net.minecraft.resources.Identifier.fromNamespaceAndPath("curios", "slot/empty_" + type + "_slot");
        });
    }

    public static boolean isStackValidForCurio(LivingEntity entity, String slotType, int index, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return true;
        }
        if (entity == null || !isLoaded()) {
            return false;
        }
        try {
            Class<?> slotContextClass = Class.forName("top.theillusivec4.curios.api.SlotContext");
            Constructor<?> ctor = slotContextClass.getConstructor(
                    String.class, LivingEntity.class, int.class, boolean.class, boolean.class);
            Object ctx = ctor.newInstance(slotType, entity, index, false, true);
            Class<?> curiosApiClass = Class.forName("top.theillusivec4.curios.api.CuriosApi");
            Method isValid = curiosApiClass.getMethod("isStackValid", slotContextClass, ItemStack.class);
            Object res = isValid.invoke(null, ctx, stack);
            return res instanceof Boolean b && b;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static final class CuriosContainer implements Container {
        private final List<CurioSlotHandle> handles;

        private CuriosContainer(List<CurioSlotHandle> handles) {
            this.handles = handles;
        }

        @Override
        public int getContainerSize() {
            return handles.size();
        }

        @Override
        public boolean isEmpty() {
            for (CurioSlotHandle h : handles) {
                if (!h.getStack().isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            if (slot < 0 || slot >= handles.size()) {
                return ItemStack.EMPTY;
            }
            return handles.get(slot).getStack();
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            ItemStack cur = getItem(slot);
            if (cur.isEmpty() || amount <= 0) {
                return ItemStack.EMPTY;
            }
            ItemStack copy = cur.copy();
            ItemStack taken = copy.split(amount);
            setItem(slot, copy);
            return taken;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack cur = getItem(slot);
            if (cur.isEmpty()) {
                return ItemStack.EMPTY;
            }
            setItem(slot, ItemStack.EMPTY);
            return cur;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            if (slot < 0 || slot >= handles.size()) {
                return;
            }
            handles.get(slot).setStack(stack);
        }

        @Override
        public void setChanged() {
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }

        @Override
        public void clearContent() {
            for (CurioSlotHandle h : handles) {
                h.setStack(ItemStack.EMPTY);
            }
        }
    }
}
