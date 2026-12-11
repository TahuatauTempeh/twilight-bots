package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.Optional;

/**
 * Mineflayer-inspired block interaction math ported cleanly to native server-side Fabric:
 * - Visible-face line-of-sight raycast (no ghost-mining through walls!)
 * - Real vanilla break-time calculation based on block hardness, tool speed, and underwater/airborne state
 * - Shortest-angle yaw alignment check (head visibly turns before swinging)
 * - Anti-self-overlap collision check + directional block orientation for placement
 */
public final class BlockInteractionHelper {
    private BlockInteractionHelper() {
    }

    /**
     * Casts line-of-sight rays from {@code companion}'s eye position to every potentially visible face
     * of {@code targetPos} within {@code maxReach} and returns the closest unobstructed hit point.
     */
    public static Optional<Vec3> findVisibleFaceHit(
            ServerLevel level, CompanionEntity companion, BlockPos targetPos, double maxReach
    ) {
        if (level == null || companion == null || targetPos == null) {
            return Optional.empty();
        }
        Vec3 eye = companion.getEyePosition();
        Vec3 center = Vec3.atCenterOf(targetPos);
        double maxReachSq = maxReach * maxReach;
        if (eye.distanceToSqr(center) > (maxReach + 1.0) * (maxReach + 1.0)) {
            return Optional.empty();
        }

        Vec3 bestHit = null;
        double bestDistSq = Double.MAX_VALUE;

        // Check faces oriented toward the companion's eye plus block center as fallback
        for (Direction dir : Direction.values()) {
            double faceX = center.x + dir.getStepX() * 0.48;
            double faceY = center.y + dir.getStepY() * 0.48;
            double faceZ = center.z + dir.getStepZ() * 0.48;
            Vec3 facePoint = new Vec3(faceX, faceY, faceZ);
            double distSq = eye.distanceToSqr(facePoint);
            if (distSq > maxReachSq) {
                continue;
            }

            BlockHitResult hit = level.clip(new ClipContext(
                    eye, facePoint, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, companion
            ));
            if (hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(targetPos)) {
                double hitDistSq = eye.distanceToSqr(hit.getLocation());
                if (hitDistSq <= maxReachSq && hitDistSq < bestDistSq) {
                    bestDistSq = hitDistSq;
                    bestHit = hit.getLocation();
                }
            }
        }
        return Optional.ofNullable(bestHit);
    }

    /**
     * Computes realistic vanilla mining ticks for {@code state} using {@code tool}
     * (mirrors Minecraft / Mineflayer digging.js formula).
     */
    public static int computeBreakTicks(
            ServerLevel level, CompanionEntity companion, BlockPos pos, BlockState state, ItemStack tool
    ) {
        if (state == null || state.isAir()) {
            return 1;
        }
        float hardness = state.getDestroySpeed(level, pos);
        if (hardness < 0.0F) {
            return Integer.MAX_VALUE;
        }
        if (hardness == 0.0F) {
            return 2;
        }
        float speed = (tool == null || tool.isEmpty()) ? 1.0F : Math.max(1.0F, tool.getDestroySpeed(state));
        boolean correctTool = !state.requiresCorrectToolForDrops()
                || (tool != null && !tool.isEmpty() && tool.isCorrectToolForDrops(state));
        if (companion != null) {
            if (companion.isUnderWater()) {
                speed /= 3.0F;
            }
            if (!companion.onGround()) {
                speed /= 2.5F;
            }
        }
        float damagePerTick = speed / hardness / (correctTool ? 30.0F : 100.0F);
        if (damagePerTick <= 0.0F) {
            return 100;
        }
        int ticks = (int) Math.ceil(1.0F / damagePerTick);
        return Math.max(3, Math.min(120, ticks));
    }

    /**
     * Pure math helper for unit testing break-time ratios without needing a live Level.
     */
    public static int computeBreakTicksFromParams(float hardness, float toolSpeed, boolean correctTool) {
        if (hardness < 0.0F) {
            return Integer.MAX_VALUE;
        }
        if (hardness == 0.0F) {
            return 2;
        }
        float speed = Math.max(1.0F, toolSpeed);
        float damagePerTick = speed / hardness / (correctTool ? 30.0F : 100.0F);
        return Math.max(3, Math.min(120, (int) Math.ceil(1.0F / damagePerTick)));
    }

    /**
     * Checks if the companion's head yaw is roughly aligned with {@code target} (shortest-angle wraparound).
     */
    public static boolean isLookingRoughlyAt(CompanionEntity companion, Vec3 target, float maxDegrees) {
        if (companion == null || target == null) {
            return true;
        }
        double dx = target.x - companion.getX();
        double dz = target.z - companion.getZ();
        if (dx * dx + dz * dz < 0.04) {
            return true;
        }
        float desiredYaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        float delta = Math.abs(Mth.wrapDegrees(desiredYaw - companion.getYHeadRot()));
        return delta <= maxDegrees;
    }

    /**
     * Orients horizontally directional blocks (furnaces, chests, etc.) toward the companion.
     */
    public static BlockState orientBlockToward(BlockState state, Direction companionFacing) {
        if (state != null && companionFacing != null && companionFacing.getAxis().isHorizontal()
                && state.hasProperty(HorizontalDirectionalBlock.FACING)) {
            return state.setValue(HorizontalDirectionalBlock.FACING, companionFacing.getOpposite());
        }
        return state;
    }

    /**
     * Verifies no living entity (companion or player) overlaps the placement block's collision shape.
     */
    public static boolean canPlaceWithoutOverlap(
            ServerLevel level, CompanionEntity companion, BlockPos pos, BlockState state
    ) {
        if (level == null || pos == null || state == null) {
            return false;
        }
        return level.isUnobstructed(state, pos, CollisionContext.of(companion));
    }

    /**
     * Breaks {@code pos} using {@code tool} with real loot drops and immediately sweeps
     * those drops into {@code companion}'s backpack (recording {@code pos} so bounced/delayed
     * drops are also picked up cleanly instead of left behind).
     */
    public static boolean breakAndCollectBlock(
            ServerLevel level, CompanionEntity companion, BlockPos pos, ItemStack tool
    ) {
        if (level == null || companion == null || pos == null) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return false;
        }
        Block.dropResources(state, level, pos, level.getBlockEntity(pos), companion, tool);
        boolean destroyed = level.destroyBlock(pos, false, companion, 512);
        if (destroyed) {
            companion.recordBrokenBlockPos(pos);
            companion.collectDropsAroundBlock(level, pos, 2.25);
        }
        return destroyed;
    }
}
