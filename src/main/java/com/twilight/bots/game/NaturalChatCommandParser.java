package com.twilight.bots.game;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionManager;
import com.twilight.bots.companion.survival.BasicCrafter;
import com.twilight.bots.companion.survival.CompanionDigGoal;
import com.twilight.bots.companion.survival.CompanionGatherGoal;
import com.twilight.bots.companion.survival.GatherHint;
import com.twilight.bots.companion.survival.MovementAssist;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0-token in-game natural chat command parser so players can command active companions
 * directly from normal Minecraft chat (no / commands needed, works even when cloud bot is offline!).
 * Supports spatial targeting ("by the water/beach", "in front of me", "in front of you")
 * and single-tree whole-trunk chopping ("mine a tree").
 */
public final class NaturalChatCommandParser {
    private static final Logger LOGGER = LoggerFactory.getLogger(NaturalChatCommandParser.class);

    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\b(\\d{1,2})\\b");
    private static final Pattern SPECIFIC_LOG_PATTERN = Pattern.compile("\\b([a-z]+_log)\\b");
    private static final Pattern TREE_SPECIES_PATTERN = Pattern.compile(
            "\\b(oak|birch|spruce|jungle|acacia|dark_oak|mangrove|cherry|pale_oak)\\s+(?:tree|trees|wood|logs?)\\b"
    );
    private static final Pattern MINE_WORD_PATTERN = Pattern.compile(
            "\\b(?:mine|gather|chop|dig|get|collect)\\s+(?:some\\s+|a\\s+|an\\s+|the\\s+|me\\s+(?:some\\s+|a\\s+)?)?([a-z0-9_]+)(?:\\s+(\\d{1,2}))?"
    );
    private static final Pattern CRAFT_PATTERN = Pattern.compile(
            "\\b(?:craft|make)\\s+(?:me\\s+)?(?:a\\s+|an\\s+|some\\s+|the\\s+)?([a-z0-9_]+(?:\\s+[a-z0-9_]+)?)"
    );
    private static final Pattern PILLAR_PATTERN = Pattern.compile(
            "\\b(?:pillar\\s+up|pillar|build\\s+up|(?:place|put|stack)\\s+(?:some\\s+|a\\s+|the\\s+|\\d{1,2}\\s+)?(?:blocks?|logs?|wood|dirt|cobblestone|planks)\\s+under\\s+(?:you|yourself|your\\s+feet))\\b"
    );
    private static final Pattern PLACE_COUNT_FIRST_PATTERN = Pattern.compile(
            "\\b(?:place|put\\s+down|put)\\s+(\\d{1,2})\\s+([a-z0-9_]+(?:\\s+table)?)"
    );
    private static final Pattern PLACE_ITEM_FIRST_PATTERN = Pattern.compile(
            "\\b(?:place|put\\s+down)\\s+(?:(some|a|an|the|your)\\s+)?([a-z0-9_]+(?:\\s+table)?)(?:\\s+(\\d{1,2}))?"
    );
    private static final Pattern GIVE_DROP_COUNT_FIRST_PATTERN = Pattern.compile(
            "\\b(?:give|drop|toss|throw|hand)\\s+(?:me\\s+)?(?:your\\s+|the\\s+)?(\\d{1,2})\\s+([a-z0-9_]+)"
    );
    private static final Pattern GIVE_DROP_ITEM_FIRST_PATTERN = Pattern.compile(
            "\\b(?:give|drop|toss|throw|hand)\\s+(?:me\\s+)?(?:(all(?:\\s+(?:your|the))?|some|a|an|your|the)\\s+)?([a-z0-9_]+)(?:\\s+(\\d{1,2}))?"
    );
    private static final Pattern STORE_CHEST_PATTERN = Pattern.compile(
            "\\b(?:store|deposit|put|stash)\\s+(?:(all(?:\\s+(?:your|the))?|everything|some|your|the|a|an)\\s+)?([a-z0-9_]+)?(?:\\s+in(?:to)?\\s+(?:the\\s+)?chest)?"
    );
    private static final Pattern TAKE_CHEST_PATTERN = Pattern.compile(
            "\\b(?:take|grab|get|fetch)\\s+(?:(all|some|a|an|the|\\d{1,2})\\s+)?([a-z0-9_]+)\\s+from\\s+(?:the\\s+)?chest\\b"
    );
    private static final Pattern SMELT_COOK_PATTERN = Pattern.compile(
            "\\b(?:smelt|cook)\\s+(?:some\\s+|all\\s+|your\\s+|the\\s+|a\\s+)?([a-z0-9_]+)?(?:\\s+(\\d{1,2}))?"
    );
    private static final Pattern DIG_PATTERN = Pattern.compile(
            "\\b(?:dig\\s+(?:a\\s+)?(?:tunnel|forward|ahead|out)|clear\\s+(?:this\\s+|the\\s+)?area)\\b"
    );
    private static final Pattern FARM_PATTERN = Pattern.compile(
            "\\b(?:harvest|farm)\\s*(?:the\\s+|some\\s+|all\\s+)?([a-z0-9_]+)?"
    );

    private NaturalChatCommandParser() {
    }

    public record ParsedChatAction(
            String action,
            String arg,
            boolean singleTreeMode,
            GatherHint spatialHint
    ) {
        public static ParsedChatAction simple(String action, String arg) {
            return new ParsedChatAction(action, arg, false, GatherHint.NONE);
        }
    }

    /**
     * Checks if {@code message} addresses any active companion by bot_id or display name,
     * and if so executes any clear natural-language order immediately on the server thread.
     */
    public static boolean tryExecuteFromChat(
            MinecraftServer server,
            CompanionManager manager,
            ServerPlayer sender,
            String message
    ) {
        if (server == null || manager == null || sender == null || message == null || message.isBlank()) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT).trim();
        String senderName = sender.getName().getString();
        Map<String, CompanionEntity> active = manager.getActiveCompanions();
        if (active.isEmpty()) {
            return false;
        }

        // First check if any active companion was explicitly addressed by name
        boolean anyExplicitlyAddressed = false;
        for (Map.Entry<String, CompanionEntity> entry : active.entrySet()) {
            String botId = entry.getKey();
            CompanionEntity companion = entry.getValue();
            String displayName = companion.getCustomName() != null
                    ? companion.getCustomName().getString().toLowerCase(Locale.ROOT)
                    : botId;
            if (containsWord(lower, botId) || containsWord(lower, displayName)) {
                anyExplicitlyAddressed = true;
                break;
            }
        }

        // In solo singleplayer with exactly 1 active companion, allow direct natural commands
        // without having to type the bot's name every time (skip first-person statements like "i am ...").
        boolean soloImplicit = !anyExplicitlyAddressed
                && !server.isDedicatedServer()
                && server.getPlayerList().getPlayerCount() == 1
                && active.size() == 1
                && !lower.matches("^(i|im|i'm|i’m|we|we're|we’re)\\b.*");

        if (!anyExplicitlyAddressed && !soloImplicit) {
            return false;
        }

        boolean executedAny = false;
        for (Map.Entry<String, CompanionEntity> entry : active.entrySet()) {
            String botId = entry.getKey();
            CompanionEntity companion = entry.getValue();
            String displayName = companion.getCustomName() != null
                    ? companion.getCustomName().getString().toLowerCase(Locale.ROOT)
                    : botId;

            if (anyExplicitlyAddressed && !containsWord(lower, botId) && !containsWord(lower, displayName)) {
                continue;
            }

            Optional<ParsedChatAction> parsedOpt = parse(message, senderName);
            if (parsedOpt.isEmpty()) {
                continue;
            }
            ParsedChatAction parsed = parsedOpt.get();
            if ("mine".equals(parsed.action())) {
                Vec3 focus = resolveFocusPoint(parsed.spatialHint(), sender, companion);
                CompanionManager.MineRequest req = CompanionManager.parseMineArg(parsed.arg());
                String normalized = CompanionGatherGoal.normalizeBlockQuery(req.blockQuery());
                if (!normalized.isEmpty()) {
                    companion.clearPendingFollowUps();
                    companion.startGatherTask(normalized, req.count(), parsed.singleTreeMode(), parsed.spatialHint(), focus);
                    companion.notifyStatusChanged();
                    LOGGER.info("[NaturalChat] {} -> mine {} (count={}, singleTree={}, hint={})",
                            botId, normalized, req.count(), parsed.singleTreeMode(), parsed.spatialHint());
                    executedAny = true;
                }
            } else if ("drop".equals(parsed.action())) {
                if (companion.level() instanceof ServerLevel level) {
                    CompanionManager.DropRequest drop = CompanionManager.parseDropArg(parsed.arg());
                    int dropped = companion.dropItemsToward(level, drop.itemQuery(), drop.count(), sender.position());
                    LOGGER.info("[NaturalChat] {} -> drop {} (count={}, dropped={})",
                            botId, drop.itemQuery(), drop.count(), dropped);
                    if (dropped > 0) {
                        executedAny = true;
                    } else {
                        companion.sayInChat("don't have any " + drop.itemQuery().replace('_', ' ') + " in my bag.");
                    }
                }
            } else if ("dig".equals(parsed.action())) {
                boolean isClear = parsed.arg().startsWith("clear");
                CompanionDigGoal.DigStyle style = isClear
                        ? CompanionDigGoal.DigStyle.CLEAR
                        : CompanionDigGoal.DigStyle.TUNNEL;
                int length = 6;
                Matcher num = NUMBER_PATTERN.matcher(parsed.arg());
                if (num.find()) {
                    length = Math.max(2, Math.min(12, Integer.parseInt(num.group(1))));
                }
                companion.clearPendingFollowUps();
                companion.startDigTask(style, sender.getDirection(), length);
                companion.notifyStatusChanged();
                LOGGER.info("[NaturalChat] {} -> dig {} (dir={}, len={})", botId, style, sender.getDirection(), length);
                executedAny = true;
            } else if ("pillar_and_chop".equals(parsed.action())) {
                if (companion.level() instanceof ServerLevel level) {
                    boolean pillared = MovementAssist.tryPillarUp(level, companion);
                    if (!pillared) {
                        companion.sayInChat("no solid blocks to pillar up with.");
                    }
                    companion.clearPendingFollowUps();
                    companion.startGatherTask("log", 24, true, parsed.spatialHint(),
                            resolveFocusPoint(parsed.spatialHint(), sender, companion));
                    companion.notifyStatusChanged();
                    LOGGER.info("[NaturalChat] {} -> pillar_and_chop (pillared={})", botId, pillared);
                    executedAny = true;
                }
            } else {
                boolean isOwner = manager.canPlayerControlInvite(botId, senderName, server.isDedicatedServer(), false);
                var result = manager.executeAction(server, botId, parsed.action(), parsed.arg(), isOwner);
                if (result.handled() && result.ok()) {
                    LOGGER.info("[NaturalChat] {} -> {} {}", botId, parsed.action(), parsed.arg());
                    executedAny = true;
                } else {
                    LOGGER.info("[NaturalChat] {} -> {} {} failed ({})",
                            botId, parsed.action(), parsed.arg(), result.message());
                    emitFailureFeedback(companion, parsed.action(), parsed.arg(), result.message());
                }
            }
        }
        return executedAny;
    }

    public static Optional<ParsedChatAction> parse(String rawMessage, String senderName) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return Optional.empty();
        }
        String lower = rawMessage.trim().toLowerCase(Locale.ROOT);
        GatherHint hint = detectSpatialHint(lower);

        // 0. Pillar / place blocks under yourself (optionally chained with chopping a tall tree!)
        if (PILLAR_PATTERN.matcher(lower).find()) {
            boolean alsoChopTree = lower.matches(".*\\b(tree|logs?|wood|chop|cut)\\b.*");
            if (alsoChopTree) {
                return Optional.of(new ParsedChatAction("pillar_and_chop", "log 24", true, hint));
            }
            return Optional.of(ParsedChatAction.simple("pillar", "1"));
        }

        // 0b. Chest interactions ("take food from the chest", "put your logs in the chest", "store everything")
        Matcher takeChest = TAKE_CHEST_PATTERN.matcher(lower);
        if (takeChest.find()) {
            String qty = takeChest.group(1);
            String item = takeChest.group(2).trim();
            if (!isIgnoredDropWord(item)) {
                int count = (qty != null && qty.matches("\\d+")) ? Integer.parseInt(qty)
                        : ("a".equals(qty) || "an".equals(qty) ? 1 : 64);
                return Optional.of(ParsedChatAction.simple("take", item + " " + count));
            }
        }
        if (lower.contains("chest") || lower.matches(".*\\b(store|deposit|stash)\\b.*")) {
            Matcher storeChest = STORE_CHEST_PATTERN.matcher(lower);
            if (storeChest.find()) {
                String det = storeChest.group(1);
                String item = storeChest.group(2);
                if ("everything".equals(det) || (det != null && det.startsWith("all") && (item == null || "in".equals(item)))) {
                    return Optional.of(ParsedChatAction.simple("store", "all"));
                }
                if (item != null && !isIgnoredDropWord(item) && !"chest".equals(item) && !"in".equals(item)) {
                    return Optional.of(ParsedChatAction.simple("store", item + " 64"));
                }
                if (lower.matches(".*\\b(store|deposit|stash)\\b.*")) {
                    return Optional.of(ParsedChatAction.simple("store", "all"));
                }
            }
        }

        // 0c. Smelting & cooking ("smelt iron", "cook beef", "cook food")
        Matcher smeltMatcher = SMELT_COOK_PATTERN.matcher(lower);
        if (smeltMatcher.find()) {
            String item = smeltMatcher.group(1);
            String countStr = smeltMatcher.group(2);
            boolean isCook = lower.contains("cook");
            String target = (item == null || isIgnoredDropWord(item)) ? (isCook ? "food" : "any") : item.trim();
            int count = countStr != null ? Integer.parseInt(countStr) : 16;
            return Optional.of(ParsedChatAction.simple("smelt", target + " " + count));
        }

        // 0d. Digging a tunnel or clearing an area ("dig a tunnel", "clear this area")
        if (DIG_PATTERN.matcher(lower).find()) {
            boolean clear = lower.contains("clear");
            Matcher num = NUMBER_PATTERN.matcher(lower);
            int len = num.find() ? Integer.parseInt(num.group(1)) : 6;
            return Optional.of(ParsedChatAction.simple("dig", clear ? "clear" : "tunnel " + len));
        }

        // 0e. Farming / harvesting crops ("harvest crops", "farm wheat")
        Matcher farmMatcher = FARM_PATTERN.matcher(lower);
        if (farmMatcher.find()) {
            String crop = farmMatcher.group(1);
            String filter = (crop == null || isIgnoredDropWord(crop) || "crops".equals(crop) || "crop".equals(crop))
                    ? "all"
                    : crop.trim();
            return Optional.of(ParsedChatAction.simple("farm", filter));
        }

        // 1. Give / Drop / Toss items ("give me 1 log", "drop 3 logs", "give me your logs", "drop all")
        Matcher giveCountFirst = GIVE_DROP_COUNT_FIRST_PATTERN.matcher(lower);
        if (giveCountFirst.find()) {
            String countStr = giveCountFirst.group(1);
            String item = giveCountFirst.group(2).trim();
            if (!isIgnoredDropWord(item)) {
                return Optional.of(ParsedChatAction.simple("drop", item + " " + countStr));
            }
        }
        Matcher giveItemFirst = GIVE_DROP_ITEM_FIRST_PATTERN.matcher(lower);
        if (giveItemFirst.find()) {
            String determiner = giveItemFirst.group(1);
            String item = giveItemFirst.group(2).trim();
            String countStr = giveItemFirst.group(3);
            if (determiner != null && determiner.startsWith("all")) {
                return Optional.of(ParsedChatAction.simple("drop", isIgnoredDropWord(item) ? "all" : item + " 64"));
            }
            if (!isIgnoredDropWord(item)) {
                if ("all".equals(item) || "everything".equals(item)) {
                    return Optional.of(ParsedChatAction.simple("drop", "all"));
                }
                if (countStr != null) {
                    return Optional.of(ParsedChatAction.simple("drop", item + " " + countStr));
                }
                int inferredCount = ("a".equals(determiner) || "an".equals(determiner)) ? 1
                        : ("some".equals(determiner) ? 4 : 64);
                return Optional.of(ParsedChatAction.simple("drop", item + " " + inferredCount));
            }
        }

        // 2. Place block(s) on the floor / nearby ("place the logs on the floor", "place 3 logs", "place crafting table")
        Matcher placeCountFirst = PLACE_COUNT_FIRST_PATTERN.matcher(lower);
        if (placeCountFirst.find()) {
            String countStr = placeCountFirst.group(1);
            String target = BasicCrafter.normalizeCraftTarget(placeCountFirst.group(2));
            if (isValidPlaceTarget(target)) {
                return Optional.of(ParsedChatAction.simple("place", target + " " + countStr));
            }
        }
        Matcher placeItemFirst = PLACE_ITEM_FIRST_PATTERN.matcher(lower);
        if (placeItemFirst.find()) {
            String determiner = placeItemFirst.group(1);
            String rawTarget = placeItemFirst.group(2).trim();
            String countStr = placeItemFirst.group(3);
            String target = BasicCrafter.normalizeCraftTarget(rawTarget);
            if (isValidPlaceTarget(target)) {
                if (countStr != null) {
                    return Optional.of(ParsedChatAction.simple("place", target + " " + countStr));
                }
                boolean looksPlural = (rawTarget.endsWith("s") && !rawTarget.equals("glass") && !rawTarget.equals("moss"))
                        || "some".equals(determiner);
                boolean looksSingular = "a".equals(determiner) || "an".equals(determiner);
                int count = (!looksSingular && looksPlural) ? 6 : 1;
                return Optional.of(ParsedChatAction.simple("place", target + " " + count));
            }
        }

        // 3. Tree / wood chopping ("mine a tree", "chop the tree by the water", "mine 8 oak logs")
        boolean hasGatherVerb = lower.matches(".*\\b(mine|chop|cut|gather|get|collect)\\b.*");
        boolean mentionsTree = lower.matches(".*\\b(tree|trees|wood|logs?|oak_log|birch_log|spruce_log)\\b.*");
        if (hasGatherVerb && mentionsTree) {
            Matcher logMatcher = SPECIFIC_LOG_PATTERN.matcher(lower);
            Matcher speciesMatcher = TREE_SPECIES_PATTERN.matcher(lower);
            String block = logMatcher.find()
                    ? logMatcher.group(1)
                    : (speciesMatcher.find() ? speciesMatcher.group(1) + "_log" : "log");
            Matcher numMatcher = NUMBER_PATTERN.matcher(lower);
            boolean singleTree = !numMatcher.find()
                    && (lower.matches(".*\\b(a|one|that|this|the)\\s+tree\\b.*")
                    || (lower.contains("tree") && !lower.contains("trees")));
            int count = singleTree ? 24 : (numMatcher.reset().find() ? Integer.parseInt(numMatcher.group(1)) : 8);
            return Optional.of(new ParsedChatAction("mine", block + " " + count, singleTree, hint));
        }

        // 4. General block/ore mining ("mine cobblestone", "mine 10 stone", "mine coal", "mine iron")
        Matcher mineMatcher = MINE_WORD_PATTERN.matcher(lower);
        if (mineMatcher.find()) {
            String rawWord = mineMatcher.group(1);
            String countStr = mineMatcher.group(2);
            if (rawWord.matches("\\d+")) {
                Matcher afterNum = Pattern.compile("\\b" + rawWord + "\\s+([a-z_]+)").matcher(lower);
                if (afterNum.find()) {
                    countStr = rawWord;
                    rawWord = afterNum.group(1);
                }
            }
            String normalized = CompanionGatherGoal.normalizeBlockQuery(rawWord);
            if (!normalized.isEmpty()) {
                int count = countStr != null ? Integer.parseInt(countStr) : 8;
                return Optional.of(new ParsedChatAction("mine", normalized + " " + count, false, hint));
            }
        }

        // 5. Craft item ("craft a wooden sword", "make a crafting table", "craft pickaxe")
        Matcher craftMatcher = CRAFT_PATTERN.matcher(lower);
        if (craftMatcher.find()) {
            String target = trimTrailingFiller(craftMatcher.group(1).trim());
            if (target.length() >= 3 && !target.equals("sense")) {
                return Optional.of(ParsedChatAction.simple("craft", target.replace(' ', '_')));
            }
        }

        // 6. Movement & survival orders
        if (lower.matches(".*\\b(follow\\s+me|follow)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("follow", senderName));
        }
        if (lower.matches(".*\\b(come\\s+here|come\\s+to\\s+me|get\\s+over\\s+here)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("come", senderName));
        }
        if (lower.matches(".*\\b(guard\\s+me|protect\\s+me|guard)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("guard", senderName));
        }
        if (lower.matches(".*\\b(sit\\s+down|sit)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("sit", ""));
        }
        if (lower.matches(".*\\b(stand\\s+up|wake\\s+up|wake)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("stand", ""));
        }
        if (lower.matches(".*\\b(stay\\s+here|stay|stop\\s+moving|stop)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("stay", ""));
        }
        if (lower.matches(".*\\b(roam|wander|be\\s+free|go\\s+free)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("roam", ""));
        }
        if (lower.matches(".*\\b(go\\s+to\\s+sleep|go\\s+sleep|sleep)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("sleep", ""));
        }
        if (lower.matches(".*\\b(hunt\\s+food|go\\s+hunt|hunt)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("hunt", ""));
        }
        if (lower.matches(".*\\b(eat\\s+food|eat)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("eat", ""));
        }
        if (lower.matches(".*\\b(equip\\s+armor|put\\s+on\\s+armor|equip\\s+gear|equip)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("armor", ""));
        }
        if (lower.matches(".*\\b(take\\s+off\\s+armor|unarmor)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("unarmor", ""));
        }
        if (lower.matches(".*\\b(recover\\s+items|recover)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("recover", ""));
        }

        return Optional.empty();
    }

    public static GatherHint detectSpatialHint(String lower) {
        if (lower.matches(".*\\b(by\\s+the\\s+water|near\\s+water|near\\s+the\\s+water|by\\s+the\\s+beach|on\\s+the\\s+beach|near\\s+the\\s+beach|by\\s+the\\s+river|by\\s+the\\s+lake|water|beach)\\b.*")) {
            return GatherHint.NEAR_WATER;
        }
        if (lower.matches(".*\\b(in\\s+front\\s+of\\s+me|front\\s+of\\s+me|i['’]?m\\s+looking\\s+at)\\b.*")) {
            return GatherHint.IN_FRONT_OF_PLAYER;
        }
        if (lower.matches(".*\\b(in\\s+front\\s+of\\s+(?:you|yourself|tahucchi|waguri|madoka)|front\\s+of\\s+you|right\\s+in\\s+front\\s+of\\s+you)\\b.*")) {
            return GatherHint.IN_FRONT_OF_BOT;
        }
        return GatherHint.NONE;
    }

    private static Vec3 resolveFocusPoint(GatherHint hint, ServerPlayer sender, CompanionEntity companion) {
        if (hint == GatherHint.IN_FRONT_OF_PLAYER && sender != null) {
            return sender.getEyePosition().add(sender.getLookAngle().scale(6.0));
        }
        if (hint == GatherHint.IN_FRONT_OF_BOT && companion != null) {
            return companion.getEyePosition().add(companion.getLookAngle().scale(6.0));
        }
        return null;
    }

    private static String trimTrailingFiller(String raw) {
        return raw.replaceAll("\\s+(please|now|for|me|tahucchi|waguri|madoka)$", "").trim();
    }

    private static boolean isValidPlaceTarget(String target) {
        return target != null && target.length() >= 3
                && !"that".equals(target) && !"this".equals(target)
                && !"here".equals(target) && !"there".equals(target)
                && !"down".equals(target) && !"some".equals(target);
    }

    private static boolean isIgnoredDropWord(String word) {
        return word == null || word.length() < 3
                || "that".equals(word) || "this".equals(word)
                || "down".equals(word) || "here".equals(word)
                || "there".equals(word) || "some".equals(word)
                || "your".equals(word) || "the".equals(word)
                || "into".equals(word) || "from".equals(word);
    }

    private static void emitFailureFeedback(CompanionEntity companion, String action, String arg, String reason) {
        switch (action) {
            case "place" -> companion.sayInChat("can't place " + arg.split("\\s+")[0].replace('_', ' ') + " (none in my bag or no space).");
            case "pillar" -> companion.sayInChat("no solid blocks to pillar up with.");
            case "craft" -> companion.sayInChat("unknown_recipe".equals(reason)
                    ? "don't know how to craft " + arg.replace('_', ' ') + "."
                    : "couldn't craft " + arg.replace('_', ' ') + ".");
            default -> {
                // Other failures already report or don't need chat noise
            }
        }
    }

    private static boolean containsWord(String text, String word) {
        if (word == null || word.isBlank()) return false;
        return Pattern.compile("\\b" + Pattern.quote(word.toLowerCase(Locale.ROOT)) + "\\b").matcher(text).find();
    }
}
