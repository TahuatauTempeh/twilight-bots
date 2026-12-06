package com.twilight.bots.companion;

/**
 * High-level movement and behavior modes executed natively in Java (0 LLM tokens).
 */
public enum CompanionMode {
    IDLE("idle"),
    ROAM("roam"),
    FOLLOW("follow"),
    COME("come"),
    STAY("stay"),
    SIT("sit"),
    GUARD("guard"),
    ATTACK("attack"),
    MINE("mine"),
    CRAFT("craft"),
    CHEST("chest"),
    SMELT("smelt"),
    DIG("dig"),
    FARM("farm"),
    GOTO("goto"),
    SLEEP("sleep"),
    RECOVER("recover"),
    HUNT("hunt");

    private final String wireName;

    CompanionMode(String wireName) {
        this.wireName = wireName;
    }

    public String getWireName() {
        return wireName;
    }

    public static CompanionMode fromWireName(String raw) {
        if (raw == null || raw.isBlank()) {
            return IDLE;
        }
        String normalized = raw.trim().toLowerCase();
        for (CompanionMode mode : values()) {
            if (mode.wireName.equals(normalized)) {
                return mode;
            }
        }
        return switch (normalized) {
            case "free", "wander", "auto" -> ROAM;
            case "here" -> COME;
            case "stop", "stand" -> STAY;
            default -> IDLE;
        };
    }
}
