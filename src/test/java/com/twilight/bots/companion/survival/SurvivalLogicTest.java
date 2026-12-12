package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurvivalLogicTest {

    @Test
    void parsesMineArgumentsInBothWordOrdersAndClampsCount() {
        CompanionManager.MineRequest blockFirst = CompanionManager.parseMineArg("oak_log 8");
        assertEquals("oak_log", blockFirst.blockQuery());
        assertEquals(8, blockFirst.count());

        CompanionManager.MineRequest countFirst = CompanionManager.parseMineArg("12 coal_ore");
        assertEquals("coal_ore", countFirst.blockQuery());
        assertEquals(12, countFirst.count());

        CompanionManager.MineRequest defaultCount = CompanionManager.parseMineArg("stone");
        assertEquals("stone", defaultCount.blockQuery());
        assertEquals(4, defaultCount.count());

        CompanionManager.MineRequest clamped = CompanionManager.parseMineArg("oak_log 999");
        assertEquals(64, clamped.count());

        CompanionManager.MineRequest empty = CompanionManager.parseMineArg("");
        assertEquals("", empty.blockQuery());
    }

    @Test
    void ranksMaterialTiersInExpectedOrder() {
        assertTrue(EquipmentSelector.scoreMaterialTier("netherite_sword")
                > EquipmentSelector.scoreMaterialTier("diamond_sword"));
        assertTrue(EquipmentSelector.scoreMaterialTier("diamond_chestplate")
                > EquipmentSelector.scoreMaterialTier("iron_chestplate"));
        assertTrue(EquipmentSelector.scoreMaterialTier("iron_helmet")
                > EquipmentSelector.scoreMaterialTier("leather_helmet"));
    }

    @Test
    void decrementsGatherTaskSafelyToZero() {
        CompanionGatherGoal.GatherTask task = new CompanionGatherGoal.GatherTask("oak_log", 2);
        assertEquals(1, task.decrement().remainingCount());
        assertEquals(0, task.decrement().decrement().remainingCount());
        assertEquals(0, task.decrement().decrement().decrement().remainingCount());
    }

    @Test
    void categorizesChestSortItemsAccurately() {
        assertEquals("ores", CompanionChestGoal.categorizeItemId("raw_iron", false));
        assertEquals("ores", CompanionChestGoal.categorizeItemId("diamond", false));
        assertEquals("wood", CompanionChestGoal.categorizeItemId("oak_log", false));
        assertEquals("wood", CompanionChestGoal.categorizeItemId("spruce_planks", false));
        assertEquals("food", CompanionChestGoal.categorizeItemId("cooked_beef", true));
        assertEquals("misc", CompanionChestGoal.categorizeItemId("rotten_flesh", true));
        assertEquals("stone", CompanionChestGoal.categorizeItemId("cobblestone", false));
        assertEquals("gear", CompanionChestGoal.categorizeItemId("iron_pickaxe", false));
        assertEquals("misc", CompanionChestGoal.categorizeItemId("ender_pearl", false));
    }
}
