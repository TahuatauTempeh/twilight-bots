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
 * Lightweight 0-token autonomous survival routine for companions in ROAM / HUNT mode:
 * - Auto-crafts missing starter tools (sword/axe/pickaxe) from backpack materials
 * - Auto-equips best armor, shield, and weapons
 * - Hunts nearby passive food animals when hungry with 0 food (or when explicitly in HUNT mode)
 * - Occasionally gathers starter wood (4 logs) when lacking basic tools
 */
public final class AutonomousRoutineGoal extends Goal {
    private static final int CHECK_INTERVAL_TICKS = 60;          // check once every 3s (0% lag!)
    private static final long AUTO_WOOD_COOLDOWN_MS = 120_000L;  // at most once per 2 min
    private static final double HUNT_RANGE = 16.0;
    private static final double ATTACK_REACH_SQ = 7.5;

    private final CompanionEntity companion;
    private int checkTimer = 0;
    private int attackCooldown = 0;
    private int navCooldown = 0;
    private long lastAutoWoodMs = 0L;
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
            huntTarget = findNearestFoodAnimal(level);
            return huntTarget != null;
        }
        if (mode != CompanionMode.ROAM) {
            return false;
        }

        checkTimer++;
        if (checkTimer < CHECK_INTERVAL_TICKS) {
            return false;
        }
        checkTimer = 0;

        // 1. Auto-craft starter tools & equip best gear from backpack (0 movement needed)
        List<String> crafted = BasicCrafter.autoCraftMissingBasics(companion);
        int equipped = EquipmentSelector.equipBestGear(companion);
        if (!crafted.isEmpty() || equipped > 0) {
            companion.notifyStatusChanged();
        }

        // 2. If hungry and out of food, hunt a nearby passive animal
        if (companion.getHunger() <= SurvivalReflexController.AUTO_EAT_HUNGER_THRESHOLD
                && !hasAnyFoodInBackpack(companion)) {
            huntTarget = findNearestFoodAnimal(level);
            if (huntTarget != null) {
                return true;
            }
        }

        // 3. If missing basic tools and low on logs, gather 4 starter logs autonomously
        boolean hasAnyTool = BasicCrafter.hasAnyItemMatching(companion, "_sword")
                || BasicCrafter.hasAnyItemMatching(companion, "_axe")
                || BasicCrafter.hasAnyItemMatching(companion, "_pickaxe");
        long now = System.currentTimeMillis();
        if (!hasAnyTool && BasicCrafter.countMatching(companion, "_log") < 4
                && (now - lastAutoWoodMs) >= AUTO_WOOD_COOLDOWN_MS) {
            lastAutoWoodMs = now;
            companion.startGatherTask("log", 4);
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

    private Animal findNearestFoodAnimal(ServerLevel level) {
        List<Animal> animals = level.getEntitiesOfClass(
                Animal.class,
                companion.getBoundingBox().inflate(HUNT_RANGE, 5.0, HUNT_RANGE),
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
