package com.twilight.bots.config;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * Root configuration model for Twilight Bots.
 */
public final class TwilightConfig {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    private final int schemaVersion;
    private final LocalBridgeConfig localBridge;
    private final SupabaseBridgeConfig supabaseBridge;
    private final List<BotProfile> bots;

    public TwilightConfig(
            int schemaVersion,
            LocalBridgeConfig localBridge,
            SupabaseBridgeConfig supabaseBridge,
            List<BotProfile> bots
    ) {
        this.schemaVersion = schemaVersion <= 0 ? CURRENT_SCHEMA_VERSION : schemaVersion;
        this.localBridge = localBridge != null ? localBridge : LocalBridgeConfig.createDefault();
        this.supabaseBridge = supabaseBridge != null ? supabaseBridge : SupabaseBridgeConfig.createDefault();
        this.bots = bots != null ? List.copyOf(bots) : List.of();
    }

    public static TwilightConfig createDefault() {
        return new TwilightConfig(
                CURRENT_SCHEMA_VERSION,
                LocalBridgeConfig.createDefault(),
                SupabaseBridgeConfig.createDefault(),
                List.of(
                        new BotProfile("tahucchi", "Tahucchi", "", "", "", true, false, true),
                        new BotProfile("waguri", "Waguri", "", "", "", false, false, true),
                        new BotProfile("madoka", "Madoka", "", "", "", false, false, true)
                )
        );
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public LocalBridgeConfig getLocalBridge() {
        return localBridge;
    }

    public SupabaseBridgeConfig getSupabaseBridge() {
        return supabaseBridge;
    }

    public List<BotProfile> getBots() {
        return Collections.unmodifiableList(bots);
    }

    public List<BotProfile> getEnabledBots() {
        return bots.stream().filter(BotProfile::isEnabled).toList();
    }

    public Optional<BotProfile> findBot(String botId) {
        if (botId == null || botId.isBlank()) {
            return Optional.empty();
        }
        String normalized = botId.trim().toLowerCase();
        Optional<BotProfile> exact = bots.stream()
                .filter(bot -> bot.getBotId().equals(normalized))
                .findFirst();
        if (exact.isPresent()) {
            return exact;
        }
        return bots.stream()
                .filter(bot -> bot.getDisplayName().equalsIgnoreCase(normalized))
                .findFirst();
    }
}
