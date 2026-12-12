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
    BUILD("build"),
    RANCH("ranch"),
    FISH("fish"),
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

    /**
     * Converts transient task modes (whose active task payloads are not persisted across restarts)
     * back to {@link #ROAM}, while keeping persistent stance modes intact.
     */
    public static CompanionMode sanitizeForRestore(CompanionMode mode) {
        if (mode == null) {
            return ROAM;
        }
        return switch (mode) {
            case ROAM, FOLLOW, GUARD, STAY, SIT, IDLE -> mode;
            default -> ROAM;
        };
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
