package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.Blocks;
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
    private BlockPos placedTempTablePos;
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
        reclaimTempTableIfAwayFromBase();
        tablePos = null;
        placedTempTablePos = null;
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
                companion.recordActionResult("crafted " + outcome.craftedCount() + " " + outcome.itemId());
                finishCraft();
                return;
            }
            if (tryGatherPrerequisiteWood(task)) {
                return;
            }
            companion.recordActionResult("craft " + task.itemQuery() + " FAILED: " + outcome.message());
            if (!companion.isAutoProgress()) {
                companion.sayInChat("can't craft " + task.itemQuery().replace('_', ' ') + " (" + outcome.message() + ").");
            }
            finishCraft();
            return;
        }

        // 3x3 recipe: find an existing crafting table nearby, or place one down!
        if (tablePos == null) {
            tablePos = BasicCrafter.findNearbyCraftingTable(level, companion.blockPosition(), TABLE_SEARCH_RADIUS);
            if (tablePos == null) {
                tablePos = BasicCrafter.ensureCraftingTablePlaced(level, companion);
                if (tablePos != null) {
                    placedTempTablePos = tablePos;
                } else {
                    if (tryGatherPrerequisiteWood(task)) {
                        return;
                    }
                    companion.recordActionResult("craft " + task.itemQuery() + " FAILED: need crafting_table/wood");
                    if (!companion.isAutoProgress()) {
                        companion.sayInChat("need a crafting table or wood to craft " + task.itemQuery().replace('_', ' ') + ".");
                    }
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
                companion.recordActionResult("crafted " + outcome.craftedCount() + " " + outcome.itemId());
                finishCraft();
                return;
            }
            if (tryGatherPrerequisiteWood(task)) {
                return;
            }
            companion.recordActionResult("craft " + task.itemQuery() + " FAILED: " + outcome.message());
            if (!companion.isAutoProgress()) {
                companion.sayInChat("can't craft " + task.itemQuery().replace('_', ' ') + " (" + outcome.message() + ").");
            }
            finishCraft();
        } else if (navCooldown <= 0) {
            companion.getNavigation().moveTo(center.x, center.y, center.z, 1.05);
            navCooldown = 12;
        }
    }

    private boolean tryGatherPrerequisiteWood(CraftTask task) {
        if (task.prepAttempted()) {
            return false;
        }
        String q = task.itemQuery().toLowerCase();
        boolean woodBased = q.contains("wood") || q.contains("plank") || q.contains("stick")
                || q.contains("crafting_table") || q.contains("chest") || q.contains("pickaxe")
                || q.contains("sword") || q.contains("axe") || q.contains("shovel") || q.contains("hoe")
                || q.contains("door") || q.contains("boat") || q.contains("fence") || q.contains("torch");
        if (!woodBased) {
            return false;
        }
        companion.setPendingFollowUpCraft(new CraftTask(task.itemQuery(), task.count(), true));
        companion.startGatherTask(new CompanionGatherGoal.GatherTask(
                "log", 12, true, GatherHint.NONE, null, true
        ));
        companion.notifyStatusChanged();
        return true;
    }

    private void finishCraft() {
        reclaimTempTableIfAwayFromBase();
        companion.clearCraftTask();
        CompanionGatherGoal.GatherTask nextGather = companion.pollPendingFollowUpGather();
        if (nextGather != null) {
            companion.startGatherTask(nextGather);
            companion.notifyStatusChanged();
            return;
        }
        companion.setMode(CompanionMode.ROAM);
        companion.notifyStatusChanged();
    }

    private void reclaimTempTableIfAwayFromBase() {
        if (placedTempTablePos == null || !(companion.level() instanceof ServerLevel level)) {
            return;
        }
        BlockPos pos = placedTempTablePos;
        placedTempTablePos = null;
        // Keep the crafting table if placed right at home/base; reclaim it if placed out in the wild!
        BlockPos baseAnchor = companion.recallPlace("base").orElse(companion.getHomePos());
        if (baseAnchor != null && pos.distSqr(baseAnchor) <= 144.0) {
            return;
        }
        if (level.getBlockState(pos).is(Blocks.CRAFTING_TABLE)) {
            level.destroyBlock(pos, false, companion, 512);
            companion.getBackpack().addItem(new ItemStack(Items.CRAFTING_TABLE, 1));
        }
    }

    public record CraftTask(String itemQuery, int count, boolean prepAttempted) {
        public CraftTask(String itemQuery, int count) {
            this(itemQuery, count, false);
        }
    }
}
