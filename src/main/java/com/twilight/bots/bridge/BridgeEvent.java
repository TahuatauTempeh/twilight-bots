package com.twilight.bots.bridge;

import com.twilight.bots.world.WorldContext;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable outbound event sent from Minecraft to one or all connected AI bots.
 */
public record BridgeEvent(
        String eventId,
        BridgeEventType type,
        long timestampMs,
        WorldContext world,
        String targetBotId,
        Map<String, Object> payload
) {
    public BridgeEvent {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(world, "world must not be null");
        targetBotId = (targetBotId == null || targetBotId.isBlank()) ? null : targetBotId.trim().toLowerCase();
        payload = payload == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(payload));
    }

    public static BridgeEvent broadcast(BridgeEventType type, WorldContext world, Map<String, Object> payload) {
        return new BridgeEvent(
                UUID.randomUUID().toString(),
                type,
                System.currentTimeMillis(),
                world,
                null,
                payload
        );
    }

    public static BridgeEvent forBot(
            BridgeEventType type,
            WorldContext world,
            String targetBotId,
            Map<String, Object> payload
    ) {
        return new BridgeEvent(
                UUID.randomUUID().toString(),
                type,
                System.currentTimeMillis(),
                world,
                targetBotId,
                payload
        );
    }

    public boolean isBroadcast() {
        return targetBotId == null;
    }
}
