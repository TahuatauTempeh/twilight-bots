package com.twilight.bots.companion;

import com.twilight.bots.companion.survival.MovementAssist;
import com.twilight.bots.companion.survival.PathObstacleBreaker;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * Clean OOP AI goal controlling a CompanionEntity's movement and look behavior
 * across ROAM, FOLLOW, COME, RECOVER, STAY, SIT, and IDLE modes with smooth hysteresis
 * (no pacing jitter) and automatic jump-place recovery when stuck in pits.
 */
public final class CompanionActionGoal extends Goal {
    private static final double WALK_SPEED = 1.05;
    private static final double SPRINT_SPEED = 1.42;
    private static final double SPRINT_START_DIST_SQ = 64.0;   // sprint catch-up when > 8 blocks behind
    private static final double FOLLOW_START_DIST_SQ = 12.25;  // start moving cleanly once > 3.5 blocks away
    private static final double FOLLOW_STOP_DIST_SQ = 6.25;    // settle comfortably at 2.5 blocks
    private static final double TELEPORT_DIST_SQ = 1600.0;     // 40 blocks

    private final CompanionEntity companion;
    private final PathObstacleBreaker obstacleBreaker = new PathObstacleBreaker();
    private int recalcCooldownTicks = 0;
    private int roamPauseTicks = 60;
    private int stuckTicks = 0;
    private boolean activelyFollowing = false;
    private Vec3 lastProgressPos;

    public CompanionActionGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        CompanionMode mode = companion.getMode();
        return mode != CompanionMode.MINE
                && mode != CompanionMode.HUNT
                && mode != CompanionMode.CRAFT
                && mode != CompanionMode.CHEST
                && mode != CompanionMode.SMELT
                && mode != CompanionMode.DIG
                && mode != CompanionMode.FARM
                && mode != CompanionMode.BUILD
                && mode != CompanionMode.RANCH
                && mode != CompanionMode.FISH;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void stop() {
        if (companion.level() instanceof ServerLevel level) {
            obstacleBreaker.reset(level, companion);
        }
        activelyFollowing = false;
        stuckTicks = 0;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel serverLevel)) {
            return;
        }

        if (recalcCooldownTicks > 0) {
            recalcCooldownTicks--;
        }

        handleLookTarget(serverLevel);

        CompanionMode mode = companion.getMode();
        if (companion.isSitting() || mode == CompanionMode.SIT || mode == CompanionMode.STAY || mode == CompanionMode.IDLE) {
            obstacleBreaker.reset(serverLevel, companion);
            activelyFollowing = false;
            stuckTicks = 0;
            companion.setSprinting(false);
            companion.getNavigation().stop();
            return;
        }

        switch (mode) {
            case FOLLOW, GUARD -> tickFollowPlayer(serverLevel, false);
            case COME -> tickFollowPlayer(serverLevel, true);
            case ROAM -> tickRoam(serverLevel);
            case RECOVER -> tickRecover(serverLevel);
            case GOTO -> tickGoto(serverLevel);
            default -> companion.getNavigation().stop();
        }
    }

    private void handleLookTarget(ServerLevel level) {
        String lookTargetName = companion.getLookTargetName();
        if (lookTargetName == null || lookTargetName.isBlank()) {
            return;
        }
        ServerPlayer player = findPlayerByName(level, lookTargetName);
        if (player != null && companion.distanceToSqr(player) <= 256.0) {
            companion.getLookControl().setLookAt(player, 30.0F, 30.0F);
        }
    }

    private void tickFollowPlayer(ServerLevel level, boolean stopOnArrival) {
        ServerPlayer target = resolveTargetPlayer(level);
        if (target == null || target.isSpectator()) {
            activelyFollowing = false;
            companion.getNavigation().stop();
            return;
        }

        // Ride along in player's boat across rivers/oceans, or hop out when player leaves the boat
        if (!stopOnArrival && target.getVehicle() instanceof AbstractBoat boat && boat.isAlive()) {
            if (companion.getVehicle() == boat) {
                companion.setSprinting(false);
                companion.getNavigation().stop();
                companion.getLookControl().setLookAt(target, 20.0F, 20.0F);
                return;
            }
            if (!companion.isPassenger() && boat.getPassengers().size() < 2
                    && companion.distanceToSqr(boat) <= 144.0) {
                companion.getLookControl().setLookAt(boat, 30.0F, 30.0F);
                if (companion.distanceToSqr(boat) <= 12.25) {
                    if (companion.startRiding(boat)) {
                        companion.getNavigation().stop();
                        companion.recordReflex("boarded boat");
                        return;
                    }
                } else if (recalcCooldownTicks <= 0) {
                    companion.getNavigation().moveTo(boat, SPRINT_SPEED);
                    recalcCooldownTicks = 8;
                }
                return;
            }
        } else if (companion.isPassenger()
                && target.getVehicle() != companion.getVehicle()
                && companion.distanceToSqr(target) > 16.0) {
            companion.stopRiding();
        }

        companion.getLookControl().setLookAt(target, 30.0F, 30.0F);
        double distSq = companion.distanceToSqr(target);

        if (distSq <= FOLLOW_STOP_DIST_SQ) {
            activelyFollowing = false;
            stuckTicks = 0;
            companion.setSprinting(false);
            companion.getNavigation().stop();
            if (stopOnArrival) {
                companion.setMode(CompanionMode.STAY);
            }
            return;
        }

        if (!stopOnArrival && distSq >= TELEPORT_DIST_SQ) {
            BlockPos safePos = target.blockPosition().offset(1, 0, 1);
            companion.teleportTo(safePos.getX() + 0.5, safePos.getY(), safePos.getZ() + 0.5);
            companion.setSprinting(false);
            companion.getNavigation().stop();
            activelyFollowing = false;
            stuckTicks = 0;
            return;
        }

        // Hysteresis prevents pacing forward/backward when hovering near stop distance
        if (!stopOnArrival && !activelyFollowing && distSq < FOLLOW_START_DIST_SQ) {
            companion.setSprinting(false);
            return;
        }
        activelyFollowing = true;

        if (obstacleBreaker.isBreaking() && obstacleBreaker.tickBreakIfBlocked(level, companion, target.blockPosition())) {
            stuckTicks = 0;
            lastProgressPos = companion.position();
            return;
        }

        boolean shouldSprint = distSq > SPRINT_START_DIST_SQ && !companion.isInWater();
        companion.setSprinting(shouldSprint);

        if (recalcCooldownTicks <= 0) {
            double speed = shouldSprint ? SPRINT_SPEED : WALK_SPEED;
            companion.getNavigation().moveTo(target, speed);
            recalcCooldownTicks = 12;
        }

        checkAndRecoverIfStuck(level, target.blockPosition());
    }

    private void tickRecover(ServerLevel level) {
        BlockPos deathPos = companion.getLastDeathPos();
        if (deathPos == null) {
            companion.setMode(CompanionMode.STAY);
            return;
        }
        double distSq = companion.distanceToSqr(Vec3.atCenterOf(deathPos));
        if (distSq <= FOLLOW_STOP_DIST_SQ) {
            companion.getNavigation().stop();
            companion.setMode(CompanionMode.STAY);
            stuckTicks = 0;
            return;
        }
        if (obstacleBreaker.isBreaking() && obstacleBreaker.tickBreakIfBlocked(level, companion, deathPos)) {
            stuckTicks = 0;
            lastProgressPos = companion.position();
            return;
        }
        if (recalcCooldownTicks <= 0) {
            companion.getNavigation().moveTo(deathPos.getX() + 0.5, deathPos.getY(), deathPos.getZ() + 0.5, WALK_SPEED);
            recalcCooldownTicks = 14;
        }
        checkAndRecoverIfStuck(level, deathPos);
    }

    private void tickGoto(ServerLevel level) {
        BlockPos dest = companion.getGotoPos();
        if (dest == null) {
            companion.setMode(CompanionMode.STAY);
            return;
        }
        double distSq = companion.distanceToSqr(Vec3.atCenterOf(dest));
        if (distSq <= FOLLOW_STOP_DIST_SQ) {
            companion.setSprinting(false);
            companion.getNavigation().stop();
            String label = companion.getGotoLabel().isBlank()
                    ? (dest.getX() + "," + dest.getY() + "," + dest.getZ())
                    : companion.getGotoLabel();
            companion.recordActionResult("arrived at " + label);
            companion.clearGotoTask();
            companion.setMode(companion.isAutoProgress() ? CompanionMode.ROAM : CompanionMode.STAY);
            stuckTicks = 0;
            return;
        }
        if (obstacleBreaker.isBreaking() && obstacleBreaker.tickBreakIfBlocked(level, companion, dest)) {
            stuckTicks = 0;
            lastProgressPos = companion.position();
            return;
        }
        boolean sprint = distSq > SPRINT_START_DIST_SQ && !companion.isInWater();
        companion.setSprinting(sprint);
        if (recalcCooldownTicks <= 0) {
            companion.getNavigation().moveTo(dest.getX() + 0.5, dest.getY(), dest.getZ() + 0.5,
                    sprint ? SPRINT_SPEED : WALK_SPEED);
            recalcCooldownTicks = 12;
        }
        checkAndRecoverIfStuck(level, dest);
    }

    private void tickRoam(ServerLevel level) {
        companion.setSprinting(false);
        // Mindcraft elbow_room: step back politely if standing directly inside a player's hitbox
        if (tryGiveElbowRoom(level)) {
            return;
        }
        // Mindcraft item_collecting: walk up to 8 blocks to pick up settled drops (age >= 2s)
        if (companion.getBehaviors().isAutoPickup() && !companion.getNavigation().isInProgress()
                && tryWalkToNearbyDrop(level)) {
            return;
        }
        if (companion.getNavigation().isInProgress()) {
            // Stop cleanly if stuck on a ledge while roaming instead of pacing back and forth
            stuckTicks++;
            if (stuckTicks >= 30) {
                Vec3 nowPos = companion.position();
                if (MovementAssist.isStuck(lastProgressPos, nowPos)) {
                    companion.getNavigation().stop();
                    roamPauseTicks = 80 + companion.getRandom().nextInt(80);
                }
                lastProgressPos = nowPos;
                stuckTicks = 0;
            }
            return;
        }
        stuckTicks = 0;

        if (roamPauseTicks > 0) {
            roamPauseTicks--;
            return;
        }

        Vec3 anchor = resolveRoamAnchor(level);
        Vec3 targetPos = DefaultRandomPos.getPosTowards(companion, 9, 2, anchor, Math.PI / 2.0);
        if (targetPos == null) {
            targetPos = DefaultRandomPos.getPos(companion, 7, 2);
        }
        if (targetPos != null
                && companion.position().distanceToSqr(targetPos) >= 9.0
                && isSafeRoamTarget(level, targetPos)) {
            companion.getNavigation().moveTo(targetPos.x, targetPos.y, targetPos.z, 0.82);
            lastProgressPos = companion.position();
            roamPauseTicks = 80 + companion.getRandom().nextInt(100); // chill 4–9s pauses
        } else {
            roamPauseTicks = 60;
        }
    }

    private boolean tryGiveElbowRoom(ServerLevel level) {
        if (recalcCooldownTicks > 0) return false;
        for (ServerPlayer player : level.players()) {
            if (player.isSpectator()) continue;
            if (companion.distanceToSqr(player) < 0.64) { // < 0.8 blocks
                Vec3 away = DefaultRandomPos.getPosAway(companion, 3, 1, player.position());
                if (away != null && isSafeRoamTarget(level, away)) {
                    companion.getNavigation().moveTo(away.x, away.y, away.z, 0.9);
                    recalcCooldownTicks = 25;
                    return true;
                }
            }
        }
        return false;
    }

    private boolean tryWalkToNearbyDrop(ServerLevel level) {
        if (recalcCooldownTicks > 0) return false;
        List<ItemEntity> drops = level.getEntitiesOfClass(
                ItemEntity.class,
                companion.getBoundingBox().inflate(9.0, 3.5, 9.0),
                item -> item.isAlive()
                        && !item.hasPickUpDelay()
                        && item.getAge() >= 20
                        && !item.getItem().isEmpty()
                        && companion.getBackpack().getContainer().canAddItem(item.getItem())
        );
        ItemEntity nearest = drops.stream()
                .min(Comparator.comparingDouble(companion::distanceToSqr))
                .orElse(null);
        if (nearest == null || companion.distanceToSqr(nearest) <= 4.0) {
            return false;
        }
        companion.getNavigation().moveTo(nearest.getX(), nearest.getY(), nearest.getZ(), 1.0);
        recalcCooldownTicks = 20;
        return true;
    }

    private boolean isSafeRoamTarget(ServerLevel level, Vec3 targetPos) {
        BlockPos pos = BlockPos.containing(targetPos);
        // Avoid walking off steep cliffs or into lava/fire while casually roaming
        if (companion.blockPosition().getY() - pos.getY() > 3) {
            return false;
        }
        if (!level.getFluidState(pos).isEmpty() || !level.getFluidState(pos.below()).isEmpty()) {
            return false;
        }
        return !level.getBlockState(pos.below()).isAir();
    }

    private void checkAndRecoverIfStuck(ServerLevel level, BlockPos goalPos) {
        stuckTicks += companion.getNavigation().isDone() ? 2 : 1;
        if (stuckTicks < 20) {
            return;
        }
        stuckTicks = 0;
        Vec3 nowPos = companion.position();
        if (MovementAssist.isStuck(lastProgressPos, nowPos) || companion.getNavigation().isDone()) {
            if (goalPos.getY() > companion.blockPosition().getY()) {
                if (MovementAssist.tryPillarUp(level, companion)) {
                    lastProgressPos = companion.position();
                    return;
                }
            }
            if (obstacleBreaker.tickBreakIfBlocked(level, companion, goalPos)) {
                lastProgressPos = nowPos;
                return;
            }
            companion.triggerJump();
        } else {
            obstacleBreaker.resetProgressCounter();
        }
        lastProgressPos = nowPos;
    }

    private Vec3 resolveRoamAnchor(ServerLevel level) {
        ServerPlayer owner = resolveTargetPlayer(level);
        if (owner != null && companion.distanceToSqr(owner) <= 1024.0) {
            return owner.position();
        }
        BlockPos home = companion.getHomePos();
        if (home != null) {
            return Vec3.atBottomCenterOf(home);
        }
        return companion.position();
    }

    private ServerPlayer resolveTargetPlayer(ServerLevel level) {
        String preferred = companion.getTargetPlayerName();
        if (preferred != null && !preferred.isBlank()) {
            ServerPlayer found = findPlayerByName(level, preferred);
            if (found != null) {
                return found;
            }
        }
        String owner = companion.getOwnerName();
        if (owner != null && !owner.isBlank()) {
            ServerPlayer found = findPlayerByName(level, owner);
            if (found != null) {
                return found;
            }
        }
        return level.getPlayers(p -> !p.isSpectator()).stream().findFirst().orElse(null);
    }

    private static ServerPlayer findPlayerByName(ServerLevel level, String playerName) {
        for (ServerPlayer player : level.players()) {
            if (player.getName().getString().equalsIgnoreCase(playerName)) {
                return player;
            }
        }
        return null;
    }
}
