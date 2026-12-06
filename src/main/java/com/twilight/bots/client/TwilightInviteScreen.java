package com.twilight.bots.client;

import com.twilight.bots.TwilightBotsMod;
import com.twilight.bots.config.BotProfile;
import com.twilight.bots.config.TwilightConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Clean in-game Invite / Dismiss menu for Twilight Bots.
 * Each bot's Invite and Dismiss buttons are enabled only for its configured owner
 * (and strictly re-verified on the server when the command runs).
 */
public final class TwilightInviteScreen extends Screen {
    private static final int ROW_HEIGHT = 28;
    private static final int PANEL_WIDTH = 320;

    private final Screen parent;
    private List<BotProfile> bots = List.of();
    private String localPlayerName = "";

    public TwilightInviteScreen(Screen parent) {
        super(Component.literal("Twilight Bots — Invite Menu"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        super.init();
        Minecraft mc = this.minecraft;
        this.localPlayerName = (mc != null && mc.player != null) ? mc.player.getName().getString() : "";

        TwilightBotsMod mod = TwilightBotsMod.getInstance();
        TwilightConfig cfg = mod != null ? mod.getConfig() : TwilightConfig.createDefault();
        this.bots = cfg != null ? cfg.getBots() : List.of();

        int left = (this.width - PANEL_WIDTH) / 2;
        int startY = 58;

        for (int i = 0; i < bots.size(); i++) {
            BotProfile bot = bots.get(i);
            int rowY = startY + i * ROW_HEIGHT;
            boolean canControl = !bot.hasOwner() || bot.isOwner(localPlayerName);

            Button inviteBtn = Button.builder(
                            Component.literal(canControl ? "Invite" : "Owner Only"),
                            btn -> sendBotCommand("twilight invite " + bot.getBotId())
                    )
                    .bounds(left + 170, rowY, 72, 20)
                    .build();
            inviteBtn.active = canControl;
            this.addRenderableWidget(inviteBtn);

            Button dismissBtn = Button.builder(
                            Component.literal("Dismiss"),
                            btn -> sendBotCommand("twilight dismiss " + bot.getBotId())
                    )
                    .bounds(left + 248, rowY, 72, 20)
                    .build();
            dismissBtn.active = canControl;
            this.addRenderableWidget(dismissBtn);
        }

        int doneY = Math.min(this.height - 32, startY + Math.max(1, bots.size()) * ROW_HEIGHT + 18);
        this.addRenderableWidget(
                Button.builder(Component.literal("Done"), btn -> this.onClose())
                        .bounds((this.width - 120) / 2, doneY, 120, 20)
                        .build()
        );
    }

    private void sendBotCommand(String commandWithoutSlash) {
        Minecraft mc = this.minecraft;
        if (mc != null && mc.player != null && mc.player.connection != null) {
            mc.player.connection.sendCommand(commandWithoutSlash);
            mc.gui.setScreen(null);
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        graphics.centeredText(this.font, this.title, this.width / 2, 20, 0xFFFFFFFF);
        graphics.centeredText(
                this.font,
                Component.literal("Only each bot's configured owner can invite or dismiss them."),
                this.width / 2,
                36,
                0xFFAAAAAA
        );

        int left = (this.width - PANEL_WIDTH) / 2;
        int startY = 58;
        for (int i = 0; i < bots.size(); i++) {
            BotProfile bot = bots.get(i);
            int rowY = startY + i * ROW_HEIGHT;
            String ownerSuffix = bot.hasOwner() ? " (" + bot.getOwner() + ")" : " (Host)";
            String label = bot.getDisplayName() + ownerSuffix;
            graphics.text(this.font, label, left, rowY + 6, 0xFFFFFFFF);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(parent);
        }
    }
}
