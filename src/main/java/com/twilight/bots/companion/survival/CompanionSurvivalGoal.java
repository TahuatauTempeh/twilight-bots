package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.monster.zombie.ZombifiedPiglin;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.AABB;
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
    private static final double GUARD_RANGE = 16.0;
    private static final double ATTACK_REACH_SQ = 7.5;
    private static final double RANGED_MAX_DIST_SQ = 324.0; // 18 blocks
    private static final double RANGED_MIN_DIST_SQ = 20.25; // 4.5 blocks
    private static final int ATTACK_COOLDOWN_TICKS = 16;
    private static final int RANGED_COOLDOWN_TICKS = 26;
    private static final int BED_SEARCH_RADIUS = 12;

    private final CompanionEntity companion;
    private LivingEntity activeHostile;
    private BlockPos targetBedPos;
    private int attackCooldown = 0;
    private int navCooldown = 0;
    private int shieldHoldTicks = 0;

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
        boolean explicitCombat = (mode == CompanionMode.GUARD || mode == CompanionMode.ATTACK);
        boolean shouldCheckMobs = explicitCombat
                || companion.getBehaviors().isSelfDefense()
                || companion.getBehaviors().isCowardice();

        // Catch-up pause (Mindcraft followPlayer): skip non-lethal combat when >20b behind player
        if (!explicitCombat && (mode == CompanionMode.FOLLOW || mode == CompanionMode.COME)
                && isFarBehindTargetPlayer(level, 20.0)) {
            shouldCheckMobs = false;
        }

        if (shouldCheckMobs) {
            activeHostile = findThreat(level, scanRange, explicitCombat);
            if (activeHostile != null) {
                return true;
            }
        }

        // Autonomous bed rest at night or thunderstorm when roaming safely near an unoccupied bed
        if (mode == CompanionMode.ROAM && companion.getBehaviors().isAutoSleep()
                && canSleepNow(level) && !companion.isSitting()) {
            targetBedPos = findNearestBed(level, companion.blockPosition());
            return targetBedPos != null && isBedSafeFromMonsters(level, targetBedPos);
        }

        return false;
    }

    @Override
    public boolean canContinueToUse() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return false;
        }
        if (companion.isSleeping()) {
            return canSleepNow(level) && companion.getMode() != CompanionMode.FOLLOW && companion.getMode() != CompanionMode.MINE;
        }
        if (activeHostile != null && activeHostile.isAlive() && companion.distanceToSqr(activeHostile) <= GUARD_RANGE * GUARD_RANGE) {
            return true;
        }
        return targetBedPos != null && canSleepNow(level) && (companion.getMode() == CompanionMode.SLEEP || companion.getMode() == CompanionMode.ROAM);
    }

    @Override
    public void stop() {
        activeHostile = null;
        targetBedPos = null;
        if (companion.isSleeping()) {
            companion.stopSleeping();
        }
        if (companion.isUsingItem() && companion.getUsedItemHand() == InteractionHand.OFF_HAND) {
            companion.stopUsingItem();
        }
        shieldHoldTicks = 0;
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
            if (!canSleepNow(level)) {
                companion.stopSleeping();
                if (companion.getMode() == CompanionMode.SLEEP) {
                    companion.setMode(CompanionMode.ROAM);
                }
            }
            return;
        }

        if (activeHostile != null && activeHostile.isAlive()) {
            boolean cowardiceMode = companion.getBehaviors().isCowardice()
                    && companion.getMode() != CompanionMode.ATTACK;
            if (cowardiceMode || companion.getHealth() <= SurvivalReflexController.LOW_HEALTH_THRESHOLD) {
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
        companion.getLookControl().setLookAt(target, 30.0F, 30.0F);
        double distSq = companion.distanceToSqr(target);

        boolean hasShield = companion.getOffhandItem().is(Items.SHIELD);
        boolean shouldRaiseShield = hasShield && (
                (target instanceof Creeper && distSq < 36.0)
                || ((target instanceof AbstractSkeleton || target instanceof Pillager) && distSq > ATTACK_REACH_SQ)
                || (attackCooldown > 4 && distSq <= ATTACK_REACH_SQ * 2.0)
        );
        if (shouldRaiseShield) {
            if (!companion.isUsingItem()) {
                companion.startUsingItem(InteractionHand.OFF_HAND);
            }
            shieldHoldTicks = 10;
        } else if (shieldHoldTicks > 0) {
            shieldHoldTicks--;
            if (shieldHoldTicks == 0 && companion.isUsingItem() && companion.getUsedItemHand() == InteractionHand.OFF_HAND) {
                companion.stopUsingItem();
            }
        }

        boolean hasRangedAmmo = EquipmentSelector.hasRangedWeaponWithAmmo(companion);
        boolean hasMelee = EquipmentSelector.hasMeleeWeapon(companion);
        boolean useRanged = hasRangedAmmo && (distSq > RANGED_MIN_DIST_SQ || !hasMelee);

        if (useRanged) {
            if (companion.isUsingItem() && companion.getUsedItemHand() == InteractionHand.OFF_HAND) {
                companion.stopUsingItem();
            }
            EquipmentSelector.equipBestRangedWeapon(companion);
            boolean canSee = companion.getSensing().hasLineOfSight(target);
            if (distSq <= RANGED_MAX_DIST_SQ && canSee) {
                boolean tooClose = (target instanceof Creeper && distSq < 36.0) || (distSq < 16.0 && !hasMelee);
                if (tooClose && navCooldown <= 0) {
                    Vec3 away = DefaultRandomPos.getPosAway(companion, 8, 3, target.position());
                    if (away != null) {
                        companion.getNavigation().moveTo(away.x, away.y, away.z, 1.2);
                    }
                    navCooldown = 12;
                } else if (!tooClose) {
                    companion.getNavigation().stop();
                }
                if (attackCooldown <= 0) {
                    shootArrowAtTarget(level, target);
                    attackCooldown = RANGED_COOLDOWN_TICKS;
                }
            } else if (navCooldown <= 0) {
                companion.getNavigation().moveTo(target, 1.15);
                navCooldown = 10;
            }
            return;
        }

        // Creeper safety kiting: never hug a swelling creeper in melee!
        if (target instanceof Creeper && distSq < 16.0) {
            tickFlee(target);
            companion.recordReflex("kited creeper");
            return;
        }

        if (hasMelee) {
            EquipmentSelector.equipBestMeleeWeapon(companion);
        } else {
            EquipmentSelector.equipBestWeapon(companion);
        }

        if (distSq <= ATTACK_REACH_SQ) {
            companion.getNavigation().stop();
            if (attackCooldown <= 0) {
                if (companion.isUsingItem() && companion.getUsedItemHand() == InteractionHand.OFF_HAND) {
                    companion.stopUsingItem();
                }
                companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
                companion.doHurtTarget(level, target);
                companion.recordReflex("fought " + BuiltInRegistries.ENTITY_TYPE.getKey(target.getType()).getPath());
                attackCooldown = ATTACK_COOLDOWN_TICKS;
            }
        } else if (navCooldown <= 0) {
            companion.getNavigation().moveTo(target, 1.2);
            navCooldown = 8;
        }
    }

    private void shootArrowAtTarget(ServerLevel level, LivingEntity target) {
        ItemStack arrowStack = EquipmentSelector.consumeOneArrow(companion);
        if (arrowStack.isEmpty()) {
            return;
        }
        ItemStack weapon = companion.getMainHandItem();
        AbstractArrow arrow = ProjectileUtil.getMobArrow(companion, arrowStack, 1.0F, weapon);
        double dx = target.getX() - companion.getX();
        double dy = target.getY(0.35) - arrow.getY();
        double dz = target.getZ() - companion.getZ();
        double horizDist = Math.sqrt(dx * dx + dz * dz);
        arrow.shoot(dx, dy + horizDist * 0.2, dz, 1.65F, 4.0F);
        level.addFreshEntity(arrow);
        companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        boolean isCrossbow = weapon.getItem().toString().toLowerCase().contains("crossbow");
        companion.playSound(
                isCrossbow ? SoundEvents.CROSSBOW_SHOOT : SoundEvents.ARROW_SHOOT,
                1.0F,
                1.0F / (companion.getRandom().nextFloat() * 0.4F + 0.8F)
        );
        companion.notifyStatusChanged();
    }

    private void tickWalkToBed(ServerLevel level, BlockPos bedPos) {
        BlockState state = level.getBlockState(bedPos);
        if (!(state.getBlock() instanceof BedBlock) || state.getValue(AbstractBedBlock.OCCUPIED)) {
            targetBedPos = null;
            return;
        }
        if (!isBedSafeFromMonsters(level, bedPos)) {
            if (companion.getMode() == CompanionMode.SLEEP) {
                companion.sayInChat("can't sleep, monsters nearby.");
                companion.setMode(CompanionMode.ROAM);
            }
            targetBedPos = null;
            return;
        }
        Vec3 bedCenter = Vec3.atCenterOf(bedPos);
        companion.getLookControl().setLookAt(bedCenter.x, bedCenter.y, bedCenter.z);
        double distSq = companion.distanceToSqr(bedCenter);
        if (distSq <= 5.0) {
            companion.getNavigation().stop();
            companion.startSleeping(bedPos);
        } else if (navCooldown <= 0) {
            companion.getNavigation().moveTo(bedPos.getX() + 0.5, bedPos.getY(), bedPos.getZ() + 0.5, 1.0);
            navCooldown = 15;
        }
    }

    private static boolean canSleepNow(ServerLevel level) {
        return level.isDarkOutside() || level.isThundering();
    }

    private static boolean isBedSafeFromMonsters(ServerLevel level, BlockPos headPos) {
        AABB monsterBox = new AABB(
                headPos.getX() - 8.0, headPos.getY() - 5.0, headPos.getZ() - 8.0,
                headPos.getX() + 8.0, headPos.getY() + 5.0, headPos.getZ() + 8.0
        );
        return level.getEntitiesOfClass(Monster.class, monsterBox, LivingEntity::isAlive).isEmpty();
    }

    private LivingEntity findThreat(ServerLevel level, double range, boolean explicitCombat) {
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
                monster -> monster.isAlive()
                        && matchesMobFilter(monster, filter)
                        // Never provoke neutral Endermen or peaceful Nether Piglins unless explicitly ordered!
                        && (explicitCombat || (!isEnderman(monster) && !isPeacefulNetherMob(monster)))
        );
        return monsters.stream()
                .min(Comparator.comparingDouble(companion::distanceToSqr))
                .orElse(null);
    }

    private static boolean isPeacefulNetherMob(Monster monster) {
        if (monster instanceof ZombifiedPiglin zp) {
            return zp.getTarget() == null;
        }
        if (monster instanceof Piglin piglin) {
            return piglin.getTarget() == null;
        }
        return false;
    }

    private boolean isFarBehindTargetPlayer(ServerLevel level, double threshold) {
        String targetName = companion.getTargetPlayerName();
        if (targetName == null || targetName.isBlank()) {
            targetName = companion.getOwnerName();
        }
        if (targetName == null || targetName.isBlank()) {
            return false;
        }
        for (var player : level.players()) {
            if (player.getName().getString().equalsIgnoreCase(targetName)) {
                return companion.distanceToSqr(player) > threshold * threshold;
            }
        }
        return false;
    }

    private static boolean isEnderman(LivingEntity entity) {
        return "enderman".equals(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath().toLowerCase());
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
                    BlockState state = level.getBlockState(pos);
                    if (state.getBlock() instanceof BedBlock && !state.getValue(AbstractBedBlock.OCCUPIED)) {
                        // Resolve bed HEAD block (vanilla sleep requires head half!)
                        BlockPos headPos = state.getValue(AbstractBedBlock.PART) == BedPart.HEAD
                                ? pos
                                : pos.relative(AbstractBedBlock.getConnectedDirection(state));
                        BlockState headState = level.getBlockState(headPos);
                        if (headState.getBlock() instanceof BedBlock && !headState.getValue(AbstractBedBlock.OCCUPIED)) {
                            double distSq = headPos.distSqr(center);
                            if (distSq < bestDistSq) {
                                bestDistSq = distSq;
                                best = headPos.immutable();
                            }
                        }
                    }
                }
            }
        }
        return best;
    }
}
