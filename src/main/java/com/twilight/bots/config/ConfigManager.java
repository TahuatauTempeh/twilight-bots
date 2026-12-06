package com.twilight.bots.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Loads and saves Twilight Bots configuration from disk, with optional environment variable
 * overrides for secrets so credentials never need to be hardcoded or committed.
 */
public final class ConfigManager {
    public static final String CONFIG_FILE_NAME = "twilight-bots.json";

    private static final Logger LOGGER = LoggerFactory.getLogger(ConfigManager.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path configPath;
    private final Map<String, String> environment;

    public ConfigManager(Path configDirectory) {
        this(configDirectory, System.getenv());
    }

    public ConfigManager(Path configDirectory, Map<String, String> environment) {
        Objects.requireNonNull(configDirectory, "configDirectory must not be null");
        this.configPath = configDirectory.resolve(CONFIG_FILE_NAME);
        this.environment = environment != null ? environment : Map.of();
    }

    public Path getConfigPath() {
        return configPath;
    }

    /**
     * Loads the configuration file (creating a safe default if missing),
     * then overlays runtime environment variables without persisting secrets back to disk.
     */
    public TwilightConfig loadOrCreate() {
        TwilightConfig baseConfig;
        if (Files.exists(configPath)) {
            baseConfig = readFromDisk();
        } else {
            baseConfig = TwilightConfig.createDefault();
            writeToDisk(baseConfig);
        }
        return applyEnvironmentOverrides(baseConfig);
    }

    private TwilightConfig readFromDisk() {
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            TwilightConfig loaded = GSON.fromJson(reader, TwilightConfig.class);
            if (loaded == null) {
                LOGGER.warn("Config file {} was empty; falling back to defaults.", configPath);
                return TwilightConfig.createDefault();
            }
            return normalize(loaded);
        } catch (IOException | JsonParseException e) {
            LOGGER.error("Failed to read config from {}; falling back to defaults.", configPath, e);
            return TwilightConfig.createDefault();
        }
    }

    private void writeToDisk(TwilightConfig config) {
        try {
            Path parent = configPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (Writer writer = Files.newBufferedWriter(configPath, StandardCharsets.UTF_8)) {
                GSON.toJson(config, writer);
            }
            LOGGER.info("Generated default Twilight Bots config at {}", configPath);
        } catch (IOException e) {
            LOGGER.error("Failed to write default config to {}", configPath, e);
        }
    }

    private TwilightConfig normalize(TwilightConfig raw) {
        LocalBridgeConfig local = raw.getLocalBridge() != null
                ? new LocalBridgeConfig(
                raw.getLocalBridge().isEnabled(),
                raw.getLocalBridge().getBindHost(),
                raw.getLocalBridge().getPort(),
                raw.getLocalBridge().isRequireToken()
        )
                : LocalBridgeConfig.createDefault();

        SupabaseBridgeConfig supabase = raw.getSupabaseBridge() != null
                ? new SupabaseBridgeConfig(
                raw.getSupabaseBridge().isEnabled(),
                raw.getSupabaseBridge().getUrl(),
                raw.getSupabaseBridge().getApiKey(),
                raw.getSupabaseBridge().getEventsTable(),
                raw.getSupabaseBridge().getCommandsTable(),
                raw.getSupabaseBridge().getPollIntervalMs()
        )
                : SupabaseBridgeConfig.createDefault();

        List<BotProfile> normalizedBots = new ArrayList<>();
        if (raw.getBots() != null) {
            for (BotProfile bot : raw.getBots()) {
                if (bot != null && bot.getBotId() != null && !bot.getBotId().isBlank()) {
                    normalizedBots.add(new BotProfile(
                            bot.getBotId(),
                            bot.getDisplayName(),
                            bot.getOwner(),
                            bot.getSkinUrl(),
                            bot.getToken(),
                            bot.isEnabled(),
                            bot.isAutoJoin(),
                            bot.isInviteOnly()
                    ));
                }
            }
        }

        return new TwilightConfig(raw.getSchemaVersion(), local, supabase, normalizedBots);
    }

    private TwilightConfig applyEnvironmentOverrides(TwilightConfig config) {
        LocalBridgeConfig local = config.getLocalBridge();
        String envPort = getEnv("TWILIGHT_LOCAL_PORT");
        if (!envPort.isEmpty()) {
            try {
                local = local.withPort(Integer.parseInt(envPort));
            } catch (NumberFormatException ignored) {
                LOGGER.warn("Ignoring invalid TWILIGHT_LOCAL_PORT value.");
            }
        }

        SupabaseBridgeConfig supabase = config.getSupabaseBridge();
        String envUrl = getEnv("TWILIGHT_SUPABASE_URL");
        String envKey = getEnv("TWILIGHT_SUPABASE_KEY");
        if (!envUrl.isEmpty() || !envKey.isEmpty()) {
            String finalUrl = !envUrl.isEmpty() ? envUrl : supabase.getUrl();
            String finalKey = !envKey.isEmpty() ? envKey : supabase.getApiKey();
            boolean shouldEnable = supabase.isEnabled() || (!finalUrl.isEmpty() && !finalKey.isEmpty());
            supabase = supabase.withCredentials(finalUrl, finalKey, shouldEnable);
        }

        List<BotProfile> bots = new ArrayList<>();
        for (BotProfile bot : config.getBots()) {
            String envTokenKey = "TWILIGHT_BOT_TOKEN_" + bot.getBotId().toUpperCase().replace('-', '_');
            String envToken = getEnv(envTokenKey);
            bots.add(!envToken.isEmpty() ? bot.withToken(envToken) : bot);
        }

        return new TwilightConfig(config.getSchemaVersion(), local, supabase, bots);
    }

    private String getEnv(String key) {
        String value = environment.get(key);
        return value == null ? "" : value.trim();
    }
}
