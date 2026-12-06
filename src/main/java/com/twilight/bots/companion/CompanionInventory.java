package com.twilight.bots.companion;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Encapsulates a companion's 27-slot backpack inventory with clean OOP helpers
 * for collecting, summarizing, searching, and dropping items.
 */
public final class CompanionInventory {
    public static final int BACKPACK_SLOTS = 27;

    private Runnable changeListener;
    private final SimpleContainer container = new SimpleContainer(BACKPACK_SLOTS) {
        @Override
        public void setChanged() {
            super.setChanged();
            if (changeListener != null) {
                changeListener.run();
            }
        }
    };

    public void setChangeListener(Runnable changeListener) {
        this.changeListener = changeListener;
    }

    public SimpleContainer getContainer() {
        return container;
    }

    /**
     * Attempts to add {@code stack} into the backpack. Returns any leftover remainder.
     */
    public ItemStack addItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return ItemStack.EMPTY;
        }
        return container.addItem(stack.copy());
    }

    /**
     * Removes up to {@code maxCount} items matching {@code itemQuery} (partial or full item id/name).
     */
    public List<ItemStack> removeMatching(String itemQuery, int maxCount) {
        List<ItemStack> removed = new ArrayList<>();
        boolean matchAll = itemQuery == null || itemQuery.isBlank() || "all".equalsIgnoreCase(itemQuery.trim());
        String normalizedQuery = matchAll ? "" : itemQuery.trim().toLowerCase();
        int remaining = maxCount <= 0 ? Integer.MAX_VALUE : maxCount;

        for (int i = 0; i < container.getContainerSize() && remaining > 0; i++) {
            ItemStack slot = container.getItem(i);
            if (slot.isEmpty()) {
                continue;
            }
            if (!matchAll && !matchesQuery(slot, normalizedQuery)) {
                continue;
            }

            int take = Math.min(slot.getCount(), remaining);
            ItemStack split = container.removeItem(i, take);
            if (!split.isEmpty()) {
                removed.add(split);
                remaining -= split.getCount();
            }
        }
        return removed;
    }

    public List<ItemStack> drainAll() {
        return removeMatching("all", Integer.MAX_VALUE);
    }

    public Map<String, Integer> summarize() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack slot = container.getItem(i);
            if (slot.isEmpty()) {
                continue;
            }
            String id = getItemId(slot);
            counts.merge(id, slot.getCount(), Integer::sum);
        }
        return counts;
    }

    public int getTotalItemCount() {
        int total = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            total += container.getItem(i).getCount();
        }
        return total;
    }

    public static String getItemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "";
        }
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
    }

    private static boolean matchesQuery(ItemStack stack, String normalizedQuery) {
        String id = getItemId(stack).toLowerCase();
        String fullId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().toLowerCase();
        return matchesItemId(id, fullId, normalizedQuery);
    }

    public static boolean matchesItemId(String id, String fullId, String rawQuery) {
        if (id == null || id.isBlank() || rawQuery == null || rawQuery.isBlank()) {
            return false;
        }
        String q = rawQuery.trim().toLowerCase().replace(' ', '_');
        if ("all".equals(q) || "everything".equals(q) || "items".equals(q) || "blocks".equals(q) || "block".equals(q)) {
            return true;
        }
        if ("log".equals(q) || "logs".equals(q) || "wood".equals(q) || "woods".equals(q)) {
            return id.endsWith("_log") || id.endsWith("_stem");
        }
        if ("plank".equals(q) || "planks".equals(q)) {
            return id.endsWith("_planks");
        }
        if ("cobble".equals(q) || "cobbles".equals(q) || "cobblestones".equals(q)) {
            return "cobblestone".equals(id) || "cobbled_deepslate".equals(id);
        }
        if (id.equals(q) || (fullId != null && fullId.equals(q)) || id.contains(q)) {
            return true;
        }
        if (q.endsWith("s") && q.length() > 3) {
            String singular = q.substring(0, q.length() - 1);
            return id.equals(singular) || id.contains(singular);
        }
        return false;
    }
}
