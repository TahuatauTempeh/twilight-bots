package com.twilight.bots.game;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Raycasts the exact block or living entity a player's crosshair is pointing at so players
 * can say "mine that", "build shelter here", "open that chest", "go there", or "attack that".
 */
public final class LookTargetResolver {
    private static final Pattern LOOK_REFERENCE_PATTERN = Pattern.compile(
            "\\b(?:that|there|here|this\\s+block|that\\s+block|that\\s+tree|that\\s+chest|that\\s+mob|that\\s+spot|this\\s+spot)\\b"
    );

    private LookTargetResolver() {
    }

    public static boolean containsLookReference(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return false;
        }
        return LOOK_REFERENCE_PATTERN.matcher(rawText.trim().toLowerCase(Locale.ROOT)).find();
    }

    public static Optional<BlockPos> raycastBlock(ServerPlayer player, double maxDistance) {
        if (player == null || !(player.level() instanceof ServerLevel level)) {
            return Optional.empty();
        }
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Vec3 end = eye.add(look.scale(maxDistance));
        BlockHitResult hit = level.clip(new ClipContext(
                eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player
        ));
        if (hit.getType() != HitResult.Type.BLOCK) {
            return Optional.empty();
        }
        return Optional.of(hit.getBlockPos().immutable());
    }

    public static Optional<Entity> raycastEntity(ServerPlayer player, double maxDistance) {
        if (player == null || !(player.level() instanceof ServerLevel)) {
            return Optional.empty();
        }
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        Vec3 end = eye.add(look.scale(maxDistance));
        AABB box = player.getBoundingBox().expandTowards(look.scale(maxDistance)).inflate(1.25);
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(
                player,
                eye,
                end,
                box,
                e -> e instanceof LivingEntity living && living.isAlive() && e != player && !e.isSpectator(),
                maxDistance * maxDistance
        );
        return hit == null ? Optional.empty() : Optional.of(hit.getEntity());
    }
}
