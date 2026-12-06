package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * High-priority 0-token survival goal handling:
 * 1. Fleeing nearby hostile mobs when critically low HP
 * 2. Self-defense, GUARD mode, and explicit ATTACK mode against hostile mobs
 * 3. Sleeping in a nearby bed at night (explicit SLEEP mode or autonomous night rest)
 */
public final class CompanionSurvivalGoal extends Goal {
    private static final double SELF_DEFENSE_RANGE = 6.5;
    private static final double GUARD_RANGE = 14.0;
    private static final double ATTACK_REACH_SQ = 7.5;
    private static final int ATTACK_COOLDOWN_TICKS = 16;
    private static final int BED_SEARCH_RADIUS = 12;

    private final CompanionEntity companion;
    private LivingEntity activeHostile;
    private BlockPos targetBedPos;
    private int attackCooldown = 0;
    private int navCooldown = 0;

    public CompanionSurvivalGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return false;
        }
        if (companion.isSleeping()) {
            return true;
        }

        CompanionMode mode = companion.getMode();
        if (mode == CompanionMode.SLEEP) {
            targetBedPos = findNearestBed(level, companion.blockPosition());
            return targetBedPos != null;
        }

        double scanRange = (mode == CompanionMode.GUARD || mode == CompanionMode.ATTACK)
                ? GUARD_RANGE
                : SELF_DEFENSE_RANGE;
        activeHostile = findThreat(level, scanRange);
        if (activeHostile != null) {
            return true;
        }

        // Autonomous bed rest at night when roaming safely near a bed
        if (mode == CompanionMode.ROAM && level.isDarkOutside() && !companion.isSitting()) {
            targetBedPos = findNearestBed(level, companion.blockPosition());
            return targetBedPos != null;
        }

        return false;
    }

    @Override
    public boolean canContinueToUse() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return false;
        }
        if (companion.isSleeping()) {
            return level.isDarkOutside() && companion.getMode() != CompanionMode.FOLLOW && companion.getMode() != CompanionMode.MINE;
        }
        if (activeHostile != null && activeHostile.isAlive() && companion.distanceToSqr(activeHostile) <= GUARD_RANGE * GUARD_RANGE) {
            return true;
        }
        return targetBedPos != null && level.isDarkOutside() && (companion.getMode() == CompanionMode.SLEEP || companion.getMode() == CompanionMode.ROAM);
    }

    @Override
    public void stop() {
        activeHostile = null;
        targetBedPos = null;
        if (companion.isSleeping()) {
            companion.stopSleeping();
        }
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        if (attackCooldown > 0) {
            attackCooldown--;
        }
        if (navCooldown > 0) {
            navCooldown--;
        }

        if (companion.isSleeping()) {
            if (!level.isDarkOutside()) {
                companion.stopSleeping();
                if (companion.getMode() == CompanionMode.SLEEP) {
                    companion.setMode(CompanionMode.ROAM);
                }
            }
            return;
        }

        if (activeHostile != null && activeHostile.isAlive()) {
            if (companion.getHealth() <= SurvivalReflexController.LOW_HEALTH_THRESHOLD) {
                tickFlee(activeHostile);
            } else {
                tickFight(level, activeHostile);
            }
            return;
        }

        if (targetBedPos != null) {
            tickWalkToBed(level, targetBedPos);
        }
    }

    private void tickFlee(LivingEntity threat) {
        if (navCooldown <= 0) {
            Vec3 away = DefaultRandomPos.getPosAway(companion, 12, 5, threat.position());
            if (away != null) {
                companion.getNavigation().moveTo(away.x, away.y, away.z, 1.3);
            }
            navCooldown = 12;
        }
    }

    private void tickFight(ServerLevel level, LivingEntity target) {
        EquipmentSelector.equipBestWeapon(companion);
        companion.getLookControl().setLookAt(target, 30.0F, 30.0F);
        double distSq = companion.distanceToSqr(target);

        if (distSq <= ATTACK_REACH_SQ) {
            companion.getNavigation().stop();
            if (attackCooldown <= 0) {
                companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
                companion.doHurtTarget(level, target);
                attackCooldown = ATTACK_COOLDOWN_TICKS;
            }
        } else if (navCooldown <= 0) {
            companion.getNavigation().moveTo(target, 1.2);
            navCooldown = 8;
        }
    }

    private void tickWalkToBed(ServerLevel level, BlockPos bedPos) {
        if (!(level.getBlockState(bedPos).getBlock() instanceof BedBlock)) {
            targetBedPos = null;
            return;
        }
        double distSq = companion.distanceToSqr(Vec3.atCenterOf(bedPos));
        if (distSq <= 4.0) {
            companion.getNavigation().stop();
            companion.startSleeping(bedPos);
        } else if (navCooldown <= 0) {
            companion.getNavigation().moveTo(bedPos.getX() + 0.5, bedPos.getY(), bedPos.getZ() + 0.5, 1.0);
            navCooldown = 15;
        }
    }

    private LivingEntity findThreat(ServerLevel level, double range) {
        LivingEntity lastHurtBy = companion.getLastHurtByMob();
        // NEVER retaliate against players or other companions (zero friendly fire!)
        if (lastHurtBy instanceof Monster && lastHurtBy.isAlive()
                && companion.distanceToSqr(lastHurtBy) <= range * range) {
            return lastHurtBy;
        }

        String filter = companion.getAttackTargetFilter();
        List<Monster> monsters = level.getEntitiesOfClass(
                Monster.class,
                companion.getBoundingBox().inflate(range, 6.0, range),
                monster -> monster.isAlive() && matchesMobFilter(monster, filter)
        );
        return monsters.stream()
                .min(Comparator.comparingDouble(companion::distanceToSqr))
                .orElse(null);
    }

    private static boolean matchesMobFilter(LivingEntity entity, String filter) {
        if (filter == null || filter.isBlank()) {
            return true;
        }
        String typePath = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath().toLowerCase();
        return typePath.contains(filter.trim().toLowerCase());
    }

    private static BlockPos findNearestBed(ServerLevel level, BlockPos center) {
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int dx = -BED_SEARCH_RADIUS; dx <= BED_SEARCH_RADIUS; dx++) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dz = -BED_SEARCH_RADIUS; dz <= BED_SEARCH_RADIUS; dz++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (level.getBlockState(pos).getBlock() instanceof BedBlock) {
                        double distSq = pos.distSqr(center);
                        if (distSq < bestDistSq) {
                            bestDistSq = distSq;
                            best = pos;
                        }
                    }
                }
            }
        }
        return best;
    }
}
