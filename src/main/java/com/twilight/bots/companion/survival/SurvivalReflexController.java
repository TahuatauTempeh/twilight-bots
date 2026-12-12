package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 0-token Java survival instincts run on lightweight cooldowns inside CompanionEntity:
 * - Gradual hunger drain & natural healing when well-fed
 * - Auto-eating best food from backpack (supports vanilla + modded food via DataComponents.FOOD)
 * - Hazard avoidance (lava, fire, magma)
 * - Rate-limited low-health callback for alerting external LLM brains without token spam
 */
public final class SurvivalReflexController {
    public static final float LOW_HEALTH_THRESHOLD = 6.0F;
    public static final int AUTO_EAT_HUNGER_THRESHOLD = 14;
    public static final float AUTO_EAT_HEALTH_THRESHOLD = 12.0F;

    private static final int HUNGER_DRAIN_INTERVAL_TICKS = 900; // ~45s active movement
    private static final int REGEN_INTERVAL_TICKS = 80;         // 4s when full hunger
    private static final int HAZARD_CHECK_INTERVAL_TICKS = 10;  // 0.5s
    private static final int PASSIVE_TORCH_INTERVAL_TICKS = 40; // 2s underground check
    private static final int EAT_COOLDOWN_TICKS = 40;           // 2s
    private static final long LOW_HEALTH_ALERT_COOLDOWN_MS = 30_000L;

    private static final Set<String> BANNED_FOODS = Set.of(
            "rotten_flesh", "spider_eye", "poisonous_potato", "pufferfish", "chicken", "suspicious_stew"
    );

    private final CompanionEntity companion;
    private int activeMovementTicks = 0;
    private int regenTicks = 0;
    private int hazardTicks = 0;
    private int passiveTorchTicks = 0;
    private int eatCooldownTicks = 0;
    private BlockPos tempWaterPos;
    private int tempWaterScoopTicks = 0;
    private long lastLowHealthAlertMs = 0L;

    public SurvivalReflexController(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
    }

    public void tick(ServerLevel level, Consumer<CompanionEntity> lowHealthCallback) {
        if (eatCooldownTicks > 0) {
            eatCooldownTicks--;
        }

        tickHungerAndRegen();
        tickWaterBucketMlg(level);
        tryDrinkEmergencyPotion(level);
        tickAutoEat();
        tickTempWaterScoop(level);

        hazardTicks++;
        if (hazardTicks >= HAZARD_CHECK_INTERVAL_TICKS) {
            hazardTicks = 0;
            avoidImmediateHazard(level);
            dodgeFallingBlocks(level);
        }

        passiveTorchTicks++;
        if (passiveTorchTicks >= PASSIVE_TORCH_INTERVAL_TICKS) {
            passiveTorchTicks = 0;
            EquipmentSelector.ensureGoldArmorInNether(companion);
            if (companion.getBehaviors().isAutoTorch() && !level.canSeeSky(companion.blockPosition())) {
                if (BasicCrafter.tryPlaceTorchIfDark(level, companion)) {
                    companion.recordReflex("placed torch");
                }
            }
        }

        if (companion.getHealth() <= LOW_HEALTH_THRESHOLD && lowHealthCallback != null) {
            long now = System.currentTimeMillis();
            if (now - lastLowHealthAlertMs >= LOW_HEALTH_ALERT_COOLDOWN_MS) {
                lastLowHealthAlertMs = now;
                lowHealthCallback.accept(companion);
            }
        }
    }

    private void tickHungerAndRegen() {
        if (companion.getDeltaMovement().horizontalDistanceSqr() > 0.002) {
            activeMovementTicks++;
            if (activeMovementTicks >= HUNGER_DRAIN_INTERVAL_TICKS) {
                activeMovementTicks = 0;
                if (companion.getHunger() > 0) {
                    companion.setHunger(companion.getHunger() - 1);
                }
            }
        }

        if (companion.getHunger() >= 18 && companion.getHealth() < companion.getMaxHealth()) {
            regenTicks++;
            if (regenTicks >= REGEN_INTERVAL_TICKS) {
                regenTicks = 0;
                companion.heal(1.0F);
            }
        } else {
            regenTicks = 0;
        }
    }

    private void tickAutoEat() {
        if (eatCooldownTicks > 0) {
            return;
        }
        boolean hungry = companion.getHunger() <= AUTO_EAT_HUNGER_THRESHOLD;
        boolean injuredAndCanEat = companion.getHealth() <= AUTO_EAT_HEALTH_THRESHOLD
                && companion.getHunger() < CompanionEntity.MAX_HUNGER;
        if (hungry || injuredAndCanEat) {
            tryEatFromBackpack();
        }
    }

    /**
     * Eats the highest-nutrition edible item in the backpack.
     * Works with both vanilla foods and modded foods (e.g., Farmer's Delight).
     */
    public boolean tryEatFromBackpack() {
        SimpleContainer container = companion.getBackpack().getContainer();
        int bestIndex = -1;
        int bestNutrition = 0;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            String itemId = CompanionInventory.getItemId(stack).toLowerCase();
            if (isBannedFoodId(itemId)) {
                continue;
            }
            FoodProperties food = stack.get(DataComponents.FOOD);
            if (food != null && food.nutrition() > bestNutrition) {
                bestNutrition = food.nutrition();
                bestIndex = i;
            }
        }

        if (bestIndex < 0) {
            return false;
        }

        String eatenId = CompanionInventory.getItemId(container.getItem(bestIndex));
        container.removeItem(bestIndex, 1);
        companion.setHunger(companion.getHunger() + bestNutrition);
        companion.heal(Math.min(4.0F, bestNutrition * 0.5F));
        companion.playSound(SoundEvents.GENERIC_EAT.value(), 0.8F, 1.0F);
        companion.recordReflex("ate " + eatenId);
        eatCooldownTicks = EAT_COOLDOWN_TICKS;
        return true;
    }

    public static boolean isBannedFoodId(String itemId) {
        return itemId != null && BANNED_FOODS.contains(itemId.trim().toLowerCase());
    }

    private void tickWaterBucketMlg(ServerLevel level) {
        if (companion.onGround()
                || companion.isInWater()
                || companion.fallDistance <= 4.0
                || companion.getDeltaMovement().y >= -0.35
                || level.dimension() == Level.NETHER
                || tempWaterPos != null) {
            return;
        }
        BlockPos feet = companion.blockPosition();
        BlockPos placePos = null;
        for (int dy = 0; dy >= -2; dy--) {
            BlockPos candidate = feet.offset(0, dy, 0);
            BlockPos floor = candidate.below();
            if (level.getBlockState(candidate).canBeReplaced()
                    && !level.getBlockState(floor).getCollisionShape(level, floor).isEmpty()) {
                placePos = candidate;
                break;
            }
        }
        if (placePos == null || !replaceBucketInBackpack(Items.WATER_BUCKET, Items.BUCKET)) {
            return;
        }
        level.setBlockAndUpdate(placePos, Blocks.WATER.defaultBlockState());
        companion.resetFallDistance();
        companion.playSound(SoundEvents.BUCKET_EMPTY, 0.9F, 1.0F);
        tempWaterPos = placePos.immutable();
        tempWaterScoopTicks = 8;
        companion.recordReflex("water bucket MLG");
    }

    private void tryDrinkEmergencyPotion(ServerLevel level) {
        if (eatCooldownTicks > 0) {
            return;
        }
        BlockPos feet = companion.blockPosition();
        boolean needsFireRes = (companion.isOnFire() || isHazardBlock(level, feet))
                && !companion.hasEffect(MobEffects.FIRE_RESISTANCE);
        boolean needsHeal = companion.getHealth() <= 10.0F;
        if (!needsFireRes && !needsHeal) {
            return;
        }

        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty() || !stack.is(Items.POTION)) {
                continue;
            }
            PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
            if (contents == null) {
                continue;
            }
            boolean match = (needsFireRes && hasPotionEffect(contents, MobEffects.FIRE_RESISTANCE))
                    || (needsHeal && (hasPotionEffect(contents, MobEffects.INSTANT_HEALTH)
                    || (hasPotionEffect(contents, MobEffects.REGENERATION) && !companion.hasEffect(MobEffects.REGENERATION))));
            if (!match) {
                continue;
            }
            container.removeItem(i, 1);
            companion.getBackpack().addItem(new ItemStack(Items.GLASS_BOTTLE, 1));
            contents.applyToLivingEntity(companion, 1.0F);
            companion.playSound(SoundEvents.GENERIC_DRINK.value(), 0.9F, 1.0F);
            companion.recordReflex("drank potion");
            eatCooldownTicks = EAT_COOLDOWN_TICKS;
            companion.notifyStatusChanged();
            return;
        }
    }

    private static boolean hasPotionEffect(PotionContents contents, Holder<MobEffect> targetEffect) {
        for (MobEffectInstance inst : contents.getAllEffects()) {
            if (inst.getEffect().equals(targetEffect)) {
                return true;
            }
        }
        return false;
    }

    private void tickTempWaterScoop(ServerLevel level) {
        if (tempWaterPos == null) return;
        tempWaterScoopTicks--;
        if (tempWaterScoopTicks <= 0) {
            if (level.getBlockState(tempWaterPos).is(Blocks.WATER)) {
                level.setBlockAndUpdate(tempWaterPos, Blocks.AIR.defaultBlockState());
                replaceBucketInBackpack(Items.BUCKET, Items.WATER_BUCKET);
            }
            tempWaterPos = null;
        }
    }

    private void dodgeFallingBlocks(ServerLevel level) {
        BlockPos feet = companion.blockPosition();
        AABB overhead = new AABB(
                feet.getX() - 0.8, feet.getY() + 1.0, feet.getZ() - 0.8,
                feet.getX() + 1.8, feet.getY() + 6.0, feet.getZ() + 1.8
        );
        List<FallingBlockEntity> falling = level.getEntitiesOfClass(FallingBlockEntity.class, overhead);
        if (!falling.isEmpty()) {
            Vec3 safe = findSafeStepAway(level, feet);
            if (safe != null) {
                companion.getNavigation().moveTo(safe.x, safe.y, safe.z, 1.35);
                companion.recordReflex("dodged falling block");
            }
        }
    }

    private void avoidImmediateHazard(ServerLevel level) {
        BlockPos feet = companion.blockPosition();
        if (companion.isOnFire() && tryWaterBucketExtinguish(level, feet)) {
            companion.recordReflex("extinguished fire");
            return;
        }
        if (isHazardBlock(level, feet) || companion.isOnFire()) {
            BlockPos water = companion.isOnFire() ? findNearestWater(level, feet, 12) : null;
            if (water != null) {
                companion.getNavigation().moveTo(water.getX() + 0.5, water.getY(), water.getZ() + 0.5, 1.35);
                companion.recordReflex("ran to water");
                return;
            }
            Vec3 away = findSafeStepAway(level, feet);
            if (away != null) {
                companion.getNavigation().moveTo(away.x, away.y, away.z, 1.3);
                companion.recordReflex("escaped lava/fire");
            }
            return;
        }

        Vec3 look = companion.getLookAngle();
        BlockPos ahead = BlockPos.containing(
                companion.getX() + look.x * 1.4,
                companion.getY(),
                companion.getZ() + look.z * 1.4
        );
        if (isHazardBlock(level, ahead) || isHazardBlock(level, ahead.below())) {
            companion.getNavigation().stop();
        }
    }

    private static Vec3 findSafeStepAway(ServerLevel level, BlockPos origin) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                BlockPos candidate = origin.offset(dx, 0, dz);
                BlockPos below = candidate.below();
                if (!isHazardBlock(level, candidate)
                        && !isHazardBlock(level, below)
                        && !level.getBlockState(below).getCollisionShape(level, below).isEmpty()) {
                    return Vec3.atBottomCenterOf(candidate);
                }
            }
        }
        return null;
    }

    private boolean tryWaterBucketExtinguish(ServerLevel level, BlockPos feet) {
        if (tempWaterPos != null || !level.getBlockState(feet).canBeReplaced()) {
            return false;
        }
        if (!replaceBucketInBackpack(Items.WATER_BUCKET, Items.BUCKET)) {
            return false;
        }
        level.setBlockAndUpdate(feet, Blocks.WATER.defaultBlockState());
        companion.clearFire();
        tempWaterPos = feet.immutable();
        tempWaterScoopTicks = 6;
        return true;
    }

    private boolean replaceBucketInBackpack(net.minecraft.world.item.Item from, net.minecraft.world.item.Item to) {
        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.is(from)) {
                container.removeItem(i, 1);
                companion.getBackpack().addItem(new ItemStack(to, 1));
                return true;
            }
        }
        return false;
    }

    private static BlockPos findNearestWater(ServerLevel level, BlockPos origin, int radius) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx += 2) {
            for (int dy = -3; dy <= 2; dy++) {
                for (int dz = -radius; dz <= radius; dz += 2) {
                    BlockPos pos = origin.offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(Blocks.WATER)) {
                        double d = pos.distSqr(origin);
                        if (d < bestDistSq) {
                            bestDistSq = d;
                            best = pos.immutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    public static boolean isHazardBlock(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.getFluidState().is(Fluids.LAVA) || state.getFluidState().is(Fluids.FLOWING_LAVA)) {
            return true;
        }
        return state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE) || state.is(Blocks.MAGMA_BLOCK);
    }
}
