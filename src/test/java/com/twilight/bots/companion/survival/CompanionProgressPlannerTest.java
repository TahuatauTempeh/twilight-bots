package com.twilight.bots.companion.survival;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class CompanionProgressPlannerTest {
    @Test
    void freshBotStartsWithWoodPlanksAndWoodenPickaxe() {
        CompanionProgressPlanner.ResourceSnapshot fresh = new CompanionProgressPlanner.ResourceSnapshot(
                0, 0, 0, 0, 0, 0, 0, 0, 0,
                5, 0, 0, 0, 0, false, false, false, 0
        );
        var s1 = CompanionProgressPlanner.decideNextPlan(fresh, false, Map.of(), 1000L, 64);
        assertNotNull(s1);
        assertEquals("mine", s1.action());
        assertEquals("log 6", s1.arg());

        CompanionProgressPlanner.ResourceSnapshot hasWoodToolsReady = new CompanionProgressPlanner.ResourceSnapshot(
                0, 4, 2, 0, 0, 0, 0, 0, 0,
                5, 0, 0, 0, 0, true, false, false, 0
        );
        var s2 = CompanionProgressPlanner.decideNextPlan(hasWoodToolsReady, true, Map.of(), 1000L, 64);
        assertNotNull(s2);
        assertEquals("craft", s2.action());
        assertEquals("wooden_pickaxe", s2.arg());
    }

    @Test
    void woodenPickaxeProgressesToStoneAndIronAndDiamonds() {
        CompanionProgressPlanner.ResourceSnapshot stoneNeeded = new CompanionProgressPlanner.ResourceSnapshot(
                0, 4, 4, 2, 0, 0, 0, 0, 0,
                5, 0, 1, 1, 0, true, false, false, 0
        );
        var s3 = CompanionProgressPlanner.decideNextPlan(stoneNeeded, true, Map.of(), 1000L, 64);
        assertNotNull(s3);
        assertEquals("mine", s3.action());
        assertEquals("cobblestone 12", s3.arg());

        var s3Dig = CompanionProgressPlanner.decideNextPlan(stoneNeeded, true, Map.of("mine:cobblestone", 5000L), 1000L, 64);
        assertNotNull(s3Dig);
        assertEquals("dig", s3Dig.action());
        assertEquals("down 4", s3Dig.arg());

        CompanionProgressPlanner.ResourceSnapshot rawIronWaiting = new CompanionProgressPlanner.ResourceSnapshot(
                0, 4, 4, 12, 3, 6, 4, 0, 0,
                5, 0, 2, 2, 2, true, false, false, 0
        );
        var s4 = CompanionProgressPlanner.decideNextPlan(rawIronWaiting, true, Map.of(), 1000L, 40);
        assertNotNull(s4);
        assertEquals("smelt", s4.action());
        assertEquals("raw_iron 4", s4.arg());

        CompanionProgressPlanner.ResourceSnapshot ironPickReady = new CompanionProgressPlanner.ResourceSnapshot(
                0, 4, 4, 12, 3, 6, 0, 4, 0,
                5, 0, 2, 2, 2, true, false, false, 0
        );
        var s5 = CompanionProgressPlanner.decideNextPlan(ironPickReady, true, Map.of(), 1000L, 40);
        assertNotNull(s5);
        assertEquals("craft", s5.action());
        assertEquals("iron_pickaxe", s5.arg());
    }

    @Test
    void enforcesSmartHybridHuntChecksForYLevelSkyGroundedAndHunger() {
        CompanionProgressPlanner.ResourceSnapshot stoneToolsNoFood = new CompanionProgressPlanner.ResourceSnapshot(
                4, 8, 4, 12, 0, 0, 0, 0, 0,
                0, 0, 2, 2, 2, true, false, false, 0
        );

        // Underground with adequate hunger (16) -> skip hunting, mine coal/iron instead
        var undergroundWellFed = CompanionProgressPlanner.decideNextPlan(
                stoneToolsNoFood, true, Map.of(), 1000L, 24, false, true, 16
        );
        assertNotNull(undergroundWellFed);
        assertEquals("mine", undergroundWellFed.action());
        assertEquals("coal_ore 6", undergroundWellFed.arg());

        // Underground and starving (hunger 8) -> climb to surface (full 32 steps via surface action) to hunt
        var undergroundHungry = CompanionProgressPlanner.decideNextPlan(
                stoneToolsNoFood, true, Map.of(), 1000L, 24, false, true, 8
        );
        assertNotNull(undergroundHungry);
        assertEquals("surface", undergroundHungry.action());
        assertEquals("32", undergroundHungry.arg());

        // Not on ground -> wait before initiating hunt, fall through to mining/digging
        var airborne = CompanionProgressPlanner.decideNextPlan(
                stoneToolsNoFood, true, Map.of(), 1000L, 66, true, false, 8
        );
        assertNotNull(airborne);
        assertNotEquals("hunt", airborne.action());

        // On surface & grounded -> hunt for food
        var onSurface = CompanionProgressPlanner.decideNextPlan(
                stoneToolsNoFood, true, Map.of(), 1000L, 66, true, true, 16
        );
        assertNotNull(onSurface);
        assertEquals("hunt", onSurface.action());

        // Failed hunt records proper "hunt" backoff so planner does not spam hunt every tick
        Map<String, Long> backoffs = new java.util.HashMap<>();
        CompanionProgressPlanner.recordFailureBackoff(backoffs, "hunt FAILED: no animals nearby", 1000L);
        var afterHuntFail = CompanionProgressPlanner.decideNextPlan(
                stoneToolsNoFood, true, backoffs, 2000L, 66, true, true, 16
        );
        assertNotNull(afterHuntFail);
        assertNotEquals("hunt", afterHuntFail.action());
    }

    @Test
    void craftsOnlyMissingIronArmorSlots() {
        CompanionProgressPlanner.ResourceSnapshot hasChestplateOnly = new CompanionProgressPlanner.ResourceSnapshot(
                4, 8, 4, 12, 4, 8, 0, 8, 0,
                6, 0, 3, 3, 2, true, true, true,
                1, false, true, false, false
        );
        var nextArmor = CompanionProgressPlanner.decideNextPlan(
                hasChestplateOnly, true, Map.of(), 1000L, 64, true, true, 20
        );
        assertNotNull(nextArmor);
        assertEquals("craft", nextArmor.action());
        assertEquals("iron_leggings", nextArmor.arg());
    }
}
