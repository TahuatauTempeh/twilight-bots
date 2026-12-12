package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * 0-token Java fishing goal: walks to nearby water with a fishing rod and rolls real vanilla
 * fishing loot tables into the companion's backpack.
 */
public final class CompanionFishGoal extends Goal {
    private static final int SEARCH_RADIUS = 20;

    public record FishTask(int maxCatches) {
    }

    private final CompanionEntity companion;
    private BlockPos standPos;
    private BlockPos waterPos;
    private int castTimer = 0;
    private int catchCount = 0;
    private int navCooldown = 0;
    private int timeoutTicks = 0;

    public CompanionFishGoal(CompanionEntity companion) {
        this.companion = Objects.requireNonNull(companion, "companion must not be null");
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return companion.getMode() == CompanionMode.FISH && companion.getFishTask() != null;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void start() {
        standPos = null;
        waterPos = null;
        castTimer = 0;
        catchCount = 0;
        navCooldown = 0;
        timeoutTicks = 0;
    }

    @Override
    public void stop() {
        standPos = null;
        waterPos = null;
        castTimer = 0;
        catchCount = 0;
        navCooldown = 0;
        timeoutTicks = 0;
    }

    @Override
    public void tick() {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        FishTask task = companion.getFishTask();
        if (task == null) {
            finish("");
            return;
        }
        int targetCatches = Math.max(1, Math.min(20, task.maxCatches()));
        if (catchCount >= targetCatches) {
            companion.recordActionResult("caught " + catchCount + " fish/items");
            finish("done fishing (" + catchCount + " caught).");
            return;
        }

        if (!ensureFishingRodEquipped()) {
            finish("no fishing rod in my bag.");
            return;
        }

        if (navCooldown > 0) navCooldown--;
        timeoutTicks++;
        if (timeoutTicks > 3600) {
            finish("done fishing (" + catchCount + " caught).");
            return;
        }

        if (standPos == null || waterPos == null || !level.getBlockState(waterPos).is(Blocks.WATER)) {
            if (!locateFishingBank(level)) {
                finish("no water nearby to fish in.");
                return;
            }
        }

        Vec3 bankCenter = Vec3.atBottomCenterOf(standPos);
        if (companion.distanceToSqr(bankCenter) > 6.25) {
            if (navCooldown <= 0) {
                companion.getNavigation().moveTo(bankCenter.x, bankCenter.y, bankCenter.z, 1.15);
                navCooldown = 12;
            }
            return;
        }

        companion.getNavigation().stop();
        Vec3 waterCenter = Vec3.atCenterOf(waterPos);
        companion.getLookControl().setLookAt(waterCenter.x, waterCenter.y, waterCenter.z);

        if (castTimer <= 0) {
            companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            companion.playSound(SoundEvents.FISHING_BOBBER_THROW, 0.7F, 1.0F);
            castTimer = 110 + companion.getRandom().nextInt(90);
            return;
        }

        castTimer--;
        if (castTimer % 20 == 0) {
            level.sendParticles(
                    ParticleTypes.BUBBLE,
                    waterCenter.x, waterCenter.y + 0.5, waterCenter.z,
                    3, 0.2, 0.05, 0.2, 0.01
            );
        }

        if (castTimer == 0) {
            reelCatch(level, waterCenter);
        }
    }

    private void reelCatch(ServerLevel level, Vec3 waterCenter) {
        companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        companion.playSound(SoundEvents.FISHING_BOBBER_SPLASH, 0.75F, 1.0F);
        companion.playSound(SoundEvents.FISHING_BOBBER_RETRIEVE, 0.75F, 1.0F);
        level.sendParticles(
                ParticleTypes.SPLASH,
                waterCenter.x, waterCenter.y + 0.6, waterCenter.z,
                8, 0.25, 0.1, 0.25, 0.05
        );

        ItemStack rod = companion.getMainHandItem();
        LootTable table = level.getServer().reloadableRegistries().getLootTable(BuiltInLootTables.FISHING);
        LootParams params = new LootParams.Builder(level)
                .withParameter(LootContextParams.ORIGIN, waterCenter)
                .withParameter(LootContextParams.TOOL, rod)
                .withParameter(LootContextParams.THIS_ENTITY, companion)
                .create(LootContextParamSets.FISHING);
        List<ItemStack> drops = table.getRandomItems(params);

        boolean storedAny = false;
        for (ItemStack drop : drops) {
            if (drop.isEmpty()) continue;
            ItemStack rem = companion.getBackpack().addItem(drop);
            if (rem.getCount() < drop.getCount()) {
                storedAny = true;
            }
            if (!rem.isEmpty()) {
                companion.spawnAtLocation(level, rem, 0.2F);
            }
        }
        if (storedAny || !drops.isEmpty()) {
            catchCount++;
            companion.syncClientInventorySummary();
            companion.notifyStatusChanged();
        }
    }

    private boolean locateFishingBank(ServerLevel level) {
        BlockPos origin = companion.blockPosition();
        BlockPos bestStand = null;
        BlockPos bestWater = null;
        double bestDistSq = Double.MAX_VALUE;

        for (int dx = -SEARCH_RADIUS; dx <= SEARCH_RADIUS; dx += 2) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dz = -SEARCH_RADIUS; dz <= SEARCH_RADIUS; dz += 2) {
                    BlockPos candidateWater = origin.offset(dx, dy, dz);
                    if (!level.getBlockState(candidateWater).is(Blocks.WATER)) {
                        continue;
                    }
                    for (Direction dir : Direction.Plane.HORIZONTAL) {
                        BlockPos bank = candidateWater.relative(dir);
                        if (level.getBlockState(bank).isAir()
                                && level.getBlockState(bank.above()).isAir()
                                && !level.getBlockState(bank.below()).getCollisionShape(level, bank.below()).isEmpty()
                                && !level.getBlockState(bank.below()).is(Blocks.WATER)) {
                            double d = bank.distSqr(origin);
                            if (d < bestDistSq) {
                                bestDistSq = d;
                                bestStand = bank.immutable();
                                bestWater = candidateWater.immutable();
                            }
                        }
                    }
                }
            }
        }
        this.standPos = bestStand;
        this.waterPos = bestWater;
        return bestStand != null && bestWater != null;
    }

    private boolean ensureFishingRodEquipped() {
        if (companion.getMainHandItem().is(Items.FISHING_ROD)) {
            return true;
        }
        SimpleContainer bag = companion.getBackpack().getContainer();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            if (bag.getItem(i).is(Items.FISHING_ROD)) {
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

    private void finish(String chatMsg) {
        if (chatMsg != null && !chatMsg.isBlank()) {
            companion.sayInChat(chatMsg);
        }
        companion.clearFishTask();
        companion.setMode(companion.isAutoProgress() ? CompanionMode.ROAM : CompanionMode.STAY);
        companion.notifyStatusChanged();
    }
}
