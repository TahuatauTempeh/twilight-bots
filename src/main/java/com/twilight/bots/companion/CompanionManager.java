package com.twilight.bots.companion;

import com.twilight.bots.config.BotProfile;
import com.twilight.bots.config.TwilightConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages active in-world CompanionEntity instances keyed by bot_id (Tahucchi, Waguri, Madoka, etc.)
 * and executes all Stage 2 movement, pose, and inventory actions safely on the server thread.
 */
public final class CompanionManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionManager.class);

    private final Map<String, CompanionEntity> activeCompanions = new ConcurrentHashMap<>();
    private volatile TwilightConfig config;

    public CompanionManager(TwilightConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
    }

    public void setConfig(TwilightConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
    }

    public Optional<CompanionEntity> getCompanion(String rawBotId) {
        String botId = normalizeId(rawBotId);
        CompanionEntity entity = activeCompanions.get(botId);
        if (entity == null || !entity.isAlive() || entity.isRemoved()) {
            activeCompanions.remove(botId);
            return Optional.empty();
        }
        return Optional.of(entity);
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
        Optional<CompanionEntity> existing = getCompanion(botId);
        if (existing.isPresent()) {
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

        if (!targetLevel.addFreshEntity(companion)) {
            LOGGER.warn("Failed to add CompanionEntity '{}' to world.", botId);
            return Optional.empty();
        }

        activeCompanions.put(botId, companion);
        LOGGER.info("Spawned companion '{}' ({}) at ({}, {}, {})",
                botId, profile.getDisplayName(),
                Math.round(spawnPos.x), Math.round(spawnPos.y), Math.round(spawnPos.z));
        return Optional.of(companion);
    }

    public boolean despawn(String rawBotId) {
        String botId = normalizeId(rawBotId);
        CompanionEntity removed = activeCompanions.remove(botId);
        if (removed == null) {
            return false;
        }
        if (!removed.isRemoved()) {
            removed.remove(Entity.RemovalReason.DISCARDED);
        }
        LOGGER.info("Despawned companion '{}'.", botId);
        return true;
    }

    public void despawnAll() {
        for (String botId : activeCompanions.keySet().stream().toList()) {
            despawn(botId);
        }
        activeCompanions.clear();
    }

    public void autoJoinConfiguredBots(MinecraftServer server) {
        if (server == null) {
            return;
        }
        for (BotProfile bot : config.getEnabledBots()) {
            if (bot.isAutoJoin() && getCompanion(bot.getBotId()).isEmpty()) {
                spawn(server, bot.getBotId(), null);
            }
        }
    }

    public ActionResult executeAction(MinecraftServer server, String rawBotId, String rawAction, String rawArg) {
        String botId = normalizeId(rawBotId);
        String action = rawAction == null ? "" : rawAction.trim().toLowerCase();
        String arg = rawArg == null ? "" : rawArg.trim();

        return switch (action) {
            case "join", "spawn", "connect" -> {
                Optional<CompanionEntity> spawned = spawn(server, botId, null);
                yield spawned
                        .map(entity -> ActionResult.success("spawned", entity.toStatusMap()))
                        .orElseGet(() -> ActionResult.failure("failed_to_spawn"));
            }
            case "leave", "despawn", "disconnect", "quit" -> {
                boolean removed = despawn(botId);
                yield ActionResult.success(removed ? "despawned" : "not_spawned", Map.of("bot_id", botId));
            }
            case "roam", "free", "wander", "auto" -> withCompanion(server, botId, companion -> {
                companion.setMode(CompanionMode.ROAM);
                return ActionResult.success("roaming", companion.toStatusMap());
            });
            case "follow" -> withCompanion(server, botId, companion -> {
                companion.setTargetPlayerName(arg);
                companion.setMode(CompanionMode.FOLLOW);
                return ActionResult.success("following", companion.toStatusMap());
            });
            case "come", "here" -> withCompanion(server, botId, companion -> {
                companion.setTargetPlayerName(arg);
                companion.setMode(CompanionMode.COME);
                return ActionResult.success("coming", companion.toStatusMap());
            });
            case "stay", "stop", "idle" -> withCompanion(server, botId, companion -> {
                companion.setMode(CompanionMode.STAY);
                return ActionResult.success("staying", companion.toStatusMap());
            });
            case "sit" -> withCompanion(server, botId, companion -> {
                companion.setMode(CompanionMode.SIT);
                return ActionResult.success("sitting", companion.toStatusMap());
            });
            case "stand" -> withCompanion(server, botId, companion -> {
                companion.setMode(CompanionMode.STAY);
                return ActionResult.success("standing", companion.toStatusMap());
            });
            case "look_at", "look" -> withCompanion(server, botId, companion -> {
                companion.setLookTargetName(arg);
                return ActionResult.success("looking", companion.toStatusMap());
            });
            case "jump" -> withCompanion(server, botId, companion -> {
                companion.triggerJump();
                return ActionResult.success("jumped", companion.toStatusMap());
            });
            case "inventory", "inv" -> withCompanion(server, botId, companion ->
                    ActionResult.success("inventory", Map.of(
                            "bot_id", botId,
                            "inventory", companion.getBackpack().summarize(),
                            "total_items", companion.getBackpack().getTotalItemCount()
                    ))
            );
            case "drop" -> withCompanion(server, botId, companion -> {
                if (!(companion.level() instanceof ServerLevel level)) {
                    return ActionResult.failure("no_server_level");
                }
                DropRequest drop = parseDropArg(arg);
                int dropped = companion.dropItems(level, drop.itemQuery(), drop.count());
                return ActionResult.success("dropped", Map.of(
                        "bot_id", botId,
                        "query", drop.itemQuery(),
                        "dropped_count", dropped
                ));
            });
            case "unarmor" -> withCompanion(server, botId, companion -> {
                companion.unequipArmorToBackpack();
                return ActionResult.success("unarmored", companion.toStatusMap());
            });
            default -> ActionResult.unhandled();
        };
    }

    private ActionResult withCompanion(
            MinecraftServer server,
            String botId,
            java.util.function.Function<CompanionEntity, ActionResult> handler
    ) {
        Optional<CompanionEntity> companion = getCompanion(botId);
        if (companion.isEmpty()) {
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

    public static DropRequest parseDropArg(String rawArg) {
        if (rawArg == null || rawArg.isBlank()) {
            return new DropRequest("all", Integer.MAX_VALUE);
        }
        String[] parts = rawArg.trim().split("\\s+");
        String query = parts[0];
        int count = Integer.MAX_VALUE;
        if (parts.length >= 2) {
            try {
                count = Math.max(1, Integer.parseInt(parts[1]));
            } catch (NumberFormatException ignored) {
                count = Integer.MAX_VALUE;
            }
        }
        return new DropRequest(query, count);
    }
}
