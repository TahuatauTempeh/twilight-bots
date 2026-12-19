package com.twilight.bots.game;

import com.twilight.bots.companion.CompanionBehaviorConfig;
import com.twilight.bots.companion.CompanionInventory;
import com.twilight.bots.companion.survival.BasicCrafter;
import com.twilight.bots.companion.survival.BlockInteractionHelper;
import com.twilight.bots.companion.survival.CompanionGatherGoal;
import com.twilight.bots.companion.survival.CompanionSmeltGoal;
import com.twilight.bots.companion.survival.GatherHint;
import com.twilight.bots.companion.survival.MovementAssist;
import com.twilight.bots.companion.survival.SurvivalReflexController;
import org.junit.jupiter.api.Test;

import java.util.Map;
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
        assertEquals("crafting_table 1", place.get().arg());

        var filler = NaturalChatCommandParser.parse("tahucchi chop it down", "TahuAtauTempeh");
        assertTrue(filler.isEmpty());
    }

    @Test
    void parsesRealSessionPlaceGiveAndPillarCommands() {
        var placeLogs = NaturalChatCommandParser.parse("tahucchi, can you place the logs on the floor?", "TahuAtauTempeh");
        assertTrue(placeLogs.isPresent());
        assertEquals("place", placeLogs.get().action());
        assertEquals("log 6", placeLogs.get().arg());

        var placeThree = NaturalChatCommandParser.parse("tahucchi place 3 logs", "TahuAtauTempeh");
        assertTrue(placeThree.isPresent());
        assertEquals("place", placeThree.get().action());
        assertEquals("log 3", placeThree.get().arg());

        var giveOneLog = NaturalChatCommandParser.parse("tahucchi, give me 1 log", "TahuAtauTempeh");
        assertTrue(giveOneLog.isPresent());
        assertEquals("drop", giveOneLog.get().action());
        assertEquals("log 1", giveOneLog.get().arg());

        var giveAllLogs = NaturalChatCommandParser.parse("tahucchi, give me all your logs", "TahuAtauTempeh");
        assertTrue(giveAllLogs.isPresent());
        assertEquals("drop", giveAllLogs.get().action());
        assertEquals("logs 64", giveAllLogs.get().arg());

        var pillarAndChop = NaturalChatCommandParser.parse(
                "place some blocks under you and try to chop the tree", "TahuAtauTempeh"
        );
        assertTrue(pillarAndChop.isPresent());
        assertEquals("pillar_and_chop", pillarAndChop.get().action());

        assertTrue(MovementAssist.isPillarCandidateId("birch_log"));
        assertTrue(BasicCrafter.matchesBlockItemId("birch_log", BasicCrafter.normalizeCraftTarget("logs")));
        assertTrue(CompanionInventory.matchesItemId("birch_log", "minecraft:birch_log", "logs"));
        assertTrue(CompanionInventory.matchesItemId("birch_log", "minecraft:birch_log", "log"));
    }

    @Test
    void parsesV060SurvivalCommandsCleanly() {
        var storeLogs = NaturalChatCommandParser.parse("tahucchi put your logs in the chest", "TahuAtauTempeh");
        assertTrue(storeLogs.isPresent());
        assertEquals("store", storeLogs.get().action());
        assertEquals("logs 64", storeLogs.get().arg());

        var storeAll = NaturalChatCommandParser.parse("tahucchi store everything in the chest", "TahuAtauTempeh");
        assertTrue(storeAll.isPresent());
        assertEquals("store", storeAll.get().action());
        assertEquals("all", storeAll.get().arg());

        var takeFood = NaturalChatCommandParser.parse("tahucchi grab food from the chest", "TahuAtauTempeh");
        assertTrue(takeFood.isPresent());
        assertEquals("take", takeFood.get().action());
        assertEquals("food 64", takeFood.get().arg());

        var smeltIron = NaturalChatCommandParser.parse("tahucchi smelt iron", "TahuAtauTempeh");
        assertTrue(smeltIron.isPresent());
        assertEquals("smelt", smeltIron.get().action());
        assertEquals("iron 16", smeltIron.get().arg());

        var cookFood = NaturalChatCommandParser.parse("tahucchi cook beef", "TahuAtauTempeh");
        assertTrue(cookFood.isPresent());
        assertEquals("smelt", cookFood.get().action());
        assertEquals("beef 16", cookFood.get().arg());

        var digTunnel = NaturalChatCommandParser.parse("tahucchi dig a tunnel 8", "TahuAtauTempeh");
        assertTrue(digTunnel.isPresent());
        assertEquals("dig", digTunnel.get().action());
        assertEquals("tunnel 8", digTunnel.get().arg());

        var clearArea = NaturalChatCommandParser.parse("tahucchi clear this area", "TahuAtauTempeh");
        assertTrue(clearArea.isPresent());
        assertEquals("dig", clearArea.get().action());
        assertEquals("clear", clearArea.get().arg());

        var farm = NaturalChatCommandParser.parse("tahucchi harvest wheat", "TahuAtauTempeh");
        assertTrue(farm.isPresent());
        assertEquals("farm", farm.get().action());
        assertEquals("wheat", farm.get().arg());

        // Ensure chest-related craft/place commands don't get hijacked by store!
        var craftChest = NaturalChatCommandParser.parse("tahucchi craft a chest", "TahuAtauTempeh");
        assertTrue(craftChest.isPresent());
        assertEquals("craft", craftChest.get().action());
        assertEquals("chest", craftChest.get().arg());

        var placeChest = NaturalChatCommandParser.parse("tahucchi place a chest", "TahuAtauTempeh");
        assertTrue(placeChest.isPresent());
        assertEquals("place", placeChest.get().action());
        assertEquals("chest 1", placeChest.get().arg());

        assertTrue(CompanionGatherGoal.requiresStonePickaxe("iron_ore"));
        assertFalse(CompanionGatherGoal.requiresStonePickaxe("cobblestone"));
        assertEquals("beef", CompanionSmeltGoal.normalizeSmeltQuery("steak"));
    }

    @Test
    void parsesOneTorchDropThemClear5x5AndBreakTimeMath() {
        var oneTorch = NaturalChatCommandParser.parse("can you make me one torch tahucchi?", "TahuAtauTempeh");
        assertTrue(oneTorch.isPresent());
        assertEquals("craft", oneTorch.get().action());
        assertEquals("torch", oneTorch.get().arg());

        var oneTorchNow = NaturalChatCommandParser.parse("can you make me one torch now tahucchi?", "TahuAtauTempeh");
        assertTrue(oneTorchNow.isPresent());
        assertEquals("craft", oneTorchNow.get().action());
        assertEquals("torch", oneTorchNow.get().arg());

        var fourTorches = NaturalChatCommandParser.parse("tahucchi craft 4 torches", "TahuAtauTempeh");
        assertTrue(fourTorches.isPresent());
        assertEquals("craft", fourTorches.get().action());
        assertEquals("torch 4", fourTorches.get().arg());

        var dropThem = NaturalChatCommandParser.parse("thank you. can you drop them to me tahucchi?", "TahuAtauTempeh");
        assertTrue(dropThem.isPresent());
        assertEquals("drop", dropThem.get().action());
        assertEquals("__recent__ 64", dropThem.get().arg());

        var clear5x5 = NaturalChatCommandParser.parse("can you clear a 5 x 5 area tahucchi?", "TahuAtauTempeh");
        assertTrue(clear5x5.isPresent());
        assertEquals("dig", clear5x5.get().action());
        assertEquals("clear 5 5", clear5x5.get().arg());

        // Real break time math: dirt with shovel is much faster than stone with bare hands
        int dirtWithShovel = BlockInteractionHelper.computeBreakTicksFromParams(0.5F, 6.0F, true);
        int stoneWithIronPick = BlockInteractionHelper.computeBreakTicksFromParams(1.5F, 6.0F, true);
        int stoneBareHand = BlockInteractionHelper.computeBreakTicksFromParams(1.5F, 1.0F, false);
        assertTrue(dirtWithShovel < stoneWithIronPick);
        assertTrue(stoneWithIronPick < stoneBareHand);

        var killMobs = NaturalChatCommandParser.parse("tahucchi let's kill mobs", "TahuAtauTempeh");
        assertTrue(killMobs.isPresent());
        assertEquals("attack", killMobs.get().action());
        assertEquals("", killMobs.get().arg());

        var shootSkeleton = NaturalChatCommandParser.parse("tahucchi shoot that skeleton", "TahuAtauTempeh");
        assertTrue(shootSkeleton.isPresent());
        assertEquals("attack", shootSkeleton.get().action());
        assertEquals("skeleton", shootSkeleton.get().arg());
    }

    @Test
    void parsesV070MindcraftInspiredCommandsAndReflexes() {
        var rememberBase = NaturalChatCommandParser.parse("tahucchi remember this spot as base", "TahuAtauTempeh");
        assertTrue(rememberBase.isPresent());
        assertEquals("remember", rememberBase.get().action());
        assertEquals("base", rememberBase.get().arg());

        var gotoMine = NaturalChatCommandParser.parse("tahucchi go back to the mine", "TahuAtauTempeh");
        assertTrue(gotoMine.isPresent());
        assertEquals("goto", gotoMine.get().action());
        assertEquals("mine", gotoMine.get().arg());

        // Ensure "go to sleep" still routes to sleep, NOT goto!
        var sleep = NaturalChatCommandParser.parse("tahucchi go to sleep", "TahuAtauTempeh");
        assertTrue(sleep.isPresent());
        assertEquals("sleep", sleep.get().action());

        var noFight = NaturalChatCommandParser.parse("tahucchi don't fight mobs", "TahuAtauTempeh");
        assertTrue(noFight.isPresent());
        assertEquals("behavior", noFight.get().action());
        assertEquals("self_defense off", noFight.get().arg());

        var fleeMobs = NaturalChatCommandParser.parse("tahucchi run from mobs", "TahuAtauTempeh");
        assertTrue(fleeMobs.isPresent());
        assertEquals("behavior", fleeMobs.get().action());
        assertEquals("cowardice on", fleeMobs.get().arg());

        var viewChest = NaturalChatCommandParser.parse("tahucchi what's in the chest?", "TahuAtauTempeh");
        assertTrue(viewChest.isPresent());
        assertEquals("view_chest", viewChest.get().action());

        var digDown = NaturalChatCommandParser.parse("tahucchi dig down 6", "TahuAtauTempeh");
        assertTrue(digDown.isPresent());
        assertEquals("dig", digDown.get().action());
        assertEquals("down 6", digDown.get().arg());

        var surface = NaturalChatCommandParser.parse("tahucchi go to the surface", "TahuAtauTempeh");
        assertTrue(surface.isPresent());
        assertEquals("surface", surface.get().action());

        // Banned foods, behavior flags, and deepslate ore matching
        assertTrue(SurvivalReflexController.isBannedFoodId("rotten_flesh"));
        assertTrue(SurvivalReflexController.isBannedFoodId("pufferfish"));
        assertFalse(SurvivalReflexController.isBannedFoodId("cooked_beef"));

        CompanionBehaviorConfig cfg = new CompanionBehaviorConfig();
        assertTrue(cfg.nonDefaultSummary().isEmpty());
        assertEquals("cowardice", cfg.setFlag("cowardice", true));
        assertTrue(cfg.isCowardice());
        assertFalse(cfg.isSelfDefense());

        assertTrue(CompanionGatherGoal.matchesToken("deepslate_iron_ore", "minecraft:deepslate_iron_ore", "iron_ore"));
        assertTrue(CompanionGatherGoal.matchesToken("deepslate", "minecraft:deepslate", "cobblestone"));
    }

    @Test
    void parsesDesignatedChestCommandsCleanly() {
        var markChest = NaturalChatCommandParser.parse("madoka mark this chest as ores", "ZackRyanK");
        assertTrue(markChest.isPresent());
        assertEquals("setchest", markChest.get().action());
        assertEquals("ores", markChest.get().arg());

        var storeInOre = NaturalChatCommandParser.parse("madoka put your iron in the ore chest", "ZackRyanK");
        assertTrue(storeInOre.isPresent());
        assertEquals("store", storeInOre.get().action());
        assertEquals("iron 64 @ore", storeInOre.get().arg());

        var storeEverythingFood = NaturalChatCommandParser.parse("kaoruko store everything in the food chest", "ZackRyanK");
        assertTrue(storeEverythingFood.isPresent());
        assertEquals("store", storeEverythingFood.get().action());
        assertEquals("all @food", storeEverythingFood.get().arg());

        var takeFromOre = NaturalChatCommandParser.parse("madoka take 8 coal from the fuel chest", "ZackRyanK");
        assertTrue(takeFromOre.isPresent());
        assertEquals("take", takeFromOre.get().action());
        assertEquals("coal 8 @fuel", takeFromOre.get().arg());

        var viewOre = NaturalChatCommandParser.parse("kaoruko what's in the ore chest?", "ZackRyanK");
        assertTrue(viewOre.isPresent());
        assertEquals("view_chest", viewOre.get().action());
        assertEquals("@ore", viewOre.get().arg());
    }

    @Test
    void parsesPlayerTeleportToCompanionPhrasesAndIgnoresPlaces() {
        var tp1 = NaturalChatCommandParser.parse("tp to madoka", "ZackRyanK");
        assertTrue(tp1.isPresent());
        assertEquals("tp_player", tp1.get().action());
        assertEquals("madoka", tp1.get().arg());

        var tp2 = NaturalChatCommandParser.parse("teleport me to kaoruko", "ZackRyanK");
        assertTrue(tp2.isPresent());
        assertEquals("tp_player", tp2.get().action());
        assertEquals("kaoruko", tp2.get().arg());

        var tp3 = NaturalChatCommandParser.parse("madoka tp to you", "ZackRyanK");
        assertTrue(tp3.isPresent());
        assertEquals("tp_player", tp3.get().action());
        assertEquals("you", tp3.get().arg());

        // Must NOT hijack place teleports like "tp to base" or "teleport to home"
        var tpBase = NaturalChatCommandParser.parse("tp to base", "ZackRyanK");
        assertTrue(tpBase.isEmpty() || !"tp_player".equals(tpBase.get().action()));
        var tpHome = NaturalChatCommandParser.parse("teleport to home", "ZackRyanK");
        assertTrue(tpHome.isEmpty() || !"tp_player".equals(tpHome.get().action()));
    }

    @Test
    void parsesV090BuildChoresBoatsCrosshairAndSquadClauses() {
        var shelter = NaturalChatCommandParser.parse("tahucchi build a shelter", "TahuAtauTempeh");
        assertTrue(shelter.isPresent());
        assertEquals("build", shelter.get().action());
        assertEquals("shelter", shelter.get().arg());

        var bridge = NaturalChatCommandParser.parse("tahucchi build a bridge 10", "TahuAtauTempeh");
        assertTrue(bridge.isPresent());
        assertEquals("build", bridge.get().action());
        assertEquals("bridge 10", bridge.get().arg());

        var stairs = NaturalChatCommandParser.parse("tahucchi build a staircase up 6", "TahuAtauTempeh");
        assertTrue(stairs.isPresent());
        assertEquals("build", stairs.get().action());
        assertEquals("staircase up 6", stairs.get().arg());

        var breed = NaturalChatCommandParser.parse("tahucchi breed the cows", "TahuAtauTempeh");
        assertTrue(breed.isPresent());
        assertEquals("breed", breed.get().action());
        assertEquals("cows", breed.get().arg());

        var shear = NaturalChatCommandParser.parse("tahucchi shear sheep", "TahuAtauTempeh");
        assertTrue(shear.isPresent());
        assertEquals("shear", shear.get().action());

        var fish = NaturalChatCommandParser.parse("tahucchi go fish 7", "TahuAtauTempeh");
        assertTrue(fish.isPresent());
        assertEquals("fish", fish.get().action());
        assertEquals("7", fish.get().arg());

        var sort = NaturalChatCommandParser.parse("tahucchi sort your chests", "TahuAtauTempeh");
        assertTrue(sort.isPresent());
        assertEquals("sort", sort.get().action());

        var boat = NaturalChatCommandParser.parse("tahucchi hop in the boat", "TahuAtauTempeh");
        assertTrue(boat.isPresent());
        assertEquals("boat", boat.get().action());

        var dismount = NaturalChatCommandParser.parse("tahucchi dismount", "TahuAtauTempeh");
        assertTrue(dismount.isPresent());
        assertEquals("dismount", dismount.get().action());

        assertTrue(LookTargetResolver.containsLookReference("tahucchi mine that block"));
        assertTrue(LookTargetResolver.containsLookReference("build a shelter here"));
        assertFalse(LookTargetResolver.containsLookReference("tahucchi follow me"));

        var clauses = NaturalChatCommandParser.splitSquadClauses(
                "Tahucchi mine iron, Waguri chop oak",
                Map.of("tahucchi", "tahucchi", "waguri", "waguri")
        );
        assertEquals(2, clauses.size());
        assertTrue(clauses.get(0).targetBots().contains("tahucchi"));
        assertTrue(clauses.get(1).targetBots().contains("waguri"));

        var askHouse = NaturalChatCommandParser.parse("tahucchi build a house", "TahuAtauTempeh");
        assertTrue(askHouse.isPresent());
        assertEquals("list_houses", askHouse.get().action());

        var namedHouse = NaturalChatCommandParser.parse("tahucchi build taiga cabin", "TahuAtauTempeh");
        assertTrue(namedHouse.isPresent());
        assertEquals("build_nbt_preview", namedHouse.get().action());
        assertEquals("vanilla:taiga_cabin", namedHouse.get().arg());

        var confirmHouse = NaturalChatCommandParser.parse("tahucchi confirm build", "TahuAtauTempeh");
        assertTrue(confirmHouse.isPresent());
        assertEquals("confirm_build", confirmHouse.get().action());
    }
}
