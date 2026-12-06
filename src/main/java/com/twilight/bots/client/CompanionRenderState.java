package com.twilight.bots.client;

import net.minecraft.client.renderer.entity.state.HumanoidRenderState;

/**
 * Render state carrying per-bot identity for dynamic custom skin lookup on the client.
 */
public final class CompanionRenderState extends HumanoidRenderState {
    public String botId = "companion";
}
