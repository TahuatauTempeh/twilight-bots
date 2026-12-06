package com.twilight.bots.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.twilight.bots.config.SupabaseBridgeConfig;
import com.twilight.bots.world.WorldContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Outbound HTTPS relay transport using Supabase PostgREST tables (mc_events & mc_commands).
 * Requires zero router port-forwarding, making it ideal for Wispbyte-hosted Tahucchi.
 */
public final class SupabaseRelayTransport implements BridgeTransport {
    public static final String TRANSPORT_NAME = "supabase";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
    private static final int MAX_TRACKED_COMMAND_IDS = 256;
    private static final Logger LOGGER = LoggerFactory.getLogger(SupabaseRelayTransport.class);

    private final SupabaseBridgeConfig config;
    private final HttpClient httpClient;
    private final Set<String> seenCommandIds = Collections.synchronizedSet(
            Collections.newSetFromMap(new LinkedHashMap<>(MAX_TRACKED_COMMAND_IDS, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_TRACKED_COMMAND_IDS;
                }
            })
    );

    private ScheduledExecutorService scheduler;
    private ScheduledFuture<?> pollFuture;
    private volatile WorldContext worldContext;
    private volatile Consumer<BridgeCommand> commandSink;
    private volatile boolean active;

    public SupabaseRelayTransport(SupabaseBridgeConfig config) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(REQUEST_TIMEOUT)
                .build();
    }

    @Override
    public String getName() {
        return TRANSPORT_NAME;
    }

    @Override
    public boolean isEnabled() {
        return config.isEnabled() && config.isConfigured();
    }

    @Override
    public void start(WorldContext worldContext, Consumer<BridgeCommand> commandSink) {
        if (!isEnabled()) {
            LOGGER.info("Supabase relay is disabled or missing credentials; skipping startup.");
            return;
        }
        this.worldContext = Objects.requireNonNull(worldContext, "worldContext must not be null");
        this.commandSink = Objects.requireNonNull(commandSink, "commandSink must not be null");
        this.active = true;

        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread t = new Thread(runnable, "twilight-supabase-relay");
            t.setDaemon(true);
            return t;
        });
        this.pollFuture = scheduler.scheduleWithFixedDelay(
                this::pollCommandsSafely,
                config.getPollIntervalMs(),
                config.getPollIntervalMs(),
                TimeUnit.MILLISECONDS
        );
        LOGGER.info("Supabase relay started (pollInterval={}ms, eventsTable={}, commandsTable={})",
                config.getPollIntervalMs(), config.getEventsTable(), config.getCommandsTable());
    }

    @Override
    public void publishEvent(BridgeEvent event) {
        if (!active || event == null || scheduler == null || scheduler.isShutdown()) {
            return;
        }
        scheduler.execute(() -> postEventSafely(event));
        // After player chat, trigger one quick burst poll so replies arrive snappier.
        if (event.type() == BridgeEventType.CHAT) {
            scheduler.schedule(this::pollCommandsSafely, 650L, TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public void stop() {
        this.active = false;
        if (pollFuture != null) {
            pollFuture.cancel(false);
            pollFuture = null;
        }
        if (scheduler != null) {
            // Gracefully flush queued critical events (bot_left, world_stopping) before shutting down!
            scheduler.shutdown();
            try {
                if (!scheduler.awaitTermination(2500L, TimeUnit.MILLISECONDS)) {
                    scheduler.shutdownNow();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                scheduler.shutdownNow();
            }
            scheduler = null;
        }
        commandSink = null;
        worldContext = null;
    }

    private void postEventSafely(BridgeEvent event) {
        try {
            String endpoint = normalizedBaseUrl() + "/rest/v1/" + encodeSegment(config.getEventsTable());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("event_id", event.eventId());
            row.put("event_type", event.type().getWireName());
            row.put("world_id", event.world().worldId());
            row.put("world_name", event.world().worldName());
            row.put("host_type", event.world().hostType().getWireName());
            row.put("target_bot_id", event.targetBotId());
            row.put("payload", event.payload());
            row.put("created_at_ms", event.timestampMs());

            HttpRequest request = baseRequestBuilder(endpoint)
                    .header("Content-Type", "application/json")
                    .header("Prefer", "return=minimal")
                    .POST(HttpRequest.BodyPublishers.ofString(BridgeJson.toJson(row), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOGGER.warn("Supabase event POST returned HTTP {} for event {}",
                        response.statusCode(), event.type().getWireName());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LOGGER.warn("Failed to publish event {} to Supabase: {}",
                    event.type().getWireName(), e.getMessage());
        }
    }

    private void pollCommandsSafely() {
        if (!active) {
            return;
        }
        WorldContext world = this.worldContext;
        Consumer<BridgeCommand> sink = this.commandSink;
        if (world == null || sink == null) {
            return;
        }

        try {
            String encodedWorld = URLEncoder.encode(world.worldId(), StandardCharsets.UTF_8);
            String endpoint = normalizedBaseUrl()
                    + "/rest/v1/" + encodeSegment(config.getCommandsTable())
                    + "?status=eq.pending"
                    + "&or=(world_id.eq." + encodedWorld + ",world_id.is.null)"
                    + "&order=id.asc&limit=10";

            HttpRequest request = baseRequestBuilder(endpoint)
                    .header("Accept", "application/json")
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOGGER.warn("Supabase command poll returned HTTP {}", response.statusCode());
                return;
            }

            JsonArray rows = BridgeJson.gson().fromJson(response.body(), JsonArray.class);
            if (rows == null || rows.isEmpty()) {
                return;
            }

            for (JsonElement element : rows) {
                if (!element.isJsonObject()) {
                    continue;
                }
                processCommandRow(element.getAsJsonObject(), sink);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LOGGER.warn("Supabase command poll failed: {}", e.getMessage());
        }
    }

    private void processCommandRow(JsonObject row, Consumer<BridgeCommand> sink) {
        String rowId = BridgeJson.getString(row, "id");
        String action = BridgeJson.getString(row, "action");
        String botId = BridgeJson.getString(row, "bot_id");
        String arg = BridgeJson.getString(row, "arg", "message");

        if (rowId.isEmpty() || action.isEmpty()) {
            return;
        }
        if (!seenCommandIds.add(rowId)) {
            return;
        }

        markCommandProcessed(rowId);
        BridgeCommand command = new BridgeCommand(
                rowId,
                botId,
                action,
                arg,
                TRANSPORT_NAME,
                System.currentTimeMillis()
        );
        sink.accept(command);
    }

    private void markCommandProcessed(String rowId) {
        try {
            String encodedId = URLEncoder.encode(rowId, StandardCharsets.UTF_8);
            String endpoint = normalizedBaseUrl()
                    + "/rest/v1/" + encodeSegment(config.getCommandsTable())
                    + "?id=eq." + encodedId;

            Map<String, Object> patch = Map.of(
                    "status", "processed",
                    "processed_at_ms", System.currentTimeMillis()
            );

            HttpRequest request = baseRequestBuilder(endpoint)
                    .header("Content-Type", "application/json")
                    .header("Prefer", "return=minimal")
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(BridgeJson.toJson(patch), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOGGER.warn("Failed to acknowledge Supabase command {} (HTTP {})", rowId, response.statusCode());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LOGGER.warn("Error acknowledging Supabase command {}: {}", rowId, e.getMessage());
        }
    }

    private HttpRequest.Builder baseRequestBuilder(String endpoint) {
        String key = config.getApiKey();
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(REQUEST_TIMEOUT)
                .header("apikey", key);
        // Only send Authorization: Bearer for legacy JWT keys (eyJ...);
        // Supabase rejects modern sb_publishable_* keys if sent as Bearer JWTs.
        if (isLegacyJwtKey(key)) {
            builder.header("Authorization", "Bearer " + key);
        }
        return builder;
    }

    public static boolean isLegacyJwtKey(String apiKey) {
        if (apiKey == null) {
            return false;
        }
        String trimmed = apiKey.trim();
        return trimmed.startsWith("eyJ") && trimmed.chars().filter(c -> c == '.').count() == 2;
    }

    String normalizedBaseUrl() {
        return normalizeSupabaseBaseUrl(config.getUrl());
    }

    public static String normalizeSupabaseBaseUrl(String rawUrl) {
        if (rawUrl == null) {
            return "";
        }
        String url = rawUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.toLowerCase().endsWith("/rest/v1")) {
            url = url.substring(0, url.length() - "/rest/v1".length());
            while (url.endsWith("/")) {
                url = url.substring(0, url.length() - 1);
            }
        }
        return url;
    }

    private static String encodeSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
