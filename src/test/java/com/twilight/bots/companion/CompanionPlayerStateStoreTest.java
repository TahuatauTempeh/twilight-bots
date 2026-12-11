package com.twilight.bots.companion;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class CompanionPlayerStateStoreTest {

    @Test
    void roundTripsCompressedDatAndActiveFlags(@TempDir Path tempDir) {
        CompoundTag fakeEntityTag = new CompoundTag();
        fakeEntityTag.putString("TwilightBotId", "madoka");
        fakeEntityTag.putString("TwilightMode", "mine");
        fakeEntityTag.putInt("TwilightHunger", 14);
        fakeEntityTag.putBoolean("TwilightAutoProgress", true);

        CompanionPlayerStateStore.SavedCompanionState saved = new CompanionPlayerStateStore.SavedCompanionState(
                true,
                false,
                "minecraft:overworld",
                true,
                123.5,
                68.0,
                -45.25,
                90.0F,
                -12.5F,
                new BlockPos(10, 64, -20),
                fakeEntityTag
        );

        CompanionPlayerStateStore.saveToDirectory(tempDir, "Madoka", saved);
        Path expectedFile = CompanionPlayerStateStore.resolveBotFile(tempDir, "madoka");
        assertTrue(Files.isRegularFile(expectedFile));

        Optional<CompanionPlayerStateStore.SavedCompanionState> loadedOpt =
                CompanionPlayerStateStore.loadFromDirectory(tempDir, "madoka");
        assertTrue(loadedOpt.isPresent());
        CompanionPlayerStateStore.SavedCompanionState loaded = loadedOpt.get();

        assertTrue(loaded.wasActive());
        assertFalse(loaded.postDeathPending());
        assertEquals("minecraft:overworld", loaded.dimensionId());
        assertTrue(loaded.hasPosition());
        assertEquals(123.5, loaded.x(), 1e-6);
        assertEquals(68.0, loaded.y(), 1e-6);
        assertEquals(-45.25, loaded.z(), 1e-6);
        assertEquals(90.0F, loaded.yRot(), 1e-4F);
        assertEquals(-12.5F, loaded.xRot(), 1e-4F);
        assertEquals(new BlockPos(10, 64, -20), loaded.lastDeathPos());
        assertNotNull(loaded.entityTag());
        assertEquals("mine", loaded.entityTag().getStringOr("TwilightMode", ""));
        assertEquals(14, loaded.entityTag().getIntOr("TwilightHunger", 0));
        assertTrue(loaded.entityTag().getBooleanOr("TwilightAutoProgress", false));

        // Simulate manual Dismiss: persists inventory/data while flipping wasActive=false
        CompanionPlayerStateStore.saveToDirectory(tempDir, "madoka", loaded.withWasActive(false));
        CompanionPlayerStateStore.SavedCompanionState afterDismiss =
                CompanionPlayerStateStore.loadFromDirectory(tempDir, "madoka").orElseThrow();
        assertFalse(afterDismiss.wasActive());
        assertEquals("mine", afterDismiss.entityTag().getStringOr("TwilightMode", ""));
        assertEquals(new BlockPos(10, 64, -20), afterDismiss.lastDeathPos());
    }

    @Test
    void restoresAllSavedBehaviorFlagsWithoutMutualOverrideSideEffects() {
        CompanionBehaviorConfig behaviors = new CompanionBehaviorConfig();
        behaviors.applySavedFlags(false, true, false, false, true, false, true);

        assertFalse(behaviors.isSelfDefense());
        assertTrue(behaviors.isCowardice());
        assertFalse(behaviors.isAutoTorch());
        assertFalse(behaviors.isAutoPickup());
        assertTrue(behaviors.isAutoSleep());
        assertFalse(behaviors.isAutoHunt());
        assertTrue(behaviors.isAutoProgress());
    }

    @Test
    void sanitizesBotIdsAgainstPathTraversal() {
        Path base = Path.of("world", "twilight-bots");
        Path file = CompanionPlayerStateStore.resolveBotFile(base, "../Kaoruko");
        assertEquals(base, file.getParent());
        assertTrue(file.getFileName().toString().endsWith(".dat"));
    }

    @Test
    void sanitizesTransientTaskModesOnRestore() {
        assertEquals(CompanionMode.ROAM, CompanionMode.sanitizeForRestore(CompanionMode.MINE));
        assertEquals(CompanionMode.ROAM, CompanionMode.sanitizeForRestore(CompanionMode.DIG));
        assertEquals(CompanionMode.ROAM, CompanionMode.sanitizeForRestore(CompanionMode.CHEST));
        assertEquals(CompanionMode.ROAM, CompanionMode.sanitizeForRestore(CompanionMode.CRAFT));
        assertEquals(CompanionMode.FOLLOW, CompanionMode.sanitizeForRestore(CompanionMode.FOLLOW));
        assertEquals(CompanionMode.GUARD, CompanionMode.sanitizeForRestore(CompanionMode.GUARD));
        assertEquals(CompanionMode.STAY, CompanionMode.sanitizeForRestore(CompanionMode.STAY));
        assertEquals(CompanionMode.SIT, CompanionMode.sanitizeForRestore(CompanionMode.SIT));
    }
}
