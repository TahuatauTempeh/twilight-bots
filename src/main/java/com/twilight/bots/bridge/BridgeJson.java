package com.twilight.bots.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.twilight.bots.world.WorldContext;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared JSON serializer/deserializer for wire messages across all BridgeTransport implementations.
 */
public final class BridgeJson {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private BridgeJson() {
    }

    public static Gson gson() {
        return GSON;
    }

    public static String toJson(Object value) {
        return GSON.toJson(value);
    }

    public static Map<String, Object> toWorldMap(WorldContext world) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("world_id", world.worldId());
        map.put("world_name", world.worldName());
        map.put("host_type", world.hostType().getWireName());
        map.put("hardcore", world.hardcore());
        map.put("loaded_at_ms", world.loadedAtEpochMs());
        return map;
    }

    public static Map<String, Object> toEventMap(BridgeEvent event) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("event_id", event.eventId());
        map.put("event_type", event.type().getWireName());
        map.put("timestamp_ms", event.timestampMs());
        map.put("world_id", event.world().worldId());
        map.put("world_name", event.world().worldName());
        map.put("host_type", event.world().hostType().getWireName());
        if (event.targetBotId() != null) {
            map.put("target_bot_id", event.targetBotId());
        }
        map.put("payload", event.payload());
        return map;
    }

    public static String getString(JsonObject obj, String... keys) {
        if (obj == null) {
            return "";
        }
        for (String key : keys) {
            if (obj.has(key) && !obj.get(key).isJsonNull()) {
                JsonElement el = obj.get(key);
                if (el.isJsonPrimitive()) {
                    return el.getAsString().trim();
                }
            }
        }
        return "";
    }
}
