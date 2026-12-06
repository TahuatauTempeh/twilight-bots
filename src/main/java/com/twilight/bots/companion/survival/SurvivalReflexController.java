package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;

import java.util.Objects;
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
    private static final int EAT_COOLDOWN_TICKS = 40;           // 2s
    private static final long LOW_HEALTH_ALERT_COOLDOWN_MS = 30_000L;

    private final CompanionEntity companion;
    private int activeMovementTicks = 0;
    private int regenTicks = 0;
    private int hazardTicks = 0;
    private int eatCooldownTicks = 0;
    private long lastLowHealthAlertMs = 0L;

    public SurvivalReflexController(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
    }

    public void tick(ServerLevel level, Consumer<CompanionEntity> lowHealthCallback) {
        if (eatCooldownTicks > 0) {
            eatCooldownTicks--;
        }

        tickHungerAndRegen();
        tickAutoEat();

        hazardTicks++;
        if (hazardTicks >= HAZARD_CHECK_INTERVAL_TICKS) {
            hazardTicks = 0;
            avoidImmediateHazard(level);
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
            FoodProperties food = stack.get(DataComponents.FOOD);
            if (food != null && food.nutrition() > bestNutrition) {
                bestNutrition = food.nutrition();
                bestIndex = i;
            }
        }

        if (bestIndex < 0) {
            return false;
        }

        container.removeItem(bestIndex, 1);
        companion.setHunger(companion.getHunger() + bestNutrition);
        companion.heal(Math.min(4.0F, bestNutrition * 0.5F));
        companion.playSound(SoundEvents.GENERIC_EAT.value(), 0.8F, 1.0F);
        eatCooldownTicks = EAT_COOLDOWN_TICKS;
        return true;
    }

    private void avoidImmediateHazard(ServerLevel level) {
        BlockPos feet = companion.blockPosition();
        if (isHazardBlock(level, feet) || companion.isOnFire()) {
            Vec3 away = findSafeStepAway(level, feet);
            if (away != null) {
                companion.getNavigation().moveTo(away.x, away.y, away.z, 1.3);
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

    public static boolean isHazardBlock(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.getFluidState().is(Fluids.LAVA) || state.getFluidState().is(Fluids.FLOWING_LAVA)) {
            return true;
        }
        return state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE) || state.is(Blocks.MAGMA_BLOCK);
    }
}
