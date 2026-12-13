package com.angelavatar.mods.menu;

import com.angelavatar.mods.bridge.SendResult;
import com.angelavatar.mods.bridge.event.EventPipeline;
import com.angelavatar.mods.config.EventConfig;
import java.util.List;
import java.util.Map;
import com.angelavatar.mods.menu.InventoryEdits.Stack;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InventoryEditsTest {
    private final List<Stack<String>> slots = new ArrayList<>(List.of(new Stack<>("apple", 8)));
    private InventoryEdits<String> open() {
        return new InventoryEdits<>(slots.size(), slots::get, id -> Map.of("item", id));
    }

    @Test void ignoresUnrelatedChangesAndOtherViewers() {
        var alice = open();
        var bob = open();
        assertNull(alice.finish("Alice", "a"));
        alice.beginClick();
        alice.endClick();
        bob.beginClick();
        slots.set(0, new Stack<>("apple", 6));
        bob.endClick();
        slots.set(0, new Stack<>("apple", 11));
        alice.beginClick();
        alice.endClick();
        assertNull(alice.finish("Alice", "a"));
        assertNotNull(bob.finish("Bob", "b"));
    }

    @Test void cancelsMovesAndReturnedItems() {
        slots.add(null);
        var edits = open();
        edits.beginClick();
        slots.set(0, new Stack<>("apple", 5));
        slots.set(1, new Stack<>("apple", 3));
        edits.endClick();
        edits.beginClick();
        slots.set(0, new Stack<>("apple", 4));
        edits.endClick();
        edits.beginClick();
        slots.set(1, new Stack<>("apple", 4));
        edits.endClick();
        assertNull(edits.finish("Alice", "a"));
    }

    @Test void aggregatesOnlyPlayerTransfersAndUsesEventPolicy() {
        slots.add(null);
        var edits = open();
        edits.beginClick();
        slots.set(0, new Stack<>("apple", 5));
        edits.endClick();
        slots.set(0, new Stack<>("apple", 9));
        edits.beginClick();
        slots.set(0, new Stack<>("apple", 10));
        slots.set(1, new Stack<>("diamond", 3));
        edits.endClick();
        var event = edits.finish("Alice", "a");
        var pipeline = new EventPipeline();
        var off = EventConfig.parse(Map.of("events", Map.of("inventory_changed", Map.of("enabled", false))));
        assertEquals(SendResult.FILTERED, pipeline.submit(event, 1, off, (n,d) -> fail()));
        assertEquals(SendResult.ACCEPTED, pipeline.submit(event, 2, EventConfig.DEFAULTS, (name,data) -> {
            assertEquals("inventory_changed", name);
            assertEquals("Alice", data.get("player"));
            assertEquals("a", data.get("player_id"));
            assertEquals(List.of(Map.of("item", "apple", "count", 2)), data.get("removed"));
            assertEquals(List.of(Map.of("item", "diamond", "count", 3)), data.get("added"));
            assertEquals(false, data.get("truncated"));
            return SendResult.ACCEPTED;
        }));
    }

    @Test void limitsDetailsWithoutHidingTheOtherDirection() {
        for (int i = 0; i < 13; i++) slots.add(null);
        var edits = open();
        edits.beginClick();
        slots.set(0, null);
        for (int i = 1; i < slots.size(); i++) slots.set(i, new Stack<>("item" + i, 1));
        edits.endClick();
        var event = edits.finish("Alice", "a");
        assertEquals(SendResult.ACCEPTED, new EventPipeline().submit(event, 1, EventConfig.DEFAULTS, (name, data) -> {
            assertEquals(12, ((List<?>) data.get("added")).size());
            assertEquals(List.of(Map.of("item", "apple", "count", 8)), data.get("removed"));
            assertEquals(true, data.get("truncated"));
            return SendResult.ACCEPTED;
        }));
    }
}
