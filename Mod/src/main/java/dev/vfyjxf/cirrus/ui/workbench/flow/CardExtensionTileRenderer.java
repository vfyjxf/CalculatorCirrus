package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.ui.card.CardExtensionTile;
import dev.vfyjxf.cirrus.api.ui.card.StepCardContext;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeText;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.state.PlanVisualResolver;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import net.minecraft.client.gui.Font;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Shared OreUI renderer & measurer for {@link CardExtensionTile}s across both the compact
 * horizontal scrollable DAG card rail ({@link dev.vfyjxf.cirrus.api.ui.card.CardSurfaceMode#dagCardRail})
 * and the expanded multi-column right-hand {@code StepInspectorWidget}
 * ({@link dev.vfyjxf.cirrus.api.ui.card.CardSurfaceMode#inspectorDetail}).
 */
public final class CardExtensionTileRenderer {

    public static final int railChipHeight = 16;
    public static final int railChipGap = 4;
    public static final int inspectorTileMinHeight = 28;
    public static final int inspectorStepperHeight = 40;
    public static final int inspectorTileGap = 4;

    private CardExtensionTileRenderer() {}

    public static int measureRailWidth(CardExtensionTile tile, @Nullable Font font) {
        return switch (tile) {
            case CardExtensionTile.IconChipTile chip -> {
                int glyphW = chip.iconGlyph().isEmpty() ? 0 : 12;
                String text = compactRailLabel(chip.title().getString(), chip.detail().getString());
                yield Math.max(28, 8 + glyphW + measureText(font, text));
            }
            case CardExtensionTile.ContentSlotTile slot -> {
                String text = compactRailLabel(slot.title().getString(), slot.detail().getString());
                yield Math.max(36, 22 + measureText(font, text));
            }
            case CardExtensionTile.TierStepperTile stepper -> {
                String active = (stepper.activeIndex() >= 0 && stepper.activeIndex() < stepper.tiers().size())
                        ? stepper.tiers().get(stepper.activeIndex())
                        : stepper.title().getString();
                String extra = stepper.detail().getString();
                String text = extra.isEmpty() ? active : active + " " + extra;
                yield Math.max(36, 12 + measureText(font, text));
            }
            case CardExtensionTile.ActionTile action ->
                Math.max(34, 12 + measureText(font, action.buttonLabel().getString()));
            case CardExtensionTile.CustomCanvasTile custom -> custom.railPreferredWidth();
        };
    }

    public static int measureInspectorHeight(CardExtensionTile tile) {
        return switch (tile) {
            case CardExtensionTile.IconChipTile ignored -> inspectorTileMinHeight;
            case CardExtensionTile.ContentSlotTile ignored -> 30;
            case CardExtensionTile.TierStepperTile stepper ->
                stepper.tiers().isEmpty() ? inspectorTileMinHeight : inspectorStepperHeight;
            case CardExtensionTile.ActionTile ignored -> inspectorTileMinHeight;
            case CardExtensionTile.CustomCanvasTile custom -> custom.inspectorPreferredHeight();
        };
    }

    public static void drawRailTile(
        SceneCanvas canvas,
        CardExtensionTile tile,
        StepCardContext context,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int height,
        float fade,
        boolean hovered
    ) {
        if (width < 12 || height < 10) {
            return;
        }
        int accent = tile.accentColor() != 0 ? tile.accentColor() : palette.focusRing();
        int bg = StepNodeCardRenderer.withAlpha(
            hovered ? palette.cardSurfaceHover() : palette.cardSurface(),
            fade * 0.94f
        );
        int border = StepNodeCardRenderer.withAlpha(
            hovered ? accent : palette.hairlineBorder(),
            fade * (hovered ? 0.90f : 0.80f)
        );
        if (tile instanceof CardExtensionTile.CustomCanvasTile custom) {
            canvas.fill(x, y, width, height, bg);
            canvas.strokeRect(x, y, width, height, border, 1);
            custom.renderer().render(canvas, context, x + 1, y + 1, Math.max(1, width - 2), Math.max(1, height - 2), fade, hovered);
            return;
        }
        canvas.fill(x, y, width, height, bg);
        canvas.strokeRect(x, y, width, height, border, 1);

        int textY = ChromeText.centeredY(y, height, canvas);
        switch (tile) {
            case CardExtensionTile.IconChipTile chip -> {
                int cursor = x + 3;
                if (!chip.iconGlyph().isEmpty()) {
                    int boxDim = Math.max(10, height - 4);
                    int boxY = y + (height - boxDim) / 2;
                    canvas.fill(cursor, boxY, boxDim, boxDim, StepNodeCardRenderer.withAlpha(accent, fade * 0.18f));
                    canvas.strokeRect(cursor, boxY, boxDim, boxDim, StepNodeCardRenderer.withAlpha(accent, fade * 0.72f), 1);
                    String glyph = chip.iconGlyph();
                    int gw = canvas.font().width(glyph);
                    canvas.drawString(
                        glyph,
                        cursor + Math.max(1, (boxDim - gw) / 2),
                        ChromeText.centeredY(boxY, boxDim, canvas),
                        StepNodeCardRenderer.withAlpha(accent, fade),
                        false
                    );
                    cursor += boxDim + 3;
                }
                String label = compactRailLabel(chip.title().getString(), chip.detail().getString());
                String fitted = ellipsize(canvas.font(), label, Math.max(8, x + width - cursor - 3));
                canvas.drawString(fitted, cursor, textY, StepNodeCardRenderer.withAlpha(palette.textPrimary(), fade), false);
            }
            case CardExtensionTile.ContentSlotTile slot -> {
                int slotDim = Math.max(12, Math.min(14, height - 2));
                int sy = y + (height - slotDim) / 2;
                StepNodeCardRenderer.drawInlineMiniResource(
                    canvas,
                    slot.resource(),
                    resolver,
                    palette,
                    x + 2,
                    sy,
                    slotDim
                );
                int cursor = x + 2 + slotDim + 3;
                String label = compactRailLabel(slot.title().getString(), slot.detail().getString());
                String fitted = ellipsize(canvas.font(), label, Math.max(8, x + width - cursor - 3));
                canvas.drawString(fitted, cursor, textY, StepNodeCardRenderer.withAlpha(accent, fade), false);
            }
            case CardExtensionTile.TierStepperTile stepper -> {
                String active = (stepper.activeIndex() >= 0 && stepper.activeIndex() < stepper.tiers().size())
                        ? stepper.tiers().get(stepper.activeIndex())
                        : stepper.title().getString();
                int badgeW = Math.min(width - 6, canvas.font().width(active) + 6);
                int badgeH = Math.max(10, height - 4);
                int badgeY = y + (height - badgeH) / 2;
                canvas.fill(x + 3, badgeY, badgeW, badgeH, StepNodeCardRenderer.withAlpha(accent, fade * 0.22f));
                canvas.strokeRect(x + 3, badgeY, badgeW, badgeH, StepNodeCardRenderer.withAlpha(accent, fade * 0.80f), 1);
                canvas.drawString(
                    ellipsize(canvas.font(), active, Math.max(4, badgeW - 4)),
                    x + 5,
                    ChromeText.centeredY(badgeY, badgeH, canvas),
                    StepNodeCardRenderer.withAlpha(accent, fade),
                    false
                );
                int cursor = x + 3 + badgeW + 3;
                String extra = stepper.detail().getString();
                if (!extra.isEmpty() && x + width - cursor > 10) {
                    canvas.drawString(
                        ellipsize(canvas.font(), extra, x + width - cursor - 3),
                        cursor,
                        textY,
                        StepNodeCardRenderer.withAlpha(palette.textSecondary(), fade),
                        false
                    );
                }
            }
            case CardExtensionTile.ActionTile action -> {
                String label = ellipsize(canvas.font(), action.buttonLabel().getString(), Math.max(8, width - 8));
                int tw = canvas.font().width(label);
                canvas.drawString(
                    label,
                    x + Math.max(3, (width - tw) / 2),
                    textY,
                    StepNodeCardRenderer.withAlpha(accent, fade),
                    false
                );
            }
            case CardExtensionTile.CustomCanvasTile ignored -> {}
        }
    }

    public static void drawInspectorTile(
        SceneCanvas canvas,
        CardExtensionTile tile,
        StepCardContext context,
        @Nullable PlanVisualResolver resolver,
        CirrusPalette palette,
        int x,
        int y,
        int width,
        int height,
        boolean hovered
    ) {
        if (width < 20 || height < 16) {
            return;
        }
        int accent = tile.accentColor() != 0 ? tile.accentColor() : palette.focusRing();
        int bg = hovered ? palette.cardSurfaceHover() : OreUiPaint.cardFooter(palette);
        int border = hovered ? accent : palette.hairlineBorder();
        canvas.fill(x, y, width, height, bg);
        canvas.strokeRect(x, y, width, height, border, 1);

        switch (tile) {
            case CardExtensionTile.CustomCanvasTile custom ->
                custom.renderer().render(canvas, context, x + 1, y + 1, width - 2, height - 2, 1.0f, hovered);
            case CardExtensionTile.IconChipTile chip -> {
                int cursor = x + 5;
                if (!chip.iconGlyph().isEmpty()) {
                    int boxDim = 18;
                    int boxY = y + (height - boxDim) / 2;
                    canvas.fill(cursor, boxY, boxDim, boxDim, StepNodeCardRenderer.withAlpha(accent, 0.16f));
                    canvas.strokeRect(cursor, boxY, boxDim, boxDim, StepNodeCardRenderer.withAlpha(accent, 0.72f), 1);
                    String glyph = chip.iconGlyph();
                    int gw = canvas.font().width(glyph);
                    canvas.drawString(
                        glyph,
                        cursor + Math.max(1, (boxDim - gw) / 2),
                        ChromeText.centeredY(boxY, boxDim, canvas),
                        accent,
                        false
                    );
                    cursor += boxDim + 5;
                }
                int textW = Math.max(10, x + width - cursor - 4);
                canvas.drawString(ellipsize(canvas.font(), chip.title().getString(), textW), cursor, y + 4, palette.textPrimary(), false);
                if (!chip.detail().getString().isEmpty()) {
                    canvas.drawString(
                        ellipsize(canvas.font(), chip.detail().getString(), textW),
                        cursor,
                        y + 15,
                        palette.textSecondary(),
                        false
                    );
                }
            }
            case CardExtensionTile.ContentSlotTile slot -> {
                int slotDim = 20;
                int sy = y + (height - slotDim) / 2;
                OreUiPaint.slot(canvas, x + 4, sy, slotDim, palette);
                StepNodeCardRenderer.drawInlineMiniResource(canvas, slot.resource(), resolver, palette, x + 5, sy + 1, slotDim - 2);
                int cursor = x + 4 + slotDim + 5;
                int textW = Math.max(10, x + width - cursor - 4);
                canvas.drawString(ellipsize(canvas.font(), slot.title().getString(), textW), cursor, y + 5, accent, false);
                if (!slot.detail().getString().isEmpty()) {
                    canvas.drawString(
                        ellipsize(canvas.font(), slot.detail().getString(), textW),
                        cursor,
                        y + 16,
                        palette.textSecondary(),
                        false
                    );
                }
            }
            case CardExtensionTile.TierStepperTile stepper -> {
                int innerW = Math.max(16, width - 10);
                String titleText = ellipsize(canvas.font(), stepper.title().getString(), innerW / 2 + 12);
                canvas.drawString(titleText, x + 5, y + 4, accent, false);
                String detailText = stepper.detail().getString();
                if (!detailText.isEmpty()) {
                    String fitted = ellipsize(canvas.font(), detailText, Math.max(10, innerW - canvas.font().width(titleText) - 4));
                    canvas.drawString(fitted, x + width - 5 - canvas.font().width(fitted), y + 4, palette.textSecondary(), false);
                }
                List<String> tiers = stepper.tiers();
                if (!tiers.isEmpty()) {
                    int segGap = 2;
                    int segCount = tiers.size();
                    int segW = Math.max(14, (innerW - segGap * (segCount - 1)) / segCount);
                    int segY = y + 17;
                    int segH = Math.max(13, height - 22);
                    for (int i = 0; i < segCount; i++) {
                        int sx = x + 5 + i * (segW + segGap);
                        boolean active = i == stepper.activeIndex();
                        int fill = active ? StepNodeCardRenderer.withAlpha(accent, 0.24f) : palette.recessedSurface();
                        int stroke = active ? accent : palette.hairlineBorder();
                        canvas.fill(sx, segY, segW, segH, fill);
                        canvas.strokeRect(sx, segY, segW, segH, stroke, 1);
                        String tk = ellipsize(canvas.font(), tiers.get(i), Math.max(4, segW - 2));
                        int tw = canvas.font().width(tk);
                        int color = active ? accent : (i < stepper.activeIndex() ? palette.textSecondary() : palette.textMuted());
                        canvas.drawString(tk, sx + Math.max(1, (segW - tw) / 2), ChromeText.centeredY(segY, segH, canvas), color, false);
                    }
                }
            }
            case CardExtensionTile.ActionTile action -> {
                int btnW = Math.min(Math.max(42, width / 2 - 4), canvas.font().width(action.buttonLabel()) + 12);
                int btnH = Math.max(16, height - 8);
                int bx = x + width - btnW - 4;
                int by = y + (height - btnH) / 2;
                int titleMaxW = Math.max(10, bx - x - 8);
                canvas.drawString(
                    ellipsize(canvas.font(), action.title().getString(), titleMaxW),
                    x + 5,
                    ChromeText.centeredY(y, height, canvas),
                    palette.textPrimary(),
                    false
                );
                OreUiPaint.raisedButton(canvas, bx, by, btnW, btnH, palette, false, hovered, false, false);
                String btnText = ellipsize(canvas.font(), action.buttonLabel().getString(), Math.max(6, btnW - 6));
                int tw = canvas.font().width(btnText);
                canvas.drawString(
                    btnText,
                    bx + Math.max(2, (btnW - tw) / 2),
                    ChromeText.centeredButtonY(by, btnH, canvas),
                    accent,
                    false
                );
            }
        }
    }

    private static String compactRailLabel(String title, String detail) {
        if (detail.isEmpty()) {
            return title;
        }
        if (title.isEmpty()) {
            return detail;
        }
        return title + " " + detail;
    }

    private static int measureText(@Nullable Font font, String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return font != null ? font.width(text) : text.length() * 6;
    }

    private static String ellipsize(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String suffix = "...";
        int suffixW = font.width(suffix);
        if (suffixW >= maxWidth) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, Math.max(1, maxWidth - suffixW)) + suffix;
    }
}
