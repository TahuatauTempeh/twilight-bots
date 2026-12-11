package com.twilight.bots.companion;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Optional;

/**
 * Per-world persistent playerdata storage for companions (mirrors vanilla playerdata/<uuid>.dat semantics).
 * Each world stores <world_root>/twilight-bots/<botId>.dat so companions keep their exact body,
 * backpack, equipped gear, health, hunger, waypoints, behaviors, and autonomous progression across
 * dismiss/re-invite and world quit/rejoin.
 */
public final class CompanionPlayerStateStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionPlayerStateStore.class);
    private static final String STATE_DIR_NAME = "twilight-bots";
    private static final int SCHEMA_VERSION = 1;

    private CompanionPlayerStateStore() {
    }

    public static Path resolveStorageDir(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve(STATE_DIR_NAME);
    }

    public static Path resolveBotFile(Path storageDir, String rawBotId) {
        String safeId = sanitizeBotId(rawBotId);
        return storageDir.resolve(safeId + ".dat");
    }

    public static String sanitizeBotId(String rawBotId) {
        if (rawBotId == null || rawBotId.isBlank()) {
            return "companion";
        }
        String cleaned = rawBotId.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
        return cleaned.isBlank() ? "companion" : cleaned;
    }

    public static void saveCompanion(MinecraftServer server, CompanionEntity companion, boolean wasActive) {
        if (server == null || companion == null) {
            return;
        }
        String botId = companion.getBotId();
        String dimensionId = "";
        if (companion.level() instanceof ServerLevel serverLevel) {
            dimensionId = serverLevel.dimension().identifier().toString();
        }
        CompoundTag entityTag = companion.exportSnapshotTag(server.registryAccess());
        SavedCompanionState state = new SavedCompanionState(
                wasActive,
                false,
                dimensionId,
                true,
                companion.getX(),
                companion.getY(),
                companion.getZ(),
                companion.getYRot(),
                companion.getXRot(),
                companion.getLastDeathPos(),
                entityTag
        );
        saveToDirectory(resolveStorageDir(server), botId, state);
    }

    /**
     * Persists post-death state immediately so a companion who died drops items once cleanly and
     * will not duplicate pre-death backpack/armor on respawn or world reload.
     */
    public static void savePostDeath(
            MinecraftServer server,
            CompanionEntity deadCompanion,
            BlockPos deathPos,
            boolean wasActive
    ) {
        if (server == null || deadCompanion == null) {
            return;
        }
        String botId = deadCompanion.getBotId();
        String dimensionId = "";
        if (deadCompanion.level() instanceof ServerLevel serverLevel) {
            dimensionId = serverLevel.dimension().identifier().toString();
        }
        CompoundTag entityTag = deadCompanion.exportSnapshotTag(server.registryAccess());
        entityTag.remove("TwilightBackpack");
        entityTag.remove("equipment");
        SavedCompanionState state = new SavedCompanionState(
                wasActive,
                true,
                dimensionId,
                true,
                deadCompanion.getX(),
                deadCompanion.getY(),
                deadCompanion.getZ(),
                deadCompanion.getYRot(),
                deadCompanion.getXRot(),
                deathPos,
                entityTag
        );
        saveToDirectory(resolveStorageDir(server), botId, state);
    }

    public static void markActiveFlag(MinecraftServer server, String botId, boolean wasActive) {
        if (server == null || botId == null || botId.isBlank()) {
            return;
        }
        Path dir = resolveStorageDir(server);
        Optional<SavedCompanionState> existing = loadFromDirectory(dir, botId);
        if (existing.isEmpty()) {
            return;
        }
        SavedCompanionState prev = existing.get();
        if (prev.wasActive() == wasActive) {
            return;
        }
        saveToDirectory(dir, botId, prev.withWasActive(wasActive));
    }

    public static Optional<SavedCompanionState> loadCompanion(MinecraftServer server, String rawBotId) {
        if (server == null || rawBotId == null || rawBotId.isBlank()) {
            return Optional.empty();
        }
        return loadFromDirectory(resolveStorageDir(server), rawBotId);
    }

    public static void saveToDirectory(Path storageDir, String rawBotId, SavedCompanionState state) {
        if (storageDir == null || state == null) {
            return;
        }
        Path target = resolveBotFile(storageDir, rawBotId);
        Path temp = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            Files.createDirectories(storageDir);
            CompoundTag root = state.toTag();
            NbtIo.writeCompressed(root, temp);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFallback) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOGGER.warn("Failed saving persistent companion state for '{}': {}", rawBotId, e.getMessage());
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
        }
    }

    public static Optional<SavedCompanionState> loadFromDirectory(Path storageDir, String rawBotId) {
        if (storageDir == null) {
            return Optional.empty();
        }
        Path target = resolveBotFile(storageDir, rawBotId);
        if (!Files.isRegularFile(target)) {
            return Optional.empty();
        }
        try {
            CompoundTag root = NbtIo.readCompressed(target, NbtAccounter.unlimitedHeap());
            return Optional.of(SavedCompanionState.fromTag(root));
        } catch (IOException e) {
            LOGGER.warn("Failed loading persistent companion state from {}: {}", target, e.getMessage());
            return Optional.empty();
        }
    }

    public static ServerLevel resolveTargetLevel(MinecraftServer server, String dimensionId, ServerLevel fallback) {
        if (server == null || dimensionId == null || dimensionId.isBlank()) {
            return fallback;
        }
        Identifier parsed = Identifier.tryParse(dimensionId);
        if (parsed == null) {
            return fallback;
        }
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, parsed);
        ServerLevel match = server.getLevel(key);
        return match != null ? match : fallback;
    }

    public static boolean isUsableSavedPosition(ServerLevel level, double x, double y, double z) {
        if (level == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return false;
        }
        return y >= level.getMinY() && y <= level.getMaxY() + 16;
    }

    public record SavedCompanionState(
            boolean wasActive,
            boolean postDeathPending,
            String dimensionId,
            boolean hasPosition,
            double x,
            double y,
            double z,
            float yRot,
            float xRot,
            BlockPos lastDeathPos,
            CompoundTag entityTag
    ) {
        public Vec3 positionVec() {
            return new Vec3(x, y, z);
        }

        public SavedCompanionState withWasActive(boolean newWasActive) {
            return new SavedCompanionState(
                    newWasActive, postDeathPending, dimensionId, hasPosition,
                    x, y, z, yRot, xRot, lastDeathPos, entityTag
            );
        }

        public CompoundTag toTag() {
            CompoundTag root = new CompoundTag();
            root.putInt("SchemaVersion", SCHEMA_VERSION);
            root.putBoolean("WasActive", wasActive);
            root.putBoolean("PostDeathPending", postDeathPending);
            if (dimensionId != null && !dimensionId.isBlank()) {
                root.putString("DimensionId", dimensionId);
            }
            root.putBoolean("HasPosition", hasPosition);
            if (hasPosition) {
                root.putDouble("SavedX", x);
                root.putDouble("SavedY", y);
                root.putDouble("SavedZ", z);
                root.putFloat("SavedYRot", yRot);
                root.putFloat("SavedXRot", xRot);
            }
            if (lastDeathPos != null) {
                CompoundTag deathTag = new CompoundTag();
                deathTag.putInt("x", lastDeathPos.getX());
                deathTag.putInt("y", lastDeathPos.getY());
                deathTag.putInt("z", lastDeathPos.getZ());
                root.put("LastDeathPos", deathTag);
            }
            if (entityTag != null) {
                root.put("EntityData", entityTag.copy());
            }
            return root;
        }

        public static SavedCompanionState fromTag(CompoundTag root) {
            boolean wasActive = root.getBooleanOr("WasActive", false);
            boolean postDeathPending = root.getBooleanOr("PostDeathPending", false);
            String dimensionId = root.getStringOr("DimensionId", "");
            boolean hasPosition = root.getBooleanOr("HasPosition", false);
            double x = root.getDoubleOr("SavedX", 0.0);
            double y = root.getDoubleOr("SavedY", 64.0);
            double z = root.getDoubleOr("SavedZ", 0.0);
            float yRot = root.getFloatOr("SavedYRot", 0.0F);
            float xRot = root.getFloatOr("SavedXRot", 0.0F);
            BlockPos lastDeathPos = root.getCompound("LastDeathPos")
                    .map(d -> new BlockPos(d.getIntOr("x", 0), d.getIntOr("y", 64), d.getIntOr("z", 0)))
                    .orElse(null);
            CompoundTag entityTag = root.getCompound("EntityData").map(CompoundTag::copy).orElse(null);
            return new SavedCompanionState(
                    wasActive, postDeathPending, dimensionId, hasPosition,
                    x, y, z, yRot, xRot, lastDeathPos, entityTag
            );
        }
    }
}
