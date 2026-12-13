package com.twilight.bots.companion.survival;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable OOP representation of a Minecraft `.nbt` structure blueprint (either dropped into
 * `config/twilight-bots/blueprints/` or loaded from vanilla village structure templates).
 */
public final class NbtBlueprint {
    private static final Set<String> SKIPPED_BLOCKS = Set.of(
            "air", "cave_air", "void_air", "structure_void", "jigsaw", "barrier",
            "light", "water", "lava", "short_grass", "tall_grass", "fern", "large_fern", "dead_bush"
    );

    public record BlockPlacement(BlockPos relativePos, String blockId, Map<String, String> properties) {
    }

    private final String id;
    private final String displayName;
    private final boolean customFile;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final List<BlockPlacement> blocks;
    private final Map<String, Integer> requiredItems;
    private final int totalBlocks;

    public NbtBlueprint(
            String id,
            String displayName,
            boolean customFile,
            int sizeX,
            int sizeY,
            int sizeZ,
            List<BlockPlacement> blocks,
            Map<String, Integer> requiredItems
    ) {
        this.id = id;
        this.displayName = displayName;
        this.customFile = customFile;
        this.sizeX = Math.max(1, sizeX);
        this.sizeY = Math.max(1, sizeY);
        this.sizeZ = Math.max(1, sizeZ);
        this.blocks = List.copyOf(blocks);
        this.requiredItems = Map.copyOf(requiredItems);
        int sum = 0;
        for (int v : requiredItems.values()) {
            sum += v;
        }
        this.totalBlocks = sum;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public boolean customFile() {
        return customFile;
    }

    public int sizeX() {
        return sizeX;
    }

    public int sizeY() {
        return sizeY;
    }

    public int sizeZ() {
        return sizeZ;
    }

    public String dimensionsLabel() {
        return sizeX + "x" + sizeY + "x" + sizeZ;
    }

    public List<BlockPlacement> blocks() {
        return blocks;
    }

    public Map<String, Integer> requiredItems() {
        return requiredItems;
    }

    public int totalBlocks() {
        return totalBlocks;
    }

    public static NbtBlueprint parseFromTag(String id, String displayName, boolean customFile, CompoundTag tag) {
        if (tag == null) {
            return new NbtBlueprint(id, displayName, customFile, 1, 1, 1, List.of(), Map.of());
        }

        ListTag sizeTag = tag.getListOrEmpty("size");
        int sx = sizeTag.size() >= 3 ? sizeTag.getIntOr(0, 1) : 1;
        int sy = sizeTag.size() >= 3 ? sizeTag.getIntOr(1, 1) : 1;
        int sz = sizeTag.size() >= 3 ? sizeTag.getIntOr(2, 1) : 1;

        record PaletteEntry(String blockId, Map<String, String> properties) {
        }

        ListTag paletteTag = tag.getListOrEmpty("palette");
        List<PaletteEntry> palette = new ArrayList<>(paletteTag.size());
        for (int i = 0; i < paletteTag.size(); i++) {
            CompoundTag entryTag = paletteTag.getCompoundOrEmpty(i);
            String rawName = entryTag.getString("Name")
                    .filter(s -> !s.isBlank())
                    .orElseGet(() -> entryTag.getStringOr("id", "minecraft:air"));
            String cleanBlock = stripNamespace(rawName);
            Map<String, String> props = new LinkedHashMap<>();
            CompoundTag propsTag = entryTag.getCompound("Properties")
                    .orElseGet(() -> entryTag.getCompoundOrEmpty("properties"));
            for (String key : propsTag.keySet()) {
                String val = propsTag.getStringOr(key, "");
                if (!val.isBlank()) {
                    props.put(key, val);
                }
            }
            palette.add(new PaletteEntry(cleanBlock, Map.copyOf(props)));
        }

        ListTag blocksTag = tag.getListOrEmpty("blocks");
        List<BlockPlacement> placements = new ArrayList<>();
        Map<String, Integer> rawCounts = new LinkedHashMap<>();

        for (int i = 0; i < blocksTag.size(); i++) {
            CompoundTag blockTag = blocksTag.getCompoundOrEmpty(i);
            int stateIdx = blockTag.getIntOr("state", -1);
            if (stateIdx < 0 || stateIdx >= palette.size()) {
                continue;
            }
            PaletteEntry entry = palette.get(stateIdx);
            if (SKIPPED_BLOCKS.contains(entry.blockId())) {
                continue;
            }
            ListTag posTag = blockTag.getListOrEmpty("pos");
            if (posTag.size() < 3) {
                continue;
            }
            int x = posTag.getIntOr(0, 0);
            int y = posTag.getIntOr(1, 0);
            int z = posTag.getIntOr(2, 0);
            placements.add(new BlockPlacement(new BlockPos(x, y, z), entry.blockId(), entry.properties()));

            if (shouldCountForItemList(entry.blockId(), entry.properties())) {
                String itemId = toSurvivalItemId(entry.blockId());
                if (!itemId.isEmpty()) {
                    rawCounts.merge(itemId, 1, Integer::sum);
                }
            }
        }

        // Build strictly bottom-to-top so roofs, torches, doors, and furniture have support below them
        placements.sort(Comparator
                .comparingInt((BlockPlacement p) -> p.relativePos().getY())
                .thenComparingInt(p -> p.relativePos().getX())
                .thenComparingInt(p -> p.relativePos().getZ()));

        List<Map.Entry<String, Integer>> sortedCounts = new ArrayList<>(rawCounts.entrySet());
        sortedCounts.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        Map<String, Integer> sortedMap = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : sortedCounts) {
            sortedMap.put(e.getKey(), e.getValue());
        }

        return new NbtBlueprint(id, displayName, customFile, sx, sy, sz, placements, sortedMap);
    }

    public static BlockPos rotateRelative(BlockPos rel, Direction facing) {
        if (rel == null) {
            return BlockPos.ZERO;
        }
        Direction dir = (facing != null && facing.getAxis().isHorizontal()) ? facing : Direction.SOUTH;
        return switch (dir) {
            case NORTH -> new BlockPos(-rel.getX(), rel.getY(), -rel.getZ());
            case EAST -> new BlockPos(-rel.getZ(), rel.getY(), rel.getX());
            case WEST -> new BlockPos(rel.getZ(), rel.getY(), -rel.getX());
            default -> rel; // SOUTH
        };
    }

    public static boolean shouldCountForItemList(String blockId, Map<String, String> properties) {
        if (blockId == null || SKIPPED_BLOCKS.contains(blockId)) {
            return false;
        }
        String half = properties == null ? "" : properties.getOrDefault("half", "");
        if ("upper".equalsIgnoreCase(half)) {
            return false;
        }
        String part = properties == null ? "" : properties.getOrDefault("part", "");
        if (blockId.endsWith("_bed") && "head".equalsIgnoreCase(part)) {
            return false;
        }
        return true;
    }

    public static String toSurvivalItemId(String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return "";
        }
        String clean = stripNamespace(blockId);
        return switch (clean) {
            case "wall_torch" -> "torch";
            case "soul_wall_torch" -> "soul_torch";
            case "redstone_wall_torch" -> "redstone_torch";
            case "farmland", "dirt_path", "grass_block", "podzol", "mycelium" -> "dirt";
            case "water_cauldron", "lava_cauldron", "powder_snow_cauldron" -> "cauldron";
            default -> clean.contains("_wall_sign")
                    ? clean.replace("_wall_sign", "_sign")
                    : (clean.contains("_wall_banner") ? clean.replace("_wall_banner", "_banner") : clean);
        };
    }

    private static String stripNamespace(String raw) {
        if (raw == null) return "";
        int colon = raw.indexOf(':');
        return (colon >= 0 ? raw.substring(colon + 1) : raw).trim().toLowerCase(Locale.ROOT);
    }
}
