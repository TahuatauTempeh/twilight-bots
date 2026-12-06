package com.twilight.bots.game;

import com.twilight.bots.bridge.BridgeEvent;
import com.twilight.bots.bridge.BridgeEventType;
import com.twilight.bots.bridge.BridgeManager;
import com.twilight.bots.world.WorldContext;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * Listens to Minecraft gameplay events (chat, join/leave, death, nightfall)
 * and publishes lightweight JSON events to the BridgeManager.
 */
public final class MinecraftEventBridge {
    private final BridgeManager bridgeManager;
    private BiConsumer<ServerPlayer, String> onPlayerChatHook;
    private boolean registered = false;
    private Boolean wasDarkOutside = null;

    public MinecraftEventBridge(BridgeManager bridgeManager) {
        this.bridgeManager = Objects.requireNonNull(bridgeManager, "bridgeManager must not be null");
    }

    public void setOnPlayerChatHook(BiConsumer<ServerPlayer, String> onPlayerChatHook) {
        this.onPlayerChatHook = onPlayerChatHook;
    }

    public void registerHooks() {
        if (registered) {
            return;
        }
        registered = true;

        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            WorldContext world = bridgeManager.getActiveWorld();
            if (world == null || sender == null) {
                return;
            }
            String text = message.signedContent();
            if (onPlayerChatHook != null) {
                onPlayerChatHook.accept(sender, text);
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("sender", sender.getName().getString());
            payload.put("sender_uuid", sender.getStringUUID());
            payload.put("message", text);
            bridgeManager.publishEvent(BridgeEvent.broadcast(BridgeEventType.CHAT, world, payload));
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            WorldContext world = bridgeManager.getActiveWorld();
            if (world == null) {
                return;
            }
            ServerPlayer player = handler.getPlayer();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("player", player.getName().getString());
            payload.put("player_uuid", player.getStringUUID());
            bridgeManager.publishEvent(BridgeEvent.broadcast(BridgeEventType.PLAYER_JOIN, world, payload));
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            WorldContext world = bridgeManager.getActiveWorld();
            if (world == null) {
                return;
            }
            ServerPlayer player = handler.getPlayer();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("player", player.getName().getString());
            payload.put("player_uuid", player.getStringUUID());
            bridgeManager.publishEvent(BridgeEvent.broadcast(BridgeEventType.PLAYER_LEAVE, world, payload));
        });

        ServerLivingEntityEvents.AFTER_DEATH.register((entity, damageSource) -> {
            if (!(entity instanceof ServerPlayer player)) {
                return;
            }
            WorldContext world = bridgeManager.getActiveWorld();
            if (world == null) {
                return;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("player", player.getName().getString());
            payload.put("player_uuid", player.getStringUUID());
            payload.put("cause", damageSource.getLocalizedDeathMessage(player).getString());
            payload.put("x", Math.round(player.getX()));
            payload.put("y", Math.round(player.getY()));
            payload.put("z", Math.round(player.getZ()));
            bridgeManager.publishEvent(BridgeEvent.broadcast(BridgeEventType.PLAYER_DEATH, world, payload));
        });
    }

    public void resetWorldState() {
        this.wasDarkOutside = null;
    }

    /**
     * Checks whether the Overworld transitioned from day to night and emits a single
     * NIGHTFALL event per transition to avoid spamming external LLM bots.
     */
    public void pollEnvironmentTransitions(MinecraftServer server) {
        WorldContext world = bridgeManager.getActiveWorld();
        if (world == null || server == null) {
            return;
        }
        ServerLevel overworld = server.overworld();
        if (overworld == null) {
            return;
        }

        boolean isDark = overworld.isDarkOutside();
        if (wasDarkOutside != null && !wasDarkOutside && isDark) {
            Map<String, Object> payload = Map.of(
                    "overworld_time", overworld.getOverworldClockTime(),
                    "is_dark_outside", true
            );
            bridgeManager.publishEvent(BridgeEvent.broadcast(BridgeEventType.NIGHTFALL, world, payload));
        }
        wasDarkOutside = isDark;
    }
}
