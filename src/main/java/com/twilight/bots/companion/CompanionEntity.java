package com.twilight.bots.companion;

import com.twilight.bots.companion.survival.AutonomousRoutineGoal;
import com.twilight.bots.companion.survival.CompanionChestGoal;
import com.twilight.bots.companion.survival.CompanionCraftGoal;
import com.twilight.bots.companion.survival.CompanionDigGoal;
import com.twilight.bots.companion.survival.CompanionFarmGoal;
import com.twilight.bots.companion.survival.CompanionGatherGoal;
import com.twilight.bots.companion.survival.CompanionSmeltGoal;
import com.twilight.bots.companion.survival.CompanionSurvivalGoal;
import com.twilight.bots.companion.survival.EquipmentSelector;
import com.twilight.bots.companion.survival.GatherHint;
import com.twilight.bots.companion.survival.SurvivalReflexController;
import com.twilight.bots.companion.survival.WorldScanner;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.OpenDoorGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * In-world humanoid AI companion entity for Twilight Bots (Tahucchi, Waguri, Madoka, etc.).
 * Runs native Minecraft pathfinding, item pickup, held equipment, custom skins,
 * and 0-token Java survival instincts cleanly across Singleplayer, LAN, and Dedicated Servers.
 */
public class CompanionEntity extends PathfinderMob {
    public static final int MAX_HUNGER = 20;

    private static final EntityDataAccessor<String> DATA_BOT_ID =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Boolean> DATA_SITTING =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<String> DATA_MODE =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);

    public record QueuedStep(String action, String arg) {
    }

    private static final int MAX_SAVED_PLACES = 16;
    private static final int MAX_RECENT_REFLEXES = 3;
    private static final int MAX_QUEUED_STEPS = 5;

    private final CompanionInventory backpack = new CompanionInventory();
    private final CompanionBehaviorConfig behaviors = new CompanionBehaviorConfig();
    private final SurvivalReflexController survivalReflexes = new SurvivalReflexController(this);
    private final Map<String, BlockPos> savedPlaces = new LinkedHashMap<>();
    private final Deque<String> recentReflexes = new ArrayDeque<>();
    private final Deque<QueuedStep> stepQueue = new ArrayDeque<>();

    private String ownerName = "";
    private String targetPlayerName = "";
    private String lookTargetName = "";
    private String attackTargetFilter = "";
    private String lastGatheredQuery = "";
    private String lastActionResult = "";
    private BlockPos gotoPos;
    private String gotoLabel = "";
    private CompanionGatherGoal.GatherTask gatherTask;
    private CompanionCraftGoal.CraftTask craftTask;
    private CompanionChestGoal.ChestTask chestTask;
    private CompanionSmeltGoal.SmeltTask smeltTask;
    private CompanionDigGoal.DigTask digTask;
    private CompanionFarmGoal.FarmTask farmTask;
    private CompanionGatherGoal.GatherTask pendingFollowUpGather;
    private CompanionCraftGoal.CraftTask pendingFollowUpCraft;
    private BlockPos homePos;
    private BlockPos lastDeathPos;
    private int hunger = MAX_HUNGER;
    private int pickupCooldownTicks = 0;
    private int gateCheckTicks = 0;
    private long lastChatFeedbackMs = 0L;
    private boolean handlingBackpackChange = false;

    private Consumer<CompanionEntity> lowHealthListener;
    private BiConsumer<CompanionEntity, BlockPos> deathListener;
    private Consumer<CompanionEntity> statusChangeListener;
    private long lastStatusSyncMs = 0L;

    public CompanionEntity(EntityType<? extends PathfinderMob> entityType, Level level) {
        super(entityType, level);
        this.setPersistenceRequired();
        this.setCanPickUpLoot(false);
        this.getNavigation().setCanOpenDoors(true);
        this.getNavigation().setCanFloat(true);
        this.setPathfindingMalus(PathType.LAVA, -1.0F);
        this.setPathfindingMalus(PathType.FIRE, 16.0F);
        this.setPathfindingMalus(PathType.FIRE_IN_NEIGHBOR, 8.0F);
        this.backpack.setChangeListener(() -> {
            if (handlingBackpackChange) {
                return;
            }
            if (this.level() instanceof ServerLevel && this.isAlive()) {
                handlingBackpackChange = true;
                try {
                    CompanionMode activeMode = getMode();
                    if (activeMode == CompanionMode.MINE || activeMode == CompanionMode.DIG || activeMode == CompanionMode.FARM) {
                        EquipmentSelector.equipBestArmorAndShield(this);
                    } else {
                        EquipmentSelector.equipBestGear(this);
                    }
                    notifyStatusChanged();
                } finally {
                    handlingBackpackChange = false;
                }
            }
        });
    }

    public static AttributeSupplier.Builder createCompanionAttributes() {
        return createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0)
                .add(Attributes.MOVEMENT_SPEED, 0.30)
                .add(Attributes.ATTACK_DAMAGE, 3.0)
                .add(Attributes.FOLLOW_RANGE, 32.0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_BOT_ID, "companion");
        builder.define(DATA_SITTING, false);
        builder.define(DATA_MODE, CompanionMode.IDLE.getWireName());
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(0, new OpenDoorGoal(this, true));
        this.goalSelector.addGoal(1, new CompanionSurvivalGoal(this));
        this.goalSelector.addGoal(2, new CompanionCraftGoal(this));
        this.goalSelector.addGoal(2, new CompanionChestGoal(this));
        this.goalSelector.addGoal(2, new CompanionSmeltGoal(this));
        this.goalSelector.addGoal(3, new CompanionGatherGoal(this));
        this.goalSelector.addGoal(3, new CompanionDigGoal(this));
        this.goalSelector.addGoal(3, new CompanionFarmGoal(this));
        this.goalSelector.addGoal(4, new AutonomousRoutineGoal(this));
        this.goalSelector.addGoal(5, new CompanionActionGoal(this));
        this.goalSelector.addGoal(6, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(7, new RandomLookAroundGoal(this));
    }

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) {
            return InteractionResult.PASS;
        }
        if (!this.level().isClientSide()) {
            String label = this.getCustomName() != null ? this.getCustomName().getString() : this.getBotId();
            player.openMenu(new SimpleMenuProvider(
                    (syncId, playerInventory, p) -> ChestMenu.threeRows(syncId, playerInventory, this.backpack.getContainer()),
                    Component.literal(label + "'s Backpack")
            ));
            this.playSound(SoundEvents.CHEST_OPEN, 0.5F, 1.1F);
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (this.level() instanceof ServerLevel serverLevel && this.isAlive()) {
            survivalReflexes.tick(serverLevel, lowHealthListener);
            if (pickupCooldownTicks > 0) {
                pickupCooldownTicks--;
            } else {
                pickupNearbyItems();
                pickupCooldownTicks = 10;
            }
            if (gateCheckTicks > 0) {
                gateCheckTicks--;
            } else {
                tryOpenBlockingFenceGate(serverLevel);
                gateCheckTicks = 8;
            }
        }
    }

    private void tryOpenBlockingFenceGate(ServerLevel level) {
        if (!this.getNavigation().isInProgress()) {
            return;
        }
        BlockPos feet = this.blockPosition();
        Direction facing = this.getDirection();
        BlockPos[] candidates = {feet, feet.relative(facing), feet.above(), feet.relative(facing).above()};
        for (BlockPos pos : candidates) {
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof FenceGateBlock && !state.getValue(FenceGateBlock.OPEN)) {
                level.setBlockAndUpdate(pos, state.setValue(FenceGateBlock.OPEN, true));
                this.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
                this.playSound(SoundEvents.FENCE_GATE_OPEN, 0.7F, 1.0F);
                return;
            }
            if (state.getBlock() instanceof TrapDoorBlock && !state.getValue(TrapDoorBlock.OPEN)) {
                level.setBlockAndUpdate(pos, state.setValue(TrapDoorBlock.OPEN, true));
                this.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
                this.playSound(SoundEvents.WOODEN_TRAPDOOR_OPEN, 0.65F, 1.0F);
                return;
            }
        }
    }

    /**
     * Sends a brief, rate-limited in-game chat note from this companion (used for clear failure feedback).
     */
    public void sayInChat(String message) {
        if (message == null || message.isBlank() || !(this.level() instanceof ServerLevel serverLevel)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastChatFeedbackMs < 2_000L) {
            return;
        }
        lastChatFeedbackMs = now;
        String label = this.getCustomName() != null ? this.getCustomName().getString() : this.getBotId();
        serverLevel.getServer().getPlayerList().broadcastSystemMessage(
                Component.literal("<" + label + "> " + message.trim()), false
        );
    }

    @Override
    public void die(DamageSource damageSource) {
        if (this.level() instanceof ServerLevel serverLevel) {
            BlockPos deathPos = this.blockPosition();
            this.lastDeathPos = deathPos;
            for (ItemStack dropped : backpack.drainAll()) {
                this.spawnAtLocation(serverLevel, dropped, 0.2F);
            }
            if (deathListener != null) {
                deathListener.accept(this, deathPos);
            }
        }
        super.die(damageSource);
    }

    private void pickupNearbyItems() {
        List<ItemEntity> nearby = this.level().getEntitiesOfClass(
                ItemEntity.class,
                this.getBoundingBox().inflate(2.5, 1.25, 2.5),
                item -> item.isAlive() && !item.hasPickUpDelay() && !item.getItem().isEmpty()
        );
        boolean pickedAny = false;
        for (ItemEntity itemEntity : nearby) {
            ItemStack remainder = backpack.addItem(itemEntity.getItem());
            if (remainder.isEmpty()) {
                itemEntity.discard();
                pickedAny = true;
            } else if (remainder.getCount() != itemEntity.getItem().getCount()) {
                itemEntity.setItem(remainder);
                pickedAny = true;
            }
        }
        if (pickedAny) {
            notifyStatusChanged();
        }
    }

    public void configureIdentity(String botId, String displayName, String ownerName) {
        String normalizedId = (botId == null || botId.isBlank()) ? "companion" : botId.trim().toLowerCase();
        this.entityData.set(DATA_BOT_ID, normalizedId);
        this.ownerName = ownerName == null ? "" : ownerName.trim();
        this.homePos = this.blockPosition();

        String safeName = (displayName == null || displayName.isBlank()) ? normalizedId : displayName.trim();
        this.setCustomName(Component.literal(safeName));
        this.setCustomNameVisible(true);
    }

    public void setLowHealthListener(Consumer<CompanionEntity> lowHealthListener) {
        this.lowHealthListener = lowHealthListener;
    }

    public void setDeathListener(BiConsumer<CompanionEntity, BlockPos> deathListener) {
        this.deathListener = deathListener;
    }

    public void setStatusChangeListener(Consumer<CompanionEntity> statusChangeListener) {
        this.statusChangeListener = statusChangeListener;
    }

    public void notifyStatusChanged() {
        if (statusChangeListener == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastStatusSyncMs < 4_000L) {
            return;
        }
        lastStatusSyncMs = now;
        statusChangeListener.accept(this);
    }

    public String getBotId() {
        return this.entityData.get(DATA_BOT_ID);
    }

    public String getOwnerName() {
        return ownerName;
    }

    public String getTargetPlayerName() {
        return targetPlayerName;
    }

    public void setTargetPlayerName(String targetPlayerName) {
        this.targetPlayerName = targetPlayerName == null ? "" : targetPlayerName.trim();
    }

    public String getLookTargetName() {
        return lookTargetName;
    }

    public void setLookTargetName(String lookTargetName) {
        this.lookTargetName = lookTargetName == null ? "" : lookTargetName.trim();
    }

    public String getAttackTargetFilter() {
        return attackTargetFilter;
    }

    public void setAttackTargetFilter(String attackTargetFilter) {
        this.attackTargetFilter = attackTargetFilter == null ? "" : attackTargetFilter.trim();
    }

    public String getLastGatheredQuery() {
        return lastGatheredQuery;
    }

    public void setLastGatheredQuery(String lastGatheredQuery) {
        this.lastGatheredQuery = lastGatheredQuery == null ? "" : lastGatheredQuery.trim();
    }

    public CompanionGatherGoal.GatherTask getGatherTask() {
        return gatherTask;
    }

    public void startGatherTask(String blockQuery, int count) {
        startGatherTask(blockQuery, count, false, GatherHint.NONE, null);
    }

    public void startGatherTask(
            String blockQuery,
            int count,
            boolean singleTreeMode,
            GatherHint hint,
            Vec3 focusPoint
    ) {
        startGatherTask(new CompanionGatherGoal.GatherTask(
                blockQuery,
                Math.max(1, count),
                singleTreeMode,
                hint != null ? hint : GatherHint.NONE,
                focusPoint,
                false
        ));
    }

    public void startGatherTask(CompanionGatherGoal.GatherTask task) {
        this.gatherTask = task;
        this.setMode(CompanionMode.MINE);
    }

    public void decrementGatherTask() {
        if (this.gatherTask != null) {
            this.gatherTask = this.gatherTask.decrement();
        }
    }

    public void clearGatherTask() {
        this.gatherTask = null;
    }

    public CompanionCraftGoal.CraftTask getCraftTask() {
        return craftTask;
    }

    public void startCraftTask(String itemQuery, int count) {
        startCraftTask(new CompanionCraftGoal.CraftTask(itemQuery, Math.max(1, count), false));
    }

    public void startCraftTask(CompanionCraftGoal.CraftTask task) {
        this.craftTask = task;
        this.setMode(CompanionMode.CRAFT);
    }

    public void clearCraftTask() {
        this.craftTask = null;
    }

    public CompanionChestGoal.ChestTask getChestTask() {
        return chestTask;
    }

    public void startChestTask(CompanionChestGoal.Operation operation, String itemQuery, int count) {
        this.chestTask = new CompanionChestGoal.ChestTask(operation, itemQuery, count);
        this.setMode(CompanionMode.CHEST);
    }

    public void clearChestTask() {
        this.chestTask = null;
    }

    public CompanionSmeltGoal.SmeltTask getSmeltTask() {
        return smeltTask;
    }

    public void startSmeltTask(String itemQuery, int count) {
        this.smeltTask = new CompanionSmeltGoal.SmeltTask(itemQuery, count);
        this.setMode(CompanionMode.SMELT);
    }

    public void clearSmeltTask() {
        this.smeltTask = null;
    }

    public CompanionDigGoal.DigTask getDigTask() {
        return digTask;
    }

    public void startDigTask(CompanionDigGoal.DigStyle style, Direction direction, int length) {
        startDigTask(style, direction, length, 3);
    }

    public void startDigTask(CompanionDigGoal.DigStyle style, Direction direction, int length, int width) {
        this.digTask = new CompanionDigGoal.DigTask(style, direction, length, width);
        this.setMode(CompanionMode.DIG);
    }

    public void clearDigTask() {
        this.digTask = null;
    }

    public CompanionFarmGoal.FarmTask getFarmTask() {
        return farmTask;
    }

    public void startFarmTask(String cropFilter, int maxHarvest) {
        this.farmTask = new CompanionFarmGoal.FarmTask(cropFilter, maxHarvest);
        this.setMode(CompanionMode.FARM);
    }

    public void clearFarmTask() {
        this.farmTask = null;
    }

    public CompanionBehaviorConfig getBehaviors() {
        return behaviors;
    }

    public BlockPos getGotoPos() {
        return gotoPos;
    }

    public String getGotoLabel() {
        return gotoLabel;
    }

    public void startGotoTask(BlockPos destination, String label) {
        this.gotoPos = destination != null ? destination.immutable() : null;
        this.gotoLabel = label == null ? "" : label.trim();
        if (this.gotoPos != null) {
            this.setMode(CompanionMode.GOTO);
        }
    }

    public void clearGotoTask() {
        this.gotoPos = null;
        this.gotoLabel = "";
    }

    public void rememberPlace(String rawName, BlockPos pos) {
        if (rawName == null || rawName.isBlank() || pos == null) {
            return;
        }
        String key = normalizePlaceName(rawName);
        if (key.isEmpty()) return;
        if (!savedPlaces.containsKey(key) && savedPlaces.size() >= MAX_SAVED_PLACES) {
            String oldest = savedPlaces.keySet().iterator().next();
            savedPlaces.remove(oldest);
        }
        savedPlaces.put(key, pos.immutable());
        notifyStatusChanged();
    }

    public Optional<BlockPos> recallPlace(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return Optional.empty();
        }
        String key = normalizePlaceName(rawName);
        if ("home".equals(key) && !savedPlaces.containsKey("home")) {
            return Optional.of(getHomePos());
        }
        if (("death".equals(key) || "last_death".equals(key)) && lastDeathPos != null) {
            return Optional.of(lastDeathPos);
        }
        return Optional.ofNullable(savedPlaces.get(key));
    }

    public List<String> getSavedPlaceNames() {
        return new ArrayList<>(savedPlaces.keySet());
    }

    public static String normalizePlaceName(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_\\s-]", "")
                .replace('-', '_')
                .replaceAll("\\s+", "_");
    }

    public void recordActionResult(String summary) {
        if (summary == null || summary.isBlank()) return;
        String clean = summary.trim();
        this.lastActionResult = clean.length() > 160 ? clean.substring(0, 160) : clean;
        notifyStatusChanged();
    }

    public String getLastActionResult() {
        return lastActionResult;
    }

    public void recordReflex(String note) {
        if (note == null || note.isBlank()) return;
        String clean = note.trim();
        if (!recentReflexes.isEmpty() && recentReflexes.peekLast().equals(clean)) {
            return;
        }
        while (recentReflexes.size() >= MAX_RECENT_REFLEXES) {
            recentReflexes.removeFirst();
        }
        recentReflexes.addLast(clean);
    }

    public List<String> getRecentReflexes() {
        return new ArrayList<>(recentReflexes);
    }

    public void enqueueSteps(List<QueuedStep> steps) {
        stepQueue.clear();
        if (steps == null) return;
        for (QueuedStep step : steps) {
            if (stepQueue.size() >= MAX_QUEUED_STEPS) break;
            if (step != null && step.action() != null && !step.action().isBlank()) {
                stepQueue.addLast(step);
            }
        }
    }

    public QueuedStep pollNextQueuedStep() {
        return stepQueue.pollFirst();
    }

    public boolean hasQueuedSteps() {
        return !stepQueue.isEmpty();
    }

    public void clearStepQueue() {
        stepQueue.clear();
    }

    public boolean isBusyWithTask() {
        CompanionMode m = getMode();
        return m == CompanionMode.MINE || m == CompanionMode.CRAFT || m == CompanionMode.CHEST
                || m == CompanionMode.SMELT || m == CompanionMode.DIG || m == CompanionMode.FARM
                || m == CompanionMode.GOTO || m == CompanionMode.RECOVER;
    }

    public CompanionGatherGoal.GatherTask pollPendingFollowUpGather() {
        CompanionGatherGoal.GatherTask next = this.pendingFollowUpGather;
        this.pendingFollowUpGather = null;
        return next;
    }

    public void setPendingFollowUpGather(CompanionGatherGoal.GatherTask task) {
        this.pendingFollowUpGather = task;
    }

    public CompanionCraftGoal.CraftTask pollPendingFollowUpCraft() {
        CompanionCraftGoal.CraftTask next = this.pendingFollowUpCraft;
        this.pendingFollowUpCraft = null;
        return next;
    }

    public void setPendingFollowUpCraft(CompanionCraftGoal.CraftTask task) {
        this.pendingFollowUpCraft = task;
    }

    public void clearPendingFollowUps() {
        this.pendingFollowUpGather = null;
        this.pendingFollowUpCraft = null;
    }

    public BlockPos getHomePos() {
        return homePos != null ? homePos : this.blockPosition();
    }

    public void setHomePos(BlockPos homePos) {
        this.homePos = homePos;
    }

    public BlockPos getLastDeathPos() {
        return lastDeathPos;
    }

    public void setLastDeathPos(BlockPos lastDeathPos) {
        this.lastDeathPos = lastDeathPos;
    }

    public CompanionMode getMode() {
        return CompanionMode.fromWireName(this.entityData.get(DATA_MODE));
    }

    public void setMode(CompanionMode mode) {
        CompanionMode safeMode = mode == null ? CompanionMode.IDLE : mode;
        this.entityData.set(DATA_MODE, safeMode.getWireName());
        setSitting(safeMode == CompanionMode.SIT);
        if (safeMode != CompanionMode.SLEEP && this.isSleeping()) {
            this.stopSleeping();
        }
        if (safeMode != CompanionMode.MINE) {
            this.gatherTask = null;
        }
        if (safeMode != CompanionMode.CRAFT) {
            this.craftTask = null;
        }
        if (safeMode != CompanionMode.CHEST) {
            this.chestTask = null;
        }
        if (safeMode != CompanionMode.SMELT) {
            this.smeltTask = null;
        }
        if (safeMode != CompanionMode.DIG) {
            this.digTask = null;
        }
        if (safeMode != CompanionMode.FARM) {
            this.farmTask = null;
        }
        if (safeMode != CompanionMode.GOTO) {
            this.gotoPos = null;
            this.gotoLabel = "";
        }
        if (safeMode != CompanionMode.MINE && safeMode != CompanionMode.CRAFT) {
            clearPendingFollowUps();
        }
    }

    public boolean isSitting() {
        return this.entityData.get(DATA_SITTING);
    }

    public void setSitting(boolean sitting) {
        this.entityData.set(DATA_SITTING, sitting);
        this.setPose(sitting ? Pose.CROUCHING : Pose.STANDING);
        if (sitting) {
            this.getNavigation().stop();
        }
    }

    public int getHunger() {
        return hunger;
    }

    public void setHunger(int hunger) {
        this.hunger = Math.max(0, Math.min(MAX_HUNGER, hunger));
    }

    public CompanionInventory getBackpack() {
        return backpack;
    }

    public boolean eatFromBackpack() {
        return survivalReflexes.tryEatFromBackpack();
    }

    public int equipBestGear() {
        return EquipmentSelector.equipBestGear(this);
    }

    public void triggerJump() {
        if (!isSitting() && !isSleeping() && this.onGround()) {
            this.jumpFromGround();
        }
    }

    public int dropItems(ServerLevel level, String query, int maxCount) {
        return dropItemsToward(level, query, maxCount, null);
    }

    /**
     * Drops matching items from the backpack (or main hand if needed), tosses them gently toward
     * {@code targetPos} (e.g., the requesting player), and pauses auto-pickup for 5 seconds
     * so the companion does not immediately vacuum back what they just dropped.
     */
    public int dropItemsToward(ServerLevel level, String query, int maxCount, Vec3 targetPos) {
        List<ItemStack> toDrop = backpack.removeMatching(query, maxCount);
        if (toDrop.isEmpty()) {
            ItemStack main = this.getItemBySlot(EquipmentSlot.MAINHAND);
            if (!main.isEmpty() && CompanionInventory.matchesItemId(
                    CompanionInventory.getItemId(main), "", query
            )) {
                int take = maxCount <= 0 ? main.getCount() : Math.min(main.getCount(), maxCount);
                toDrop.add(main.split(take));
                if (main.isEmpty()) {
                    this.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
                }
            }
        }
        if (toDrop.isEmpty()) {
            return 0;
        }

        // Pause auto-pickup for 5 seconds (100 ticks) so she never vacuums her own drop back up!
        this.pickupCooldownTicks = 100;

        Vec3 throwDir;
        if (targetPos != null) {
            Vec3 delta = targetPos.subtract(this.position());
            Vec3 horiz = new Vec3(delta.x, 0.0, delta.z);
            throwDir = horiz.lengthSqr() > 0.01 ? horiz.normalize() : this.getLookAngle();
            this.getLookControl().setLookAt(targetPos.x, targetPos.y + 1.0, targetPos.z);
        } else {
            throwDir = this.getLookAngle();
        }

        int droppedCount = 0;
        for (ItemStack stack : toDrop) {
            ItemEntity itemEntity = new ItemEntity(
                    level,
                    this.getX() + throwDir.x * 0.65,
                    this.getY() + 1.1,
                    this.getZ() + throwDir.z * 0.65,
                    stack
            );
            itemEntity.setDeltaMovement(throwDir.x * 0.25, 0.16, throwDir.z * 0.25);
            itemEntity.setPickUpDelay(10);
            level.addFreshEntity(itemEntity);
            droppedCount += stack.getCount();
        }
        this.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        this.notifyStatusChanged();
        return droppedCount;
    }

    public void unequipArmorToBackpack() {
        for (EquipmentSlot slot : new EquipmentSlot[]{
                EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND
        }) {
            ItemStack equipped = this.getItemBySlot(slot);
            if (!equipped.isEmpty()) {
                ItemStack remainder = backpack.addItem(equipped);
                if (remainder.isEmpty()) {
                    this.setItemSlot(slot, ItemStack.EMPTY);
                }
            }
        }
    }

    public Map<String, Object> toStatusMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("bot_id", getBotId());
        map.put("display_name", getCustomName() != null ? getCustomName().getString() : getBotId());
        map.put("owner", ownerName);
        map.put("mode", getMode().getWireName());
        map.put("sitting", isSitting());
        map.put("sleeping", isSleeping());
        map.put("health", Math.round(getHealth() * 10.0) / 10.0);
        map.put("max_health", Math.round(getMaxHealth() * 10.0) / 10.0);
        map.put("hunger", hunger);
        map.put("x", Math.round(getX() * 10.0) / 10.0);
        map.put("y", Math.round(getY() * 10.0) / 10.0);
        map.put("z", Math.round(getZ() * 10.0) / 10.0);
        map.put("mainhand", CompanionInventory.getItemId(getItemBySlot(EquipmentSlot.MAINHAND)));
        map.put("offhand", CompanionInventory.getItemId(getItemBySlot(EquipmentSlot.OFFHAND)));
        map.put("inventory", backpack.summarize());
        map.put("surroundings", WorldScanner.scan(this));
        if (!lastActionResult.isEmpty()) {
            map.put("last_action_result", lastActionResult);
        }
        if (!recentReflexes.isEmpty()) {
            map.put("recent_reflexes", getRecentReflexes());
        }
        if (!savedPlaces.isEmpty()) {
            map.put("saved_places", getSavedPlaceNames());
        }
        Map<String, Boolean> behaviorOverrides = behaviors.nonDefaultSummary();
        if (!behaviorOverrides.isEmpty()) {
            map.put("behaviors", behaviorOverrides);
        }
        return map;
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        output.putString("TwilightBotId", getBotId());
        output.putString("TwilightOwner", ownerName);
        output.putString("TwilightMode", getMode().getWireName());
        output.putBoolean("TwilightSitting", isSitting());
        output.putInt("TwilightHunger", hunger);
        if (!savedPlaces.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, BlockPos> e : savedPlaces.entrySet()) {
                if (!sb.isEmpty()) sb.append(';');
                BlockPos p = e.getValue();
                sb.append(e.getKey()).append('=').append(p.getX()).append(',').append(p.getY()).append(',').append(p.getZ());
            }
            output.putString("TwilightSavedPlaces", sb.toString());
        }
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        String loadedBotId = input.getStringOr("TwilightBotId", "companion");
        this.entityData.set(DATA_BOT_ID, loadedBotId);
        this.ownerName = input.getStringOr("TwilightOwner", "");
        this.setMode(CompanionMode.fromWireName(input.getStringOr("TwilightMode", "idle")));
        this.setSitting(input.getBooleanOr("TwilightSitting", false));
        this.setHunger(input.getIntOr("TwilightHunger", MAX_HUNGER));
        String encodedPlaces = input.getStringOr("TwilightSavedPlaces", "");
        savedPlaces.clear();
        if (!encodedPlaces.isBlank()) {
            for (String entry : encodedPlaces.split(";")) {
                String[] kv = entry.split("=");
                if (kv.length != 2) continue;
                String[] coords = kv[1].split(",");
                if (coords.length != 3) continue;
                try {
                    savedPlaces.put(kv[0], new BlockPos(
                            Integer.parseInt(coords[0]), Integer.parseInt(coords[1]), Integer.parseInt(coords[2])
                    ));
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }

    @Override
    public void setLastHurtByMob(LivingEntity attacker) {
        // Never hold aggro against players or fellow companions on accidental hits
        if (attacker instanceof Player || attacker instanceof CompanionEntity) {
            return;
        }
        super.setLastHurtByMob(attacker);
    }

    @Override
    public boolean removeWhenFarAway(double distanceToClosestPlayer) {
        return false;
    }
}
