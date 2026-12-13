package com.twilight.bots.game;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionManager;
import com.twilight.bots.companion.survival.BasicCrafter;
import com.twilight.bots.companion.survival.CompanionBuildGoal;
import com.twilight.bots.companion.survival.CompanionDigGoal;
import com.twilight.bots.companion.survival.CompanionGatherGoal;
import com.twilight.bots.companion.survival.GatherHint;
import com.twilight.bots.companion.survival.MovementAssist;
import com.twilight.bots.companion.survival.NbtBlueprint;
import com.twilight.bots.companion.survival.NbtBlueprintLibrary;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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

    private static final Pattern TP_PLAYER_PATTERN = Pattern.compile(
            "\\b(?:(?:tp|teleport|warp)\\s+(?:me\\s+)?to|bring\\s+me\\s+to)\\s+(you|yourself|[a-z0-9_]+)\\b"
    );
    private static final java.util.Set<String> NON_COMPANION_TP_TARGETS = java.util.Set.of(
            "base", "home", "spawn", "village", "mine", "nether", "end", "chest", "bed",
            "surface", "farm", "house", "here", "there", "me", "the", "my", "our", "that", "this"
    );
    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\b(\\d{1,2})\\b");
    private static final Pattern SPECIFIC_LOG_PATTERN = Pattern.compile("\\b([a-z]+_log)\\b");
    private static final Pattern TREE_SPECIES_PATTERN = Pattern.compile(
            "\\b(oak|birch|spruce|jungle|acacia|dark_oak|mangrove|cherry|pale_oak)\\s+(?:tree|trees|wood|logs?)\\b"
    );
    private static final Pattern MINE_WORD_PATTERN = Pattern.compile(
            "\\b(?:mine|gather|chop|dig|get|collect)\\s+(?:some\\s+|a\\s+|an\\s+|the\\s+|me\\s+(?:some\\s+|a\\s+)?)?([a-z0-9_]+)(?:\\s+(\\d{1,2}))?"
    );
    private static final Pattern CRAFT_PATTERN = Pattern.compile(
            "\\b(?:craft|make)\\s+(?:me\\s+)?(?:(a|an|some|the|one|two|three|four|five|six|seven|eight|nine|ten|\\d{1,2})\\s+)?([a-z0-9_]+(?:\\s+[a-z0-9_]+)?)"
    );
    private static final Pattern DROP_PRONOUN_PATTERN = Pattern.compile(
            "\\b(?:give|drop|toss|throw|hand)\\s+(?:me\\s+)?(them|it|those|these)\\b"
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
            "\\b(?:store|deposit|put|stash)(?:\\s+(all(?:\\s+(?:your|the))?|everything|some|your|the|a|an))?(?:\\s+(?!in(?:to)?\\b)([a-z0-9_]+))?(?:\\s+(\\d{1,2}))?(?:\\s+(?:in|into)\\s+(?:(?:the|our|my|that|this)\\s+)?(?:([a-z0-9_]+)\\s+)?chest)?\\b"
    );
    private static final Pattern STORE_PLACE_PATTERN = Pattern.compile(
            "\\b(?:store|deposit|put|stash)(?:\\s+(all(?:\\s+(?:your|the))?|everything|some|your|the|a|an))?(?:\\s+(?!in(?:to)?\\b)([a-z0-9_]+))?(?:\\s+(\\d{1,2}))?\\s+(?:in|into)\\s+(?:(?:the|our|my)\\s+)?([a-z0-9_]+)\\b"
    );
    private static final Pattern MARK_CHEST_PATTERN = Pattern.compile(
            "\\b(?:remember|mark|save|set|designate)\\s+(?:this\\s+|the\\s+|my\\s+|our\\s+)?chest\\s+(?:as|for)\\s+(?:the\\s+|our\\s+|my\\s+)?([a-z0-9_]+)\\b"
    );
    private static final Pattern THIS_IS_CHEST_PATTERN = Pattern.compile(
            "\\b(?:this\\s+is|use\\s+this\\s+for)\\s+(?:the\\s+|our\\s+|my\\s+)?([a-z0-9_]+)\\s+chest\\b"
    );
    private static final Pattern TAKE_CHEST_PATTERN = Pattern.compile(
            "\\b(?:take|grab|get|fetch)\\s+(?:(all|some|a|an|the|\\d{1,2})\\s+)?([a-z0-9_]+)\\s+from\\s+(?:(?:the|our|my|that|this)\\s+)?(?:([a-z0-9_]+)\\s+)?chest\\b"
    );
    private static final Pattern VIEW_CHEST_PATTERN = Pattern.compile(
            "\\b(?:what['’]?s\\s+in|check|view|look\\s+in)\\s+(?:(?:the|our|my|that|this)\\s+)?(?:([a-z0-9_]+)\\s+)?chest\\b"
    );
    private static final Pattern SMELT_COOK_PATTERN = Pattern.compile(
            "\\b(?:smelt|cook)\\s+(?:some\\s+|all\\s+|your\\s+|the\\s+|a\\s+)?([a-z0-9_]+)?(?:\\s+(\\d{1,2}))?"
    );
    private static final Pattern DIG_PATTERN = Pattern.compile(
            "\\b(?:dig\\s+down(?:\\s+(\\d{1,2}))?|dig\\s+(?:a\\s+)?(?:tunnel|forward|ahead|out)|clear\\s+(?:a\\s+|an\\s+|this\\s+|the\\s+)?(?:(\\d{1,2})\\s*(?:x|by)\\s*(\\d{1,2})\\s+)?area|clear\\s+(?:a\\s+)?(\\d{1,2})\\s*(?:x|by)\\s*(\\d{1,2}))\\b"
    );
    private static final Pattern REMEMBER_PLACE_PATTERN = Pattern.compile(
            "\\b(?:remember|mark|save)\\s+(?:this\\s+(?:spot|place|area|location)?\\s*(?:as|is)\\s+|here\\s+as\\s+)?(?:our\\s+|my\\s+|the\\s+)?([a-z0-9_]+)\\b"
    );
    private static final Pattern GOTO_PLACE_PATTERN = Pattern.compile(
            "\\b(?:go\\s+(?:back\\s+)?to|head\\s+(?:back\\s+)?to|return\\s+to)\\s+(?:our\\s+|my\\s+|the\\s+)?([a-z0-9_]+)\\b"
    );
    private static final Pattern FARM_PATTERN = Pattern.compile(
            "\\b(?:harvest|farm)\\s*(?:the\\s+|some\\s+|all\\s+)?([a-z0-9_]+)?"
    );
    private static final Pattern BUILD_PATTERN = Pattern.compile(
            "\\bbuild\\s+(?:a\\s+|an\\s+|me\\s+a\\s+|the\\s+|some\\s+)?(shelter|hut|house|cabin|bridge|staircase|stairs|wall)\\b(?:\\s+(up|down))?(?:\\s+(\\d{1,2}))?"
    );
    private static final Pattern BREED_PATTERN = Pattern.compile(
            "\\bbreed\\s*(?:the\\s+|some\\s+|all\\s+)?(cows?|sheep|pigs?|chickens?|animals?)?"
    );
    private static final Pattern FISH_PATTERN = Pattern.compile(
            "\\b(?:go\\s+)?fish(?:ing)?(?:\\s+(\\d{1,2}))?\\b"
    );
    private static final Pattern SQUAD_WORD_PATTERN = Pattern.compile(
            "\\b(?:everyone|everybody|all\\s+bots|all\\s+of\\s+you|squad|team|girls|guys)\\b"
    );

    public record SquadClause(Set<String> targetBots, String clauseText) {
    }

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

        // First check if a squad group phrase or active companion(s) were explicitly addressed
        boolean squadAddressed = SQUAD_WORD_PATTERN.matcher(lower).find();
        Set<String> activeNamesLower = new LinkedHashSet<>();
        Map<String, String> nameToBotId = new LinkedHashMap<>();
        Set<String> explicitlyMentionedBots = new LinkedHashSet<>();

        for (Map.Entry<String, CompanionEntity> entry : active.entrySet()) {
            String botId = entry.getKey();
            CompanionEntity companion = entry.getValue();
            String displayName = companion.getCustomName() != null
                    ? companion.getCustomName().getString().toLowerCase(Locale.ROOT)
                    : botId;
            activeNamesLower.add(botId.toLowerCase(Locale.ROOT));
            activeNamesLower.add(displayName);
            nameToBotId.put(botId.toLowerCase(Locale.ROOT), botId);
            nameToBotId.put(displayName, botId);
            if (containsWord(lower, botId) || containsWord(lower, displayName)) {
                explicitlyMentionedBots.add(botId);
            }
        }
        boolean anyExplicitlyAddressed = squadAddressed || !explicitlyMentionedBots.isEmpty();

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

        // Split multi-bot squad instructions (e.g., "Tahucchi mine iron, Waguri chop oak")
        if (explicitlyMentionedBots.size() >= 2 && !squadAddressed) {
            boolean anyClauseRan = false;
            for (SquadClause sc : splitSquadClauses(message, nameToBotId)) {
                for (String targetBotId : sc.targetBots()) {
                    CompanionEntity targetComp = active.get(targetBotId);
                    if (targetComp != null && executeSingleBotMessage(
                            server, manager, sender, senderName, targetBotId, targetComp, sc.clauseText())) {
                        anyClauseRan = true;
                    }
                }
            }
            if (anyClauseRan) {
                return true;
            }
        }

        boolean executedAny = false;
        for (Map.Entry<String, CompanionEntity> entry : active.entrySet()) {
            String botId = entry.getKey();
            CompanionEntity companion = entry.getValue();
            if (!squadAddressed && anyExplicitlyAddressed && !explicitlyMentionedBots.contains(botId)) {
                continue;
            }
            if (executeSingleBotMessage(server, manager, sender, senderName, botId, companion, message)) {
                executedAny = true;
                if ("tp_player".equals(parse(message, senderName).map(ParsedChatAction::action).orElse(""))) {
                    break;
                }
            }
        }
        return executedAny;
    }

    public static List<SquadClause> splitSquadClauses(String rawMessage, Map<String, String> nameToBotId) {
        List<SquadClause> out = new ArrayList<>();
        if (rawMessage == null || rawMessage.isBlank() || nameToBotId == null || nameToBotId.isEmpty()) {
            return out;
        }
        String[] parts = rawMessage.split("\\s*(?:,|;|\\band\\b|\\bwhile\\b)\\s*");
        for (String part : parts) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) continue;
            String partLower = trimmed.toLowerCase(Locale.ROOT);
            Set<String> targets = new LinkedHashSet<>();
            for (Map.Entry<String, String> e : nameToBotId.entrySet()) {
                if (containsWord(partLower, e.getKey())) {
                    targets.add(e.getValue());
                }
            }
            if (!targets.isEmpty()) {
                out.add(new SquadClause(targets, trimmed));
            }
        }
        return out;
    }

    private static boolean executeSingleBotMessage(
            MinecraftServer server,
            CompanionManager manager,
            ServerPlayer sender,
            String senderName,
            String botId,
            CompanionEntity companion,
            String rawClause
    ) {
        String lower = rawClause.toLowerCase(Locale.ROOT).trim();
        String displayName = companion.getCustomName() != null
                ? companion.getCustomName().getString().toLowerCase(Locale.ROOT)
                : botId;

        // Crosshair raycast targeting ("mine that", "break that", "attack that", "go there", "open that chest", "build shelter here")
        if (LookTargetResolver.containsLookReference(lower)) {
            Optional<Boolean> crosshairHandled = tryExecuteCrosshairAction(server, manager, sender, senderName, botId, companion, lower);
            if (crosshairHandled.isPresent()) {
                return crosshairHandled.get();
            }
        }

        Optional<ParsedChatAction> parsedOpt = parse(rawClause, senderName);
        if (parsedOpt.isEmpty()) {
            return false;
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
                return true;
            }
            return false;
        }
        if ("drop".equals(parsed.action())) {
            if (companion.level() instanceof ServerLevel level) {
                CompanionManager.DropRequest drop = CompanionManager.parseDropArg(parsed.arg());
                String query = "__recent__".equals(drop.itemQuery())
                        ? (companion.getLastGatheredQuery().isBlank() ? "all" : companion.getLastGatheredQuery())
                        : drop.itemQuery();
                int dropped = companion.dropItemsToward(level, query, drop.count(), sender.position());
                LOGGER.info("[NaturalChat] {} -> drop {} (count={}, dropped={})", botId, query, drop.count(), dropped);
                if (dropped > 0) {
                    return true;
                }
                companion.sayInChat("don't have any " + query.replace('_', ' ') + " in my bag.");
            }
            return false;
        }
        if ("dig".equals(parsed.action())) {
            CompanionDigGoal.DigStyle style;
            if (parsed.arg().startsWith("clear")) {
                style = CompanionDigGoal.DigStyle.CLEAR;
            } else if (parsed.arg().startsWith("down")) {
                style = CompanionDigGoal.DigStyle.DOWN;
            } else {
                style = CompanionDigGoal.DigStyle.TUNNEL;
            }
            int length = style == CompanionDigGoal.DigStyle.CLEAR ? 3 : 6;
            int width = 3;
            Matcher num = NUMBER_PATTERN.matcher(parsed.arg());
            if (num.find()) {
                length = Math.max(2, Math.min(12, Integer.parseInt(num.group(1))));
                if (style == CompanionDigGoal.DigStyle.CLEAR) {
                    width = num.find() ? Math.max(2, Math.min(9, Integer.parseInt(num.group(1)))) : length;
                }
            }
            companion.clearPendingFollowUps();
            companion.startDigTask(style, sender.getDirection(), length, width);
            companion.notifyStatusChanged();
            LOGGER.info("[NaturalChat] {} -> dig {} (dir={}, len={}, w={})",
                    botId, style, sender.getDirection(), length, width);
            return true;
        }
        if ("setchest".equals(parsed.action()) && companion.level() instanceof ServerLevel level) {
            BlockPos foundChest = com.twilight.bots.companion.survival.CompanionChestGoal.findNearestStorage(
                    level, sender.blockPosition(), 8, 4
            );
            if (foundChest == null) {
                foundChest = com.twilight.bots.companion.survival.CompanionChestGoal.findNearestStorage(
                        level, companion.blockPosition(), 8, 4
                );
            }
            String cleanKey = CompanionEntity.normalizePlaceName(parsed.arg());
            if (cleanKey.endsWith("_chest")) {
                cleanKey = cleanKey.substring(0, cleanKey.length() - 6);
            }
            if (foundChest == null || cleanKey.isEmpty()) {
                companion.sayInChat("stand near a chest to mark it.");
                return false;
            }
            companion.rememberPlace(cleanKey, foundChest);
            companion.rememberPlace(cleanKey + "_chest", foundChest);
            companion.recordActionResult("marked chest '" + cleanKey + "'");
            companion.sayInChat("marked chest '" + cleanKey + "' at "
                    + foundChest.getX() + ", " + foundChest.getY() + ", " + foundChest.getZ() + ".");
            return true;
        }
        if (("store".equals(parsed.action()) || "take".equals(parsed.action()) || "view_chest".equals(parsed.action()))
                && (parsed.arg().contains("@here") || parsed.arg().contains("@this") || parsed.arg().contains("@my") || parsed.arg().contains("@mine"))
                && companion.level() instanceof ServerLevel level) {
            BlockPos senderChest = com.twilight.bots.companion.survival.CompanionChestGoal.findNearestStorage(
                    level, sender.blockPosition(), 8, 4
            );
            String rewrittenArg = senderChest != null
                    ? parsed.arg().replaceFirst("@(?:here|this|my|mine)", "@" + senderChest.getX() + "," + senderChest.getY() + "," + senderChest.getZ())
                    : parsed.arg().replaceFirst("@(?:here|this|my|mine)", "");
            boolean isOwner = manager.canPlayerControlInvite(botId, senderName, server.isDedicatedServer(), false);
            var result = manager.executeAction(server, botId, parsed.action(), rewrittenArg.trim(), isOwner);
            if (result.handled() && result.ok()) {
                return true;
            }
            emitFailureFeedback(companion, parsed.action(), rewrittenArg, result.message());
            return false;
        }
        if ("pillar_and_chop".equals(parsed.action())) {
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
                return true;
            }
            return false;
        }
        if ("tp_player".equals(parsed.action())) {
            String tpTarget = parsed.arg() == null ? "" : parsed.arg().trim().toLowerCase(Locale.ROOT);
            boolean matchesThisBot = "you".equals(tpTarget) || "yourself".equals(tpTarget)
                    || tpTarget.equals(botId) || tpTarget.equals(displayName);
            if (!matchesThisBot) {
                return false;
            }
            boolean isOwner = manager.canPlayerControlInvite(botId, senderName, server.isDedicatedServer(), false);
            if (!isOwner) {
                companion.sayInChat("only my owner can teleport to me.");
                return false;
            }
            var res = manager.teleportPlayerToCompanion(server, sender, botId);
            if (res.ok()) {
                LOGGER.info("[NaturalChat] teleported {} -> {}", senderName, botId);
                return true;
            }
            companion.sayInChat("couldn't locate me for teleport.");
            return false;
        }
        boolean isOwner = manager.canPlayerControlInvite(botId, senderName, server.isDedicatedServer(), false);
        var result = manager.executeAction(server, botId, parsed.action(), parsed.arg(), isOwner);
        if (result.handled() && result.ok()) {
            LOGGER.info("[NaturalChat] {} -> {} {}", botId, parsed.action(), parsed.arg());
            return true;
        }
        LOGGER.info("[NaturalChat] {} -> {} {} failed ({})", botId, parsed.action(), parsed.arg(), result.message());
        emitFailureFeedback(companion, parsed.action(), parsed.arg(), result.message());
        return false;
    }

    private static Optional<Boolean> tryExecuteCrosshairAction(
            MinecraftServer server,
            CompanionManager manager,
            ServerPlayer sender,
            String senderName,
            String botId,
            CompanionEntity companion,
            String lower
    ) {
        if (lower.matches(".*\\b(?:kill|attack|fight|shoot|hit)\\s+(?:that|this|them)\\b.*")) {
            var targetEnt = LookTargetResolver.raycastEntity(sender, 24.0);
            if (targetEnt.isPresent() && targetEnt.get() instanceof Monster monster) {
                String filter = BuiltInRegistries.ENTITY_TYPE.getKey(monster.getType()).getPath();
                companion.setAttackTargetFilter(filter);
                companion.setMode(com.twilight.bots.companion.CompanionMode.ATTACK);
                companion.notifyStatusChanged();
                return Optional.of(true);
            }
        }

        var lookBlock = LookTargetResolver.raycastBlock(sender, 32.0);
        if (lookBlock.isEmpty() || !(sender.level() instanceof ServerLevel level)) {
            return Optional.empty();
        }
        BlockPos hitPos = lookBlock.get();

        if (lower.matches(".*\\b(?:mine|break|chop|cut|dig)\\s+(?:that|this)(?:\\s+block|\\s+tree|\\s+ore)?\\b.*")) {
            String blockPath = BuiltInRegistries.BLOCK.getKey(level.getBlockState(hitPos).getBlock()).getPath();
            boolean isLog = CompanionGatherGoal.isLogQuery(blockPath);
            companion.clearPendingFollowUps();
            companion.startGatherTask(blockPath, isLog ? 24 : 1, isLog,
                    GatherHint.IN_FRONT_OF_PLAYER, Vec3.atCenterOf(hitPos));
            companion.notifyStatusChanged();
            return Optional.of(true);
        }

        if (lower.matches(".*\\b(?:go\\s+(?:over\\s+)?there|walk\\s+there|move\\s+there|stand\\s+there|guard\\s+(?:that\\s+spot|there))\\b.*")) {
            BlockPos dest = hitPos.above();
            companion.startGotoTask(dest, "crosshair");
            companion.notifyStatusChanged();
            return Optional.of(true);
        }

        if (lower.matches(".*\\b(?:open|check|view|look\\s+in)\\s+(?:that|this)\\s+chest\\b.*")) {
            boolean isOwner = manager.canPlayerControlInvite(botId, senderName, server.isDedicatedServer(), false);
            var res = manager.executeAction(server, botId, "view_chest",
                    "@" + hitPos.getX() + "," + hitPos.getY() + "," + hitPos.getZ(), isOwner);
            return Optional.of(res.ok());
        }

        Matcher buildLook = BUILD_PATTERN.matcher(lower);
        if (buildLook.find() && lower.matches(".*\\b(?:here|there|that\\s+spot)\\b.*")) {
            String shape = buildLook.group(1);
            String dir = buildLook.group(2);
            String num = buildLook.group(3);
            CompanionBuildGoal.BuildBlueprint bp = switch (shape) {
                case "bridge" -> CompanionBuildGoal.BuildBlueprint.BRIDGE;
                case "wall" -> CompanionBuildGoal.BuildBlueprint.WALL;
                case "staircase", "stairs" -> "up".equals(dir)
                        ? CompanionBuildGoal.BuildBlueprint.STAIRCASE_UP
                        : CompanionBuildGoal.BuildBlueprint.STAIRCASE_DOWN;
                default -> CompanionBuildGoal.BuildBlueprint.SHELTER;
            };
            int len = num != null ? Math.max(3, Math.min(20, Integer.parseInt(num))) : 8;
            companion.clearPendingFollowUps();
            companion.startBuildTask(new CompanionBuildGoal.BuildTask(
                    bp, hitPos.above(), sender.getDirection(), len
            ));
            companion.notifyStatusChanged();
            return Optional.of(true);
        }
        return Optional.empty();
    }

    public static Optional<ParsedChatAction> parse(String rawMessage, String senderName) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return Optional.empty();
        }
        String lower = rawMessage.trim().toLowerCase(Locale.ROOT);
        GatherHint hint = detectSpatialHint(lower);

        // 0.0. Player teleport to companion ("tp to madoka", "teleport me to kaoruko", "madoka tp to you")
        Matcher tpPlayerMatcher = TP_PLAYER_PATTERN.matcher(lower);
        if (tpPlayerMatcher.find()) {
            String target = tpPlayerMatcher.group(1).trim().toLowerCase(Locale.ROOT);
            if (!NON_COMPANION_TP_TARGETS.contains(target)) {
                return Optional.of(ParsedChatAction.simple("tp_player", target));
            }
        }

        // 0. Pillar / place blocks under yourself (optionally chained with chopping a tall tree!)
        if (PILLAR_PATTERN.matcher(lower).find()) {
            boolean alsoChopTree = lower.matches(".*\\b(tree|logs?|wood|chop|cut)\\b.*");
            if (alsoChopTree) {
                return Optional.of(new ParsedChatAction("pillar_and_chop", "log 24", true, hint));
            }
            return Optional.of(ParsedChatAction.simple("pillar", "1"));
        }

        // 0a. Behavior toggles ("don't fight mobs", "run from mobs", "stop placing torches")
        if (lower.matches(".*\\b(don['’]?t\\s+fight|stop\\s+fighting|no\\s+fighting|pacifist)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("behavior", "self_defense off"));
        }
        if (lower.matches(".*\\b(run\\s+from\\s+mobs|flee\\s+from\\s+mobs|be\\s+careful\\s+of\\s+mobs)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("behavior", "cowardice on"));
        }
        if (lower.matches(".*\\b(defend\\s+yourself|fight\\s+back|self\\s+defense\\s+on)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("behavior", "self_defense on"));
        }
        if (lower.matches(".*\\b(stop\\s+placing\\s+torches|don['’]?t\\s+place\\s+torches|no\\s+torches)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("behavior", "auto_torch off"));
        }
        if (lower.matches(".*\\b(place\\s+torches\\s+again|auto\\s+torch\\s+on)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("behavior", "auto_torch on"));
        }

        // 0a2. Spatial memory ("remember this is our base", "mark this chest as ores", "go back to base")
        Matcher markChestMatcher = MARK_CHEST_PATTERN.matcher(lower);
        if (markChestMatcher.find()) {
            String chestName = markChestMatcher.group(1).trim();
            if (!isIgnoredDropWord(chestName) && !"chest".equals(chestName)) {
                return Optional.of(ParsedChatAction.simple("setchest", chestName));
            }
        }
        Matcher thisChestMatcher = THIS_IS_CHEST_PATTERN.matcher(lower);
        if (thisChestMatcher.find()) {
            String chestName = thisChestMatcher.group(1).trim();
            if (!isIgnoredDropWord(chestName) && !"chest".equals(chestName)) {
                return Optional.of(ParsedChatAction.simple("setchest", chestName));
            }
        }
        Matcher rememberMatcher = REMEMBER_PLACE_PATTERN.matcher(lower);
        if (rememberMatcher.find()) {
            String place = rememberMatcher.group(1).trim();
            if (!isIgnoredDropWord(place) && !"here".equals(place) && !"spot".equals(place) && !"chest".equals(place)) {
                return Optional.of(ParsedChatAction.simple("remember", place));
            }
        }
        if (lower.matches(".*\\b(go\\s+to\\s+the\\s+surface|dig\\s+to\\s+the\\s+surface|escape\\s+the\\s+cave|get\\s+to\\s+the\\s+surface)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("surface", ""));
        }
        Matcher gotoMatcher = GOTO_PLACE_PATTERN.matcher(lower);
        if (gotoMatcher.find()) {
            String place = gotoMatcher.group(1).trim();
            if (!isIgnoredDropWord(place) && !"sleep".equals(place) && !"bed".equals(place)
                    && !"me".equals(place) && !"work".equals(place)) {
                return Optional.of(ParsedChatAction.simple("goto", place));
            }
        }

        // 0a3. Inspect chest ("what's in the chest", "check the ore chest", "view food chest")
        Matcher viewChestMatcher = VIEW_CHEST_PATTERN.matcher(lower);
        if (viewChestMatcher.find()) {
            String chestLabel = cleanChestTargetToken(viewChestMatcher.group(1));
            return Optional.of(ParsedChatAction.simple("view_chest", chestLabel.isEmpty() ? "" : "@" + chestLabel));
        }

        // 0b. Chest interactions ("take food from the ore chest", "put your logs in the wood chest", "store everything")
        Matcher takeChest = TAKE_CHEST_PATTERN.matcher(lower);
        if (takeChest.find()) {
            String qty = takeChest.group(1);
            String item = takeChest.group(2).trim();
            String chestLabel = cleanChestTargetToken(takeChest.group(3));
            if (!isIgnoredDropWord(item)) {
                int count = (qty != null && qty.matches("\\d+")) ? Integer.parseInt(qty)
                        : ("a".equals(qty) || "an".equals(qty) ? 1 : 64);
                String argOut = item + " " + count + (chestLabel.isEmpty() ? "" : " @" + chestLabel);
                return Optional.of(ParsedChatAction.simple("take", argOut));
            }
        }
        if (lower.contains("chest") || lower.matches(".*\\b(store|deposit|stash)\\b.*")) {
            Matcher storeChest = STORE_CHEST_PATTERN.matcher(lower);
            if (storeChest.find()) {
                String det = storeChest.group(1);
                String item = storeChest.group(2);
                String countStr = storeChest.group(3);
                String chestLabel = cleanChestTargetToken(storeChest.group(4));
                if (chestLabel.isEmpty() && lower.matches(".*\\b(?:in|into)\\s+(?:this|my|our)\\s+chest\\b.*")) {
                    chestLabel = lower.contains("this chest") ? "this" : "my";
                }
                String suffix = chestLabel.isEmpty() ? "" : " @" + chestLabel;
                if ("everything".equals(det) || (det != null && det.startsWith("all") && (item == null || "in".equals(item) || "into".equals(item)))) {
                    return Optional.of(ParsedChatAction.simple("store", "all" + suffix));
                }
                if (item != null && !isIgnoredDropWord(item) && !"chest".equals(item) && !"in".equals(item) && !"into".equals(item)) {
                    int qty = countStr != null ? Integer.parseInt(countStr) : 64;
                    return Optional.of(ParsedChatAction.simple("store", item + " " + qty + suffix));
                }
                if (lower.matches(".*\\b(store|deposit|stash)\\b.*")) {
                    return Optional.of(ParsedChatAction.simple("store", "all" + suffix));
                }
            }
            Matcher storePlace = STORE_PLACE_PATTERN.matcher(lower);
            if (storePlace.find()) {
                String det = storePlace.group(1);
                String item = storePlace.group(2);
                String countStr = storePlace.group(3);
                String placeLabel = cleanChestTargetToken(storePlace.group(4));
                if (!placeLabel.isEmpty()) {
                    String suffix = " @" + placeLabel;
                    if ("everything".equals(det) || item == null || "in".equals(item) || "into".equals(item) || isIgnoredDropWord(item)) {
                        return Optional.of(ParsedChatAction.simple("store", "all" + suffix));
                    }
                    int qty = countStr != null ? Integer.parseInt(countStr) : 64;
                    return Optional.of(ParsedChatAction.simple("store", item + " " + qty + suffix));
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

        // 0d. Digging a tunnel, digging down, or clearing an area ("dig down 5", "dig a tunnel", "clear a 5 x 5 area")
        Matcher digMatcher = DIG_PATTERN.matcher(lower);
        if (digMatcher.find()) {
            if (lower.contains("dig down")) {
                String depthStr = digMatcher.group(1);
                int depth = depthStr != null ? Math.max(2, Math.min(12, Integer.parseInt(depthStr))) : 5;
                return Optional.of(ParsedChatAction.simple("dig", "down " + depth));
            }
            boolean clear = lower.contains("clear");
            if (clear) {
                String d1 = digMatcher.group(2) != null ? digMatcher.group(2) : digMatcher.group(4);
                String d2 = digMatcher.group(3) != null ? digMatcher.group(3) : digMatcher.group(5);
                if (d1 != null && d2 != null) {
                    int len = Math.max(2, Math.min(9, Integer.parseInt(d1)));
                    int wid = Math.max(2, Math.min(9, Integer.parseInt(d2)));
                    return Optional.of(ParsedChatAction.simple("dig", "clear " + len + " " + wid));
                }
                return Optional.of(ParsedChatAction.simple("dig", "clear"));
            }
            Matcher num = NUMBER_PATTERN.matcher(lower);
            int len = num.find() ? Integer.parseInt(num.group(1)) : 6;
            return Optional.of(ParsedChatAction.simple("dig", "tunnel " + len));
        }

        // 0e. Farming, building (.nbt houses + quick shapes), ranching, fishing, sorting, boats, emotes
        if (lower.matches(".*\\b(?:confirm\\s+build|yes\\s+build|go\\s+ahead\\s+and\\s+build|build\\s+it\\s+now|start\\s+building)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("confirm_build", ""));
        }
        if (lower.matches(".*\\bbuild\\s+(?:a\\s+|an\\s+|me\\s+a\\s+)?(?:house|home|building|blueprint)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("list_houses", ""));
        }
        Matcher namedHouse = Pattern.compile(
                "\\bbuild\\s+(?:a\\s+|an\\s+|the\\s+|me\\s+(?:a\\s+)?)?([a-z0-9_\\s-]{3,40})"
        ).matcher(lower);
        if (namedHouse.find()) {
            String candidate = trimTrailingFiller(namedHouse.group(1).trim())
                    .replaceFirst("\\s+(?:here|there)$", "").trim();
            if (!candidate.isEmpty() && !candidate.matches("^(shelter|hut|bridge|wall|staircase|stairs|up).*")) {
                Optional<NbtBlueprint> matchedBp = NbtBlueprintLibrary.findByIdOrName(candidate);
                if (matchedBp.isPresent()) {
                    return Optional.of(ParsedChatAction.simple("build_nbt_preview", matchedBp.get().id()));
                }
            }
        }
        Matcher buildMatcher = BUILD_PATTERN.matcher(lower);
        if (buildMatcher.find()) {
            String shape = buildMatcher.group(1);
            String dir = buildMatcher.group(2);
            String len = buildMatcher.group(3);
            if ("house".equals(shape)) {
                return Optional.of(ParsedChatAction.simple("list_houses", ""));
            }
            if ("cabin".equals(shape)) {
                return Optional.of(ParsedChatAction.simple("build_nbt_preview", "vanilla:taiga_cabin"));
            }
            if ("shelter".equals(shape) || "hut".equals(shape)) {
                return Optional.of(ParsedChatAction.simple("build", "shelter"));
            }
            if ("bridge".equals(shape)) {
                return Optional.of(ParsedChatAction.simple("build", ("bridge " + (len != null ? len : "")).trim()));
            }
            if ("wall".equals(shape)) {
                return Optional.of(ParsedChatAction.simple("build", "wall"));
            }
            String dirWord = "up".equals(dir) ? "up" : "down";
            return Optional.of(ParsedChatAction.simple("build", ("staircase " + dirWord + " " + (len != null ? len : "")).trim()));
        }
        if (lower.matches(".*\\bsort\\s+(?:your\\s+|the\\s+|all\\s+)?(?:chests?|backpack|items|inventory|loot)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("sort", ""));
        }
        if (lower.matches(".*\\bshear(?:\\s+(?:the|all)\\s+sheep)?\\b.*")) {
            return Optional.of(ParsedChatAction.simple("shear", ""));
        }
        Matcher breedMatcher = BREED_PATTERN.matcher(lower);
        if (breedMatcher.find()) {
            String animal = breedMatcher.group(1);
            return Optional.of(ParsedChatAction.simple("breed", animal == null ? "all" : animal.trim()));
        }
        Matcher fishMatcher = FISH_PATTERN.matcher(lower);
        if (fishMatcher.find()) {
            String catches = fishMatcher.group(1);
            return Optional.of(ParsedChatAction.simple("fish", catches != null ? catches : "5"));
        }
        if (lower.matches(".*\\b(?:get\\s+out|leave\\s+the\\s+boat|exit\\s+boat|dismount)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("dismount", ""));
        }
        if (lower.matches(".*\\b(?:get\\s+in|hop\\s+in|board)\\s+(?:the\\s+|my\\s+)?boat\\b.*")) {
            return Optional.of(ParsedChatAction.simple("boat", ""));
        }
        if (lower.matches(".*\\b(?:wave(?:\\s+at\\s+me)?)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("emote", "wave"));
        }
        if (lower.matches(".*\\bnod\\b.*")) {
            return Optional.of(ParsedChatAction.simple("emote", "nod"));
        }

        Matcher farmMatcher = FARM_PATTERN.matcher(lower);
        if (farmMatcher.find()) {
            String crop = farmMatcher.group(1);
            String filter = (crop == null || isIgnoredDropWord(crop) || "crops".equals(crop) || "crop".equals(crop))
                    ? "all"
                    : crop.trim();
            return Optional.of(ParsedChatAction.simple("farm", filter));
        }

        // 1. Give / Drop / Toss items ("give me 1 log", "drop them", "drop 3 logs", "give me your logs", "drop all")
        if (DROP_PRONOUN_PATTERN.matcher(lower).find()) {
            return Optional.of(ParsedChatAction.simple("drop", "__recent__ 64"));
        }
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

        // 5. Craft item ("craft a wooden sword", "make me one torch now", "craft 4 torches", "make a crafting table")
        Matcher craftMatcher = CRAFT_PATTERN.matcher(lower);
        if (craftMatcher.find()) {
            String rawQty = craftMatcher.group(1);
            String target = trimTrailingFiller(craftMatcher.group(2).trim());
            int count = parseCountWord(rawQty, 1);
            if (target.length() >= 3 && !target.equals("sense")) {
                String normalizedItem = BasicCrafter.normalizeCraftTarget(target);
                String craftArg = count > 1 ? normalizedItem + " " + count : normalizedItem;
                return Optional.of(ParsedChatAction.simple("craft", craftArg));
            }
        }

        // 6. Movement & survival orders
        if (lower.matches(".*\\b(stop\\s+progressing|stop\\s+auto\\s+progress|progress\\s+off)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("progress", "off"));
        }
        if (lower.matches(".*\\b(progress\\s+on(?:\\s+your\\s+own)?|work\\s+on\\s+your\\s+own|grind\\s+on\\s+your\\s+own|level\\s+up|auto\\s+progress|help\\s+each\\s+other)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("progress", "on"));
        }
        if (lower.matches(".*\\b(follow\\s+me|follow)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("follow", senderName));
        }
        if (lower.matches(".*\\b(come\\s+here|come\\s+to\\s+me|get\\s+over\\s+here)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("come", senderName));
        }
        if (lower.matches(".*\\b(guard\\s+me|protect\\s+me|guard)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("guard", senderName));
        }
        if (lower.matches(".*\\b(kill\\s+mobs|fight\\s+mobs|attack\\s+mobs|shoot\\s+mobs|kill\\s+monsters|fight\\s+monsters)\\b.*")) {
            return Optional.of(ParsedChatAction.simple("attack", ""));
        }
        Matcher attackSpecific = Pattern.compile("\\b(?:kill|attack|fight|shoot)\\s+(?:that\\s+|the\\s+|a\\s+)?(zombie|skeleton|creeper|spider|enderman|witch|pillager|slime|phantom|drowned|husk|stray)\\b").matcher(lower);
        if (attackSpecific.find()) {
            return Optional.of(ParsedChatAction.simple("attack", attackSpecific.group(1)));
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
        String cleaned = raw == null ? "" : raw.trim();
        for (int i = 0; i < 3; i++) {
            String next = cleaned.replaceAll(
                    "\\s+(please|now|right|for|me|tahucchi|waguri|madoka|too|quickly|fast)$", ""
            ).trim();
            if (next.equals(cleaned)) {
                break;
            }
            cleaned = next;
        }
        return cleaned;
    }

    private static int parseCountWord(String raw, int defaultValue) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        String w = raw.trim().toLowerCase(Locale.ROOT);
        if (w.matches("\\d+")) {
            return Math.max(1, Math.min(16, Integer.parseInt(w)));
        }
        return switch (w) {
            case "a", "an", "the", "one" -> 1;
            case "two" -> 2;
            case "three" -> 3;
            case "four", "some" -> 4;
            case "five" -> 5;
            case "six" -> 6;
            case "seven" -> 7;
            case "eight" -> 8;
            case "nine" -> 9;
            case "ten" -> 10;
            default -> defaultValue;
        };
    }

    private static String cleanChestTargetToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String t = raw.trim().toLowerCase(Locale.ROOT);
        if ("the".equals(t) || "a".equals(t) || "an".equals(t) || "nearest".equals(t)
                || "closest".equals(t) || "in".equals(t) || "into".equals(t) || "chest".equals(t)) {
            return "";
        }
        return t;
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
