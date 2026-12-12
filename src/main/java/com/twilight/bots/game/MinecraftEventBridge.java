package com.twilight.bots.game;

import com.twilight.bots.bridge.BridgeEvent;
import com.twilight.bots.bridge.BridgeEventType;
import com.twilight.bots.bridge.BridgeManager;
import com.twilight.bots.world.WorldContext;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * Listens to Minecraft gameplay events (chat, join/leave, death, nightfall)
 * and publishes lightweight JSON events to the BridgeManager.
 */
public final class MinecraftEventBridge {
    private static final Set<String> RARE_BLOCKS = Set.of(
            "diamond_ore", "deepslate_diamond_ore",
            "emerald_ore", "deepslate_emerald_ore",
            "ancient_debris"
    );

    private final BridgeManager bridgeManager;
    private final Map<UUID, Set<Identifier>> seenAdvancements = new HashMap<>();
    private final Map<UUID, Long> lastRareFindMs = new HashMap<>();
    private final Map<UUID, Long> lastAdvancementMs = new HashMap<>();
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

        PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
            if (level.isClientSide() || player == null || state == null) {
                return;
            }
            WorldContext world = bridgeManager.getActiveWorld();
            if (world == null) {
                return;
            }
            String blockPath = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
            if (!RARE_BLOCKS.contains(blockPath)) {
                return;
            }
            long now = System.currentTimeMillis();
            UUID uuid = player.getUUID();
            if (now - lastRareFindMs.getOrDefault(uuid, 0L) < 90_000L) {
                return;
            }
            lastRareFindMs.put(uuid, now);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("player", player.getName().getString());
            payload.put("block", blockPath);
            payload.put("x", pos.getX());
            payload.put("y", pos.getY());
            payload.put("z", pos.getZ());
            bridgeManager.publishEvent(BridgeEvent.broadcast(BridgeEventType.RARE_FIND, world, payload));
        });
    }

    public void resetWorldState() {
        this.wasDarkOutside = null;
        this.seenAdvancements.clear();
        this.lastRareFindMs.clear();
        this.lastAdvancementMs.clear();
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

        pollPlayerAdvancements(server, world);
    }

    private void pollPlayerAdvancements(MinecraftServer server, WorldContext world) {
        var manager = server.getAdvancements();
        if (manager == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID uuid = player.getUUID();
            PlayerAdvancements progressMap = player.getAdvancements();
            Set<Identifier> known = seenAdvancements.get(uuid);
            boolean firstSight = (known == null);
            if (firstSight) {
                known = new HashSet<>();
                seenAdvancements.put(uuid, known);
            }
            for (AdvancementHolder holder : manager.getAllAdvancements()) {
                Optional<DisplayInfo> displayOpt = holder.value().display();
                if (displayOpt.isEmpty()) {
                    continue;
                }
                if (!progressMap.getOrStartProgress(holder).isDone()) {
                    continue;
                }
                if (!known.add(holder.id()) || firstSight) {
                    continue;
                }
                if (now - lastAdvancementMs.getOrDefault(uuid, 0L) < 30_000L) {
                    continue;
                }
                lastAdvancementMs.put(uuid, now);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("player", player.getName().getString());
                payload.put("advancement_id", holder.id().toString());
                payload.put("title", displayOpt.get().title().getString());
                bridgeManager.publishEvent(BridgeEvent.broadcast(BridgeEventType.ADVANCEMENT, world, payload));
                break;
            }
        }
    }
}
