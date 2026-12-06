package com.twilight.bots.companion;

import com.twilight.bots.companion.survival.BasicCrafter;
import com.twilight.bots.companion.survival.CompanionChestGoal;
import com.twilight.bots.companion.survival.CompanionDigGoal;
import com.twilight.bots.companion.survival.CompanionGatherGoal;
import com.twilight.bots.companion.survival.CompanionSmeltGoal;
import com.twilight.bots.companion.survival.LiveRecipeResolver;
import com.twilight.bots.companion.survival.MovementAssist;
import com.twilight.bots.config.BotProfile;
import com.twilight.bots.config.TwilightConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Manages active in-world CompanionEntity instances keyed by bot_id (Tahucchi, Waguri, Madoka, etc.)
 * and executes all Stage 2 & Stage 3 movement, pose, inventory, combat, and survival actions.
 */
public final class CompanionManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionManager.class);

    private final Map<String, CompanionEntity> activeCompanions = new ConcurrentHashMap<>();
    private final Set<String> invitedBots = ConcurrentHashMap.newKeySet();
    private final Map<String, BlockPos> lastDeathPositions = new ConcurrentHashMap<>();
    private final Map<String, Long> pendingRespawns = new ConcurrentHashMap<>();
    private volatile TwilightConfig config;
    private volatile Consumer<CompanionEntity> lowHealthListener;
    private volatile Consumer<CompanionEntity> joinListener;
    private volatile Consumer<String> leaveListener;
    private volatile Consumer<CompanionEntity> statusSyncListener;

    public CompanionManager(TwilightConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
    }

    public void setConfig(TwilightConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
    }

    public void setLowHealthListener(Consumer<CompanionEntity> lowHealthListener) {
        this.lowHealthListener = lowHealthListener;
        for (CompanionEntity entity : activeCompanions.values()) {
            entity.setLowHealthListener(lowHealthListener);
        }
    }

    public void setJoinListener(Consumer<CompanionEntity> joinListener) {
        this.joinListener = joinListener;
    }

    public void setLeaveListener(Consumer<String> leaveListener) {
        this.leaveListener = leaveListener;
    }

    public void setStatusSyncListener(Consumer<CompanionEntity> statusSyncListener) {
        this.statusSyncListener = statusSyncListener;
        for (CompanionEntity entity : activeCompanions.values()) {
            entity.setStatusChangeListener(statusSyncListener);
        }
    }

    public boolean isInviteOnly(String rawBotId) {
        return config.findBot(normalizeId(rawBotId))
                .map(BotProfile::isInviteOnly)
                .orElse(false);
    }

    public boolean canPlayerControlInvite(String rawBotId, String playerName, boolean isDedicatedServer, boolean isConsole) {
        if (isConsole) {
            return true;
        }
        Optional<BotProfile> botOpt = config.findBot(normalizeId(rawBotId));
        if (botOpt.isEmpty()) {
            return !isDedicatedServer;
        }
        BotProfile bot = botOpt.get();
        if (bot.hasOwner()) {
            return bot.isOwner(playerName);
        }
        // On Singleplayer/LAN, if no explicit owner is configured yet, allow the local player.
        return !isDedicatedServer;
    }

    public String getRequiredOwnerName(String rawBotId) {
        return config.findBot(normalizeId(rawBotId))
                .map(BotProfile::getOwner)
                .filter(owner -> !owner.isBlank())
                .orElse("the bot owner");
    }

    public Optional<CompanionEntity> getCompanion(String rawBotId) {
        return getCompanion(null, rawBotId);
    }

    public Optional<CompanionEntity> getCompanion(MinecraftServer server, String rawBotId) {
        String botId = normalizeId(rawBotId);
        CompanionEntity entity = activeCompanions.get(botId);
        if (entity != null && entity.isAlive() && !entity.isRemoved()) {
            return Optional.of(entity);
        }
        activeCompanions.remove(botId);
        if (server != null) {
            return reattachFromLoadedLevels(server, botId);
        }
        return Optional.empty();
    }

    /**
     * Called on ServerEntityEvents.ENTITY_LOAD so companions loaded from chunks are
     * immediately re-attached if invited, or discarded cleanly if left over uninvited.
     */
    public void onEntityLoaded(CompanionEntity entity) {
        if (entity == null || entity.isRemoved()) {
            return;
        }
        String botId = normalizeId(entity.getBotId());
        if (isInviteOnly(botId) && !invitedBots.contains(botId)) {
            LOGGER.info("Removing leftover uninvited companion '{}' loaded from chunk.", botId);
            entity.discard();
            return;
        }
        CompanionEntity existing = activeCompanions.get(botId);
        if (existing != null && existing != entity && existing.isAlive() && !existing.isRemoved()) {
            LOGGER.info("Removing duplicate companion '{}' loaded from chunk.", botId);
            entity.discard();
            return;
        }
        attachEntity(botId, entity);
    }

    private Optional<CompanionEntity> reattachFromLoadedLevels(MinecraftServer server, String botId) {
        CompanionEntity found = null;
        for (ServerLevel level : server.getAllLevels()) {
            List<? extends CompanionEntity> matches = level.getEntities(
                    CompanionRegistry.COMPANION,
                    e -> e.isAlive() && !e.isRemoved() && botId.equals(normalizeId(e.getBotId()))
            );
            for (CompanionEntity candidate : matches) {
                if (found == null) {
                    found = candidate;
                } else {
                    candidate.discard();
                }
            }
        }
        if (found != null) {
            attachEntity(botId, found);
            return Optional.of(found);
        }
        return Optional.empty();
    }

    private void attachEntity(String botId, CompanionEntity companion) {
        companion.setLowHealthListener(lowHealthListener);
        companion.setStatusChangeListener(statusSyncListener);
        companion.setDeathListener((dead, pos) -> {
            String deadId = normalizeId(dead.getBotId());
            lastDeathPositions.put(deadId, pos);
            activeCompanions.remove(deadId);
            if (invitedBots.contains(deadId)) {
                pendingRespawns.put(deadId, System.currentTimeMillis() + 3_000L);
                dead.sayInChat("died... respawning in 3s.");
            }
        });
        activeCompanions.put(botId, companion);
    }

    /**
     * Respawns invited companions cleanly 3 seconds after death (preserving lastDeathPos for /recover).
     */
    public void tickPendingRespawns(MinecraftServer server) {
        if (server == null || pendingRespawns.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> entry : pendingRespawns.entrySet()) {
            String botId = entry.getKey();
            if (now < entry.getValue()) {
                continue;
            }
            if (pendingRespawns.remove(botId) == null) {
                continue;
            }
            if (!invitedBots.contains(botId)) {
                continue;
            }
            spawn(server, botId, null).ifPresent(respawned -> respawned.sayInChat("respawned."));
        }
    }

    /**
     * Advances 0-token multi-step queued plans (`chain`) whenever a companion finishes its current step.
     */
    public void tickQueuedSteps(MinecraftServer server) {
        if (server == null) {
            return;
        }
        for (Map.Entry<String, CompanionEntity> entry : getActiveCompanions().entrySet()) {
            String botId = entry.getKey();
            CompanionEntity companion = entry.getValue();
            if (companion.hasQueuedSteps() && !companion.isBusyWithTask()) {
                CompanionEntity.QueuedStep next = companion.pollNextQueuedStep();
                if (next != null) {
                    ActionResult res = executeAction(server, botId, next.action(), next.arg(), true);
                    if (!res.ok()) {
                        companion.clearStepQueue();
                        companion.recordActionResult("chain stopped at " + next.action() + ": " + res.message());
                    }
                }
            }
        }
    }

    public Map<String, CompanionEntity> getActiveCompanions() {
        activeCompanions.entrySet().removeIf(entry -> !entry.getValue().isAlive() || entry.getValue().isRemoved());
        return Collections.unmodifiableMap(activeCompanions);
    }

    public Map<String, Object> buildAllStatuses() {
        Map<String, Object> statuses = new LinkedHashMap<>();
        for (Map.Entry<String, CompanionEntity> entry : getActiveCompanions().entrySet()) {
            statuses.put(entry.getKey(), entry.getValue().toStatusMap());
        }
        return statuses;
    }

    public Optional<CompanionEntity> spawn(MinecraftServer server, String rawBotId, Vec3 explicitPos) {
        if (server == null) {
            return Optional.empty();
        }
        String botId = normalizeId(rawBotId);
        invitedBots.add(botId);

        Optional<CompanionEntity> existing = getCompanion(server, botId);
        if (existing.isPresent()) {
            CompanionEntity current = existing.get();
            if (explicitPos != null) {
                current.teleportTo(explicitPos.x, explicitPos.y, explicitPos.z);
            }
            return existing;
        }

        BotProfile profile = config.findBot(botId)
                .orElse(new BotProfile(botId, botId, "", "", "", true, false));

        ServerLevel targetLevel = server.overworld();
        if (targetLevel == null) {
            return Optional.empty();
        }

        Vec3 spawnPos = explicitPos;
        if (spawnPos == null) {
            ServerPlayer anchorPlayer = findPreferredPlayer(server, profile.getOwner());
            if (anchorPlayer != null && anchorPlayer.level() instanceof ServerLevel playerLevel) {
                targetLevel = playerLevel;
                spawnPos = anchorPlayer.position().add(1.5, 0.0, 1.5);
            } else {
                BlockPos worldSpawn = targetLevel.getRespawnData().pos();
                spawnPos = Vec3.atBottomCenterOf(worldSpawn);
            }
        }

        CompanionEntity companion = CompanionRegistry.COMPANION.create(targetLevel, EntitySpawnReason.COMMAND);
        if (companion == null) {
            return Optional.empty();
        }

        companion.setPos(spawnPos.x, spawnPos.y, spawnPos.z);
        companion.configureIdentity(profile.getBotId(), profile.getDisplayName(), profile.getOwner());
        companion.setMode(CompanionMode.ROAM);
        attachEntity(botId, companion);

        BlockPos previousDeath = lastDeathPositions.get(botId);
        if (previousDeath != null) {
            companion.setLastDeathPos(previousDeath);
        }

        if (!targetLevel.addFreshEntity(companion)) {
            activeCompanions.remove(botId);
            LOGGER.warn("Failed to add CompanionEntity '{}' to world.", botId);
            return Optional.empty();
        }

        LOGGER.info("Spawned companion '{}' ({}) at ({}, {}, {})",
                botId, profile.getDisplayName(),
                Math.round(spawnPos.x), Math.round(spawnPos.y), Math.round(spawnPos.z));
        if (joinListener != null) {
            joinListener.accept(companion);
        }
        return Optional.of(companion);
    }

    public boolean despawn(String rawBotId) {
        return despawn(null, rawBotId);
    }

    public boolean despawn(MinecraftServer server, String rawBotId) {
        String botId = normalizeId(rawBotId);
        boolean wasInvited = invitedBots.remove(botId);
        boolean hadPendingRespawn = pendingRespawns.remove(botId) != null;
        boolean removedAny = false;

        CompanionEntity tracked = activeCompanions.remove(botId);
        if (tracked != null) {
            if (!tracked.isRemoved()) {
                tracked.remove(Entity.RemovalReason.DISCARDED);
            }
            removedAny = true;
        }

        // Sweep all loaded levels so NO orphan/reloaded companion copy can survive Dismiss!
        if (server != null) {
            for (ServerLevel level : server.getAllLevels()) {
                List<? extends CompanionEntity> orphans = level.getEntities(
                        CompanionRegistry.COMPANION,
                        e -> !e.isRemoved() && botId.equals(normalizeId(e.getBotId()))
                );
                for (CompanionEntity orphan : orphans) {
                    orphan.remove(Entity.RemovalReason.DISCARDED);
                    removedAny = true;
                }
            }
        }

        if (removedAny || wasInvited || hadPendingRespawn) {
            LOGGER.info("Despawned companion '{}'.", botId);
            if (leaveListener != null) {
                leaveListener.accept(botId);
            }
            return true;
        }
        return false;
    }

    public void despawnAll() {
        despawnAll(null);
    }

    public void despawnAll(MinecraftServer server) {
        Set<String> allKnown = ConcurrentHashMap.newKeySet();
        allKnown.addAll(activeCompanions.keySet());
        allKnown.addAll(invitedBots);
        allKnown.addAll(pendingRespawns.keySet());
        for (String botId : allKnown) {
            despawn(server, botId);
        }
        invitedBots.clear();
        pendingRespawns.clear();
        activeCompanions.clear();
        if (server != null) {
            for (ServerLevel level : server.getAllLevels()) {
                List<? extends CompanionEntity> remaining = level.getEntities(
                        CompanionRegistry.COMPANION,
                        e -> !e.isRemoved()
                );
                for (CompanionEntity entity : remaining) {
                    entity.remove(Entity.RemovalReason.DISCARDED);
                }
            }
        }
    }

    public void autoJoinConfiguredBots(MinecraftServer server) {
        if (server == null) {
            return;
        }
        for (BotProfile bot : config.getEnabledBots()) {
            if (bot.isAutoJoin() && !bot.isInviteOnly() && getCompanion(bot.getBotId()).isEmpty()) {
                spawn(server, bot.getBotId(), null);
            }
        }
    }

    public ActionResult executeAction(MinecraftServer server, String rawBotId, String rawAction, String rawArg) {
        return executeAction(server, rawBotId, rawAction, rawArg, false);
    }

    public ActionResult executeAction(
            MinecraftServer server,
            String rawBotId,
            String rawAction,
            String rawArg,
            boolean ownerAuthorized
    ) {
        String botId = normalizeId(rawBotId);
        String action = rawAction == null ? "" : rawAction.trim().toLowerCase();
        String arg = rawArg == null ? "" : rawArg.trim();

        return switch (action) {
            case "join", "spawn", "connect", "invite" -> {
                if (isInviteOnly(botId) && !ownerAuthorized) {
                    yield ActionResult.failure("invite_required");
                }
                Optional<CompanionEntity> spawned = spawn(server, botId, null);
                yield spawned
                        .map(entity -> ActionResult.success("spawned", entity.toStatusMap()))
                        .orElseGet(() -> ActionResult.failure("failed_to_spawn"));
            }
            case "leave", "despawn", "disconnect", "quit", "dismiss" -> {
                if (isInviteOnly(botId) && !ownerAuthorized) {
                    yield ActionResult.failure("owner_only");
                }
                boolean removed = despawn(server, botId);
                yield ActionResult.success(removed ? "despawned" : "not_spawned", Map.of("bot_id", botId));
            }
            case "roam", "free", "wander", "auto" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setMode(CompanionMode.ROAM);
                return ActionResult.success("roaming", companion.toStatusMap());
            });
            case "follow" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setTargetPlayerName(arg);
                companion.setMode(CompanionMode.FOLLOW);
                return ActionResult.success("following", companion.toStatusMap());
            });
            case "guard" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setTargetPlayerName(arg);
                companion.setAttackTargetFilter("");
                companion.setMode(CompanionMode.GUARD);
                return ActionResult.success("guarding", companion.toStatusMap());
            });
            case "attack", "fight" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setAttackTargetFilter(arg);
                companion.setMode(CompanionMode.ATTACK);
                return ActionResult.success("attacking", companion.toStatusMap());
            });
            case "come", "here" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setTargetPlayerName(arg);
                companion.setMode(CompanionMode.COME);
                return ActionResult.success("coming", companion.toStatusMap());
            });
            case "stay", "stop", "idle" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setMode(CompanionMode.STAY);
                return ActionResult.success("staying", companion.toStatusMap());
            });
            case "sit" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setMode(CompanionMode.SIT);
                return ActionResult.success("sitting", companion.toStatusMap());
            });
            case "stand", "wake" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (companion.isSleeping()) {
                    companion.stopSleeping();
                }
                companion.setMode(CompanionMode.STAY);
                return ActionResult.success("awake", companion.toStatusMap());
            });
            case "sleep" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setMode(CompanionMode.SLEEP);
                return ActionResult.success("seeking_bed", companion.toStatusMap());
            });
            case "look_at", "look" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setLookTargetName(arg);
                return ActionResult.success("looking", companion.toStatusMap());
            });
            case "jump" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.triggerJump();
                return ActionResult.success("jumped", companion.toStatusMap());
            });
            case "eat", "feed" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                boolean ate = companion.eatFromBackpack();
                return ActionResult.success(ate ? "ate_food" : "no_food_in_backpack", companion.toStatusMap());
            });
            case "armor", "equip" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                int equipped = companion.equipBestGear();
                return ActionResult.success("equipped_gear", Map.of(
                        "bot_id", botId,
                        "equipped_slots", equipped,
                        "status", companion.toStatusMap()
                ));
            });
            case "unarmor" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.unequipArmorToBackpack();
                return ActionResult.success("unarmored", companion.toStatusMap());
            });
            case "mine", "gather" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                MineRequest mineReq = parseMineArg(arg);
                String normalizedBlock = CompanionGatherGoal.normalizeBlockQuery(mineReq.blockQuery());
                if (normalizedBlock.isEmpty()) {
                    return ActionResult.failure("invalid_or_missing_block_name");
                }
                companion.startGatherTask(normalizedBlock, mineReq.count());
                return ActionResult.success("mining", Map.of(
                        "bot_id", botId,
                        "block", normalizedBlock,
                        "count", mineReq.count()
                ));
            });
            case "craft" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                MineRequest craftReq = parseMineArg(arg.isBlank() ? "" : arg);
                if (craftReq.blockQuery().isEmpty()) {
                    return ActionResult.failure("missing_item_name");
                }
                int count = arg.trim().contains(" ") ? craftReq.count() : 1;
                String itemName = BasicCrafter.normalizeCraftTarget(craftReq.blockQuery());
                Optional<LiveRecipeResolver.ResolvedRecipe> recipeOpt =
                        LiveRecipeResolver.findBestRecipe(server, companion, itemName);
                if (recipeOpt.isEmpty()) {
                    return ActionResult.failure("unknown_recipe");
                }
                LiveRecipeResolver.ResolvedRecipe recipe = recipeOpt.get();
                companion.startCraftTask(recipe.outputId(), count);
                return ActionResult.success(
                        recipe.requiresCraftingTable() ? "crafting_at_table" : "crafting",
                        Map.of(
                                "bot_id", botId,
                                "item", recipe.outputId(),
                                "count", count,
                                "recipe", recipe.toInfoMap()
                        )
                );
            });
            case "recipe" -> {
                if (arg.isBlank()) {
                    yield ActionResult.failure("missing_item_name");
                }
                CompanionEntity active = getCompanion(server, botId).orElse(null);
                Optional<LiveRecipeResolver.ResolvedRecipe> recipeOpt =
                        LiveRecipeResolver.findBestRecipe(server, active, arg);
                if (recipeOpt.isEmpty()) {
                    yield ActionResult.failure("unknown_recipe");
                }
                yield ActionResult.success("recipe_found", Map.of(
                        "bot_id", botId,
                        "recipe", recipeOpt.get().toInfoMap()
                ));
            }
            case "place" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (!(companion.level() instanceof ServerLevel level)) {
                    return ActionResult.failure("no_server_level");
                }
                if (arg.isBlank()) {
                    return ActionResult.failure("missing_block_name");
                }
                MineRequest placeReq = parsePlaceArg(arg);
                List<BlockPos> placed = BasicCrafter.placeBlocksNearSelf(
                        level, companion, placeReq.blockQuery(), placeReq.count()
                );
                if (placed.isEmpty()) {
                    return ActionResult.failure("cannot_place_block");
                }
                BlockPos first = placed.getFirst();
                return ActionResult.success("placed", Map.of(
                        "bot_id", botId,
                        "block", BasicCrafter.normalizeCraftTarget(placeReq.blockQuery()),
                        "count", placed.size(),
                        "x", first.getX(),
                        "y", first.getY(),
                        "z", first.getZ()
                ));
            });
            case "pillar", "build_up" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (!(companion.level() instanceof ServerLevel level)) {
                    return ActionResult.failure("no_server_level");
                }
                int steps = 1;
                if (!arg.isBlank() && isInteger(arg.trim())) {
                    steps = Math.max(1, Math.min(4, Integer.parseInt(arg.trim())));
                }
                int built = 0;
                for (int i = 0; i < steps; i++) {
                    if (!MovementAssist.tryPillarUp(level, companion)) {
                        break;
                    }
                    built++;
                }
                if (built <= 0) {
                    return ActionResult.failure("cannot_pillar_up");
                }
                companion.notifyStatusChanged();
                return ActionResult.success("pillared", Map.of(
                        "bot_id", botId,
                        "steps", built,
                        "y", companion.blockPosition().getY()
                ));
            });
            case "hunt" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setMode(CompanionMode.HUNT);
                return ActionResult.success("hunting", companion.toStatusMap());
            });
            case "store", "deposit" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                DropRequest req = parseDropArg(arg.isBlank() ? "all" : arg);
                companion.startChestTask(CompanionChestGoal.Operation.STORE, req.itemQuery(), req.count());
                return ActionResult.success("storing_in_chest", Map.of(
                        "bot_id", botId,
                        "item", req.itemQuery(),
                        "count", req.count()
                ));
            });
            case "take", "grab" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                DropRequest req = parseDropArg(arg.isBlank() ? "all" : arg);
                companion.startChestTask(CompanionChestGoal.Operation.TAKE, req.itemQuery(), req.count());
                return ActionResult.success("taking_from_chest", Map.of(
                        "bot_id", botId,
                        "item", req.itemQuery(),
                        "count", req.count()
                ));
            });
            case "view_chest", "chest" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.startChestTask(CompanionChestGoal.Operation.VIEW, "", 0);
                return ActionResult.success("viewing_chest", Map.of("bot_id", botId));
            });
            case "remember", "mark" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String placeName = CompanionEntity.normalizePlaceName(arg.isBlank() ? "base" : arg);
                if (placeName.isEmpty()) {
                    return ActionResult.failure("missing_place_name");
                }
                BlockPos here = companion.blockPosition();
                companion.rememberPlace(placeName, here);
                companion.recordActionResult("remembered " + placeName + " at " + here.getX() + "," + here.getY() + "," + here.getZ());
                return ActionResult.success("remembered_place", Map.of(
                        "bot_id", botId,
                        "place", placeName,
                        "x", here.getX(),
                        "y", here.getY(),
                        "z", here.getZ()
                ));
            });
            case "goto" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (arg.isBlank()) {
                    return ActionResult.failure("missing_destination");
                }
                String[] parts = arg.trim().split("\\s+");
                if (parts.length >= 3 && isInteger(parts[0]) && isInteger(parts[1]) && isInteger(parts[2])) {
                    BlockPos coords = new BlockPos(
                            Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])
                    );
                    companion.startGotoTask(coords, parts[0] + "," + parts[1] + "," + parts[2]);
                    return ActionResult.success("going_to", Map.of(
                            "bot_id", botId, "x", coords.getX(), "y", coords.getY(), "z", coords.getZ()
                    ));
                }
                String placeName = CompanionEntity.normalizePlaceName(arg);
                Optional<BlockPos> saved = companion.recallPlace(placeName);
                if (saved.isEmpty()) {
                    companion.sayInChat("don't remember a place called " + arg.trim() + ".");
                    return ActionResult.failure("unknown_place");
                }
                BlockPos dest = saved.get();
                companion.startGotoTask(dest, placeName);
                return ActionResult.success("going_to", Map.of(
                        "bot_id", botId, "place", placeName,
                        "x", dest.getX(), "y", dest.getY(), "z", dest.getZ()
                ));
            });
            case "behavior", "mode_flag" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String[] parts = arg.trim().split("\\s+");
                if (parts.length < 2) {
                    return ActionResult.failure("usage_behavior_flag_on_off");
                }
                boolean enabled = parts[1].equalsIgnoreCase("on") || parts[1].equalsIgnoreCase("true") || parts[1].equals("1");
                String updated = companion.getBehaviors().setFlag(parts[0], enabled);
                if (updated == null) {
                    return ActionResult.failure("unknown_behavior_flag");
                }
                companion.recordActionResult("behavior " + updated + "=" + (enabled ? "on" : "off"));
                return ActionResult.success("behavior_updated", Map.of(
                        "bot_id", botId, "flag", updated, "enabled", enabled
                ));
            });
            case "surface" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.startDigTask(CompanionDigGoal.DigStyle.SURFACE, companion.getDirection(), 10, 1);
                return ActionResult.success("surfacing", Map.of("bot_id", botId));
            });
            case "chain" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (arg.isBlank()) {
                    return ActionResult.failure("empty_chain");
                }
                List<CompanionEntity.QueuedStep> steps = new ArrayList<>();
                for (String rawStep : arg.split(";")) {
                    String trimmed = rawStep.trim();
                    if (trimmed.isEmpty()) continue;
                    String[] pair = trimmed.split("\\s+", 2);
                    String stepAction = pair[0].toLowerCase();
                    if ("chain".equals(stepAction)) continue; // prevent recursive chains
                    steps.add(new CompanionEntity.QueuedStep(stepAction, pair.length > 1 ? pair[1].trim() : ""));
                }
                if (steps.isEmpty()) {
                    return ActionResult.failure("empty_chain");
                }
                CompanionEntity.QueuedStep first = steps.removeFirst();
                companion.enqueueSteps(steps);
                return executeAction(server, botId, first.action(), first.arg(), ownerAuthorized);
            });
            case "smelt", "cook" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                DropRequest req = parseDropArg(arg.isBlank() ? "any" : arg);
                String target = CompanionSmeltGoal.normalizeSmeltQuery(req.itemQuery());
                int count = req.count() == Integer.MAX_VALUE ? 16 : req.count();
                companion.startSmeltTask(target, count);
                return ActionResult.success("smelting", Map.of(
                        "bot_id", botId,
                        "item", target,
                        "count", count
                ));
            });
            case "dig", "tunnel", "clear" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String lowerArg = arg == null ? "" : arg.trim().toLowerCase();
                CompanionDigGoal.DigStyle style;
                if ("clear".equals(action) || lowerArg.contains("clear") || lowerArg.contains("area")) {
                    style = CompanionDigGoal.DigStyle.CLEAR;
                } else if (lowerArg.contains("down")) {
                    style = CompanionDigGoal.DigStyle.DOWN;
                } else if (lowerArg.contains("surface") || lowerArg.contains("up")) {
                    style = CompanionDigGoal.DigStyle.SURFACE;
                } else {
                    style = CompanionDigGoal.DigStyle.TUNNEL;
                }
                int length = style == CompanionDigGoal.DigStyle.CLEAR ? 3 : 6;
                int width = 3;
                List<Integer> nums = new ArrayList<>();
                for (String token : lowerArg.split("\\s+")) {
                    if (isInteger(token)) {
                        nums.add(Integer.parseInt(token));
                    }
                }
                if (!nums.isEmpty()) {
                    length = Math.max(2, Math.min(12, nums.getFirst()));
                    width = nums.size() >= 2 ? Math.max(2, Math.min(9, nums.get(1))) : length;
                }
                ServerPlayer owner = findPreferredPlayer(server, companion.getOwnerName());
                Direction dir = owner != null ? owner.getDirection() : companion.getDirection();
                companion.startDigTask(style, dir, length, width);
                return ActionResult.success("digging", Map.of(
                        "bot_id", botId,
                        "style", style.name().toLowerCase(),
                        "length", length
                ));
            });
            case "farm", "harvest" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String crop = (arg == null || arg.isBlank()) ? "all" : arg.trim().toLowerCase();
                companion.startFarmTask(crop, 24);
                return ActionResult.success("farming", Map.of(
                        "bot_id", botId,
                        "crop", crop
                ));
            });
            case "recover" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                BlockPos deathPos = companion.getLastDeathPos();
                if (deathPos == null) {
                    deathPos = lastDeathPositions.get(botId);
                    if (deathPos != null) {
                        companion.setLastDeathPos(deathPos);
                    }
                }
                if (deathPos == null) {
                    return ActionResult.failure("no_recorded_death_location");
                }
                companion.setMode(CompanionMode.RECOVER);
                return ActionResult.success("recovering_items", Map.of(
                        "bot_id", botId,
                        "x", deathPos.getX(),
                        "y", deathPos.getY(),
                        "z", deathPos.getZ()
                ));
            });
            case "inventory", "inv" -> withCompanion(server, botId, ownerAuthorized, companion ->
                    ActionResult.success("inventory", Map.of(
                            "bot_id", botId,
                            "inventory", companion.getBackpack().summarize(),
                            "total_items", companion.getBackpack().getTotalItemCount()
                    ))
            );
            case "drop", "give" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (!(companion.level() instanceof ServerLevel level)) {
                    return ActionResult.failure("no_server_level");
                }
                DropRequest drop = parseDropArg(arg);
                ServerPlayer owner = findPreferredPlayer(server, companion.getOwnerName());
                Vec3 toward = owner != null ? owner.position() : null;
                int dropped = companion.dropItemsToward(level, drop.itemQuery(), drop.count(), toward);
                if (dropped <= 0) {
                    return ActionResult.failure("no_matching_items_to_drop");
                }
                return ActionResult.success("dropped", Map.of(
                        "bot_id", botId,
                        "query", drop.itemQuery(),
                        "dropped_count", dropped
                ));
            });
            default -> ActionResult.unhandled();
        };
    }

    private ActionResult withCompanion(
            MinecraftServer server,
            String botId,
            boolean ownerAuthorized,
            java.util.function.Function<CompanionEntity, ActionResult> handler
    ) {
        Optional<CompanionEntity> companion = getCompanion(server, botId);
        if (companion.isEmpty()) {
            // If the owner invited this bot earlier (e.g., chunk unloaded after player respawn),
            // allow re-spawning near the owner cleanly instead of failing with invite_required!
            boolean allowedToSpawn = !isInviteOnly(botId) || ownerAuthorized || invitedBots.contains(botId);
            if (!allowedToSpawn) {
                return ActionResult.failure("invite_required");
            }
            companion = spawn(server, botId, null);
        }
        return companion
                .map(handler)
                .orElseGet(() -> ActionResult.failure("companion_unavailable"));
    }

    private static ServerPlayer findPreferredPlayer(MinecraftServer server, String ownerName) {
        if (ownerName != null && !ownerName.isBlank()) {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (player.getName().getString().equalsIgnoreCase(ownerName)) {
                    return player;
                }
            }
        }
        return server.getPlayerList().getPlayers().stream().findFirst().orElse(null);
    }

    private static String normalizeId(String rawBotId) {
        return (rawBotId == null || rawBotId.isBlank()) ? "default" : rawBotId.trim().toLowerCase();
    }

    public record DropRequest(String itemQuery, int count) {
    }

    public record MineRequest(String blockQuery, int count) {
    }

    public static DropRequest parseDropArg(String rawArg) {
        if (rawArg == null || rawArg.isBlank()) {
            return new DropRequest("all", Integer.MAX_VALUE);
        }
        String[] parts = rawArg.trim().split("\\s+");
        String query = parts[0];
        int count = Integer.MAX_VALUE;
        if (parts.length >= 2) {
            try {
                // Support both "drop log 1" and "drop 1 log"
                if (isInteger(parts[0]) && !isInteger(parts[1])) {
                    count = Math.max(1, Integer.parseInt(parts[0]));
                    query = parts[1];
                } else {
                    count = Math.max(1, Integer.parseInt(parts[1]));
                }
            } catch (NumberFormatException ignored) {
                count = Integer.MAX_VALUE;
            }
        }
        return new DropRequest(query, count);
    }

    public static MineRequest parsePlaceArg(String rawArg) {
        if (rawArg == null || rawArg.isBlank()) {
            return new MineRequest("", 1);
        }
        String[] parts = rawArg.trim().split("\\s+");
        String block = parts[0];
        int count = 1;
        if (parts.length >= 2) {
            try {
                if (isInteger(parts[0]) && !isInteger(parts[1])) {
                    count = Math.max(1, Math.min(16, Integer.parseInt(parts[0])));
                    block = parts[1];
                } else {
                    count = Math.max(1, Math.min(16, Integer.parseInt(parts[1])));
                }
            } catch (NumberFormatException ignored) {
                count = 1;
            }
        }
        return new MineRequest(block, count);
    }

    public static MineRequest parseMineArg(String rawArg) {
        if (rawArg == null || rawArg.isBlank()) {
            return new MineRequest("", 0);
        }
        String[] parts = rawArg.trim().split("\\s+");
        String block = parts[0];
        int count = 4;
        if (parts.length >= 2) {
            try {
                // Support both "mine oak_log 8" and "mine 8 oak_log"
                if (isInteger(parts[0]) && !isInteger(parts[1])) {
                    count = Math.max(1, Math.min(64, Integer.parseInt(parts[0])));
                    block = parts[1];
                } else {
                    count = Math.max(1, Math.min(64, Integer.parseInt(parts[1])));
                }
            } catch (NumberFormatException ignored) {
                count = 4;
            }
        }
        return new MineRequest(block, count);
    }

    private static boolean isInteger(String value) {
        try {
            Integer.parseInt(value);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
