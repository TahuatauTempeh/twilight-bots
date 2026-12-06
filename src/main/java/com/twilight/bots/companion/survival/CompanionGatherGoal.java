package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 0-token Java resource gathering goal triggered by `mine <block> [count]` / `gather`.
 * Prioritizes lowest reachable exposed blocks, uses player-like 4.5-block reach, clears blocking
 * leaves, jump-places blocks (pillars up) if a target is above reach, and skips unreachable blocks.
 */
public final class CompanionGatherGoal extends Goal {
    private static final int SEARCH_RADIUS_XZ = 16;
    private static final int SEARCH_RADIUS_Y = 5;
    private static final double MINE_REACH_SQ = 20.25; // 4.5 blocks (matches real player reach)
    private static final int BREAK_DELAY_TICKS = 16;   // snappy ~0.8s per block
    private static final int STUCK_CHECK_TICKS = 20;
    private static final int GIVE_UP_STUCK_TICKS = 60; // skip unreachable block after 3s
    private static final long BLACKLIST_MS = 20_000L;

    private final CompanionEntity companion;
    private final Map<BlockPos, Long> unreachableUntil = new HashMap<>();

    private BlockPos currentTarget;
    private int breakTimer = 0;
    private int navCooldown = 0;
    private int stuckTicks = 0;
    private Vec3 lastCheckPos;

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
        stuckTicks = 0;
        lastCheckPos = null;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        GatherTask task = companion.getGatherTask();
        if (task == null || task.remainingCount() <= 0) {
            finishGathering();
            return;
        }

        if (navCooldown > 0) {
            navCooldown--;
        }

        if (currentTarget == null || !matchesBlock(level.getBlockState(currentTarget), task.blockQuery())) {
            currentTarget = findBestReachableBlock(level, companion.blockPosition(), task.blockQuery());
            breakTimer = 0;
            stuckTicks = 0;
            lastCheckPos = companion.position();
            if (currentTarget == null) {
                finishGathering();
                return;
            }
        }

        Vec3 targetCenter = Vec3.atCenterOf(currentTarget);
        companion.getLookControl().setLookAt(targetCenter.x, targetCenter.y, targetCenter.z);
        double distSq = companion.distanceToSqr(targetCenter);

        if (distSq <= MINE_REACH_SQ) {
            companion.getNavigation().stop();
            stuckTicks = 0;
            breakTimer++;
            if (breakTimer % 5 == 0) {
                companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            }
            if (breakTimer >= BREAK_DELAY_TICKS) {
                breakTimer = 0;
                if (level.destroyBlock(currentTarget, true, companion, 512)) {
                    companion.decrementGatherTask();
                }
                currentTarget = null;
                if (companion.getGatherTask() == null || companion.getGatherTask().remainingCount() <= 0) {
                    finishGathering();
                }
            }
            return;
        }

        // Move toward target and detect if stuck staring at a high/blocked block
        if (navCooldown <= 0) {
            companion.getNavigation().moveTo(targetCenter.x, targetCenter.y, targetCenter.z, 1.08);
            navCooldown = 12;
        }

        stuckTicks++;
        if (stuckTicks % STUCK_CHECK_TICKS == 0) {
            Vec3 nowPos = companion.position();
            if (MovementAssist.isStuck(lastCheckPos, nowPos)) {
                handleStuckWhileGathering(level, currentTarget);
            } else {
                stuckTicks = 0;
            }
            lastCheckPos = nowPos;
        }

        if (stuckTicks >= GIVE_UP_STUCK_TICKS) {
            unreachableUntil.put(currentTarget.immutable(), System.currentTimeMillis() + BLACKLIST_MS);
            currentTarget = null;
            stuckTicks = 0;
        }
    }

    private void handleStuckWhileGathering(ServerLevel level, BlockPos target) {
        BlockPos feet = companion.blockPosition();
        // If target is above us, try jump-placing a block underneath to pillar up!
        if (target.getY() > feet.getY() + 2) {
            if (MovementAssist.tryPillarUp(level, companion)) {
                stuckTicks = 0;
                return;
            }
        }
        // Clear blocking leaves/foliage in front of our face or overhead
        Vec3 dir = Vec3.atCenterOf(target).subtract(companion.position()).normalize();
        BlockPos frontFace = BlockPos.containing(
                companion.getX() + dir.x,
                companion.getY() + 1.0,
                companion.getZ() + dir.z
        );
        MovementAssist.tryClearSoftObstacle(level, companion, frontFace);
        MovementAssist.tryClearSoftObstacle(level, companion, feet.above(2));
        companion.triggerJump();
    }

    private void finishGathering() {
        companion.clearGatherTask();
        companion.setMode(CompanionMode.ROAM);
        companion.notifyStatusChanged();
    }

    private BlockPos findBestReachableBlock(ServerLevel level, BlockPos origin, String query) {
        long now = System.currentTimeMillis();
        unreachableUntil.entrySet().removeIf(entry -> entry.getValue() <= now);

        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;

        for (int dx = -SEARCH_RADIUS_XZ; dx <= SEARCH_RADIUS_XZ; dx++) {
            for (int dy = -SEARCH_RADIUS_Y; dy <= SEARCH_RADIUS_Y; dy++) {
                for (int dz = -SEARCH_RADIUS_XZ; dz <= SEARCH_RADIUS_XZ; dz++) {
                    BlockPos candidate = origin.offset(dx, dy, dz);
                    if (unreachableUntil.containsKey(candidate)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(candidate);
                    if (state.isAir() || state.getDestroySpeed(level, candidate) < 0) {
                        continue;
                    }
                    if (!matchesBlock(state, query)) {
                        continue;
                    }
                    // Strongly prefer eye/ground-level exposed blocks over high canopy or buried blocks
                    double horizDist = Math.hypot(dx, dz);
                    double heightPenalty = (dy > 2 ? dy * 4.5 : Math.abs(dy) * 2.0);
                    double exposedBonus = hasExposedSide(level, candidate) ? 0.0 : 8.0;
                    double score = horizDist + heightPenalty + exposedBonus;
                    if (score < bestScore) {
                        bestScore = score;
                        best = candidate.immutable();
                    }
                }
            }
        }
        return best;
    }

    private static boolean hasExposedSide(ServerLevel level, BlockPos pos) {
        for (Direction dir : Direction.values()) {
            BlockState neighbor = level.getBlockState(pos.relative(dir));
            if (neighbor.isAir() || neighbor.canBeReplaced()) {
                return true;
            }
        }
        return false;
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
