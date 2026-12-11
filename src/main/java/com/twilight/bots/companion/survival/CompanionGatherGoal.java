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
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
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
 * 0-token Java resource gathering goal triggered by natural chat or bridge commands.
 * - Strict whole-token block matching (never mines phantom/air/filler-word blocks!)
 * - Whole-tree chopping: flood-fills the entire connected tree trunk (bottom to top)
 *   and supports `singleTreeMode` ("mine a tree" -> chops 1 whole tree and stops!)
 * - Spatial targeting: supports NEAR_WATER (water/beach), IN_FRONT_OF_PLAYER, and IN_FRONT_OF_BOT
 * - Natural cobblestone support: asking for "cobblestone" also matches natural stone blocks
 */
public final class CompanionGatherGoal extends Goal {
    private static final int DEFAULT_SEARCH_XZ = 18;
    private static final int MINERAL_SEARCH_XZ = 22;
    private static final int SEARCH_RADIUS_Y = 7;
    private static final int MINERAL_SEARCH_Y = 10;
    private static final double MINE_REACH = 5.1;
    private static final double MINE_REACH_SQ = 26.01;  // ~5.1 blocks
    private static final int STUCK_CHECK_TICKS = 20;
    private static final int GIVE_UP_STUCK_TICKS = 60;
    private static final long BLACKLIST_MS = 20_000L;
    private static final int MAX_TREE_LOGS = 24;

    private static final Set<String> IGNORED_FILLER_QUERIES = Set.of(
            "the", "that", "this", "some", "down", "here", "there", "more", "all", "any", "one"
    );

    private final CompanionEntity companion;
    private final Map<BlockPos, Long> unreachableUntil = new HashMap<>();
    private final Deque<BlockPos> activeTreeQueue = new ArrayDeque<>();
    private final PathObstacleBreaker obstacleBreaker = new PathObstacleBreaker();

    private BlockPos currentTarget;
    private BlockPos treeBasePos;
    private boolean startedSingleTree = false;
    private boolean minedAnyBlock = false;
    private int minedCount = 0;
    private String lastTaskQuery = "";
    private int breakTimer = 0;
    private int currentBreakDuration = 14;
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
        if (companion.level() instanceof ServerLevel level) {
            if (currentTarget != null) {
                level.destroyBlockProgress(companion.getId(), currentTarget, -1);
            }
            obstacleBreaker.reset(level, companion);
        }
        currentTarget = null;
        treeBasePos = null;
        activeTreeQueue.clear();
        startedSingleTree = false;
        minedAnyBlock = false;
        minedCount = 0;
        lastTaskQuery = "";
        breakTimer = 0;
        currentBreakDuration = 14;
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

        // If asked to mine iron/copper/lapis ore without a stone+ pickaxe, auto-upgrade to stone_pickaxe!
        if (requiresStonePickaxe(normalizedQuery) && !EquipmentSelector.hasStoneOrBetterPickaxe(companion)) {
            if (!task.prepAttempted()) {
                companion.setPendingFollowUpGather(task.withPrepAttempted());
                if (BasicCrafter.countMatching(companion, "cobblestone") >= 3) {
                    companion.startCraftTask(new CompanionCraftGoal.CraftTask("stone_pickaxe", 1, false));
                } else {
                    companion.setPendingFollowUpCraft(new CompanionCraftGoal.CraftTask("stone_pickaxe", 1, false));
                    companion.startGatherTask(new GatherTask("cobblestone", 3, false, GatherHint.NONE, null, false));
                }
                companion.notifyStatusChanged();
                return;
            }
            companion.sayInChat("need a stone pickaxe to mine " + normalizedQuery.replace('_', ' ') + ".");
            finishGathering();
            return;
        }

        // If asked to mine stone/cobblestone/coal without any pickaxe, automatically prepare a wooden pickaxe!
        if (requiresPickaxe(normalizedQuery) && !EquipmentSelector.hasPickaxe(companion)) {
            if (!task.prepAttempted()) {
                companion.setPendingFollowUpGather(task.withPrepAttempted());
                companion.startCraftTask(new CompanionCraftGoal.CraftTask("wooden_pickaxe", 1, false));
                companion.notifyStatusChanged();
                return;
            }
            companion.sayInChat("need a pickaxe to mine " + normalizedQuery.replace('_', ' ') + ".");
            finishGathering();
            return;
        }

        if (navCooldown > 0) {
            navCooldown--;
        }

        if (currentTarget == null || !isValidTarget(level, currentTarget, normalizedQuery)) {
            if (currentTarget != null) {
                level.destroyBlockProgress(companion.getId(), currentTarget, -1);
            }
            obstacleBreaker.reset(level, companion);
            currentTarget = pickNextTarget(level, task, normalizedQuery);
            breakTimer = 0;
            stuckTicks = 0;
            lastCheckPos = companion.position();
            if (currentTarget == null) {
                if (!minedAnyBlock) {
                    companion.recordActionResult("mine " + normalizedQuery + " FAILED: none nearby");
                    if (!companion.isAutoProgress()) {
                        companion.sayInChat("couldn't find any " + normalizedQuery.replace('_', ' ') + " nearby.");
                    }
                }
                finishGathering();
                return;
            }
            lastTaskQuery = normalizedQuery;
            BlockState targetState = level.getBlockState(currentTarget);
            EquipmentSelector.equipBestToolForBlock(companion, targetState);
            currentBreakDuration = BlockInteractionHelper.computeBreakTicks(
                    level, companion, currentTarget, targetState, companion.getMainHandItem()
            );
        }

        Vec3 targetCenter = Vec3.atCenterOf(currentTarget);
        var visibleHit = BlockInteractionHelper.findVisibleFaceHit(level, companion, currentTarget, MINE_REACH);
        Vec3 lookPoint = visibleHit.orElse(targetCenter);
        companion.getLookControl().setLookAt(lookPoint.x, lookPoint.y, lookPoint.z);
        double distSq = companion.distanceToSqr(targetCenter);

        boolean canReachCleanly = visibleHit.isPresent() || (distSq <= MINE_REACH_SQ && isLogQuery(normalizedQuery));
        if (canReachCleanly) {
            obstacleBreaker.reset(level, companion);
            companion.getNavigation().stop();
            stuckTicks = 0;
            BlockState targetState = level.getBlockState(currentTarget);
            if (breakTimer == 0) {
                EquipmentSelector.equipBestToolForBlock(companion, targetState);
                currentBreakDuration = BlockInteractionHelper.computeBreakTicks(
                        level, companion, currentTarget, targetState, companion.getMainHandItem()
                );
            }
            breakTimer++;
            int crackStage = Math.min(9, (breakTimer * 10) / Math.max(1, currentBreakDuration));
            level.destroyBlockProgress(companion.getId(), currentTarget, crackStage);
            if (breakTimer == 1 || breakTimer % 6 == 0) {
                companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            }
            if (breakTimer >= currentBreakDuration) {
                breakTimer = 0;
                level.destroyBlockProgress(companion.getId(), currentTarget, -1);
                if (isValidTarget(level, currentTarget, normalizedQuery)) {
                    if (BlockInteractionHelper.breakAndCollectBlock(
                            level, companion, currentTarget, companion.getMainHandItem()
                    )) {
                        companion.decrementGatherTask();
                        companion.setLastGatheredQuery(normalizedQuery);
                        minedAnyBlock = true;
                        minedCount++;
                        if (!isLogQuery(normalizedQuery) && companion.getBehaviors().isAutoTorch()) {
                            BasicCrafter.tryPlaceTorchIfDark(level, companion);
                        }
                    }
                }
                currentTarget = null;
                boolean singleTreeDone = task.singleTreeMode() && startedSingleTree && activeTreeQueue.isEmpty();
                boolean countDone = (companion.getGatherTask() == null
                        || companion.getGatherTask().remainingCount() <= 0) && activeTreeQueue.isEmpty();
                if (singleTreeDone || countDone) {
                    finishGathering();
                }
            }
            return;
        }
        if (breakTimer > 0) {
            breakTimer = 0;
            level.destroyBlockProgress(companion.getId(), currentTarget, -1);
        }

        if (obstacleBreaker.isBreaking()) {
            if (obstacleBreaker.tickBreakIfBlocked(level, companion, currentTarget)) {
                stuckTicks = 0;
                lastCheckPos = companion.position();
                return;
            }
        }

        if (navCooldown <= 0) {
            BlockPos walkTarget = isLogQuery(normalizedQuery) ? findGroundNear(level, currentTarget) : currentTarget;
            companion.getNavigation().moveTo(walkTarget.getX() + 0.5, walkTarget.getY(), walkTarget.getZ() + 0.5, 1.08);
            navCooldown = 12;
        }

        stuckTicks += companion.getNavigation().isDone() ? 2 : 1;
        // If target is directly overhead (e.g., tall birch/oak tree top) and out of reach,
        // pillar up quickly instead of waiting passively under the trunk!
        double horizDistSq = Math.pow(companion.getX() - targetCenter.x, 2)
                + Math.pow(companion.getZ() - targetCenter.z, 2);
        if (horizDistSq <= 6.25 && currentTarget.getY() >= companion.blockPosition().getY() + 3 && stuckTicks >= 10) {
            if (MovementAssist.tryPillarUp(level, companion)) {
                stuckTicks = 0;
                return;
            }
        }

        if (stuckTicks >= STUCK_CHECK_TICKS && (stuckTicks % STUCK_CHECK_TICKS == 0 || companion.getNavigation().isDone())) {
            Vec3 nowPos = companion.position();
            if (MovementAssist.isStuck(lastCheckPos, nowPos) || companion.getNavigation().isDone()) {
                if (handleStuckWhileGathering(level, currentTarget)) {
                    stuckTicks = 0;
                    lastCheckPos = nowPos;
                    return;
                }
            } else {
                stuckTicks = 0;
                obstacleBreaker.resetProgressCounter();
            }
            lastCheckPos = nowPos;
        }

        if (stuckTicks >= GIVE_UP_STUCK_TICKS) {
            obstacleBreaker.reset(level, companion);
            unreachableUntil.put(currentTarget.immutable(), System.currentTimeMillis() + BLACKLIST_MS);
            currentTarget = null;
            stuckTicks = 0;
        }
    }

    private BlockPos pickNextTarget(ServerLevel level, GatherTask task, String normalizedQuery) {
        while (!activeTreeQueue.isEmpty()) {
            BlockPos queued = activeTreeQueue.pollFirst();
            if (isValidTarget(level, queued, normalizedQuery) && !unreachableUntil.containsKey(queued)) {
                return queued;
            }
        }

        if (task.singleTreeMode() && startedSingleTree) {
            return null;
        }

        BlockPos next = findBestReachableBlock(level, companion.blockPosition(), task, normalizedQuery);
        if (next != null && isLogQuery(normalizedQuery)) {
            List<BlockPos> fullTree = collectConnectedTreeLogs(level, next);
            if (!fullTree.isEmpty()) {
                startedSingleTree = true;
                treeBasePos = fullTree.get(0);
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

    private boolean handleStuckWhileGathering(ServerLevel level, BlockPos target) {
        BlockPos feet = companion.blockPosition();
        if (target.getY() >= feet.getY() + 3) {
            if (MovementAssist.tryPillarUp(level, companion)) {
                return true;
            }
        }
        if (obstacleBreaker.tickBreakIfBlocked(level, companion, target)) {
            return true;
        }
        companion.triggerJump();
        return false;
    }

    private void finishGathering() {
        if (treeBasePos != null && companion.level() instanceof ServerLevel level) {
            BasicCrafter.tryReplantSapling(level, companion, treeBasePos);
        }
        if (minedCount > 0 && !lastTaskQuery.isEmpty()) {
            companion.recordActionResult("mined " + minedCount + " " + lastTaskQuery);
        }
        treeBasePos = null;
        activeTreeQueue.clear();
        startedSingleTree = false;
        minedAnyBlock = false;
        minedCount = 0;
        lastTaskQuery = "";
        companion.clearGatherTask();
        CompanionCraftGoal.CraftTask nextCraft = companion.pollPendingFollowUpCraft();
        if (nextCraft != null) {
            companion.startCraftTask(nextCraft);
            companion.notifyStatusChanged();
            return;
        }
        companion.setMode(CompanionMode.ROAM);
        companion.notifyStatusChanged();
    }

    private BlockPos findBestReachableBlock(
            ServerLevel level, BlockPos origin, GatherTask task, String normalizedQuery
    ) {
        long now = System.currentTimeMillis();
        unreachableUntil.entrySet().removeIf(entry -> entry.getValue() <= now);

        int radiusXZ = isLogQuery(normalizedQuery) ? DEFAULT_SEARCH_XZ : MINERAL_SEARCH_XZ;
        int radiusY = isLogQuery(normalizedQuery) ? SEARCH_RADIUS_Y : MINERAL_SEARCH_Y;
        GatherHint hint = task.hint() != null ? task.hint() : GatherHint.NONE;
        Vec3 focus = task.focusPoint();

        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;

        for (int dx = -radiusXZ; dx <= radiusXZ; dx++) {
            for (int dy = -radiusY; dy <= radiusY; dy++) {
                for (int dz = -radiusXZ; dz <= radiusXZ; dz++) {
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
                    double spatialAdjustment = computeSpatialScore(level, candidate, hint, focus);

                    double score = horizDist + heightPenalty + exposedBonus + spatialAdjustment;
                    if (score < bestScore) {
                        bestScore = score;
                        best = candidate.immutable();
                    }
                }
            }
        }
        return best;
    }

    private static double computeSpatialScore(ServerLevel level, BlockPos candidate, GatherHint hint, Vec3 focus) {
        if (hint == GatherHint.NEAR_WATER) {
            return isNearWaterOrBeach(level, candidate) ? -20.0 : 18.0;
        }
        if ((hint == GatherHint.IN_FRONT_OF_PLAYER || hint == GatherHint.IN_FRONT_OF_BOT) && focus != null) {
            return Vec3.atCenterOf(candidate).distanceTo(focus) * 2.5;
        }
        return 0.0;
    }

    private static boolean isNearWaterOrBeach(ServerLevel level, BlockPos pos) {
        for (int dx = -6; dx <= 6; dx += 2) {
            for (int dy = -3; dy <= 1; dy++) {
                for (int dz = -6; dz <= 6; dz += 2) {
                    BlockState state = level.getBlockState(pos.offset(dx, dy, dz));
                    if (state.is(Blocks.WATER) || state.is(Blocks.SAND)) {
                        return true;
                    }
                }
            }
        }
        return false;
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

    public static boolean requiresStonePickaxe(String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isEmpty()) {
            return false;
        }
        return "iron_ore".equals(normalizedQuery)
                || "deepslate_iron_ore".equals(normalizedQuery)
                || "copper_ore".equals(normalizedQuery)
                || "deepslate_copper_ore".equals(normalizedQuery)
                || "lapis_ore".equals(normalizedQuery)
                || "deepslate_lapis_ore".equals(normalizedQuery);
    }

    public static boolean requiresPickaxe(String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isEmpty()) {
            return false;
        }
        return "cobblestone".equals(normalizedQuery)
                || "stone".equals(normalizedQuery)
                || normalizedQuery.endsWith("_ore")
                || normalizedQuery.contains("deepslate")
                || normalizedQuery.contains("sandstone")
                || "andesite".equals(normalizedQuery)
                || "diorite".equals(normalizedQuery)
                || "granite".equals(normalizedQuery)
                || "netherrack".equals(normalizedQuery)
                || "obsidian".equals(normalizedQuery);
    }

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
            case "cobble", "cobblestone", "rock", "rocks" -> "cobblestone";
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
        // Mining natural stone drops cobblestone in vanilla Minecraft!
        if ("cobblestone".equals(normalizedQuery)) {
            return "cobblestone".equals(blockPath) || "stone".equals(blockPath) || "deepslate".equals(blockPath);
        }
        // Automatically match deepslate_*_ore variants (e.g. "iron_ore" matches "deepslate_iron_ore")!
        if (normalizedQuery.endsWith("_ore") && blockPath.equals("deepslate_" + normalizedQuery)) {
            return true;
        }
        return blockPath.equals(normalizedQuery)
                || (fullId != null && fullId.equals(normalizedQuery))
                || blockPath.endsWith("_" + normalizedQuery)
                || blockPath.startsWith(normalizedQuery + "_")
                || blockPath.contains("_" + normalizedQuery + "_");
    }

    public record GatherTask(
            String blockQuery,
            int remainingCount,
            boolean singleTreeMode,
            GatherHint hint,
            Vec3 focusPoint,
            boolean prepAttempted
    ) {
        public GatherTask(String blockQuery, int remainingCount) {
            this(blockQuery, remainingCount, false, GatherHint.NONE, null, false);
        }

        public GatherTask(
                String blockQuery,
                int remainingCount,
                boolean singleTreeMode,
                GatherHint hint,
                Vec3 focusPoint
        ) {
            this(blockQuery, remainingCount, singleTreeMode, hint, focusPoint, false);
        }

        public GatherTask decrement() {
            return new GatherTask(
                    blockQuery, Math.max(0, remainingCount - 1), singleTreeMode, hint, focusPoint, prepAttempted
            );
        }

        public GatherTask withPrepAttempted() {
            return new GatherTask(blockQuery, remainingCount, singleTreeMode, hint, focusPoint, true);
        }
    }
}
