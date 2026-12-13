package com.twilight.bots.companion;

import com.twilight.bots.companion.survival.AutonomousRoutineGoal;
import com.twilight.bots.companion.survival.CompanionBuildGoal;
import com.twilight.bots.companion.survival.CompanionChestGoal;
import com.twilight.bots.companion.survival.CompanionCraftGoal;
import com.twilight.bots.companion.survival.CompanionDigGoal;
import com.twilight.bots.companion.survival.CompanionFarmGoal;
import com.twilight.bots.companion.survival.CompanionFishGoal;
import com.twilight.bots.companion.survival.CompanionGatherGoal;
import com.twilight.bots.companion.survival.CompanionRanchGoal;
import com.twilight.bots.companion.survival.CompanionSmeltGoal;
import com.twilight.bots.companion.survival.CompanionSurvivalGoal;
import com.twilight.bots.companion.survival.EquipmentSelector;
import com.twilight.bots.companion.survival.GatherHint;
import com.twilight.bots.companion.survival.SurvivalReflexController;
import com.twilight.bots.companion.survival.WorldScanner;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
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
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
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
    private static final EntityDataAccessor<Integer> DATA_HUNGER =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<String> DATA_STATUS_NOTE =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> DATA_INVENTORY_SUMMARY =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Boolean> DATA_AUTO_PROGRESS =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> DATA_EMOTE_CROUCH =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<String> DATA_INVENTORY_COUNTS =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);

    public record QueuedStep(String action, String arg) {
    }

    public record PendingBuildConfirmation(
            String blueprintId, BlockPos origin, Direction facing, long expiresAtMs
    ) {
    }

    private static final int MAX_SAVED_PLACES = 16;
    private static final int MAX_RECENT_REFLEXES = 3;
    private static final int MAX_QUEUED_STEPS = 14;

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
    private CompanionBuildGoal.BuildTask buildTask;
    private CompanionRanchGoal.RanchTask ranchTask;
    private CompanionFishGoal.FishTask fishTask;
    private PendingBuildConfirmation pendingBuild;
    private CompanionGatherGoal.GatherTask pendingFollowUpGather;
    private CompanionCraftGoal.CraftTask pendingFollowUpCraft;
    private BlockPos homePos;
    private BlockPos lastDeathPos;
    private int hunger = MAX_HUNGER;
    private int pickupScanTicks = 0;
    private int throwSuppressionTicks = 0;
    private final Map<BlockPos, Long> recentlyBrokenBlocks = new LinkedHashMap<>();
    private final Map<java.util.UUID, Boolean> playerLastCrouch = new LinkedHashMap<>();
    private final Map<java.util.UUID, Long> playerFirstCrouchMs = new LinkedHashMap<>();
    private int crouchEmoteTicks = 0;
    private int waveEmoteTicks = 0;
    private int nodEmoteTicks = 0;
    private long lastCrouchGreetMs = 0L;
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
                    if (activeMode == CompanionMode.MINE || activeMode == CompanionMode.DIG
                            || activeMode == CompanionMode.FARM || activeMode == CompanionMode.BUILD
                            || activeMode == CompanionMode.RANCH || activeMode == CompanionMode.FISH) {
                        EquipmentSelector.equipBestArmorAndShield(this);
                    } else {
                        EquipmentSelector.equipBestGear(this);
                    }
                    syncClientInventorySummary();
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
        builder.define(DATA_HUNGER, MAX_HUNGER);
        builder.define(DATA_STATUS_NOTE, "");
        builder.define(DATA_INVENTORY_SUMMARY, "empty");
        builder.define(DATA_AUTO_PROGRESS, false);
        builder.define(DATA_EMOTE_CROUCH, false);
        builder.define(DATA_INVENTORY_COUNTS, "");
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
        this.goalSelector.addGoal(3, new CompanionBuildGoal(this));
        this.goalSelector.addGoal(3, new CompanionRanchGoal(this));
        this.goalSelector.addGoal(3, new CompanionFishGoal(this));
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
            tickEmotes(serverLevel);
            if (throwSuppressionTicks > 0) {
                throwSuppressionTicks--;
            } else if (pickupScanTicks > 0) {
                pickupScanTicks--;
            } else {
                pickupNearbyItems();
                pickupScanTicks = 4;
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
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        if (amount > 0.0F && !source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            if (this.isUsingItem() && this.getOffhandItem().is(Items.SHIELD) && isBlockableDamage(source)) {
                ItemStack shield = this.getOffhandItem();
                shield.hurtAndBreak(1, this, EquipmentSlot.OFFHAND);
                this.playSound(SoundEvents.SHIELD_BLOCK.value(), 0.85F, 0.9F + this.getRandom().nextFloat() * 0.2F);
                recordReflex("blocked hit with shield");
                if (source.is(DamageTypeTags.IS_PROJECTILE) || amount <= 6.0F) {
                    return false;
                }
                amount *= 0.2F;
            }

            if (amount >= this.getHealth() && tryUseTotemOfUndying(level)) {
                return false;
            }
        }
        return super.hurtServer(level, source, amount);
    }

    private static boolean isBlockableDamage(DamageSource source) {
        return !source.is(DamageTypeTags.BYPASSES_SHIELD)
                && !source.is(DamageTypeTags.IS_FALL)
                && !source.is(DamageTypeTags.IS_DROWNING)
                && !source.is(DamageTypeTags.IS_FIRE);
    }

    private boolean tryUseTotemOfUndying(ServerLevel level) {
        boolean consumed = false;
        ItemStack offhand = this.getOffhandItem();
        ItemStack mainhand = this.getMainHandItem();
        if (offhand.is(Items.TOTEM_OF_UNDYING)) {
            offhand.shrink(1);
            consumed = true;
        } else if (mainhand.is(Items.TOTEM_OF_UNDYING)) {
            mainhand.shrink(1);
            consumed = true;
        } else {
            var bag = this.backpack.getContainer();
            for (int i = 0; i < bag.getContainerSize(); i++) {
                if (bag.getItem(i).is(Items.TOTEM_OF_UNDYING)) {
                    bag.removeItem(i, 1);
                    consumed = true;
                    break;
                }
            }
        }
        if (!consumed) {
            return false;
        }
        this.setHealth(4.0F);
        this.removeAllEffects();
        this.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 900, 1));
        this.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 100, 1));
        this.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 800, 0));
        this.playSound(SoundEvents.TOTEM_USE, 1.0F, 1.0F);
        level.sendParticles(
                ParticleTypes.TOTEM_OF_UNDYING,
                this.getX(), this.getY() + 1.0, this.getZ(),
                24, 0.4, 0.6, 0.4, 0.15
        );
        recordReflex("saved by totem");
        notifyStatusChanged();
        return true;
    }

    public boolean isEmoteCrouching() {
        return this.entityData.get(DATA_EMOTE_CROUCH);
    }

    public void triggerEmote(String rawType) {
        String type = rawType == null ? "wave" : rawType.trim().toLowerCase(Locale.ROOT);
        switch (type) {
            case "nod" -> this.nodEmoteTicks = 16;
            case "crouch", "sneak", "bow" -> this.crouchEmoteTicks = 30;
            default -> this.waveEmoteTicks = 18;
        }
    }

    private void tickEmotes(ServerLevel level) {
        // Respond with friendly crouch-spam when a nearby player crouch-spams at us while not busy
        if (!isBusyWithTask() && !isSleeping() && !isSitting() && (this.tickCount % 4 == 0)) {
            long now = System.currentTimeMillis();
            for (Player p : level.players()) {
                if (p.isSpectator() || this.distanceToSqr(p) > 36.0) continue;
                boolean nowCrouching = p.isShiftKeyDown();
                boolean prevCrouching = playerLastCrouch.getOrDefault(p.getUUID(), false);
                playerLastCrouch.put(p.getUUID(), nowCrouching);
                if (nowCrouching && !prevCrouching) {
                    Long firstMs = playerFirstCrouchMs.get(p.getUUID());
                    if (firstMs != null && (now - firstMs) <= 1_500L && (now - lastCrouchGreetMs) >= 6_000L) {
                        playerFirstCrouchMs.remove(p.getUUID());
                        lastCrouchGreetMs = now;
                        this.getLookControl().setLookAt(p, 35.0F, 35.0F);
                        triggerEmote("crouch");
                    } else {
                        playerFirstCrouchMs.put(p.getUUID(), now);
                    }
                }
            }
        }

        if (crouchEmoteTicks > 0) {
            crouchEmoteTicks--;
            boolean active = (crouchEmoteTicks / 5) % 2 == 1;
            if (this.entityData.get(DATA_EMOTE_CROUCH) != active) {
                this.entityData.set(DATA_EMOTE_CROUCH, active);
                this.setPose(active ? Pose.CROUCHING : (isSitting() ? Pose.CROUCHING : Pose.STANDING));
            }
            if (crouchEmoteTicks == 0) {
                this.entityData.set(DATA_EMOTE_CROUCH, false);
                this.setPose(isSitting() ? Pose.CROUCHING : Pose.STANDING);
            }
        }

        if (waveEmoteTicks > 0) {
            waveEmoteTicks--;
            if (waveEmoteTicks % 6 == 5) {
                this.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            }
        }

        if (nodEmoteTicks > 0) {
            nodEmoteTicks--;
            float pitchOffset = ((nodEmoteTicks / 4) % 2 == 1) ? 24.0F : -6.0F;
            this.setXRot(pitchOffset);
        }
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

    public void recordBrokenBlockPos(BlockPos pos) {
        if (pos == null) {
            return;
        }
        recentlyBrokenBlocks.put(pos.immutable(), System.currentTimeMillis() + 3_000L);
        if (recentlyBrokenBlocks.size() > 24) {
            var it = recentlyBrokenBlocks.entrySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }

    /**
     * Collects item drops spawned at a block this companion just broke (without re-picking items
     * intentionally dropped for a player during throwSuppressionTicks).
     */
    public boolean collectDropsAroundBlock(ServerLevel level, BlockPos pos, double radius) {
        if (level == null || pos == null || !this.isAlive() || throwSuppressionTicks > 0) {
            return false;
        }
        AABB box = new AABB(pos).inflate(radius);
        List<ItemEntity> drops = level.getEntitiesOfClass(
                ItemEntity.class,
                box,
                item -> item.isAlive() && !item.getItem().isEmpty()
        );
        return collectMatchingItemEntities(drops, true);
    }

    private void pickupNearbyItems() {
        if (throwSuppressionTicks > 0 || !behaviors.isAutoPickup()) {
            return;
        }
        boolean pickedAny = false;
        List<ItemEntity> nearby = this.level().getEntitiesOfClass(
                ItemEntity.class,
                this.getBoundingBox().inflate(3.5, 2.2, 3.5),
                item -> item.isAlive() && !item.hasPickUpDelay() && !item.getItem().isEmpty()
        );
        if (collectMatchingItemEntities(nearby, false)) {
            pickedAny = true;
        }

        if (!recentlyBrokenBlocks.isEmpty() && this.level() instanceof ServerLevel serverLevel) {
            long now = System.currentTimeMillis();
            recentlyBrokenBlocks.entrySet().removeIf(entry -> entry.getValue() <= now);
            for (BlockPos brokenPos : new ArrayList<>(recentlyBrokenBlocks.keySet())) {
                if (this.distanceToSqr(Vec3.atCenterOf(brokenPos)) > 49.0) {
                    continue;
                }
                List<ItemEntity> brokenDrops = serverLevel.getEntitiesOfClass(
                        ItemEntity.class,
                        new AABB(brokenPos).inflate(2.5),
                        item -> item.isAlive() && !item.getItem().isEmpty()
                );
                if (collectMatchingItemEntities(brokenDrops, false)) {
                    pickedAny = true;
                }
            }
        }
        if (pickedAny) {
            notifyStatusChanged();
        }
    }

    private boolean collectMatchingItemEntities(List<ItemEntity> items, boolean playPickupSound) {
        boolean pickedAny = false;
        for (ItemEntity itemEntity : items) {
            ItemStack remainder = backpack.addItem(itemEntity.getItem());
            if (remainder.isEmpty()) {
                itemEntity.discard();
                pickedAny = true;
            } else if (remainder.getCount() != itemEntity.getItem().getCount()) {
                itemEntity.setItem(remainder);
                pickedAny = true;
            }
        }
        if (pickedAny && playPickupSound) {
            this.playSound(SoundEvents.ITEM_PICKUP, 0.35F, 1.15F);
            notifyStatusChanged();
        }
        return pickedAny;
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
        startChestTask(operation, itemQuery, count, "", null);
    }

    public void startChestTask(
            CompanionChestGoal.Operation operation,
            String itemQuery,
            int count,
            String targetChestLabel,
            BlockPos fixedChestPos
    ) {
        this.chestTask = new CompanionChestGoal.ChestTask(operation, itemQuery, count, targetChestLabel, fixedChestPos);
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

    public CompanionBuildGoal.BuildTask getBuildTask() {
        return buildTask;
    }

    public void startBuildTask(CompanionBuildGoal.BuildTask task) {
        this.buildTask = task;
        this.setMode(CompanionMode.BUILD);
    }

    public void clearBuildTask() {
        this.buildTask = null;
    }

    public CompanionRanchGoal.RanchTask getRanchTask() {
        return ranchTask;
    }

    public void startRanchTask(CompanionRanchGoal.Operation op, String filter, int maxActions) {
        this.ranchTask = new CompanionRanchGoal.RanchTask(op, filter, maxActions);
        this.setMode(CompanionMode.RANCH);
    }

    public void clearRanchTask() {
        this.ranchTask = null;
    }

    public CompanionFishGoal.FishTask getFishTask() {
        return fishTask;
    }

    public void startFishTask(int maxCatches) {
        this.fishTask = new CompanionFishGoal.FishTask(maxCatches);
        this.setMode(CompanionMode.FISH);
    }

    public void clearFishTask() {
        this.fishTask = null;
    }

    public void setPendingBuild(String blueprintId, BlockPos origin, Direction facing) {
        this.pendingBuild = new PendingBuildConfirmation(
                blueprintId,
                origin != null ? origin.immutable() : this.blockPosition(),
                facing != null ? facing : this.getDirection(),
                System.currentTimeMillis() + 120_000L
        );
    }

    public Optional<PendingBuildConfirmation> getPendingBuild() {
        if (pendingBuild == null || System.currentTimeMillis() > pendingBuild.expiresAtMs()) {
            pendingBuild = null;
            return Optional.empty();
        }
        return Optional.of(pendingBuild);
    }

    public void clearPendingBuild() {
        this.pendingBuild = null;
    }

    public CompanionBehaviorConfig getBehaviors() {
        return behaviors;
    }

    public boolean isAutoProgress() {
        return this.level().isClientSide() ? this.entityData.get(DATA_AUTO_PROGRESS) : this.behaviors.isAutoProgress();
    }

    public void setAutoProgress(boolean enabled) {
        this.behaviors.setAutoProgress(enabled);
        this.entityData.set(DATA_AUTO_PROGRESS, enabled);
        notifyStatusChanged();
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
        this.entityData.set(DATA_STATUS_NOTE, this.lastActionResult);
        notifyStatusChanged();
    }

    public String getLastActionResult() {
        return lastActionResult;
    }

    public String getSyncedStatusNote() {
        String s = this.entityData.get(DATA_STATUS_NOTE);
        return s != null ? s : "";
    }

    public String getSyncedInventorySummary() {
        String s = this.entityData.get(DATA_INVENTORY_SUMMARY);
        return (s == null || s.isBlank()) ? "empty" : s;
    }

    public Map<String, Integer> getSyncedInventoryCounts() {
        if (!this.level().isClientSide()) {
            return collectLiveInventoryCounts();
        }
        Map<String, Integer> map = new LinkedHashMap<>();
        String encoded = this.entityData.get(DATA_INVENTORY_COUNTS);
        if (encoded == null || encoded.isBlank()) {
            return map;
        }
        for (String entry : encoded.split(";")) {
            int eq = entry.indexOf('=');
            if (eq <= 0 || eq >= entry.length() - 1) continue;
            try {
                map.put(entry.substring(0, eq), Integer.parseInt(entry.substring(eq + 1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return map;
    }

    private Map<String, Integer> collectLiveInventoryCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>(this.backpack.summarize());
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND}) {
            ItemStack s = getItemBySlot(slot);
            if (!s.isEmpty()) {
                counts.merge(CompanionInventory.getItemId(s), s.getCount(), Integer::sum);
            }
        }
        return counts;
    }

    public void syncClientInventorySummary() {
        Map<String, Integer> raw = collectLiveInventoryCounts();
        String sum;
        if (raw.isEmpty()) {
            sum = "empty";
        } else {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Integer> entry : raw.entrySet()) {
                if (!sb.isEmpty()) sb.append(", ");
                sb.append(entry.getKey()).append(" x").append(entry.getValue());
                if (sb.length() >= 150) break;
            }
            sum = sb.toString();
        }
        if (sum.length() > 160) {
            sum = sum.substring(0, 157) + "...";
        }
        this.entityData.set(DATA_INVENTORY_SUMMARY, sum);

        StringBuilder encoded = new StringBuilder();
        for (Map.Entry<String, Integer> entry : raw.entrySet()) {
            String pair = entry.getKey() + "=" + entry.getValue();
            if (!encoded.isEmpty() && encoded.length() + pair.length() + 1 > 1200) {
                break;
            }
            if (!encoded.isEmpty()) encoded.append(';');
            encoded.append(pair);
        }
        this.entityData.set(DATA_INVENTORY_COUNTS, encoded.toString());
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
                || m == CompanionMode.BUILD || m == CompanionMode.RANCH || m == CompanionMode.FISH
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
        if (safeMode != CompanionMode.BUILD) {
            this.buildTask = null;
        }
        if (safeMode != CompanionMode.RANCH) {
            this.ranchTask = null;
        }
        if (safeMode != CompanionMode.FISH) {
            this.fishTask = null;
        }
        if (safeMode != CompanionMode.FOLLOW && safeMode != CompanionMode.GUARD
                && safeMode != CompanionMode.ROAM && safeMode != CompanionMode.STAY && isPassenger()) {
            this.stopRiding();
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
        return this.level().isClientSide() ? this.entityData.get(DATA_HUNGER) : hunger;
    }

    public void setHunger(int hunger) {
        this.hunger = Math.max(0, Math.min(MAX_HUNGER, hunger));
        this.entityData.set(DATA_HUNGER, this.hunger);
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
        this.throwSuppressionTicks = 100;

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

    /**
     * Exports full entity state (equipment, health, effects, backpack, waypoints, behaviors, hunger, mode)
     * into a CompoundTag compatible with per-world playerdata persistence.
     */
    public CompoundTag exportSnapshotTag(HolderLookup.Provider registries) {
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries);
        this.saveWithoutId(output);
        return output.buildResult();
    }

    /**
     * Restores persistent entity state from a previously exported snapshot.
     * When {@code keepInventoryAndGear} is false (post-death respawn), only non-item progression metadata
     * (waypoints, behaviors, lastDeathPos, homePos, mode, owner) is restored to avoid item duplication.
     */
    public void importSnapshotTag(CompoundTag snapshotTag, HolderLookup.Provider registries, boolean keepInventoryAndGear) {
        if (snapshotTag == null || registries == null) {
            return;
        }
        CompoundTag tagToLoad = snapshotTag.copy();
        if (!keepInventoryAndGear) {
            tagToLoad.remove("TwilightBackpack");
            tagToLoad.remove("equipment");
            tagToLoad.remove("Health");
            tagToLoad.remove("TwilightHunger");
            tagToLoad.remove("active_effects");
            tagToLoad.remove("ActiveEffects");
        }
        java.util.UUID freshUuid = this.getUUID();
        Vec3 preservedPos = this.position();
        ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING, registries, tagToLoad);
        this.load(input);
        this.setUUID(freshUuid);
        this.setPos(preservedPos.x, preservedPos.y, preservedPos.z);
        this.setDeltaMovement(Vec3.ZERO);
        this.resetFallDistance();
        this.hurtTime = 0;
        this.deathTime = 0;
        if (!keepInventoryAndGear || !this.isAlive() || this.getHealth() <= 0.0F) {
            this.setHealth(this.getMaxHealth());
        }
        if (!keepInventoryAndGear) {
            this.setHunger(MAX_HUNGER);
        }
        this.syncClientInventorySummary();
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        output.putString("TwilightBotId", getBotId());
        output.putString("TwilightOwner", ownerName);
        output.putString("TwilightMode", getMode().getWireName());
        output.putBoolean("TwilightSitting", isSitting());
        output.putInt("TwilightHunger", hunger);
        output.putBoolean("TwilightAutoProgress", behaviors.isAutoProgress());
        if (!lastActionResult.isBlank()) {
            output.putString("TwilightLastAction", lastActionResult);
        }
        if (homePos != null) {
            ValueOutput homeOut = output.child("TwilightHomePos");
            homeOut.putInt("x", homePos.getX());
            homeOut.putInt("y", homePos.getY());
            homeOut.putInt("z", homePos.getZ());
        }
        if (lastDeathPos != null) {
            ValueOutput deathOut = output.child("TwilightDeathPos");
            deathOut.putInt("x", lastDeathPos.getX());
            deathOut.putInt("y", lastDeathPos.getY());
            deathOut.putInt("z", lastDeathPos.getZ());
        }
        ValueOutput behaviorsOut = output.child("TwilightBehaviors");
        behaviorsOut.putBoolean("self_defense", behaviors.isSelfDefense());
        behaviorsOut.putBoolean("cowardice", behaviors.isCowardice());
        behaviorsOut.putBoolean("auto_torch", behaviors.isAutoTorch());
        behaviorsOut.putBoolean("auto_pickup", behaviors.isAutoPickup());
        behaviorsOut.putBoolean("auto_sleep", behaviors.isAutoSleep());
        behaviorsOut.putBoolean("auto_hunt", behaviors.isAutoHunt());
        behaviorsOut.putBoolean("auto_progress", behaviors.isAutoProgress());
        ContainerHelper.saveAllItems(output.child("TwilightBackpack"), this.backpack.getContainer().getItems());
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
        this.setMode(CompanionMode.sanitizeForRestore(CompanionMode.fromWireName(input.getStringOr("TwilightMode", "roam"))));
        this.setSitting(input.getBooleanOr("TwilightSitting", false));
        this.setHunger(input.getIntOr("TwilightHunger", MAX_HUNGER));
        boolean legacyAutoProgress = input.getBooleanOr("TwilightAutoProgress", false);
        input.child("TwilightBehaviors").ifPresentOrElse(
                bIn -> this.behaviors.applySavedFlags(
                        bIn.getBooleanOr("self_defense", true),
                        bIn.getBooleanOr("cowardice", false),
                        bIn.getBooleanOr("auto_torch", true),
                        bIn.getBooleanOr("auto_pickup", true),
                        bIn.getBooleanOr("auto_sleep", true),
                        bIn.getBooleanOr("auto_hunt", true),
                        bIn.getBooleanOr("auto_progress", legacyAutoProgress)
                ),
                () -> this.setAutoProgress(legacyAutoProgress)
        );
        this.entityData.set(DATA_AUTO_PROGRESS, this.behaviors.isAutoProgress());
        this.lastActionResult = input.getStringOr("TwilightLastAction", "");
        this.entityData.set(DATA_STATUS_NOTE, this.lastActionResult);
        this.homePos = input.child("TwilightHomePos")
                .map(h -> new BlockPos(h.getIntOr("x", 0), h.getIntOr("y", 64), h.getIntOr("z", 0)))
                .orElse(this.homePos);
        this.lastDeathPos = input.child("TwilightDeathPos")
                .map(d -> new BlockPos(d.getIntOr("x", 0), d.getIntOr("y", 64), d.getIntOr("z", 0)))
                .orElse(null);

        this.handlingBackpackChange = true;
        try {
            this.backpack.getContainer().clearContent();
            input.child("TwilightBackpack").ifPresent(backpackIn ->
                    ContainerHelper.loadAllItems(backpackIn, this.backpack.getContainer().getItems())
            );
        } finally {
            this.handlingBackpackChange = false;
        }
        this.syncClientInventorySummary();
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
