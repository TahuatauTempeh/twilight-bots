package com.twilight.bots.game;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.twilight.bots.bridge.BridgeManager;
import com.twilight.bots.companion.ActionResult;
import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.CompanionManager;
import com.twilight.bots.world.WorldContext;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Registers the in-game /twilight command for spawning, listing, despawning,
 * and testing AI companions directly from Minecraft chat.
 */
public final class TwilightCommands {
    private TwilightCommands() {
    }

    public static void register(CompanionManager companionManager, BridgeManager bridgeManager) {
        Objects.requireNonNull(companionManager, "companionManager must not be null");
        Objects.requireNonNull(bridgeManager, "bridgeManager must not be null");

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("twilight")
                        .then(Commands.literal("spawn")
                                .then(Commands.argument("bot_id", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String botId = StringArgumentType.getString(ctx, "bot_id");
                                            Vec3 spawnPos = ctx.getSource().getPosition().add(1.5, 0.0, 1.5);
                                            Optional<CompanionEntity> spawned = companionManager.spawn(
                                                    ctx.getSource().getServer(), botId, spawnPos);
                                            if (spawned.isPresent()) {
                                                ctx.getSource().sendSuccess(
                                                        () -> Component.literal("[Twilight] Spawned bot: " + botId),
                                                        false);
                                                return 1;
                                            }
                                            ctx.getSource().sendFailure(
                                                    Component.literal("[Twilight] Failed to spawn bot: " + botId));
                                            return 0;
                                        })))
                        .then(Commands.literal("despawn")
                                .then(Commands.argument("bot_id", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String botId = StringArgumentType.getString(ctx, "bot_id");
                                            boolean removed = companionManager.despawn(botId);
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal(removed
                                                            ? "[Twilight] Despawned bot: " + botId
                                                            : "[Twilight] Bot was not active: " + botId),
                                                    false);
                                            return removed ? 1 : 0;
                                        })))
                        .then(Commands.literal("list")
                                .executes(ctx -> {
                                    Map<String, CompanionEntity> active = companionManager.getActiveCompanions();
                                    if (active.isEmpty()) {
                                        ctx.getSource().sendSuccess(
                                                () -> Component.literal("[Twilight] No active bots spawned."),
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
                                                .executes(ctx -> executeInlineAction(
                                                        ctx.getSource(),
                                                        companionManager,
                                                        StringArgumentType.getString(ctx, "bot_id"),
                                                        StringArgumentType.getString(ctx, "action"),
                                                        ""
                                                ))
                                                .then(Commands.argument("arg", StringArgumentType.greedyString())
                                                        .executes(ctx -> executeInlineAction(
                                                                ctx.getSource(),
                                                                companionManager,
                                                                StringArgumentType.getString(ctx, "bot_id"),
                                                                StringArgumentType.getString(ctx, "action"),
                                                                StringArgumentType.getString(ctx, "arg")
                                                        ))))))
                )
        );
    }

    private static int executeInlineAction(
            net.minecraft.commands.CommandSourceStack source,
            CompanionManager companionManager,
            String botId,
            String action,
            String arg
    ) {
        ActionResult result = companionManager.executeAction(source.getServer(), botId, action, arg);
        if (!result.handled()) {
            source.sendFailure(Component.literal("[Twilight] Unknown action: " + action));
            return 0;
        }
        source.sendSuccess(
                () -> Component.literal("[Twilight] " + botId + " -> " + action + ": " + result.message()),
                false);
        return result.ok() ? 1 : 0;
    }
}
