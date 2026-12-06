package com.twilight.bots.bridge;

/**
 * Handles validated inbound bot commands on the Minecraft server thread.
 */
@FunctionalInterface
public interface CommandHandler {
    void handle(BridgeCommand command);
}
