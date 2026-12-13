package com.angelavatar.mods.menu;

import com.angelavatar.mods.bridge.event.EventRegistry;
import com.angelavatar.mods.bridge.event.EventSignal;
import com.angelavatar.mods.bridge.telemetry.TelemetryCollectors;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;
import java.util.function.IntFunction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;

/** 一个可写菜单独享。只比较同一次服务端点击前后，忽略两次点击间其他来源的变动。 */
final class InventoryEdits<K> {
    private static final int MAX_PER_DIRECTION = 12;
    record Stack<K>(K item, int count) {}
    private final IntFunction<Stack<K>> read;
    private final Function<K, Map<String, Object>> describe;
    private final List<Stack<K>> before;
    private final Map<K, Integer> net = new LinkedHashMap<>();

    static InventoryEdits<ItemStackTemplate> forSlots(int size, IntFunction<ItemStack> slots) {
        return new InventoryEdits<>(size, i -> {
            var stack = slots.apply(i);
            if (stack.isEmpty()) return null;
            // 数量独立累计，附魔、耐久、自定义组件不同的同名物品不能互相抵消。
            var key = new ItemStackTemplate(stack.typeHolder(), 1, stack.getComponentsPatch());
            return new Stack<>(key, stack.getCount());
        }, key -> TelemetryCollectors.describeStack(new ItemStack(key.item(), 1, key.components())));
    }

    InventoryEdits(int size, IntFunction<Stack<K>> read, Function<K, Map<String, Object>> describe) {
        this.read = read;
        this.describe = describe;
        before = new ArrayList<>(Collections.nCopies(size, null));
    }

    void beginClick() {
        for (int i = 0; i < before.size(); i++) before.set(i, read.apply(i));
    }

    void endClick() {
        for (int i = 0; i < before.size(); i++) {
            var old = before.get(i);
            var current = read.apply(i);
            if (java.util.Objects.equals(old, current)) continue;
            if (old != null) add(old.item(), -old.count());
            if (current != null) add(current.item(), current.count());
        }
    }

    private void add(K item, int amount) {
        net.merge(item, amount, (a, b) -> a + b == 0 ? null : a + b);
    }

    EventSignal finish(String player, String uuid) {
        if (net.isEmpty()) return null;
        return new EventSignal(EventRegistry.INVENTORY_CHANGED, uuid, () -> payload(player, uuid));
    }

    private Map<String, Object> payload(String player, String uuid) {
        var added = new ArrayList<Map<String, Object>>();
        var removed = new ArrayList<Map<String, Object>>();
        for (var e : net.entrySet()) {
            var target = e.getValue() > 0 ? added : removed;
            if (target.size() >= MAX_PER_DIRECTION) continue;
            var item = new LinkedHashMap<>(describe.apply(e.getKey()));
            item.put("count", Math.abs(e.getValue()));
            target.add(item);
        }
        return Map.of("player", player, "player_id", uuid, "added", added, "removed", removed,
                "truncated", added.size() + removed.size() < net.size());
    }
}
