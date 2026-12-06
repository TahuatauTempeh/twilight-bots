package com.twilight.bots.bridge;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable inbound command sent from an external AI bot (via Local HTTP or Supabase)
 * to be executed safely on the Minecraft server thread.
 */
public record BridgeCommand(
        String commandId,
        String botId,
        String action,
        String arg,
        String sourceTransport,
        long receivedAtMs
) {
    public BridgeCommand {
        commandId = (commandId == null || commandId.isBlank()) ? UUID.randomUUID().toString() : commandId.trim();
        botId = (botId == null || botId.isBlank()) ? "default" : botId.trim().toLowerCase();
        action = Objects.requireNonNull(action, "action must not be null").trim().toLowerCase();
        arg = arg == null ? "" : arg.trim();
        sourceTransport = (sourceTransport == null || sourceTransport.isBlank()) ? "unknown" : sourceTransport.trim();
    }

    public static BridgeCommand create(String botId, String action, String arg, String sourceTransport) {
        return new BridgeCommand(
                UUID.randomUUID().toString(),
                botId,
                action,
                arg,
                sourceTransport,
                System.currentTimeMillis()
        );
    }
}
