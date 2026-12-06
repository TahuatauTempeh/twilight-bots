package com.twilight.bots.world;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

/**
 * Persists a stable per-world UUID inside the world's data directory so bots
 * automatically recognize whether they are returning to a known world or entering a new one.
 */
public final class WorldContextManager {
    public static final String WORLD_META_FILE = "twilight-bots-world.json";

    private static final Logger LOGGER = LoggerFactory.getLogger(WorldContextManager.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public WorldContext resolveForServer(MinecraftServer server) {
        Objects.requireNonNull(server, "server must not be null");
        Path dataDir = server.getWorldPath(LevelResource.DATA);
        String worldName = server.getWorldData().getLevelName();
        boolean hardcore = server.getWorldData().isHardcore();
        HostType hostType = detectHostType(server);
        return loadOrCreate(dataDir, worldName, hostType, hardcore);
    }

    public HostType detectHostType(MinecraftServer server) {
        if (server.isDedicatedServer()) {
            return HostType.DEDICATED;
        }
        return server.isPublished() ? HostType.LAN : HostType.SINGLEPLAYER;
    }

    /**
     * Pure-path overload for easy unit testing without starting MinecraftServer.
     */
    public WorldContext loadOrCreate(Path dataDirectory, String worldName, HostType hostType, boolean hardcore) {
        Objects.requireNonNull(dataDirectory, "dataDirectory must not be null");
        String safeWorldName = (worldName == null || worldName.isBlank()) ? "Unknown World" : worldName.trim();
        Path metaFile = dataDirectory.resolve(WORLD_META_FILE);

        PersistedWorldMeta meta = readMeta(metaFile);
        if (meta == null || meta.worldId == null || meta.worldId.isBlank()) {
            meta = new PersistedWorldMeta(UUID.randomUUID().toString(), safeWorldName, System.currentTimeMillis());
            writeMeta(metaFile, meta);
            LOGGER.info("Assigned new Twilight world_id={} for world '{}'", meta.worldId, safeWorldName);
        } else if (!safeWorldName.equals(meta.lastKnownName)) {
            meta = new PersistedWorldMeta(meta.worldId, safeWorldName, meta.createdAtEpochMs);
            writeMeta(metaFile, meta);
        }

        return new WorldContext(meta.worldId, safeWorldName, hostType, hardcore, System.currentTimeMillis());
    }

    private PersistedWorldMeta readMeta(Path metaFile) {
        if (!Files.exists(metaFile)) {
            return null;
        }
        try (Reader reader = Files.newBufferedReader(metaFile, StandardCharsets.UTF_8)) {
            return GSON.fromJson(reader, PersistedWorldMeta.class);
        } catch (IOException | JsonParseException e) {
            LOGGER.warn("Could not read world metadata at {}; generating a fresh world_id.", metaFile, e);
            return null;
        }
    }

    private void writeMeta(Path metaFile, PersistedWorldMeta meta) {
        try {
            Path parent = metaFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (Writer writer = Files.newBufferedWriter(metaFile, StandardCharsets.UTF_8)) {
                GSON.toJson(meta, writer);
            }
        } catch (IOException e) {
            LOGGER.error("Failed to save world metadata to {}", metaFile, e);
        }
    }

    private record PersistedWorldMeta(String worldId, String lastKnownName, long createdAtEpochMs) {
    }
}
