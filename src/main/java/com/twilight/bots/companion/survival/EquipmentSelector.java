package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/**
 * Pure Java equipment evaluator that equips the best available armor, shield,
 * and melee weapon from a companion's backpack (compatible with vanilla & modded gear).
 */
public final class EquipmentSelector {
    private static final List<EquipmentSlot> ARMOR_SLOTS = List.of(
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET
    );

    private EquipmentSelector() {
    }

    public static int equipBestGear(CompanionEntity companion) {
        int equippedCount = equipBestArmorAndShield(companion);
        if (equipBestWeapon(companion)) {
            equippedCount++;
        }
        return equippedCount;
    }

    /**
     * Equips only armor and shield without overwriting the companion's active work tool
     * (prevents tool-thrashing mid-mining when picking up cobblestone/logs!).
     */
    public static int equipBestArmorAndShield(CompanionEntity companion) {
        int equippedCount = 0;
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            if (equipBestArmorForSlot(companion, slot)) {
                equippedCount++;
            }
        }
        if (ensureGoldArmorInNether(companion)) {
            equippedCount++;
        }
        if (equipOffhandDefense(companion)) {
            equippedCount++;
        }
        return equippedCount;
    }

    /**
     * Ensures at least one golden armor piece is worn while inside the Nether so Piglins stay peaceful.
     */
    public static boolean ensureGoldArmorInNether(CompanionEntity companion) {
        if (companion == null || companion.level() == null || companion.level().dimension() != Level.NETHER) {
            return false;
        }
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            String equippedId = CompanionInventory.getItemId(companion.getItemBySlot(slot)).toLowerCase();
            if (equippedId.startsWith("golden_")) {
                return false;
            }
        }
        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack candidate = container.getItem(i);
            if (candidate.isEmpty()) continue;
            String id = CompanionInventory.getItemId(candidate).toLowerCase();
            if (!id.startsWith("golden_")) continue;
            Equippable eq = candidate.get(DataComponents.EQUIPPABLE);
            if (eq == null || !ARMOR_SLOTS.contains(eq.slot())) continue;
            ItemStack chosen = container.removeItem(i, 1);
            ItemStack prev = companion.getItemBySlot(eq.slot());
            if (!prev.isEmpty()) {
                companion.getBackpack().addItem(prev);
            }
            companion.setItemSlot(eq.slot(), chosen);
            companion.recordReflex("wore gold armor in Nether");
            return true;
        }
        return false;
    }

    public static boolean equipBestWeapon(CompanionEntity companion) {
        SimpleContainer container = companion.getBackpack().getContainer();
        ItemStack current = companion.getItemBySlot(EquipmentSlot.MAINHAND);
        int bestScore = scoreWeapon(current);
        int bestIndex = -1;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack candidate = container.getItem(i);
            if (candidate.isEmpty()) {
                continue;
            }
            int score = scoreWeapon(candidate);
            if (score > bestScore) {
                bestScore = score;
                bestIndex = i;
            }
        }

        if (bestIndex < 0) {
            return bestScore > 0;
        }
        ItemStack chosen = container.removeItem(bestIndex, 1);
        if (!current.isEmpty()) {
            companion.getBackpack().addItem(current);
        }
        companion.setItemSlot(EquipmentSlot.MAINHAND, chosen);
        return true;
    }

    public static boolean hasMeleeWeapon(CompanionEntity companion) {
        if (scoreMeleeWeapon(companion.getItemBySlot(EquipmentSlot.MAINHAND)) > 0) {
            return true;
        }
        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (scoreMeleeWeapon(container.getItem(i)) > 0) {
                return true;
            }
        }
        return false;
    }

    public static boolean equipBestMeleeWeapon(CompanionEntity companion) {
        SimpleContainer container = companion.getBackpack().getContainer();
        ItemStack current = companion.getItemBySlot(EquipmentSlot.MAINHAND);
        int bestScore = scoreMeleeWeapon(current);
        int bestIndex = -1;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack candidate = container.getItem(i);
            int score = scoreMeleeWeapon(candidate);
            if (score > bestScore) {
                bestScore = score;
                bestIndex = i;
            }
        }
        if (bestIndex < 0) {
            return bestScore > 0;
        }
        ItemStack chosen = container.removeItem(bestIndex, 1);
        if (!current.isEmpty()) {
            companion.getBackpack().addItem(current);
        }
        companion.setItemSlot(EquipmentSlot.MAINHAND, chosen);
        return true;
    }

    public static boolean hasRangedWeaponWithAmmo(CompanionEntity companion) {
        return hasRangedWeapon(companion) && hasArrowAmmo(companion);
    }

    public static boolean hasRangedWeapon(CompanionEntity companion) {
        if (isRangedWeapon(companion.getItemBySlot(EquipmentSlot.MAINHAND))) {
            return true;
        }
        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (isRangedWeapon(container.getItem(i))) {
                return true;
            }
        }
        return false;
    }

    public static boolean equipBestRangedWeapon(CompanionEntity companion) {
        SimpleContainer container = companion.getBackpack().getContainer();
        ItemStack current = companion.getItemBySlot(EquipmentSlot.MAINHAND);
        int bestScore = scoreRangedWeapon(current);
        int bestIndex = -1;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack candidate = container.getItem(i);
            int score = scoreRangedWeapon(candidate);
            if (score > bestScore) {
                bestScore = score;
                bestIndex = i;
            }
        }
        if (bestIndex < 0) {
            return bestScore > 0;
        }
        ItemStack chosen = container.removeItem(bestIndex, 1);
        if (!current.isEmpty()) {
            companion.getBackpack().addItem(current);
        }
        companion.setItemSlot(EquipmentSlot.MAINHAND, chosen);
        return true;
    }

    public static boolean hasArrowAmmo(CompanionEntity companion) {
        if (isArrowItem(companion.getItemBySlot(EquipmentSlot.OFFHAND))) {
            return true;
        }
        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (isArrowItem(container.getItem(i))) {
                return true;
            }
        }
        return false;
    }

    public static ItemStack consumeOneArrow(CompanionEntity companion) {
        ItemStack offhand = companion.getItemBySlot(EquipmentSlot.OFFHAND);
        if (isArrowItem(offhand)) {
            ItemStack one = offhand.split(1);
            if (offhand.isEmpty()) {
                companion.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            }
            return one;
        }
        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (isArrowItem(stack)) {
                return container.removeItem(i, 1);
            }
        }
        return ItemStack.EMPTY;
    }

    public static boolean isRangedWeapon(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = CompanionInventory.getItemId(stack).toLowerCase();
        return id.equals("bow") || id.equals("crossbow") || id.endsWith("_bow") || id.endsWith("_crossbow");
    }

    private static boolean isArrowItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = CompanionInventory.getItemId(stack).toLowerCase();
        return id.equals("arrow") || id.equals("spectral_arrow") || id.equals("tipped_arrow") || id.endsWith("_arrow");
    }

    public static boolean hasPickaxe(CompanionEntity companion) {
        if (isPickaxe(companion.getItemBySlot(EquipmentSlot.MAINHAND))) {
            return true;
        }
        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (isPickaxe(container.getItem(i))) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasStoneOrBetterPickaxe(CompanionEntity companion) {
        if (isStoneOrBetterPickaxe(companion.getItemBySlot(EquipmentSlot.MAINHAND))) {
            return true;
        }
        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (isStoneOrBetterPickaxe(container.getItem(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isStoneOrBetterPickaxe(ItemStack stack) {
        if (!isPickaxe(stack)) {
            return false;
        }
        return scoreMaterialTier(CompanionInventory.getItemId(stack)) >= 20;
    }

    /**
     * Native Mineflayer-style tool selector: scores every item in mainhand + backpack using
     * Minecraft's real {@code getDestroySpeed(state)} and {@code isCorrectToolForDrops(state)}
     * so vanilla, enchanted, and modded tools are chosen accurately before mining starts!
     */
    public static boolean equipBestToolForBlock(CompanionEntity companion, BlockState state) {
        if (companion == null || state == null || state.isAir()) {
            return false;
        }
        SimpleContainer container = companion.getBackpack().getContainer();
        ItemStack current = companion.getItemBySlot(EquipmentSlot.MAINHAND);
        float bestScore = scoreToolForState(current, state);
        int bestIndex = -1;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack candidate = container.getItem(i);
            if (candidate.isEmpty()) continue;
            float score = scoreToolForState(candidate, state);
            if (score > bestScore + 0.01F) {
                bestScore = score;
                bestIndex = i;
            }
        }
        if (bestIndex < 0) {
            return bestScore > 1.0F;
        }
        ItemStack chosen = container.removeItem(bestIndex, 1);
        if (!current.isEmpty()) {
            companion.getBackpack().addItem(current);
        }
        companion.setItemSlot(EquipmentSlot.MAINHAND, chosen);
        return true;
    }

    private static float scoreToolForState(ItemStack stack, BlockState state) {
        if (stack == null || stack.isEmpty()) {
            return 1.0F;
        }
        float speed = stack.getDestroySpeed(state);
        boolean correct = stack.isCorrectToolForDrops(state);
        return speed + (correct ? 50.0F : 0.0F);
    }

    public static boolean equipBestToolForBlock(CompanionEntity companion, String normalizedBlockQuery) {
        if (normalizedBlockQuery == null || normalizedBlockQuery.isEmpty()) {
            return false;
        }
        String toolSuffix;
        if (CompanionGatherGoal.isLogQuery(normalizedBlockQuery)) {
            toolSuffix = "_axe";
        } else if (normalizedBlockQuery.contains("dirt") || normalizedBlockQuery.contains("sand")
                || normalizedBlockQuery.contains("gravel") || normalizedBlockQuery.contains("clay")) {
            toolSuffix = "_shovel";
        } else {
            toolSuffix = "_pickaxe";
        }
        return equipBestBySuffix(companion, toolSuffix);
    }

    private static boolean equipBestBySuffix(CompanionEntity companion, String suffix) {
        SimpleContainer container = companion.getBackpack().getContainer();
        ItemStack current = companion.getItemBySlot(EquipmentSlot.MAINHAND);
        int bestScore = scoreToolBySuffix(current, suffix);
        int bestIndex = -1;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack candidate = container.getItem(i);
            int score = scoreToolBySuffix(candidate, suffix);
            if (score > bestScore) {
                bestScore = score;
                bestIndex = i;
            }
        }
        if (bestIndex < 0) {
            return bestScore > 0;
        }
        ItemStack chosen = container.removeItem(bestIndex, 1);
        if (!current.isEmpty()) {
            companion.getBackpack().addItem(current);
        }
        companion.setItemSlot(EquipmentSlot.MAINHAND, chosen);
        return true;
    }

    private static int scoreToolBySuffix(ItemStack stack, String suffix) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        String id = CompanionInventory.getItemId(stack).toLowerCase();
        if (!id.endsWith(suffix)) {
            return 0;
        }
        return 10 + scoreMaterialTier(id);
    }

    private static boolean isPickaxe(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return CompanionInventory.getItemId(stack).toLowerCase().endsWith("_pickaxe");
    }

    private static boolean equipBestArmorForSlot(CompanionEntity companion, EquipmentSlot targetSlot) {
        SimpleContainer container = companion.getBackpack().getContainer();
        ItemStack current = companion.getItemBySlot(targetSlot);
        int bestScore = scoreArmor(current, targetSlot);
        int bestIndex = -1;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack candidate = container.getItem(i);
            if (candidate.isEmpty()) {
                continue;
            }
            int score = scoreArmor(candidate, targetSlot);
            if (score > bestScore) {
                bestScore = score;
                bestIndex = i;
            }
        }

        if (bestIndex < 0) {
            return false;
        }
        ItemStack chosen = container.removeItem(bestIndex, 1);
        if (!current.isEmpty()) {
            companion.getBackpack().addItem(current);
        }
        companion.setItemSlot(targetSlot, chosen);
        return true;
    }

    private static boolean equipOffhandDefense(CompanionEntity companion) {
        ItemStack currentOff = companion.getItemBySlot(EquipmentSlot.OFFHAND);
        boolean criticalHealth = companion.getHealth() <= 10.0F;
        SimpleContainer container = companion.getBackpack().getContainer();

        if (criticalHealth && !currentOff.is(Items.TOTEM_OF_UNDYING)) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack candidate = container.getItem(i);
                if (candidate.is(Items.TOTEM_OF_UNDYING)) {
                    ItemStack totem = container.removeItem(i, 1);
                    if (!currentOff.isEmpty()) {
                        companion.getBackpack().addItem(currentOff);
                    }
                    companion.setItemSlot(EquipmentSlot.OFFHAND, totem);
                    return true;
                }
            }
        }

        if (!currentOff.isEmpty()) {
            return false;
        }
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack candidate = container.getItem(i);
            if (candidate.is(Items.SHIELD)) {
                ItemStack shield = container.removeItem(i, 1);
                companion.setItemSlot(EquipmentSlot.OFFHAND, shield);
                return true;
            }
        }
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack candidate = container.getItem(i);
            if (candidate.is(Items.TOTEM_OF_UNDYING)) {
                ItemStack totem = container.removeItem(i, 1);
                companion.setItemSlot(EquipmentSlot.OFFHAND, totem);
                return true;
            }
        }
        return false;
    }

    public static int scoreArmor(ItemStack stack, EquipmentSlot targetSlot) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
        if (equippable == null || equippable.slot() != targetSlot) {
            return 0;
        }
        return scoreMaterialTier(CompanionInventory.getItemId(stack));
    }

    public static int scoreWeapon(ItemStack stack) {
        int melee = scoreMeleeWeapon(stack);
        if (melee > 0) {
            return melee;
        }
        return scoreRangedWeapon(stack);
    }

    public static int scoreMeleeWeapon(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        String id = CompanionInventory.getItemId(stack).toLowerCase();
        if (id.equals("mace")) {
            return 72;
        }
        if (id.equals("trident")) {
            return 64;
        }
        boolean isWeapon = stack.has(DataComponents.WEAPON) || id.endsWith("_sword") || id.endsWith("_axe");
        if (!isWeapon) {
            return 0;
        }
        int base = id.endsWith("_sword") ? 20 : (id.endsWith("_axe") ? 18 : 10);
        return base + scoreMaterialTier(id);
    }

    public static int scoreRangedWeapon(ItemStack stack) {
        if (!isRangedWeapon(stack)) {
            return 0;
        }
        String id = CompanionInventory.getItemId(stack).toLowerCase();
        return id.contains("crossbow") ? 36 : 34;
    }

    public static int scoreMaterialTier(String itemId) {
        if (itemId == null) {
            return 1;
        }
        String lower = itemId.toLowerCase();
        if (lower.contains("netherite")) return 60;
        if (lower.contains("diamond")) return 50;
        if (lower.contains("iron")) return 40;
        if (lower.contains("chainmail")) return 35;
        if (lower.contains("copper")) return 30;
        if (lower.contains("golden") || lower.contains("gold")) return 25;
        if (lower.contains("stone")) return 20;
        if (lower.contains("leather") || lower.contains("wooden") || lower.contains("wood")) return 15;
        return 10;
    }
}
