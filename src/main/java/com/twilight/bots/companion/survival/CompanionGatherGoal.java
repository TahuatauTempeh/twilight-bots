package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Objects;

/**
 * 0-token Java resource gathering goal triggered by `mine <block> [count]` / `gather`.
 * Finds matching nearby blocks, walks up to them, breaks them with a realistic cooldown,
 * and transitions back to STAY when the requested count is reached.
 */
public final class CompanionGatherGoal extends Goal {
    private static final int SEARCH_RADIUS_XZ = 16;
    private static final int SEARCH_RADIUS_Y = 6;
    private static final double MINE_REACH_SQ = 12.25; // 3.5 blocks
    private static final int BREAK_DELAY_TICKS = 20;   // 1 second per block

    private final CompanionEntity companion;
    private BlockPos currentTarget;
    private int breakTimer = 0;
    private int navCooldown = 0;

    public CompanionGatherGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return companion.getMode() == CompanionMode.MINE
                && companion.getGatherTask() != null
                && companion.getGatherTask().remainingCount() > 0;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void stop() {
        currentTarget = null;
        breakTimer = 0;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        GatherTask task = companion.getGatherTask();
        if (task == null || task.remainingCount() <= 0) {
            companion.setMode(CompanionMode.STAY);
            return;
        }

        if (navCooldown > 0) {
            navCooldown--;
        }

        if (currentTarget == null || !matchesBlock(level.getBlockState(currentTarget), task.blockQuery())) {
            currentTarget = findNearestMatchingBlock(level, companion.blockPosition(), task.blockQuery());
            breakTimer = 0;
            if (currentTarget == null) {
                companion.clearGatherTask();
                companion.setMode(CompanionMode.STAY);
                return;
            }
        }

        Vec3 targetCenter = Vec3.atCenterOf(currentTarget);
        companion.getLookControl().setLookAt(targetCenter.x, targetCenter.y, targetCenter.z);
        double distSq = companion.distanceToSqr(targetCenter);

        if (distSq <= MINE_REACH_SQ) {
            companion.getNavigation().stop();
            breakTimer++;
            if (breakTimer % 6 == 0) {
                companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            }
            if (breakTimer >= BREAK_DELAY_TICKS) {
                breakTimer = 0;
                if (level.destroyBlock(currentTarget, true, companion, 512)) {
                    companion.decrementGatherTask();
                }
                currentTarget = null;
                if (companion.getGatherTask() == null || companion.getGatherTask().remainingCount() <= 0) {
                    companion.clearGatherTask();
                    companion.setMode(CompanionMode.STAY);
                }
            }
        } else if (navCooldown <= 0) {
            companion.getNavigation().moveTo(targetCenter.x, targetCenter.y, targetCenter.z, 1.05);
            navCooldown = 12;
        }
    }

    private static BlockPos findNearestMatchingBlock(ServerLevel level, BlockPos origin, String query) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -SEARCH_RADIUS_XZ; dx <= SEARCH_RADIUS_XZ; dx++) {
            for (int dy = -SEARCH_RADIUS_Y; dy <= SEARCH_RADIUS_Y; dy++) {
                for (int dz = -SEARCH_RADIUS_XZ; dz <= SEARCH_RADIUS_XZ; dz++) {
                    BlockPos candidate = origin.offset(dx, dy, dz);
                    BlockState state = level.getBlockState(candidate);
                    if (state.isAir() || state.getDestroySpeed(level, candidate) < 0) {
                        continue;
                    }
                    if (matchesBlock(state, query)) {
                        double distSq = candidate.distSqr(origin);
                        if (distSq < bestDistSq) {
                            bestDistSq = distSq;
                            best = candidate;
                        }
                    }
                }
            }
        }
        return best;
    }

    public static boolean matchesBlock(BlockState state, String query) {
        if (state == null || state.isAir() || query == null || query.isBlank()) {
            return false;
        }
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().toLowerCase();
        String full = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().toLowerCase();
        String normalized = query.trim().toLowerCase();
        return path.equals(normalized) || full.equals(normalized) || path.contains(normalized);
    }

    public record GatherTask(String blockQuery, int remainingCount) {
        public GatherTask decrement() {
            return new GatherTask(blockQuery, Math.max(0, remainingCount - 1));
        }
    }
}
