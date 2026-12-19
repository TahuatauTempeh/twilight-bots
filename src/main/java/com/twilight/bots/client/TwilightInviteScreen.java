package com.twilight.bots.client;

import com.twilight.bots.TwilightBotsMod;
import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.config.BotProfile;
import com.twilight.bots.config.TwilightConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Optional;

/**
 * In-game Companion Dashboard & Status Inspector for Twilight Bots.
 * Shows live Health, Hunger, Mode, Armor, Held Items, Backpack Inventory summary,
 * and quick mode/action controls alongside owner-gated Invite/Dismiss.
 */
public final class TwilightInviteScreen extends Screen {
    private static final int ROW_HEIGHT = 26;
    private static final int PANEL_WIDTH = 410;

    private final Screen parent;
    private List<BotProfile> bots = List.of();
    private List<CompanionEntity> loadedCompanions = List.of();
    private String localPlayerName = "";
    private String inspectedBotId = "";

    public TwilightInviteScreen(Screen parent) {
        super(Component.literal("Twilight Bots — Companion Dashboard"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        super.init();
        populateDashboard();
    }

    private void populateDashboard() {
        this.clearWidgets();
        Minecraft mc = this.minecraft;
        this.localPlayerName = (mc != null && mc.player != null) ? mc.player.getName().getString() : "";

        TwilightBotsMod mod = TwilightBotsMod.getInstance();
        TwilightConfig cfg = mod != null ? mod.getConfig() : TwilightConfig.createDefault();
        this.bots = cfg != null ? cfg.getBots() : List.of();
        this.loadedCompanions = CompanionPartyHud.findLoadedCompanions(mc);

        if (inspectedBotId.isEmpty() && !loadedCompanions.isEmpty()) {
            inspectedBotId = loadedCompanions.getFirst().getBotId();
        }

        int left = (this.width - PANEL_WIDTH) / 2;
        int startY = 44;

        for (int i = 0; i < bots.size(); i++) {
            BotProfile bot = bots.get(i);
            int rowY = startY + i * ROW_HEIGHT;
            boolean canControl = !bot.hasOwner() || bot.isOwner(localPlayerName);
            Optional<CompanionEntity> online = findOnline(bot.getBotId());

            if (online.isPresent()) {
                Button inspectBtn = Button.builder(
                                Component.literal(bot.getBotId().equalsIgnoreCase(inspectedBotId) ? "[Inspect]" : "Inspect"),
                                btn -> {
                                    inspectedBotId = bot.getBotId();
                                    populateDashboard();
                                }
                        )
                        .bounds(left + 200, rowY, 56, 20)
                        .build();
                this.addRenderableWidget(inspectBtn);

                Button tpBtn = Button.builder(
                                Component.literal("TP"),
                                btn -> sendBotCommand("twilight tp " + bot.getBotId(), true)
                        )
                        .bounds(left + 259, rowY, 34, 20)
                        .build();
                tpBtn.active = canControl;
                this.addRenderableWidget(tpBtn);

                Button followBtn = Button.builder(
                                Component.literal("Follow"),
                                btn -> sendBotCommand("twilight action " + bot.getBotId() + " follow", false)
                        )
                        .bounds(left + 296, rowY, 52, 20)
                        .build();
                followBtn.active = canControl;
                this.addRenderableWidget(followBtn);

                Button dismissBtn = Button.builder(
                                Component.literal("Dismiss"),
                                btn -> sendBotCommand("twilight dismiss " + bot.getBotId(), true)
                        )
                        .bounds(left + 351, rowY, 59, 20)
                        .build();
                dismissBtn.active = canControl;
                this.addRenderableWidget(dismissBtn);
            } else {
                Button inviteBtn = Button.builder(
                                Component.literal(canControl ? "Invite" : "Owner Only"),
                                btn -> sendBotCommand("twilight invite " + bot.getBotId(), true)
                        )
                        .bounds(left + 318, rowY, 92, 20)
                        .build();
                inviteBtn.active = canControl;
                this.addRenderableWidget(inviteBtn);
            }
        }

        int inspectY = startY + Math.max(1, bots.size()) * ROW_HEIGHT + 8;
        Optional<CompanionEntity> selected = findOnline(inspectedBotId);
        if (selected.isPresent()) {
            CompanionEntity comp = selected.get();
            String bid = comp.getBotId();
            boolean canControlSelected = cfg == null || cfg.findBot(bid)
                    .map(b -> !b.hasOwner() || b.isOwner(localPlayerName))
                    .orElse(true);
            int btnY = inspectY + 72;
            String[][] quickCmds = {
                    {"Follow", "follow"},
                    {"Guard", "guard"},
                    {comp.isAutoProgress() ? "Auto:ON" : "Auto:OFF", comp.isAutoProgress() ? "progress off" : "progress on"},
                    {comp.isSitting() ? "Stand" : "Sit", comp.isSitting() ? "stand" : "sit"},
                    {"Armor", "armor"},
                    {"Eat", "eat"},
            };
            int bx = left + 8;
            for (String[] pair : quickCmds) {
                Button q = Button.builder(
                                Component.literal(pair[0]),
                                btn -> sendBotCommand("twilight action " + bid + " " + pair[1], false)
                        )
                        .bounds(bx, btnY, 62, 18)
                        .build();
                q.active = canControlSelected;
                this.addRenderableWidget(q);
                bx += 66;
            }
        }

        int footerY = Math.min(this.height - 28, inspectY + (selected.isPresent() ? 102 : 12));
        this.addRenderableWidget(
                Button.builder(
                                Component.literal("Party HUD: " + (CompanionPartyHud.isVisible() ? "ON" : "OFF")),
                                btn -> {
                                    CompanionPartyHud.toggleVisible();
                                    populateDashboard();
                                }
                        )
                        .bounds(left, footerY, 130, 20)
                        .build()
        );
        this.addRenderableWidget(
                Button.builder(
                                Component.literal("Housing Studio"),
                                btn -> {
                                    if (this.minecraft != null) {
                                        this.minecraft.gui.setScreen(new TwilightHousingScreen(this, inspectedBotId));
                                    }
                                }
                        )
                        .bounds(left + 140, footerY, 124, 20)
                        .build()
        );
        this.addRenderableWidget(
                Button.builder(Component.literal("Done"), btn -> this.onClose())
                        .bounds(left + PANEL_WIDTH - 100, footerY, 100, 20)
                        .build()
        );
    }

    private Optional<CompanionEntity> findOnline(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return Optional.empty();
        }
        String norm = rawId.trim().toLowerCase();
        for (CompanionEntity comp : loadedCompanions) {
            if (comp.getBotId().equalsIgnoreCase(norm)) {
                return Optional.of(comp);
            }
            if (comp.getCustomName() != null && comp.getCustomName().getString().equalsIgnoreCase(norm)) {
                return Optional.of(comp);
            }
        }
        return Optional.empty();
    }

    private void sendBotCommand(String commandWithoutSlash, boolean closeAfter) {
        Minecraft mc = this.minecraft;
        if (mc != null && mc.player != null && mc.player.connection != null) {
            mc.player.connection.sendCommand(commandWithoutSlash);
            if (closeAfter) {
                mc.gui.setScreen(null);
            }
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        this.loadedCompanions = CompanionPartyHud.findLoadedCompanions(this.minecraft);

        graphics.centeredText(this.font, this.title, this.width / 2, 14, 0xFFFFFFFF);
        graphics.centeredText(
                this.font,
                Component.literal("Right-click a companion in-world to open her full 27-slot backpack | H = Toggle HUD"),
                this.width / 2,
                27,
                0xFFAAB4C8
        );

        int left = (this.width - PANEL_WIDTH) / 2;
        int startY = 44;
        CompanionSkinManager skins = CompanionSkinManager.getShared();

        for (int i = 0; i < bots.size(); i++) {
            BotProfile bot = bots.get(i);
            int rowY = startY + i * ROW_HEIGHT;
            Optional<CompanionEntity> online = findOnline(bot.getBotId());

            Identifier skinId = skins.resolveSkin(bot.getBotId());
            graphics.blit(skinId, left, rowY + 2, left + 16, rowY + 18, 8.0F / 64.0F, 16.0F / 64.0F, 8.0F / 64.0F, 16.0F / 64.0F);

            String label = bot.getDisplayName();
            if (online.isPresent()) {
                CompanionEntity c = online.get();
                String autoTag = c.isAutoProgress() ? " ★AUTO" : "";
                String stat = Math.round(c.getHealth()) + "❤  " + c.getHunger() + "🍖  [" + c.getMode().getWireName() + autoTag + "]";
                graphics.text(this.font, label, left + 22, rowY + 2, 0xFFFFFFFF);
                graphics.text(this.font, stat, left + 22, rowY + 12, 0xFF9BE8A8);
            } else {
                String ownerSuffix = bot.hasOwner() ? "Owner: " + bot.getOwner() : "Host";
                graphics.text(this.font, label + " (Offline — " + ownerSuffix + ")", left + 22, rowY + 6, 0xFF999999);
            }
        }

        Optional<CompanionEntity> selected = findOnline(inspectedBotId);
        if (selected.isPresent()) {
            CompanionEntity c = selected.get();
            int inspectY = startY + Math.max(1, bots.size()) * ROW_HEIGHT + 8;
            int boxH = 94;
            graphics.fill(left, inspectY, left + PANEL_WIDTH, inspectY + boxH, 0xB0161B26);
            graphics.outline(left, inspectY, PANEL_WIDTH, boxH, 0xAA6A7EA3);

            String titleName = (c.getCustomName() != null ? c.getCustomName().getString() : c.getBotId())
                    + " — Mode: " + c.getMode().getWireName().toUpperCase()
                    + " | Pos: (" + Math.round(c.getX()) + ", " + Math.round(c.getY()) + ", " + Math.round(c.getZ()) + ")";
            graphics.text(this.font, titleName, left + 8, inspectY + 6, 0xFFFFFFFF);

            // Health + Hunger summary line
            graphics.text(
                    this.font,
                    "HP: " + Math.round(c.getHealth()) + "/" + Math.round(c.getMaxHealth())
                            + "    Hunger: " + c.getHunger() + "/" + CompanionEntity.MAX_HUNGER,
                    left + 8,
                    inspectY + 18,
                    0xFFFFD6D6
            );

            // Equipment slots (Armor + Mainhand + Offhand)
            EquipmentSlot[] slots = {
                    EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND,
                    EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
            };
            int sx = left + 250;
            for (EquipmentSlot slot : slots) {
                graphics.fill(sx, inspectY + 16, sx + 18, inspectY + 34, 0x882A3142);
                graphics.outline(sx, inspectY + 16, 18, 18, 0x805C6B8A);
                ItemStack stack = c.getItemBySlot(slot);
                if (!stack.isEmpty()) {
                    graphics.item(stack, sx + 1, inspectY + 17);
                    graphics.itemDecorations(this.font, stack, sx + 1, inspectY + 17);
                }
                sx += 22;
            }

            // Note / Last Action
            String note = c.getSyncedStatusNote();
            String noteLine = note.isEmpty() ? "Last task: (idle)" : "Last task: " + note;
            if (noteLine.length() > 64) noteLine = noteLine.substring(0, 61) + "...";
            graphics.text(this.font, noteLine, left + 8, inspectY + 39, 0xFFB0C8FF);

            // Backpack inventory summary
            String invLine = "Bag: " + c.getSyncedInventorySummary();
            if (invLine.length() > 64) invLine = invLine.substring(0, 61) + "...";
            graphics.text(this.font, invLine, left + 8, inspectY + 52, 0xFFE6DCAA);
        }
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(parent);
        }
    }
}
