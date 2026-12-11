package com.twilight.bots.companion.survival;

import com.twilight.bots.companion.ActionResult;
import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionInventory;
import com.twilight.bots.companion.CompanionManager;
import com.twilight.bots.companion.CompanionMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * 0-token Hybrid Self-Progression & Companion Mutual-Help Planner.
 * When `autoProgress` is enabled on companions, each companion:
 * 1. Helps teammates in combat, shares spare food when low/starving, and hands over
 *    spare pickaxes / ingots / logs / cobble when a teammate falls behind a tier.
 * 2. Climbs the full vanilla/modded survival progression ladder automatically
 *    (logs -> planks/sticks -> wooden tools -> stone tools + furnace -> coal/food
 *    -> iron ore/smelting -> iron tools/shield/armor -> deeper ore & diamonds)
 *    while staying safely leashed near home/owner and pausing whenever commanded directly.
 */
public final class CompanionProgressPlanner {
    private static final int PLAN_INTERVAL_TICKS = 1;       // run immediately each periodic check (~2s) instead of waiting 90s!
    private static final long FAIL_COOLDOWN_MS = 12_000L;   // 12s backoff when block not nearby
    private static final long SHARE_COOLDOWN_MS = 6_000L;
    private static final double HOME_LEASH_SQ = 76.0 * 76.0;
    private static final double TWIN_SHARE_DIST_SQ = 36.0;  // 6.0 blocks transfer reach without fighting navigation
    private static final double TWIN_CALL_RANGE_SQ = 32.0 * 32.0;

    private static int tickCounter = 0;
    private static final Map<String, Map<String, Long>> FAIL_BACKOFFS = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_SHARE_MS = new ConcurrentHashMap<>();
    private static final Map<String, String> LAST_ANNOUNCED_MILESTONE = new ConcurrentHashMap<>();
    private static final Map<String, String> LAST_HANDLED_FAIL = new ConcurrentHashMap<>();

    private CompanionProgressPlanner() {
    }

    public static void clearState() {
        tickCounter = 0;
        FAIL_BACKOFFS.clear();
        LAST_SHARE_MS.clear();
        LAST_ANNOUNCED_MILESTONE.clear();
        LAST_HANDLED_FAIL.clear();
    }

    public record PlannedStep(String action, String arg, String label) {
    }

    public record ResourceSnapshot(
            int logs,
            int planks,
            int sticks,
            int cobblestone,
            int coalOrCharcoal,
            int torches,
            int rawIron,
            int ironIngots,
            int diamonds,
            int edibleFood,
            int rawFood,
            int pickaxeTier,
            int swordTier,
            int axeTier,
            boolean hasCraftingTableInBag,
            boolean hasFurnaceInBag,
            boolean hasShield,
            int armorCount,
            boolean hasHelmet,
            boolean hasChestplate,
            boolean hasLeggings,
            boolean hasBoots
    ) {
        public ResourceSnapshot(
                int logs, int planks, int sticks, int cobblestone, int coalOrCharcoal, int torches,
                int rawIron, int ironIngots, int diamonds, int edibleFood, int rawFood,
                int pickaxeTier, int swordTier, int axeTier,
                boolean hasCraftingTableInBag, boolean hasFurnaceInBag, boolean hasShield, int armorCount
        ) {
            this(
                    logs, planks, sticks, cobblestone, coalOrCharcoal, torches,
                    rawIron, ironIngots, diamonds, edibleFood, rawFood,
                    pickaxeTier, swordTier, axeTier,
                    hasCraftingTableInBag, hasFurnaceInBag, hasShield, armorCount,
                    armorCount >= 3, armorCount >= 1, armorCount >= 2, armorCount >= 4
            );
        }
    }

    public static void tickAll(MinecraftServer server, CompanionManager manager, Collection<CompanionEntity> companions) {
        if (server == null || manager == null || companions == null || companions.isEmpty()) {
            return;
        }
        tickCounter++;
        if (tickCounter < PLAN_INTERVAL_TICKS) {
            return;
        }
        tickCounter = 0;

        // 1. Check twin mutual help (combat backup, food sharing, spare tools & surplus mats)
        tickTwinMutualHelp(server, manager, companions);

        // 2. Advance each autoProgress twin's personal survival ladder when free
        for (CompanionEntity comp : companions) {
            if (!comp.isAlive() || comp.isRemoved() || !comp.isAutoProgress()) {
                continue;
            }
            if (comp.isSitting() || comp.isSleeping() || comp.isBusyWithTask() || comp.hasQueuedSteps()) {
                continue;
            }
            CompanionMode mode = comp.getMode();
            if (mode == CompanionMode.FOLLOW || mode == CompanionMode.GUARD
                    || mode == CompanionMode.COME || mode == CompanionMode.STAY) {
                continue;
            }
            if (comp.getHealth() < 8.0F || isInActiveThreat(comp)) {
                continue;
            }
            tickSingleTwinProgression(server, manager, comp);
        }
    }

    private static void tickTwinMutualHelp(
            MinecraftServer server,
            CompanionManager manager,
            Collection<CompanionEntity> companions
    ) {
        if (companions.size() < 2) {
            return;
        }
        long now = System.currentTimeMillis();
        List<CompanionEntity> list = List.copyOf(companions);

        for (CompanionEntity needy : list) {
            if (!needy.isAlive() || needy.isRemoved()) continue;
            if (!(needy.level() instanceof ServerLevel level)) continue;

            for (CompanionEntity helper : list) {
                if (helper == needy || !helper.isAlive() || helper.isRemoved()) continue;
                if (helper.level() != needy.level()) continue;
                if (!helper.isAutoProgress()) continue;

                double distSq = helper.distanceToSqr(needy);
                if (distSq > TWIN_CALL_RANGE_SQ) continue;

                // A. Combat backup: rush to defend hurt or threatened sister
                LivingEntity attacker = needy.getLastHurtByMob();
                if ((needy.getHealth() <= 13.0F || (attacker instanceof Monster && attacker.isAlive()))
                        && helper.getHealth() >= 12.0F
                        && !helper.isBusyWithTask()
                        && distSq > 9.0) {
                    helper.getNavigation().moveTo(needy, 1.32);
                    helper.recordActionResult("helping " + displayName(needy) + " in combat");
                    continue;
                }

                if (helper.isSitting() || helper.isSleeping()) continue;
                long lastShare = LAST_SHARE_MS.getOrDefault(helper.getBotId(), 0L);
                if (now - lastShare < SHARE_COOLDOWN_MS) continue;

                ResourceSnapshot needySnap = snapshot(needy);
                ResourceSnapshot helperSnap = snapshot(helper);

                // B. Share food when twin is hungry/low-HP with empty stomach/bag
                if ((needy.getHunger() <= 11 || needy.getHealth() <= 12.0F)
                        && needySnap.edibleFood() == 0
                        && helperSnap.edibleFood() >= 2) {
                    if (walkOrTransfer(level, helper, needy, distSq, s -> isSafeFood(s), 2, "food")) {
                        LAST_SHARE_MS.put(helper.getBotId(), now);
                        break;
                    }
                }

                // C. Share spare pickaxe when twin has no pickaxe at all
                if (needySnap.pickaxeTier() == 0 && countPickaxes(helper) >= 2) {
                    if (walkOrTransfer(level, helper, needy, distSq, s -> scorePickaxe(CompanionInventory.getItemId(s)) > 0, 1, "pickaxe")) {
                        LAST_SHARE_MS.put(helper.getBotId(), now);
                        break;
                    }
                }

                // D. Share surplus ingots / logs / cobble / coal when twin has none
                if (needySnap.ironIngots() == 0 && needySnap.pickaxeTier() < 3 && helperSnap.ironIngots() >= 5) {
                    if (walkOrTransfer(level, helper, needy, distSq, s -> CompanionInventory.getItemId(s).equals("iron_ingot"), 3, "iron_ingot")) {
                        LAST_SHARE_MS.put(helper.getBotId(), now);
                        break;
                    }
                }
                if (needySnap.logs() == 0 && needySnap.planks() < 4 && helperSnap.logs() >= 8) {
                    if (walkOrTransfer(level, helper, needy, distSq, s -> isLogId(CompanionInventory.getItemId(s)), 4, "logs")) {
                        LAST_SHARE_MS.put(helper.getBotId(), now);
                        break;
                    }
                }
                if (needySnap.cobblestone() < 4 && needySnap.pickaxeTier() < 2 && helperSnap.cobblestone() >= 14) {
                    if (walkOrTransfer(level, helper, needy, distSq, s -> CompanionInventory.getItemId(s).equals("cobblestone"), 6, "cobblestone")) {
                        LAST_SHARE_MS.put(helper.getBotId(), now);
                        break;
                    }
                }
                if (needySnap.coalOrCharcoal() == 0 && helperSnap.coalOrCharcoal() >= 6) {
                    if (walkOrTransfer(level, helper, needy, distSq, s -> isCoalId(CompanionInventory.getItemId(s)), 2, "coal")) {
                        LAST_SHARE_MS.put(helper.getBotId(), now);
                        break;
                    }
                }
            }
        }
    }

    private static boolean walkOrTransfer(
            ServerLevel level,
            CompanionEntity helper,
            CompanionEntity recipient,
            double distSq,
            Predicate<ItemStack> filter,
            int maxCount,
            String label
    ) {
        if (distSq > TWIN_SHARE_DIST_SQ) {
            if (!helper.isBusyWithTask() && helper.getMode() != CompanionMode.GOTO) {
                helper.startGotoTask(recipient.blockPosition(), displayName(recipient));
            }
            return false;
        }
        int moved = transferItems(helper, recipient, filter, maxCount);
        if (moved > 0) {
            helper.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
            helper.playSound(SoundEvents.ITEM_PICKUP, 0.7F, 1.15F);
            EquipmentSelector.equipBestGear(recipient);
            helper.syncClientInventorySummary();
            recipient.syncClientInventorySummary();
            String msg = "shared " + moved + " " + label + " with " + displayName(recipient);
            helper.recordActionResult(msg);
            recipient.recordActionResult("received " + moved + " " + label + " from " + displayName(helper));
            return true;
        }
        return false;
    }

    private static int transferItems(
            CompanionEntity donor,
            CompanionEntity recipient,
            Predicate<ItemStack> filter,
            int maxCount
    ) {
        SimpleContainer bag = donor.getBackpack().getContainer();
        int remaining = maxCount;
        int totalMoved = 0;
        for (int i = 0; i < bag.getContainerSize() && remaining > 0; i++) {
            ItemStack slot = bag.getItem(i);
            if (slot.isEmpty() || !filter.test(slot)) {
                continue;
            }
            int take = Math.min(remaining, slot.getCount());
            ItemStack slice = bag.removeItem(i, take);
            if (!slice.isEmpty()) {
                ItemStack leftover = recipient.getBackpack().addItem(slice);
                int accepted = slice.getCount() - leftover.getCount();
                totalMoved += accepted;
                remaining -= accepted;
                if (!leftover.isEmpty()) {
                    donor.getBackpack().addItem(leftover);
                    break;
                }
            }
        }
        return totalMoved;
    }

    private static void tickSingleTwinProgression(
            MinecraftServer server,
            CompanionManager manager,
            CompanionEntity comp
    ) {
        String botId = comp.getBotId();
        Map<String, Long> cooldowns = FAIL_BACKOFFS.computeIfAbsent(botId, k -> new ConcurrentHashMap<>());
        long now = System.currentTimeMillis();

        // Record backoff ONCE per distinct failure (never extend forever on stale lastActionResult!)
        String lastRes = comp.getLastActionResult();
        if (lastRes != null && lastRes.contains("FAILED")) {
            if (!lastRes.equals(LAST_HANDLED_FAIL.get(botId))) {
                LAST_HANDLED_FAIL.put(botId, lastRes);
                recordFailureBackoff(cooldowns, lastRes, now);
            }
        } else {
            LAST_HANDLED_FAIL.remove(botId);
        }

        // Stay leashed within reasonable range of homePos / owner
        BlockPos anchor = comp.getHomePos();
        if (anchor != null && comp.blockPosition().distSqr(anchor) > HOME_LEASH_SQ) {
            comp.startGotoTask(anchor, "home");
            comp.recordActionResult("returning near home");
            return;
        }

        ResourceSnapshot snap = snapshot(comp);
        boolean nearTable = (comp.level() instanceof ServerLevel sl)
                && BasicCrafter.findNearbyCraftingTable(sl, comp.blockPosition(), 10) != null;
        boolean canSeeSky = !(comp.level() instanceof ServerLevel sl2) || sl2.canSeeSky(comp.blockPosition());

        PlannedStep step = decideNextPlan(
                snap, nearTable, cooldowns, now,
                comp.blockPosition().getY(), canSeeSky, comp.onGround(), comp.getHunger()
        );
        if (step == null) {
            return;
        }

        ActionResult res = manager.executeAction(server, botId, step.action(), step.arg(), true);
        if (res.ok()) {
            String msg = step.label();
            if ("craft".equals(step.action()) && isMilestoneCraft(step.arg())) {
                String prev = LAST_ANNOUNCED_MILESTONE.getOrDefault(botId, "");
                if (!step.arg().equals(prev)) {
                    LAST_ANNOUNCED_MILESTONE.put(botId, step.arg());
                    comp.recordActionResult("progressed: " + msg);
                    return;
                }
            }
            comp.recordActionResult("auto: " + msg);
        } else {
            String firstArg = step.arg() == null ? "" : step.arg().trim().split("\\s+")[0].toLowerCase();
            String key = firstArg.isEmpty() ? step.action() : (step.action() + ":" + firstArg);
            cooldowns.put(key, now + FAIL_COOLDOWN_MS);
            if ("hunt".equals(step.action()) || "surface".equals(step.action())) {
                cooldowns.put(step.action(), now + FAIL_COOLDOWN_MS);
            }
        }
    }

    static void recordFailureBackoff(Map<String, Long> cooldowns, String lastRes, long now) {
        if (cooldowns == null || lastRes == null || lastRes.isBlank()) {
            return;
        }
        String beforeFailed = lastRes.split("FAILED", 2)[0].trim().toLowerCase();
        if (beforeFailed.isEmpty()) {
            return;
        }
        String[] parts = beforeFailed.split("\\s+");
        String failAct = parts[0].trim();
        long until = now + FAIL_COOLDOWN_MS;
        if (parts.length >= 2 && !parts[1].isBlank()) {
            cooldowns.put(failAct + ":" + parts[1].trim(), until);
        } else {
            cooldowns.put(failAct, until);
        }
    }

    public static PlannedStep decideNextPlan(
            ResourceSnapshot snap,
            boolean nearCraftingTable,
            Map<String, Long> backoffs,
            long nowMs,
            int currentY
    ) {
        return decideNextPlan(snap, nearCraftingTable, backoffs, nowMs, currentY, true, true, 10);
    }

    /**
     * Pure deterministic progression decision tree (wood -> stone -> food/coal -> iron -> armor/diamond).
     * Uses Y-level, sky visibility, grounded state, and hunger for Smart Threshold Hybrid hunting.
     */
    public static PlannedStep decideNextPlan(
            ResourceSnapshot snap,
            boolean nearCraftingTable,
            Map<String, Long> backoffs,
            long nowMs,
            int currentY,
            boolean canSeeSky,
            boolean onGround,
            int hunger
    ) {
        // 1. Smelt raw iron first if we have ingots waiting in ore form & fuel
        if (snap.rawIron() >= 2 && (snap.coalOrCharcoal() >= 1 || snap.logs() >= 2 || snap.planks() >= 4)
                && !isBackedOff(backoffs, "smelt:raw_iron", nowMs)) {
            return new PlannedStep("smelt", "raw_iron " + snap.rawIron(), "smelting iron ingots");
        }

        // 2. Cook raw meat if low on ready-to-eat food
        if (snap.edibleFood() < 3 && snap.rawFood() >= 2
                && (snap.coalOrCharcoal() >= 1 || snap.planks() >= 2 || snap.logs() >= 1)
                && !isBackedOff(backoffs, "smelt:any", nowMs)) {
            return new PlannedStep("smelt", "any " + snap.rawFood(), "cooking food");
        }

        // 3. Wooden pickaxe + starter sword if materials already ready
        if (snap.pickaxeTier() < 1 && snap.planks() >= 3 && snap.sticks() >= 2
                && !isBackedOff(backoffs, "craft:wooden_pickaxe", nowMs)) {
            return new PlannedStep("craft", "wooden_pickaxe", "crafting wooden pickaxe");
        }
        if (snap.swordTier() < 1 && snap.planks() >= 2 && snap.sticks() >= 1
                && !isBackedOff(backoffs, "craft:wooden_sword", nowMs)) {
            return new PlannedStep("craft", "wooden_sword", "crafting wooden sword");
        }

        // 4. Ensure basic wood + planks + sticks + crafting table
        if (snap.pickaxeTier() == 0 && snap.logs() < 3 && snap.planks() < 6
                && !isBackedOff(backoffs, "mine:log", nowMs)) {
            return new PlannedStep("mine", "log 6", "gathering starter wood");
        }
        if (snap.logs() >= 2 && snap.planks() < 6 && !isBackedOff(backoffs, "craft:planks", nowMs)) {
            return new PlannedStep("craft", "planks 2", "crafting planks");
        }
        if (snap.planks() >= 2 && snap.sticks() < 4 && !isBackedOff(backoffs, "craft:stick", nowMs)) {
            return new PlannedStep("craft", "stick", "crafting sticks");
        }
        if (!nearCraftingTable && !snap.hasCraftingTableInBag() && snap.planks() >= 4
                && !isBackedOff(backoffs, "craft:crafting_table", nowMs)) {
            return new PlannedStep("craft", "crafting_table", "crafting crafting table");
        }

        // 5. Stone tier: cobblestone (or dig down if surface dirt covers stone!) -> stone tools
        if (snap.pickaxeTier() >= 1 && snap.pickaxeTier() < 2 && snap.cobblestone() < 11) {
            if (!isBackedOff(backoffs, "mine:cobblestone", nowMs)) {
                return new PlannedStep("mine", "cobblestone 12", "mining cobblestone");
            }
            if (!isBackedOff(backoffs, "dig:down", nowMs)) {
                return new PlannedStep("dig", "down 4", "digging down to expose stone");
            }
        }
        if (snap.pickaxeTier() < 2 && snap.cobblestone() >= 3 && snap.sticks() >= 2
                && !isBackedOff(backoffs, "craft:stone_pickaxe", nowMs)) {
            return new PlannedStep("craft", "stone_pickaxe", "upgrading to stone pickaxe");
        }
        if (snap.swordTier() < 2 && snap.cobblestone() >= 2 && snap.sticks() >= 1
                && !isBackedOff(backoffs, "craft:stone_sword", nowMs)) {
            return new PlannedStep("craft", "stone_sword", "crafting stone sword");
        }
        if (snap.axeTier() < 2 && snap.cobblestone() >= 3 && snap.sticks() >= 2
                && !isBackedOff(backoffs, "craft:stone_axe", nowMs)) {
            return new PlannedStep("craft", "stone_axe", "crafting stone axe");
        }

        // 6. Food security (Smart Threshold Hybrid: Y-level, sky visibility, onGround, & hunger gate)
        boolean underground = currentY < 52 && !canSeeSky;
        if (snap.edibleFood() < 3 && snap.rawFood() == 0 && !isBackedOff(backoffs, "hunt", nowMs) && !isBackedOff(backoffs, "hunt:food", nowMs)) {
            if (!onGround) {
                // Avoid triggering hunt mid-air, swimming, or falling
            } else if (!underground) {
                return new PlannedStep("hunt", "", "hunting for food");
            } else if (hunger <= 10 && !isBackedOff(backoffs, "surface", nowMs) && !isBackedOff(backoffs, "dig:surface", nowMs)) {
                return new PlannedStep("surface", "32", "climbing to surface to hunt");
            }
        }

        // 7. Coal & torches
        if (snap.coalOrCharcoal() < 3 && snap.pickaxeTier() >= 1 && !isBackedOff(backoffs, "mine:coal_ore", nowMs)) {
            return new PlannedStep("mine", "coal_ore 6", "mining coal");
        }
        if (snap.torches() < 6 && snap.coalOrCharcoal() >= 1 && snap.sticks() >= 1
                && !isBackedOff(backoffs, "craft:torch", nowMs)) {
            return new PlannedStep("craft", "torch 2", "crafting torches");
        }

        // 8. Diamond upgrades when carrying diamonds
        if (snap.pickaxeTier() < 4 && snap.diamonds() >= 3 && snap.sticks() >= 2
                && !isBackedOff(backoffs, "craft:diamond_pickaxe", nowMs)) {
            return new PlannedStep("craft", "diamond_pickaxe", "upgrading to diamond pickaxe!");
        }
        if (snap.swordTier() < 4 && snap.diamonds() >= 2 && snap.sticks() >= 1
                && !isBackedOff(backoffs, "craft:diamond_sword", nowMs)) {
            return new PlannedStep("craft", "diamond_sword", "crafting diamond sword!");
        }

        // 9. Iron tools, shield & full armor
        if (snap.pickaxeTier() < 3 && snap.ironIngots() >= 3 && snap.sticks() >= 2
                && !isBackedOff(backoffs, "craft:iron_pickaxe", nowMs)) {
            return new PlannedStep("craft", "iron_pickaxe", "upgrading to iron pickaxe");
        }
        if (!snap.hasShield() && snap.ironIngots() >= 1 && (snap.planks() >= 6 || snap.logs() >= 2)
                && !isBackedOff(backoffs, "craft:shield", nowMs)) {
            if (snap.planks() < 6 && snap.logs() >= 2 && !isBackedOff(backoffs, "craft:planks", nowMs)) {
                return new PlannedStep("craft", "planks 2", "planks for shield");
            }
            return new PlannedStep("craft", "shield", "crafting shield");
        }
        if (snap.swordTier() < 3 && snap.ironIngots() >= 2 && snap.sticks() >= 1
                && !isBackedOff(backoffs, "craft:iron_sword", nowMs)) {
            return new PlannedStep("craft", "iron_sword", "crafting iron sword");
        }
        if (snap.armorCount() < 4 && snap.ironIngots() >= 4) {
            if (!snap.hasChestplate() && snap.ironIngots() >= 8 && !isBackedOff(backoffs, "craft:iron_chestplate", nowMs)) {
                return new PlannedStep("craft", "iron_chestplate", "crafting iron chestplate");
            }
            if (!snap.hasLeggings() && snap.ironIngots() >= 7 && !isBackedOff(backoffs, "craft:iron_leggings", nowMs)) {
                return new PlannedStep("craft", "iron_leggings", "crafting iron leggings");
            }
            if (!snap.hasHelmet() && snap.ironIngots() >= 5 && !isBackedOff(backoffs, "craft:iron_helmet", nowMs)) {
                return new PlannedStep("craft", "iron_helmet", "crafting iron helmet");
            }
            if (!snap.hasBoots() && !isBackedOff(backoffs, "craft:iron_boots", nowMs)) {
                return new PlannedStep("craft", "iron_boots", "crafting iron boots");
            }
        }

        // 10. Gather diamond_ore or iron_ore nearby
        if (snap.pickaxeTier() >= 3 && !isBackedOff(backoffs, "mine:diamond_ore", nowMs)) {
            return new PlannedStep("mine", "diamond_ore 4", "mining diamonds");
        }
        if (snap.pickaxeTier() >= 2 && !isBackedOff(backoffs, "mine:iron_ore", nowMs)) {
            return new PlannedStep("mine", "iron_ore 6", "mining iron ore");
        }

        // 11. Safe mining staircase/tunnel to find underground ores when none exposed nearby
        if (snap.pickaxeTier() >= 2 && currentY > 18 && !isBackedOff(backoffs, "dig:down", nowMs)) {
            return new PlannedStep("dig", "down 5", "digging down for ore");
        }
        if (snap.pickaxeTier() >= 2 && !isBackedOff(backoffs, "dig:tunnel", nowMs)) {
            return new PlannedStep("dig", "tunnel 8", "branch mining tunnel");
        }
        if (snap.logs() < 8 && !isBackedOff(backoffs, "mine:log", nowMs)) {
            return new PlannedStep("mine", "log 4", "stocking wood");
        }
        return null;
    }

    public static ResourceSnapshot snapshot(CompanionEntity comp) {
        int logs = 0, planks = 0, sticks = 0, cobble = 0, coal = 0, torches = 0;
        int rawIron = 0, iron = 0, diamonds = 0, edible = 0, rawFood = 0;
        int pickTier = 0, swordTier = 0, axeTier = 0;
        boolean hasTable = false, hasFurnace = false, hasShield = false;

        SimpleContainer bag = comp.getBackpack().getContainer();
        for (int i = -2; i < bag.getContainerSize(); i++) {
            ItemStack s = (i == -2) ? comp.getMainHandItem()
                    : (i == -1) ? comp.getOffhandItem()
                    : bag.getItem(i);
            if (s.isEmpty()) continue;
            String id = CompanionInventory.getItemId(s);
            int c = s.getCount();
            if (isLogId(id)) logs += c;
            else if (id.endsWith("_planks")) planks += c;
            else if ("stick".equals(id)) sticks += c;
            else if ("cobblestone".equals(id) || "cobbled_deepslate".equals(id)) cobble += c;
            else if (isCoalId(id)) coal += c;
            else if ("torch".equals(id)) torches += c;
            else if ("raw_iron".equals(id)) rawIron += c;
            else if ("iron_ingot".equals(id)) iron += c;
            else if ("diamond".equals(id)) diamonds += c;
            else if ("crafting_table".equals(id)) hasTable = true;
            else if ("furnace".equals(id)) hasFurnace = true;
            else if ("shield".equals(id)) hasShield = true;

            if (isRawMeat(id)) rawFood += c;
            else if (isSafeFood(s)) edible += c;

            pickTier = Math.max(pickTier, scorePickaxe(id));
            swordTier = Math.max(swordTier, scoreSword(id));
            axeTier = Math.max(axeTier, scoreAxe(id));
        }

        boolean hasHelmet = !comp.getItemBySlot(EquipmentSlot.HEAD).isEmpty();
        boolean hasChestplate = !comp.getItemBySlot(EquipmentSlot.CHEST).isEmpty();
        boolean hasLeggings = !comp.getItemBySlot(EquipmentSlot.LEGS).isEmpty();
        boolean hasBoots = !comp.getItemBySlot(EquipmentSlot.FEET).isEmpty();
        int armorCount = (hasHelmet ? 1 : 0) + (hasChestplate ? 1 : 0) + (hasLeggings ? 1 : 0) + (hasBoots ? 1 : 0);

        return new ResourceSnapshot(
                logs, planks, sticks, cobble, coal, torches, rawIron, iron, diamonds,
                edible, rawFood, pickTier, swordTier, axeTier,
                hasTable, hasFurnace, hasShield, armorCount,
                hasHelmet, hasChestplate, hasLeggings, hasBoots
        );
    }

    private static boolean isBackedOff(Map<String, Long> backoffs, String key, long now) {
        if (backoffs == null || key == null) {
            return false;
        }
        if (backoffs.getOrDefault(key, 0L) > now) {
            return true;
        }
        int colon = key.indexOf(':');
        return colon > 0 && backoffs.getOrDefault(key.substring(0, colon), 0L) > now;
    }

    private static boolean isInActiveThreat(CompanionEntity comp) {
        LivingEntity hurtBy = comp.getLastHurtByMob();
        return hurtBy instanceof Monster && hurtBy.isAlive() && comp.distanceToSqr(hurtBy) <= 100.0;
    }

    private static int countPickaxes(CompanionEntity comp) {
        int count = 0;
        if (scorePickaxe(CompanionInventory.getItemId(comp.getMainHandItem())) > 0) count++;
        SimpleContainer bag = comp.getBackpack().getContainer();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            if (scorePickaxe(CompanionInventory.getItemId(bag.getItem(i))) > 0) count++;
        }
        return count;
    }

    private static String displayName(CompanionEntity c) {
        return c.getCustomName() != null ? c.getCustomName().getString() : c.getBotId();
    }

    private static boolean isLogId(String id) {
        return id.endsWith("_log") || id.endsWith("_stem");
    }

    private static boolean isCoalId(String id) {
        return "coal".equals(id) || "charcoal".equals(id);
    }

    private static boolean isRawMeat(String id) {
        return "raw_beef".equals(id) || "beef".equals(id) || "porkchop".equals(id)
                || "mutton".equals(id) || "chicken".equals(id) || "rabbit".equals(id)
                || "cod".equals(id) || "salmon".equals(id);
    }

    private static boolean isSafeFood(ItemStack s) {
        if (!s.has(DataComponents.FOOD)) return false;
        String id = CompanionInventory.getItemId(s);
        return !"rotten_flesh".equals(id) && !"spider_eye".equals(id)
                && !"poisonous_potato".equals(id) && !"pufferfish".equals(id)
                && !isRawMeat(id);
    }

    private static int scorePickaxe(String id) {
        if (!id.endsWith("_pickaxe")) return 0;
        if (id.contains("netherite")) return 5;
        if (id.contains("diamond")) return 4;
        if (id.contains("iron")) return 3;
        if (id.contains("stone")) return 2;
        if (id.contains("wood") || id.contains("gold")) return 1;
        return 1;
    }

    private static int scoreSword(String id) {
        if (!id.endsWith("_sword")) return 0;
        if (id.contains("netherite")) return 5;
        if (id.contains("diamond")) return 4;
        if (id.contains("iron")) return 3;
        if (id.contains("stone")) return 2;
        return 1;
    }

    private static int scoreAxe(String id) {
        if (!id.endsWith("_axe")) return 0;
        if (id.contains("netherite")) return 5;
        if (id.contains("diamond")) return 4;
        if (id.contains("iron")) return 3;
        if (id.contains("stone")) return 2;
        return 1;
    }

    private static boolean isMilestoneCraft(String item) {
        return item.contains("pickaxe") || item.contains("iron_")
                || item.contains("diamond_") || "shield".equals(item);
    }
}
