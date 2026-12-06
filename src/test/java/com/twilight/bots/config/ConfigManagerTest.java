package com.twilight.bots.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConfigManagerTest {

    @Test
    void createsDefaultConfigWithExpectedBotSlots(@TempDir Path tempDir) {
        ConfigManager manager = new ConfigManager(tempDir, Map.of());
        TwilightConfig config = manager.loadOrCreate();

        assertTrue(Files.exists(manager.getConfigPath()));
        assertTrue(config.getLocalBridge().isEnabled());
        assertEquals("127.0.0.1", config.getLocalBridge().getBindHost());
        assertEquals(3030, config.getLocalBridge().getPort());
        assertFalse(config.getSupabaseBridge().isEnabled());
        assertTrue(config.findBot("tahucchi").isPresent());
        assertTrue(config.findBot("waguri").isPresent());
        assertTrue(config.findBot("madoka").isPresent());
    }

    @Test
    void appliesEnvironmentOverridesWithoutPersistingSecrets(@TempDir Path tempDir) throws Exception {
        Map<String, String> env = Map.of(
                "TWILIGHT_LOCAL_PORT", "4040",
                "TWILIGHT_SUPABASE_URL", "https://example.supabase.co",
                "TWILIGHT_SUPABASE_KEY", "test-secret-key",
                "TWILIGHT_BOT_TOKEN_TAHUCCHI", "bot-secret-token"
        );
        ConfigManager manager = new ConfigManager(tempDir, env);
        TwilightConfig config = manager.loadOrCreate();

        assertEquals(4040, config.getLocalBridge().getPort());
        assertTrue(config.getSupabaseBridge().isEnabled());
        assertTrue(config.getSupabaseBridge().isConfigured());
        assertEquals("bot-secret-token", config.findBot("tahucchi").orElseThrow().getToken());

        // Secrets from env must never be written to disk or leaked via toString()
        String rawFile = Files.readString(manager.getConfigPath());
        assertFalse(rawFile.contains("test-secret-key"));
        assertFalse(rawFile.contains("bot-secret-token"));
        assertFalse(config.getSupabaseBridge().toString().contains("test-secret-key"));
        assertFalse(config.findBot("tahucchi").orElseThrow().toString().contains("bot-secret-token"));
    }
}
