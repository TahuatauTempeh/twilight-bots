package com.twilight.bots.client;

import com.twilight.bots.companion.CompanionEntity;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Compact corner Party Status HUD showing each active companion's skin face portrait,
 * name, mode badge, Health bar, Hunger bar, and currently held item.
 * Toggleable with hotkey (H by default) or from the Companion Dashboard (K).
 */
public final class CompanionPartyHud {
    private static volatile boolean visible = true;

    private CompanionPartyHud() {
    }

    public static boolean isVisible() {
        return visible;
    }

    public static boolean toggleVisible() {
        visible = !visible;
        return visible;
    }

    public static List<CompanionEntity> findLoadedCompanions(Minecraft mc) {
        if (mc == null || mc.level == null) {
            return List.of();
        }
        List<CompanionEntity> list = new ArrayList<>();
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof CompanionEntity comp && comp.isAlive() && !comp.isRemoved()) {
                list.add(comp);
            }
        }
        list.sort(Comparator.comparing(CompanionEntity::getBotId));
        return list;
    }

    public static void render(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (!visible || mc.player == null || mc.level == null) {
            return;
        }
        if (mc.gui.screen() != null) {
            return;
        }

        List<CompanionEntity> companions = findLoadedCompanions(mc);
        if (companions.isEmpty()) {
            return;
        }

        int x = 8;
        int y = 8;
        int cardW = 166;
        int cardH = 38;
        CompanionSkinManager skins = CompanionSkinManager.getShared();

        for (CompanionEntity comp : companions) {
            if (y + cardH > graphics.guiHeight() - 28) {
                break;
            }
            // Background + border
            graphics.fill(x, y, x + cardW, y + cardH, 0xA814161F);
            graphics.outline(x, y, cardW, cardH, 0x805C6B8A);

            // Skin face portrait (16x16)
            Identifier skinId = skins.resolveSkin(comp.getBotId());
            graphics.blit(skinId, x + 5, y + 5, x + 21, y + 21, 8.0F / 64.0F, 16.0F / 64.0F, 8.0F / 64.0F, 16.0F / 64.0F);
            graphics.outline(x + 4, y + 4, 18, 18, 0xFF3E4A61);

            // Name & Mode (clamp name width so it never collides with the mode badge)
            String mode = comp.getMode().getWireName().toUpperCase();
            String badge = comp.isAutoProgress() ? ("AUTO·" + mode) : mode;
            int badgeWidth = mc.font.width(badge);
            int badgeX = x + cardW - badgeWidth - 24;
            int maxNameWidth = Math.max(24, badgeX - (x + 26) - 4);
            String name = comp.getCustomName() != null ? comp.getCustomName().getString() : comp.getBotId();
            name = mc.font.plainSubstrByWidth(name, maxNameWidth);
            graphics.text(mc.font, name, x + 26, y + 5, 0xFFFFFFFF);
            int modeColor = comp.isAutoProgress() ? 0xFF72FF9F : modeColor(mode);
            graphics.text(mc.font, badge, badgeX, y + 5, modeColor);

            // Held mainhand item preview
            ItemStack mainHand = comp.getMainHandItem();
            if (!mainHand.isEmpty()) {
                graphics.item(mainHand, x + cardW - 20, y + 11);
                graphics.itemDecorations(mc.font, mainHand, x + cardW - 20, y + 11);
            }

            // HP bar
            float maxHp = Math.max(1.0F, comp.getMaxHealth());
            float hp = Math.max(0.0F, Math.min(maxHp, comp.getHealth()));
            int barX = x + 26;
            int barW = 112;
            int hpFill = Math.round((hp / maxHp) * barW);
            graphics.fill(barX, y + 17, barX + barW, y + 23, 0xCC2A1A1E);
            graphics.fill(barX, y + 17, barX + hpFill, y + 23, hp > maxHp * 0.4F ? 0xFFE05263 : 0xFFFF3333);
            String hpLabel = Math.round(hp) + "❤";
            graphics.text(mc.font, hpLabel, barX + barW - mc.font.width(hpLabel), y + 15, 0xFFFFD1D6);

            // Hunger bar
            int hunger = Math.max(0, Math.min(CompanionEntity.MAX_HUNGER, comp.getHunger()));
            int foodFill = Math.round((hunger / (float) CompanionEntity.MAX_HUNGER) * barW);
            graphics.fill(barX, y + 27, barX + barW, y + 32, 0xCC241E14);
            graphics.fill(barX, y + 27, barX + foodFill, y + 32, 0xFFE69D38);
            graphics.text(mc.font, hunger + "🍖", barX + barW - mc.font.width(hunger + "🍖"), y + 25, 0xFFFFE5BA);

            y += cardH + 5;
        }
    }

    private static int modeColor(String mode) {
        return switch (mode) {
            case "FOLLOW", "COME" -> 0xFF7CE8FF;
            case "GUARD", "ATTACK" -> 0xFFFF7B7B;
            case "MINE", "DIG", "CRAFT", "SMELT", "FARM" -> 0xFF8CFF9E;
            case "SLEEP" -> 0xFFB8A3FF;
            default -> 0xFFD0D6E2;
        };
    }
}
