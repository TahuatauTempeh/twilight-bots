package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * 0-token Java smelting & cooking goal backed by Minecraft's live RecipeType.SMELTING:
 * - Finds a nearby furnace/smoker/blast furnace (or crafts & places a furnace if she has 8 cobblestone)
 * - Loads matching raw ore/food/sand into input slot 0 and fuel into slot 1
 * - Collects finished ingots/cooked food from result slot 2 back into her backpack!
 */
public final class CompanionSmeltGoal extends Goal {
    private static final int SEARCH_RADIUS_XZ = 16;
    private static final int SEARCH_RADIUS_Y = 5;
    private static final double USE_REACH_SQ = 12.25; // 3.5 blocks
    private static final int SLOT_INPUT = 0;
    private static final int SLOT_FUEL = 1;
    private static final int SLOT_RESULT = 2;

    private static final List<String> FUEL_PRIORITY = List.of(
            "coal", "charcoal", "blaze_rod", "coal_block", "_planks", "_log", "stick"
    );

    private final CompanionEntity companion;
    private final PathObstacleBreaker obstacleBreaker = new PathObstacleBreaker();
    private BlockPos furnacePos;
    private BlockPos placedTempFurnacePos;
    private boolean loadedFurnace = false;
    private int navCooldown = 0;
    private int waitTicks = 0;
    private int collectedCount = 0;

    public record SmeltTask(String itemQuery, int count) {
    }

    public CompanionSmeltGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return companion.getMode() == CompanionMode.SMELT && companion.getSmeltTask() != null;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void stop() {
        if (companion.level() instanceof ServerLevel level) {
            obstacleBreaker.reset(level, companion);
        }
        reclaimTempFurnaceIfAwayFromBase();
        furnacePos = null;
        placedTempFurnacePos = null;
        loadedFurnace = false;
        navCooldown = 0;
        waitTicks = 0;
        collectedCount = 0;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        SmeltTask task = companion.getSmeltTask();
        if (task == null) {
            finish();
            return;
        }

        if (navCooldown > 0) {
            navCooldown--;
        }

        if (furnacePos == null || !(level.getBlockEntity(furnacePos) instanceof AbstractFurnaceBlockEntity)) {
            furnacePos = findOrPlaceFurnace(level);
            if (furnacePos == null) {
                companion.sayInChat("no furnace nearby (need 8 cobblestone to craft one).");
                finish();
                return;
            }
        }

        Vec3 center = Vec3.atCenterOf(furnacePos);
        companion.getLookControl().setLookAt(center.x, center.y, center.z);
        if (companion.distanceToSqr(center) > USE_REACH_SQ) {
            if (obstacleBreaker.tickApproachRecovery(level, companion, furnacePos)) {
                return;
            }
            if (navCooldown <= 0) {
                companion.getNavigation().moveTo(center.x, center.y, center.z, 1.1);
                navCooldown = 12;
            }
            waitTicks++;
            if (waitTicks > 240) {
                companion.sayInChat("couldn't reach the furnace.");
                finish();
            }
            return;
        }

        obstacleBreaker.reset(level, companion);
        companion.getNavigation().stop();
        BlockEntity be = level.getBlockEntity(furnacePos);
        if (!(be instanceof AbstractFurnaceBlockEntity furnace)) {
            finish();
            return;
        }

        // First collect any finished output already waiting in slot 2
        collectFurnaceResult(furnace);

        if (!loadedFurnace) {
            int loaded = loadSmeltableInput(level, furnace, task.itemQuery(), task.count());
            if (loaded <= 0 && furnace.getItem(SLOT_INPUT).isEmpty()) {
                if (collectedCount > 0) {
                    finish();
                } else {
                    companion.sayInChat("nothing smeltable matching that in my bag.");
                    finish();
                }
                return;
            }
            boolean alreadyLit = isFurnaceLit(level, furnacePos);
            if (!alreadyLit && furnace.getItem(SLOT_FUEL).isEmpty()) {
                boolean fueled = loadFuel(furnace);
                if (!fueled) {
                    companion.sayInChat("no fuel for the furnace.");
                    finish();
                    return;
                }
            }
            loadedFurnace = true;
            waitTicks = 0;
            companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            companion.playSound(SoundEvents.FURNACE_FIRE_CRACKLE, 0.7F, 1.0F);
            return;
        }

        // Wait cleanly while furnace smelts, refilling fuel only if furnace stops burning
        waitTicks++;
        if (waitTicks % 20 == 0) {
            collectFurnaceResult(furnace);
            if (furnace.getItem(SLOT_INPUT).isEmpty() && furnace.getItem(SLOT_RESULT).isEmpty()) {
                finish();
                return;
            }
            if (!isFurnaceLit(level, furnacePos)
                    && furnace.getItem(SLOT_FUEL).isEmpty()
                    && !furnace.getItem(SLOT_INPUT).isEmpty()) {
                loadFuel(furnace);
            }
        }
        // Safety cap (60 seconds max wait per smelt session so she never hangs forever)
        if (waitTicks > 1200) {
            collectFurnaceResult(furnace);
            finish();
        }
    }

    private void finish() {
        if (collectedCount > 0) {
            companion.recordActionResult("smelted " + collectedCount + " item(s)");
        }
        reclaimTempFurnaceIfAwayFromBase();
        companion.clearSmeltTask();
        companion.setMode(CompanionMode.ROAM);
        companion.notifyStatusChanged();
    }

    private void reclaimTempFurnaceIfAwayFromBase() {
        if (placedTempFurnacePos == null || !(companion.level() instanceof ServerLevel level)) {
            return;
        }
        BlockPos pos = placedTempFurnacePos;
        placedTempFurnacePos = null;
        if (level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace) {
            collectFurnaceResult(furnace);
            // Reclaim any leftover unburned input/fuel from our temporary field furnace
            for (int slot : new int[]{SLOT_INPUT, SLOT_FUEL}) {
                ItemStack left = furnace.getItem(slot);
                if (!left.isEmpty()) {
                    ItemStack rem = companion.getBackpack().addItem(left);
                    furnace.setItem(slot, rem);
                }
            }
            furnace.setChanged();
        }
        BlockPos baseAnchor = companion.recallPlace("base").orElse(companion.getHomePos());
        if (baseAnchor != null && pos.distSqr(baseAnchor) <= 144.0) {
            return;
        }
        if (level.getBlockState(pos).is(Blocks.FURNACE)) {
            level.destroyBlock(pos, false, companion, 512);
            companion.getBackpack().addItem(new ItemStack(Items.FURNACE, 1));
        }
    }

    private BlockPos findOrPlaceFurnace(ServerLevel level) {
        BlockPos existing = findNearestFurnace(level, companion.blockPosition());
        if (existing != null) {
            return existing;
        }
        // Try placing a furnace already in backpack
        BlockPos placed = BasicCrafter.placeBlockNearSelf(level, companion, "furnace");
        if (placed != null) {
            placedTempFurnacePos = placed;
            return placed;
        }
        // Try crafting a furnace from 8 cobblestone (requires a crafting table)
        MinecraftServer server = level.getServer();
        if (BasicCrafter.countMatching(companion, "cobblestone") >= 8) {
            BlockPos table = BasicCrafter.findNearbyCraftingTable(level, companion.blockPosition(), 10);
            if (table == null) {
                table = BasicCrafter.ensureCraftingTablePlaced(level, companion);
            }
            if (table != null) {
                LiveRecipeResolver.DynamicCraftOutcome crafted =
                        LiveRecipeResolver.craftFromLiveRecipes(server, companion, "furnace", 1, true);
                if (crafted.ok()) {
                    BlockPos placedNew = BasicCrafter.placeBlockNearSelf(level, companion, "furnace");
                    if (placedNew != null) {
                        placedTempFurnacePos = placedNew;
                    }
                    return placedNew;
                }
            }
        }
        return null;
    }

    public static BlockPos findNearestFurnace(ServerLevel level, BlockPos origin) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -SEARCH_RADIUS_XZ; dx <= SEARCH_RADIUS_XZ; dx++) {
            for (int dy = -SEARCH_RADIUS_Y; dy <= SEARCH_RADIUS_Y; dy++) {
                for (int dz = -SEARCH_RADIUS_XZ; dz <= SEARCH_RADIUS_XZ; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (level.getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity) {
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

    private int loadSmeltableInput(
            ServerLevel level, AbstractFurnaceBlockEntity furnace, String rawQuery, int maxCount
    ) {
        String query = normalizeSmeltQuery(rawQuery);
        SimpleContainer backpack = companion.getBackpack().getContainer();
        int remaining = Math.max(1, Math.min(64, maxCount <= 0 ? 16 : maxCount));
        int loaded = 0;

        for (int i = 0; i < backpack.getContainerSize() && remaining > 0; i++) {
            ItemStack candidate = backpack.getItem(i);
            if (candidate.isEmpty()) continue;
            if (!isSmeltable(level, candidate)) continue;
            if (!matchesSmeltQuery(candidate, query)) continue;

            ItemStack currentInput = furnace.getItem(SLOT_INPUT);
            if (!currentInput.isEmpty() && !ItemStack.isSameItemSameComponents(currentInput, candidate)) {
                continue;
            }
            int space = currentInput.isEmpty()
                    ? candidate.getMaxStackSize()
                    : currentInput.getMaxStackSize() - currentInput.getCount();
            if (space <= 0) break;

            int move = Math.min(space, Math.min(candidate.getCount(), remaining));
            ItemStack removed = backpack.removeItem(i, move);
            if (currentInput.isEmpty()) {
                furnace.setItem(SLOT_INPUT, removed);
            } else {
                currentInput.grow(removed.getCount());
            }
            loaded += removed.getCount();
            remaining -= removed.getCount();
            furnace.setChanged();
        }
        return loaded;
    }

    private boolean loadFuel(AbstractFurnaceBlockEntity furnace) {
        SimpleContainer backpack = companion.getBackpack().getContainer();
        for (String fuelKey : FUEL_PRIORITY) {
            for (int i = 0; i < backpack.getContainerSize(); i++) {
                ItemStack stack = backpack.getItem(i);
                if (stack.isEmpty()) continue;
                String id = CompanionInventory.getItemId(stack).toLowerCase();
                boolean matches = fuelKey.startsWith("_") ? id.endsWith(fuelKey) : id.equals(fuelKey);
                if (!matches) continue;

                int take = Math.min(stack.getCount(), 4);
                ItemStack fuel = backpack.removeItem(i, take);
                ItemStack existing = furnace.getItem(SLOT_FUEL);
                if (existing.isEmpty()) {
                    furnace.setItem(SLOT_FUEL, fuel);
                } else if (ItemStack.isSameItemSameComponents(existing, fuel)) {
                    existing.grow(fuel.getCount());
                } else {
                    backpack.addItem(fuel);
                    return false;
                }
                furnace.setChanged();
                return true;
            }
        }
        return false;
    }

    private void collectFurnaceResult(AbstractFurnaceBlockEntity furnace) {
        ItemStack result = furnace.getItem(SLOT_RESULT);
        if (result.isEmpty()) {
            return;
        }
        ItemStack taken = result.copy();
        ItemStack leftover = companion.getBackpack().addItem(taken);
        int actual = taken.getCount() - leftover.getCount();
        if (actual > 0) {
            furnace.setItem(SLOT_RESULT, leftover);
            furnace.setChanged();
            collectedCount += actual;
            companion.notifyStatusChanged();
        }
    }

    private static boolean isFurnaceLit(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.hasProperty(AbstractFurnaceBlock.LIT) && state.getValue(AbstractFurnaceBlock.LIT);
    }

    private static boolean isSmeltable(ServerLevel level, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        return level.getServer().getRecipeManager()
                .getRecipeFor(RecipeType.SMELTING, new SingleRecipeInput(stack), level)
                .isPresent();
    }

    public static String normalizeSmeltQuery(String raw) {
        if (raw == null || raw.isBlank()) return "any";
        String q = raw.trim().toLowerCase().replace(' ', '_');
        return switch (q) {
            case "all", "everything", "anything", "ores", "ore" -> "any";
            case "food", "meat", "meats" -> "food";
            case "steak" -> "beef";
            case "pork" -> "porkchop";
            case "fish" -> "cod";
            case "glass" -> "sand";
            case "stone" -> "cobblestone";
            case "iron_ingot" -> "iron";
            case "gold_ingot" -> "gold";
            case "copper_ingot" -> "copper";
            default -> q;
        };
    }

    private static boolean matchesSmeltQuery(ItemStack stack, String query) {
        if ("any".equals(query)) return true;
        if ("food".equals(query)) return stack.has(DataComponents.FOOD);
        String id = CompanionInventory.getItemId(stack).toLowerCase();
        return id.equals(query) || id.contains(query);
    }
}
