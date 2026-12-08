package com.quickmuffle.hud;

import com.mojang.blaze3d.vertex.PoseStack;
import com.quickmuffle.audio.PeakVolumeProtector;
import com.quickmuffle.audio.SoundGroup;
import com.quickmuffle.config.MuffleConfigManager;
import com.quickmuffle.input.QuickMuffleInputHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;

import java.util.List;

/**
 * Combat-ready crosshair-side HUD overlay rendered at 50% compact scale to minimize view obstruction,
 * showing up to 3 frozen sound group cards, the Peak Volume Protection bar ([4]), and a compact hint bar.
 */
public class QuickMuffleHudOverlay implements IGuiOverlay {
    private static final float HUD_SCALE = 0.5F;
    private static final int CROSSHAIR_OFFSET_X = 12;
    private static final int SCREEN_EDGE_MARGIN = 4;

    // All logical dimensions are even so 0.5F scaling lands cleanly on integer screen pixels
    private static final int CARD_WIDTH = 172;
    private static final int CARD_HEIGHT = 28;
    private static final int EMPTY_CARD_HEIGHT = 24;
    private static final int PROTECTION_BAR_HEIGHT = 22;
    private static final int CARD_GAP = 4;
    private static final int HINT_HEIGHT = 30;
    private static final int BORDER_THICKNESS = 2;

    // 10 bars * (2px width + 2px gap) - 2px = 38px -> exact 1px bar + 1px gap on screen at 0.5F
    private static final int SPECTRUM_BAR_COUNT = 10;
    private static final int SPECTRUM_BAR_WIDTH = 2;
    private static final int SPECTRUM_BAR_GAP = 2;
    private static final int SPECTRUM_MAX_HEIGHT = 16;

    // Color palette (ARGB)
    private static final int BG_UNSELECTED = 0xCC11161E;
    private static final int BORDER_UNSELECTED = 0xAA2B3544;
    private static final int BG_SELECTED = 0xE2122230;
    private static final int BORDER_SELECTED = 0xF538BDF8;
    private static final int INNER_GLOW_SELECTED = 0x2A38BDF8;
    private static final int ACCENT_SELECTED = 0xFF38BDF8;
    private static final int BG_HINT = 0xD40D1117;
    private static final int BORDER_HINT = 0xAA2B3544;

    private static final int TEXT_SELECTED = 0xFFF1F5F9;
    private static final int TEXT_NORMAL = 0xFFD0D8E4;
    private static final int TEXT_MUTED = 0xFF7D8896;
    private static final int TEXT_HINT = 0xFFCBD5E1;

    private static final int SPECTRUM_GRAY = 0xFF4F5966;
    private static final int SPECTRUM_GREEN_LOW = 0xFF10B981;
    private static final int SPECTRUM_GREEN_HIGH = 0xFF34D399;
    private static final int SPECTRUM_ORANGE = 0xFFFF7A45;
    private static final int SPECTRUM_RED = 0xFFFF3B47;

    private static final int PROT_TRACK_BG = 0xCC1E293B;
    private static final int PROT_TRACK_BORDER = 0x88334155;
    private static final int PROT_ON_CYAN = 0xFF38BDF8;
    private static final int PROT_ON_GREEN = 0xFF34D399;
    private static final int PROT_TRIGGER_BORDER = 0xF5FF5A36;
    private static final int PROT_TRIGGER_GLOW = 0x38FF5A36;

    private final QuickMuffleInputHandler inputHandler;
    private final PeakVolumeProtector peakProtector;

    public QuickMuffleHudOverlay(QuickMuffleInputHandler inputHandler, PeakVolumeProtector peakProtector) {
        this.inputHandler = inputHandler;
        this.peakProtector = peakProtector;
    }

    @Override
    public void render(ForgeGui gui, GuiGraphics graphics, float partialTick, int screenWidth, int screenHeight) {
        Minecraft mc = Minecraft.getInstance();
        inputHandler.updateActiveState(mc);

        if (!inputHandler.isHudActive() || mc.screen != null || mc.options.hideGui) {
            return;
        }

        Font font = mc.font;
        List<SoundGroup> cards = inputHandler.getFrozenSnapshot();
        int selectedIndex = inputHandler.getSelectedIndex();
        boolean protectionFocused = inputHandler.isProtectionFocused();
        long nowMs = System.currentTimeMillis();

        int cardsBlockHeight = cards.isEmpty()
                ? EMPTY_CARD_HEIGHT
                : (cards.size() * CARD_HEIGHT + (cards.size() - 1) * CARD_GAP);
        int totalHeight = cardsBlockHeight + CARD_GAP + PROTECTION_BAR_HEIGHT + CARD_GAP + HINT_HEIGHT;

        // Compute screen-space anchor to the right of crosshair and clamp cleanly within screen bounds
        int centerX = screenWidth / 2;
        int centerY = screenHeight / 2;
        float scaledWidth = CARD_WIDTH * HUD_SCALE;
        float scaledHeight = totalHeight * HUD_SCALE;

        float anchorX = centerX + CROSSHAIR_OFFSET_X;
        if (anchorX + scaledWidth + SCREEN_EDGE_MARGIN > screenWidth) {
            anchorX = Math.max(SCREEN_EDGE_MARGIN, screenWidth - scaledWidth - SCREEN_EDGE_MARGIN);
        }

        float halfScaledHeight = scaledHeight * 0.5F;
        float minAnchorY = SCREEN_EDGE_MARGIN + halfScaledHeight;
        float maxAnchorY = Math.max(minAnchorY, screenHeight - SCREEN_EDGE_MARGIN - halfScaledHeight);
        float anchorY = Math.max(minAnchorY, Math.min((float) centerY, maxAnchorY));

        // Snap anchor to integer pixels and local origin to even logical pixels for razor-sharp 1px screen borders
        float snappedAnchorX = Math.round(anchorX);
        float snappedAnchorY = Math.round(anchorY);
        int localX = 0;
        int localStartY = -((totalHeight / 2) & ~1);

        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(snappedAnchorX, snappedAnchorY, 0.0F);
        pose.scale(HUD_SCALE, HUD_SCALE, 1.0F);

        if (cards.isEmpty()) {
            drawRoundedPanel(graphics, localX, localStartY, CARD_WIDTH, EMPTY_CARD_HEIGHT, BG_UNSELECTED, BORDER_UNSELECTED, BORDER_THICKNESS);
            Component emptyText = Component.translatable("quickmuffle.hud.empty");
            drawCenteredScaledText(graphics, font, emptyText, localX + CARD_WIDTH / 2, localStartY + (EMPTY_CARD_HEIGHT - 8) / 2, CARD_WIDTH - 14, TEXT_HINT);
        } else {
            for (int i = 0; i < cards.size(); i++) {
                int cardY = localStartY + i * (CARD_HEIGHT + CARD_GAP);
                renderCard(graphics, font, cards.get(i), i, !protectionFocused && i == selectedIndex, localX, cardY, nowMs);
            }
        }

        int protectionY = localStartY + cardsBlockHeight + CARD_GAP;
        renderPeakProtectionBar(graphics, font, localX, protectionY, protectionFocused, nowMs);

        int hintY = protectionY + PROTECTION_BAR_HEIGHT + CARD_GAP;
        drawHintBar(graphics, font, localX, hintY);

        pose.popPose();
    }

    private void renderCard(
            GuiGraphics graphics,
            Font font,
            SoundGroup group,
            int index,
            boolean selected,
            int x,
            int y,
            long nowMs
    ) {
        int bgColor = selected ? BG_SELECTED : BG_UNSELECTED;
        int borderColor = selected ? BORDER_SELECTED : BORDER_UNSELECTED;
        drawRoundedPanel(graphics, x, y, CARD_WIDTH, CARD_HEIGHT, bgColor, borderColor, BORDER_THICKNESS);

        if (selected) {
            graphics.fill(x + 2, y + 2, x + CARD_WIDTH - 2, y + 4, INNER_GLOW_SELECTED);
            graphics.fill(x + 2, y + 3, x + 4, y + CARD_HEIGHT - 3, ACCENT_SELECTED);
        }

        // 1. Slot index (1-3)
        String indexText = Integer.toString(index + 1);
        int indexColor = selected ? ACCENT_SELECTED : 0xFF64748B;
        graphics.drawString(font, indexText, x + 6, y + 10, indexColor, false);

        // 2. 16x16 Source icon (scales cleanly with PoseStack while keeping Z=1.0F depth intact)
        ItemStack icon = SoundIconCache.getIcon(group);
        graphics.renderFakeItem(icon, x + 14, y + 6);

        // 3. Localized display name (ellipsis-truncated)
        int nameX = x + 34;
        int nameMaxWidth = 60;
        String rawName = group.getDisplayName().getString();
        String clippedName = clipWithEllipsis(font, rawName, nameMaxWidth);
        int nameColor = group.isMuted() ? TEXT_MUTED : (selected ? TEXT_SELECTED : TEXT_NORMAL);
        graphics.drawString(font, clippedName, nameX, y + 10, nameColor, false);

        // 4. Dynamic 3-color live spectrum bars
        int spectrumX = x + 97;
        int spectrumBottomY = y + CARD_HEIGHT - 6;
        renderSpectrumBars(graphics, group, spectrumX, spectrumBottomY, nowMs);

        // 5. Right-aligned volume percentage or muted label
        boolean muted = group.isMuted() || group.getEffectiveVolume() <= 0.001F;
        String valueText = muted
                ? Component.translatable("quickmuffle.hud.muted").getString()
                : (Math.round(group.getEffectiveVolume() * 100.0F) + "%");
        int valueColor = resolveValueTextColor(group, nowMs);
        int valueWidth = font.width(valueText);
        graphics.drawString(font, valueText, x + CARD_WIDTH - 6 - valueWidth, y + 10, valueColor, false);
    }

    private void renderPeakProtectionBar(
            GuiGraphics graphics,
            Font font,
            int x,
            int y,
            boolean focused,
            long nowMs
    ) {
        boolean enabled = peakProtector.isEnabled();
        int thresholdDb = peakProtector.getThresholdDb();
        float triggerPulse = enabled ? peakProtector.getTriggerPulseIntensity(nowMs) : 0.0F;

        int bgColor = focused ? BG_SELECTED : BG_UNSELECTED;
        int baseBorder = focused ? BORDER_SELECTED : BORDER_UNSELECTED;
        int borderColor = triggerPulse > 0.01F ? lerpColor(baseBorder, PROT_TRIGGER_BORDER, triggerPulse) : baseBorder;

        drawRoundedPanel(graphics, x, y, CARD_WIDTH, PROTECTION_BAR_HEIGHT, bgColor, borderColor, BORDER_THICKNESS);

        if (triggerPulse > 0.01F) {
            int pulseAlpha = Math.round(0x38 * triggerPulse);
            int pulseFill = (pulseAlpha << 24) | (PROT_TRIGGER_GLOW & 0x00FFFFFF);
            graphics.fill(x + 2, y + 2, x + CARD_WIDTH - 2, y + PROTECTION_BAR_HEIGHT - 2, pulseFill);
        }

        if (focused) {
            graphics.fill(x + 2, y + 2, x + CARD_WIDTH - 2, y + 4, INNER_GLOW_SELECTED);
            graphics.fill(x + 2, y + 3, x + 4, y + PROTECTION_BAR_HEIGHT - 3, ACCENT_SELECTED);
        }

        // 1. Left: crisp shield icon + title + [4] key badge
        int shieldColor = !enabled
                ? SPECTRUM_GRAY
                : (triggerPulse > 0.01F ? lerpColor(PROT_ON_CYAN, SPECTRUM_ORANGE, triggerPulse) : (focused ? PROT_ON_CYAN : PROT_ON_GREEN));
        drawShieldIcon(graphics, x + 6, y + 6, shieldColor);

        Component titleComp = Component.translatable("quickmuffle.hud.protection.title");
        Component keyBadge = Component.literal(" [4]");
        int titleX = x + 18;
        int titleMaxWidth = 58;
        int titleColor = !enabled ? TEXT_MUTED : (focused ? TEXT_SELECTED : TEXT_NORMAL);
        int badgeColor = focused ? ACCENT_SELECTED : 0xFF64748B;
        drawTitleWithBadge(graphics, font, titleComp, keyBadge, titleX, y + 7, titleMaxWidth, titleColor, badgeColor);

        // 2. Middle: 40~100 dB threshold gauge bar
        int barX = x + 78;
        int barY = y + 8;
        int barWidth = 44;
        int barHeight = 6;
        renderThresholdGauge(graphics, barX, barY, barWidth, barHeight, thresholdDb, enabled, triggerPulse);

        // 3. Right: On/Off + dB reading
        Component statusText = enabled
                ? Component.translatable("quickmuffle.hud.protection.on", thresholdDb)
                : Component.translatable("quickmuffle.hud.protection.off", thresholdDb);
        int statusColor = !enabled
                ? TEXT_MUTED
                : (triggerPulse > 0.01F ? lerpColor(PROT_ON_GREEN, SPECTRUM_ORANGE, triggerPulse) : (focused ? 0xFF7DD3FC : 0xFF6EE7B7));
        drawRightAlignedScaledText(graphics, font, statusText, x + CARD_WIDTH - 6, y + 7, 44, statusColor);
    }

    private static void drawShieldIcon(GuiGraphics graphics, int x, int y, int color) {
        int inner = lerpColor(color, 0xFF0F172A, 0.45F);
        // 10x10 crisp vector-style pixel shield (2px strokes stay solid at 0.5F scale)
        graphics.fill(x + 2, y, x + 8, y + 2, color);
        graphics.fill(x, y + 2, x + 10, y + 6, color);
        graphics.fill(x + 1, y + 6, x + 9, y + 8, color);
        graphics.fill(x + 3, y + 8, x + 7, y + 10, color);
        // Inner core accent
        graphics.fill(x + 2, y + 2, x + 8, y + 6, inner);
        graphics.fill(x + 3, y + 6, x + 7, y + 8, inner);
        // Center acoustic wave bar inside shield (2px wide = 1px on screen)
        graphics.fill(x + 4, y + 3, x + 6, y + 7, color);
    }

    private static void renderThresholdGauge(
            GuiGraphics graphics,
            int x,
            int y,
            int width,
            int height,
            int thresholdDb,
            boolean enabled,
            float triggerPulse
    ) {
        graphics.fill(x, y, x + width, y + height, PROT_TRACK_BORDER);
        graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, PROT_TRACK_BG);

        float ratio = (float) (thresholdDb - MuffleConfigManager.MIN_PROTECTION_DB)
                / (float) (MuffleConfigManager.MAX_PROTECTION_DB - MuffleConfigManager.MIN_PROTECTION_DB);
        ratio = Math.max(0.0F, Math.min(1.0F, ratio));

        int innerWidth = width - 2;
        int fillWidth = Math.max(2, Math.round(innerWidth * ratio));

        int fillLeftColor;
        int fillRightColor;
        if (!enabled) {
            fillLeftColor = SPECTRUM_GRAY;
            fillRightColor = SPECTRUM_GRAY;
        } else if (triggerPulse > 0.01F) {
            fillLeftColor = lerpColor(PROT_ON_GREEN, SPECTRUM_ORANGE, triggerPulse);
            fillRightColor = lerpColor(PROT_ON_CYAN, SPECTRUM_RED, triggerPulse);
        } else {
            fillLeftColor = PROT_ON_GREEN;
            fillRightColor = PROT_ON_CYAN;
        }

        int midX = x + 1 + fillWidth / 2;
        graphics.fill(x + 1, y + 1, midX, y + height - 1, fillLeftColor);
        graphics.fill(midX, y + 1, x + 1 + fillWidth, y + height - 1, fillRightColor);

        // 2px logical thumb marker (= crisp 1px screen tick at 0.5F scale)
        int thumbX = Math.max(x + 1, Math.min(x + width - 3, x + fillWidth - 1));
        int thumbColor = enabled ? 0xFFF8FAFC : 0xFF64748B;
        graphics.fill(thumbX, y, thumbX + 2, y + height, thumbColor);
    }

    private void renderSpectrumBars(GuiGraphics graphics, SoundGroup group, int startX, int bottomY, long nowMs) {
        float decayedEnergy = group.getDecayedEnergy(nowMs);
        float effectiveScale = group.getEffectiveVolume();
        boolean muted = group.isMuted() || effectiveScale <= 0.001F;

        float[] samples = group.sampleSpectrumBars(SPECTRUM_BAR_COUNT, nowMs);
        float audibleLevel = decayedEnergy * effectiveScale;

        for (int i = 0; i < SPECTRUM_BAR_COUNT; i++) {
            int barX = startX + i * (SPECTRUM_BAR_WIDTH + SPECTRUM_BAR_GAP);

            if (muted || decayedEnergy < 0.03F) {
                int stubHeight = (muted && decayedEnergy > 0.15F && samples[i] > 0.45F) ? 4 : 2;
                graphics.fill(barX, bottomY - stubHeight, barX + SPECTRUM_BAR_WIDTH, bottomY, SPECTRUM_GRAY);
                continue;
            }

            float visualScale = 0.24F + 0.76F * effectiveScale;
            int barHeight = Math.max(2, Math.min(SPECTRUM_MAX_HEIGHT, 2 + Math.round(samples[i] * visualScale * (SPECTRUM_MAX_HEIGHT - 2))));
            // Keep bar height even for clean integer pixels at 0.5F
            barHeight = Math.max(2, barHeight & ~1);

            int bottomColor;
            int topColor;
            if (audibleLevel >= 0.45F) {
                float hotT = Math.min(1.0F, (audibleLevel - 0.45F) / 0.35F);
                bottomColor = lerpColor(SPECTRUM_ORANGE, SPECTRUM_RED, hotT * 0.45F);
                topColor = lerpColor(SPECTRUM_ORANGE, SPECTRUM_RED, 0.55F + hotT * 0.45F);
            } else if (audibleLevel >= 0.32F) {
                float blendT = (audibleLevel - 0.32F) / 0.13F;
                bottomColor = lerpColor(SPECTRUM_GREEN_LOW, SPECTRUM_ORANGE, blendT);
                topColor = lerpColor(SPECTRUM_GREEN_HIGH, SPECTRUM_RED, blendT * 0.75F);
            } else {
                bottomColor = SPECTRUM_GREEN_LOW;
                topColor = SPECTRUM_GREEN_HIGH;
            }

            graphics.fillGradient(barX, bottomY - barHeight, barX + SPECTRUM_BAR_WIDTH, bottomY, topColor, bottomColor);
        }
    }

    private int resolveValueTextColor(SoundGroup group, long nowMs) {
        if (group.isMuted() || group.getEffectiveVolume() <= 0.001F) {
            return TEXT_MUTED;
        }
        float audible = group.getDecayedEnergy(nowMs) * group.getEffectiveVolume();
        if (audible >= 0.45F) {
            return 0xFFFF6B6B;
        }
        if (group.getEffectiveVolume() < 0.999F) {
            return 0xFF6EE7B7;
        }
        return TEXT_SELECTED;
    }

    private void drawHintBar(GuiGraphics graphics, Font font, int x, int y) {
        drawRoundedPanel(graphics, x, y, CARD_WIDTH, HINT_HEIGHT, BG_HINT, BORDER_HINT, BORDER_THICKNESS);
        Component line1 = Component.translatable("quickmuffle.hud.hints.line1");
        Component line2 = Component.translatable("quickmuffle.hud.hints.line2");

        // Render both lines at crisp 1.0F local scale (no secondary downscaling below 1.0F)
        int centerX = x + CARD_WIDTH / 2;
        int w1 = font.width(line1);
        int w2 = font.width(line2);
        graphics.drawString(font, line1, centerX - w1 / 2, y + 6, TEXT_HINT, false);
        graphics.drawString(font, line2, centerX - w2 / 2, y + 17, TEXT_HINT, false);
    }

    private static void drawRoundedPanel(
            GuiGraphics graphics,
            int x,
            int y,
            int width,
            int height,
            int bgColor,
            int borderColor,
            int borderThickness
    ) {
        int b = Math.max(1, borderThickness);
        // Fill rounded interior
        graphics.fill(x + b, y + b, x + width - b, y + height - b, bgColor);

        // Top & bottom borders (2px logical = crisp 1px on screen at 0.5F)
        graphics.fill(x + b, y, x + width - b, y + b, borderColor);
        graphics.fill(x + b, y + height - b, x + width - b, y + height, borderColor);

        // Left & right borders
        graphics.fill(x, y + b, x + b, y + height - b, borderColor);
        graphics.fill(x + width - b, y + b, x + width, y + height - b, borderColor);

        // Close diagonal corner bevel pixels cleanly when borderThickness >= 2
        if (b >= 2) {
            graphics.fill(x + 1, y + 1, x + 2, y + 2, borderColor);
            graphics.fill(x + width - 2, y + 1, x + width - 1, y + 2, borderColor);
            graphics.fill(x + 1, y + height - 2, x + 2, y + height - 1, borderColor);
            graphics.fill(x + width - 2, y + height - 2, x + width - 1, y + height - 1, borderColor);
        }
    }

    private static void drawTitleWithBadge(
            GuiGraphics graphics,
            Font font,
            Component title,
            Component badge,
            int x,
            int y,
            int maxWidth,
            int titleColor,
            int badgeColor
    ) {
        int titleW = font.width(title);
        int badgeW = font.width(badge);
        int totalW = titleW + badgeW;
        if (totalW <= maxWidth) {
            graphics.drawString(font, title, x, y, titleColor, false);
            graphics.drawString(font, badge, x + titleW, y, badgeColor, false);
            return;
        }
        float scale = Math.max(0.60F, (float) maxWidth / (float) totalW);
        graphics.pose().pushPose();
        graphics.pose().translate(x, y + 4.0F, 0.0F);
        graphics.pose().scale(scale, scale, 1.0F);
        graphics.drawString(font, title, 0, -4, titleColor, false);
        graphics.drawString(font, badge, titleW, -4, badgeColor, false);
        graphics.pose().popPose();
    }

    private static void drawRightAlignedScaledText(
            GuiGraphics graphics,
            Font font,
            Component text,
            int rightX,
            int y,
            int maxWidth,
            int color
    ) {
        int rawWidth = font.width(text);
        if (rawWidth <= maxWidth) {
            graphics.drawString(font, text, rightX - rawWidth, y, color, false);
            return;
        }
        float scale = Math.max(0.60F, (float) maxWidth / (float) rawWidth);
        graphics.pose().pushPose();
        graphics.pose().translate(rightX, y + 4.0F, 0.0F);
        graphics.pose().scale(scale, scale, 1.0F);
        graphics.drawString(font, text, -rawWidth, -4, color, false);
        graphics.pose().popPose();
    }

    private static void drawCenteredScaledText(
            GuiGraphics graphics,
            Font font,
            Component text,
            int centerX,
            int y,
            int maxWidth,
            int color
    ) {
        int rawWidth = font.width(text);
        if (rawWidth <= maxWidth) {
            graphics.drawString(font, text, centerX - rawWidth / 2, y, color, false);
            return;
        }
        float scale = Math.max(0.55F, (float) maxWidth / (float) rawWidth);
        graphics.pose().pushPose();
        graphics.pose().translate(centerX, y + 4.0F, 0.0F);
        graphics.pose().scale(scale, scale, 1.0F);
        graphics.drawString(font, text, -rawWidth / 2, -4, color, false);
        graphics.pose().popPose();
    }

    private static String clipWithEllipsis(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "...";
        int ellipsisWidth = font.width(ellipsis);
        String trimmed = font.plainSubstrByWidth(text, Math.max(1, maxWidth - ellipsisWidth));
        return trimmed + ellipsis;
    }

    private static int lerpColor(int argbA, int argbB, float t) {
        float clamped = Math.max(0.0F, Math.min(1.0F, t));
        int aA = (argbA >>> 24) & 0xFF;
        int rA = (argbA >>> 16) & 0xFF;
        int gA = (argbA >>> 8) & 0xFF;
        int bA = argbA & 0xFF;

        int aB = (argbB >>> 24) & 0xFF;
        int rB = (argbB >>> 16) & 0xFF;
        int gB = (argbB >>> 8) & 0xFF;
        int bB = argbB & 0xFF;

        int a = Math.round(aA + (aB - aA) * clamped);
        int r = Math.round(rA + (rB - rA) * clamped);
        int g = Math.round(gA + (gB - gA) * clamped);
        int b = Math.round(bA + (bB - bA) * clamped);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
