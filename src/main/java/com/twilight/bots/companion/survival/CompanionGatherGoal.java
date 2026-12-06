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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 0-token Java resource gathering goal triggered by `mine <block> [count]` / `gather`.
 * - Strict whole-token block matching (never mines phantom/air/filler-word blocks!)
 * - Whole-tree chopping: when mining logs/trees, flood-fills the entire connected tree trunk
 *   (bottom to top) and finishes the WHOLE tree before moving on so trees are never left floating!
 * - Uses player-like reach, clears blocking leaves, and jump-pillars if a log is above reach.
 */
public final class CompanionGatherGoal extends Goal {
    private static final int SEARCH_RADIUS_XZ = 16;
    private static final int SEARCH_RADIUS_Y = 5;
    private static final double MINE_REACH_SQ = 27.0;  // ~5.2 blocks (reaches full oak/birch trunks cleanly)
    private static final int BREAK_DELAY_TICKS = 14;   // snappy ~0.7s per block
    private static final int STUCK_CHECK_TICKS = 20;
    private static final int GIVE_UP_STUCK_TICKS = 60;
    private static final long BLACKLIST_MS = 20_000L;
    private static final int MAX_TREE_LOGS = 18;

    private static final Set<String> IGNORED_FILLER_QUERIES = Set.of(
            "the", "that", "this", "some", "down", "here", "there", "more", "all", "any", "one"
    );

    private final CompanionEntity companion;
    private final Map<BlockPos, Long> unreachableUntil = new HashMap<>();
    private final Deque<BlockPos> activeTreeQueue = new ArrayDeque<>();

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
        activeTreeQueue.clear();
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

        String normalizedQuery = normalizeBlockQuery(task.blockQuery());
        if (normalizedQuery.isEmpty()) {
            finishGathering();
            return;
        }

        if (navCooldown > 0) {
            navCooldown--;
        }

        if (currentTarget == null || !isValidTarget(level, currentTarget, normalizedQuery)) {
            currentTarget = pickNextTarget(level, normalizedQuery);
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
                if (isValidTarget(level, currentTarget, normalizedQuery)
                        && level.destroyBlock(currentTarget, true, companion, 512)) {
                    companion.decrementGatherTask();
                }
                currentTarget = null;
                // Keep finishing the current tree trunk cleanly even if count hit 0 mid-tree!
                if ((companion.getGatherTask() == null || companion.getGatherTask().remainingCount() <= 0)
                        && activeTreeQueue.isEmpty()) {
                    finishGathering();
                }
            }
            return;
        }

        if (navCooldown <= 0) {
            // Walk to the ground base below high logs so pathfinding succeeds cleanly
            BlockPos walkTarget = isLogQuery(normalizedQuery) ? findGroundNear(level, currentTarget) : currentTarget;
            companion.getNavigation().moveTo(walkTarget.getX() + 0.5, walkTarget.getY(), walkTarget.getZ() + 0.5, 1.08);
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

    private BlockPos pickNextTarget(ServerLevel level, String normalizedQuery) {
        while (!activeTreeQueue.isEmpty()) {
            BlockPos queued = activeTreeQueue.pollFirst();
            if (isValidTarget(level, queued, normalizedQuery) && !unreachableUntil.containsKey(queued)) {
                return queued;
            }
        }

        BlockPos next = findBestReachableBlock(level, companion.blockPosition(), normalizedQuery);
        if (next != null && isLogQuery(normalizedQuery)) {
            List<BlockPos> fullTree = collectConnectedTreeLogs(level, next);
            if (!fullTree.isEmpty()) {
                for (int i = 1; i < fullTree.size(); i++) {
                    activeTreeQueue.addLast(fullTree.get(i));
                }
                return fullTree.get(0);
            }
        }
        return next;
    }

    /**
     * Flood-fills all connected *_log blocks of one tree and sorts bottom-to-top
     * so the companion cleanly chops the ENTIRE tree without leaving floating trunks!
     */
    private static List<BlockPos> collectConnectedTreeLogs(ServerLevel level, BlockPos seed) {
        Set<BlockPos> visited = new HashSet<>();
        Deque<BlockPos> frontier = new ArrayDeque<>();
        List<BlockPos> treeLogs = new ArrayList<>();

        BlockPos start = seed.immutable();
        visited.add(start);
        frontier.add(start);

        while (!frontier.isEmpty() && treeLogs.size() < MAX_TREE_LOGS) {
            BlockPos current = frontier.pollFirst();
            treeLogs.add(current);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        BlockPos neighbor = current.offset(dx, dy, dz).immutable();
                        if (visited.contains(neighbor)) continue;
                        if (Math.abs(neighbor.getX() - start.getX()) > 3
                                || Math.abs(neighbor.getZ() - start.getZ()) > 3) {
                            continue;
                        }
                        BlockState state = level.getBlockState(neighbor);
                        if (isLogBlock(state)) {
                            visited.add(neighbor);
                            frontier.addLast(neighbor);
                        }
                    }
                }
            }
        }

        // Chop bottom-to-top so we stand cleanly at the base and never leave floating logs
        treeLogs.sort(Comparator.comparingInt(BlockPos::getY));
        return treeLogs;
    }

    private static BlockPos findGroundNear(ServerLevel level, BlockPos target) {
        BlockPos cursor = target;
        for (int i = 0; i < 6; i++) {
            BlockPos below = cursor.below();
            if (!level.getBlockState(below).isAir() && !isLogBlock(level.getBlockState(below))) {
                return cursor;
            }
            cursor = below;
        }
        return target;
    }

    private void handleStuckWhileGathering(ServerLevel level, BlockPos target) {
        BlockPos feet = companion.blockPosition();
        if (target.getY() > feet.getY() + 3) {
            if (MovementAssist.tryPillarUp(level, companion)) {
                stuckTicks = 0;
                return;
            }
        }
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
        activeTreeQueue.clear();
        companion.clearGatherTask();
        companion.setMode(CompanionMode.ROAM);
        companion.notifyStatusChanged();
    }

    private BlockPos findBestReachableBlock(ServerLevel level, BlockPos origin, String normalizedQuery) {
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
                    if (!isValidTarget(level, candidate, normalizedQuery)) {
                        continue;
                    }
                    double horizDist = Math.hypot(dx, dz);
                    double heightPenalty = (dy > 2 ? dy * 3.5 : Math.abs(dy) * 1.5);
                    double exposedBonus = hasExposedSide(level, candidate) ? 0.0 : 12.0;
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

    private static boolean isValidTarget(ServerLevel level, BlockPos pos, String normalizedQuery) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.canBeReplaced() || !state.getFluidState().isEmpty()) {
            return false;
        }
        if (state.getDestroySpeed(level, pos) < 0) {
            return false;
        }
        return matchesBlock(state, normalizedQuery);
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

    private static boolean isLogBlock(BlockState state) {
        if (state == null || state.isAir()) return false;
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().toLowerCase();
        return path.endsWith("_log") || path.endsWith("_stem");
    }

    public static boolean isLogQuery(String normalizedQuery) {
        return "log".equals(normalizedQuery) || normalizedQuery.endsWith("_log");
    }

    /**
     * Normalizes natural block names and rejects English filler words (like "the" or "it")
     * so companions NEVER mine phantom or random substring-matched blocks!
     */
    public static String normalizeBlockQuery(String raw) {
        if (raw == null) {
            return "";
        }
        String clean = raw.trim().toLowerCase().replace('-', '_');
        if (clean.length() < 3 || IGNORED_FILLER_QUERIES.contains(clean)) {
            return "";
        }
        return switch (clean) {
            case "tree", "trees", "wood", "logs", "log" -> "log";
            case "cobble", "rock", "rocks" -> "stone";
            case "coal" -> "coal_ore";
            case "iron" -> "iron_ore";
            case "gold" -> "gold_ore";
            case "diamond", "diamonds" -> "diamond_ore";
            case "copper" -> "copper_ore";
            default -> clean;
        };
    }

    public static boolean matchesBlock(BlockState state, String rawQuery) {
        if (state == null || state.isAir()) {
            return false;
        }
        String query = normalizeBlockQuery(rawQuery);
        if (query.isEmpty()) {
            return false;
        }
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().toLowerCase();
        String full = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().toLowerCase();
        return matchesToken(path, full, query);
    }

    public static boolean matchesToken(String blockPath, String fullId, String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isEmpty() || blockPath == null) {
            return false;
        }
        if ("log".equals(normalizedQuery)) {
            return blockPath.endsWith("_log") || blockPath.endsWith("_stem");
        }
        return blockPath.equals(normalizedQuery)
                || (fullId != null && fullId.equals(normalizedQuery))
                || blockPath.endsWith("_" + normalizedQuery)
                || blockPath.startsWith(normalizedQuery + "_")
                || blockPath.contains("_" + normalizedQuery + "_");
    }

    public record GatherTask(String blockQuery, int remainingCount) {
        public GatherTask decrement() {
            return new GatherTask(blockQuery, Math.max(0, remainingCount - 1));
        }
    }
}
