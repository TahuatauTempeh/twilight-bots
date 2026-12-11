package com.twilight.bots.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.twilight.bots.config.BotProfile;
import com.twilight.bots.config.LocalBridgeConfig;
import com.twilight.bots.config.TwilightConfig;
import com.twilight.bots.world.WorldContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Embedded lightweight HTTP bridge for locally hosted bots (e.g., Waguri & Madoka).
 * Exposes GET /health, GET /status, GET /events, and POST /command on localhost/LAN.
 */
public final class LocalHttpTransport implements BridgeTransport {
    public static final String TRANSPORT_NAME = "local-http";
    private static final int MAX_BODY_BYTES = 16 * 1024;
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalHttpTransport.class);

    private final TwilightConfig config;
    private final BridgeManager bridgeManager;
    private final Supplier<Map<String, Object>> statusSupplier;
    private final int bindPortOverride;

    private HttpServer server;
    private ExecutorService executor;
    private Consumer<BridgeCommand> commandSink;
    private volatile WorldContext worldContext;

    public LocalHttpTransport(
            TwilightConfig config,
            BridgeManager bridgeManager,
            Supplier<Map<String, Object>> statusSupplier
    ) {
        this(config, bridgeManager, statusSupplier, -1);
    }

    /**
     * Package-private constructor supporting ephemeral port 0 in unit tests.
     */
    LocalHttpTransport(
            TwilightConfig config,
            BridgeManager bridgeManager,
            Supplier<Map<String, Object>> statusSupplier,
            int bindPortOverride
    ) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.bridgeManager = Objects.requireNonNull(bridgeManager, "bridgeManager must not be null");
        this.statusSupplier = Objects.requireNonNull(statusSupplier, "statusSupplier must not be null");
        this.bindPortOverride = bindPortOverride;
    }

    @Override
    public String getName() {
        return TRANSPORT_NAME;
    }

    @Override
    public boolean isEnabled() {
        return config.getLocalBridge().isEnabled();
    }

    public int getBoundPort() {
        return server != null ? server.getAddress().getPort() : -1;
    }

    @Override
    public void start(WorldContext worldContext, Consumer<BridgeCommand> commandSink) {
        this.worldContext = Objects.requireNonNull(worldContext, "worldContext must not be null");
        this.commandSink = Objects.requireNonNull(commandSink, "commandSink must not be null");

        LocalBridgeConfig localCfg = config.getLocalBridge();
        int port = bindPortOverride >= 0 ? bindPortOverride : localCfg.getPort();
        String host = localCfg.getBindHost();

        try {
            this.server = HttpServer.create(new InetSocketAddress(host, port), 0);
            this.executor = Executors.newFixedThreadPool(2, runnable -> {
                Thread t = new Thread(runnable, "twilight-local-http");
                t.setDaemon(true);
                return t;
            });
            server.setExecutor(executor);
            server.createContext("/health", this::handleHealth);
            server.createContext("/status", this::handleStatus);
            server.createContext("/events", this::handleEvents);
            server.createContext("/command", this::handleCommand);
            server.start();
            LOGGER.info("Local HTTP bridge listening on http://{}:{}", host, getBoundPort());
        } catch (IOException e) {
            throw new IllegalStateException("Could not bind local HTTP bridge on " + host + ":" + port, e);
        }
    }

    @Override
    public void publishEvent(BridgeEvent event) {
        // Events are buffered centrally by BridgeManager and served on GET /events.
    }

    @Override
    public void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        commandSink = null;
        worldContext = null;
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("ok", false, "error", "method_not_allowed"));
            return;
        }
        sendJson(exchange, 200, Map.of("ok", true, "mod", "twilight-bots", "transport", TRANSPORT_NAME));
    }

    private void handleStatus(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("ok", false, "error", "method_not_allowed"));
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        WorldContext active = bridgeManager.getActiveWorld();
        if (active != null) {
            body.put("world", BridgeJson.toWorldMap(active));
        } else if (worldContext != null) {
            body.put("world", BridgeJson.toWorldMap(worldContext));
        }
        body.put("bots", config.getEnabledBots().stream().map(bot -> Map.of(
                "bot_id", bot.getBotId(),
                "display_name", bot.getDisplayName(),
                "owner", bot.getOwner(),
                "auto_join", bot.isAutoJoin()
        )).toList());
        body.put("server", statusSupplier.get());
        sendJson(exchange, 200, body);
    }

    private void handleEvents(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("ok", false, "error", "method_not_allowed"));
            return;
        }
        String botIdFilter = parseQueryParam(exchange.getRequestURI().getRawQuery(), "bot_id");
        List<Map<String, Object>> events = bridgeManager.pollRecentEventsForBot(botIdFilter)
                .stream()
                .map(BridgeJson::toEventMap)
                .toList();
        sendJson(exchange, 200, Map.of("ok", true, "count", events.size(), "events", events));
    }

    private void handleCommand(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("ok", false, "error", "method_not_allowed"));
            return;
        }

        String rawBody = readRequestBody(exchange);
        if (rawBody == null) {
            sendJson(exchange, 413, Map.of("ok", false, "error", "payload_too_large"));
            return;
        }

        JsonObject json;
        try {
            json = BridgeJson.gson().fromJson(rawBody, JsonObject.class);
        } catch (JsonParseException e) {
            sendJson(exchange, 400, Map.of("ok", false, "error", "invalid_json"));
            return;
        }

        String action = BridgeJson.getString(json, "action", "command");
        if (action.isEmpty()) {
            sendJson(exchange, 400, Map.of("ok", false, "error", "missing_action"));
            return;
        }

        String requestedBotId = BridgeJson.getString(json, "bot_id", "botId");
        String resolvedBotId = resolveBotId(requestedBotId);
        if (!isAuthorized(exchange, resolvedBotId)) {
            sendJson(exchange, 401, Map.of("ok", false, "error", "unauthorized"));
            return;
        }

        String arg = BridgeJson.getString(json, "arg", "text", "message");
        BridgeCommand command = BridgeCommand.create(resolvedBotId, action, arg, TRANSPORT_NAME);
        Consumer<BridgeCommand> sink = this.commandSink;
        if (sink != null) {
            sink.accept(command);
        }

        sendJson(exchange, 202, Map.of(
                "ok", true,
                "queued", true,
                "command_id", command.commandId(),
                "bot_id", command.botId(),
                "action", command.action()
        ));
    }

    private String resolveBotId(String requestedBotId) {
        if (requestedBotId != null && !requestedBotId.isBlank()) {
            return requestedBotId.trim().toLowerCase();
        }
        List<BotProfile> enabled = config.getEnabledBots();
        return enabled.isEmpty() ? "default" : enabled.get(0).getBotId();
    }

    private boolean isAuthorized(HttpExchange exchange, String botId) {
        LocalBridgeConfig localCfg = config.getLocalBridge();
        boolean nonLoopbackBind = !isLoopbackHost(localCfg.getBindHost());
        if (!localCfg.isRequireToken() && !nonLoopbackBind) {
            return true;
        }

        Optional<BotProfile> botOpt = config.findBot(botId);
        if (botOpt.isEmpty() || !botOpt.get().hasToken()) {
            return false;
        }
        String expectedToken = botOpt.get().getToken();
        String suppliedToken = extractToken(exchange);
        if (suppliedToken.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8),
                suppliedToken.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static boolean isLoopbackHost(String host) {
        return "127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "::1".equals(host);
    }

    private static String extractToken(HttpExchange exchange) {
        String headerToken = exchange.getRequestHeaders().getFirst("X-Bot-Token");
        if (headerToken != null && !headerToken.isBlank()) {
            return headerToken.trim();
        }
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        return "";
    }

    private static String readRequestBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                return null;
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static String parseQueryParam(String rawQuery, String targetKey) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            if (targetKey.equals(URLDecoder.decode(key, StandardCharsets.UTF_8))) {
                return eq >= 0 ? URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8) : "";
            }
        }
        return null;
    }

    private static void sendJson(HttpExchange exchange, int statusCode, Object body) throws IOException {
        byte[] payload = BridgeJson.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(statusCode, payload.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
        }
    }
}
