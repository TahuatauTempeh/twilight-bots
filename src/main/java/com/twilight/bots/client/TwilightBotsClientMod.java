package com.twilight.bots.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.twilight.bots.TwilightBotsMod;
import com.twilight.bots.companion.CompanionRegistry;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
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
 * 2. Corner Party Status HUD (Health, Hunger, Mode, Held Item) + H keybind toggle
 * 3. "Twilight Bots" Companion Dashboard button on the Pause (Esc) menu + K keybind
 * Dedicated servers never load classes in this package.
 */
public final class TwilightBotsClientMod implements ClientModInitializer {
    private static final KeyMapping.Category TWILIGHT_CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath(TwilightBotsMod.MOD_ID, "main"));

    private KeyMapping openInviteKey;
    private KeyMapping toggleHudKey;
    private KeyMapping radialMenuKey;

    @Override
    public void onInitializeClient() {
        EntityRenderers.register(CompanionRegistry.COMPANION, CompanionEntityRenderer::new);

        HudElementRegistry.attachElementAfter(
                VanillaHudElements.MISC_OVERLAYS,
                Identifier.fromNamespaceAndPath(TwilightBotsMod.MOD_ID, "party_hud"),
                CompanionPartyHud::render
        );

        this.openInviteKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.twilight-bots.open_invite",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_K,
                TWILIGHT_CATEGORY
        ));

        this.toggleHudKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.twilight-bots.toggle_hud",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_H,
                TWILIGHT_CATEGORY
        ));

        this.radialMenuKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.twilight-bots.radial_menu",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_G,
                TWILIGHT_CATEGORY
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openInviteKey.consumeClick()) {
                if (client.player != null && client.gui.screen() == null) {
                    client.gui.setScreen(new TwilightInviteScreen(null));
                }
            }
            while (toggleHudKey.consumeClick()) {
                if (client.player != null && client.gui.screen() == null) {
                    boolean now = CompanionPartyHud.toggleVisible();
                    client.player.sendOverlayMessage(
                            Component.literal("[Twilight] Party HUD " + (now ? "ON" : "OFF"))
                    );
                }
            }
            while (radialMenuKey.consumeClick()) {
                if (client.player != null && client.gui.screen() == null) {
                    client.gui.setScreen(new TwilightRadialMenuScreen(radialMenuKey));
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

        TwilightBotsMod.LOGGER.info("Registered Twilight Bots client renderer, Party HUD (H), Pause menu button, and Dashboard (K).");
    }
}
