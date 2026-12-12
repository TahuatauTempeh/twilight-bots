package com.twilight.bots.companion.survival;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CompanionBuildGoalTest {

    @Test
    void generatesShelterWithDoorwayAndRoof() {
        BlockPos origin = new BlockPos(10, 64, 20);
        List<BlockPos> plan = CompanionBuildGoal.generatePlan(
                CompanionBuildGoal.BuildBlueprint.SHELTER, origin, Direction.NORTH, 8
        );
        assertFalse(plan.isEmpty());
        // Roof center exists at y+3
        assertTrue(plan.contains(origin.offset(0, 3, 0)));
        // Doorway on opposite (SOUTH -> dz=+2) at y=0 and y=1 stays open
        assertFalse(plan.contains(origin.offset(0, 0, 2)));
        assertFalse(plan.contains(origin.offset(0, 1, 2)));
        // Back wall at NORTH (dz=-2) is sealed
        assertTrue(plan.contains(origin.offset(0, 0, -2)));
    }

    @Test
    void generatesBridgeWallAndStaircases() {
        BlockPos origin = new BlockPos(0, 64, 0);
        List<BlockPos> bridge = CompanionBuildGoal.generatePlan(
                CompanionBuildGoal.BuildBlueprint.BRIDGE, origin, Direction.EAST, 6
        );
        assertEquals(6, bridge.size());
        assertTrue(bridge.contains(new BlockPos(1, 63, 0)));
        assertTrue(bridge.contains(new BlockPos(6, 63, 0)));

        List<BlockPos> wall = CompanionBuildGoal.generatePlan(
                CompanionBuildGoal.BuildBlueprint.WALL, origin, Direction.NORTH, 5
        );
        assertEquals(15, wall.size());

        List<BlockPos> stairsDown = CompanionBuildGoal.generatePlan(
                CompanionBuildGoal.BuildBlueprint.STAIRCASE_DOWN, origin, Direction.SOUTH, 4
        );
        assertEquals(4, stairsDown.size());
        assertTrue(stairsDown.contains(new BlockPos(0, 63, 1)));
        assertTrue(stairsDown.contains(new BlockPos(0, 60, 4)));

        List<BlockPos> stairsUp = CompanionBuildGoal.generatePlan(
                CompanionBuildGoal.BuildBlueprint.STAIRCASE_UP, origin, Direction.SOUTH, 4
        );
        assertEquals(4, stairsUp.size());
        assertTrue(stairsUp.contains(new BlockPos(0, 64, 1)));
        assertTrue(stairsUp.contains(new BlockPos(0, 67, 4)));
    }

    @Test
    void filtersSafeBuildingBlocksCorrectly() {
        assertTrue(CompanionBuildGoal.isSafeBuildingBlockId("oak_planks"));
        assertTrue(CompanionBuildGoal.isSafeBuildingBlockId("cobblestone"));
        assertTrue(CompanionBuildGoal.isSafeBuildingBlockId("cobbled_deepslate"));
        assertFalse(CompanionBuildGoal.isSafeBuildingBlockId("crafting_table"));
        assertFalse(CompanionBuildGoal.isSafeBuildingBlockId("diamond_ore"));
        assertFalse(CompanionBuildGoal.isSafeBuildingBlockId("tnt"));
        assertFalse(CompanionBuildGoal.isSafeBuildingBlockId("oak_sapling"));
    }
}
