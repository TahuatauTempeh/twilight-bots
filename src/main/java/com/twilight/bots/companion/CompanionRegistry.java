package com.twilight.bots.companion;

import com.twilight.bots.TwilightBotsMod;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;

/**
 * Registers the Twilight Bots companion EntityType and its default attributes.
 */
public final class CompanionRegistry {
    public static final Identifier COMPANION_ID =
            Identifier.fromNamespaceAndPath(TwilightBotsMod.MOD_ID, "companion");
    public static final ResourceKey<EntityType<?>> COMPANION_KEY =
            ResourceKey.create(Registries.ENTITY_TYPE, COMPANION_ID);

    public static final EntityType<CompanionEntity> COMPANION = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            COMPANION_KEY,
            EntityType.Builder.of(CompanionEntity::new, MobCategory.CREATURE)
                    .sized(0.6F, 1.8F)
                    .build(COMPANION_KEY)
    );

    private static boolean initialized = false;

    private CompanionRegistry() {
    }

    public static void register() {
        if (initialized) {
            return;
        }
        initialized = true;
        FabricDefaultAttributeRegistry.register(COMPANION, CompanionEntity.createCompanionAttributes());
        TwilightBotsMod.LOGGER.info("Registered companion entity type {}", COMPANION_ID);
    }
}
