package com.twilight.bots.companion;

import com.twilight.bots.companion.survival.AutonomousRoutineGoal;
import com.twilight.bots.companion.survival.BasicCrafter;
import com.twilight.bots.companion.survival.BuildMaterialPlanner;
import com.twilight.bots.companion.survival.CompanionBuildGoal;
import com.twilight.bots.companion.survival.CompanionChestGoal;
import com.twilight.bots.companion.survival.CompanionDigGoal;
import com.twilight.bots.companion.survival.CompanionGatherGoal;
import com.twilight.bots.companion.survival.CompanionProgressPlanner;
import com.twilight.bots.companion.survival.CompanionRanchGoal;
import com.twilight.bots.companion.survival.CompanionSmeltGoal;
import com.twilight.bots.companion.survival.EquipmentSelector;
import com.twilight.bots.companion.survival.LiveRecipeResolver;
import com.twilight.bots.companion.survival.MovementAssist;
import com.twilight.bots.companion.survival.NbtBlueprint;
import com.twilight.bots.companion.survival.NbtBlueprintLibrary;
import com.twilight.bots.companion.survival.WorldScanner;
import com.twilight.bots.config.BotProfile;
import com.twilight.bots.config.TwilightConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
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
    private int periodicSaveTicks = 0;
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
            boolean willRespawn = invitedBots.contains(deadId);
            if (dead.level() instanceof ServerLevel deadLevel) {
                CompanionPlayerStateStore.savePostDeath(deadLevel.getServer(), dead, pos, willRespawn);
            }
            if (willRespawn) {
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
            spawnInternal(server, botId, null, false, true)
                    .ifPresent(respawned -> respawned.sayInChat("respawned."));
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
        CompanionProgressPlanner.tickAll(server, this, getActiveCompanions().values());
        tickCrossDimensionFollow(server);
        periodicSaveTicks++;
        if (periodicSaveTicks >= 15) {
            periodicSaveTicks = 0;
            saveAllActive(server, true);
        }
    }

    private void tickCrossDimensionFollow(MinecraftServer server) {
        for (Map.Entry<String, CompanionEntity> entry : new ArrayList<>(getActiveCompanions().entrySet())) {
            String botId = entry.getKey();
            CompanionEntity companion = entry.getValue();
            CompanionMode mode = companion.getMode();
            if (mode != CompanionMode.FOLLOW && mode != CompanionMode.GUARD && mode != CompanionMode.COME) {
                continue;
            }
            String preferred = companion.getTargetPlayerName();
            ServerPlayer target = (preferred != null && !preferred.isBlank())
                    ? findPlayerByName(server, preferred)
                    : findPreferredPlayer(server, companion.getOwnerName());
            if (target == null || target.isSpectator() || !target.isAlive()) {
                continue;
            }
            if (!(target.level() instanceof ServerLevel targetLevel) || targetLevel == companion.level()) {
                continue;
            }
            transferCompanionToLevel(server, botId, companion, targetLevel, target.blockPosition());
        }
    }

    private void transferCompanionToLevel(
            MinecraftServer server,
            String botId,
            CompanionEntity oldCompanion,
            ServerLevel targetLevel,
            BlockPos anchorPos
    ) {
        if (server == null || oldCompanion == null || targetLevel == null || oldCompanion.isRemoved()) {
            return;
        }
        CompoundTag snapshot = oldCompanion.exportSnapshotTag(server.registryAccess());
        CompanionMode savedMode = oldCompanion.getMode();
        String savedTargetPlayer = oldCompanion.getTargetPlayerName();
        String savedOwner = oldCompanion.getOwnerName();
        String savedLastResult = oldCompanion.getLastActionResult();
        BlockPos savedDeathPos = oldCompanion.getLastDeathPos();
        Component customName = oldCompanion.getCustomName();

        BlockPos safePos = findSafePortalArrivalPos(targetLevel, anchorPos);
        CompanionEntity next = CompanionRegistry.COMPANION.create(targetLevel, EntitySpawnReason.COMMAND);
        if (next == null) {
            return;
        }
        next.setPos(safePos.getX() + 0.5, safePos.getY(), safePos.getZ() + 0.5);
        next.importSnapshotTag(snapshot, server.registryAccess(), true);
        next.configureIdentity(botId, customName != null ? customName.getString() : botId, savedOwner);
        next.setTargetPlayerName(savedTargetPlayer);
        next.setMode(savedMode);
        if (savedDeathPos != null) {
            next.setLastDeathPos(savedDeathPos);
        }
        if (savedLastResult != null && !savedLastResult.isBlank()) {
            next.recordActionResult(savedLastResult);
        }

        if (oldCompanion.isPassenger()) {
            oldCompanion.stopRiding();
        }
        oldCompanion.remove(Entity.RemovalReason.DISCARDED);
        attachEntity(botId, next);
        if (!targetLevel.addFreshEntity(next)) {
            activeCompanions.remove(botId);
            return;
        }
        EquipmentSelector.ensureGoldArmorInNether(next);
        next.playSound(SoundEvents.PORTAL_TRAVEL, 0.7F, 1.0F);
        next.recordReflex("crossed portal");
        CompanionPlayerStateStore.saveCompanion(server, next, true);
    }

    private static BlockPos findSafePortalArrivalPos(ServerLevel level, BlockPos anchor) {
        for (int r = 1; r <= 3; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    for (int dy = -1; dy <= 2; dy++) {
                        BlockPos pos = anchor.offset(dx, dy, dz);
                        if (level.getBlockState(pos).canBeReplaced()
                                && level.getBlockState(pos.above()).canBeReplaced()
                                && level.getFluidState(pos).isEmpty()
                                && !level.getBlockState(pos.below()).getCollisionShape(level, pos.below()).isEmpty()
                                && level.getFluidState(pos.below()).isEmpty()) {
                            return pos;
                        }
                    }
                }
            }
        }
        return anchor;
    }

    private static ServerPlayer findPlayerByName(MinecraftServer server, String playerName) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.getName().getString().equalsIgnoreCase(playerName)) {
                return player;
            }
        }
        return null;
    }

    /**
     * Flushes all active companion inventories, gear, HP/hunger, waypoints, and progression to disk.
     */
    public void saveAllActive(MinecraftServer server, boolean wasActive) {
        if (server == null) {
            return;
        }
        for (CompanionEntity companion : getActiveCompanions().values()) {
            CompanionPlayerStateStore.saveCompanion(server, companion, wasActive);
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
        return spawnInternal(server, rawBotId, explicitPos, false, false);
    }

    /**
     * Rejoins a companion at her previously saved world coordinates & dimension (if valid),
     * restoring full inventory, armor, health, hunger, waypoints, and autonomous progression.
     */
    public Optional<CompanionEntity> spawnRestoringSavedWorldPosition(MinecraftServer server, String rawBotId) {
        return spawnInternal(server, rawBotId, null, true, false);
    }

    /**
     * Teleports a player cleanly (even across dimensions) directly to the companion's exact
     * live location, or to her saved world coordinates if currently unloaded/offline.
     */
    public ActionResult teleportPlayerToCompanion(MinecraftServer server, ServerPlayer player, String rawBotId) {
        if (server == null || player == null) {
            return ActionResult.failure("player_required");
        }
        String botId = normalizeId(rawBotId);
        Optional<CompanionEntity> live = getCompanion(server, botId);
        if (live.isPresent()) {
            CompanionEntity companion = live.get();
            if (companion.level() instanceof ServerLevel targetLevel) {
                player.teleportTo(
                        targetLevel,
                        companion.getX(),
                        companion.getY(),
                        companion.getZ(),
                        java.util.Set.of(),
                        player.getYRot(),
                        player.getXRot(),
                        true
                );
                return ActionResult.success("teleported", Map.of(
                        "bot_id", botId,
                        "x", Math.round(companion.getX()),
                        "y", Math.round(companion.getY()),
                        "z", Math.round(companion.getZ())
                ));
            }
        }
        Optional<CompanionPlayerStateStore.SavedCompanionState> savedOpt =
                CompanionPlayerStateStore.loadCompanion(server, botId);
        if (savedOpt.isPresent() && savedOpt.get().hasPosition()) {
            var saved = savedOpt.get();
            ServerLevel fallback = player.level() instanceof ServerLevel sl ? sl : server.overworld();
            ServerLevel targetLevel = CompanionPlayerStateStore.resolveTargetLevel(server, saved.dimensionId(), fallback);
            if (targetLevel != null && CompanionPlayerStateStore.isUsableSavedPosition(targetLevel, saved.x(), saved.y(), saved.z())) {
                player.teleportTo(
                        targetLevel,
                        saved.x(),
                        saved.y(),
                        saved.z(),
                        java.util.Set.of(),
                        player.getYRot(),
                        player.getXRot(),
                        true
                );
                return ActionResult.success("teleported_to_saved_spot", Map.of(
                        "bot_id", botId,
                        "x", Math.round(saved.x()),
                        "y", Math.round(saved.y()),
                        "z", Math.round(saved.z())
                ));
            }
        }
        return ActionResult.failure("companion_not_found");
    }

    private Optional<CompanionEntity> spawnInternal(
            MinecraftServer server,
            String rawBotId,
            Vec3 explicitPos,
            boolean useSavedPositionIfAvailable,
            boolean isPostDeathRespawn
    ) {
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
            CompanionPlayerStateStore.saveCompanion(server, current, true);
            return existing;
        }

        BotProfile profile = config.findBot(botId)
                .orElse(new BotProfile(botId, botId, "", "", "", true, false));

        ServerLevel targetLevel = server.overworld();
        if (targetLevel == null) {
            return Optional.empty();
        }

        Optional<CompanionPlayerStateStore.SavedCompanionState> savedOpt =
                CompanionPlayerStateStore.loadCompanion(server, botId);

        Vec3 spawnPos = explicitPos;
        if (spawnPos == null && useSavedPositionIfAvailable && savedOpt.isPresent()) {
            CompanionPlayerStateStore.SavedCompanionState saved = savedOpt.get();
            ServerLevel savedLevel = CompanionPlayerStateStore.resolveTargetLevel(server, saved.dimensionId(), targetLevel);
            if (saved.hasPosition() && CompanionPlayerStateStore.isUsableSavedPosition(savedLevel, saved.x(), saved.y(), saved.z())) {
                targetLevel = savedLevel;
                spawnPos = saved.positionVec();
            }
        }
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

        boolean restoredSavedState = false;
        if (savedOpt.isPresent()) {
            CompanionPlayerStateStore.SavedCompanionState saved = savedOpt.get();
            boolean keepItems = !isPostDeathRespawn && !saved.postDeathPending();
            if (saved.entityTag() != null) {
                companion.importSnapshotTag(saved.entityTag(), server.registryAccess(), keepItems);
                companion.setPos(spawnPos.x, spawnPos.y, spawnPos.z);
                if (useSavedPositionIfAvailable && saved.hasPosition()) {
                    companion.setYRot(saved.yRot());
                    companion.setXRot(saved.xRot());
                }
                restoredSavedState = true;
            }
            if (saved.lastDeathPos() != null) {
                lastDeathPositions.putIfAbsent(botId, saved.lastDeathPos());
                companion.setLastDeathPos(saved.lastDeathPos());
            }
            String safeName = (profile.getDisplayName() == null || profile.getDisplayName().isBlank())
                    ? profile.getBotId()
                    : profile.getDisplayName().trim();
            companion.setCustomName(net.minecraft.network.chat.Component.literal(safeName));
            companion.setCustomNameVisible(true);
            if (companion.getOwnerName().isBlank() && profile.getOwner() != null && !profile.getOwner().isBlank()) {
                companion.configureIdentity(profile.getBotId(), safeName, profile.getOwner());
            }
        }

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

        CompanionPlayerStateStore.saveCompanion(server, companion, true);
        if (!isPostDeathRespawn && !restoredSavedState) {
            companion.triggerEmote("wave");
        }
        LOGGER.info("Spawned companion '{}' ({}) at ({}, {}, {}) restored={}",
                botId, profile.getDisplayName(),
                Math.round(spawnPos.x), Math.round(spawnPos.y), Math.round(spawnPos.z),
                restoredSavedState);
        if (joinListener != null) {
            joinListener.accept(companion);
        }
        return Optional.of(companion);
    }

    public boolean despawn(String rawBotId) {
        return despawn(null, rawBotId);
    }

    public boolean despawn(MinecraftServer server, String rawBotId) {
        return despawnInternal(server, rawBotId, false);
    }

    /**
     * Despawns a companion while preserving persistent playerdata on disk.
     *
     * @param keepActiveOnRejoin true on server/world shutdown so companions rejoin automatically next time,
     *                           false on explicit user Dismiss so they stay dismissed until invited again.
     */
    private boolean despawnInternal(MinecraftServer server, String rawBotId, boolean keepActiveOnRejoin) {
        String botId = normalizeId(rawBotId);
        boolean wasInvited = invitedBots.remove(botId);
        boolean hadPendingRespawn = pendingRespawns.remove(botId) != null;
        boolean removedAny = false;
        boolean savedEntitySnapshot = false;

        CompanionEntity tracked = activeCompanions.remove(botId);
        if (tracked != null) {
            if (server != null && tracked.isAlive() && !tracked.isDeadOrDying()) {
                CompanionPlayerStateStore.saveCompanion(server, tracked, keepActiveOnRejoin);
                savedEntitySnapshot = true;
            }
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
                    if (!savedEntitySnapshot && orphan.isAlive() && !orphan.isDeadOrDying()) {
                        CompanionPlayerStateStore.saveCompanion(server, orphan, keepActiveOnRejoin);
                        savedEntitySnapshot = true;
                    }
                    orphan.remove(Entity.RemovalReason.DISCARDED);
                    removedAny = true;
                }
            }
            if (!savedEntitySnapshot) {
                CompanionPlayerStateStore.markActiveFlag(server, botId, keepActiveOnRejoin);
            }
        }

        if (removedAny || wasInvited || hadPendingRespawn) {
            LOGGER.info("Despawned companion '{}' (keepActiveOnRejoin={}).", botId, keepActiveOnRejoin);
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
        despawnAllInternal(server, false);
    }

    /**
     * Called on world/server stopping: persists every active companion with WasActive=true so they
     * automatically pick up right where they left off (same inventory, gear, stats, position) on rejoin.
     */
    public void saveAndDespawnOnShutdown(MinecraftServer server) {
        despawnAllInternal(server, true);
    }

    private void despawnAllInternal(MinecraftServer server, boolean keepActiveOnRejoin) {
        Set<String> allKnown = ConcurrentHashMap.newKeySet();
        allKnown.addAll(activeCompanions.keySet());
        allKnown.addAll(invitedBots);
        allKnown.addAll(pendingRespawns.keySet());
        for (String botId : allKnown) {
            despawnInternal(server, botId, keepActiveOnRejoin);
        }
        invitedBots.clear();
        pendingRespawns.clear();
        CompanionProgressPlanner.clearState();
        WorldScanner.clearCache();
        activeCompanions.clear();
        if (server != null) {
            for (ServerLevel level : server.getAllLevels()) {
                List<? extends CompanionEntity> remaining = level.getEntities(
                        CompanionRegistry.COMPANION,
                        e -> !e.isRemoved()
                );
                for (CompanionEntity entity : remaining) {
                    String remId = normalizeId(entity.getBotId());
                    if (entity.isAlive() && !entity.isDeadOrDying()) {
                        CompanionPlayerStateStore.saveCompanion(server, entity, keepActiveOnRejoin);
                    } else {
                        CompanionPlayerStateStore.markActiveFlag(server, remId, keepActiveOnRejoin);
                    }
                    entity.remove(Entity.RemovalReason.DISCARDED);
                }
            }
        }
    }

    /**
     * Determines whether an undismissed saved companion may be auto-restored when a player joins.
     * Enforces owner-only control when {@code inviteOnly} is enabled.
     */
    public static boolean canRestoreSavedBotForPlayer(
            BotProfile bot, String joiningPlayerName, boolean isDedicatedServer
    ) {
        if (bot == null) {
            return false;
        }
        if (!bot.isInviteOnly()) {
            return true;
        }
        if (bot.hasOwner()) {
            return joiningPlayerName != null && bot.isOwner(joiningPlayerName);
        }
        return !isDedicatedServer;
    }

    public void autoJoinConfiguredBots(MinecraftServer server) {
        autoJoinConfiguredBots(server, null);
    }

    public void autoJoinConfiguredBots(MinecraftServer server, String joiningPlayerName) {
        if (server == null) {
            return;
        }
        for (BotProfile bot : config.getEnabledBots()) {
            String botId = normalizeId(bot.getBotId());
            if (getCompanion(server, botId).isPresent()) {
                continue;
            }
            Optional<CompanionPlayerStateStore.SavedCompanionState> savedOpt =
                    CompanionPlayerStateStore.loadCompanion(server, botId);
            if (savedOpt.isPresent()) {
                if (savedOpt.get().wasActive()
                        && canRestoreSavedBotForPlayer(bot, joiningPlayerName, server.isDedicatedServer())) {
                    spawnRestoringSavedWorldPosition(server, botId);
                }
            } else if (bot.isAutoJoin() && !bot.isInviteOnly()) {
                spawn(server, botId, null);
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
                companion.setAutoProgress(false);
                companion.setTargetPlayerName(arg);
                companion.setMode(CompanionMode.FOLLOW);
                return ActionResult.success("following", companion.toStatusMap());
            });
            case "guard" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setAutoProgress(false);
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
                companion.setAutoProgress(false);
                companion.setTargetPlayerName(arg);
                companion.setMode(CompanionMode.COME);
                return ActionResult.success("coming", companion.toStatusMap());
            });
            case "stay", "stop", "idle" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setAutoProgress(false);
                companion.setMode(CompanionMode.STAY);
                return ActionResult.success("staying", companion.toStatusMap());
            });
            case "sit" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.setAutoProgress(false);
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
                companion.setAutoProgress(false);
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
                if (companion.level() instanceof ServerLevel level) {
                    boolean animalNearby = AutonomousRoutineGoal.findNearestFoodAnimal(level, companion, 16.0) != null;
                    if (!animalNearby) {
                        if (!companion.onGround()) {
                            return ActionResult.failure("hunt_not_on_ground");
                        }
                        int y = companion.blockPosition().getY();
                        if (y < 52 && !level.canSeeSky(companion.blockPosition())) {
                            ServerPlayer owner = findPreferredPlayer(server, companion.getOwnerName());
                            Direction dir = owner != null ? owner.getDirection() : companion.getDirection();
                            companion.startDigTask(CompanionDigGoal.DigStyle.SURFACE, dir, 32, 1);
                            companion.enqueueSteps(List.of(new CompanionEntity.QueuedStep("hunt", "")));
                            companion.sayInChat("underground at Y=" + y + ", heading to surface to hunt!");
                            return ActionResult.success("surfacing_to_hunt", companion.toStatusMap());
                        }
                    }
                }
                companion.setMode(CompanionMode.HUNT);
                return ActionResult.success("hunting", companion.toStatusMap());
            });
            case "store", "deposit" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                ChestRequest req = parseChestArg(arg);
                BlockPos fixed = resolveExplicitChestTarget(server, companion, req.targetChest());
                companion.startChestTask(
                        CompanionChestGoal.Operation.STORE, req.itemQuery(), req.count(),
                        fixed != null ? "" : req.targetChest(), fixed
                );
                return ActionResult.success("storing_in_chest", Map.of(
                        "bot_id", botId,
                        "item", req.itemQuery(),
                        "count", req.count(),
                        "chest", req.targetChest()
                ));
            });
            case "take", "grab" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                ChestRequest req = parseChestArg(arg);
                BlockPos fixed = resolveExplicitChestTarget(server, companion, req.targetChest());
                companion.startChestTask(
                        CompanionChestGoal.Operation.TAKE, req.itemQuery(), req.count(),
                        fixed != null ? "" : req.targetChest(), fixed
                );
                return ActionResult.success("taking_from_chest", Map.of(
                        "bot_id", botId,
                        "item", req.itemQuery(),
                        "count", req.count(),
                        "chest", req.targetChest()
                ));
            });
            case "view_chest", "chest" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String label = (arg == null) ? "" : arg.trim().replaceFirst("^@", "");
                BlockPos fixed = resolveExplicitChestTarget(server, companion, label);
                companion.startChestTask(
                        CompanionChestGoal.Operation.VIEW, "", 0,
                        fixed != null ? "" : label, fixed
                );
                return ActionResult.success("viewing_chest", Map.of("bot_id", botId, "chest", label));
            });
            case "setchest", "mark_chest", "save_chest" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (!(companion.level() instanceof ServerLevel level)) {
                    return ActionResult.failure("no_server_level");
                }
                String chestLabel = CompanionEntity.normalizePlaceName(arg.isBlank() ? "base" : arg);
                if (chestLabel.isEmpty()) {
                    chestLabel = "base";
                }
                ServerPlayer owner = findPreferredPlayer(server, companion.getOwnerName());
                BlockPos anchor = (owner != null && owner.level() == level) ? owner.blockPosition() : companion.blockPosition();
                BlockPos foundChest = CompanionChestGoal.findNearestStorage(level, anchor, 8, 4);
                if (foundChest == null) {
                    foundChest = CompanionChestGoal.findNearestStorage(level, companion.blockPosition(), 10, 4);
                }
                if (foundChest == null) {
                    companion.sayInChat("no chest nearby to mark as " + chestLabel + ".");
                    return ActionResult.failure("no_chest_nearby");
                }
                String cleanKey = chestLabel.endsWith("_chest")
                        ? chestLabel.substring(0, chestLabel.length() - 6)
                        : chestLabel;
                if (!cleanKey.isEmpty()) {
                    companion.rememberPlace(cleanKey, foundChest);
                    companion.rememberPlace(cleanKey + "_chest", foundChest);
                } else {
                    companion.rememberPlace(chestLabel, foundChest);
                }
                String recordKey = cleanKey.isEmpty() ? chestLabel : cleanKey;
                companion.recordActionResult("marked chest '" + recordKey + "' at " + foundChest.getX() + "," + foundChest.getY() + "," + foundChest.getZ());
                companion.sayInChat("marked chest '" + recordKey + "' at " + foundChest.getX() + ", " + foundChest.getY() + ", " + foundChest.getZ() + ".");
                return ActionResult.success("marked_chest", Map.of(
                        "bot_id", botId,
                        "chest", recordKey,
                        "x", foundChest.getX(),
                        "y", foundChest.getY(),
                        "z", foundChest.getZ()
                ));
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
                if ("auto_progress".equals(updated)) {
                    companion.setAutoProgress(enabled);
                }
                companion.recordActionResult("behavior " + updated + "=" + (enabled ? "on" : "off"));
                return ActionResult.success("behavior_updated", Map.of(
                        "bot_id", botId, "flag", updated, "enabled", enabled
                ));
            });
            case "progress", "auto_progress", "autoprogress" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String cleanArg = arg == null ? "" : arg.trim().toLowerCase();
                boolean nextState;
                if (cleanArg.equals("off") || cleanArg.equals("false") || cleanArg.equals("stop") || cleanArg.equals("0")) {
                    nextState = false;
                } else if (cleanArg.equals("on") || cleanArg.equals("true") || cleanArg.equals("start") || cleanArg.equals("1")) {
                    nextState = true;
                } else {
                    nextState = !companion.isAutoProgress();
                }
                companion.setAutoProgress(nextState);
                if (nextState) {
                    if (companion.getMode() == CompanionMode.SIT || companion.getMode() == CompanionMode.STAY
                            || companion.getMode() == CompanionMode.IDLE || companion.getMode() == CompanionMode.FOLLOW) {
                        companion.setMode(CompanionMode.ROAM);
                    }
                    companion.recordActionResult(getActiveCompanions().size() > 1
                            ? "auto-progress ON (companions helping each other)"
                            : "auto-progress ON");
                } else {
                    companion.recordActionResult("auto-progress OFF");
                }
                return ActionResult.success(nextState ? "auto_progress_on" : "auto_progress_off", companion.toStatusMap());
            });
            case "surface" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                int steps = isInteger(arg) ? Math.max(12, Math.min(48, Integer.parseInt(arg.trim()))) : 32;
                companion.startDigTask(CompanionDigGoal.DigStyle.SURFACE, companion.getDirection(), steps, 1);
                return ActionResult.success("surfacing", Map.of("bot_id", botId, "steps", steps));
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
            case "list_houses", "housing" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                List<NbtBlueprint> all = NbtBlueprintLibrary.listAll();
                StringBuilder names = new StringBuilder();
                int shown = 0;
                for (NbtBlueprint bp : all) {
                    if (shown >= 6) {
                        names.append(", ...");
                        break;
                    }
                    if (shown > 0) names.append(", ");
                    names.append(bp.displayName());
                    shown++;
                }
                companion.sayInChat("which house? (" + names + ") — or press G -> Housing to inspect ingredients & .nbt files!");
                return ActionResult.success("listed_houses", Map.of("bot_id", botId, "count", all.size()));
            });
            case "build_nbt_preview", "preview_house" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                Optional<NbtBlueprint> bpOpt = NbtBlueprintLibrary.findByIdOrName(arg);
                if (bpOpt.isEmpty()) {
                    companion.sayInChat("couldn't find house '" + arg + "'. press G -> Housing to browse available .nbt houses.");
                    return ActionResult.failure("unknown_blueprint");
                }
                NbtBlueprint bp = bpOpt.get();
                ServerPlayer owner = findPreferredPlayer(server, companion.getOwnerName());
                BlockPos origin = companion.blockPosition().relative(owner != null ? owner.getDirection() : companion.getDirection(), 2);
                Direction facing = owner != null ? owner.getDirection() : companion.getDirection();
                var report = BuildMaterialPlanner.analyze(bp, companion.getSyncedInventoryCounts());
                companion.setPendingBuild(bp.id(), origin, facing);
                companion.recordActionResult("preview " + bp.displayName());
                companion.sayInChat(report.formatChatSummary(bp.displayName()) + " — say 'confirm build' to start!");
                return ActionResult.success("preview_ready", Map.of(
                        "bot_id", botId,
                        "blueprint", bp.id(),
                        "total_required", report.totalRequired(),
                        "total_have", report.totalHave(),
                        "total_missing", report.totalMissing()
                ));
            });
            case "confirm_build" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                Optional<CompanionEntity.PendingBuildConfirmation> pending = companion.getPendingBuild();
                if (pending.isEmpty()) {
                    companion.sayInChat("no house pending confirmation — ask me to 'build <house>' or press G -> Housing.");
                    return ActionResult.failure("no_pending_build");
                }
                var conf = pending.get();
                companion.clearPendingBuild();
                Optional<NbtBlueprint> bpOpt = NbtBlueprintLibrary.findByIdOrName(conf.blueprintId());
                if (bpOpt.isEmpty()) {
                    return ActionResult.failure("unknown_blueprint");
                }
                return startNbtBuildWithAutoPrep(server, botId, ownerAuthorized, companion, bpOpt.get(), conf.origin(), conf.facing());
            });
            case "build_nbt" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (arg == null || arg.isBlank()) {
                    return executeAction(server, botId, "list_houses", "", ownerAuthorized);
                }
                String[] parts = arg.trim().split("\\s+");
                Optional<NbtBlueprint> bpOpt = NbtBlueprintLibrary.findByIdOrName(parts[0]);
                if (bpOpt.isEmpty()) {
                    companion.sayInChat("unknown house blueprint '" + parts[0] + "'.");
                    return ActionResult.failure("unknown_blueprint");
                }
                ServerPlayer owner = findPreferredPlayer(server, companion.getOwnerName());
                Direction facing = owner != null ? owner.getDirection() : companion.getDirection();
                BlockPos origin = companion.blockPosition().relative(facing, 2);
                if (parts.length >= 4 && isInteger(parts[1]) && isInteger(parts[2]) && isInteger(parts[3])) {
                    origin = new BlockPos(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                    if (parts.length >= 5) {
                        Direction parsedDir = Direction.byName(parts[4].toLowerCase());
                        if (parsedDir != null && parsedDir.getAxis().isHorizontal()) {
                            facing = parsedDir;
                        }
                    }
                }
                return startNbtBuildWithAutoPrep(server, botId, ownerAuthorized, companion, bpOpt.get(), origin, facing);
            });
            case "build_nbt_ready" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String[] parts = arg == null ? new String[0] : arg.trim().split("\\s+");
                if (parts.length < 1) {
                    return ActionResult.failure("missing_blueprint");
                }
                Optional<NbtBlueprint> bpOpt = NbtBlueprintLibrary.findByIdOrName(parts[0]);
                if (bpOpt.isEmpty()) {
                    return ActionResult.failure("unknown_blueprint");
                }
                Direction facing = companion.getDirection();
                BlockPos origin = companion.blockPosition().relative(facing, 2);
                if (parts.length >= 4 && isInteger(parts[1]) && isInteger(parts[2]) && isInteger(parts[3])) {
                    origin = new BlockPos(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                    if (parts.length >= 5) {
                        Direction d = Direction.byName(parts[4].toLowerCase());
                        if (d != null && d.getAxis().isHorizontal()) {
                            facing = d;
                        }
                    }
                }
                companion.startBuildTask(new CompanionBuildGoal.BuildTask(bpOpt.get(), origin, facing));
                companion.notifyStatusChanged();
                return ActionResult.success("building_nbt", Map.of("bot_id", botId, "blueprint", bpOpt.get().id()));
            });
            case "build", "shelter", "bridge", "staircase", "stairs", "wall" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String lowerArg = (arg == null ? "" : arg.trim().toLowerCase());
                String combined = ("build".equals(action) ? lowerArg : (action + " " + lowerArg)).trim();
                CompanionBuildGoal.BuildBlueprint blueprint;
                if (combined.contains("bridge")) {
                    blueprint = CompanionBuildGoal.BuildBlueprint.BRIDGE;
                } else if (combined.contains("wall")) {
                    blueprint = CompanionBuildGoal.BuildBlueprint.WALL;
                } else if (combined.contains("stair") && combined.contains("up")) {
                    blueprint = CompanionBuildGoal.BuildBlueprint.STAIRCASE_UP;
                } else if (combined.contains("stair")) {
                    blueprint = CompanionBuildGoal.BuildBlueprint.STAIRCASE_DOWN;
                } else {
                    blueprint = CompanionBuildGoal.BuildBlueprint.SHELTER;
                }
                int length = 8;
                for (String tok : combined.split("\\s+")) {
                    if (isInteger(tok)) {
                        length = Math.max(3, Math.min(20, Integer.parseInt(tok)));
                        break;
                    }
                }
                ServerPlayer owner = findPreferredPlayer(server, companion.getOwnerName());
                BlockPos origin = companion.blockPosition();
                Direction facing = owner != null ? owner.getDirection() : companion.getDirection();
                if (blueprint == CompanionBuildGoal.BuildBlueprint.BRIDGE && owner != null && owner.level() == companion.level()) {
                    origin = owner.blockPosition();
                }
                companion.clearPendingFollowUps();
                companion.startBuildTask(new CompanionBuildGoal.BuildTask(blueprint, origin, facing, length));
                companion.notifyStatusChanged();
                return ActionResult.success("building", Map.of(
                        "bot_id", botId,
                        "blueprint", blueprint.name().toLowerCase(),
                        "length", length
                ));
            });
            case "breed" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String filter = (arg == null || arg.isBlank()) ? "all" : arg.trim().toLowerCase();
                companion.clearPendingFollowUps();
                companion.startRanchTask(CompanionRanchGoal.Operation.BREED, filter, 12);
                companion.notifyStatusChanged();
                return ActionResult.success("breeding", Map.of("bot_id", botId, "animal", filter));
            });
            case "shear" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                companion.clearPendingFollowUps();
                companion.startRanchTask(CompanionRanchGoal.Operation.SHEAR, "sheep", 12);
                companion.notifyStatusChanged();
                return ActionResult.success("shearing", Map.of("bot_id", botId));
            });
            case "fish" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                int catches = isInteger(arg) ? Math.max(1, Math.min(20, Integer.parseInt(arg.trim()))) : 5;
                companion.clearPendingFollowUps();
                companion.startFishTask(catches);
                companion.notifyStatusChanged();
                return ActionResult.success("fishing", Map.of("bot_id", botId, "catches", catches));
            });
            case "sort", "sort_chests" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (!(companion.level() instanceof ServerLevel)) {
                    return ActionResult.failure("no_server_level");
                }
                List<CompanionEntity.QueuedStep> sortSteps = new ArrayList<>();
                for (String cat : List.of("ores", "wood", "food", "stone", "gear", "misc", "base", "storage")) {
                    if (companion.recallPlace(cat).isPresent() || companion.recallPlace(cat + "_chest").isPresent()) {
                        sortSteps.add(new CompanionEntity.QueuedStep("sort_single", cat));
                    }
                }
                if (sortSteps.isEmpty()) {
                    companion.sayInChat("mark chests first (stand near a chest and say 'mark this chest as ores/wood/food').");
                    return ActionResult.failure("no_labeled_chests");
                }
                CompanionEntity.QueuedStep first = sortSteps.removeFirst();
                companion.enqueueSteps(sortSteps);
                return executeAction(server, botId, first.action(), first.arg(), ownerAuthorized);
            });
            case "sort_single" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String cat = CompanionEntity.normalizePlaceName(arg.isBlank() ? "misc" : arg);
                companion.startChestTask(CompanionChestGoal.Operation.SORT, cat, 64, cat, null);
                return ActionResult.success("sorting_chest", Map.of("bot_id", botId, "category", cat));
            });
            case "emote", "wave", "nod", "crouch" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                String type = "emote".equals(action) ? (arg.isBlank() ? "wave" : arg) : action;
                companion.triggerEmote(type);
                return ActionResult.success("emote_" + type.toLowerCase(), Map.of("bot_id", botId, "emote", type));
            });
            case "boat" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (!(companion.level() instanceof ServerLevel level)) {
                    return ActionResult.failure("no_server_level");
                }
                AbstractBoat boat = level.getEntitiesOfClass(
                        AbstractBoat.class,
                        companion.getBoundingBox().inflate(10.0),
                        b -> b.isAlive() && b.getPassengers().size() < 2
                ).stream().findFirst().orElse(null);
                if (boat == null || !companion.startRiding(boat)) {
                    companion.sayInChat("no boat nearby to hop into.");
                    return ActionResult.failure("no_boat_nearby");
                }
                companion.recordReflex("boarded boat");
                return ActionResult.success("boarded_boat", Map.of("bot_id", botId));
            });
            case "dismount" -> withCompanion(server, botId, ownerAuthorized, companion -> {
                if (companion.isPassenger()) {
                    companion.stopRiding();
                }
                return ActionResult.success("dismounted", Map.of("bot_id", botId));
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

    private ActionResult startNbtBuildWithAutoPrep(
            MinecraftServer server,
            String botId,
            boolean ownerAuthorized,
            CompanionEntity companion,
            NbtBlueprint blueprint,
            BlockPos origin,
            Direction facing
    ) {
        companion.clearPendingFollowUps();
        companion.clearPendingBuild();
        var report = BuildMaterialPlanner.analyze(blueprint, companion.getSyncedInventoryCounts());
        companion.sayInChat(report.formatChatSummary(blueprint.displayName()));

        if (report.isReady()) {
            companion.startBuildTask(new CompanionBuildGoal.BuildTask(blueprint, origin, facing));
            companion.notifyStatusChanged();
            return ActionResult.success("building_nbt", Map.of("bot_id", botId, "blueprint", blueprint.id()));
        }

        List<CompanionEntity.QueuedStep> steps = BuildMaterialPlanner.planPrepSteps(blueprint, report, origin, facing);
        if (steps.size() <= 1) {
            companion.startBuildTask(new CompanionBuildGoal.BuildTask(blueprint, origin, facing));
            companion.notifyStatusChanged();
            return ActionResult.success("building_nbt", Map.of("bot_id", botId, "blueprint", blueprint.id()));
        }

        CompanionEntity.QueuedStep first = steps.removeFirst();
        companion.enqueueSteps(steps);
        companion.recordActionResult("prepping " + blueprint.displayName());
        return executeAction(server, botId, first.action(), first.arg(), ownerAuthorized);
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

    private String normalizeId(String rawBotId) {
        String norm = (rawBotId == null || rawBotId.isBlank()) ? "default" : rawBotId.trim().toLowerCase();
        return config.findBot(norm).map(BotProfile::getBotId).orElse(norm);
    }

    public record DropRequest(String itemQuery, int count) {
    }

    public record ChestRequest(String itemQuery, int count, String targetChest) {
    }

    public record MineRequest(String blockQuery, int count) {
    }

    public static ChestRequest parseChestArg(String rawArg) {
        if (rawArg == null || rawArg.isBlank()) {
            return new ChestRequest("all", Integer.MAX_VALUE, "");
        }
        String working = rawArg.trim();
        String targetChest = "";

        int atIdx = working.indexOf('@');
        if (atIdx >= 0) {
            targetChest = working.substring(atIdx + 1).trim();
            working = working.substring(0, atIdx).trim();
        } else {
            var prep = java.util.regex.Pattern.compile(
                    "^(.*?)\\s+(?:in|into|from)\\s+(?:the\\s+)?([a-z0-9_,-]+(?:\\s+[a-z0-9_,-]+)?)(?:\\s+chest)?$",
                    java.util.regex.Pattern.CASE_INSENSITIVE
            ).matcher(working);
            if (prep.matches()) {
                working = prep.group(1).trim();
                targetChest = prep.group(2).trim();
            }
        }
        targetChest = normalizeChestLabelArg(targetChest);
        DropRequest drop = parseDropArg(working.isBlank() ? "all" : working);
        return new ChestRequest(drop.itemQuery(), drop.count(), targetChest);
    }

    private static String normalizeChestLabelArg(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim().toLowerCase().replaceAll("\\s+", "_");
        if ("chest".equals(trimmed) || "the_chest".equals(trimmed)) {
            return "";
        }
        return trimmed;
    }

    private static BlockPos resolveExplicitChestTarget(MinecraftServer server, CompanionEntity companion, String targetChest) {
        if (targetChest == null || targetChest.isBlank() || !(companion.level() instanceof ServerLevel level)) {
            return null;
        }
        String trimmed = targetChest.trim().toLowerCase();
        if ("here".equals(trimmed) || "this".equals(trimmed) || "my".equals(trimmed) || "mine".equals(trimmed)) {
            ServerPlayer owner = findPreferredPlayer(server, companion.getOwnerName());
            BlockPos anchor = (owner != null && owner.level() == level) ? owner.blockPosition() : companion.blockPosition();
            return CompanionChestGoal.findNearestStorage(level, anchor, 8, 4);
        }
        String[] coordParts = trimmed.split("[,\\s_]+");
        if (coordParts.length == 3 && isInteger(coordParts[0]) && isInteger(coordParts[1]) && isInteger(coordParts[2])) {
            return new BlockPos(
                    Integer.parseInt(coordParts[0]),
                    Integer.parseInt(coordParts[1]),
                    Integer.parseInt(coordParts[2])
            );
        }
        return null;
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
