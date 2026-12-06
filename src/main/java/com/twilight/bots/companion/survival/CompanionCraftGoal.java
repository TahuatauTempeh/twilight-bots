package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Objects;

/**
 * Realistic crafting goal: for 3x3 recipes, walks to an existing nearby Crafting Table
 * (or places a real Crafting Table block in the world first) before crafting the item.
 */
public final class CompanionCraftGoal extends Goal {
    private static final int TABLE_SEARCH_RADIUS = 10;
    private static final double TABLE_USE_REACH_SQ = 12.25; // 3.5 blocks

    private final CompanionEntity companion;
    private BlockPos tablePos;
    private int navCooldown = 0;

    public CompanionCraftGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return companion.getMode() == CompanionMode.CRAFT && companion.getCraftTask() != null;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void stop() {
        tablePos = null;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        CraftTask task = companion.getCraftTask();
        if (task == null) {
            companion.setMode(CompanionMode.ROAM);
            return;
        }

        if (navCooldown > 0) {
            navCooldown--;
        }

        // 2x2 hand recipes don't need a crafting table
        if (!BasicCrafter.requiresCraftingTable(task.itemQuery())) {
            BasicCrafter.craft(companion, task.itemQuery(), task.count(), false);
            finishCraft();
            return;
        }

        // 3x3 recipe: find an existing crafting table nearby, or place one down!
        if (tablePos == null) {
            tablePos = BasicCrafter.findNearbyCraftingTable(level, companion.blockPosition(), TABLE_SEARCH_RADIUS);
            if (tablePos == null) {
                tablePos = BasicCrafter.ensureCraftingTablePlaced(level, companion);
                if (tablePos == null) {
                    // Couldn't craft or place a crafting table (missing wood or space)
                    finishCraft();
                    return;
                }
            }
        }

        Vec3 center = Vec3.atCenterOf(tablePos);
        companion.getLookControl().setLookAt(center.x, center.y, center.z);
        if (companion.distanceToSqr(center) <= TABLE_USE_REACH_SQ) {
            companion.getNavigation().stop();
            companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            BasicCrafter.CraftResult res = BasicCrafter.craft(companion, task.itemQuery(), task.count(), true);
            if (res.ok()) {
                EquipmentSelector.equipBestGear(companion);
            }
            finishCraft();
        } else if (navCooldown <= 0) {
            companion.getNavigation().moveTo(center.x, center.y, center.z, 1.05);
            navCooldown = 12;
        }
    }

    private void finishCraft() {
        companion.clearCraftTask();
        companion.setMode(CompanionMode.ROAM);
        companion.notifyStatusChanged();
    }

    public record CraftTask(String itemQuery, int count) {
    }
}
