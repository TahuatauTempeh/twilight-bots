package com.twilight.bots;

import com.twilight.bots.bridge.BridgeEvent;
import com.twilight.bots.bridge.BridgeEventType;
import com.twilight.bots.bridge.BridgeManager;
import com.twilight.bots.bridge.LocalHttpTransport;
import com.twilight.bots.bridge.SupabaseRelayTransport;
import com.twilight.bots.companion.CompanionManager;
import com.twilight.bots.companion.CompanionRegistry;
import com.twilight.bots.config.ConfigManager;
import com.twilight.bots.config.TwilightConfig;
import com.twilight.bots.game.CommandRouter;
import com.twilight.bots.game.MinecraftEventBridge;
import com.twilight.bots.game.NaturalChatCommandParser;
import com.twilight.bots.game.ServerStatusSnapshot;
import com.twilight.bots.game.TwilightCommands;
import com.twilight.bots.world.HostType;
import com.twilight.bots.world.WorldContext;
import com.twilight.bots.world.WorldContextManager;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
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

    private static final int PERIODIC_CHECK_INTERVAL_TICKS = 40;

    private static volatile TwilightBotsMod instance;

    private final WorldContextManager worldContextManager = new WorldContextManager();
    private final BridgeManager bridgeManager = new BridgeManager();
    private final ServerStatusSnapshot statusSnapshot = new ServerStatusSnapshot();
    private final MinecraftEventBridge eventBridge = new MinecraftEventBridge(bridgeManager);

    private TwilightConfig config;
    private CompanionManager companionManager;
    private CommandRouter commandRouter;
    private int tickCounter = 0;

    @Override
    public void onInitialize() {
        instance = this;
        CompanionRegistry.register();

        ConfigManager configManager = new ConfigManager(FabricLoader.getInstance().getConfigDir());
        this.config = configManager.loadOrCreate();
        this.companionManager = new CompanionManager(config);
        this.companionManager.setLowHealthListener(companion -> {
            WorldContext world = bridgeManager.getActiveWorld();
            if (world != null) {
                bridgeManager.publishEvent(BridgeEvent.forBot(
                        BridgeEventType.LOW_HEALTH,
                        world,
                        companion.getBotId(),
                        companion.toStatusMap()
                ));
            }
        });
        this.companionManager.setJoinListener(companion -> {
            WorldContext world = bridgeManager.getActiveWorld();
            if (world != null) {
                bridgeManager.publishEvent(BridgeEvent.forBot(
                        BridgeEventType.BOT_JOINED,
                        world,
                        companion.getBotId(),
                        Map.of(
                                "bot_id", companion.getBotId(),
                                "display_name", companion.getCustomName() != null
                                        ? companion.getCustomName().getString()
                                        : companion.getBotId(),
                                "world_name", world.worldName(),
                                "host_type", world.hostType().getWireName(),
                                "companion", companion.toStatusMap()
                        )
                ));
            }
        });
        this.companionManager.setLeaveListener(botId -> {
            WorldContext world = bridgeManager.getActiveWorld();
            if (world != null) {
                bridgeManager.publishEvent(BridgeEvent.forBot(
                        BridgeEventType.BOT_LEFT,
                        world,
                        botId,
                        Map.of(
                                "bot_id", botId,
                                "world_name", world.worldName()
                        )
                ));
            }
        });
        this.companionManager.setStatusSyncListener(companion -> {
            WorldContext world = bridgeManager.getActiveWorld();
            if (world != null) {
                bridgeManager.publishEvent(BridgeEvent.forBot(
                        BridgeEventType.BOT_STATUS,
                        world,
                        companion.getBotId(),
                        Map.of(
                                "status", "sync",
                                "companion", companion.toStatusMap()
                        )
                ));
            }
        });
        this.commandRouter = new CommandRouter(config, bridgeManager, statusSnapshot, companionManager);

        bridgeManager.registerTransport(new LocalHttpTransport(config, bridgeManager, statusSnapshot::getSnapshot));
        bridgeManager.registerTransport(new SupabaseRelayTransport(config.getSupabaseBridge()));
        eventBridge.setOnPlayerChatHook((sender, text) -> {
            if (sender.level() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
                NaturalChatCommandParser.tryExecuteFromChat(
                        serverLevel.getServer(), companionManager, sender, text);
            }
            for (var companion : companionManager.getActiveCompanions().values()) {
                companion.notifyStatusChanged();
            }
        });
        eventBridge.registerHooks();
        TwilightCommands.register(companionManager, bridgeManager);

        // Auto-reattach invited companions or clean up leftover uninvited chunk entities
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (entity instanceof com.twilight.bots.companion.CompanionEntity companion) {
                companionManager.onEntityLoaded(companion);
            }
        });

        // Spawn autoJoin companions when the first player joins so bots appear right beside them.
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                companionManager.autoJoinConfiguredBots(server));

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
        eventBridge.resetWorldState();
        statusSnapshot.updateFromServer(server, companionManager);

        WorldContext worldContext = worldContextManager.resolveForServer(server);
        bridgeManager.start(worldContext);
        bridgeManager.publishEvent(BridgeEvent.broadcast(
                BridgeEventType.WORLD_STARTED,
                worldContext,
                Map.of(
                        "world_name", worldContext.worldName(),
                        "host_type", worldContext.hostType().getWireName(),
                        "hardcore", worldContext.hardcore()
                )
        ));
    }

    private void onEndServerTick(MinecraftServer server) {
        if (!bridgeManager.isRunning()) {
            return;
        }

        bridgeManager.processPendingCommands(command -> commandRouter.handle(server, command));

        tickCounter++;
        if (tickCounter >= PERIODIC_CHECK_INTERVAL_TICKS) {
            tickCounter = 0;
            companionManager.tickPendingRespawns(server);
            companionManager.tickQueuedSteps(server);
            statusSnapshot.updateFromServer(server, companionManager);
            checkHostModeChange(server);
            eventBridge.pollEnvironmentTransitions(server);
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
                            "previous_host_type", previous.getWireName(),
                            "host_type", detected.getWireName()
                    )
            ));
            LOGGER.info("World '{}' host mode changed: {} -> {}",
                    updated.worldName(), previous.getWireName(), detected.getWireName());
        }
    }

    private void onServerStopping(MinecraftServer server) {
        WorldContext worldContext = bridgeManager.getActiveWorld();
        if (worldContext != null) {
            bridgeManager.publishEvent(BridgeEvent.broadcast(
                    BridgeEventType.WORLD_STOPPING,
                    worldContext,
                    Map.of("world_name", worldContext.worldName())
            ));
        }
        companionManager.despawnAll(server);
        bridgeManager.stop();
        statusSnapshot.clear();
        eventBridge.resetWorldState();
        LOGGER.info("{} stopped cleanly.", MOD_ID);
    }

    public static TwilightBotsMod getInstance() {
        return instance;
    }

    public TwilightConfig getConfig() {
        return config;
    }

    public BridgeManager getBridgeManager() {
        return bridgeManager;
    }

    public CompanionManager getCompanionManager() {
        return companionManager;
    }
}
