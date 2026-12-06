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
    private static final double DIG_REACH_SQ = 22.0;
    private static final int BREAK_DELAY_TICKS = 12;

    private final CompanionEntity companion;
    private final Deque<BlockPos> queue = new ArrayDeque<>();
    private BlockPos currentTarget;
    private boolean initializedQueue = false;
    private int breakTimer = 0;
    private int navCooldown = 0;
    private int stuckTicks = 0;

    public enum DigStyle {
        TUNNEL,
        CLEAR
    }

    public record DigTask(DigStyle style, Direction direction, int length) {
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
        queue.clear();
        currentTarget = null;
        initializedQueue = false;
        breakTimer = 0;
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
            currentTarget = pollNextDiggable(level);
            breakTimer = 0;
            stuckTicks = 0;
            if (currentTarget == null) {
                finish();
                return;
            }
        }

        Vec3 center = Vec3.atCenterOf(currentTarget);
        companion.getLookControl().setLookAt(center.x, center.y, center.z);
        double distSq = companion.distanceToSqr(center);

        if (distSq <= DIG_REACH_SQ) {
            companion.getNavigation().stop();
            stuckTicks = 0;
            breakTimer++;
            if (breakTimer % 5 == 0) {
                companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            }
            if (breakTimer >= BREAK_DELAY_TICKS) {
                breakTimer = 0;
                BlockState state = level.getBlockState(currentTarget);
                String blockPath = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().toLowerCase();
                EquipmentSelector.equipBestToolForBlock(companion, blockPath);
                Block.dropResources(
                        state, level, currentTarget,
                        level.getBlockEntity(currentTarget), companion, companion.getMainHandItem()
                );
                level.destroyBlock(currentTarget, false, companion, 512);
                BasicCrafter.tryPlaceTorchIfDark(level, companion);
                currentTarget = null;
            }
            return;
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
        int len = Math.max(2, Math.min(12, task.length()));

        if (task.style() == DigStyle.TUNNEL) {
            for (int step = 1; step <= len; step++) {
                BlockPos base = start.relative(forward, step);
                queue.addLast(base.above()); // head-height first, then feet-height
                queue.addLast(base);
            }
        } else {
            Direction right = forward.getClockWise();
            for (int step = 1; step <= 3; step++) {
                for (int side = -1; side <= 1; side++) {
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
        // Avoid digging straight into lava/water pockets
        for (Direction dir : Direction.values()) {
            if (!level.getFluidState(pos.relative(dir)).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private void finish() {
        companion.clearDigTask();
        companion.setMode(CompanionMode.ROAM);
        companion.notifyStatusChanged();
    }
}
