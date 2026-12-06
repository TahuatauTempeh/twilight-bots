package com.twilight.bots.config;

import java.util.Objects;

/**
 * Configuration for a single external AI bot companion (e.g., Tahucchi, Waguri, Madoka).
 */
public final class BotProfile {
    private final String botId;
    private final String displayName;
    private final String owner;
    private final String skinUrl;
    private final String token;
    private final boolean enabled;
    private final boolean autoJoin;
    private final boolean inviteOnly;

    public BotProfile(
            String botId,
            String displayName,
            String owner,
            String skinUrl,
            String token,
            boolean enabled,
            boolean autoJoin
    ) {
        this(botId, displayName, owner, skinUrl, token, enabled, autoJoin, false);
    }

    public BotProfile(
            String botId,
            String displayName,
            String owner,
            String skinUrl,
            String token,
            boolean enabled,
            boolean autoJoin,
            boolean inviteOnly
    ) {
        this.botId = Objects.requireNonNull(botId, "botId must not be null").trim().toLowerCase();
        this.displayName = displayName == null || displayName.isBlank() ? this.botId : displayName.trim();
        this.owner = owner == null ? "" : owner.trim();
        this.skinUrl = skinUrl == null ? "" : skinUrl.trim();
        this.token = token == null ? "" : token.trim();
        this.enabled = enabled;
        this.autoJoin = autoJoin;
        this.inviteOnly = inviteOnly;
    }

    public String getBotId() {
        return botId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getOwner() {
        return owner;
    }

    public boolean hasOwner() {
        return !owner.isEmpty();
    }

    public boolean isOwner(String playerName) {
        if (owner.isEmpty()) {
            return true;
        }
        return playerName != null && owner.equalsIgnoreCase(playerName.trim());
    }

    public String getSkinUrl() {
        return skinUrl;
    }

    public String getToken() {
        return token;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isAutoJoin() {
        return autoJoin;
    }

    public boolean isInviteOnly() {
        return inviteOnly;
    }

    public boolean hasToken() {
        return !token.isEmpty();
    }

    public BotProfile withToken(String overrideToken) {
        return new BotProfile(botId, displayName, owner, skinUrl, overrideToken, enabled, autoJoin, inviteOnly);
    }

    @Override
    public String toString() {
        return "BotProfile{botId='" + botId + '\''
                + ", displayName='" + displayName + '\''
                + ", owner='" + owner + '\''
                + ", enabled=" + enabled
                + ", autoJoin=" + autoJoin
                + ", inviteOnly=" + inviteOnly
                + ", tokenSet=" + hasToken()
                + '}';
    }
}
