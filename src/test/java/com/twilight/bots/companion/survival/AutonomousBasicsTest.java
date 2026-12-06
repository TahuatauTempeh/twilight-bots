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
    void normalizesCraftAliasesCleanly() {
        assertEquals("planks", BasicCrafter.normalizeCraftTarget("wood planks"));
        assertEquals("wooden_sword", BasicCrafter.normalizeCraftTarget("sword"));
        assertEquals("wooden_pickaxe", BasicCrafter.normalizeCraftTarget("pick"));
        assertEquals("crafting_table", BasicCrafter.normalizeCraftTarget("workbench"));
        assertEquals("stone_axe", BasicCrafter.normalizeCraftTarget("stone_axe"));
    }
}
