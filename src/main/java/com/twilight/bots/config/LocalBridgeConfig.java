package com.twilight.bots.config;

/**
 * Configuration for the embedded Local HTTP Bridge (used by locally hosted bots like Waguri & Madoka).
 */
public final class LocalBridgeConfig {
    public static final String DEFAULT_BIND_HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 3030;

    private final boolean enabled;
    private final String bindHost;
    private final int port;
    private final boolean requireToken;

    public LocalBridgeConfig(boolean enabled, String bindHost, int port, boolean requireToken) {
        this.enabled = enabled;
        this.bindHost = (bindHost == null || bindHost.isBlank()) ? DEFAULT_BIND_HOST : bindHost.trim();
        this.port = (port > 0 && port <= 65535) ? port : DEFAULT_PORT;
        this.requireToken = requireToken;
    }

    public static LocalBridgeConfig createDefault() {
        return new LocalBridgeConfig(true, DEFAULT_BIND_HOST, DEFAULT_PORT, false);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String getBindHost() {
        return bindHost;
    }

    public int getPort() {
        return port;
    }

    public boolean isRequireToken() {
        return requireToken;
    }

    public LocalBridgeConfig withPort(int overridePort) {
        return new LocalBridgeConfig(enabled, bindHost, overridePort, requireToken);
    }

    @Override
    public String toString() {
        return "LocalBridgeConfig{enabled=" + enabled
                + ", bindHost='" + bindHost + '\''
                + ", port=" + port
                + ", requireToken=" + requireToken
                + '}';
    }
}
