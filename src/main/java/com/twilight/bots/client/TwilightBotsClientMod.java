package com.twilight.bots.client;

import com.twilight.bots.TwilightBotsMod;
import com.twilight.bots.companion.CompanionRegistry;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.renderer.entity.EntityRenderers;

/**
 * Client-only entrypoint registering the CompanionEntity humanoid renderer.
 * Dedicated servers never load classes in this package.
 */
public final class TwilightBotsClientMod implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRenderers.register(CompanionRegistry.COMPANION, CompanionEntityRenderer::new);
        TwilightBotsMod.LOGGER.info("Registered Twilight Bots client companion renderer.");
    }
}
