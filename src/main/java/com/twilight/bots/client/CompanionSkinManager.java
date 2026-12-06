package com.twilight.bots.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.twilight.bots.TwilightBotsMod;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves and caches custom 64x64 PNG skins for each bot_id.
 * Lookup order:
 * 1. Local drop-in folder: config/twilight-bots/skins/<bot_id>.png
 * 2. Resource pack texture: twilight-bots:textures/entity/skins/<bot_id>.png
 * 3. Vanilla default player skin fallback
 */
public final class CompanionSkinManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionSkinManager.class);

    private final Path skinsDirectory;
    private final Map<String, Identifier> resolvedSkins = new ConcurrentHashMap<>();

    public CompanionSkinManager() {
        this(FabricLoader.getInstance().getConfigDir().resolve(TwilightBotsMod.MOD_ID).resolve("skins"));
    }

    public CompanionSkinManager(Path skinsDirectory) {
        this.skinsDirectory = skinsDirectory;
    }

    public Identifier resolveSkin(String rawBotId) {
        String botId = sanitizeId(rawBotId);
        return resolvedSkins.computeIfAbsent(botId, this::loadSkinTexture);
    }

    public void clearCache() {
        resolvedSkins.clear();
    }

    private Identifier loadSkinTexture(String botId) {
        Path localPng = skinsDirectory.resolve(botId + ".png");
        if (Files.isRegularFile(localPng)) {
            Identifier dynamicId = Identifier.fromNamespaceAndPath(TwilightBotsMod.MOD_ID, "skins/" + botId);
            try (InputStream in = Files.newInputStream(localPng)) {
                NativeImage image = NativeImage.read(in);
                DynamicTexture texture = new DynamicTexture(() -> "twilight_skin_" + botId, image);
                Minecraft.getInstance().getTextureManager().register(dynamicId, texture);
                LOGGER.info("Loaded custom skin for bot '{}' from {}", botId, localPng);
                return dynamicId;
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("Failed to load custom skin {} for bot '{}': {}", localPng, botId, e.getMessage());
            }
        }

        Identifier packTexture = Identifier.fromNamespaceAndPath(
                TwilightBotsMod.MOD_ID,
                "textures/entity/skins/" + botId + ".png"
        );
        if (Minecraft.getInstance().getResourceManager().getResource(packTexture).isPresent()) {
            return packTexture;
        }

        return DefaultPlayerSkin.getDefaultTexture();
    }

    private static String sanitizeId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "companion";
        }
        String sanitized = raw.trim().toLowerCase().replaceAll("[^a-z0-9_-]", "_");
        return sanitized.isEmpty() ? "companion" : sanitized;
    }
}
