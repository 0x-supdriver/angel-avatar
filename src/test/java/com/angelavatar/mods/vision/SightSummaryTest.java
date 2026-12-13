package com.angelavatar.mods.vision;

import org.junit.jupiter.api.Test;
import static com.angelavatar.mods.vision.SightSummary.Rank.*;
import static org.junit.jupiter.api.Assertions.*;

class SightSummaryTest {
    @Test void verticalViewKeepsYawAndDistanceBoundaries() {
        for (double y : new double[]{-1, 1}) {
            var s = new SightSummary(1e-8, 0, 0);
            assertEquals(y > 0 ? "正前方上方近处" : "正前方下方近处", s.direction(0, y*6, 0, 6));
            assertEquals("右前方手边", s.direction(-2.5, 0, 0, 2.5));
            assertEquals("左前方远处", s.direction(7, 0, 0, 7));
        }
        assertEquals("右前方近处", new SightSummary(0,-1,180).direction(1,0,-Math.sqrt(15),4));
    }

    @Test void backgroundCountsMissesAndRespectsTags() {
        var s = new SightSummary(0,1,0);
        for (int i=0; i<11; i++) s.fan("minecraft:stone", OTHER, 0,0,1, false);
        assertFalse(s.render(15,4).contains("Stone"));
        s.fan("minecraft:stone", OTHER, 0,0,1, false);
        assertEquals("周围大多是 Stone。", s.render(15,4));
        s.fan("minecraft:dirt", FACILITY, 0,0,2, false);
        assertTrue(s.render(15,4).contains("Dirt"));
    }

    @Test void namingAndClustering() {
        assertEquals("Blast Furnace", SightSummary.name("minecraft:blast_furnace"));
        assertEquals("create:mechanical_press", SightSummary.name("create:mechanical_press"));
        var s = new SightSummary(0,1,0);
        for (int x : new int[]{-2,-2,2}) s.fan("minecraft:chest", FACILITY, x,0,3, false);
        assertEquals("右前方近处有 Chest；左前方近处有 Chest。", s.render(15,4));
    }

    @Test void focusedBlockIsNotListedAgain() {
        var s = new SightSummary(0,1,0);
        s.focus("minecraft:chest", false);
        s.fan("minecraft:chest", FACILITY,0,0,2, true);
        assertEquals("正盯着 Chest。", s.render(15,4));
    }

    @Test void priorityAndHardBudget() {
        var s = new SightSummary(0,1,0);
        s.fan("minecraft:oak_log", RESOURCE,0,0,1, false);
        s.fan("minecraft:chest", FACILITY,0,0,2, false);
        s.fan("mod:" + "x".repeat(100), FACILITY,0,0,1, false);
        for (int i=0; i<14; i++) s.fan("create:mechanical_press_"+i, FACILITY,0,0,3, false);
        s.focus("minecraft:blast_furnace", false);
        s.foot("前方","悬崖");
        s.fan("minecraft:lava", DANGER,0,0,7, false);
        assertEquals("前方是悬崖；正前方远处有 Lava；正盯着 Blast Furnace；正前方手边有 Chest。", s.render(18,4));
        assertTrue(s.render(18,100).length() <= 100);
    }
}
