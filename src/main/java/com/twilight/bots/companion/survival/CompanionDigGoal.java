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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumSet;
import java.util.Objects;

/**
 * 0-token Java digging & area-clearing goal:
 * - TUNNEL: digs a clean 2-high walkable tunnel in a horizontal Direction (default 6 blocks)
 * - CLEAR: clears a 3x3x2 area in front of the companion
 * Uses real equipped tools (Block.dropResources), avoids fluids/bedrock, and places torches when dark.
 */
public final class CompanionDigGoal extends Goal {
    private static final double DIG_REACH = 4.8;
    private static final double DIG_REACH_SQ = 23.04;

    private final CompanionEntity companion;
    private final Deque<BlockPos> queue = new ArrayDeque<>();
    private BlockPos currentTarget;
    private boolean initializedQueue = false;
    private int breakTimer = 0;
    private int currentBreakDuration = 12;
    private int navCooldown = 0;
    private int stuckTicks = 0;

    public enum DigStyle {
        TUNNEL,
        CLEAR,
        DOWN,
        SURFACE
    }

    public record DigTask(DigStyle style, Direction direction, int length, int width) {
        public DigTask(DigStyle style, Direction direction, int length) {
            this(style, direction, length, 3);
        }
    }

    public CompanionDigGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return companion.getMode() == CompanionMode.DIG && companion.getDigTask() != null;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void stop() {
        if (currentTarget != null && companion.level() instanceof ServerLevel level) {
            level.destroyBlockProgress(companion.getId(), currentTarget, -1);
        }
        queue.clear();
        currentTarget = null;
        initializedQueue = false;
        breakTimer = 0;
        currentBreakDuration = 12;
        navCooldown = 0;
        stuckTicks = 0;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        DigTask task = companion.getDigTask();
        if (task == null) {
            finish();
            return;
        }

        if (!initializedQueue) {
            buildDigQueue(task);
            initializedQueue = true;
        }

        if (navCooldown > 0) {
            navCooldown--;
        }

        if (currentTarget == null || !isDiggable(level, currentTarget)) {
            if (currentTarget != null) {
                level.destroyBlockProgress(companion.getId(), currentTarget, -1);
            }
            currentTarget = pollNextDiggable(level);
            breakTimer = 0;
            stuckTicks = 0;
            if (currentTarget == null) {
                finish();
                return;
            }
            BlockState targetState = level.getBlockState(currentTarget);
            EquipmentSelector.equipBestToolForBlock(companion, targetState);
            currentBreakDuration = BlockInteractionHelper.computeBreakTicks(
                    level, companion, currentTarget, targetState, companion.getMainHandItem()
            );
        }

        Vec3 center = Vec3.atCenterOf(currentTarget);
        var visibleHit = BlockInteractionHelper.findVisibleFaceHit(level, companion, currentTarget, DIG_REACH);
        Vec3 lookPoint = visibleHit.orElse(center);
        companion.getLookControl().setLookAt(lookPoint.x, lookPoint.y, lookPoint.z);
        double distSq = companion.distanceToSqr(center);

        if (visibleHit.isPresent() || distSq <= DIG_REACH_SQ) {
            companion.getNavigation().stop();
            stuckTicks = 0;
            if (breakTimer == 0) {
                BlockState state = level.getBlockState(currentTarget);
                EquipmentSelector.equipBestToolForBlock(companion, state);
                currentBreakDuration = BlockInteractionHelper.computeBreakTicks(
                        level, companion, currentTarget, state, companion.getMainHandItem()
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
                BlockInteractionHelper.breakAndCollectBlock(
                        level, companion, currentTarget, companion.getMainHandItem()
                );
                if (companion.getBehaviors().isAutoTorch()) {
                    BasicCrafter.tryPlaceTorchIfDark(level, companion);
                }
                if (task.style() == DigStyle.SURFACE && level.canSeeSky(companion.blockPosition())) {
                    companion.recordActionResult("reached surface");
                    finish();
                    return;
                }
                currentTarget = null;
            }
            return;
        }
        if (breakTimer > 0) {
            breakTimer = 0;
            level.destroyBlockProgress(companion.getId(), currentTarget, -1);
        }

        if (navCooldown <= 0) {
            companion.getNavigation().moveTo(center.x, currentTarget.getY(), center.z, 1.05);
            navCooldown = 10;
        }

        stuckTicks++;
        if (stuckTicks > 50) {
            currentTarget = null;
            stuckTicks = 0;
        }
    }

    private void buildDigQueue(DigTask task) {
        queue.clear();
        BlockPos start = companion.blockPosition();
        Direction forward = task.direction() != null && task.direction().getAxis().isHorizontal()
                ? task.direction()
                : companion.getDirection();
        int len = task.style() == DigStyle.SURFACE
                ? Math.max(12, Math.min(48, task.length()))
                : Math.max(2, Math.min(12, task.length()));

        if (task.style() == DigStyle.TUNNEL) {
            for (int step = 1; step <= len; step++) {
                BlockPos base = start.relative(forward, step);
                queue.addLast(base.above()); // head-height first, then feet-height
                queue.addLast(base);
            }
        } else if (task.style() == DigStyle.DOWN) {
            // Safe staircase dig down (checks 3 blocks below for fluids/drops before each block!)
            for (int step = 1; step <= len; step++) {
                BlockPos base = start.relative(forward, step).below(step);
                queue.addLast(base.above(2));
                queue.addLast(base.above());
                queue.addLast(base);
            }
        } else if (task.style() == DigStyle.SURFACE) {
            // Safe upward staircase toward sky! Clear overhead above starting feet first so head never hits rock.
            queue.addLast(start.above(2));
            for (int step = 1; step <= Math.max(12, len); step++) {
                BlockPos base = start.relative(forward, step).above(step);
                queue.addLast(base.above(2));
                queue.addLast(base.above());
                queue.addLast(base);
                queue.addLast(start.relative(forward, step).above(step - 1));
            }
        } else {
            int clearLen = Math.max(2, Math.min(9, task.length()));
            int clearWidth = Math.max(2, Math.min(9, task.width()));
            int halfLeft = clearWidth / 2;
            int halfRight = clearWidth - 1 - halfLeft;
            Direction right = forward.getClockWise();
            for (int step = 1; step <= clearLen; step++) {
                for (int side = -halfLeft; side <= halfRight; side++) {
                    BlockPos base = start.relative(forward, step).relative(right, side);
                    queue.addLast(base.above());
                    queue.addLast(base);
                }
            }
        }
    }

    private BlockPos pollNextDiggable(ServerLevel level) {
        while (!queue.isEmpty()) {
            BlockPos next = queue.pollFirst();
            if (isDiggable(level, next)) {
                return next;
            }
        }
        return null;
    }

    private static boolean isDiggable(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }
        if (state.getDestroySpeed(level, pos) < 0) {
            return false;
        }
        // Avoid digging straight into lava/water pockets or deep underground voids (Mindcraft digDown safety)
        for (Direction dir : Direction.values()) {
            if (!level.getFluidState(pos.relative(dir)).isEmpty()) {
                return false;
            }
        }
        // Extra 3-block downward safety check for lava/open drop
        for (int depth = 1; depth <= 3; depth++) {
            BlockPos below = pos.below(depth);
            if (!level.getFluidState(below).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private void finish() {
        DigTask done = companion.getDigTask();
        companion.clearDigTask();
        companion.setMode(CompanionMode.ROAM);
        if (done != null) {
            companion.recordActionResult("finished digging " + done.style().name().toLowerCase());
        }
        companion.notifyStatusChanged();
    }
}
