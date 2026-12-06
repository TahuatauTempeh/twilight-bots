package com.twilight.bots.config;

/**
 * Configuration for the outbound Supabase Relay Bridge (used by cloud-hosted bots like Tahucchi on Wispbyte).
 */
public final class SupabaseBridgeConfig {
    public static final String DEFAULT_EVENTS_TABLE = "mc_events";
    public static final String DEFAULT_COMMANDS_TABLE = "mc_commands";
    public static final long DEFAULT_POLL_INTERVAL_MS = 1500L;
    public static final long MIN_POLL_INTERVAL_MS = 500L;

    private final boolean enabled;
    private final String url;
    private final String apiKey;
    private final String eventsTable;
    private final String commandsTable;
    private final long pollIntervalMs;

    public SupabaseBridgeConfig(
            boolean enabled,
            String url,
            String apiKey,
            String eventsTable,
            String commandsTable,
            long pollIntervalMs
    ) {
        this.enabled = enabled;
        this.url = url == null ? "" : url.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.eventsTable = (eventsTable == null || eventsTable.isBlank()) ? DEFAULT_EVENTS_TABLE : eventsTable.trim();
        this.commandsTable = (commandsTable == null || commandsTable.isBlank()) ? DEFAULT_COMMANDS_TABLE : commandsTable.trim();
        this.pollIntervalMs = Math.max(MIN_POLL_INTERVAL_MS, pollIntervalMs);
    }

    public static SupabaseBridgeConfig createDefault() {
        return new SupabaseBridgeConfig(
                false,
                "",
                "",
                DEFAULT_EVENTS_TABLE,
                DEFAULT_COMMANDS_TABLE,
                DEFAULT_POLL_INTERVAL_MS
        );
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getUrl() {
        return url;
    }

    public String getApiKey() {
        return apiKey;
    }

    public String getEventsTable() {
        return eventsTable;
    }

    public String getCommandsTable() {
        return commandsTable;
    }

    public long getPollIntervalMs() {
        return pollIntervalMs;
    }

    public boolean isConfigured() {
        return !url.isEmpty() && !apiKey.isEmpty();
    }

    public SupabaseBridgeConfig withCredentials(String overrideUrl, String overrideApiKey, boolean overrideEnabled) {
        return new SupabaseBridgeConfig(
                overrideEnabled,
                overrideUrl,
                overrideApiKey,
                eventsTable,
                commandsTable,
                pollIntervalMs
        );
    }

    @Override
    public String toString() {
        return "SupabaseBridgeConfig{enabled=" + enabled
                + ", configured=" + isConfigured()
                + ", eventsTable='" + eventsTable + '\''
                + ", commandsTable='" + commandsTable + '\''
                + ", pollIntervalMs=" + pollIntervalMs
                + '}';
    }
}
