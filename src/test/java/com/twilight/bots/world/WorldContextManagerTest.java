package com.twilight.bots.world;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WorldContextManagerTest {

    @Test
    void persistsStableWorldIdAcrossReloadsAndDifferentiatesWorlds(@TempDir Path tempDir) {
        WorldContextManager manager = new WorldContextManager();
        Path worldAData = tempDir.resolve("world-a/data");
        Path worldBData = tempDir.resolve("world-b/data");

        WorldContext firstLoad = manager.loadOrCreate(worldAData, "Twilight Survival", HostType.SINGLEPLAYER, false);
        WorldContext secondLoad = manager.loadOrCreate(worldAData, "Twilight Survival", HostType.LAN, false);
        WorldContext otherWorld = manager.loadOrCreate(worldBData, "Creative Testing", HostType.SINGLEPLAYER, false);

        assertNotNull(firstLoad.worldId());
        assertFalse(firstLoad.worldId().isBlank());
        assertEquals(firstLoad.worldId(), secondLoad.worldId(), "Same world must keep the same worldId");
        assertEquals(HostType.LAN, secondLoad.hostType());
        assertNotEquals(firstLoad.worldId(), otherWorld.worldId(), "Different worlds must have unique worldIds");
    }
}
