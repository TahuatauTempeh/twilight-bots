package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Objects;

/**
 * 0-token Java farming goal: finds mature nearby crops (wheat, carrots, potatoes, beetroots),
 * harvests them with real drops, and replants them at age 0 automatically.
 */
public final class CompanionFarmGoal extends Goal {
    private static final int SEARCH_RADIUS_XZ = 14;
    private static final int SEARCH_RADIUS_Y = 3;
    private static final double HARVEST_REACH_SQ = 9.0; // 3 blocks

    private final CompanionEntity companion;
    private final PathObstacleBreaker obstacleBreaker = new PathObstacleBreaker();
    private BlockPos currentCrop;
    private int navCooldown = 0;
    private int harvestedCount = 0;
    private int stuckTicks = 0;

    public record FarmTask(String cropFilter, int maxHarvest) {
    }

    public CompanionFarmGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return companion.getMode() == CompanionMode.FARM && companion.getFarmTask() != null;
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
        currentCrop = null;
        navCooldown = 0;
        harvestedCount = 0;
        stuckTicks = 0;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        FarmTask task = companion.getFarmTask();
        if (task == null) {
            finish();
            return;
        }

        if (navCooldown > 0) {
            navCooldown--;
        }

        if (currentCrop == null || !isMatureTargetCrop(level, currentCrop, task.cropFilter())) {
            if (harvestedCount >= task.maxHarvest()) {
                finish();
                return;
            }
            currentCrop = findNearestMatureCrop(level, companion.blockPosition(), task.cropFilter());
            stuckTicks = 0;
            if (currentCrop == null) {
                if (harvestedCount == 0) {
                    companion.sayInChat("no ripe crops nearby to harvest.");
                }
                finish();
                return;
            }
        }

        Vec3 center = Vec3.atCenterOf(currentCrop);
        companion.getLookControl().setLookAt(center.x, center.y, center.z);
        if (companion.distanceToSqr(center) <= HARVEST_REACH_SQ) {
            obstacleBreaker.reset(level, companion);
            companion.getNavigation().stop();
            BlockState state = level.getBlockState(currentCrop);
            if (state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state)) {
                Block.dropResources(state, level, currentCrop, null, companion, companion.getMainHandItem());
                // Replant cleanly at age 0!
                level.setBlockAndUpdate(currentCrop, crop.getStateForAge(0));
                companion.recordBrokenBlockPos(currentCrop);
                companion.collectDropsAroundBlock(level, currentCrop, 2.25);
                companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
                companion.playSound(SoundEvents.CROP_PLANTED, 0.7F, 1.0F);
                harvestedCount++;
            }
            currentCrop = null;
            return;
        }

        if (obstacleBreaker.tickApproachRecovery(level, companion, currentCrop)) {
            stuckTicks = 0;
            return;
        }

        if (navCooldown <= 0) {
            companion.getNavigation().moveTo(center.x, center.y, center.z, 1.05);
            navCooldown = 12;
        }

        stuckTicks++;
        if (stuckTicks > 60) {
            currentCrop = null;
            stuckTicks = 0;
        }
    }

    private void finish() {
        companion.clearFarmTask();
        companion.setMode(CompanionMode.ROAM);
        companion.notifyStatusChanged();
    }

    private static BlockPos findNearestMatureCrop(ServerLevel level, BlockPos origin, String filter) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -SEARCH_RADIUS_XZ; dx <= SEARCH_RADIUS_XZ; dx++) {
            for (int dy = -SEARCH_RADIUS_Y; dy <= SEARCH_RADIUS_Y; dy++) {
                for (int dz = -SEARCH_RADIUS_XZ; dz <= SEARCH_RADIUS_XZ; dz++) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (isMatureTargetCrop(level, pos, filter)) {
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

    private static boolean isMatureTargetCrop(ServerLevel level, BlockPos pos, String filter) {
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof CropBlock crop) || !crop.isMaxAge(state)) {
            return false;
        }
        if (filter == null || filter.isBlank() || "all".equalsIgnoreCase(filter) || "crops".equalsIgnoreCase(filter)) {
            return true;
        }
        String path = BuiltInRegistries.BLOCK.getKey(crop).getPath().toLowerCase();
        return path.contains(filter.toLowerCase());
    }
}
