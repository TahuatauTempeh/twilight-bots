package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Realistic 0-token Java crafter & block placer for CompanionEntity:
 * - 2x2 recipes (planks, sticks, crafting_table, torches) craft directly in-hand.
 * - 3x3 recipes (tools, swords, furnace) REQUIRE a real Crafting Table placed in the world!
 *   If none is nearby, the companion crafts/places a real Crafting Table block on solid ground first.
 */
public final class BasicCrafter {
    private static final Set<String> HAND_RECIPES = Set.of(
            "planks", "oak_planks", "stick", "sticks", "crafting_table", "torch", "torches"
    );

    private BasicCrafter() {
    }

    public record CraftResult(boolean ok, String itemId, int craftedCount, String message) {
    }

    public static boolean requiresCraftingTable(String rawQuery) {
        String target = normalizeCraftTarget(rawQuery);
        return !target.isEmpty() && !HAND_RECIPES.contains(target);
    }

    /**
     * Finds a nearby placed Crafting Table within {@code radius} blocks.
     */
    public static BlockPos findNearbyCraftingTable(ServerLevel level, BlockPos origin, int radius) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
                        double distSq = pos.distSqr(origin);
                        if (distSq < bestDistSq) {
                            bestDistSq = distSq;
                            best = pos.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    /**
     * Places a matching BlockItem from the companion's backpack on solid ground right beside them.
     */
    public static BlockPos placeBlockNearSelf(ServerLevel level, CompanionEntity companion, String itemQuery) {
        List<BlockPos> placed = placeBlocksNearSelf(level, companion, itemQuery, 1);
        return placed.isEmpty() ? null : placed.getFirst();
    }

    /**
     * Places up to {@code count} matching BlockItems from the companion's backpack on solid ground nearby.
     */
    public static List<BlockPos> placeBlocksNearSelf(
            ServerLevel level, CompanionEntity companion, String itemQuery, int count
    ) {
        List<BlockPos> placedPositions = new ArrayList<>();
        if (level == null || companion == null || itemQuery == null || itemQuery.isBlank()) {
            return placedPositions;
        }
        int targetCount = Math.max(1, Math.min(16, count));
        BlockState lastPlacedState = null;
        for (int i = 0; i < targetCount; i++) {
            BlockPos placePos = findPlaceableSpot(level, companion, companion.blockPosition());
            if (placePos == null) {
                break;
            }
            Block blockToPlace = consumeMatchingBlockItem(companion, itemQuery);
            if (blockToPlace == null) {
                break;
            }
            BlockState placedState = BlockInteractionHelper.orientBlockToward(
                    blockToPlace.defaultBlockState(), companion.getDirection()
            );
            if (!BlockInteractionHelper.canPlaceWithoutOverlap(level, companion, placePos, placedState)) {
                companion.getBackpack().addItem(new ItemStack(blockToPlace.asItem(), 1));
                break;
            }
            Vec3 lookCenter = Vec3.atCenterOf(placePos);
            companion.getLookControl().setLookAt(lookCenter.x, lookCenter.y, lookCenter.z);
            level.setBlockAndUpdate(placePos, placedState);
            placedPositions.add(placePos);
            lastPlacedState = placedState;
        }
        if (!placedPositions.isEmpty()) {
            companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            companion.playSound(
                    lastPlacedState != null ? lastPlacedState.getSoundType().getPlaceSound() : SoundEvents.WOOD_PLACE,
                    0.85F,
                    1.0F
            );
            companion.notifyStatusChanged();
        }
        return placedPositions;
    }

    /**
     * Automatically places a torch from the companion's backpack at her feet when light level is low (<= 6).
     */
    public static boolean tryPlaceTorchIfDark(ServerLevel level, CompanionEntity companion) {
        if (level == null || companion == null) {
            return false;
        }
        BlockPos feet = companion.blockPosition();
        if (level.getMaxLocalRawBrightness(feet) > 6) {
            return false;
        }
        if (!level.getBlockState(feet).isAir()
                || level.getBlockState(feet.below()).getCollisionShape(level, feet.below()).isEmpty()) {
            return false;
        }
        if (!consumeExact(companion, Items.TORCH, 1)) {
            return false;
        }
        level.setBlockAndUpdate(feet, Blocks.TORCH.defaultBlockState());
        companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        companion.playSound(SoundEvents.WOOD_PLACE, 0.7F, 1.0F);
        companion.notifyStatusChanged();
        return true;
    }

    /**
     * Replants a sapling from the companion's backpack onto dirt/grass after finishing a tree.
     */
    public static boolean tryReplantSapling(ServerLevel level, CompanionEntity companion, BlockPos stumpPos) {
        if (level == null || companion == null || stumpPos == null) {
            return false;
        }
        if (!level.getBlockState(stumpPos).isAir()) {
            return false;
        }
        Block below = level.getBlockState(stumpPos.below()).getBlock();
        if (below != Blocks.DIRT && below != Blocks.GRASS_BLOCK && below != Blocks.PODZOL && below != Blocks.ROOTED_DIRT) {
            return false;
        }
        Block sapling = consumeMatchingBlockItem(companion, "sapling");
        if (sapling == null) {
            return false;
        }
        level.setBlockAndUpdate(stumpPos, sapling.defaultBlockState());
        companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        companion.playSound(SoundEvents.GRASS_PLACE, 0.65F, 1.0F);
        return true;
    }

    /**
     * Ensures a real Crafting Table exists right beside the companion (reusing one within 4 blocks,
     * or crafting & placing a new one from backpack planks/logs).
     */
    public static BlockPos ensureCraftingTablePlaced(ServerLevel level, CompanionEntity companion) {
        BlockPos existing = findNearbyCraftingTable(level, companion.blockPosition(), 4);
        if (existing != null) {
            return existing;
        }
        if (countExact(companion, Items.CRAFTING_TABLE) < 1) {
            CraftResult tableCraft = craftInHandOrAtTable(companion, "crafting_table", 1, false);
            if (!tableCraft.ok()) {
                return null;
            }
        }
        return placeBlockNearSelf(level, companion, "crafting_table");
    }

    public static CraftResult craft(CompanionEntity companion, String rawQuery, int requestedCount, boolean nearTable) {
        return craftInHandOrAtTable(companion, rawQuery, requestedCount, nearTable);
    }

    private static CraftResult craftInHandOrAtTable(
            CompanionEntity companion, String rawQuery, int requestedCount, boolean nearTable
    ) {
        if (companion == null || rawQuery == null || rawQuery.isBlank()) {
            return new CraftResult(false, "", 0, "missing_item_name");
        }
        String target = normalizeCraftTarget(rawQuery);
        if (requiresCraftingTable(target) && !nearTable) {
            return new CraftResult(false, target, 0, "crafting_table_required");
        }

        int times = Math.max(1, Math.min(16, requestedCount));
        int craftedTotal = 0;

        for (int i = 0; i < times; i++) {
            int produced = craftOnce(companion, target);
            if (produced <= 0) {
                break;
            }
            craftedTotal += produced;
        }

        if (craftedTotal <= 0) {
            return new CraftResult(false, target, 0, "missing_ingredients_or_unknown_recipe");
        }
        return new CraftResult(true, target, craftedTotal, "crafted");
    }

    private static int craftOnce(CompanionEntity companion, String target) {
        return switch (target) {
            case "planks", "oak_planks" -> {
                if (!consumeAnyMatching(companion, "_log", 1)) yield 0;
                companion.getBackpack().addItem(new ItemStack(Items.OAK_PLANKS, 4));
                yield 4;
            }
            case "stick", "sticks" -> {
                if (!ensurePlanks(companion, 2)) yield 0;
                if (!consumeAnyMatching(companion, "_planks", 2)) yield 0;
                companion.getBackpack().addItem(new ItemStack(Items.STICK, 4));
                yield 4;
            }
            case "crafting_table" -> {
                if (!ensurePlanks(companion, 4)) yield 0;
                if (!consumeAnyMatching(companion, "_planks", 4)) yield 0;
                companion.getBackpack().addItem(new ItemStack(Items.CRAFTING_TABLE, 1));
                yield 1;
            }
            case "furnace" -> {
                if (!consumeAnyMatching(companion, "cobblestone", 8)) yield 0;
                companion.getBackpack().addItem(new ItemStack(Items.FURNACE, 1));
                yield 1;
            }
            case "chest" -> {
                if (!ensurePlanks(companion, 8)) yield 0;
                if (!consumeAnyMatching(companion, "_planks", 8)) yield 0;
                companion.getBackpack().addItem(new ItemStack(Items.CHEST, 1));
                yield 1;
            }
            case "shield" -> {
                if (countMatching(companion, "iron_ingot") < 1 || !ensurePlanks(companion, 6)) yield 0;
                if (!consumeAnyMatching(companion, "_planks", 6)) yield 0;
                if (!consumeAnyMatching(companion, "iron_ingot", 1)) yield 0;
                companion.getBackpack().addItem(new ItemStack(Items.SHIELD, 1));
                yield 1;
            }
            case "bed", "white_bed" -> {
                if (countMatching(companion, "_wool") < 3 || !ensurePlanks(companion, 3)) yield 0;
                if (!consumeAnyMatching(companion, "_wool", 3)) yield 0;
                if (!consumeAnyMatching(companion, "_planks", 3)) yield 0;
                companion.getBackpack().addItem(new ItemStack(Items.BED.asList().getFirst(), 1));
                yield 1;
            }
            case "torch", "torches" -> {
                boolean hasFuel = countMatching(companion, "coal") >= 1 || countMatching(companion, "charcoal") >= 1;
                if (!hasFuel || !ensureSticks(companion, 1)) yield 0;
                if (!consumeAnyMatching(companion, "coal", 1) && !consumeAnyMatching(companion, "charcoal", 1)) yield 0;
                if (!consumeExact(companion, Items.STICK, 1)) yield 0;
                companion.getBackpack().addItem(new ItemStack(Items.TORCH, 4));
                yield 4;
            }
            case "wooden_sword" -> craftWoodTool(companion, 2, 1, Items.WOODEN_SWORD);
            case "wooden_pickaxe" -> craftWoodTool(companion, 3, 2, Items.WOODEN_PICKAXE);
            case "wooden_axe" -> craftWoodTool(companion, 3, 2, Items.WOODEN_AXE);
            case "wooden_shovel" -> craftWoodTool(companion, 1, 2, Items.WOODEN_SHOVEL);
            case "wooden_hoe" -> craftWoodTool(companion, 2, 2, Items.WOODEN_HOE);
            case "stone_sword" -> craftMineralTool(companion, "cobblestone", 2, 1, Items.STONE_SWORD);
            case "stone_pickaxe" -> craftMineralTool(companion, "cobblestone", 3, 2, Items.STONE_PICKAXE);
            case "stone_axe" -> craftMineralTool(companion, "cobblestone", 3, 2, Items.STONE_AXE);
            case "stone_shovel" -> craftMineralTool(companion, "cobblestone", 1, 2, Items.STONE_SHOVEL);
            case "stone_hoe" -> craftMineralTool(companion, "cobblestone", 2, 2, Items.STONE_HOE);
            case "iron_sword" -> craftMineralTool(companion, "iron_ingot", 2, 1, Items.IRON_SWORD);
            case "iron_pickaxe" -> craftMineralTool(companion, "iron_ingot", 3, 2, Items.IRON_PICKAXE);
            case "iron_axe" -> craftMineralTool(companion, "iron_ingot", 3, 2, Items.IRON_AXE);
            case "iron_shovel" -> craftMineralTool(companion, "iron_ingot", 1, 2, Items.IRON_SHOVEL);
            case "iron_hoe" -> craftMineralTool(companion, "iron_ingot", 2, 2, Items.IRON_HOE);
            case "iron_helmet" -> craftSimpleMineral(companion, "iron_ingot", 5, Items.IRON_HELMET);
            case "iron_chestplate" -> craftSimpleMineral(companion, "iron_ingot", 8, Items.IRON_CHESTPLATE);
            case "iron_leggings" -> craftSimpleMineral(companion, "iron_ingot", 7, Items.IRON_LEGGINGS);
            case "iron_boots" -> craftSimpleMineral(companion, "iron_ingot", 4, Items.IRON_BOOTS);
            default -> 0;
        };
    }

    private static int craftSimpleMineral(CompanionEntity companion, String materialSuffix, int matNeeded, Item output) {
        if (!consumeAnyMatching(companion, materialSuffix, matNeeded)) return 0;
        companion.getBackpack().addItem(new ItemStack(output, 1));
        return 1;
    }

    private static int craftWoodTool(CompanionEntity companion, int planksNeeded, int sticksNeeded, Item output) {
        if (!ensureSticks(companion, sticksNeeded)) return 0;
        if (!ensurePlanks(companion, planksNeeded)) return 0;
        if (countMatching(companion, "_planks") < planksNeeded || countExact(companion, Items.STICK) < sticksNeeded) {
            return 0;
        }
        consumeAnyMatching(companion, "_planks", planksNeeded);
        consumeExact(companion, Items.STICK, sticksNeeded);
        companion.getBackpack().addItem(new ItemStack(output, 1));
        return 1;
    }

    private static int craftMineralTool(
            CompanionEntity companion, String materialSuffix, int matNeeded, int sticksNeeded, Item output
    ) {
        if (countMatching(companion, materialSuffix) < matNeeded) return 0;
        if (!ensureSticks(companion, sticksNeeded)) return 0;
        if (countExact(companion, Items.STICK) < sticksNeeded) return 0;
        consumeAnyMatching(companion, materialSuffix, matNeeded);
        consumeExact(companion, Items.STICK, sticksNeeded);
        companion.getBackpack().addItem(new ItemStack(output, 1));
        return 1;
    }

    private static boolean ensurePlanks(CompanionEntity companion, int needed) {
        while (countMatching(companion, "_planks") < needed) {
            if (!consumeAnyMatching(companion, "_log", 1)) {
                return false;
            }
            companion.getBackpack().addItem(new ItemStack(Items.OAK_PLANKS, 4));
        }
        return true;
    }

    private static boolean ensureSticks(CompanionEntity companion, int needed) {
        while (countExact(companion, Items.STICK) < needed) {
            if (!ensurePlanks(companion, 2)) {
                return false;
            }
            if (!consumeAnyMatching(companion, "_planks", 2)) {
                return false;
            }
            companion.getBackpack().addItem(new ItemStack(Items.STICK, 4));
        }
        return true;
    }

    private static BlockPos findPlaceableSpot(ServerLevel level, CompanionEntity companion, BlockPos origin) {
        int[][] offsets = {
                {1, 0}, {-1, 0}, {0, 1}, {0, -1},
                {1, 1}, {-1, 1}, {1, -1}, {-1, -1},
                {2, 0}, {-2, 0}, {0, 2}, {0, -2},
                {2, 1}, {-2, 1}, {1, 2}, {-1, 2},
                {2, -1}, {-2, -1}, {1, -2}, {-1, -2}
        };
        int[] dyOrder = {0, -1, 1};
        for (int dy : dyOrder) {
            for (int[] off : offsets) {
                BlockPos pos = origin.offset(off[0], dy, off[1]);
                BlockPos below = pos.below();
                if (level.getBlockState(pos).canBeReplaced()
                        && level.getFluidState(pos).isEmpty()
                        && !level.getBlockState(below).getCollisionShape(level, below).isEmpty()
                        && BlockInteractionHelper.canPlaceWithoutOverlap(level, companion, pos, Blocks.STONE.defaultBlockState())) {
                    return pos.immutable();
                }
            }
        }
        return null;
    }

    private static Block consumeMatchingBlockItem(CompanionEntity companion, String rawQuery) {
        String query = normalizeCraftTarget(rawQuery);
        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) {
                continue;
            }
            String id = CompanionInventory.getItemId(stack).toLowerCase();
            if (matchesBlockItemId(id, query)) {
                container.removeItem(i, 1);
                return blockItem.getBlock();
            }
        }
        return null;
    }

    public static boolean matchesBlockItemId(String blockItemId, String normalizedQuery) {
        if (blockItemId == null || blockItemId.isBlank() || normalizedQuery == null || normalizedQuery.isBlank()) {
            return false;
        }
        if ("any_block".equals(normalizedQuery)) {
            return !blockItemId.contains("bed") && !blockItemId.contains("tnt");
        }
        if ("log".equals(normalizedQuery)) {
            return blockItemId.endsWith("_log") || blockItemId.endsWith("_stem");
        }
        if ("planks".equals(normalizedQuery)) {
            return blockItemId.endsWith("_planks");
        }
        if (blockItemId.equals(normalizedQuery)
                || blockItemId.endsWith("_" + normalizedQuery)
                || blockItemId.startsWith(normalizedQuery + "_")) {
            return true;
        }
        if (normalizedQuery.endsWith("s") && normalizedQuery.length() > 3) {
            String singular = normalizedQuery.substring(0, normalizedQuery.length() - 1);
            return blockItemId.equals(singular) || blockItemId.endsWith("_" + singular);
        }
        return false;
    }

    public static boolean hasAnyItemMatching(CompanionEntity companion, String suffix) {
        String mainId = CompanionInventory.getItemId(companion.getMainHandItem());
        if (mainId.endsWith(suffix)) {
            return true;
        }
        return countMatching(companion, suffix) > 0;
    }

    public static int countMatching(CompanionEntity companion, String query) {
        int total = 0;
        for (Map.Entry<String, Integer> entry : companion.getBackpack().summarize().entrySet()) {
            String key = entry.getKey().toLowerCase();
            if (key.equals(query) || key.endsWith(query)) {
                total += entry.getValue();
            }
        }
        return total;
    }

    private static int countExact(CompanionEntity companion, Item item) {
        SimpleContainer container = companion.getBackpack().getContainer();
        int total = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static boolean consumeExact(CompanionEntity companion, Item item, int count) {
        if (countExact(companion, item) < count) {
            return false;
        }
        SimpleContainer container = companion.getBackpack().getContainer();
        int remaining = count;
        for (int i = 0; i < container.getContainerSize() && remaining > 0; i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                int take = Math.min(stack.getCount(), remaining);
                container.removeItem(i, take);
                remaining -= take;
            }
        }
        return remaining == 0;
    }

    private static boolean consumeAnyMatching(CompanionEntity companion, String query, int count) {
        if (countMatching(companion, query) < count) {
            return false;
        }
        SimpleContainer container = companion.getBackpack().getContainer();
        int remaining = count;
        for (int i = 0; i < container.getContainerSize() && remaining > 0; i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) continue;
            String id = CompanionInventory.getItemId(stack).toLowerCase();
            if (id.equals(query) || id.endsWith(query)) {
                int take = Math.min(stack.getCount(), remaining);
                container.removeItem(i, take);
                remaining -= take;
            }
        }
        return remaining == 0;
    }

    public static String normalizeCraftTarget(String raw) {
        if (raw == null) return "";
        String clean = raw.trim().toLowerCase().replace(' ', '_');
        return switch (clean) {
            case "log", "logs", "wood", "woods" -> "log";
            case "block", "blocks", "any_block" -> "any_block";
            case "plank", "planks", "wood_planks", "oak_planks" -> "planks";
            case "cobble", "cobbles", "cobblestones" -> "cobblestone";
            case "stick", "sticks" -> "stick";
            case "sword", "wood_sword" -> "wooden_sword";
            case "pickaxe", "pick", "wood_pickaxe" -> "wooden_pickaxe";
            case "axe", "wood_axe" -> "wooden_axe";
            case "shovel", "wood_shovel" -> "wooden_shovel";
            case "hoe", "wood_hoe" -> "wooden_hoe";
            case "table", "workbench", "craftingtable" -> "crafting_table";
            case "torches" -> "torch";
            case "white_bed", "beds" -> "bed";
            case "chests" -> "chest";
            case "furnaces" -> "furnace";
            case "saplings" -> "sapling";
            default -> clean;
        };
    }
}
