package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.Set;

/**
 * Lightweight 0-token movement recovery helpers for CompanionEntity:
 * - Jump-and-place pillaring using cheap building blocks from backpack
 * - Breaking blocking leaves/foliage/soft blocks in front of the companion
 * - Detecting when the companion is stuck
 */
public final class MovementAssist {
    private static final Set<String> PREFERRED_PILLAR_BLOCKS = Set.of(
            "dirt", "coarse_dirt", "rooted_dirt", "cobblestone", "cobbled_deepslate",
            "netherrack", "stone", "sandstone", "oak_planks", "spruce_planks",
            "birch_planks", "jungle_planks", "acacia_planks", "dark_oak_planks",
            "mangrove_planks", "cherry_planks", "pale_oak_planks", "bamboo_planks"
    );

    private MovementAssist() {
    }

    public static boolean isStuck(Vec3 previousPos, Vec3 currentPos) {
        if (previousPos == null || currentPos == null) {
            return false;
        }
        return previousPos.distanceToSqr(currentPos) < 0.09; // moved less than 0.3 blocks
    }

    /**
     * Performs a jump-and-place pillar step: lifts the companion +1 block and places a cheap
     * solid building block from their backpack underneath their feet.
     */
    public static boolean tryPillarUp(ServerLevel level, CompanionEntity companion) {
        if (level == null || companion == null || !companion.onGround()) {
            return false;
        }
        BlockPos feet = companion.blockPosition();
        BlockPos head = feet.above();
        BlockPos headAbove = feet.above(2);
        if (!level.getBlockState(head).isAir() && !tryClearSoftObstacle(level, companion, head)) {
            return false;
        }
        if (!level.getBlockState(headAbove).isAir() && !tryClearSoftObstacle(level, companion, headAbove)) {
            return false;
        }
        if (!level.getBlockState(feet).canBeReplaced()) {
            return false;
        }

        Block blockToPlace = consumePillarBlock(companion);
        if (blockToPlace == null) {
            return false;
        }

        companion.setPos(feet.getX() + 0.5, feet.getY() + 1.05, feet.getZ() + 0.5);
        companion.setDeltaMovement(0.0, 0.25, 0.0);
        level.setBlockAndUpdate(feet, blockToPlace.defaultBlockState());
        companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        companion.playSound(SoundEvents.STONE_PLACE, 0.7F, 1.0F);
        return true;
    }

    /**
     * Breaks soft obstructing blocks (leaves, vines, tall grass, snow) blocking the companion's path.
     */
    public static boolean tryClearSoftObstacle(ServerLevel level, CompanionEntity companion, BlockPos pos) {
        if (level == null || pos == null) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return true;
        }
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().toLowerCase();
        boolean soft = path.contains("leaves")
                || path.contains("vine")
                || path.contains("grass")
                || path.contains("fern")
                || path.contains("snow")
                || path.contains("bush")
                || path.equals("dirt");
        if (!soft) {
            return false;
        }
        companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        boolean destroyed = level.destroyBlock(pos, true, companion, 512);
        if (destroyed) {
            companion.recordBrokenBlockPos(pos);
            companion.collectDropsAroundBlock(level, pos, 2.0);
        }
        return destroyed;
    }

    public static boolean isPillarCandidateId(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        String lower = itemId.trim().toLowerCase();
        return PREFERRED_PILLAR_BLOCKS.contains(lower)
                || lower.endsWith("_planks")
                || lower.endsWith("_log")
                || lower.endsWith("_stem");
    }

    private static Block consumePillarBlock(CompanionEntity companion) {
        SimpleContainer container = companion.getBackpack().getContainer();
        int fallbackIndex = -1;
        Block fallbackBlock = null;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) {
                continue;
            }
            String id = CompanionInventory.getItemId(stack).toLowerCase();
            if (isPillarCandidateId(id)) {
                container.removeItem(i, 1);
                return blockItem.getBlock();
            }
            if (fallbackIndex < 0 && isSafeFallbackBlockId(id)) {
                fallbackIndex = i;
                fallbackBlock = blockItem.getBlock();
            }
        }
        if (fallbackIndex >= 0 && fallbackBlock != null) {
            container.removeItem(fallbackIndex, 1);
            return fallbackBlock;
        }
        return null;
    }

    private static boolean isSafeFallbackBlockId(String id) {
        return !id.contains("crafting_table")
                && !id.contains("furnace")
                && !id.contains("bed")
                && !id.contains("chest")
                && !id.contains("tnt")
                && !id.contains("torch")
                && !id.contains("sapling");
    }
}
