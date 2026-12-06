package com.twilight.bots.companion;

import java.util.Map;

/**
 * Structured outcome returned by CompanionManager when executing a bot action.
 */
public record ActionResult(boolean handled, boolean ok, String message, Map<String, Object> data) {
    public static ActionResult success(String message, Map<String, Object> data) {
        return new ActionResult(true, true, message, data == null ? Map.of() : Map.copyOf(data));
    }

    public static ActionResult failure(String message) {
        return new ActionResult(true, false, message, Map.of());
    }

    public static ActionResult unhandled() {
        return new ActionResult(false, false, "unhandled", Map.of());
    }
}
