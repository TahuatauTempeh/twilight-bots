package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Pure 0-token Java crafter for essential survival items directly from a companion's backpack.
 * Consumes real ingredients and automatically converts logs -> planks -> sticks as needed.
 */
public final class BasicCrafter {
    private BasicCrafter() {
    }

    public record CraftResult(boolean ok, String itemId, int craftedCount, String message) {
    }

    /**
     * Automatically crafts missing starter tools (sword, axe, pickaxe) from backpack logs/cobblestone
     * and equips the best gear. Returns a list of crafted item IDs.
     */
    public static List<String> autoCraftMissingBasics(CompanionEntity companion) {
        List<String> crafted = new ArrayList<>();
        if (companion == null) {
            return crafted;
        }

        boolean hasSword = hasAnyItemMatching(companion, "_sword");
        boolean hasAxe = hasAnyItemMatching(companion, "_axe");
        boolean hasPick = hasAnyItemMatching(companion, "_pickaxe");

        int cobble = countMatching(companion, "cobblestone");
        if (!hasSword) {
            CraftResult res = cobble >= 2
                    ? craft(companion, "stone_sword", 1)
                    : craft(companion, "wooden_sword", 1);
            if (res.ok()) crafted.add(res.itemId());
        }
        if (!hasAxe) {
            CraftResult res = countMatching(companion, "cobblestone") >= 3
                    ? craft(companion, "stone_axe", 1)
                    : craft(companion, "wooden_axe", 1);
            if (res.ok()) crafted.add(res.itemId());
        }
        if (!hasPick) {
            CraftResult res = countMatching(companion, "cobblestone") >= 3
                    ? craft(companion, "stone_pickaxe", 1)
                    : craft(companion, "wooden_pickaxe", 1);
            if (res.ok()) crafted.add(res.itemId());
        }

        if (!crafted.isEmpty()) {
            EquipmentSelector.equipBestGear(companion);
        }
        return crafted;
    }

    public static CraftResult craft(CompanionEntity companion, String rawQuery, int requestedCount) {
        if (companion == null || rawQuery == null || rawQuery.isBlank()) {
            return new CraftResult(false, "", 0, "missing_item_name");
        }
        String target = normalizeCraftTarget(rawQuery);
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
            case "stone_sword" -> craftMineralTool(companion, "cobblestone", 2, 1, Items.STONE_SWORD);
            case "stone_pickaxe" -> craftMineralTool(companion, "cobblestone", 3, 2, Items.STONE_PICKAXE);
            case "stone_axe" -> craftMineralTool(companion, "cobblestone", 3, 2, Items.STONE_AXE);
            case "iron_sword" -> craftMineralTool(companion, "iron_ingot", 2, 1, Items.IRON_SWORD);
            case "iron_pickaxe" -> craftMineralTool(companion, "iron_ingot", 3, 2, Items.IRON_PICKAXE);
            case "iron_axe" -> craftMineralTool(companion, "iron_ingot", 3, 2, Items.IRON_AXE);
            default -> 0;
        };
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
            case "plank", "planks", "wood_planks" -> "planks";
            case "stick", "sticks" -> "stick";
            case "sword", "wood_sword" -> "wooden_sword";
            case "pickaxe", "pick", "wood_pickaxe" -> "wooden_pickaxe";
            case "axe", "wood_axe" -> "wooden_axe";
            case "table", "workbench" -> "crafting_table";
            case "torches" -> "torch";
            default -> clean;
        };
    }
}
