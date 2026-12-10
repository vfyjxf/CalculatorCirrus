package dev.vfyjxf.cirrus.ui.workbench.copilot;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.bridge.WorldFacilityRegistry;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.WorkbenchFormatters;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Crisp pixel-snapped OreUI procedural icons, tinted controls, mini recipe flows,
 * and shared ownership/supply visual queries for the redesigned Decisions UI.
 */
public final class DecisionIcons {

    public enum ButtonTone {
        neutral, primary, success, accent, warning, danger;

        public OreUiPaint.ButtonTone toOreTone() {
            return switch (this) {
                case neutral -> OreUiPaint.ButtonTone.neutral;
                case primary, success -> OreUiPaint.ButtonTone.primary;
                case accent -> OreUiPaint.ButtonTone.accent;
                case warning -> OreUiPaint.ButtonTone.warning;
                case danger -> OreUiPaint.ButtonTone.danger;
            };
        }
    }

    public enum SlotBadge {
        none, checked, bag, supply, owned
    }

    public record SlotHit(
        Rect rect,
        StackKey resource,
        long amount,
        @Nullable Component roleLabel,
        @Nullable Component extraNote
    ) {}

    private DecisionIcons() {}

    public static void drawCheck(SceneCanvas canvas, int x, int y, int color) {
        canvas.fill(x, y + 3, 1, 1, color);
        canvas.fill(x + 1, y + 4, 1, 1, color);
        canvas.fill(x + 2, y + 5, 1, 1, color);
        canvas.fill(x + 3, y + 4, 1, 1, color);
        canvas.fill(x + 4, y + 3, 1, 1, color);
        canvas.fill(x + 5, y + 2, 1, 1, color);
        canvas.fill(x + 6, y + 1, 1, 1, color);
    }

    public static void drawCross(SceneCanvas canvas, int x, int y, int color) {
        for (int i = 0; i < 6; i++) {
            canvas.fill(x + i, y + i, 1, 1, color);
            canvas.fill(x + 5 - i, y + i, 1, 1, color);
        }
    }

    public static void drawChevron(SceneCanvas canvas, int x, int y, boolean up, int color) {
        if (up) {
            canvas.fill(x + 3, y, 1, 1, color);
            canvas.fill(x + 2, y + 1, 3, 1, color);
            canvas.fill(x + 1, y + 2, 2, 1, color);
            canvas.fill(x + 4, y + 2, 2, 1, color);
            canvas.fill(x, y + 3, 2, 1, color);
            canvas.fill(x + 5, y + 3, 2, 1, color);
        } else {
            canvas.fill(x, y, 2, 1, color);
            canvas.fill(x + 5, y, 2, 1, color);
            canvas.fill(x + 1, y + 1, 2, 1, color);
            canvas.fill(x + 4, y + 1, 2, 1, color);
            canvas.fill(x + 2, y + 2, 3, 1, color);
            canvas.fill(x + 3, y + 3, 1, 1, color);
        }
    }

    public static void drawMiniArrowRight(SceneCanvas canvas, int x, int y, int color) {
        canvas.fill(x, y + 3, 5, 1, color);
        canvas.fill(x + 4, y + 2, 2, 3, color);
        canvas.fill(x + 6, y + 3, 1, 1, color);
        canvas.fill(x + 4, y + 1, 1, 1, color);
        canvas.fill(x + 4, y + 5, 1, 1, color);
    }

    public static void drawDashedArrowRight(SceneCanvas canvas, int x1, int x2, int y, int color) {
        int end = Math.max(x1, x2 - 4);
        for (int cx = x1; cx < end; cx += 5) {
            int seg = Math.min(3, end - cx);
            if (seg > 0) {
                canvas.fill(cx, y, seg, 1, color);
            }
        }
        int tip = Math.max(x1 + 2, x2 - 1);
        canvas.fill(tip - 2, y - 2, 1, 5, color);
        canvas.fill(tip - 1, y - 1, 1, 3, color);
        canvas.fill(tip, y, 1, 1, color);
    }

    /** Crisp 9x9 pixel scissors glyph for base-supply cutoff diagrams. */
    public static void drawScissors(SceneCanvas canvas, int x, int y, int color) {
        // Upper and lower handle rings
        canvas.strokeRect(x, y, 3, 3, color, 1);
        canvas.strokeRect(x, y + 6, 3, 3, color, 1);
        // Crossing blades
        canvas.fill(x + 3, y + 2, 1, 1, color);
        canvas.fill(x + 3, y + 6, 1, 1, color);
        canvas.fill(x + 4, y + 3, 1, 3, color);
        canvas.fill(x + 5, y + 4, 1, 1, color);
        canvas.fill(x + 6, y + 3, 1, 1, color);
        canvas.fill(x + 7, y + 2, 1, 1, color);
        canvas.fill(x + 8, y + 1, 1, 1, color);
        canvas.fill(x + 6, y + 5, 1, 1, color);
        canvas.fill(x + 7, y + 6, 1, 1, color);
        canvas.fill(x + 8, y + 7, 1, 1, color);
    }

    public static void drawSearchLoupe(SceneCanvas canvas, int x, int y, int color) {
        canvas.strokeRect(x, y, 5, 5, color, 1);
        canvas.fill(x + 4, y + 4, 2, 1, color);
        canvas.fill(x + 5, y + 5, 2, 1, color);
        canvas.fill(x + 6, y + 6, 1, 1, color);
    }

    /** Crisp 9x9 pixel-art backpack / pouch icon for in-bag inventory items. */
    public static void drawBagIcon(SceneCanvas canvas, int x, int y, CirrusPalette palette) {
        int outline = OreUiPaint.outerInk(palette);
        int fill = palette.costS();
        int hi = OreUiPaint.lighten(fill, 0.30f);
        int shade = OreUiPaint.darken(fill, 0.28f);
        int clasp = OreUiPaint.lighten(palette.advisoryDiscouraged(), 0.35f);
        // Top handle strap
        canvas.fill(x + 3, y, 3, 1, outline);
        canvas.fill(x + 2, y + 1, 1, 1, outline);
        canvas.fill(x + 6, y + 1, 1, 1, outline);
        canvas.fill(x + 3, y + 1, 3, 1, hi);
        // Satchel outline & body
        canvas.fill(x + 1, y + 2, 7, 1, outline);
        canvas.fill(x + 1, y + 3, 1, 5, outline);
        canvas.fill(x + 7, y + 3, 1, 5, outline);
        canvas.fill(x + 2, y + 8, 5, 1, outline);
        // Upper flap
        canvas.fill(x + 2, y + 3, 5, 1, hi);
        canvas.fill(x + 2, y + 4, 5, 1, shade);
        // Lower body
        canvas.fill(x + 2, y + 5, 5, 2, fill);
        canvas.fill(x + 2, y + 7, 5, 1, shade);
        // Center gold buckle clasp
        canvas.fill(x + 4, y + 4, 1, 2, clasp);
    }

    private static void fillOverlay(GuiGraphics graphics, int x, int y, int w, int h, int color) {
        graphics.fill(x, y, x + w, y + h, color);
    }

    /** Crisp 7x7 mini backpack corner badge rendered above 3D item depth. */
    private static void drawMiniBagOverlay(GuiGraphics g, int x, int y, CirrusPalette palette) {
        int outline = OreUiPaint.outerInk(palette);
        int fill = palette.costS();
        int hi = OreUiPaint.lighten(fill, 0.30f);
        int shade = OreUiPaint.darken(fill, 0.25f);
        int clasp = OreUiPaint.lighten(palette.advisoryDiscouraged(), 0.35f);
        fillOverlay(g, x + 2, y, 3, 1, outline);
        fillOverlay(g, x, y + 1, 7, 6, outline);
        fillOverlay(g, x + 1, y + 2, 5, 1, hi);
        fillOverlay(g, x + 1, y + 3, 5, 2, fill);
        fillOverlay(g, x + 1, y + 5, 5, 1, shade);
        fillOverlay(g, x + 3, y + 3, 1, 2, clasp);
    }

    /** Crisp 7x7 mini supply crate corner badge rendered above 3D item depth. */
    private static void drawMiniSupplyOverlay(GuiGraphics g, int x, int y, CirrusPalette palette) {
        int outline = OreUiPaint.outerInk(palette);
        int frame = palette.focusRing();
        int hi = OreUiPaint.lighten(frame, 0.30f);
        int inner = OreUiPaint.darken(frame, 0.36f);
        fillOverlay(g, x, y, 7, 7, outline);
        fillOverlay(g, x + 1, y + 1, 5, 5, frame);
        fillOverlay(g, x + 2, y + 2, 3, 3, inner);
        fillOverlay(g, x + 2, y + 4, 1, 1, hi);
        fillOverlay(g, x + 3, y + 3, 1, 1, hi);
        fillOverlay(g, x + 4, y + 2, 1, 1, hi);
    }

    /** Symmetric 7x7 Minecraft Emerald gem overlay rendered above 3D item depth (used for owned machines). */
    private static void drawMiniEmeraldOverlay(GuiGraphics g, int x, int y, CirrusPalette palette) {
        int outline = OreUiPaint.outerInk(palette);
        int fill = palette.costS();
        int hi = OreUiPaint.lighten(fill, 0.36f);
        int specular = palette.textOnAccent();
        int shade = OreUiPaint.darken(fill, 0.32f);
        // Symmetric diamond outer border
        fillOverlay(g, x + 3, y, 1, 1, outline);
        fillOverlay(g, x + 2, y + 1, 3, 1, outline);
        fillOverlay(g, x + 1, y + 2, 5, 1, outline);
        fillOverlay(g, x, y + 3, 7, 1, outline);
        fillOverlay(g, x + 1, y + 4, 5, 1, outline);
        fillOverlay(g, x + 2, y + 5, 3, 1, outline);
        fillOverlay(g, x + 3, y + 6, 1, 1, outline);
        // Faceted emerald interior
        fillOverlay(g, x + 3, y + 1, 1, 1, hi);
        fillOverlay(g, x + 2, y + 2, 3, 1, hi);
        fillOverlay(g, x + 1, y + 3, 5, 1, fill);
        fillOverlay(g, x + 2, y + 4, 3, 1, shade);
        fillOverlay(g, x + 3, y + 5, 1, 1, shade);
        // Crisp top-left gem glint
        fillOverlay(g, x + 2, y + 2, 1, 1, specular);
    }

    /** Symmetric OreWidget-style glowing bottom LED bar rendered above 3D item depth (used for checked tiles). */
    private static void drawSlotLedOverlay(GuiGraphics g, int slotX, int slotY, int slotSize, CirrusPalette palette) {
        int outline = OreUiPaint.outerInk(palette);
        int ledCore = palette.costS();
        int ledHi = OreUiPaint.lighten(ledCore, 0.34f);
        int barW = Math.max(6, Math.min(12, slotSize - 8));
        int housingW = barW + 2;
        int hx = slotX + (slotSize - housingW) / 2;
        int hy = slotY + slotSize - 5;
        fillOverlay(g, hx, hy, housingW, 4, outline);
        fillOverlay(g, hx + 1, hy + 1, barW, 1, ledHi);
        fillOverlay(g, hx + 1, hy + 2, barW, 1, ledCore);
    }

    /** Crisp 7x7 mini backpack corner badge for slot overlays. */
    public static void drawMiniBagBadge(SceneCanvas canvas, int x, int y, CirrusPalette palette) {
        GuiGraphics graphics = canvas.layeredGraphics();
        graphics.pose().pushPose();
        graphics.pose().translate(0f, 0f, 220f);
        drawMiniBagOverlay(graphics, x, y, palette);
        graphics.pose().popPose();
    }

    /** Crisp 9x9 pixel-art storage crate icon for base-supply items. */
    public static void drawSupplyIcon(SceneCanvas canvas, int x, int y, CirrusPalette palette) {
        int outline = OreUiPaint.outerInk(palette);
        int frame = palette.focusRing();
        int hi = OreUiPaint.lighten(frame, 0.32f);
        int inner = OreUiPaint.darken(frame, 0.36f);
        // Outer dark border
        canvas.fill(x, y, 9, 9, outline);
        // Inner framed crate rim
        canvas.fill(x + 1, y + 1, 7, 7, frame);
        canvas.fill(x + 1, y + 1, 7, 1, hi);
        canvas.fill(x + 1, y + 1, 1, 7, hi);
        // Recessed crate panel
        canvas.fill(x + 2, y + 2, 5, 5, inner);
        // Diagonal timber cross-brace
        canvas.fill(x + 2, y + 6, 1, 1, hi);
        canvas.fill(x + 3, y + 5, 1, 1, hi);
        canvas.fill(x + 4, y + 4, 1, 1, hi);
        canvas.fill(x + 5, y + 3, 1, 1, hi);
        canvas.fill(x + 6, y + 2, 1, 1, hi);
    }

    /** Crisp 7x7 mini supply crate corner badge for slot overlays. */
    public static void drawMiniSupplyBadge(SceneCanvas canvas, int x, int y, CirrusPalette palette) {
        GuiGraphics graphics = canvas.layeredGraphics();
        graphics.pose().pushPose();
        graphics.pose().translate(0f, 0f, 220f);
        drawMiniSupplyOverlay(graphics, x, y, palette);
        graphics.pose().popPose();
    }

    /** Symmetric 7x7 owned-machine emerald gem badge for slot overlays. */
    public static void drawMiniOwnedBadge(SceneCanvas canvas, int x, int y, CirrusPalette palette) {
        GuiGraphics graphics = canvas.layeredGraphics();
        graphics.pose().pushPose();
        graphics.pose().translate(0f, 0f, 220f);
        drawMiniEmeraldOverlay(graphics, x, y, palette);
        graphics.pose().popPose();
    }

    /** Crisp 11x10 warning triangle icon for conflict card headers (no empty item slot). */
    public static void drawConflictIcon(SceneCanvas canvas, int x, int y, CirrusPalette palette) {
        int outline = OreUiPaint.outerInk(palette);
        int fill = palette.advisoryDiscouraged();
        int hi = OreUiPaint.lighten(fill, 0.25f);
        int bang = OreUiPaint.oreButtonTextColor(palette, OreUiPaint.ButtonTone.warning, false, false);
        // Stepped pixel triangle silhouette
        canvas.fill(x + 5, y, 1, 1, outline);
        canvas.fill(x + 4, y + 1, 3, 1, outline);
        canvas.fill(x + 3, y + 2, 5, 1, outline);
        canvas.fill(x + 2, y + 3, 7, 2, outline);
        canvas.fill(x + 1, y + 5, 9, 2, outline);
        canvas.fill(x, y + 7, 11, 3, outline);
        // Amber interior
        canvas.fill(x + 5, y + 1, 1, 1, hi);
        canvas.fill(x + 4, y + 2, 3, 1, hi);
        canvas.fill(x + 3, y + 3, 5, 2, fill);
        canvas.fill(x + 2, y + 5, 7, 2, fill);
        canvas.fill(x + 1, y + 7, 9, 2, fill);
        // Exclamation mark
        canvas.fill(x + 5, y + 3, 1, 3, bang);
        canvas.fill(x + 5, y + 7, 1, 1, bang);
    }

    public static void drawHorizontalMarqueeOrText(
        SceneCanvas canvas,
        Component text,
        int x,
        int y,
        int maxWidth,
        int height,
        int color,
        boolean hovered
    ) {
        if (maxWidth <= 0) {
            return;
        }
        int textW = canvas.font().width(text);
        if (textW <= maxWidth) {
            canvas.drawString(text, x, y, color, false);
            return;
        }
        int overflow = textW - maxWidth;
        int offset = 0;
        if (hovered && overflow > 0) {
            long phaseMs = System.currentTimeMillis() % Math.max(2400L, 1600L + overflow * 32L);
            if (phaseMs > 500L) {
                double frac = Math.min(1.0, (phaseMs - 500L) / Math.max(800.0, overflow * 22.0));
                offset = (int) Math.round(frac * overflow);
            }
        }
        int finalOffset = offset;
        canvas.withClip(x, y - 2, maxWidth, Math.max(12, height), () -> {
            canvas.drawString(text, x - finalOffset, y, color, false);
        });
    }

    public static int measureButtonWidth(SceneCanvas canvas, Component label, int minWidth, int horizontalPad) {
        return Math.max(minWidth, canvas.font().width(label) + horizontalPad * 2);
    }

    public static void drawActionButton(
        SceneCanvas canvas,
        Rect rect,
        Component label,
        ButtonTone tone,
        boolean selected,
        boolean hovered,
        boolean disabled,
        CirrusPalette palette
    ) {
        drawActionButton(canvas, rect, label, tone, selected, hovered, false, disabled, palette);
    }

    public static void drawActionButton(
        SceneCanvas canvas,
        Rect rect,
        Component label,
        ButtonTone tone,
        boolean selected,
        boolean hovered,
        boolean pressed,
        boolean disabled,
        CirrusPalette palette
    ) {
        if (rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        OreUiPaint.ButtonTone oreTone = tone.toOreTone();
        OreUiPaint.oreButton(
            canvas,
            rect.x(),
            rect.y(),
            rect.width(),
            rect.height(),
            palette,
            oreTone,
            pressed,
            hovered,
            selected,
            disabled
        );
        int textColor = OreUiPaint.oreButtonTextColor(palette, oreTone, hovered && !pressed && !selected, disabled);
        int textY = OreUiPaint.oreButtonTextY(rect.y(), rect.height(), pressed || selected || disabled, canvas);
        int tw = canvas.font().width(label);
        int innerW = Math.max(4, rect.width() - 6);
        if (tw <= innerW) {
            canvas.drawString(label, rect.x() + Math.max(2, (rect.width() - tw) / 2), textY, textColor, false);
        } else {
            canvas.withClip(rect.x() + 2, rect.y(), innerW, rect.height(), () -> {
                canvas.drawString(label, rect.x() + 2, textY, textColor, false);
            });
        }
        if (selected && !disabled && rect.width() >= 18) {
            int ledW = Math.max(8, rect.width() / 3);
            int lx = rect.x() + (rect.width() - ledW) / 2;
            canvas.fill(lx, rect.bottom() - 3, ledW, 1, OreUiPaint.lighten(palette.costS(), 0.25f));
        }
    }

    public static void drawCenteredText(
        SceneCanvas canvas,
        Component label,
        Rect rect,
        int color,
        boolean raisedButton
    ) {
        int tw = canvas.font().width(label);
        int innerW = Math.max(4, rect.width() - 4);
        int textY = raisedButton
                ? ChromeText.centeredButtonY(rect.y(), rect.height(), canvas)
                : ChromeText.centeredY(rect.y(), rect.height(), canvas);
        if (tw <= innerW) {
            canvas.drawString(label, rect.x() + Math.max(2, (rect.width() - tw) / 2), textY, color, false);
        } else {
            canvas.withClip(rect.x() + 2, rect.y(), innerW, rect.height(), () -> {
                canvas.drawString(label, rect.x() + 2, textY, color, false);
            });
        }
    }

    public static void drawSlotWithDecor(
        SceneCanvas canvas,
        StackKey resource,
        long amount,
        int x,
        int y,
        int size,
        CirrusPalette palette,
        boolean hovered,
        boolean checked,
        int borderAccent,
        int cornerDotColor
    ) {
        SlotBadge badge = checked ? SlotBadge.checked : (cornerDotColor != 0 ? SlotBadge.owned : SlotBadge.none);
        drawSlotWithBadge(canvas, resource, amount, x, y, size, palette, hovered, borderAccent, badge);
    }

    public static void drawSlotWithBadge(
        SceneCanvas canvas,
        StackKey resource,
        long amount,
        int x,
        int y,
        int size,
        CirrusPalette palette,
        boolean hovered,
        int borderAccent,
        SlotBadge badge
    ) {
        CoPilotPaint.renderSlotItem(canvas, CoPilotPaint.stackOf(resource, Math.max(1L, amount)), x, y, size, palette);
        if (borderAccent != 0) {
            canvas.strokeRect(x, y, size, size, borderAccent, 1);
        } else if (hovered) {
            canvas.strokeRect(x, y, size, size, palette.focusRing(), 1);
        }
        if (amount > 1L || badge != SlotBadge.none) {
            GuiGraphics graphics = canvas.layeredGraphics();
            Font font = canvas.font();
            graphics.pose().pushPose();
            graphics.pose().translate(0f, 0f, 220f);
            if (amount > 1L) {
                String qty = WorkbenchFormatters.formatCompactCount(amount);
                int qw = font.width(qty);
                graphics.drawString(font, qty, x + size - qw - 1, y + size - 8, palette.textOnDark(), true);
            }
            // Inset 1px inside the slot border so badges never overflow or break the frame
            int insetTop = y + 1;
            switch (badge) {
                case checked -> drawSlotLedOverlay(graphics, x, y, size, palette);
                case owned -> drawMiniEmeraldOverlay(graphics, Math.max(x + 1, x + size - 8), insetTop, palette);
                case bag -> drawMiniBagOverlay(graphics, Math.max(x + 1, x + size - 8), insetTop, palette);
                case supply -> drawMiniSupplyOverlay(graphics, Math.max(x + 1, x + size - 8), insetTop, palette);
                case none -> {}
            }
            graphics.pose().popPose();
        }
    }

    /**
     * Renders a compact visual mini recipe flow ({@code inputs -> outputs}) inside {@code maxWidth},
     * collecting slot hit targets for rich tooltips.
     */
    public static int drawMiniRecipeFlow(
        SceneCanvas canvas,
        CompiledRecipe recipe,
        int x,
        int y,
        int maxWidth,
        int slotSize,
        CirrusPalette palette,
        int mouseX,
        int mouseY,
        @Nullable List<SlotHit> hitsOut
    ) {
        int cursor = x;
        int arrowW = 11;
        int outCount = Math.min(2, recipe.outputs().size());
        int reserveOut = outCount * (slotSize + 2) + arrowW + 2;
        int inputLimit = x + Math.max(slotSize, maxWidth - reserveOut);

        List<InputSlot> inputs = recipe.inputs();
        for (int i = 0; i < inputs.size(); i++) {
            InputSlot slot = inputs.get(i);
            if (slot.candidates().isEmpty()) {
                continue;
            }
            if (cursor + slotSize > inputLimit) {
                break;
            }
            StackKey item = slot.candidates().get(0);
            Rect r = new Rect(cursor, y, slotSize, slotSize);
            boolean hover = r.contains(mouseX, mouseY);
            drawSlotWithDecor(canvas, item, slot.amountPerBatch(), cursor, y, slotSize, palette, hover, false, 0, 0);
            if (hitsOut != null) {
                hitsOut.add(new SlotHit(r, item, slot.amountPerBatch(), CirrusLangs.Workbench.Copilot.inputsLabel.get(), null));
            }
            cursor += slotSize + 2;
        }

        if (cursor + arrowW <= x + maxWidth) {
            drawMiniArrowRight(canvas, cursor + 2, y + (slotSize - 7) / 2, palette.focusRing());
            cursor += arrowW;
        }

        List<OutputSlot> outputs = recipe.outputs();
        for (int i = 0; i < outputs.size(); i++) {
            if (cursor + slotSize > x + maxWidth) {
                break;
            }
            OutputSlot slot = outputs.get(i);
            StackKey item = slot.resource();
            Rect r = new Rect(cursor, y, slotSize, slotSize);
            boolean hover = r.contains(mouseX, mouseY);
            drawSlotWithDecor(canvas, item, slot.amountPerBatch(), cursor, y, slotSize, palette, hover, false, 0, 0);
            if (hitsOut != null) {
                hitsOut.add(new SlotHit(r, item, slot.amountPerBatch(), CirrusLangs.Workbench.Copilot.outputLabel.get(), null));
            }
            cursor += slotSize + 2;
        }
        return cursor - x;
    }

    public static OreUiRichTooltip tooltipForSlotHit(SlotHit hit) {
        OreUiRichTooltip.Builder builder = OreUiRichTooltip.builder(CoPilotPaint.resourceName(hit.resource()))
                .icon(hit.resource())
                .subtitle(hit.resource().displayId());
        if (hit.roleLabel() != null) {
            builder.badge(hit.roleLabel(), OreUiRichTooltip.Tone.accent);
        }
        if (hit.amount() > 0L) {
            builder.keyValue(
                CirrusLangs.Workbench.Copilot.outputLabel.get().equals(hit.roleLabel())
                        ? CirrusLangs.Workbench.Copilot.outputLabel.get()
                        : CirrusLangs.Workbench.Copilot.inputsLabel.get(),
                Component.literal(WorkbenchFormatters.formatResourceAmount(hit.resource(), hit.amount())),
                OreUiRichTooltip.Tone.primary
            );
        }
        if (hit.extraNote() != null) {
            builder.text(hit.extraNote(), OreUiRichTooltip.Tone.secondary);
        }
        return builder.build();
    }

    public static @Nullable StackKey primaryMachineIcon(CompiledRecipe recipe) {
        List<MachineEntry> machines = recipe.machineRequirement().compatibleMachines();
        for (MachineEntry machine : machines) {
            Optional<StackKey> key = machine.contentKey();
            if (key.isPresent()) {
                return key.get();
            }
        }
        return null;
    }

    public static boolean isRecipeMachineOwned(CompiledRecipe recipe, @Nullable WorkbenchUiSnapshot snapshot) {
        List<MachineEntry> machines = recipe.machineRequirement().compatibleMachines();
        if (machines.isEmpty()) {
            return true;
        }
        List<MachineEntry> owned = collectOwnedMachines(snapshot);
        for (MachineEntry req : machines) {
            if (WorldFacilityRegistry.ownsMachineFor(req, owned)) {
                return true;
            }
        }
        return false;
    }

    public static List<MachineEntry> collectOwnedMachines(@Nullable WorkbenchUiSnapshot snapshot) {
        List<MachineEntry> owned = new ArrayList<>();
        WorldFacilityRegistry.installed().ifPresent(reg -> {
            for (var group : reg.facilitySnapshot().ownedMachines()) {
                if (group.count() > 0) {
                    owned.add(group.machine());
                }
            }
        });
        if (snapshot != null) {
            for (GuidanceRule rule : snapshot.activeSessionRules()) {
                if (rule instanceof MachineRule mr
                        && mr.strength() != RuleStrength.hardBan
                        && !mr.willingToBuildNew()) {
                    owned.add(mr.machine());
                }
            }
        }
        return owned;
    }

    public static boolean isInBag(StackKey resource, @Nullable WorkbenchUiSnapshot snapshot) {
        if (snapshot == null) {
            return false;
        }
        StockLedger ledger = snapshot.reservedLedger();
        return ledger.amountOf(resource) > 0L;
    }

    public static boolean isBaseSupply(StackKey resource, @Nullable WorkbenchUiSnapshot snapshot) {
        if (snapshot != null) {
            for (GuidanceRule rule : snapshot.activeSessionRules()) {
                if (rule instanceof ResourceRule rr
                        && rr.treatAsFreeBaseSource()
                        && rr.resource().sameIdentity(resource)) {
                    return true;
                }
            }
        }
        Optional<WorldFacilityRegistry> reg = WorldFacilityRegistry.installed();
        if (reg.isPresent()) {
            for (GuidanceRule rule : reg.get().worldSaveRules()) {
                if (rule instanceof ResourceRule rr
                        && rr.treatAsFreeBaseSource()
                        && rr.resource().sameIdentity(resource)) {
                    return true;
                }
            }
        }
        return false;
    }
}
