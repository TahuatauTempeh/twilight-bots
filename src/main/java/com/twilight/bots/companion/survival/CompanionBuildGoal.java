package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 0-token Java survival builder supporting practical structures:
 * shelter huts (with doorway + torch), bridges, walls, and ascending/descending staircases.
 */
public final class CompanionBuildGoal extends Goal {
    private static final double BUILD_REACH_SQ = 20.25; // 4.5 blocks
    private static final Set<String> EXCLUDED_BLOCKS = Set.of(
            "crafting_table", "furnace", "blast_furnace", "smoker", "chest", "trapped_chest", "barrel",
            "anvil", "chipped_anvil", "damaged_anvil", "enchanting_table", "ender_chest", "shulker_box",
            "tnt", "torch", "soul_torch", "redstone_torch", "sapling", "campfire", "soul_campfire",
            "diamond_block", "emerald_block", "netherite_block", "gold_block", "iron_block",
            "ancient_debris", "diamond_ore", "deepslate_diamond_ore", "emerald_ore", "deepslate_emerald_ore"
    );

    public enum BuildBlueprint {
        SHELTER,
        BRIDGE,
        STAIRCASE_DOWN,
        STAIRCASE_UP,
        WALL,
        NBT_STRUCTURE
    }

    public record BuildTask(
            BuildBlueprint blueprint,
            BlockPos origin,
            Direction facing,
            int length,
            String preferredBlock,
            NbtBlueprint nbtBlueprint
    ) {
        public BuildTask(BuildBlueprint blueprint, BlockPos origin, Direction facing, int length) {
            this(blueprint, origin, facing, length, "", null);
        }

        public BuildTask(BuildBlueprint blueprint, BlockPos origin, Direction facing, int length, String preferredBlock) {
            this(blueprint, origin, facing, length, preferredBlock, null);
        }

        public BuildTask(NbtBlueprint nbtBlueprint, BlockPos origin, Direction facing) {
            this(BuildBlueprint.NBT_STRUCTURE, origin, facing, 1, "", nbtBlueprint);
        }
    }

    private record BuildStep(
            BlockPos pos,
            boolean clearFirst,
            String nbtBlockId,
            Map<String, String> nbtProperties
    ) {
        private BuildStep(BlockPos pos, boolean clearFirst) {
            this(pos, clearFirst, "", Map.of());
        }
    }

    private final CompanionEntity companion;
    private List<BuildStep> steps = List.of();
    private int stepIndex = 0;
    private int navCooldown = 0;
    private int timeoutTicks = 0;
    private int placeCount = 0;

    public CompanionBuildGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return companion.getMode() == CompanionMode.BUILD && companion.getBuildTask() != null;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        BuildTask task = companion.getBuildTask();
        if (task != null) {
            steps = buildSteps(task);
        } else {
            steps = List.of();
        }
        stepIndex = 0;
        navCooldown = 0;
        timeoutTicks = 0;
        placeCount = 0;
    }

    @Override
    public void stop() {
        steps = List.of();
        stepIndex = 0;
        navCooldown = 0;
        timeoutTicks = 0;
        placeCount = 0;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        BuildTask task = companion.getBuildTask();
        if (task == null || steps.isEmpty()) {
            finish(false, "no build plan.");
            return;
        }
        if (stepIndex >= steps.size()) {
            finishShelterLighting(level, task);
            String label = task.blueprint() == BuildBlueprint.NBT_STRUCTURE && task.nbtBlueprint() != null
                    ? task.nbtBlueprint().displayName()
                    : task.blueprint().name().toLowerCase(Locale.ROOT).replace('_', ' ');
            companion.recordActionResult("built " + label + " (" + placeCount + " blocks)");
            finish(true, placeCount > 0 ? "finished building " + label + "." : "structure already built.");
            return;
        }

        if (navCooldown > 0) {
            navCooldown--;
        }
        timeoutTicks++;
        int maxTicks = task.blueprint() == BuildBlueprint.NBT_STRUCTURE ? 6000 : 1800;
        if (timeoutTicks > maxTicks) {
            finish(false, "paused building (took too long).");
            return;
        }

        BuildStep step = steps.get(stepIndex);
        BlockPos pos = step.pos();
        BlockState existing = level.getBlockState(pos);

        if (step.clearFirst()) {
            if (existing.isAir() || existing.getDestroySpeed(level, pos) < 0.0F) {
                stepIndex++;
                return;
            }
            if (!moveWithinReach(pos)) {
                return;
            }
            EquipmentSelector.equipBestToolForBlock(companion, existing);
            BlockInteractionHelper.breakAndCollectBlock(level, companion, pos, companion.getMainHandItem());
            companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            stepIndex++;
            return;
        }

        if (task.blueprint() == BuildBlueprint.NBT_STRUCTURE) {
            tickNbtPlacement(level, task, step, existing);
            return;
        }

        if (!existing.canBeReplaced()) {
            stepIndex++;
            return;
        }
        if (!hasAnyBuildingBlock(task.preferredBlock())) {
            finish(false, "out of building blocks (" + placeCount + " placed).");
            return;
        }
        if (!moveWithinReach(pos)) {
            return;
        }

        Block block = consumeBuildingBlock(task.preferredBlock());
        if (block == null) {
            finish(false, "out of building blocks.");
            return;
        }
        BlockState toPlace = block.defaultBlockState();
        if (!BlockInteractionHelper.canPlaceWithoutOverlap(level, companion, pos, toPlace)) {
            BlockPos stepAside = pos.relative(task.facing().getClockWise());
            companion.getBackpack().addItem(new ItemStack(block.asItem(), 1));
            companion.getNavigation().moveTo(stepAside.getX() + 0.5, stepAside.getY(), stepAside.getZ() + 0.5, 1.1);
            if (timeoutTicks % 30 == 0) {
                stepIndex++; // skip block overlapped by player/companion so build never deadlocks
            }
            return;
        }

        Vec3 center = Vec3.atCenterOf(pos);
        companion.getLookControl().setLookAt(center.x, center.y, center.z);
        level.setBlockAndUpdate(pos, toPlace);
        companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        companion.playSound(toPlace.getSoundType().getPlaceSound(), 0.75F, 1.0F);
        placeCount++;
        stepIndex++;
    }

    private void tickNbtPlacement(ServerLevel level, BuildTask task, BuildStep step, BlockState existing) {
        BlockPos pos = step.pos();
        String targetBlockId = step.nbtBlockId();
        Map<String, String> props = step.nbtProperties();

        // Multi-part blocks: doors place both halves on LOWER; bed heads are already handled by bed placement
        if ("upper".equalsIgnoreCase(props.getOrDefault("half", ""))) {
            stepIndex++;
            return;
        }
        if (targetBlockId.endsWith("_bed") && "head".equalsIgnoreCase(props.getOrDefault("part", ""))) {
            stepIndex++;
            return;
        }

        if (!existing.canBeReplaced()) {
            String existingId = CompanionInventory.getItemId(new ItemStack(existing.getBlock().asItem()));
            if (existingId.equalsIgnoreCase(NbtBlueprint.toSurvivalItemId(targetBlockId))) {
                stepIndex++;
                return;
            }
            // Clear soft natural terrain (grass, dirt, leaves, snow) obstructing the house footprint
            if (isSoftClearingTerrain(existing)) {
                if (!moveWithinReach(pos)) return;
                EquipmentSelector.equipBestToolForBlock(companion, existing);
                BlockInteractionHelper.breakAndCollectBlock(level, companion, pos, companion.getMainHandItem());
            } else {
                stepIndex++;
                return;
            }
        }

        Optional<Block> blockOpt = BuiltInRegistries.BLOCK.getOptional(Identifier.parse("minecraft:" + targetBlockId));
        if (blockOpt.isEmpty()) {
            stepIndex++;
            return;
        }

        if (!moveWithinReach(pos)) {
            return;
        }

        String neededItemId = NbtBlueprint.toSurvivalItemId(targetBlockId);
        ItemStack consumed = consumeItemMatchingOrFallback(neededItemId);
        if (consumed.isEmpty()) {
            stepIndex++; // skip decorative missing item gracefully or finish remaining blocks
            return;
        }

        Block blockToPlace = blockOpt.get();
        BlockState placedState = applyProperties(blockToPlace.defaultBlockState(), blockToPlace, props);
        if (!BlockInteractionHelper.canPlaceWithoutOverlap(level, companion, pos, placedState)) {
            BlockPos stepAside = pos.relative(task.facing().getClockWise());
            companion.getBackpack().addItem(consumed);
            companion.getNavigation().moveTo(stepAside.getX() + 0.5, stepAside.getY(), stepAside.getZ() + 0.5, 1.1);
            if (timeoutTicks % 30 == 0) {
                stepIndex++;
            }
            return;
        }

        Vec3 center = Vec3.atCenterOf(pos);
        companion.getLookControl().setLookAt(center.x, center.y, center.z);
        if (blockToPlace instanceof DoorBlock && placedState.hasProperty(DoorBlock.HALF)) {
            BlockState lower = placedState.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
            BlockState upper = placedState.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
            level.setBlockAndUpdate(pos, lower);
            if (level.getBlockState(pos.above()).canBeReplaced()) {
                level.setBlockAndUpdate(pos.above(), upper);
            }
        } else if (blockToPlace instanceof BedBlock) {
            level.setBlockAndUpdate(pos, placedState);
        } else {
            level.setBlockAndUpdate(pos, placedState);
        }

        companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        companion.playSound(placedState.getSoundType().getPlaceSound(), 0.75F, 1.0F);
        companion.syncClientInventorySummary();
        placeCount++;
        stepIndex++;
    }

    private ItemStack consumeItemMatchingOrFallback(String itemId) {
        SimpleContainer bag = companion.getBackpack().getContainer();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && CompanionInventory.getItemId(s).equalsIgnoreCase(itemId)) {
                return bag.removeItem(i, 1);
            }
        }
        // Loose match (e.g. planks/logs) if exact variant isn't present
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && CompanionInventory.matchesItemId(CompanionInventory.getItemId(s), "", itemId)) {
                return bag.removeItem(i, 1);
            }
        }
        // Safe fallback block for walls/roofs if user confirmed even without a minor block variant
        if (isSafeBuildingBlockId(itemId)) {
            Block fallback = consumeBuildingBlock("");
            if (fallback != null) {
                return new ItemStack(fallback.asItem(), 1);
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean isSoftClearingTerrain(BlockState state) {
        return state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.SNOW)
                || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
                || CompanionInventory.getItemId(new ItemStack(state.getBlock().asItem())).endsWith("_leaves");
    }

    private static BlockState applyProperties(BlockState state, Block block, Map<String, String> properties) {
        if (properties == null || properties.isEmpty()) {
            return state;
        }
        BlockState updated = state;
        var def = block.getStateDefinition();
        for (Map.Entry<String, String> e : properties.entrySet()) {
            Property<?> prop = def.getProperty(e.getKey());
            if (prop != null) {
                updated = applySingleProperty(updated, prop, e.getValue());
            }
        }
        return updated;
    }

    private static <T extends Comparable<T>> BlockState applySingleProperty(
            BlockState state, Property<T> prop, String rawVal
    ) {
        Optional<T> parsed = prop.getValue(rawVal);
        return parsed.map(val -> state.setValue(prop, val)).orElse(state);
    }

    private boolean moveWithinReach(BlockPos pos) {
        Vec3 center = Vec3.atCenterOf(pos);
        companion.getLookControl().setLookAt(center.x, center.y, center.z);
        if (companion.distanceToSqr(center) <= BUILD_REACH_SQ) {
            companion.getNavigation().stop();
            return true;
        }
        if (navCooldown <= 0) {
            companion.getNavigation().moveTo(center.x, center.y, center.z, 1.15);
            navCooldown = 10;
        }
        return false;
    }

    private void finishShelterLighting(ServerLevel level, BuildTask task) {
        if (task.blueprint() != BuildBlueprint.SHELTER) {
            return;
        }
        BlockPos torchSpot = task.origin();
        if (!level.getBlockState(torchSpot).canBeReplaced()
                || level.getBlockState(torchSpot.below()).getCollisionShape(level, torchSpot.below()).isEmpty()) {
            return;
        }
        SimpleContainer bag = companion.getBackpack().getContainer();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && s.is(Items.TORCH)) {
                bag.removeItem(i, 1);
                level.setBlockAndUpdate(torchSpot, Blocks.TORCH.defaultBlockState());
                return;
            }
        }
    }

    private void finish(boolean ok, String chatNote) {
        if (!ok && chatNote != null && !chatNote.isBlank()) {
            companion.sayInChat(chatNote);
        } else if (ok && chatNote != null && !chatNote.isBlank()) {
            companion.sayInChat(chatNote);
        }
        companion.clearBuildTask();
        companion.setMode(companion.isAutoProgress() ? CompanionMode.ROAM : CompanionMode.STAY);
        companion.notifyStatusChanged();
    }

    private boolean hasAnyBuildingBlock(String preferredBlock) {
        SimpleContainer bag = companion.getBackpack().getContainer();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            if (isMatchingBuildingStack(bag.getItem(i), preferredBlock)) {
                return true;
            }
        }
        if (preferredBlock != null && !preferredBlock.isBlank()) {
            return hasAnyBuildingBlock("");
        }
        return false;
    }

    private Block consumeBuildingBlock(String preferredBlock) {
        SimpleContainer bag = companion.getBackpack().getContainer();
        if (preferredBlock != null && !preferredBlock.isBlank()) {
            Block match = consumeMatching(bag, preferredBlock);
            if (match != null) {
                return match;
            }
        }
        return consumeMatching(bag, "");
    }

    private static Block consumeMatching(SimpleContainer bag, String preferredBlock) {
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack stack = bag.getItem(i);
            if (isMatchingBuildingStack(stack, preferredBlock) && stack.getItem() instanceof BlockItem blockItem) {
                bag.removeItem(i, 1);
                return blockItem.getBlock();
            }
        }
        return null;
    }

    private static boolean isMatchingBuildingStack(ItemStack stack, String preferredBlock) {
        if (stack == null || stack.isEmpty()) return false;
        Item item = stack.getItem();
        if (!(item instanceof BlockItem)) return false;
        String id = CompanionInventory.getItemId(stack);
        if (!isSafeBuildingBlockId(id)) return false;
        if (preferredBlock == null || preferredBlock.isBlank()) {
            return true;
        }
        return CompanionInventory.matchesItemId(id, "", preferredBlock);
    }

    public static boolean isSafeBuildingBlockId(String rawId) {
        if (rawId == null || rawId.isBlank()) return false;
        String id = rawId.trim().toLowerCase(Locale.ROOT);
        if (EXCLUDED_BLOCKS.contains(id) || id.contains("bed") || id.contains("door")
                || id.contains("ore") || id.contains("sapling") || id.contains("banner")) {
            return false;
        }
        return id.endsWith("_planks") || id.endsWith("_log") || id.endsWith("_wood")
                || id.endsWith("cobblestone") || id.equals("cobbled_deepslate")
                || id.equals("stone") || id.equals("stone_bricks") || id.equals("deepslate_bricks")
                || id.equals("dirt") || id.equals("sandstone") || id.equals("bricks")
                || id.endsWith("terracotta") || id.equals("andesite") || id.equals("diorite")
                || id.equals("granite") || id.equals("tuff") || id.equals("basalt") || id.equals("blackstone");
    }

    /**
     * Generates the exact ordered block positions for unit tests and execution.
     */
    public static List<BlockPos> generatePlan(
            BuildBlueprint blueprint, BlockPos origin, Direction facing, int length
    ) {
        List<BlockPos> out = new ArrayList<>();
        for (BuildStep step : buildSteps(new BuildTask(
                blueprint,
                origin != null ? origin : BlockPos.ZERO,
                facing != null && facing.getAxis().isHorizontal() ? facing : Direction.NORTH,
                length,
                ""
        ))) {
            if (!step.clearFirst()) {
                out.add(step.pos());
            }
        }
        return out;
    }

    private static List<BuildStep> buildSteps(BuildTask task) {
        List<BuildStep> result = new ArrayList<>();
        BlockPos origin = task.origin();
        Direction facing = (task.facing() != null && task.facing().getAxis().isHorizontal())
                ? task.facing()
                : Direction.NORTH;
        Direction doorSide = facing.getOpposite();
        int len = Math.max(3, Math.min(20, task.length() <= 0 ? 8 : task.length()));

        switch (task.blueprint()) {
            case SHELTER -> {
                // Walls around 5x5 footprint with 1x2 doorway on doorSide
                for (int y = 0; y <= 2; y++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        for (int dz = -2; dz <= 2; dz++) {
                            if (Math.abs(dx) != 2 && Math.abs(dz) != 2) continue;
                            boolean isDoorOpening = (y <= 1)
                                    && ((doorSide == Direction.NORTH && dz == -2 && dx == 0)
                                    || (doorSide == Direction.SOUTH && dz == 2 && dx == 0)
                                    || (doorSide == Direction.WEST && dx == -2 && dz == 0)
                                    || (doorSide == Direction.EAST && dx == 2 && dz == 0));
                            if (!isDoorOpening) {
                                result.add(new BuildStep(origin.offset(dx, y, dz), false));
                            }
                        }
                    }
                }
                // Roof layer at y = 3
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        result.add(new BuildStep(origin.offset(dx, 3, dz), false));
                    }
                }
            }
            case BRIDGE -> {
                for (int i = 1; i <= len; i++) {
                    result.add(new BuildStep(origin.relative(facing, i).below(), false));
                }
            }
            case WALL -> {
                Direction side = facing.getClockWise();
                for (int y = 0; y <= 2; y++) {
                    for (int s = -2; s <= 2; s++) {
                        result.add(new BuildStep(origin.relative(facing, 2).relative(side, s).above(y), false));
                    }
                }
            }
            case STAIRCASE_DOWN -> {
                for (int i = 1; i <= len; i++) {
                    BlockPos stepFloor = origin.relative(facing, i).below(i);
                    for (int h = 1; h <= 3; h++) {
                        result.add(new BuildStep(stepFloor.above(h), true));
                    }
                    result.add(new BuildStep(stepFloor, false));
                }
            }
            case STAIRCASE_UP -> {
                for (int i = 1; i <= len; i++) {
                    BlockPos stepBlock = origin.relative(facing, i).above(i - 1);
                    for (int h = 1; h <= 3; h++) {
                        result.add(new BuildStep(stepBlock.above(h), true));
                    }
                    result.add(new BuildStep(stepBlock, false));
                }
            }
            case NBT_STRUCTURE -> {
                NbtBlueprint nbt = task.nbtBlueprint();
                if (nbt != null) {
                    for (NbtBlueprint.BlockPlacement p : nbt.blocks()) {
                        BlockPos rotated = origin.offset(NbtBlueprint.rotateRelative(p.relativePos(), facing));
                        result.add(new BuildStep(rotated, false, p.blockId(), p.properties()));
                    }
                }
            }
        }
        return result;
    }
}
