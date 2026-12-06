package com.twilight.bots.world;

import java.util.Objects;

/**
 * Snapshot of the active Minecraft world identity and hosting mode.
 * Sent alongside bridge events so external bots keep global skills across worlds
 * while scoping world-specific memory (bases, builds, friends) by worldId.
 */
public record WorldContext(
        String worldId,
        String worldName,
        HostType hostType,
        boolean hardcore,
        long loadedAtEpochMs
) {
    public WorldContext {
        Objects.requireNonNull(worldId, "worldId must not be null");
        Objects.requireNonNull(worldName, "worldName must not be null");
        Objects.requireNonNull(hostType, "hostType must not be null");
    }

    public WorldContext withHostType(HostType newHostType) {
        return new WorldContext(worldId, worldName, newHostType, hardcore, loadedAtEpochMs);
    }
}
