package com.twilight.bots;

import com.twilight.bots.bridge.BridgeCommand;
import com.twilight.bots.bridge.BridgeEvent;
import com.twilight.bots.bridge.BridgeEventType;
import com.twilight.bots.bridge.BridgeManager;
import com.twilight.bots.config.ConfigManager;
import com.twilight.bots.config.TwilightConfig;
import com.twilight.bots.world.HostType;
import com.twilight.bots.world.WorldContext;
import com.twilight.bots.world.WorldContextManager;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * Main entrypoint for the Twilight Bots Fabric mod.
 * Works uniformly across Singleplayer, Open-to-LAN, and Dedicated Servers
 * via Fabric's unified MinecraftServer lifecycle hooks.
 */
public final class TwilightBotsMod implements ModInitializer {
    public static final String MOD_ID = "twilight-bots";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final int HOST_CHECK_INTERVAL_TICKS = 40;

    private final WorldContextManager worldContextManager = new WorldContextManager();
    private final BridgeManager bridgeManager = new BridgeManager();

    private TwilightConfig config;
    private int tickCounter = 0;

    @Override
    public void onInitialize() {
        ConfigManager configManager = new ConfigManager(FabricLoader.getInstance().getConfigDir());
        this.config = configManager.loadOrCreate();

        LOGGER.info("Initialized {} (bots enabled={}, localBridge={}, supabaseBridge={})",
                MOD_ID,
                config.getEnabledBots().size(),
                config.getLocalBridge().isEnabled(),
                config.getSupabaseBridge().isEnabled());

        ServerLifecycleEvents.SERVER_STARTED.register(this::onServerStarted);
        ServerLifecycleEvents.SERVER_STOPPING.register(this::onServerStopping);
        ServerTickEvents.END_SERVER_TICK.register(this::onEndServerTick);
    }

    private void onServerStarted(MinecraftServer server) {
        this.tickCounter = 0;
        WorldContext worldContext = worldContextManager.resolveForServer(server);
        bridgeManager.start(worldContext);
        bridgeManager.publishEvent(BridgeEvent.broadcast(
                BridgeEventType.WORLD_STARTED,
                worldContext,
                Map.of(
                        "worldName", worldContext.worldName(),
                        "hostType", worldContext.hostType().getWireName(),
                        "hardcore", worldContext.hardcore()
                )
        ));
    }

    private void onEndServerTick(MinecraftServer server) {
        if (!bridgeManager.isRunning()) {
            return;
        }

        bridgeManager.processPendingCommands(command -> handleCommand(server, command));

        tickCounter++;
        if (tickCounter >= HOST_CHECK_INTERVAL_TICKS) {
            tickCounter = 0;
            checkHostModeChange(server);
        }
    }

    private void checkHostModeChange(MinecraftServer server) {
        WorldContext current = bridgeManager.getActiveWorld();
        if (current == null) {
            return;
        }
        HostType detected = worldContextManager.detectHostType(server);
        if (detected != current.hostType()) {
            HostType previous = current.hostType();
            WorldContext updated = current.withHostType(detected);
            bridgeManager.updateWorldContext(updated);
            bridgeManager.publishEvent(BridgeEvent.broadcast(
                    BridgeEventType.HOST_MODE_CHANGED,
                    updated,
                    Map.of(
                            "previousHostType", previous.getWireName(),
                            "hostType", detected.getWireName()
                    )
            ));
            LOGGER.info("World '{}' host mode changed: {} -> {}",
                    updated.worldName(), previous.getWireName(), detected.getWireName());
        }
    }

    private void handleCommand(MinecraftServer server, BridgeCommand command) {
        LOGGER.info("Received bridge command '{}' for bot '{}' via '{}' (arg='{}')",
                command.action(), command.botId(), command.sourceTransport(), command.arg());
    }

    private void onServerStopping(MinecraftServer server) {
        WorldContext worldContext = bridgeManager.getActiveWorld();
        if (worldContext != null) {
            bridgeManager.publishEvent(BridgeEvent.broadcast(
                    BridgeEventType.WORLD_STOPPING,
                    worldContext,
                    Map.of("worldName", worldContext.worldName())
            ));
        }
        bridgeManager.stop();
        LOGGER.info("{} stopped cleanly.", MOD_ID);
    }

    public TwilightConfig getConfig() {
        return config;
    }

    public BridgeManager getBridgeManager() {
        return bridgeManager;
    }
}
