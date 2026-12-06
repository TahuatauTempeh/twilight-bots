package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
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
    private static final double INTERACT_REACH_SQ = 12.25; // 3.5 blocks

    private final CompanionEntity companion;
    private BlockPos chestPos;
    private int navCooldown = 0;
    private int timeoutTicks = 0;
    private int alignTicks = 0;
    private int closeLidTicks = 0;

    public enum Operation {
        STORE,
        TAKE,
        VIEW
    }

    public record ChestTask(Operation operation, String itemQuery, int count) {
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
        if (closeLidTicks > 0 && chestPos != null && companion.level() instanceof ServerLevel level) {
            BlockState state = level.getBlockState(chestPos);
            level.blockEvent(chestPos, state.getBlock(), 1, 0);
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
        if (timeoutTicks > 300) {
            companion.sayInChat("couldn't reach the chest.");
            finish();
            return;
        }

        if (chestPos == null || resolveContainer(level, chestPos) == null) {
            chestPos = findNearestStorage(level, companion.blockPosition());
            if (chestPos == null) {
                companion.sayInChat("no chest nearby.");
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

            int moved = task.operation() == Operation.STORE
                    ? transferBackpackToChest(companion.getBackpack().getContainer(), container, task.itemQuery(), task.count())
                    : transferChestToBackpack(container, companion.getBackpack(), task.itemQuery(), task.count());

            if (moved <= 0) {
                String msg = task.operation() == Operation.STORE
                        ? "nothing matching to put in the chest."
                        : "couldn't find that in the chest.";
                companion.recordActionResult(msg);
                companion.sayInChat(msg);
            } else {
                companion.recordActionResult((task.operation() == Operation.STORE ? "stored " : "took ")
                        + moved + " " + task.itemQuery());
                if (task.operation() == Operation.TAKE) {
                    EquipmentSelector.equipBestGear(companion);
                }
            }
            closeLidTicks = 10; // close lid smoothly after 0.5s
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

    public static BlockPos findNearestStorage(ServerLevel level, BlockPos origin) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -SEARCH_RADIUS_XZ; dx <= SEARCH_RADIUS_XZ; dx++) {
            for (int dy = -SEARCH_RADIUS_Y; dy <= SEARCH_RADIUS_Y; dy++) {
                for (int dz = -SEARCH_RADIUS_XZ; dz <= SEARCH_RADIUS_XZ; dz++) {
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
