package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 0-token Java ranching goal: feeds nearby animals to breed them or shears woolly sheep.
 */
public final class CompanionRanchGoal extends Goal {
    private static final double SEARCH_RADIUS = 18.0;
    private static final double INTERACT_REACH_SQ = 10.24; // 3.2 blocks

    public enum Operation {
        BREED,
        SHEAR
    }

    public record RanchTask(Operation operation, String animalFilter, int maxActions) {
    }

    private final CompanionEntity companion;
    private Animal targetAnimal;
    private int navCooldown = 0;
    private int timeoutTicks = 0;
    private int completedActions = 0;

    public CompanionRanchGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return companion.getMode() == CompanionMode.RANCH && companion.getRanchTask() != null;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        targetAnimal = null;
        navCooldown = 0;
        timeoutTicks = 0;
        completedActions = 0;
    }

    @Override
    public void stop() {
        targetAnimal = null;
        navCooldown = 0;
        timeoutTicks = 0;
        completedActions = 0;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        RanchTask task = companion.getRanchTask();
        if (task == null) {
            finish("");
            return;
        }
        if (completedActions >= Math.max(1, task.maxActions())) {
            finishDone(task);
            return;
        }
        if (navCooldown > 0) {
            navCooldown--;
        }
        timeoutTicks++;
        if (timeoutTicks > 600) {
            finishDone(task);
            return;
        }

        if (task.operation() == Operation.SHEAR) {
            tickShear(level, task);
        } else {
            tickBreed(level, task);
        }
    }

    private void tickShear(ServerLevel level, RanchTask task) {
        if (!equipShears()) {
            finish("no shears in my bag.");
            return;
        }
        if (targetAnimal == null || !targetAnimal.isAlive()
                || !(targetAnimal instanceof Sheep sheep) || !sheep.readyForShearing()) {
            targetAnimal = findNearestShearableSheep(level);
            if (targetAnimal == null) {
                if (completedActions > 0) {
                    finishDone(task);
                } else {
                    finish("no woolly sheep nearby.");
                }
                return;
            }
        }
        companion.getLookControl().setLookAt(targetAnimal, 30.0F, 30.0F);
        if (companion.distanceToSqr(targetAnimal) <= INTERACT_REACH_SQ) {
            companion.getNavigation().stop();
            ItemStack shears = companion.getMainHandItem();
            if (targetAnimal instanceof Sheep targetSheep && targetSheep.readyForShearing()) {
                targetSheep.shear(level, SoundSource.NEUTRAL, shears);
                companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
                companion.collectDropsAroundBlock(level, targetSheep.blockPosition(), 3.0);
                completedActions++;
                targetAnimal = null;
            }
        } else if (navCooldown <= 0) {
            companion.getNavigation().moveTo(targetAnimal, 1.15);
            navCooldown = 10;
        }
    }

    private void tickBreed(ServerLevel level, RanchTask task) {
        if (targetAnimal == null || !targetAnimal.isAlive() || !isBreedCandidate(targetAnimal, task.animalFilter())) {
            targetAnimal = findNearestBreedable(level, task.animalFilter());
            if (targetAnimal == null) {
                if (completedActions > 0) {
                    finishDone(task);
                } else {
                    finish("no breedable animals (or matching feed) nearby.");
                }
                return;
            }
        }
        companion.getLookControl().setLookAt(targetAnimal, 30.0F, 30.0F);
        if (companion.distanceToSqr(targetAnimal) <= INTERACT_REACH_SQ) {
            companion.getNavigation().stop();
            if (consumeFoodForAnimal(targetAnimal)) {
                targetAnimal.setInLove(null);
                companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
                companion.playSound(SoundEvents.GENERIC_EAT.value(), 0.7F, 1.2F);
                level.sendParticles(
                        ParticleTypes.HEART,
                        targetAnimal.getX(), targetAnimal.getY() + 0.8, targetAnimal.getZ(),
                        5, 0.3, 0.3, 0.3, 0.02
                );
                completedActions++;
                targetAnimal = null;
            } else {
                targetAnimal = findNearestBreedable(level, task.animalFilter());
                if (targetAnimal == null) {
                    finish("out of animal feed.");
                }
            }
        } else if (navCooldown <= 0) {
            companion.getNavigation().moveTo(targetAnimal, 1.15);
            navCooldown = 10;
        }
    }

    private Sheep findNearestShearableSheep(ServerLevel level) {
        List<Sheep> sheepList = level.getEntitiesOfClass(
                Sheep.class,
                companion.getBoundingBox().inflate(SEARCH_RADIUS, 5.0, SEARCH_RADIUS),
                s -> s.isAlive() && s.readyForShearing()
        );
        return sheepList.stream()
                .min(Comparator.comparingDouble(companion::distanceToSqr))
                .orElse(null);
    }

    private Animal findNearestBreedable(ServerLevel level, String filter) {
        List<Animal> animals = level.getEntitiesOfClass(
                Animal.class,
                companion.getBoundingBox().inflate(SEARCH_RADIUS, 5.0, SEARCH_RADIUS),
                a -> isBreedCandidate(a, filter) && hasFoodForAnimal(a)
        );
        return animals.stream()
                .min(Comparator.comparingDouble(companion::distanceToSqr))
                .orElse(null);
    }

    private boolean isBreedCandidate(Animal animal, String filter) {
        if (animal == null || !animal.isAlive() || animal.isBaby() || !animal.canFallInLove() || animal.isInLove()) {
            return false;
        }
        String normFilter = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
        if (normFilter.isEmpty() || "all".equals(normFilter) || "animal".equals(normFilter) || "animals".equals(normFilter)) {
            return true;
        }
        String singular = normFilter.endsWith("s") && !normFilter.equals("sheep")
                ? normFilter.substring(0, normFilter.length() - 1)
                : normFilter;
        String typePath = BuiltInRegistries.ENTITY_TYPE.getKey(animal.getType()).getPath().toLowerCase(Locale.ROOT);
        return typePath.contains(singular);
    }

    private boolean hasFoodForAnimal(Animal animal) {
        if (animal.isFood(companion.getMainHandItem())) {
            return true;
        }
        SimpleContainer bag = companion.getBackpack().getContainer();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && animal.isFood(s)) {
                return true;
            }
        }
        return false;
    }

    private boolean consumeFoodForAnimal(Animal animal) {
        ItemStack main = companion.getMainHandItem();
        if (!main.isEmpty() && animal.isFood(main)) {
            main.shrink(1);
            if (main.isEmpty()) {
                companion.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            }
            return true;
        }
        SimpleContainer bag = companion.getBackpack().getContainer();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            ItemStack s = bag.getItem(i);
            if (!s.isEmpty() && animal.isFood(s)) {
                bag.removeItem(i, 1);
                companion.syncClientInventorySummary();
                return true;
            }
        }
        return false;
    }

    private boolean equipShears() {
        if (companion.getMainHandItem().is(Items.SHEARS)) {
            return true;
        }
        SimpleContainer bag = companion.getBackpack().getContainer();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            if (bag.getItem(i).is(Items.SHEARS)) {
                ItemStack chosen = bag.removeItem(i, 1);
                ItemStack prev = companion.getMainHandItem();
                if (!prev.isEmpty()) {
                    companion.getBackpack().addItem(prev);
                }
                companion.setItemSlot(EquipmentSlot.MAINHAND, chosen);
                return true;
            }
        }
        return false;
    }

    private void finishDone(RanchTask task) {
        String verb = task.operation() == Operation.SHEAR ? "sheared" : "fed";
        companion.recordActionResult(verb + " " + completedActions);
        finish(completedActions > 0 ? verb + " " + completedActions + "." : "");
    }

    private void finish(String chatMsg) {
        if (chatMsg != null && !chatMsg.isBlank()) {
            companion.sayInChat(chatMsg);
        }
        companion.clearRanchTask();
        companion.setMode(companion.isAutoProgress() ? CompanionMode.ROAM : CompanionMode.STAY);
        companion.notifyStatusChanged();
    }
}
