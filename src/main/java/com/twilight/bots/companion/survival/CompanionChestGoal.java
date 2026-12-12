package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.Nameable;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Objects;

/**
 * 0-token Java chest interaction goal: walks to the nearest chest or barrel
 * (supports single & double chests) and stores or retrieves matching items.
 */
public final class CompanionChestGoal extends Goal {
    private static final int SEARCH_RADIUS_XZ = 16;
    private static final int SEARCH_RADIUS_Y = 5;
    private static final int DESIGNATED_SEARCH_XZ = 40;
    private static final int DESIGNATED_SEARCH_Y = 12;
    private static final double INTERACT_REACH_SQ = 12.25; // 3.5 blocks

    private final CompanionEntity companion;
    private final PathObstacleBreaker obstacleBreaker = new PathObstacleBreaker();
    private BlockPos chestPos;
    private int navCooldown = 0;
    private int timeoutTicks = 0;
    private int alignTicks = 0;
    private int closeLidTicks = 0;

    public enum Operation {
        STORE,
        TAKE,
        VIEW,
        SORT
    }

    public record ChestTask(
            Operation operation,
            String itemQuery,
            int count,
            String targetChestLabel,
            BlockPos fixedChestPos
    ) {
        public ChestTask(Operation operation, String itemQuery, int count) {
            this(operation, itemQuery, count, "", null);
        }
    }

    public CompanionChestGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return companion.getMode() == CompanionMode.CHEST && companion.getChestTask() != null;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void stop() {
        if (companion.level() instanceof ServerLevel level) {
            if (closeLidTicks > 0 && chestPos != null) {
                BlockState state = level.getBlockState(chestPos);
                level.blockEvent(chestPos, state.getBlock(), 1, 0);
            }
            obstacleBreaker.reset(level, companion);
        }
        chestPos = null;
        navCooldown = 0;
        timeoutTicks = 0;
        alignTicks = 0;
        closeLidTicks = 0;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        ChestTask task = companion.getChestTask();
        if (task == null) {
            finish();
            return;
        }

        if (navCooldown > 0) {
            navCooldown--;
        }
        timeoutTicks++;
        int maxTimeout = (task.fixedChestPos() != null || (task.targetChestLabel() != null && !task.targetChestLabel().isBlank()))
                ? 900
                : 300;
        if (timeoutTicks > maxTimeout) {
            companion.sayInChat("couldn't reach the chest.");
            finish();
            return;
        }

        if (chestPos == null || resolveContainer(level, chestPos) == null) {
            chestPos = resolveTargetChest(level, companion, task);
            if (chestPos == null) {
                String label = task.targetChestLabel() != null ? task.targetChestLabel().trim() : "";
                if (!label.isEmpty()) {
                    companion.recordActionResult("chest FAILED: unknown chest " + label);
                    companion.sayInChat("couldn't find chest '" + label + "' (stand near it & say 'mark this chest as " + label + "').");
                } else {
                    companion.sayInChat("no chest nearby.");
                }
                finish();
                return;
            }
        }

        Vec3 center = Vec3.atCenterOf(chestPos);
        companion.getLookControl().setLookAt(center.x, center.y, center.z);
        if (closeLidTicks > 0) {
            closeLidTicks--;
            if (closeLidTicks == 0) {
                BlockState state = level.getBlockState(chestPos);
                level.blockEvent(chestPos, state.getBlock(), 1, 0);
                companion.playSound(SoundEvents.CHEST_CLOSE, 0.5F, 1.0F);
                finish();
            }
            return;
        }

        if (companion.distanceToSqr(center) <= INTERACT_REACH_SQ) {
            obstacleBreaker.reset(level, companion);
            companion.getNavigation().stop();
            // Smooth look-before-act gate (head turns visibly toward chest before swinging)
            if (alignTicks < 6 && !BlockInteractionHelper.isLookingRoughlyAt(companion, center, 28.0F)) {
                alignTicks++;
                return;
            }
            Container container = resolveContainer(level, chestPos);
            if (container == null) {
                companion.sayInChat("no chest nearby.");
                finish();
                return;
            }
            BlockState chestState = level.getBlockState(chestPos);
            level.blockEvent(chestPos, chestState.getBlock(), 1, 1); // animate chest lid opening!
            companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            companion.playSound(SoundEvents.CHEST_OPEN, 0.6F, 1.0F);

            if (task.operation() == Operation.VIEW) {
                String summary = summarizeContainer(container);
                companion.recordActionResult("chest: " + summary);
                companion.sayInChat("chest has: " + summary + ".");
                closeLidTicks = 10;
                return;
            }

            int moved;
            String reportLabel = task.itemQuery();
            if (task.operation() == Operation.SORT) {
                moved = transferCategoryToChest(companion.getBackpack().getContainer(), container, task.itemQuery());
            } else if (task.operation() == Operation.STORE) {
                moved = transferBackpackToChest(companion.getBackpack().getContainer(), container, task.itemQuery(), task.count());
            } else {
                moved = transferChestToBackpack(container, companion.getBackpack(), task.itemQuery(), task.count());
            }

            if (moved <= 0) {
                String msg = task.operation() == Operation.TAKE
                        ? "couldn't find that in the chest."
                        : (task.operation() == Operation.SORT
                        ? "nothing for '" + reportLabel + "' chest to sort."
                        : "nothing matching to put in the chest.");
                companion.recordActionResult(msg);
                if (task.operation() != Operation.SORT) {
                    companion.sayInChat(msg);
                }
            } else {
                String verb = task.operation() == Operation.TAKE ? "took " : "stored ";
                companion.recordActionResult(verb + moved + " " + reportLabel);
                if (task.operation() == Operation.TAKE) {
                    EquipmentSelector.equipBestGear(companion);
                }
                companion.syncClientInventorySummary();
            }
            closeLidTicks = 10; // close lid smoothly after 0.5s
            return;
        }

        if (obstacleBreaker.tickApproachRecovery(level, companion, chestPos)) {
            timeoutTicks = Math.max(0, timeoutTicks - 1);
            return;
        }
        if (navCooldown <= 0) {
            companion.getNavigation().moveTo(center.x, center.y, center.z, 1.1);
            navCooldown = 12;
        }
    }

    private void finish() {
        companion.clearChestTask();
        companion.setMode(CompanionMode.ROAM);
        companion.notifyStatusChanged();
    }

    public static BlockPos resolveTargetChest(ServerLevel level, CompanionEntity companion, ChestTask task) {
        if (task != null && task.fixedChestPos() != null) {
            if (resolveContainer(level, task.fixedChestPos()) != null) {
                return task.fixedChestPos().immutable();
            }
            BlockPos nearFixed = findNearestStorage(level, task.fixedChestPos(), 6, 4);
            if (nearFixed != null) {
                return nearFixed;
            }
        }

        String label = task == null || task.targetChestLabel() == null ? "" : task.targetChestLabel().trim();
        if (label.isEmpty() || "nearest".equalsIgnoreCase(label)) {
            return findNearestStorage(level, companion.blockPosition());
        }

        String norm = CompanionEntity.normalizePlaceName(label);
        if (norm.isEmpty()) {
            return findNearestStorage(level, companion.blockPosition());
        }

        // 1. Saved chest/place waypoint ("ores", "ores_chest", or base spot)
        String stripped = norm.endsWith("_chest") ? norm.substring(0, norm.length() - 6) : norm;
        for (String key : new String[]{norm, norm + "_chest", stripped, stripped + "_chest"}) {
            if (key.isEmpty()) continue;
            var saved = companion.recallPlace(key);
            if (saved.isPresent()) {
                BlockPos nearSaved = findNearestStorage(level, saved.get(), 6, 4);
                if (nearSaved != null) {
                    return nearSaved;
                }
            }
        }

        // 2. Anvil-named container in world (CustomName matching label, e.g. chest named "Ores")
        BlockPos namedMatch = findNamedStorage(level, companion.blockPosition(), stripped);
        if (namedMatch != null) {
            return namedMatch;
        }
        return null;
    }

    public static BlockPos findNearestStorage(ServerLevel level, BlockPos origin) {
        return findNearestStorage(level, origin, SEARCH_RADIUS_XZ, SEARCH_RADIUS_Y);
    }

    public static BlockPos findNearestStorage(ServerLevel level, BlockPos origin, int radiusXZ, int radiusY) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -radiusXZ; dx <= radiusXZ; dx++) {
            for (int dy = -radiusY; dy <= radiusY; dy++) {
                for (int dz = -radiusXZ; dz <= radiusXZ; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (resolveContainer(level, pos) != null) {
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

    private static BlockPos findNamedStorage(ServerLevel level, BlockPos origin, String cleanQuery) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        int minCx = (origin.getX() - DESIGNATED_SEARCH_XZ) >> 4;
        int maxCx = (origin.getX() + DESIGNATED_SEARCH_XZ) >> 4;
        int minCz = (origin.getZ() - DESIGNATED_SEARCH_XZ) >> 4;
        int maxCz = (origin.getZ() + DESIGNATED_SEARCH_XZ) >> 4;
        double maxHorizSq = (double) DESIGNATED_SEARCH_XZ * DESIGNATED_SEARCH_XZ;

        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    continue;
                }
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (!(be instanceof Nameable nameable) || !nameable.hasCustomName()) {
                        continue;
                    }
                    BlockPos pos = be.getBlockPos();
                    if (Math.abs(pos.getY() - origin.getY()) > DESIGNATED_SEARCH_Y) {
                        continue;
                    }
                    double dx = pos.getX() - origin.getX();
                    double dz = pos.getZ() - origin.getZ();
                    if (dx * dx + dz * dz > maxHorizSq) {
                        continue;
                    }
                    if (resolveContainer(level, pos) == null) {
                        continue;
                    }
                    String custom = nameable.getCustomName().getString().trim().toLowerCase();
                    String customNorm = CompanionEntity.normalizePlaceName(custom);
                    if (custom.contains(cleanQuery) || customNorm.contains(cleanQuery)) {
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

    private static Container resolveContainer(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock chestBlock) {
            return ChestBlock.getContainer(chestBlock, state, level, pos, true);
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof AbstractFurnaceBlockEntity) {
            return null;
        }
        if (be instanceof Container container && container.getContainerSize() >= 9) {
            return container;
        }
        return null;
    }

    private static int transferBackpackToChest(
            SimpleContainer backpack, Container chest, String rawQuery, int maxCount
    ) {
        String query = (rawQuery == null || rawQuery.isBlank()) ? "all" : rawQuery.trim().toLowerCase();
        boolean storeAll = "all".equals(query) || "everything".equals(query) || "items".equals(query);
        int remaining = maxCount <= 0 ? Integer.MAX_VALUE : maxCount;
        int movedTotal = 0;

        for (int i = 0; i < backpack.getContainerSize() && remaining > 0; i++) {
            ItemStack slot = backpack.getItem(i);
            if (slot.isEmpty()) continue;
            if (!storeAll && !CompanionInventory.matchesItemId(CompanionInventory.getItemId(slot), "", query)) {
                continue;
            }
            int toMove = Math.min(slot.getCount(), remaining);
            ItemStack split = slot.copyWithCount(toMove);
            int inserted = insertIntoContainer(chest, split);
            if (inserted > 0) {
                backpack.removeItem(i, inserted);
                remaining -= inserted;
                movedTotal += inserted;
            }
        }
        if (movedTotal > 0) {
            chest.setChanged();
        }
        return movedTotal;
    }

    private static int transferChestToBackpack(
            Container chest, CompanionInventory backpack, String rawQuery, int maxCount
    ) {
        String query = (rawQuery == null || rawQuery.isBlank()) ? "all" : rawQuery.trim().toLowerCase();
        boolean takeAll = "all".equals(query) || "everything".equals(query);
        boolean wantFood = "food".equals(query);
        int remaining = maxCount <= 0 ? Integer.MAX_VALUE : maxCount;
        int movedTotal = 0;

        for (int i = 0; i < chest.getContainerSize() && remaining > 0; i++) {
            ItemStack slot = chest.getItem(i);
            if (slot.isEmpty()) continue;
            boolean matches = takeAll
                    || (wantFood && slot.has(net.minecraft.core.component.DataComponents.FOOD))
                    || CompanionInventory.matchesItemId(CompanionInventory.getItemId(slot), "", query);
            if (!matches) continue;

            int toMove = Math.min(slot.getCount(), remaining);
            ItemStack taken = chest.removeItem(i, toMove);
            ItemStack leftover = backpack.addItem(taken);
            int actualMoved = taken.getCount() - leftover.getCount();
            if (!leftover.isEmpty()) {
                insertIntoContainer(chest, leftover);
            }
            if (actualMoved > 0) {
                remaining -= actualMoved;
                movedTotal += actualMoved;
            } else {
                break; // backpack full
            }
        }
        if (movedTotal > 0) {
            chest.setChanged();
        }
        return movedTotal;
    }

    private static int insertIntoContainer(Container target, ItemStack stack) {
        int original = stack.getCount();
        ItemStack working = stack.copy();

        // First stack onto existing matching stacks
        for (int i = 0; i < target.getContainerSize() && !working.isEmpty(); i++) {
            ItemStack existing = target.getItem(i);
            if (!existing.isEmpty() && ItemStack.isSameItemSameComponents(existing, working)) {
                int space = Math.min(existing.getMaxStackSize(), target.getMaxStackSize()) - existing.getCount();
                if (space > 0) {
                    int add = Math.min(space, working.getCount());
                    existing.grow(add);
                    working.shrink(add);
                }
            }
        }
        // Then fill empty slots
        for (int i = 0; i < target.getContainerSize() && !working.isEmpty(); i++) {
            if (target.getItem(i).isEmpty()) {
                int add = Math.min(working.getMaxStackSize(), Math.min(target.getMaxStackSize(), working.getCount()));
                target.setItem(i, working.split(add));
            }
        }
        return original - working.getCount();
    }

    /**
     * Classifies an item ID into a human-friendly storage chest category ("ores", "wood",
     * "food", "stone", "gear", "misc") for auto-sorting labeled chests.
     */
    public static String categorizeItemId(String rawItemId, boolean isEdible) {
        if (rawItemId == null || rawItemId.isBlank()) {
            return "misc";
        }
        String id = rawItemId.trim().toLowerCase();
        if (id.contains("ore") || id.startsWith("raw_") || id.endsWith("_ingot") || id.endsWith("_nugget")
                || id.equals("diamond") || id.equals("emerald") || id.equals("coal") || id.equals("charcoal")
                || id.equals("redstone") || id.equals("lapis_lazuli") || id.equals("quartz")
                || id.equals("amethyst_shard") || id.equals("ancient_debris") || id.equals("netherite_scrap")) {
            return "ores";
        }
        if (id.endsWith("_log") || id.endsWith("_wood") || id.endsWith("_planks")
                || id.equals("stick") || id.endsWith("_sapling") || id.equals("bamboo")
                || id.endsWith("_stem") || id.endsWith("_hyphae")) {
            return "wood";
        }
        if (isEdible && !SurvivalReflexController.isBannedFoodId(id)) {
            return "food";
        }
        if (id.equals("cobblestone") || id.equals("cobbled_deepslate") || id.equals("stone")
                || id.equals("deepslate") || id.equals("dirt") || id.equals("grass_block")
                || id.equals("sand") || id.equals("gravel") || id.equals("clay_ball")
                || id.equals("andesite") || id.equals("diorite") || id.equals("granite")
                || id.equals("tuff") || id.equals("basalt") || id.equals("netherrack") || id.equals("sandstone")) {
            return "stone";
        }
        if (id.endsWith("_sword") || id.endsWith("_pickaxe") || id.endsWith("_axe")
                || id.endsWith("_shovel") || id.endsWith("_hoe") || id.endsWith("_helmet")
                || id.endsWith("_chestplate") || id.endsWith("_leggings") || id.endsWith("_boots")
                || id.equals("bow") || id.equals("crossbow") || id.equals("arrow")
                || id.equals("spectral_arrow") || id.equals("shield") || id.equals("trident")
                || id.equals("mace") || id.equals("shears") || id.equals("fishing_rod")) {
            return "gear";
        }
        return "misc";
    }

    private static int transferCategoryToChest(SimpleContainer backpack, Container chest, String rawCategory) {
        String cat = CompanionEntity.normalizePlaceName(rawCategory);
        if (cat.endsWith("_chest")) {
            cat = cat.substring(0, cat.length() - 6);
        }
        boolean catchAll = "base".equals(cat) || "storage".equals(cat) || "misc".equals(cat);
        boolean keptFoodStack = false;
        int movedTotal = 0;

        for (int i = 0; i < backpack.getContainerSize(); i++) {
            ItemStack slot = backpack.getItem(i);
            if (slot.isEmpty()) continue;
            String id = CompanionInventory.getItemId(slot);
            boolean edible = slot.has(net.minecraft.core.component.DataComponents.FOOD);
            String itemCat = categorizeItemId(id, edible);

            // Never deposit essential tools/buckets/torches/totems during auto-sort
            if ("gear".equals(itemCat) || id.contains("bucket") || id.equals("torch") || id.equals("totem_of_undying")) {
                continue;
            }
            // Keep 1 stack of good food in backpack for survival
            if ("food".equals(itemCat) && !keptFoodStack) {
                keptFoodStack = true;
                continue;
            }
            boolean match = catchAll
                    ? ("misc".equals(cat) ? "misc".equals(itemCat) : true)
                    : cat.equals(itemCat);
            if (!match) continue;

            int inserted = insertIntoContainer(chest, slot.copy());
            if (inserted > 0) {
                backpack.removeItem(i, inserted);
                movedTotal += inserted;
            }
        }
        if (movedTotal > 0) {
            chest.setChanged();
        }
        return movedTotal;
    }

    private static String summarizeContainer(Container container) {
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) continue;
            String id = CompanionInventory.getItemId(stack);
            counts.merge(id, stack.getCount(), Integer::sum);
        }
        if (counts.isEmpty()) {
            return "empty";
        }
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (java.util.Map.Entry<String, Integer> e : counts.entrySet()) {
            if (shown >= 6) {
                sb.append(", ...");
                break;
            }
            if (shown > 0) sb.append(", ");
            sb.append(e.getValue()).append(" ").append(e.getKey().replace('_', ' '));
            shown++;
        }
        return sb.toString();
    }
}
