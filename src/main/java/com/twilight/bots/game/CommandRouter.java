package com.twilight.bots.game;

import com.twilight.bots.bridge.BridgeCommand;
import com.twilight.bots.bridge.BridgeEvent;
import com.twilight.bots.bridge.BridgeEventType;
import com.twilight.bots.bridge.BridgeManager;
import com.twilight.bots.config.BotProfile;
import com.twilight.bots.config.TwilightConfig;
import com.twilight.bots.world.WorldContext;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Routes validated inbound BridgeCommands on the Minecraft server thread.
 * Stage 1 handles chat/status/ping; Stage 2 & 3 companion controllers will plug in here cleanly.
 */
public final class CommandRouter {
    public static final int MAX_CHAT_LENGTH = 240;
    private static final Logger LOGGER = LoggerFactory.getLogger(CommandRouter.class);

    private final TwilightConfig config;
    private final BridgeManager bridgeManager;
    private final ServerStatusSnapshot statusSnapshot;

    public CommandRouter(
            TwilightConfig config,
            BridgeManager bridgeManager,
            ServerStatusSnapshot statusSnapshot
    ) {
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.bridgeManager = Objects.requireNonNull(bridgeManager, "bridgeManager must not be null");
        this.statusSnapshot = Objects.requireNonNull(statusSnapshot, "statusSnapshot must not be null");
    }

    public void handle(MinecraftServer server, BridgeCommand command) {
        if (server == null || command == null) {
            return;
        }
        String displayName = resolveDisplayName(command.botId());

        switch (command.action()) {
            case "say", "chat" -> handleSay(server, displayName, command);
            case "status" -> handleStatus(command);
            case "ping" -> handlePing(command);
            default -> handleUnsupported(command);
        }
    }

    private void handleSay(MinecraftServer server, String displayName, BridgeCommand command) {
        String sanitized = sanitizeChatText(command.arg());
        if (sanitized.isEmpty()) {
            return;
        }
        String formatted = "<" + displayName + "> " + sanitized;
        server.getPlayerList().broadcastSystemMessage(Component.literal(formatted), false);
        LOGGER.info("[Chat Bridge] {}", formatted);
    }

    private void handleStatus(BridgeCommand command) {
        WorldContext world = bridgeManager.getActiveWorld();
        if (world == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command_id", command.commandId());
        payload.put("status", "ok");
        payload.put("server", statusSnapshot.getSnapshot());
        bridgeManager.publishEvent(BridgeEvent.forBot(BridgeEventType.BOT_STATUS, world, command.botId(), payload));
    }

    private void handlePing(BridgeCommand command) {
        WorldContext world = bridgeManager.getActiveWorld();
        if (world == null) {
            return;
        }
        Map<String, Object> payload = Map.of(
                "command_id", command.commandId(),
                "pong", true,
                "source_transport", command.sourceTransport()
        );
        bridgeManager.publishEvent(BridgeEvent.forBot(BridgeEventType.BOT_STATUS, world, command.botId(), payload));
    }

    private void handleUnsupported(BridgeCommand command) {
        LOGGER.info("Action '{}' for bot '{}' is queued for Stage 2/3 companion controllers.",
                command.action(), command.botId());
        WorldContext world = bridgeManager.getActiveWorld();
        if (world == null) {
            return;
        }
        Map<String, Object> payload = Map.of(
                "command_id", command.commandId(),
                "status", "unsupported_action",
                "action", command.action()
        );
        bridgeManager.publishEvent(BridgeEvent.forBot(BridgeEventType.BOT_STATUS, world, command.botId(), payload));
    }

    private String resolveDisplayName(String botId) {
        return config.findBot(botId)
                .map(BotProfile::getDisplayName)
                .orElse(botId);
    }

    public static String sanitizeChatText(String raw) {
        if (raw == null) {
            return "";
        }
        String singleLine = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (singleLine.length() > MAX_CHAT_LENGTH) {
            return singleLine.substring(0, MAX_CHAT_LENGTH);
        }
        return singleLine;
    }
}
