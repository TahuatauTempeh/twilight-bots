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
 * Clean, paginated Quick Radial Command Wheel (press G):
 * Split into 3 spacious 6-slice sections (Core / Chores / Survival) so it never feels crowded,
 * with a direct Housing slice opening TwilightHousingScreen and scroll-wheel / button page switching.
 */
public final class TwilightRadialMenuScreen extends Screen {
    private record RadialOption(String label, String actionCmd, int accentColor) {
    }

    private static final List<String> PAGE_NAMES = List.of("Core", "Chores", "Survival");
    private static final List<List<RadialOption>> PAGES = List.of(
            // Page 1: Core Commands + Housing Studio
            List.of(
                    new RadialOption("Follow", "follow", 0xFF55FFAA),
                    new RadialOption("Guard", "guard", 0xFFFFAA55),
                    new RadialOption("Come Here", "goto_look", 0xFF55CCFF),
                    new RadialOption("Stay", "stay", 0xFFFF6666),
                    new RadialOption("Housing", "__housing__", 0xFFFFDD55),
                    new RadialOption("Dashboard", "__dashboard__", 0xFFAAAAAA)
            ),
            // Page 2: Chores & Building
            List.of(
                    new RadialOption("Housing", "__housing__", 0xFFFFDD55),
                    new RadialOption("Sort Chests", "sort", 0xFFBB88FF),
                    new RadialOption("Farm", "farm", 0xFF66EE77),
                    new RadialOption("Breed", "breed", 0xFFFF99CC),
                    new RadialOption("Shear", "shear", 0xFFEEEEEE),
                    new RadialOption("Go Fish", "fish", 0xFF66BBFF)
            ),
            // Page 3: Survival & Movement
            List.of(
                    new RadialOption("Auto-Prog", "progress", 0xFF55FF55),
                    new RadialOption("Equip Gear", "armor", 0xFF88CCFF),
                    new RadialOption("Eat Food", "eat", 0xFFFFBB66),
                    new RadialOption("Sleep", "sleep", 0xFF9999FF),
                    new RadialOption("Sit / Stand", "sit", 0xFFEEAA88),
                    new RadialOption("Roam", "roam", 0xFFAAFFCC)
            )
    );

    private static final int RING_RADIUS = 92;
    private static final int CARD_HALF_W = 42;
    private static final int CARD_HALF_H = 14;

    private final KeyMapping triggerKey;
    private final List<String> targets = new ArrayList<>();
    private int targetIndex = 0;
    private int pageIndex = 0;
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
        rebuildCenterControls();
    }

    private void rebuildCenterControls() {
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
                        .bounds(cx - 52, cy - 19, 104, 18)
                        .build()
        );

        this.addRenderableWidget(
                Button.builder(Component.literal("<"), btn -> {
                            pageIndex = (pageIndex + PAGES.size() - 1) % PAGES.size();
                            rebuildCenterControls();
                        })
                        .bounds(cx - 52, cy + 3, 22, 16)
                        .build()
        );

        this.addRenderableWidget(
                Button.builder(Component.literal(PAGE_NAMES.get(pageIndex)), btn -> {
                            pageIndex = (pageIndex + 1) % PAGES.size();
                            rebuildCenterControls();
                        })
                        .bounds(cx - 28, cy + 3, 56, 16)
                        .build()
        );

        this.addRenderableWidget(
                Button.builder(Component.literal(">"), btn -> {
                            pageIndex = (pageIndex + 1) % PAGES.size();
                            rebuildCenterControls();
                        })
                        .bounds(cx + 30, cy + 3, 22, 16)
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

    private List<RadialOption> currentOptions() {
        return PAGES.get(pageIndex);
    }

    private int computeHoveredIndex(double mouseX, double mouseY) {
        int cx = this.width / 2;
        int cy = this.height / 2;
        double dx = mouseX - cx;
        double dy = mouseY - cy;
        double distSq = dx * dx + dy * dy;
        if (distSq < 48.0 * 48.0) {
            return -1;
        }
        List<RadialOption> opts = currentOptions();
        double angle = Math.atan2(dy, dx);
        double halfSector = Math.PI / opts.size();
        double shifted = angle + Math.PI / 2.0 + halfSector;
        while (shifted < 0) {
            shifted += Math.PI * 2.0;
        }
        int idx = (int) Math.floor((shifted / (Math.PI * 2.0)) * opts.size());
        return ((idx % opts.size()) + opts.size()) % opts.size();
    }

    private void executeSelection(int idx) {
        List<RadialOption> opts = currentOptions();
        if (idx < 0 || idx >= opts.size()) {
            return;
        }
        RadialOption opt = opts.get(idx);
        Minecraft mc = this.minecraft;
        if (mc == null || mc.player == null) {
            return;
        }
        String target = targets.isEmpty() ? "all" : targets.get(targetIndex);
        String singleBot = "all".equalsIgnoreCase(target) ? "" : target;

        if ("__housing__".equals(opt.actionCmd())) {
            mc.gui.setScreen(new TwilightHousingScreen(this, singleBot));
            return;
        }
        if ("__dashboard__".equals(opt.actionCmd())) {
            mc.gui.setScreen(new TwilightInviteScreen(null));
            return;
        }
        if (mc.player.connection != null) {
            mc.player.connection.sendCommand("twilight action " + target + " " + opt.actionCmd());
        }
        mc.gui.setScreen(null);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY > 0) {
            pageIndex = (pageIndex + PAGES.size() - 1) % PAGES.size();
            rebuildCenterControls();
            return true;
        }
        if (scrollY < 0) {
            pageIndex = (pageIndex + 1) % PAGES.size();
            rebuildCenterControls();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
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
        List<RadialOption> opts = currentOptions();

        graphics.fill(cx - RING_RADIUS - 54, cy - RING_RADIUS - 32, cx + RING_RADIUS + 54, cy + RING_RADIUS + 26, 0x660B0E17);
        String header = "Twilight Wheel — " + PAGE_NAMES.get(pageIndex) + " (" + (pageIndex + 1) + "/" + PAGES.size() + " | Scroll)";
        graphics.centeredText(this.font, header, cx, cy - RING_RADIUS - 26, 0xFFDDDDFF);

        for (int i = 0; i < opts.size(); i++) {
            RadialOption opt = opts.get(i);
            double theta = -Math.PI / 2.0 + (i * Math.PI * 2.0 / opts.size());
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
