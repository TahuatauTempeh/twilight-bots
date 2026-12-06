package com.twilight.bots.world;

/**
 * Describes how the current Minecraft world is being hosted.
 */
public enum HostType {
    SINGLEPLAYER("singleplayer"),
    LAN("lan"),
    DEDICATED("dedicated");

    private final String wireName;

    HostType(String wireName) {
        this.wireName = wireName;
    }

    public String getWireName() {
        return wireName;
    }
}
