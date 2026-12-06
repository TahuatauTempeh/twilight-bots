package com.twilight.bots;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Main entrypoint for the Twilight Bots Fabric mod.
 * Works uniformly across Singleplayer, Open-to-LAN, and Dedicated Servers
 * via Fabric's unified MinecraftServer lifecycle hooks.
 */
public final class TwilightBotsMod implements ModInitializer {
    public static final String MOD_ID = "twilight-bots";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        LOGGER.info("Initializing {} mod...", MOD_ID);
        ServerLifecycleEvents.SERVER_STARTED.register(this::onServerStarted);
        ServerLifecycleEvents.SERVER_STOPPING.register(this::onServerStopping);
    }

    private void onServerStarted(MinecraftServer server) {
        String hostType = server.isDedicatedServer() ? "dedicated" : "integrated";
        LOGGER.info("{} active on {} server.", MOD_ID, hostType);
    }

    private void onServerStopping(MinecraftServer server) {
        LOGGER.info("{} shutting down cleanly.", MOD_ID);
    }
}
