package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Objects;

/**
 * Realistic crafting goal backed by Minecraft's live RecipeManager:
 * - Supports EVERY vanilla and modded Shaped/Shapeless recipe automatically!
 * - 2x2 recipes craft in-hand; 3x3 recipes walk to an existing nearby Crafting Table
 *   (or craft & physically place a real Crafting Table block in the world first).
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

        MinecraftServer server = level.getServer();
        boolean needsTable = LiveRecipeResolver.requiresCraftingTable(server, companion, task.itemQuery());

        // 2x2 hand recipes craft directly without needing a crafting table
        if (!needsTable) {
            LiveRecipeResolver.DynamicCraftOutcome outcome = LiveRecipeResolver.craftFromLiveRecipes(
                    server, companion, task.itemQuery(), task.count(), false
            );
            if (outcome.ok()) {
                EquipmentSelector.equipBestGear(companion);
            }
            finishCraft();
            return;
        }

        // 3x3 recipe: find an existing crafting table nearby, or place one down!
        if (tablePos == null) {
            tablePos = BasicCrafter.findNearbyCraftingTable(level, companion.blockPosition(), TABLE_SEARCH_RADIUS);
            if (tablePos == null) {
                tablePos = BasicCrafter.ensureCraftingTablePlaced(level, companion);
                if (tablePos == null) {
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
            LiveRecipeResolver.DynamicCraftOutcome outcome = LiveRecipeResolver.craftFromLiveRecipes(
                    server, companion, task.itemQuery(), task.count(), true
            );
            if (outcome.ok()) {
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
