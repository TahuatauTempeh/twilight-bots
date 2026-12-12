package com.twilight.bots.bridge;

/**
 * Standard event types emitted from Minecraft to connected external AI bots.
 */
public enum BridgeEventType {
    WORLD_STARTED("world_started"),
    WORLD_STOPPING("world_stopping"),
    HOST_MODE_CHANGED("host_mode_changed"),
    CHAT("chat"),
    PLAYER_JOIN("player_join"),
    PLAYER_LEAVE("player_leave"),
    PLAYER_DEATH("player_death"),
    LOW_HEALTH("low_health"),
    NIGHTFALL("nightfall"),
    ADVANCEMENT("advancement"),
    RARE_FIND("rare_find"),
    BOT_JOINED("bot_joined"),
    BOT_LEFT("bot_left"),
    BOT_STATUS("bot_status");

    private final String wireName;

    BridgeEventType(String wireName) {
        this.wireName = wireName;
    }

    public String getWireName() {
        return wireName;
    }
}
