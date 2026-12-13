package com.twilight.bots.game;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.twilight.bots.bridge.BridgeManager;
import com.twilight.bots.companion.ActionResult;
import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionManager;
import com.twilight.bots.world.WorldContext;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Registers the in-game /twilight command for inviting, dismissing, listing,
 * and controlling AI companions with server-side owner verification.
 */
public final class TwilightCommands {
    private TwilightCommands() {
    }

    public static void register(CompanionManager companionManager, BridgeManager bridgeManager) {
        Objects.requireNonNull(companionManager, "companionManager must not be null");
        Objects.requireNonNull(bridgeManager, "bridgeManager must not be null");

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("twilight")
                        .then(Commands.literal("invite")
                                .then(Commands.argument("bot_id", StringArgumentType.word())
                                        .executes(ctx -> handleInvite(
                                                ctx.getSource(), companionManager,
                                                StringArgumentType.getString(ctx, "bot_id")))))
                        .then(Commands.literal("spawn")
                                .then(Commands.argument("bot_id", StringArgumentType.word())
                                        .executes(ctx -> handleInvite(
                                                ctx.getSource(), companionManager,
                                                StringArgumentType.getString(ctx, "bot_id")))))
                        .then(Commands.literal("dismiss")
                                .then(Commands.argument("bot_id", StringArgumentType.word())
                                        .executes(ctx -> handleDismiss(
                                                ctx.getSource(), companionManager,
                                                StringArgumentType.getString(ctx, "bot_id")))))
                        .then(Commands.literal("despawn")
                                .then(Commands.argument("bot_id", StringArgumentType.word())
                                        .executes(ctx -> handleDismiss(
                                                ctx.getSource(), companionManager,
                                                StringArgumentType.getString(ctx, "bot_id")))))
                        .then(Commands.literal("tp")
                                .then(Commands.argument("bot_id", StringArgumentType.word())
                                        .executes(ctx -> handleTeleportToBot(
                                                ctx.getSource(), companionManager,
                                                StringArgumentType.getString(ctx, "bot_id")))))
                        .then(Commands.literal("list")
                                .executes(ctx -> {
                                    Map<String, CompanionEntity> active = companionManager.getActiveCompanions();
                                    if (active.isEmpty()) {
                                        ctx.getSource().sendSuccess(
                                                () -> Component.literal("[Twilight] No active bots invited right now."),
                                                false);
                                        return 1;
                                    }
                                    StringBuilder sb = new StringBuilder("[Twilight] Active bots: ");
                                    int i = 0;
                                    for (Map.Entry<String, CompanionEntity> entry : active.entrySet()) {
                                        if (i++ > 0) sb.append(", ");
                                        sb.append(entry.getKey())
                                                .append(" (")
                                                .append(entry.getValue().getMode().getWireName())
                                                .append(")");
                                    }
                                    String summary = sb.toString();
                                    ctx.getSource().sendSuccess(() -> Component.literal(summary), false);
                                    return 1;
                                }))
                        .then(Commands.literal("world")
                                .executes(ctx -> {
                                    WorldContext world = bridgeManager.getActiveWorld();
                                    String text = world == null
                                            ? "[Twilight] World context not active."
                                            : "[Twilight] World '" + world.worldName()
                                            + "' | id=" + world.worldId()
                                            + " | host=" + world.hostType().getWireName();
                                    ctx.getSource().sendSuccess(() -> Component.literal(text), false);
                                    return 1;
                                }))
                        .then(Commands.literal("action")
                                .then(Commands.argument("bot_id", StringArgumentType.word())
                                        .then(Commands.argument("action", StringArgumentType.word())
                                                .executes(ctx -> executeInlineActionWithAll(
                                                        ctx.getSource(),
                                                        companionManager,
                                                        StringArgumentType.getString(ctx, "bot_id"),
                                                        StringArgumentType.getString(ctx, "action"),
                                                        ""
                                                ))
                                                .then(Commands.argument("arg", StringArgumentType.greedyString())
                                                        .executes(ctx -> executeInlineActionWithAll(
                                                                ctx.getSource(),
                                                                companionManager,
                                                                StringArgumentType.getString(ctx, "bot_id"),
                                                                StringArgumentType.getString(ctx, "action"),
                                                                StringArgumentType.getString(ctx, "arg")
                                                        ))))))
                )
        );
    }

    private static boolean isAuthorizedOwner(CommandSourceStack source, CompanionManager manager, String botId) {
        ServerPlayer player = source.getPlayer();
        boolean isConsole = (player == null);
        String playerName = player != null ? player.getName().getString() : "";
        boolean isDedicated = source.getServer().isDedicatedServer();
        return manager.canPlayerControlInvite(botId, playerName, isDedicated, isConsole);
    }

    private static int handleInvite(CommandSourceStack source, CompanionManager manager, String botId) {
        if (!isAuthorizedOwner(source, manager, botId)) {
            source.sendFailure(Component.literal(
                    "[Twilight] Only " + manager.getRequiredOwnerName(botId) + " can invite " + botId + "!"));
            return 0;
        }
        Vec3 spawnPos = source.getPosition().add(1.5, 0.0, 1.5);
        Optional<CompanionEntity> spawned = manager.spawn(source.getServer(), botId, spawnPos);
        if (spawned.isPresent()) {
            source.sendSuccess(() -> Component.literal("[Twilight] Invited " + botId + " into the world."), false);
            return 1;
        }
        source.sendFailure(Component.literal("[Twilight] Failed to invite bot: " + botId));
        return 0;
    }

    private static int handleTeleportToBot(CommandSourceStack source, CompanionManager manager, String botId) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("[Twilight] Only a player can teleport to a companion."));
            return 0;
        }
        if (!isAuthorizedOwner(source, manager, botId)) {
            source.sendFailure(Component.literal(
                    "[Twilight] Only " + manager.getRequiredOwnerName(botId) + " can teleport to " + botId + "!"));
            return 0;
        }
        ActionResult res = manager.teleportPlayerToCompanion(source.getServer(), player, botId);
        if (res.ok()) {
            source.sendSuccess(() -> Component.literal("[Twilight] Teleported to " + botId + "."), false);
            return 1;
        }
        source.sendFailure(Component.literal("[Twilight] Could not find " + botId + " in world or saved state."));
        return 0;
    }

    private static int handleDismiss(CommandSourceStack source, CompanionManager manager, String botId) {
        if (!isAuthorizedOwner(source, manager, botId)) {
            source.sendFailure(Component.literal(
                    "[Twilight] Only " + manager.getRequiredOwnerName(botId) + " can dismiss " + botId + "!"));
            return 0;
        }
        boolean removed = manager.despawn(source.getServer(), botId);
        source.sendSuccess(
                () -> Component.literal(removed
                        ? "[Twilight] Dismissed " + botId + "."
                        : "[Twilight] " + botId + " is not currently in the world."),
                false);
        return removed ? 1 : 0;
    }

    private static int executeInlineAction(
            CommandSourceStack source,
            CompanionManager companionManager,
            String botId,
            String action,
            String arg
    ) {
        boolean ownerAuthorized = isAuthorizedOwner(source, companionManager, botId);
        ActionResult result = companionManager.executeAction(source.getServer(), botId, action, arg, ownerAuthorized);
        if (!result.handled()) {
            source.sendFailure(Component.literal("[Twilight] Unknown action: " + action));
            return 0;
        }
        if (!result.ok() && "invite_required".equals(result.message())) {
            source.sendFailure(Component.literal(
                    "[Twilight] " + botId + " must be invited by " + companionManager.getRequiredOwnerName(botId) + " first!"));
            return 0;
        }
        source.sendSuccess(
                () -> Component.literal("[Twilight] " + botId + " -> " + action + ": " + result.message()),
                false);
        return result.ok() ? 1 : 0;
    }

    private static int executeInlineActionWithAll(
            CommandSourceStack source,
            CompanionManager companionManager,
            String rawBotId,
            String rawAction,
            String rawArg
    ) {
        String action = rawAction == null ? "" : rawAction.trim().toLowerCase();
        String effectiveArg = rawArg == null ? "" : rawArg;
        if ("build_nbt_look".equals(action)) {
            ServerPlayer player = source.getPlayer();
            if (player == null) {
                source.sendFailure(Component.literal("[Twilight] Only a player can use crosshair targeting."));
                return 0;
            }
            var lookPos = LookTargetResolver.raycastBlock(player, 32.0);
            if (lookPos.isEmpty()) {
                source.sendFailure(Component.literal("[Twilight] Not looking at any block within range."));
                return 0;
            }
            var p = lookPos.get().above();
            String bpId = effectiveArg.trim().split("\\s+")[0];
            action = "build_nbt";
            effectiveArg = bpId + " " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + player.getDirection().getName();
        }
        if ("goto_look".equals(action)) {
            ServerPlayer player = source.getPlayer();
            if (player == null) {
                source.sendFailure(Component.literal("[Twilight] Only a player can use crosshair targeting."));
                return 0;
            }
            var lookPos = LookTargetResolver.raycastBlock(player, 32.0);
            if (lookPos.isEmpty()) {
                source.sendFailure(Component.literal("[Twilight] Not looking at any block within range."));
                return 0;
            }
            var p = lookPos.get().above();
            action = "goto";
            effectiveArg = p.getX() + " " + p.getY() + " " + p.getZ();
        }
        if ("all".equalsIgnoreCase(rawBotId) || "everyone".equalsIgnoreCase(rawBotId)) {
            Map<String, CompanionEntity> active = companionManager.getActiveCompanions();
            if (active.isEmpty()) {
                source.sendFailure(Component.literal("[Twilight] No active bots invited right now."));
                return 0;
            }
            int succeeded = 0;
            for (String targetId : active.keySet()) {
                if (!isAuthorizedOwner(source, companionManager, targetId)) {
                    continue;
                }
                ActionResult r = companionManager.executeAction(source.getServer(), targetId, action, effectiveArg, true);
                if (r.ok()) {
                    succeeded++;
                }
            }
            final int totalOk = succeeded;
            final String reportAction = action;
            source.sendSuccess(() -> Component.literal("[Twilight] Squad -> " + reportAction + " (" + totalOk + " bots)."), false);
            return totalOk > 0 ? 1 : 0;
        }
        return executeInlineAction(source, companionManager, rawBotId, action, effectiveArg);
    }
}
