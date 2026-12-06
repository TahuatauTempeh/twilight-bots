package com.twilight.bots.game;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionManager;
import com.twilight.bots.companion.survival.CompanionGatherGoal;
import com.twilight.bots.companion.survival.GatherHint;
import net.minecraft.server.MinecraftServer;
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
    private static final Pattern PLACE_PATTERN = Pattern.compile(
            "\\b(?:place|put\\s+down)\\s+(?:a\\s+|an\\s+|the\\s+)?([a-z0-9_]+(?:\\s+table)?)"
    );
    private static final Pattern DROP_PATTERN = Pattern.compile(
            "\\bdrop\\s+(?:your\\s+|the\\s+)?([a-z0-9_]+(?:\\s+\\d{1,2})?)"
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
            } else {
                boolean isOwner = manager.canPlayerControlInvite(botId, senderName, server.isDedicatedServer(), false);
                var result = manager.executeAction(server, botId, parsed.action(), parsed.arg(), isOwner);
                if (result.handled() && result.ok()) {
                    LOGGER.info("[NaturalChat] {} -> {} {}", botId, parsed.action(), parsed.arg());
                    executedAny = true;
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

        // 1. Tree / wood chopping ("mine a tree", "chop the tree by the water", "mine 8 oak logs")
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

        // 2. General block/ore mining ("mine cobblestone", "mine 10 stone", "mine coal", "mine iron")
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

        // 3. Place block ("place crafting table", "put down a torch")
        Matcher placeMatcher = PLACE_PATTERN.matcher(lower);
        if (placeMatcher.find()) {
            String target = placeMatcher.group(1).trim().replace(' ', '_');
            if (target.length() >= 3 && !"it".equals(target) && !"that".equals(target)) {
                return Optional.of(ParsedChatAction.simple("place", target));
            }
        }

        // 4. Craft item ("craft a wooden sword", "make a crafting table", "craft pickaxe")
        Matcher craftMatcher = CRAFT_PATTERN.matcher(lower);
        if (craftMatcher.find()) {
            String target = trimTrailingFiller(craftMatcher.group(1).trim());
            if (target.length() >= 3 && !target.equals("sense")) {
                return Optional.of(ParsedChatAction.simple("craft", target.replace(' ', '_')));
            }
        }

        // 5. Drop item
        Matcher dropMatcher = DROP_PATTERN.matcher(lower);
        if (dropMatcher.find()) {
            return Optional.of(ParsedChatAction.simple("drop", dropMatcher.group(1).trim()));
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

    private static boolean containsWord(String text, String word) {
        if (word == null || word.isBlank()) return false;
        return Pattern.compile("\\b" + Pattern.quote(word.toLowerCase(Locale.ROOT)) + "\\b").matcher(text).find();
    }
}
