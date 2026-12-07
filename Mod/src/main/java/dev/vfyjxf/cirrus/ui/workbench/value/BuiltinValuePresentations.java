package dev.vfyjxf.cirrus.ui.workbench.value;

import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.LayoutSpec;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.content.ui.ValueTypePresentation;
import dev.vfyjxf.cirrus.api.recipe.content.ValueContent;
import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;

/**
 * Builtin {@link ValueTypePresentation} adapter backed by {@link ValueTypeGaugeRenderer}.
 * Registered via {@link dev.vfyjxf.cirrus.internal.InternalClientPlugin#registerContentPresentation}.
 */
public final class BuiltinValuePresentations {

    private BuiltinValuePresentations() {}

    public static <V> ValueTypePresentation<V> gaugeMeter() {
        return (valueType, content, context) -> {
            ValueTypeGaugeRenderer.ValueEntry entry = toValueEntry(content, context);
            ContentPresentation.TooltipProvider tooltipProvider = (rawContent, ctx) -> ValueTypeGaugeRenderer
                    .tooltipFor(entry);
            if (context.surface() == DisplaySurface.slotList || context.surface() == DisplaySurface.dagCard) {
                ContentPresentation.SurfaceRenderer miniRenderer = (
                    canvas,
                    rawContent,
                    x,
                    y,
                    width,
                    height,
                    ctx,
                    hovered,
                    partialTicks) -> {
                    WorkbenchThemeMode theme = currentTheme();
                    CirrusPalette palette = CirrusPalette.of(theme);
                    int size = Math.max(1, Math.min(width, height) - 2);
                    int ox = x + (width - size) / 2;
                    int oy = y + (height - size) / 2;
                    ValueTypeGaugeRenderer.drawMiniEmblem(
                        canvas,
                        valueType.typeId().toString(),
                        ox,
                        oy,
                        size,
                        palette,
                        theme,
                        1.0f
                    );
                };
                return new ContentPresentation(
                    PresentationGroups.value,
                    LayoutSpec.standardSlot(),
                    miniRenderer,
                    tooltipProvider
                );
            }
            LayoutSpec layout = LayoutSpec.auxiliaryStrip(
                ValueTypeGaugeRenderer.databaseMeterMinWidth,
                ValueTypeGaugeRenderer.databaseMeterHeight
            );
            ContentPresentation.SurfaceRenderer renderer = (
                canvas,
                rawContent,
                x,
                y,
                width,
                height,
                ctx,
                hovered,
                partialTicks) -> {
                WorkbenchThemeMode theme = currentTheme();
                CirrusPalette palette = CirrusPalette.of(theme);
                ValueTypeGaugeRenderer.drawDatabaseMeter(canvas, entry, x, y, width, height, palette, theme, hovered);
            };
            return new ContentPresentation(PresentationGroups.value, layout, renderer, tooltipProvider);
        };
    }

    public static ValueTypeGaugeRenderer.ValueEntry toValueEntry(
        ValueContent<?> content,
        PresentationContext context
    ) {
        ValueTypeGaugeRenderer.Direction dir = switch (context.side()) {
            case input -> ValueTypeGaugeRenderer.Direction.input;
            case output -> ValueTypeGaugeRenderer.Direction.output;
            case neutral -> ValueTypeGaugeRenderer.Direction.neutral;
        };
        return ValueTypeGaugeRenderer.ValueEntry.fromContent(content, dir);
    }

    private static WorkbenchThemeMode currentTheme() {
        try {
            WorkbenchThemeMode mode = ExecutionOverlayClientConfig.workbenchTheme();
            return mode == null ? WorkbenchThemeMode.defaultMode() : mode;
        } catch (RuntimeException | LinkageError ignored) {
            return WorkbenchThemeMode.defaultMode();
        }
    }
}
