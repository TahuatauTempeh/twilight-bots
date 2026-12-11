package com.twilight.bots.companion;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Toggleable 0-token Mindcraft-inspired behavior flags for CompanionEntity.
 * Allows players to customize reflexes ("don't fight mobs", "run from mobs",
 * "stop placing torches") while keeping prompt overhead at 0 tokens in default state.
 */
public final class CompanionBehaviorConfig {
    private boolean selfDefense = true;
    private boolean cowardice = false;
    private boolean autoTorch = true;
    private boolean autoPickup = true;
    private boolean autoSleep = true;
    private boolean autoHunt = true;
    private boolean autoProgress = false;

    public boolean isSelfDefense() {
        return selfDefense;
    }

    public boolean isCowardice() {
        return cowardice;
    }

    public boolean isAutoTorch() {
        return autoTorch;
    }

    public boolean isAutoPickup() {
        return autoPickup;
    }

    public boolean isAutoSleep() {
        return autoSleep;
    }

    public boolean isAutoHunt() {
        return autoHunt;
    }

    public boolean isAutoProgress() {
        return autoProgress;
    }

    public void setAutoProgress(boolean autoProgress) {
        this.autoProgress = autoProgress;
    }

    public void applySavedFlags(
            boolean selfDefense,
            boolean cowardice,
            boolean autoTorch,
            boolean autoPickup,
            boolean autoSleep,
            boolean autoHunt,
            boolean autoProgress
    ) {
        this.selfDefense = selfDefense;
        this.cowardice = cowardice;
        this.autoTorch = autoTorch;
        this.autoPickup = autoPickup;
        this.autoSleep = autoSleep;
        this.autoHunt = autoHunt;
        this.autoProgress = autoProgress;
    }

    /**
     * Toggles a named behavior flag. Returns the normalized flag name if recognized, else null.
     */
    public String setFlag(String rawFlag, boolean enabled) {
        if (rawFlag == null || rawFlag.isBlank()) {
            return null;
        }
        String key = rawFlag.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (key) {
            case "self_defense", "fight", "combat", "defense" -> {
                this.selfDefense = enabled;
                if (enabled) this.cowardice = false;
                yield "self_defense";
            }
            case "cowardice", "flee", "passive", "pacifist" -> {
                this.cowardice = enabled;
                if (enabled) this.selfDefense = false;
                yield "cowardice";
            }
            case "auto_torch", "torch", "torches" -> {
                this.autoTorch = enabled;
                yield "auto_torch";
            }
            case "auto_pickup", "pickup", "loot" -> {
                this.autoPickup = enabled;
                yield "auto_pickup";
            }
            case "auto_sleep", "sleep" -> {
                this.autoSleep = enabled;
                yield "auto_sleep";
            }
            case "auto_hunt", "hunt" -> {
                this.autoHunt = enabled;
                yield "auto_hunt";
            }
            case "auto_progress", "progress", "autoprogress" -> {
                this.autoProgress = enabled;
                yield "auto_progress";
            }
            default -> null;
        };
    }

    /**
     * Returns only non-default flags so status JSON & LLM prompts stay 0 extra tokens in default state.
     */
    public Map<String, Boolean> nonDefaultSummary() {
        Map<String, Boolean> overrides = new LinkedHashMap<>();
        if (!selfDefense) overrides.put("self_defense", false);
        if (cowardice) overrides.put("cowardice", true);
        if (!autoTorch) overrides.put("auto_torch", false);
        if (!autoPickup) overrides.put("auto_pickup", false);
        if (!autoSleep) overrides.put("auto_sleep", false);
        if (!autoHunt) overrides.put("auto_hunt", false);
        if (autoProgress) overrides.put("auto_progress", true);
        return overrides;
    }
}
