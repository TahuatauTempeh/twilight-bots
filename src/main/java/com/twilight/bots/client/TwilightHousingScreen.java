package com.twilight.bots.client;

import com.twilight.bots.companion.CompanionEntity;
import com.twilight.bots.companion.survival.BuildMaterialPlanner;
import com.twilight.bots.companion.survival.NbtBlueprint;
import com.twilight.bots.companion.survival.NbtBlueprintLibrary;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Detailed Housing & `.nbt` Blueprint Studio GUI:
 * - Browses both player `.nbt` files (`config/twilight-bots/blueprints/*.nbt`) and built-in vanilla houses
 * - Shows a clear per-item ingredient breakdown (`Have` vs `Need` vs `Missing`) with Minecraft item icons
 * - Lets the player confirm before the companion auto-gathers missing blocks and builds!
 */
public final class TwilightHousingScreen extends Screen {
    private static final int PANEL_W = 456;
    private static final int PANEL_H = 266;
    private static final int LEFT_W = 178;
    private static final int RIGHT_W = 268;
    private static final int HOUSES_PER_PAGE = 6;
    private static final int ITEMS_PER_PAGE = 7;

    private enum FilterMode {
        ALL("All"),
        CUSTOM("My .nbt"),
        VANILLA("Vanilla");

        final String label;

        FilterMode(String label) {
            this.label = label;
        }
    }

    private final Screen parent;
    private String selectedBotId;
    private FilterMode filterMode = FilterMode.ALL;
    private List<NbtBlueprint> allBlueprints = List.of();
    private List<NbtBlueprint> filteredBlueprints = List.of();
    private NbtBlueprint selectedBlueprint;
    private int housePage = 0;
    private int itemPage = 0;

    public TwilightHousingScreen(Screen parent, String initialBotId) {
        super(Component.literal("Twilight Housing Studio"));
        this.parent = parent;
        this.selectedBotId = initialBotId == null ? "" : initialBotId;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        super.init();
        reloadBlueprints();
        populateHousingWidgets();
    }

    private void reloadBlueprints() {
        this.allBlueprints = NbtBlueprintLibrary.listAll();
        applyFilter();
    }

    private void applyFilter() {
        List<NbtBlueprint> list = new ArrayList<>();
        for (NbtBlueprint bp : allBlueprints) {
            boolean include = switch (filterMode) {
                case ALL -> true;
                case CUSTOM -> bp.customFile();
                case VANILLA -> !bp.customFile();
            };
            if (include) {
                list.add(bp);
            }
        }
        this.filteredBlueprints = list;
        int totalPages = Math.max(1, (int) Math.ceil(filteredBlueprints.size() / (double) HOUSES_PER_PAGE));
        if (housePage >= totalPages) {
            housePage = Math.max(0, totalPages - 1);
        }
        if (selectedBlueprint == null || filteredBlueprints.stream().noneMatch(b -> b.id().equals(selectedBlueprint.id()))) {
            selectedBlueprint = filteredBlueprints.isEmpty() ? null : filteredBlueprints.getFirst();
            itemPage = 0;
        }
    }

    private void populateHousingWidgets() {
        this.clearWidgets();
        int left = (this.width - PANEL_W) / 2;
        int top = (this.height - PANEL_H) / 2;

        List<CompanionEntity> activeBots = CompanionPartyHud.findLoadedCompanions(this.minecraft);
        CompanionEntity currentBot = resolveSelectedCompanion(activeBots);
        if (currentBot != null) {
            selectedBotId = currentBot.getBotId();
        } else if (selectedBotId.isBlank()) {
            selectedBotId = "tahucchi";
        }

        // Top controls bar
        String botLabel = currentBot != null
                ? ("Bot: " + (currentBot.getCustomName() != null ? currentBot.getCustomName().getString() : currentBot.getBotId()))
                : ("Bot: " + (selectedBotId.isBlank() ? "none" : selectedBotId) + " (Offline)");
        this.addRenderableWidget(
                Button.builder(Component.literal(botLabel), btn -> {
                            if (!activeBots.isEmpty()) {
                                int idx = 0;
                                for (int i = 0; i < activeBots.size(); i++) {
                                    if (activeBots.get(i).getBotId().equalsIgnoreCase(selectedBotId)) {
                                        idx = (i + 1) % activeBots.size();
                                        break;
                                    }
                                }
                                selectedBotId = activeBots.get(idx).getBotId();
                                populateHousingWidgets();
                            }
                        })
                        .bounds(left + 4, top + 24, 150, 18)
                        .build()
        );

        this.addRenderableWidget(
                Button.builder(Component.literal("Refresh .nbt"), btn -> {
                            reloadBlueprints();
                            populateHousingWidgets();
                        })
                        .bounds(left + PANEL_W - 180, top + 24, 86, 18)
                        .build()
        );
        this.addRenderableWidget(
                Button.builder(Component.literal("Open Folder"), btn -> openBlueprintsFolder())
                        .bounds(left + PANEL_W - 90, top + 24, 86, 18)
                        .build()
        );

        // Left filter tabs (All | My .nbt | Vanilla)
        int tabX = left + 4;
        int tabY = top + 48;
        int tabW = 56;
        for (FilterMode mode : FilterMode.values()) {
            String txt = mode == filterMode ? ("[" + mode.label + "]") : mode.label;
            this.addRenderableWidget(
                    Button.builder(Component.literal(txt), btn -> {
                                this.filterMode = mode;
                                this.housePage = 0;
                                applyFilter();
                                populateHousingWidgets();
                            })
                            .bounds(tabX, tabY, tabW, 18)
                            .build()
            );
            tabX += tabW + 3;
        }

        // Blueprint rows (6 per page)
        int startIdx = housePage * HOUSES_PER_PAGE;
        int endIdx = Math.min(filteredBlueprints.size(), startIdx + HOUSES_PER_PAGE);
        int rowY = top + 72;
        for (int i = startIdx; i < endIdx; i++) {
            NbtBlueprint bp = filteredBlueprints.get(i);
            boolean isSel = selectedBlueprint != null && bp.id().equals(selectedBlueprint.id());
            String prefix = bp.customFile() ? "[.nbt] " : "";
            String shortName = prefix + bp.displayName();
            if (shortName.length() > 21) {
                shortName = shortName.substring(0, 19) + "..";
            }
            String btnText = isSel ? ("> " + shortName) : shortName;
            this.addRenderableWidget(
                    Button.builder(Component.literal(btnText), btn -> {
                                this.selectedBlueprint = bp;
                                this.itemPage = 0;
                                populateHousingWidgets();
                            })
                            .bounds(left + 6, rowY, LEFT_W - 8, 20)
                            .build()
            );
            rowY += 23;
        }

        // Left pagination
        int totalHousePages = Math.max(1, (int) Math.ceil(filteredBlueprints.size() / (double) HOUSES_PER_PAGE));
        Button prevHouseBtn = Button.builder(Component.literal("<"), btn -> {
                    if (housePage > 0) {
                        housePage--;
                        populateHousingWidgets();
                    }
                })
                .bounds(left + 6, top + 216, 28, 18)
                .build();
        prevHouseBtn.active = housePage > 0;
        this.addRenderableWidget(prevHouseBtn);

        Button nextHouseBtn = Button.builder(Component.literal(">"), btn -> {
                    if (housePage + 1 < totalHousePages) {
                        housePage++;
                        populateHousingWidgets();
                    }
                })
                .bounds(left + LEFT_W - 30, top + 216, 28, 18)
                .build();
        nextHouseBtn.active = housePage + 1 < totalHousePages;
        this.addRenderableWidget(nextHouseBtn);

        // Right panel controls (ingredient pagination + Confirm buttons)
        int rightX = left + LEFT_W + 10;
        Map<String, Integer> counts = currentBot != null ? currentBot.getSyncedInventoryCounts() : Map.of();
        BuildMaterialPlanner.MaterialReport report = selectedBlueprint != null
                ? BuildMaterialPlanner.analyze(selectedBlueprint, counts)
                : new BuildMaterialPlanner.MaterialReport(List.of(), 0, 0, 0);

        int totalItemPages = Math.max(1, (int) Math.ceil(report.entries().size() / (double) ITEMS_PER_PAGE));
        if (itemPage >= totalItemPages) {
            itemPage = Math.max(0, totalItemPages - 1);
        }

        Button prevItemBtn = Button.builder(Component.literal("<"), btn -> {
                    if (itemPage > 0) {
                        itemPage--;
                        populateHousingWidgets();
                    }
                })
                .bounds(rightX + RIGHT_W - 72, top + 204, 28, 16)
                .build();
        prevItemBtn.active = itemPage > 0;
        this.addRenderableWidget(prevItemBtn);

        Button nextItemBtn = Button.builder(Component.literal(">"), btn -> {
                    if (itemPage + 1 < totalItemPages) {
                        itemPage++;
                        populateHousingWidgets();
                    }
                })
                .bounds(rightX + RIGHT_W - 34, top + 204, 28, 16)
                .build();
        nextItemBtn.active = itemPage + 1 < totalItemPages;
        this.addRenderableWidget(nextItemBtn);

        boolean canConfirm = currentBot != null && selectedBlueprint != null;
        Button confirmBtn = Button.builder(
                        Component.literal(report.isReady() ? "Confirm & Build" : "Gather & Build"),
                        btn -> {
                            if (canConfirm) {
                                sendBuildCommand("twilight action " + selectedBotId + " build_nbt " + selectedBlueprint.id());
                            }
                        })
                .bounds(rightX + 4, top + PANEL_H - 26, 102, 20)
                .build();
        confirmBtn.active = canConfirm;
        this.addRenderableWidget(confirmBtn);

        Button crosshairBtn = Button.builder(
                        Component.literal("At Crosshair"),
                        btn -> {
                            if (canConfirm) {
                                sendBuildCommand("twilight action " + selectedBotId + " build_nbt_look " + selectedBlueprint.id());
                            }
                        })
                .bounds(rightX + 110, top + PANEL_H - 26, 94, 20)
                .build();
        crosshairBtn.active = canConfirm;
        this.addRenderableWidget(crosshairBtn);

        this.addRenderableWidget(
                Button.builder(Component.literal("Back"), btn -> this.onClose())
                        .bounds(rightX + RIGHT_W - 56, top + PANEL_H - 26, 52, 20)
                        .build()
        );
    }

    private CompanionEntity resolveSelectedCompanion(List<CompanionEntity> active) {
        if (active == null || active.isEmpty()) {
            return null;
        }
        if (selectedBotId != null && !selectedBotId.isBlank()) {
            for (CompanionEntity c : active) {
                if (c.getBotId().equalsIgnoreCase(selectedBotId)) {
                    return c;
                }
            }
        }
        return active.getFirst();
    }

    private void sendBuildCommand(String cmd) {
        Minecraft mc = this.minecraft;
        if (mc != null && mc.player != null && mc.player.connection != null) {
            mc.player.connection.sendCommand(cmd);
            mc.gui.setScreen(null);
        }
    }

    private static void openBlueprintsFolder() {
        Path dir = NbtBlueprintLibrary.ensureBlueprintsDirExists().toAbsolutePath();
        try {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            String cmd = os.contains("mac") ? "open" : (os.contains("win") ? "explorer" : "xdg-open");
            new ProcessBuilder(cmd, dir.toString()).start();
        } catch (IOException ignored) {
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int left = (this.width - PANEL_W) / 2;
        int delta = scrollY > 0 ? -1 : (scrollY < 0 ? 1 : 0);
        if (delta != 0) {
            if (mouseX < left + LEFT_W + 6) {
                int total = Math.max(1, (int) Math.ceil(filteredBlueprints.size() / (double) HOUSES_PER_PAGE));
                int next = Math.max(0, Math.min(total - 1, housePage + delta));
                if (next != housePage) {
                    housePage = next;
                    populateHousingWidgets();
                    return true;
                }
            } else if (selectedBlueprint != null) {
                int totalItems = selectedBlueprint.requiredItems().size();
                int total = Math.max(1, (int) Math.ceil(totalItems / (double) ITEMS_PER_PAGE));
                int next = Math.max(0, Math.min(total - 1, itemPage + delta));
                if (next != itemPage) {
                    itemPage = next;
                    populateHousingWidgets();
                    return true;
                }
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        int left = (this.width - PANEL_W) / 2;
        int top = (this.height - PANEL_H) / 2;

        // Outer translucent backdrop
        graphics.fill(left - 6, top - 6, left + PANEL_W + 6, top + PANEL_H + 6, 0xCC0D111A);
        graphics.outline(left - 6, top - 6, PANEL_W + 12, PANEL_H + 12, 0xAA5A6F99);

        graphics.centeredText(this.font, "Twilight Housing Studio (.nbt Blueprints)", this.width / 2, top + 6, 0xFFFFFFFF);

        // Left house panel background
        graphics.fill(left + 2, top + 44, left + LEFT_W + 2, top + PANEL_H - 4, 0xAA151B28);
        graphics.outline(left + 2, top + 44, LEFT_W, PANEL_H - 48, 0x774A5A78);

        int totalHousePages = Math.max(1, (int) Math.ceil(filteredBlueprints.size() / (double) HOUSES_PER_PAGE));
        graphics.centeredText(
                this.font,
                "Page " + (housePage + 1) + "/" + totalHousePages,
                left + LEFT_W / 2,
                top + 221,
                0xFFBBC6DF
        );

        if (filteredBlueprints.isEmpty()) {
            graphics.centeredText(this.font, "No .nbt files yet", left + LEFT_W / 2, top + 115, 0xFFFFCC77);
            graphics.centeredText(this.font, "Click Open Folder", left + LEFT_W / 2, top + 130, 0xFFAAB4C8);
            graphics.centeredText(this.font, "to drop house .nbt", left + LEFT_W / 2, top + 142, 0xFFAAB4C8);
        }

        // Right details & ingredients panel
        int rightX = left + LEFT_W + 8;
        graphics.fill(rightX, top + 44, rightX + RIGHT_W, top + PANEL_H - 32, 0xAA151B28);
        graphics.outline(rightX, top + 44, RIGHT_W, PANEL_H - 76, 0x774A5A78);

        List<CompanionEntity> activeBots = CompanionPartyHud.findLoadedCompanions(this.minecraft);
        CompanionEntity comp = resolveSelectedCompanion(activeBots);

        if (selectedBlueprint != null) {
            String srcTag = selectedBlueprint.customFile() ? "[Device .nbt]" : "[Vanilla]";
            graphics.text(this.font, selectedBlueprint.displayName(), rightX + 8, top + 50, 0xFFFFFFFF);
            graphics.text(
                    this.font,
                    srcTag + "  Size: " + selectedBlueprint.dimensionsLabel() + "  Total: " + selectedBlueprint.totalBlocks() + " blocks",
                    rightX + 8,
                    top + 62,
                    0xFF99CCFF
            );

            Map<String, Integer> counts = comp != null ? comp.getSyncedInventoryCounts() : Map.of();
            BuildMaterialPlanner.MaterialReport report = BuildMaterialPlanner.analyze(selectedBlueprint, counts);

            String summaryTxt = report.isReady()
                    ? "Ready! All " + report.totalRequired() + " blocks are in her bag."
                    : "Have " + report.totalHave() + "/" + report.totalRequired() + " — Missing " + report.totalMissing() + " (auto-gathers first)";
            int summaryColor = report.isReady() ? 0xFF77FF99 : 0xFFFFCC66;
            graphics.text(this.font, summaryTxt, rightX + 8, top + 76, summaryColor);

            // Column header
            graphics.fill(rightX + 6, top + 89, rightX + RIGHT_W - 6, top + 90, 0x665A6F99);

            int start = itemPage * ITEMS_PER_PAGE;
            int end = Math.min(report.entries().size(), start + ITEMS_PER_PAGE);
            int y = top + 94;
            for (int i = start; i < end; i++) {
                BuildMaterialPlanner.MaterialStatus st = report.entries().get(i);
                ItemStack icon = resolveItemStack(st.itemId());
                graphics.item(icon, rightX + 8, y - 2);

                String cleanName = prettifyItemName(st.itemId(), icon);
                if (cleanName.length() > 18) {
                    cleanName = cleanName.substring(0, 16) + "..";
                }
                graphics.text(this.font, cleanName, rightX + 28, y + 2, 0xFFE6ECF8);

                String countText = st.have() + "/" + st.required();
                String statusText = st.satisfied() ? "Ready" : ("-" + st.missing());
                int statusColor = st.satisfied() ? 0xFF77EE88 : 0xFFFF7777;
                graphics.text(this.font, countText, rightX + 162, y + 2, 0xFFCCD6EE);
                graphics.text(this.font, statusText, rightX + 214, y + 2, statusColor);

                y += 16;
            }

            int totalItemPages = Math.max(1, (int) Math.ceil(report.entries().size() / (double) ITEMS_PER_PAGE));
            graphics.text(
                    this.font,
                    "Ingredients Page " + (itemPage + 1) + "/" + totalItemPages,
                    rightX + 8,
                    top + 208,
                    0xFFAAB8D4
            );
        } else {
            graphics.centeredText(this.font, "Select a house on the left", rightX + RIGHT_W / 2, top + 130, 0xFFAAAACC);
        }

        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    private static ItemStack resolveItemStack(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return new ItemStack(Items.COBBLESTONE);
        }
        Optional<Item> opt = BuiltInRegistries.ITEM.getOptional(Identifier.parse("minecraft:" + itemId));
        return opt.map(ItemStack::new).orElseGet(() -> new ItemStack(Items.OAK_PLANKS));
    }

    private static String prettifyItemName(String itemId, ItemStack stack) {
        if (stack != null && !stack.isEmpty() && !stack.is(Items.OAK_PLANKS)) {
            return stack.getHoverName().getString();
        }
        String raw = itemId.replace('_', ' ');
        if (raw.isEmpty()) return "Block";
        return Character.toUpperCase(raw.charAt(0)) + raw.substring(1);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(parent);
        }
    }
}
