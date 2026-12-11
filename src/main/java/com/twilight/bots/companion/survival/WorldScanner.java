package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight 0-lag environmental vision scanner for CompanionEntity (with 8s per-bot cache).
 */
public final class WorldScanner {
    private static final int SCAN_RADIUS_XZ = 7;
    private static final int SCAN_RADIUS_Y = 3;
    private static final long CACHE_TTL_MS = 8_000L;
    private static final List<String> QUICK_CRAFT_CHECKS = List.of(
            "crafting_table", "torch", "stick", "wooden_pickaxe", "stone_pickaxe",
            "wooden_sword", "stone_sword", "furnace", "chest", "bread"
    );

    private record CachedScan(long timestampMs, Map<String, Object> data) {
    }

    private static final Map<UUID, CachedScan> SCAN_CACHE = new ConcurrentHashMap<>();

    private WorldScanner() {
    }

    public static void clearCache() {
        SCAN_CACHE.clear();
    }

    public static Map<String, Object> scan(CompanionEntity companion) {
        if (companion == null || !(companion.level() instanceof ServerLevel level)) {
            return Map.of();
        }
        long now = System.currentTimeMillis();
        CachedScan cached = SCAN_CACHE.get(companion.getUUID());
        if (cached != null && (now - cached.timestampMs()) < CACHE_TTL_MS) {
            return cached.data();
        }
        Map<String, Object> result = new LinkedHashMap<>();

        BlockPos origin = companion.blockPosition();
        result.put("time", level.isDarkOutside() ? "night" : "day");
        result.put("can_see_sky", level.canSeeSky(origin));
        result.put("light_level", level.getMaxLocalRawBrightness(origin));
        level.getBiome(origin).unwrapKey().ifPresent(key ->
                result.put("biome", key.identifier().getPath())
        );
        if (level.isThundering()) {
            result.put("weather", "thunderstorm");
        } else if (level.isRaining()) {
            result.put("weather", "rain");
        }
        String standingOn = BuiltInRegistries.BLOCK.getKey(level.getBlockState(origin.below()).getBlock()).getPath();
        result.put("standing_on", standingOn);

        Map<String, Double> nearestNotableBlocks = new LinkedHashMap<>();
        for (int dx = -SCAN_RADIUS_XZ; dx <= SCAN_RADIUS_XZ; dx++) {
            for (int dy = -SCAN_RADIUS_Y; dy <= SCAN_RADIUS_Y; dy++) {
                for (int dz = -SCAN_RADIUS_XZ; dz <= SCAN_RADIUS_XZ; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) {
                        continue;
                    }
                    String category = classifyNotableBlock(state);
                    if (category == null) {
                        continue;
                    }
                    double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    nearestNotableBlocks.merge(category, dist, Math::min);
                }
            }
        }

        List<String> blockSummary = nearestNotableBlocks.entrySet().stream()
                .sorted(Map.Entry.comparingByValue())
                .limit(8)
                .map(e -> e.getKey() + " (" + Math.round(e.getValue()) + "b)")
                .toList();
        result.put("nearby_blocks", blockSummary);

        List<String> players = level.getEntitiesOfClass(
                        Player.class,
                        companion.getBoundingBox().inflate(18.0, 8.0, 18.0),
                        p -> p.isAlive() && !p.isSpectator()
                ).stream()
                .sorted(Comparator.comparingDouble(companion::distanceToSqr))
                .limit(5)
                .map(p -> p.getName().getString() + " (" + Math.round(companion.distanceTo(p)) + "b)")
                .toList();
        result.put("nearby_players", players);

        List<String> mobs = new ArrayList<>();
        level.getEntitiesOfClass(
                        Monster.class,
                        companion.getBoundingBox().inflate(16.0, 6.0, 16.0),
                        LivingEntity::isAlive
                ).stream()
                .sorted(Comparator.comparingDouble(companion::distanceToSqr))
                .limit(4)
                .forEach(m -> mobs.add(entityTypePath(m) + " (" + Math.round(companion.distanceTo(m)) + "b)"));
        result.put("nearby_hostiles", mobs);

        List<String> animals = level.getEntitiesOfClass(
                        Animal.class,
                        companion.getBoundingBox().inflate(16.0, 6.0, 16.0),
                        LivingEntity::isAlive
                ).stream()
                .sorted(Comparator.comparingDouble(companion::distanceToSqr))
                .limit(4)
                .map(a -> entityTypePath(a) + " (" + Math.round(companion.distanceTo(a)) + "b)")
                .toList();
        result.put("nearby_animals", animals);

        List<String> craftableNow = new ArrayList<>();
        for (String item : QUICK_CRAFT_CHECKS) {
            if (craftableNow.size() >= 5) break;
            if (LiveRecipeResolver.canCraftNow(level.getServer(), companion, item)) {
                craftableNow.add(item);
            }
        }
        if (!craftableNow.isEmpty()) {
            result.put("craftable_now", craftableNow);
        }

        Map<String, Object> immutable = Map.copyOf(result);
        if (SCAN_CACHE.size() > 32) {
            SCAN_CACHE.entrySet().removeIf(e -> (now - e.getValue().timestampMs()) > 60_000L);
        }
        SCAN_CACHE.put(companion.getUUID(), new CachedScan(now, immutable));
        return immutable;
    }

    private static String classifyNotableBlock(BlockState state) {
        if (state.is(Blocks.CRAFTING_TABLE)) return "crafting_table";
        if (state.is(Blocks.FURNACE) || state.is(Blocks.BLAST_FURNACE) || state.is(Blocks.SMOKER)) return "furnace";
        if (state.is(Blocks.CHEST) || state.is(Blocks.BARREL)) return "chest";
        if (state.getBlock() instanceof BedBlock) return "bed";
        if (state.is(Blocks.WATER)) return "water";

        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().toLowerCase();
        if (path.endsWith("_log")) return path;
        if (path.endsWith("_ore")) return path;
        return null;
    }

    private static String entityTypePath(LivingEntity entity) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath().toLowerCase();
    }
}
