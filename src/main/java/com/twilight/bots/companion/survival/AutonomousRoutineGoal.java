package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * Chill 0-token background routine for companions:
 * - Does NOT unpromptedly chop trees or craft tools on spawn (waits for the player to ask!)
 * - Passively equips better gear if already in backpack
 * - Hunts nearby passive animals when explicitly commanded (`hunt`), or only when genuinely
 *   starving (hunger <= 8) with zero food in backpack
 */
public final class AutonomousRoutineGoal extends Goal {
    private static final int CHECK_INTERVAL_TICKS = 60; // check once every 3s (0% lag)
    private static final int STARVING_HUNGER_THRESHOLD = 8;
    private static final double HUNT_RANGE = 16.0;
    private static final double ATTACK_REACH_SQ = 7.5;

    private final CompanionEntity companion;
    private int checkTimer = 0;
    private int attackCooldown = 0;
    private int navCooldown = 0;
    private Animal huntTarget;

    public AutonomousRoutineGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return false;
        }
        CompanionMode mode = companion.getMode();
        if (companion.isSitting() || companion.isSleeping()) {
            return false;
        }
        if (mode == CompanionMode.HUNT) {
            if (!companion.onGround()) {
                companion.recordActionResult("hunt FAILED: not grounded");
                companion.setMode(CompanionMode.ROAM);
                return false;
            }
            huntTarget = findNearestFoodAnimal(level, companion, HUNT_RANGE);
            if (huntTarget == null) {
                companion.recordActionResult("hunt FAILED: no animals nearby");
                companion.setMode(CompanionMode.ROAM);
                return false;
            }
            return true;
        }
        if (mode != CompanionMode.ROAM) {
            return false;
        }

        checkTimer++;
        if (checkTimer < CHECK_INTERVAL_TICKS) {
            return false;
        }
        checkTimer = 0;

        // Passively equip any better armor/weapon already in backpack
        if (EquipmentSelector.equipBestGear(companion) > 0) {
            companion.notifyStatusChanged();
        }

        // Only hunt autonomously if genuinely starving with zero food and grounded
        if (companion.onGround() && companion.getHunger() <= STARVING_HUNGER_THRESHOLD && !hasAnyFoodInBackpack(companion)) {
            huntTarget = findNearestFoodAnimal(level, companion, HUNT_RANGE);
            return huntTarget != null;
        }
        return false;
    }

    @Override
    public boolean canContinueToUse() {
        if (huntTarget == null || !huntTarget.isAlive()) {
            return false;
        }
        CompanionMode mode = companion.getMode();
        return (mode == CompanionMode.HUNT || mode == CompanionMode.ROAM)
                && companion.distanceToSqr(huntTarget) <= HUNT_RANGE * HUNT_RANGE * 2.0;
    }

    @Override
    public void stop() {
        huntTarget = null;
        if (companion.getMode() == CompanionMode.HUNT) {
            companion.setMode(CompanionMode.ROAM);
        }
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level) || huntTarget == null || !huntTarget.isAlive()) {
            return;
        }
        if (attackCooldown > 0) attackCooldown--;
        if (navCooldown > 0) navCooldown--;

        EquipmentSelector.equipBestWeapon(companion);
        companion.getLookControl().setLookAt(huntTarget, 30.0F, 30.0F);
        double distSq = companion.distanceToSqr(huntTarget);

        if (distSq <= ATTACK_REACH_SQ) {
            companion.getNavigation().stop();
            if (attackCooldown <= 0) {
                companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
                companion.doHurtTarget(level, huntTarget);
                attackCooldown = 16;
            }
        } else if (navCooldown <= 0) {
            companion.getNavigation().moveTo(huntTarget, 1.15);
            navCooldown = 10;
        }
    }

    public static Animal findNearestFoodAnimal(ServerLevel level, CompanionEntity companion, double range) {
        if (level == null || companion == null) {
            return null;
        }
        List<Animal> animals = level.getEntitiesOfClass(
                Animal.class,
                companion.getBoundingBox().inflate(range, 5.0, range),
                animal -> animal.isAlive() && !animal.isBaby()
        );
        return animals.stream()
                .min(Comparator.comparingDouble(companion::distanceToSqr))
                .orElse(null);
    }

    private static boolean hasAnyFoodInBackpack(CompanionEntity companion) {
        SimpleContainer container = companion.getBackpack().getContainer();
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.has(DataComponents.FOOD)) {
                return true;
            }
        }
        return false;
    }
}
