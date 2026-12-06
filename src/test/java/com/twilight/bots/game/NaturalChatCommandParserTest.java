package com.twilight.bots.game;

import com.twilight.bots.companion.survival.CompanionGatherGoal;
import com.twilight.bots.companion.survival.GatherHint;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaturalChatCommandParserTest {

    @Test
    void parsesSingleTreeRequest() {
        Optional<NaturalChatCommandParser.ParsedChatAction> parsed =
                NaturalChatCommandParser.parse("tahucchi mine a tree", "TahuAtauTempeh");
        assertTrue(parsed.isPresent());
        assertEquals("mine", parsed.get().action());
        assertEquals("log 24", parsed.get().arg());
        assertTrue(parsed.get().singleTreeMode());
        assertEquals(GatherHint.NONE, parsed.get().spatialHint());
    }

    @Test
    void parsesTreeByWaterAndBeachHints() {
        var water = NaturalChatCommandParser.parse("tahucchi mine the tree by the water", "TahuAtauTempeh");
        assertTrue(water.isPresent());
        assertTrue(water.get().singleTreeMode());
        assertEquals(GatherHint.NEAR_WATER, water.get().spatialHint());

        var beach = NaturalChatCommandParser.parse("chop the birch tree by the beach", "TahuAtauTempeh");
        assertTrue(beach.isPresent());
        assertEquals("birch_log 24", beach.get().arg());
        assertTrue(beach.get().singleTreeMode());
        assertEquals(GatherHint.NEAR_WATER, beach.get().spatialHint());
    }

    @Test
    void parsesInFrontOfMeAndInFrontOfYouHints() {
        var frontMe = NaturalChatCommandParser.parse("tahucchi chop the tree in front of me", "TahuAtauTempeh");
        assertTrue(frontMe.isPresent());
        assertTrue(frontMe.get().singleTreeMode());
        assertEquals(GatherHint.IN_FRONT_OF_PLAYER, frontMe.get().spatialHint());

        var frontYou = NaturalChatCommandParser.parse("mine the tree in front of you", "TahuAtauTempeh");
        assertTrue(frontYou.isPresent());
        assertTrue(frontYou.get().singleTreeMode());
        assertEquals(GatherHint.IN_FRONT_OF_BOT, frontYou.get().spatialHint());

        var frontBotName = NaturalChatCommandParser.parse("mine the tree in front of tahucchi", "TahuAtauTempeh");
        assertTrue(frontBotName.isPresent());
        assertEquals(GatherHint.IN_FRONT_OF_BOT, frontBotName.get().spatialHint());
    }

    @Test
    void parsesCobblestoneAndMatchesNaturalStone() {
        var cobble = NaturalChatCommandParser.parse("tahucchi mine cobblestone", "TahuAtauTempeh");
        assertTrue(cobble.isPresent());
        assertEquals("mine", cobble.get().action());
        assertEquals("cobblestone 8", cobble.get().arg());
        assertFalse(cobble.get().singleTreeMode());

        assertTrue(CompanionGatherGoal.matchesToken("stone", "minecraft:stone", "cobblestone"));
        assertTrue(CompanionGatherGoal.matchesToken("cobblestone", "minecraft:cobblestone", "cobblestone"));
        assertTrue(CompanionGatherGoal.requiresPickaxe("cobblestone"));
        assertFalse(CompanionGatherGoal.requiresPickaxe("log"));
    }

    @Test
    void parsesMovementCraftPlaceAndRejectsFillerWords() {
        var follow = NaturalChatCommandParser.parse("tahucchi follow me", "TahuAtauTempeh");
        assertTrue(follow.isPresent());
        assertEquals("follow", follow.get().action());
        assertEquals("TahuAtauTempeh", follow.get().arg());

        var craft = NaturalChatCommandParser.parse("tahucchi craft a wooden sword", "TahuAtauTempeh");
        assertTrue(craft.isPresent());
        assertEquals("craft", craft.get().action());
        assertEquals("wooden_sword", craft.get().arg());

        var place = NaturalChatCommandParser.parse("tahucchi place a crafting table", "TahuAtauTempeh");
        assertTrue(place.isPresent());
        assertEquals("place", place.get().action());
        assertEquals("crafting_table", place.get().arg());

        var filler = NaturalChatCommandParser.parse("tahucchi chop it down", "TahuAtauTempeh");
        assertTrue(filler.isEmpty());
    }
}
