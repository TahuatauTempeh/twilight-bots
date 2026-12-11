package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Allows companions to break safe terrain/foliage/natural blocks that are physically in the way
 * of reaching a destination block (ores inside cave walls, waypoints, chests, furnaces, crops, etc.),
 * using real tool selection, crack progress, vanilla break speed, and resource drops while protecting
 * player containers, functional blocks, structural house materials, and fluid pockets.
 */
public final class PathObstacleBreaker {
    private static final double OBSTACLE_REACH = 4.6;
    private static final double OBSTACLE_REACH_SQ = OBSTACLE_REACH * OBSTACLE_REACH;
    private static final int MAX_OBSTACLES_PER_SEGMENT = 14;

    private static final Set<String> SAFE_TERRAIN_PATHS = Set.of(
            "stone", "deepslate", "cobblestone", "cobbled_deepslate",
            "dirt", "grass_block", "coarse_dirt", "rooted_dirt", "podzol", "mycelium", "mud", "packed_mud",
            "gravel", "sand", "red_sand", "sandstone", "red_sandstone", "smooth_sandstone",
            "andesite", "diorite", "granite", "tuff", "calcite", "clay", "terracotta",
            "netherrack", "soul_sand", "soul_soil", "basalt", "smooth_basalt", "blackstone",
            "dripstone_block", "pointed_dripstone", "moss_block", "moss_carpet",
            "snow", "snow_block", "ice", "packed_ice", "blue_ice",
            "vine", "cave_vines", "cave_vines_plant", "weeping_vines", "twisting_vines",
            "short_grass", "tall_grass", "fern", "large_fern", "bush", "dead_bush",
            "sugar_cane", "bamboo", "cactus", "sweet_berry_bush", "kelp", "seagrass"
    );

    private static final Set<String> PROTECTED_KEYWORDS = Set.of(
            "chest", "barrel", "furnace", "smoker", "blast_furnace", "shulker", "hopper",
            "dispenser", "dropper", "crafter", "anvil", "enchant", "grindstone", "smithing",
            "loom", "stonecutter", "cartography", "lectern", "brewing", "beacon", "spawner",
            "obsidian", "crying_obsidian", "portal", "bedrock", "barrier",
            "glass", "pane", "brick", "rail", "torch", "lantern", "campfire",
            "bed", "door", "gate", "trapdoor", "sign", "ladder", "scaffolding",
            "farmland", "planks", "fence", "wall", "stairs", "slab", "concrete"
    );

    private BlockPos activeObstacle;
    private int breakTimer = 0;
    private int breakDuration = 12;
    private int obstaclesClearedInRow = 0;
    private int approachStuckTicks = 0;
    private Vec3 lastApproachPos;

    public boolean isBreaking() {
        return activeObstacle != null;
    }

    public int getObstaclesClearedInRow() {
        return obstaclesClearedInRow;
    }

    public void resetProgressCounter() {
        this.obstaclesClearedInRow = 0;
    }

    public void reset(ServerLevel level, CompanionEntity companion) {
        if (activeObstacle != null && level != null && companion != null) {
            level.destroyBlockProgress(companion.getId(), activeObstacle, -1);
        }
        activeObstacle = null;
        breakTimer = 0;
        breakDuration = 12;
        obstaclesClearedInRow = 0;
        approachStuckTicks = 0;
        lastApproachPos = null;
    }

    /**
     * Tracks movement progress toward {@code destination} and automatically clears blocking
     * safe terrain/foliage blocks if the companion stops making progress or hits a dead-end path.
     *
     * @return {@code true} if an obstacle block is actively being broken right now.
     */
    public boolean tickApproachRecovery(ServerLevel level, CompanionEntity companion, BlockPos destination) {
        if (level == null || companion == null || destination == null) {
            return false;
        }
        if (isBreaking()) {
            if (tickBreakIfBlocked(level, companion, destination)) {
                approachStuckTicks = 0;
                lastApproachPos = companion.position();
                return true;
            }
        }
        approachStuckTicks += companion.getNavigation().isDone() ? 2 : 1;
        if (approachStuckTicks < 18) {
            return false;
        }
        approachStuckTicks = 0;
        Vec3 nowPos = companion.position();
        if (MovementAssist.isStuck(lastApproachPos, nowPos) || companion.getNavigation().isDone()) {
            if (tickBreakIfBlocked(level, companion, destination)) {
                lastApproachPos = nowPos;
                return true;
            }
        } else {
            resetProgressCounter();
        }
        lastApproachPos = nowPos;
        return false;
    }

    /**
     * Checks whether a block is physically obstructing the companion from reaching {@code destination}
     * and progresses breaking one safe obstacle block with real crack timing and drops.
     *
     * @return {@code true} if an obstacle block is currently being mined (or just broke this tick).
     */
    public boolean tickBreakIfBlocked(ServerLevel level, CompanionEntity companion, BlockPos destination) {
        if (level == null || companion == null || destination == null) {
            return false;
        }
        if (obstaclesClearedInRow >= MAX_OBSTACLES_PER_SEGMENT) {
            return false;
        }

        if (activeObstacle != null) {
            boolean stillValid = activeObstacle.distSqr(companion.blockPosition()) <= OBSTACLE_REACH_SQ + 2.0
                    && isSafeObstacleToBreak(level, companion, activeObstacle, destination);
            if (!stillValid) {
                level.destroyBlockProgress(companion.getId(), activeObstacle, -1);
                activeObstacle = null;
                breakTimer = 0;
            }
        }

        if (activeObstacle == null) {
            Optional<BlockPos> candidate = findBlockingBlock(level, companion, destination);
            if (candidate.isEmpty()) {
                return false;
            }
            activeObstacle = candidate.get().immutable();
            breakTimer = 0;
        }

        companion.getNavigation().stop();
        companion.setSprinting(false);
        Vec3 obstacleCenter = Vec3.atCenterOf(activeObstacle);
        companion.getLookControl().setLookAt(obstacleCenter.x, obstacleCenter.y, obstacleCenter.z);

        BlockState state = level.getBlockState(activeObstacle);
        if (breakTimer == 0) {
            EquipmentSelector.equipBestToolForBlock(companion, state);
            breakDuration = BlockInteractionHelper.computeBreakTicks(
                    level, companion, activeObstacle, state, companion.getMainHandItem()
            );
        }

        breakTimer++;
        int crackStage = Math.min(9, (breakTimer * 10) / Math.max(1, breakDuration));
        level.destroyBlockProgress(companion.getId(), activeObstacle, crackStage);
        if (breakTimer == 1 || breakTimer % 6 == 0) {
            companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        }

        if (breakTimer >= breakDuration) {
            level.destroyBlockProgress(companion.getId(), activeObstacle, -1);
            BlockPos finishedPos = activeObstacle;
            activeObstacle = null;
            breakTimer = 0;

            if (isSafeObstacleToBreak(level, companion, finishedPos, destination)) {
                if (BlockInteractionHelper.breakAndCollectBlock(
                        level, companion, finishedPos, companion.getMainHandItem()
                )) {
                    obstaclesClearedInRow++;
                }
            }
        }
        return true;
    }

    /**
     * Finds the highest-priority safe obstacle block in the way between {@code companion} and {@code destination}:
     * 1) Direct line-of-sight block hit between eye position and destination center
     * 2) Corridor blocks along the horizontal/vertical step vector toward destination
     */
    public static Optional<BlockPos> findBlockingBlock(
            ServerLevel level, CompanionEntity companion, BlockPos destination
    ) {
        if (level == null || companion == null || destination == null) {
            return Optional.empty();
        }
        Vec3 eye = companion.getEyePosition();
        Vec3 destCenter = Vec3.atCenterOf(destination);

        // 1. Direct line-of-sight block hit toward the destination
        Vec3 rayEnd = eye.distanceToSqr(destCenter) <= OBSTACLE_REACH_SQ
                ? destCenter
                : eye.add(destCenter.subtract(eye).normalize().scale(OBSTACLE_REACH));
        BlockHitResult hit = level.clip(new ClipContext(
                eye, rayEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, companion
        ));
        if (hit.getType() == HitResult.Type.BLOCK) {
            BlockPos hitPos = hit.getBlockPos();
            if (!hitPos.equals(destination)
                    && companion.distanceToSqr(Vec3.atCenterOf(hitPos)) <= OBSTACLE_REACH_SQ
                    && isSafeObstacleToBreak(level, companion, hitPos, destination)) {
                return Optional.of(hitPos.immutable());
            }
        }

        // 2. Corridor blocks directly in front of the companion along the path toward destination
        BlockPos feet = companion.blockPosition();
        for (BlockPos candidate : computeCandidateCorridorBlocks(feet, destination)) {
            if (companion.distanceToSqr(Vec3.atCenterOf(candidate)) <= OBSTACLE_REACH_SQ
                    && isSafeObstacleToBreak(level, companion, candidate, destination)) {
                return Optional.of(candidate.immutable());
            }
        }
        return Optional.empty();
    }

    /**
     * Pure deterministic candidate ordering for clearing a 1x2 walkable corridor toward {@code destination}.
     */
    public static List<BlockPos> computeCandidateCorridorBlocks(BlockPos feet, BlockPos destination) {
        Set<BlockPos> ordered = new LinkedHashSet<>();
        if (feet == null || destination == null) {
            return List.of();
        }
        int dx = destination.getX() - feet.getX();
        int dy = destination.getY() - feet.getY();
        int dz = destination.getZ() - feet.getZ();

        int sx = Integer.compare(dx, 0);
        int sz = Integer.compare(dz, 0);

        // Dominant cardinal axis first, then diagonal corner if moving diagonally
        int primX = Math.abs(dx) >= Math.abs(dz) ? sx : 0;
        int primZ = Math.abs(dx) >= Math.abs(dz) ? 0 : sz;
        int secX = Math.abs(dx) >= Math.abs(dz) ? 0 : sx;
        int secZ = Math.abs(dx) >= Math.abs(dz) ? sz : 0;

        if (dy > 0) {
            ordered.add(feet.above(2));
            if (primX != 0 || primZ != 0) {
                ordered.add(feet.offset(primX, 2, primZ));
                ordered.add(feet.offset(primX, 1, primZ));
            }
            if (sx != 0 || sz != 0) {
                ordered.add(feet.offset(sx, 2, sz));
                ordered.add(feet.offset(sx, 1, sz));
            }
        } else {
            if (primX != 0 || primZ != 0) {
                ordered.add(feet.offset(primX, 1, primZ));
                ordered.add(feet.offset(primX, 0, primZ));
            }
            if (sx != 0 || sz != 0) {
                ordered.add(feet.offset(sx, 1, sz));
                ordered.add(feet.offset(sx, 0, sz));
            }
            if (secX != 0 || secZ != 0) {
                ordered.add(feet.offset(secX, 1, secZ));
                ordered.add(feet.offset(secX, 0, secZ));
            }
            if (dy < 0) {
                if (primX != 0 || primZ != 0) {
                    ordered.add(feet.offset(primX, -1, primZ));
                }
                if (Math.abs(dx) <= 1 && Math.abs(dz) <= 1) {
                    ordered.add(feet.below());
                }
            }
        }
        return new ArrayList<>(ordered);
    }

    public static boolean isSafeObstacleToBreak(
            ServerLevel level, CompanionEntity companion, BlockPos pos, BlockPos destination
    ) {
        if (level == null || pos == null || pos.equals(destination)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.canBeReplaced() || !state.getFluidState().isEmpty()) {
            return false;
        }
        if (state.getDestroySpeed(level, pos) < 0.0F) {
            return false;
        }
        if (level.getBlockEntity(pos) != null) {
            return false;
        }

        Block block = state.getBlock();
        if (block instanceof BaseEntityBlock
                || block instanceof DoorBlock
                || block instanceof FenceGateBlock
                || block instanceof TrapDoorBlock
                || block instanceof FenceBlock
                || block instanceof WallBlock
                || block instanceof StairBlock
                || block instanceof SlabBlock
                || block instanceof BedBlock
                || block instanceof CraftingTableBlock
                || block instanceof CropBlock
                || state.is(Blocks.FARMLAND)
                || block instanceof LadderBlock) {
            return false;
        }

        String path = BuiltInRegistries.BLOCK.getKey(block).getPath().toLowerCase(Locale.ROOT);
        if (!isBreakableObstaclePath(path)) {
            return false;
        }

        // Do not flood or ignite the companion by punching into water or lava pockets
        for (Direction dir : new Direction[]{Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP}) {
            if (!level.getFluidState(pos.relative(dir)).isEmpty()) {
                return false;
            }
        }

        // If breaking beneath foot level to descend toward a lower destination, verify safe solid footing below
        if (companion != null && pos.getY() < companion.blockPosition().getY()) {
            boolean hasFloor = false;
            for (int depth = 1; depth <= 3; depth++) {
                BlockPos below = pos.below(depth);
                if (!level.getFluidState(below).isEmpty()) {
                    return false;
                }
                BlockState belowState = level.getBlockState(below);
                if (!belowState.isAir() && !belowState.canBeReplaced()) {
                    hasFloor = true;
                    break;
                }
            }
            if (!hasFloor) {
                return false;
            }
        }
        return true;
    }

    /**
     * Pure block-ID safety filter: allows breaking natural terrain, cave stone, ores-in-the-way, logs, and foliage,
     * while protecting functional stations, containers, rails, glass, bricks, doors, fences, and portals.
     */
    public static boolean isBreakableObstaclePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return false;
        }
        String path = rawPath.trim().toLowerCase(Locale.ROOT);
        for (String keyword : PROTECTED_KEYWORDS) {
            if (path.contains(keyword)) {
                return false;
            }
        }
        return SAFE_TERRAIN_PATHS.contains(path)
                || path.endsWith("_leaves")
                || path.endsWith("_log")
                || path.endsWith("_stem")
                || path.endsWith("_terracotta")
                || path.endsWith("_ore");
    }
}
