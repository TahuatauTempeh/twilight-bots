package com.twilight.bots.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.twilight.bots.TwilightBotsMod;
import com.twilight.bots.companion.CompanionRegistry;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.renderer.entity.EntityRenderers;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Client-only entrypoint registering:
 * 1. CompanionEntity humanoid renderer & custom drop-in skin loader
 * 2. "Twilight Bots" Invite button on the Pause (Esc) menu
 * 3. Configurable keybind (default K) to open TwilightInviteScreen
 * Dedicated servers never load classes in this package.
 */
public final class TwilightBotsClientMod implements ClientModInitializer {
    private static final KeyMapping.Category TWILIGHT_CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath(TwilightBotsMod.MOD_ID, "main"));

    private KeyMapping openInviteKey;

    @Override
    public void onInitializeClient() {
        EntityRenderers.register(CompanionRegistry.COMPANION, CompanionEntityRenderer::new);

        this.openInviteKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.twilight-bots.open_invite",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_K,
                TWILIGHT_CATEGORY
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openInviteKey.consumeClick()) {
                if (client.player != null && client.gui.screen() == null) {
                    client.gui.setScreen(new TwilightInviteScreen(null));
                }
            }
        });

        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (screen instanceof PauseScreen && client.player != null) {
                Button inviteMenuButton = Button.builder(
                                Component.literal("Twilight Bots"),
                                btn -> client.gui.setScreen(new TwilightInviteScreen(screen))
                        )
                        .bounds(scaledWidth - 108, 8, 100, 20)
                        .build();
                Screens.getWidgets(screen).add(inviteMenuButton);
            }
        });

        TwilightBotsMod.LOGGER.info("Registered Twilight Bots client renderer, Pause menu button, and K keybind.");
    }
}
