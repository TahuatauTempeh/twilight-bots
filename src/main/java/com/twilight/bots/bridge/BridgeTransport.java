package com.twilight.bots.bridge;

import com.twilight.bots.world.WorldContext;

import java.util.function.Consumer;

/**
 * Pluggable transport abstraction (Strategy Pattern) allowing Twilight Bots to run
 * Supabase Relay, Local HTTP Bridge, or both simultaneously using the exact same protocol.
 */
public interface BridgeTransport {
    /**
     * Human-readable unique name for logging and diagnostics (e.g., "local-http", "supabase").
     */
    String getName();

    /**
     * Whether this transport is enabled in the active configuration.
     */
    boolean isEnabled();

    /**
     * Starts the transport when a Minecraft world starts.
     * Inbound commands must be forwarded to {@code commandSink} (thread-safe).
     */
    void start(WorldContext worldContext, Consumer<BridgeCommand> commandSink);

    /**
     * Publishes an outbound Minecraft event to external bot listeners.
     * Implementations must be non-blocking or handle their own background dispatch.
     */
    void publishEvent(BridgeEvent event);

    /**
     * Stops the transport cleanly when the world stops or server shuts down.
     */
    void stop();
}
