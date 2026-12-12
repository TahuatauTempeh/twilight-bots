package com.twilight.bots.client;

import com.twilight.bots.companion.CompanionEntity;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Quick Radial Command Wheel (hold or tap G): click any slice or release G while hovering
 * to issue Follow / Guard / Come Here / Build Shelter / Stay / Sort Chests / Auto-Progress
 * to the selected companion or the whole squad ("all").
 */
public final class TwilightRadialMenuScreen extends Screen {
    private record RadialOption(String label, String actionCmd, int accentColor) {
    }

    private static final List<RadialOption> OPTIONS = List.of(
            new RadialOption("Follow", "follow", 0xFF55FFAA),
            new RadialOption("Guard", "guard", 0xFFFFAA55),
            new RadialOption("Come Here", "goto_look", 0xFF55CCFF),
            new RadialOption("Shelter", "build shelter", 0xFFFFDD55),
            new RadialOption("Stay", "stay", 0xFFFF6666),
            new RadialOption("Sort Chests", "sort", 0xFFBB88FF),
            new RadialOption("Auto-Prog", "progress", 0xFF55FF55),
            new RadialOption("Dashboard", "__dashboard__", 0xFFAAAAAA)
    );

    private static final int RING_RADIUS = 84;
    private static final int CARD_HALF_W = 42;
    private static final int CARD_HALF_H = 14;

    private final KeyMapping triggerKey;
    private final List<String> targets = new ArrayList<>();
    private int targetIndex = 0;
    private int hoveredIndex = -1;
    private long openedAtMs = 0L;

    public TwilightRadialMenuScreen(KeyMapping triggerKey) {
        super(Component.literal("Twilight Radial Wheel"));
        this.triggerKey = triggerKey;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        super.init();
        if (openedAtMs == 0L) {
            openedAtMs = System.currentTimeMillis();
        }
        targets.clear();
        List<CompanionEntity> active = CompanionPartyHud.findLoadedCompanions(this.minecraft);
        for (CompanionEntity comp : active) {
            targets.add(comp.getBotId());
        }
        if (active.size() > 1) {
            targets.add("all");
        } else if (targets.isEmpty()) {
            targets.add("tahucchi");
        }
        if (targetIndex >= targets.size()) {
            targetIndex = 0;
        }

        this.clearWidgets();
        int cx = this.width / 2;
        int cy = this.height / 2;
        this.addRenderableWidget(
                Button.builder(
                                Component.literal("Target: " + formatTargetLabel()),
                                btn -> {
                                    if (!targets.isEmpty()) {
                                        targetIndex = (targetIndex + 1) % targets.size();
                                    }
                                    btn.setMessage(Component.literal("Target: " + formatTargetLabel()));
                                }
                        )
                        .bounds(cx - 56, cy - 10, 112, 20)
                        .build()
        );
    }

    private String formatTargetLabel() {
        if (targets.isEmpty()) {
            return "none";
        }
        String raw = targets.get(targetIndex);
        return "all".equalsIgnoreCase(raw) ? "ALL (Squad)" : raw;
    }

    private int computeHoveredIndex(double mouseX, double mouseY) {
        int cx = this.width / 2;
        int cy = this.height / 2;
        double dx = mouseX - cx;
        double dy = mouseY - cy;
        double distSq = dx * dx + dy * dy;
        if (distSq < 26.0 * 26.0) {
            return -1;
        }
        double angle = Math.atan2(dy, dx); // -PI..PI, right=0, top=-PI/2
        double shifted = angle + Math.PI / 2.0 + Math.PI / 8.0; // align 0 with top (-90 deg)
        while (shifted < 0) {
            shifted += Math.PI * 2.0;
        }
        int idx = (int) Math.floor((shifted / (Math.PI * 2.0)) * OPTIONS.size());
        return ((idx % OPTIONS.size()) + OPTIONS.size()) % OPTIONS.size();
    }

    private void executeSelection(int idx) {
        if (idx < 0 || idx >= OPTIONS.size()) {
            return;
        }
        RadialOption opt = OPTIONS.get(idx);
        Minecraft mc = this.minecraft;
        if (mc == null || mc.player == null) {
            return;
        }
        if ("__dashboard__".equals(opt.actionCmd())) {
            mc.gui.setScreen(new TwilightInviteScreen(null));
            return;
        }
        String target = targets.isEmpty() ? "all" : targets.get(targetIndex);
        if (mc.player.connection != null) {
            mc.player.connection.sendCommand("twilight action " + target + " " + opt.actionCmd());
        }
        mc.gui.setScreen(null);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        int idx = computeHoveredIndex(event.x(), event.y());
        if (idx >= 0 && event.button() == 0) {
            executeSelection(idx);
            return true;
        }
        return false;
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        if (triggerKey != null && triggerKey.matches(event)) {
            if (hoveredIndex >= 0) {
                executeSelection(hoveredIndex);
            } else if (System.currentTimeMillis() - openedAtMs > 250L) {
                this.onClose();
            }
            return true;
        }
        return super.keyReleased(event);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        this.hoveredIndex = computeHoveredIndex(mouseX, mouseY);
        int cx = this.width / 2;
        int cy = this.height / 2;

        // Soft backdrop circle frame
        graphics.fill(cx - RING_RADIUS - 54, cy - RING_RADIUS - 28, cx + RING_RADIUS + 54, cy + RING_RADIUS + 28, 0x660B0E17);
        graphics.centeredText(this.font, "Twilight Quick Wheel (Click or Release G)", cx, cy - RING_RADIUS - 24, 0xFFDDDDFF);

        for (int i = 0; i < OPTIONS.size(); i++) {
            RadialOption opt = OPTIONS.get(i);
            double theta = -Math.PI / 2.0 + (i * Math.PI * 2.0 / OPTIONS.size());
            int bx = cx + (int) Math.round(Math.cos(theta) * RING_RADIUS);
            int by = cy + (int) Math.round(Math.sin(theta) * RING_RADIUS);

            boolean hovered = (i == hoveredIndex);
            int bg = hovered ? 0xDD283A5E : 0xBB161B2A;
            int border = hovered ? opt.accentColor() : 0x88556688;
            int x0 = bx - CARD_HALF_W;
            int y0 = by - CARD_HALF_H;
            int x1 = bx + CARD_HALF_W;
            int y1 = by + CARD_HALF_H;

            graphics.fill(x0, y0, x1, y1, bg);
            graphics.outline(x0, y0, x1 - x0, y1 - y0, border);
            graphics.centeredText(this.font, opt.label(), bx, by - 4, hovered ? 0xFFFFFFFF : 0xFFDDDDEE);
        }

        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }
}
