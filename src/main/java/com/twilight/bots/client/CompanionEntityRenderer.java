package com.twilight.bots.client;

import com.twilight.bots.companion.CompanionEntity;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.ArmorModelSet;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.resources.Identifier;

/**
 * Renders CompanionEntity using Minecraft's standard humanoid player model,
 * armor layers, held items, sitting pose, and per-bot custom skins.
 */
public final class CompanionEntityRenderer
        extends HumanoidMobRenderer<CompanionEntity, CompanionRenderState, HumanoidModel<CompanionRenderState>> {

    private final CompanionSkinManager skinManager;

    public CompanionEntityRenderer(EntityRendererProvider.Context context) {
        super(context, new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER)), 0.5F);
        this.skinManager = CompanionSkinManager.getShared();
        this.addLayer(new HumanoidArmorLayer<>(
                this,
                ArmorModelSet.bake(ModelLayers.PLAYER_ARMOR, context.getModelSet(), HumanoidModel::new),
                context.getEquipmentRenderer()
        ));
    }

    @Override
    public CompanionRenderState createRenderState() {
        return new CompanionRenderState();
    }

    @Override
    public void extractRenderState(CompanionEntity entity, CompanionRenderState state, float partialTick) {
        super.extractRenderState(entity, state, partialTick);
        state.botId = entity.getBotId();
        state.isCrouching = entity.isSitting() || entity.isEmoteCrouching();
    }

    @Override
    public Identifier getTextureLocation(CompanionRenderState state) {
        return skinManager.resolveSkin(state.botId);
    }
}
