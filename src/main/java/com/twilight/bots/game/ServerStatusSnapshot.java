package com.twilight.bots.game;

import com.twilight.bots.companion.CompanionManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe snapshot of live Minecraft server and companion state updated periodically
 * on the server thread so background HTTP/Supabase transports never touch MinecraftServer off-thread.
 */
public final class ServerStatusSnapshot {
    private final AtomicReference<Map<String, Object>> latest = new AtomicReference<>(Map.of());

    public void updateFromServer(MinecraftServer server, CompanionManager companionManager) {
        if (server == null) {
            return;
        }
        List<String> players = server.getPlayerList().getPlayers()
                .stream()
                .map(player -> player.getName().getString())
                .toList();

        ServerLevel overworld = server.overworld();
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("player_count", players.size());
        snapshot.put("online_players", players);
        if (overworld != null) {
            snapshot.put("is_dark_outside", overworld.isDarkOutside());
            snapshot.put("overworld_time", overworld.getOverworldClockTime());
        }
        if (companionManager != null) {
            snapshot.put("companions", companionManager.buildAllStatuses());
        }
        snapshot.put("updated_at_ms", System.currentTimeMillis());
        latest.set(Map.copyOf(snapshot));
    }

    public Map<String, Object> getSnapshot() {
        return latest.get();
    }

    public void clear() {
        latest.set(Map.of());
    }
}
