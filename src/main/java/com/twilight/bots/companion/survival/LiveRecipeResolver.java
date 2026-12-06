package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.NormalCraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Queries Minecraft's real live {@link net.minecraft.world.item.crafting.RecipeManager} so companions
 * automatically know and craft EVERY vanilla AND modded crafting recipe with exact ingredients
 * and exact 2x2 hand-grid vs 3x3 Crafting Table requirements (0 hardcoded recipe lists!).
 */
public final class LiveRecipeResolver {
    private LiveRecipeResolver() {
    }

    public record ResolvedRecipe(
            String outputId,
            ItemStack outputTemplate,
            List<Ingredient> ingredients,
            boolean requiresCraftingTable,
            String gridLabel
    ) {
        public Map<String, Integer> summarizeIngredients() {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (Ingredient ingredient : ingredients) {
                String label = describeIngredient(ingredient);
                counts.merge(label, 1, Integer::sum);
            }
            return counts;
        }

        public Map<String, Object> toInfoMap() {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("item", outputId);
            info.put("output_count", outputTemplate.getCount());
            info.put("requires_crafting_table", requiresCraftingTable);
            info.put("grid", gridLabel);
            info.put("ingredients", summarizeIngredients());
            return info;
        }
    }

    public record DynamicCraftOutcome(
            boolean ok,
            String itemId,
            int craftedCount,
            String message,
            Map<String, Object> recipeInfo
    ) {
    }

    /**
     * Finds all matching NormalCraftingRecipe entries (Shaped + Shapeless) from Minecraft's live
     * RecipeManager whose output matches {@code rawQuery}.
     */
    public static List<ResolvedRecipe> findRecipes(MinecraftServer server, String rawQuery) {
        if (server == null || rawQuery == null || rawQuery.isBlank()) {
            return List.of();
        }
        String query = BasicCrafter.normalizeCraftTarget(rawQuery);
        List<ResolvedRecipe> exactMatches = new ArrayList<>();
        List<ResolvedRecipe> suffixMatches = new ArrayList<>();

        for (RecipeHolder<?> holder : server.getRecipeManager().getRecipes()) {
            if (!(holder.value() instanceof NormalCraftingRecipe recipe)) {
                continue;
            }
            ItemStack output;
            try {
                output = recipe.assemble(CraftingInput.EMPTY);
            } catch (RuntimeException ignored) {
                continue;
            }
            if (output.isEmpty()) {
                continue;
            }
            List<Ingredient> ingredients = recipe.placementInfo().ingredients();
            if (ingredients.isEmpty()) {
                continue;
            }

            String outputPath = BuiltInRegistries.ITEM.getKey(output.getItem()).getPath().toLowerCase();
            String outputFull = BuiltInRegistries.ITEM.getKey(output.getItem()).toString().toLowerCase();

            boolean isExact = outputPath.equals(query) || outputFull.equals(query);
            boolean isSuffix = !isExact && (
                    outputPath.endsWith("_" + query)
                            || ("planks".equals(query) && outputPath.endsWith("_planks"))
                            || ("bed".equals(query) && outputPath.endsWith("_bed"))
            );
            if (!isExact && !isSuffix) {
                continue;
            }

            boolean needsTable = computeRequiresTable(recipe, ingredients);
            String gridLabel = describeGrid(recipe, ingredients);
            ResolvedRecipe resolved = new ResolvedRecipe(outputPath, output, ingredients, needsTable, gridLabel);
            if (isExact) {
                exactMatches.add(resolved);
            } else {
                suffixMatches.add(resolved);
            }
        }

        if (!exactMatches.isEmpty()) {
            return exactMatches;
        }
        if (!suffixMatches.isEmpty()) {
            return suffixMatches;
        }
        // Retry singularizing simple English plurals (e.g., "torches" -> "torch", "wooden_swords" -> "wooden_sword")
        if (query.endsWith("es") && query.length() > 4) {
            List<ResolvedRecipe> singularEs = findRecipes(server, query.substring(0, query.length() - 2));
            if (!singularEs.isEmpty()) return singularEs;
        }
        if (query.endsWith("s") && query.length() > 3) {
            return findRecipes(server, query.substring(0, query.length() - 1));
        }
        return List.of();
    }

    public static Optional<ResolvedRecipe> findBestRecipe(MinecraftServer server, CompanionEntity companion, String rawQuery) {
        List<ResolvedRecipe> candidates = findRecipes(server, rawQuery);
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        if (companion != null) {
            for (ResolvedRecipe candidate : candidates) {
                if (hasIngredients(companion, candidate.ingredients())) {
                    return Optional.of(candidate);
                }
            }
        }
        return Optional.of(candidates.getFirst());
    }

    public static boolean requiresCraftingTable(MinecraftServer server, CompanionEntity companion, String rawQuery) {
        Optional<ResolvedRecipe> recipe = findBestRecipe(server, companion, rawQuery);
        return recipe.map(ResolvedRecipe::requiresCraftingTable)
                .orElseGet(() -> BasicCrafter.requiresCraftingTable(rawQuery));
    }

    /**
     * Lightweight check used by WorldScanner to list top useful items craftable from current backpack.
     */
    public static boolean canCraftNow(MinecraftServer server, CompanionEntity companion, String rawQuery) {
        if (server == null || companion == null) return false;
        for (ResolvedRecipe candidate : findRecipes(server, rawQuery)) {
            if (hasIngredients(companion, candidate.ingredients())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Crafts up to {@code requestedCount} iterations of ANY vanilla or modded crafting recipe
     * directly from Minecraft's live RecipeManager, checking 2x2 vs 3x3 Crafting Table rules
     * and atomically consuming real matching ingredients from the companion's backpack!
     */
    public static DynamicCraftOutcome craftFromLiveRecipes(
            MinecraftServer server,
            CompanionEntity companion,
            String rawQuery,
            int requestedCount,
            boolean nearCraftingTable
    ) {
        if (server == null || companion == null || rawQuery == null || rawQuery.isBlank()) {
            return new DynamicCraftOutcome(false, "", 0, "missing_item_name", Map.of());
        }

        List<ResolvedRecipe> candidates = findRecipes(server, rawQuery);
        if (candidates.isEmpty()) {
            return new DynamicCraftOutcome(false, BasicCrafter.normalizeCraftTarget(rawQuery), 0, "unknown_recipe", Map.of());
        }

        int times = Math.max(1, Math.min(16, requestedCount));
        int totalProduced = 0;
        ResolvedRecipe lastMatched = candidates.getFirst();

        for (int i = 0; i < times; i++) {
            ResolvedRecipe chosen = pickCraftableCandidate(server, companion, candidates, nearCraftingTable);
            if (chosen == null) {
                break;
            }
            if (chosen.requiresCraftingTable() && !nearCraftingTable) {
                return new DynamicCraftOutcome(
                        false, chosen.outputId(), totalProduced, "crafting_table_required", chosen.toInfoMap()
                );
            }
            if (!consumeIngredientsAtomically(companion, chosen.ingredients())) {
                break;
            }
            ItemStack crafted = chosen.outputTemplate().copy();
            companion.getBackpack().addItem(crafted);
            totalProduced += crafted.getCount();
            lastMatched = chosen;
        }

        if (totalProduced <= 0) {
            boolean blockedByTable = candidates.stream().allMatch(ResolvedRecipe::requiresCraftingTable) && !nearCraftingTable;
            String missingDetail = blockedByTable
                    ? "crafting_table_required"
                    : describeMissingIngredients(companion, lastMatched);
            return new DynamicCraftOutcome(
                    false,
                    lastMatched.outputId(),
                    0,
                    missingDetail,
                    lastMatched.toInfoMap()
            );
        }

        return new DynamicCraftOutcome(true, lastMatched.outputId(), totalProduced, "crafted", lastMatched.toInfoMap());
    }

    private static ResolvedRecipe pickCraftableCandidate(
            MinecraftServer server,
            CompanionEntity companion,
            List<ResolvedRecipe> candidates,
            boolean nearCraftingTable
    ) {
        for (ResolvedRecipe candidate : candidates) {
            if ((!candidate.requiresCraftingTable() || nearCraftingTable)
                    && hasIngredients(companion, candidate.ingredients())) {
                return candidate;
            }
        }
        // Bounded recursive prerequisite planner (porting Mindcraft's loopingItems cycle guard!)
        for (ResolvedRecipe candidate : candidates) {
            if (candidate.requiresCraftingTable() && !nearCraftingTable) {
                continue;
            }
            Set<String> visiting = new HashSet<>();
            visiting.add(candidate.outputId());
            if (tryPrepareRecursivePrerequisites(server, companion, candidate, nearCraftingTable, visiting, 0)) {
                if (hasIngredients(companion, candidate.ingredients())) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static boolean tryPrepareRecursivePrerequisites(
            MinecraftServer server,
            CompanionEntity companion,
            ResolvedRecipe target,
            boolean nearCraftingTable,
            Set<String> visiting,
            int depth
    ) {
        if (depth >= 3) {
            return false;
        }
        boolean craftedAny = false;
        Map<String, Integer> needed = target.summarizeIngredients();
        for (Map.Entry<String, Integer> entry : needed.entrySet()) {
            String ingredientLabel = entry.getKey();
            int required = entry.getValue();
            if (visiting.contains(ingredientLabel)) {
                continue;
            }
            int safety = 0;
            while (countMatchingLabel(companion, ingredientLabel) < required && safety < 4) {
                safety++;
                String subQuery = mapIngredientLabelToQuery(ingredientLabel);
                if (subQuery == null || visiting.contains(subQuery)) {
                    break;
                }
                if (!craftOnePrerequisite(server, companion, subQuery, nearCraftingTable, visiting, depth + 1)) {
                    break;
                }
                craftedAny = true;
            }
        }
        return craftedAny;
    }

    private static boolean craftOnePrerequisite(
            MinecraftServer server,
            CompanionEntity companion,
            String subQuery,
            boolean nearCraftingTable,
            Set<String> visiting,
            int depth
    ) {
        List<ResolvedRecipe> subRecipes = findRecipes(server, subQuery);
        if (subRecipes.isEmpty()) {
            return false;
        }
        visiting.add(subQuery);
        try {
            for (ResolvedRecipe sub : subRecipes) {
                if (sub.requiresCraftingTable() && !nearCraftingTable) continue;
                if (hasIngredients(companion, sub.ingredients())) {
                    if (consumeIngredientsAtomically(companion, sub.ingredients())) {
                        companion.getBackpack().addItem(sub.outputTemplate().copy());
                        return true;
                    }
                }
            }
            for (ResolvedRecipe sub : subRecipes) {
                if (sub.requiresCraftingTable() && !nearCraftingTable) continue;
                if (tryPrepareRecursivePrerequisites(server, companion, sub, nearCraftingTable, visiting, depth)) {
                    if (hasIngredients(companion, sub.ingredients())
                            && consumeIngredientsAtomically(companion, sub.ingredients())) {
                        companion.getBackpack().addItem(sub.outputTemplate().copy());
                        return true;
                    }
                }
            }
            return false;
        } finally {
            visiting.remove(subQuery);
        }
    }

    private static String mapIngredientLabelToQuery(String label) {
        if (label == null || label.isBlank()) return null;
        String lower = label.toLowerCase();
        if (lower.contains("plank")) return "planks";
        if (lower.contains("stick")) return "stick";
        if (lower.contains("log") || lower.contains("cobblestone") || lower.contains("ore")) return null;
        return lower;
    }

    private static int countMatchingLabel(CompanionEntity companion, String label) {
        int total = 0;
        for (Map.Entry<String, Integer> entry : companion.getBackpack().summarize().entrySet()) {
            String key = entry.getKey().toLowerCase();
            if (key.equals(label) || (label.contains("plank") && key.endsWith("_planks"))
                    || (label.contains("log") && key.endsWith("_log"))) {
                total += entry.getValue();
            }
        }
        return total;
    }

    public static String describeMissingIngredients(CompanionEntity companion, ResolvedRecipe recipe) {
        if (companion == null || recipe == null) {
            return "missing_ingredients";
        }
        Map<String, Integer> needed = recipe.summarizeIngredients();
        List<String> shortList = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : needed.entrySet()) {
            int have = countMatchingLabel(companion, entry.getKey());
            int diff = entry.getValue() - have;
            if (diff > 0) {
                shortList.add(diff + " " + entry.getKey().replace('_', ' '));
            }
        }
        return shortList.isEmpty() ? "missing_ingredients" : "need " + String.join(", ", shortList);
    }

    public static boolean hasIngredients(CompanionEntity companion, List<Ingredient> ingredients) {
        SimpleContainer container = companion.getBackpack().getContainer();
        int[] remainingPerSlot = new int[container.getContainerSize()];
        for (int i = 0; i < remainingPerSlot.length; i++) {
            remainingPerSlot[i] = container.getItem(i).getCount();
        }

        for (Ingredient ingredient : ingredients) {
            boolean matched = false;
            for (int i = 0; i < remainingPerSlot.length; i++) {
                if (remainingPerSlot[i] <= 0) continue;
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty() && ingredient.test(stack)) {
                    remainingPerSlot[i]--;
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return false;
            }
        }
        return true;
    }

    private static boolean consumeIngredientsAtomically(CompanionEntity companion, List<Ingredient> ingredients) {
        SimpleContainer container = companion.getBackpack().getContainer();
        int[] toConsumePerSlot = new int[container.getContainerSize()];
        int[] availablePerSlot = new int[container.getContainerSize()];
        for (int i = 0; i < availablePerSlot.length; i++) {
            availablePerSlot[i] = container.getItem(i).getCount();
        }

        for (Ingredient ingredient : ingredients) {
            boolean matched = false;
            for (int i = 0; i < availablePerSlot.length; i++) {
                if (availablePerSlot[i] <= 0) continue;
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty() && ingredient.test(stack)) {
                    availablePerSlot[i]--;
                    toConsumePerSlot[i]++;
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return false;
            }
        }

        for (int i = 0; i < toConsumePerSlot.length; i++) {
            if (toConsumePerSlot[i] > 0) {
                container.removeItem(i, toConsumePerSlot[i]);
            }
        }
        return true;
    }

    public static boolean computeRequiresTable(NormalCraftingRecipe recipe, List<Ingredient> ingredients) {
        if (recipe instanceof ShapedRecipe shaped) {
            return shaped.getWidth() > 2 || shaped.getHeight() > 2;
        }
        if (recipe instanceof ShapelessRecipe) {
            return ingredients.size() > 4;
        }
        return true;
    }

    private static String describeGrid(NormalCraftingRecipe recipe, List<Ingredient> ingredients) {
        if (recipe instanceof ShapedRecipe shaped) {
            return shaped.getWidth() + "x" + shaped.getHeight();
        }
        return "shapeless(" + ingredients.size() + ")";
    }

    private static String describeIngredient(Ingredient ingredient) {
        List<String> names = ingredient.items()
                .map(Holder::value)
                .map(item -> BuiltInRegistries.ITEM.getKey(item).getPath().toLowerCase())
                .distinct()
                .toList();
        if (names.isEmpty()) {
            return "item";
        }
        if (names.size() == 1) {
            return names.getFirst();
        }
        if (names.stream().allMatch(n -> n.endsWith("_planks"))) return "planks";
        if (names.stream().allMatch(n -> n.endsWith("_log") || n.endsWith("_stem") || n.endsWith("_wood"))) return "log";
        if (names.stream().allMatch(n -> n.endsWith("_wool"))) return "wool";
        if (names.contains("cobblestone") && names.contains("cobbled_deepslate")) return "cobblestone";
        return names.getFirst();
    }
}
