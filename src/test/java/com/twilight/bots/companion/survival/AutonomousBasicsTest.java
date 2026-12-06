package com.twilight.bots.companion.survival;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AutonomousBasicsTest {

    @Test
    void detectsPillarCandidatesAndStuckPositions() {
        assertTrue(MovementAssist.isPillarCandidateId("dirt"));
        assertTrue(MovementAssist.isPillarCandidateId("cobblestone"));
        assertTrue(MovementAssist.isPillarCandidateId("cherry_planks"));
        assertFalse(MovementAssist.isPillarCandidateId("diamond_ore"));
        assertFalse(MovementAssist.isPillarCandidateId("wooden_sword"));

        assertTrue(MovementAssist.isStuck(new Vec3(10.0, 64.0, 10.0), new Vec3(10.1, 64.0, 10.05)));
        assertFalse(MovementAssist.isStuck(new Vec3(10.0, 64.0, 10.0), new Vec3(11.0, 64.0, 10.0)));
    }

    @Test
    void normalizesCraftAliasesAndTableRequirements() {
        assertEquals("planks", BasicCrafter.normalizeCraftTarget("wood planks"));
        assertEquals("wooden_sword", BasicCrafter.normalizeCraftTarget("sword"));
        assertEquals("wooden_pickaxe", BasicCrafter.normalizeCraftTarget("pick"));
        assertEquals("crafting_table", BasicCrafter.normalizeCraftTarget("workbench"));
        assertEquals("stone_axe", BasicCrafter.normalizeCraftTarget("stone_axe"));

        assertFalse(BasicCrafter.requiresCraftingTable("planks"));
        assertFalse(BasicCrafter.requiresCraftingTable("stick"));
        assertFalse(BasicCrafter.requiresCraftingTable("crafting_table"));
        assertFalse(BasicCrafter.requiresCraftingTable("torch"));
        assertTrue(BasicCrafter.requiresCraftingTable("wooden_sword"));
        assertTrue(BasicCrafter.requiresCraftingTable("wooden_pickaxe"));
        assertTrue(BasicCrafter.requiresCraftingTable("wooden_shovel"));
        assertTrue(BasicCrafter.requiresCraftingTable("chest"));
        assertTrue(BasicCrafter.requiresCraftingTable("shield"));
        assertTrue(BasicCrafter.requiresCraftingTable("bed"));
        assertTrue(BasicCrafter.requiresCraftingTable("iron_chestplate"));
        assertTrue(BasicCrafter.requiresCraftingTable("furnace"));
    }

    @Test
    void rejectsFillerWordsAndUsesStrictTokenBlockMatching() {
        assertEquals("", CompanionGatherGoal.normalizeBlockQuery("it"));
        assertEquals("", CompanionGatherGoal.normalizeBlockQuery("the"));
        assertEquals("", CompanionGatherGoal.normalizeBlockQuery("down"));
        assertEquals("log", CompanionGatherGoal.normalizeBlockQuery("tree"));
        assertEquals("log", CompanionGatherGoal.normalizeBlockQuery("wood"));
        assertEquals("coal_ore", CompanionGatherGoal.normalizeBlockQuery("coal"));

        assertTrue(CompanionGatherGoal.matchesToken("oak_log", "minecraft:oak_log", "log"));
        assertTrue(CompanionGatherGoal.matchesToken("birch_log", "minecraft:birch_log", "log"));
        assertFalse(CompanionGatherGoal.matchesToken("oak_planks", "minecraft:oak_planks", "log"));
        assertFalse(CompanionGatherGoal.matchesToken("granite", "minecraft:granite", "it"));
        assertTrue(CompanionGatherGoal.matchesToken("deepslate_iron_ore", "minecraft:deepslate_iron_ore", "iron_ore"));
    }
}
