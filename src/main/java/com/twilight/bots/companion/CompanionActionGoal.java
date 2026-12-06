package com.twilight.bots.companion;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Objects;

/**
 * Clean OOP AI goal controlling a CompanionEntity's movement and look behavior
 * across ROAM, FOLLOW, COME, STAY, SIT, and IDLE modes without LLM calls.
 */
public final class CompanionActionGoal extends Goal {
    private static final double WALK_SPEED = 1.05;
    private static final double CATCHUP_SPEED = 1.25;
    private static final double FOLLOW_START_DIST_SQ = 12.25; // 3.5 blocks
    private static final double FOLLOW_STOP_DIST_SQ = 6.25;   // 2.5 blocks
    private static final double TELEPORT_DIST_SQ = 1600.0;    // 40 blocks

    private final CompanionEntity companion;
    private int recalcCooldownTicks = 0;
    private int roamPauseTicks = 0;

    public CompanionActionGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        return true;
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
            companion.getNavigation().stop();
            return;
        }

        switch (mode) {
            case FOLLOW, GUARD -> tickFollowPlayer(serverLevel, false);
            case COME -> tickFollowPlayer(serverLevel, true);
            case ROAM -> tickRoam(serverLevel);
            case RECOVER -> tickRecover();
            default -> companion.getNavigation().stop();
        }
    }

    private void tickRecover() {
        BlockPos deathPos = companion.getLastDeathPos();
        if (deathPos == null) {
            companion.setMode(CompanionMode.STAY);
            return;
        }
        double distSq = companion.distanceToSqr(Vec3.atCenterOf(deathPos));
        if (distSq <= FOLLOW_STOP_DIST_SQ) {
            companion.getNavigation().stop();
            companion.setMode(CompanionMode.STAY);
            return;
        }
        if (recalcCooldownTicks <= 0) {
            companion.getNavigation().moveTo(deathPos.getX() + 0.5, deathPos.getY(), deathPos.getZ() + 0.5, WALK_SPEED);
            recalcCooldownTicks = 12;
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
            companion.getNavigation().stop();
            return;
        }

        companion.getLookControl().setLookAt(target, 30.0F, 30.0F);
        double distSq = companion.distanceToSqr(target);

        if (distSq <= FOLLOW_STOP_DIST_SQ) {
            companion.getNavigation().stop();
            if (stopOnArrival) {
                companion.setMode(CompanionMode.STAY);
            }
            return;
        }

        if (!stopOnArrival && distSq >= TELEPORT_DIST_SQ) {
            BlockPos safePos = target.blockPosition().offset(1, 0, 1);
            companion.teleportTo(safePos.getX() + 0.5, safePos.getY(), safePos.getZ() + 0.5);
            companion.getNavigation().stop();
            return;
        }

        if (recalcCooldownTicks <= 0 && (stopOnArrival || distSq >= FOLLOW_START_DIST_SQ)) {
            double speed = distSq > 100.0 ? CATCHUP_SPEED : WALK_SPEED;
            companion.getNavigation().moveTo(target, speed);
            recalcCooldownTicks = 10;
        }
    }

    private void tickRoam(ServerLevel level) {
        if (companion.getNavigation().isInProgress()) {
            return;
        }
        if (roamPauseTicks > 0) {
            roamPauseTicks--;
            return;
        }

        Vec3 anchor = resolveRoamAnchor(level);
        Vec3 targetPos = DefaultRandomPos.getPosTowards(companion, 10, 4, anchor, Math.PI / 2.0);
        if (targetPos == null) {
            targetPos = DefaultRandomPos.getPos(companion, 8, 4);
        }
        if (targetPos != null) {
            companion.getNavigation().moveTo(targetPos.x, targetPos.y, targetPos.z, 0.85);
            roamPauseTicks = 40 + companion.getRandom().nextInt(60);
        } else {
            roamPauseTicks = 30;
        }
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
