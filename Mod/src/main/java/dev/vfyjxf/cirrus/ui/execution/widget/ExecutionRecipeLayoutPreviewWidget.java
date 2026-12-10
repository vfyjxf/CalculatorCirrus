package dev.vfyjxf.cirrus.ui.execution.widget;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.projection.GridSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectedRecipe;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeContentDisplay;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeDisplayLayout;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.CirrusUiTheme;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionRecipePreviewLayout;
import dev.vfyjxf.cirrus.ui.execution.tooltip.ExecutionRecipeTooltipPreview;
import dev.vfyjxf.cirrus.ui.process.ProcessNode.MaterialSlot;
import dev.vfyjxf.cirrus.ui.widget.calculator.calc.RecipeContentSlotWidget;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusSlotGroupRenderer;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiPaint;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiRecipeGrid;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiTooltipProvider;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.taffy.style.Overflow;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import org.jspecify.annotations.Nullable;

import java.util.List;

import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.boxSizingBorderBox;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.overflow;
import static dev.vfyjxf.cloudlib.api.ui.style.UIStyles.sizeOf;

public final class ExecutionRecipeLayoutPreviewWidget extends Widget implements OreUiTooltipProvider {
    private static final int framePadding = 5;

    private final ExecutionRecipePreviewLayout.Layout layout;

    public static @Nullable ExecutionRecipeLayoutPreviewWidget create(
        @Nullable RecipeEntry<?> recipe,
        @Nullable RecipeProjection projection,
        @Nullable ProjectedRecipe projected
    ) {
        GridSpec inputGrid = projection == null ? null : projection.inputGrid();
        GridSpec outputGrid = projection == null ? null : projection.outputGrid();
        if (inputGrid == null && recipe != null) {
            RecipeDisplayLayout display = RecipeContentDisplay.resolve(recipe, projection);
            if (display.hasSpatialGrid() && display.gridCols() > 0 && display.gridRows() > 0) {
                inputGrid = new GridSpec(display.gridCols(), display.gridRows());
            }
        }
        return create(
            ExecutionRecipeTooltipPreview.previewInputSlots(recipe, projection, projected),
            ExecutionRecipeTooltipPreview.previewOutputSlots(projection, projected),
            inputGrid,
            outputGrid
        );
    }

    public static @Nullable ExecutionRecipeLayoutPreviewWidget create(
        List<@Nullable MaterialSlot> inputs,
        List<MaterialSlot> outputs
    ) {
        return create(inputs, outputs, null, null);
    }

    public static @Nullable ExecutionRecipeLayoutPreviewWidget create(
        List<@Nullable MaterialSlot> inputs,
        List<MaterialSlot> outputs,
        @Nullable GridSpec inputGridSpec,
        @Nullable GridSpec outputGridSpec
    ) {
        ExecutionRecipePreviewLayout.Layout layout = ExecutionRecipePreviewLayout
                .build(inputs, outputs, inputGridSpec, outputGridSpec);
        return layout.hasSlots() ? new ExecutionRecipeLayoutPreviewWidget(layout) : null;
    }

    private ExecutionRecipeLayoutPreviewWidget(ExecutionRecipePreviewLayout.Layout layout) {
        this.layout = layout;
        useStyle(
            sizeOf(layout.width() + framePadding * 2, layout.height() + framePadding * 2),
            boxSizingBorderBox(),
            overflow(Overflow.HIDDEN)
        );
        onHoverTooltip((mouseX, mouseY) -> tooltipAt(mouseX, mouseY));
    }

    public int inputSlotCount() {
        return layout.inputSlotCount();
    }

    public int outputSlotCount() {
        return layout.outputSlotCount();
    }

    public int sectionCount() {
        return layout.sectionCount();
    }

    public boolean typedSections() {
        return layout.hasTypedSections();
    }

    public int auxiliaryCount() {
        return layout.auxiliaryCount();
    }

    public boolean framed() {
        return true;
    }

    public boolean normalRecipeLayout() {
        return layout.showArrow();
    }

    @Override
    protected void renderInternal(SceneCanvas canvas, int mouseX, int mouseY, float partialTicks) {
        super.renderInternal(canvas, mouseX, mouseY, partialTicks);
        canvas.texture(CirrusUiTheme.textures(this).flat(), 0, 0, width(), height());
        int baseX = frameOffsetX();
        int baseY = frameOffsetY();
        CirrusPalette palette = CirrusUiTheme.palette(this);

        renderSlotBackgrounds(canvas, baseX, baseY);
        if (layout.showArrow()) {
            int arrowW = CirrusTextures.Icon.Middle.arrowRight.width();
            int arrowH = CirrusTextures.Icon.Middle.arrowRight.height();
            int ax0 = baseX + layout.arrowX() - 4;
            int ax1 = baseX + layout.arrowX() + arrowW + 7;
            int midY = baseY + layout.arrowY() + arrowH / 2;
            OreUiRecipeGrid.drawRecipeArrow(canvas, ax0, ax1, midY, palette, false);
        }
        renderSlotContents(canvas, baseX, baseY, mouseX, mouseY, partialTicks);
        renderHoveredSlotHighlight(canvas, baseX, baseY, mouseX, mouseY, palette);
        renderAuxiliaryEntries(canvas, baseX, baseY, mouseX, mouseY, palette, partialTicks);
    }

    private void renderHoveredSlotHighlight(
        SceneCanvas canvas,
        int baseX,
        int baseY,
        int mouseX,
        int mouseY,
        CirrusPalette palette
    ) {
        if (!hovered()) {
            return;
        }
        ExecutionRecipePreviewLayout.SlotEntry entry = layout.slotAt(mouseX - baseX, mouseY - baseY);
        if (entry == null) {
            return;
        }
        int sx = baseX + entry.x();
        int sy = baseY + entry.y();
        int sw = entry.width();
        int sh = entry.height();
        canvas.fill(sx + 1, sy + 1, Math.max(1, sw - 2), Math.max(1, sh - 2), OreUiPaint.withAlpha(palette.focusRing(), 0.18f));
        canvas.strokeRect(sx, sy, sw, sh, palette.focusRing(), 1);
    }

    private void renderAuxiliaryEntries(
        SceneCanvas canvas,
        int baseX,
        int baseY,
        int mouseX,
        int mouseY,
        CirrusPalette palette,
        float partialTicks
    ) {
        if (layout.auxiliaryEntries().isEmpty()) {
            return;
        }
        if (layout.auxiliaryDividerY() >= 0) {
            canvas.fill(baseX, baseY + layout.auxiliaryDividerY(), layout.width(), 1, OreUiPaint.cardDivider(palette));
        }
        for (ExecutionRecipePreviewLayout.AuxiliaryBox box : layout.auxiliaryEntries()) {
            int mx = baseX + box.x();
            int my = baseY + box.y();
            boolean isHovered = mouseX >= mx && mouseX < mx + box.width() && mouseY >= my && mouseY < my + box.height();
            ContentPresentation.SurfaceRenderer renderer = box.presentation().surfaceRenderer();
            if (renderer != null) {
                renderer.render(
                    canvas,
                    box.content(),
                    mx,
                    my,
                    box.width(),
                    box.height(),
                    box.context(),
                    isHovered,
                    partialTicks
                );
            } else {
                renderDefaultAuxiliaryChip(canvas, box, mx, my, palette, isHovered);
            }
            if (box.presentation().hasOverlays()) {
                ContentRenderBatch.render(
                    canvas,
                    partialTicks,
                    batch -> box.presentation().submitOverlays(
                        batch,
                        box.content(),
                        mx,
                        my,
                        box.width(),
                        box.height(),
                        box.context(),
                        isHovered
                    )
                );
            }
        }
    }

    private void renderDefaultAuxiliaryChip(
        SceneCanvas canvas,
        ExecutionRecipePreviewLayout.AuxiliaryBox box,
        int x,
        int y,
        CirrusPalette palette,
        boolean hovered
    ) {
        int accent = box.presentation().group().accentColor();
        int bg = hovered ? palette.cardSurfaceHover() : palette.recessedSurface();
        int border = hovered ? palette.focusRing() : palette.hairlineBorder();
        canvas.fill(x, y, box.width(), box.height(), bg);
        canvas.strokeRect(x, y, box.width(), box.height(), border, 1);
        canvas.fill(x + 1, y + 1, 2, Math.max(1, box.height() - 2), accent);
        String label = box.slot().materialName();
        if (!label.isEmpty()) {
            canvas.drawString(label, x + 6, y + Math.max(1, (box.height() - 8) / 2), palette.textPrimary(), false);
        }
    }

    private void renderSlotBackgrounds(SceneCanvas canvas, int baseX, int baseY) {
        for (ExecutionRecipePreviewLayout.Section section : layout.inputSections()) {
            renderSectionBackground(canvas, section, baseX, baseY);
        }
        for (ExecutionRecipePreviewLayout.Section section : layout.outputSections()) {
            renderSectionBackground(canvas, section, baseX, baseY);
        }
    }

    private void renderSectionBackground(
        SceneCanvas canvas,
        ExecutionRecipePreviewLayout.Section section,
        int baseX,
        int baseY
    ) {
        CirrusSlotGroupRenderer.renderCells(
            canvas,
            this,
            baseX + section.x(),
            baseY + section.y(),
            section.cellWidth(),
            section.cellHeight(),
            section.cells()
        );
    }

    private void renderSlotContents(
        SceneCanvas canvas,
        int baseX,
        int baseY,
        int mouseX,
        int mouseY,
        float partialTicks
    ) {
        ContentRenderBatch.render(canvas, partialTicks, batch -> {
            for (ExecutionRecipePreviewLayout.SlotEntry entry : layout.inputs()) {
                if (entry.presentation().surfaceRenderer() == null) {
                    submitSlotAndOverlays(batch, entry, baseX, baseY, mouseX, mouseY);
                }
            }
            for (ExecutionRecipePreviewLayout.SlotEntry entry : layout.outputs()) {
                if (entry.presentation().surfaceRenderer() == null) {
                    submitSlotAndOverlays(batch, entry, baseX, baseY, mouseX, mouseY);
                }
            }
        });

        renderCustomAndOverlays(canvas, layout.inputs(), baseX, baseY, mouseX, mouseY, partialTicks);
        renderCustomAndOverlays(canvas, layout.outputs(), baseX, baseY, mouseX, mouseY, partialTicks);
    }

    private void renderCustomAndOverlays(
        SceneCanvas canvas,
        List<ExecutionRecipePreviewLayout.SlotEntry> entries,
        int baseX,
        int baseY,
        int mouseX,
        int mouseY,
        float partialTicks
    ) {
        for (ExecutionRecipePreviewLayout.SlotEntry entry : entries) {
            ContentPresentation.SurfaceRenderer customRenderer = entry.presentation().surfaceRenderer();
            if (customRenderer != null) {
                int sx = baseX + entry.x();
                int sy = baseY + entry.y();
                boolean isHovered = isEntryHovered(entry, sx, sy, mouseX, mouseY);
                RecipeContent content = ExecutionRecipePreviewLayout.slotContent(entry.slot());
                customRenderer.render(
                    canvas,
                    content,
                    sx,
                    sy,
                    entry.width(),
                    entry.height(),
                    entry.context(),
                    isHovered,
                    partialTicks
                );
                if (entry.presentation().hasOverlays()) {
                    int pad = entry.presentation().layout().innerPadding();
                    int innerW = Math.max(1, entry.width() - pad * 2);
                    int innerH = Math.max(1, entry.height() - pad * 2);
                    ContentRenderBatch.render(
                        canvas,
                        partialTicks,
                        batch -> entry.presentation().submitOverlays(
                            batch,
                            content,
                            sx + pad,
                            sy + pad,
                            innerW,
                            innerH,
                            entry.context(),
                            isHovered
                        )
                    );
                }
            } else {
                if (!entry.presentation().hasOverlays()) {
                    renderFallbackMarker(canvas.layeredGraphics(), entry, baseX, baseY);
                }
                if (!entry.presentation().managesAmountOverlay()) {
                    renderAmount(context().font(), canvas.layeredGraphics(), entry, baseX, baseY);
                }
            }
        }
    }

    private boolean isEntryHovered(
        ExecutionRecipePreviewLayout.SlotEntry entry,
        int sx,
        int sy,
        int mouseX,
        int mouseY
    ) {
        return hovered()
                && mouseX >= sx
                && mouseX < sx + entry.width()
                && mouseY >= sy
                && mouseY < sy + entry.height();
    }

    private void submitSlotAndOverlays(
        ContentRenderBatch batch,
        ExecutionRecipePreviewLayout.SlotEntry entry,
        int baseX,
        int baseY,
        int mouseX,
        int mouseY
    ) {
        RecipeContent content = ExecutionRecipePreviewLayout.slotContent(entry.slot());
        int sx = baseX + entry.x();
        int sy = baseY + entry.y();
        int pad = entry.presentation().layout().innerPadding();
        int innerX = sx + pad;
        int innerY = sy + pad;
        int innerW = Math.max(1, entry.width() - pad * 2);
        int innerH = Math.max(1, entry.height() - pad * 2);
        if (ExecutionOverlayContentHelper.hasRenderableVisual(content)) {
            batch.submitRecipeContent(
                content,
                ExecutionOverlayContentHelper.currentVisualIndex(content),
                innerX,
                innerY,
                innerW,
                innerH,
                RenderOptions.baseOnly
            );
        }
        if (entry.presentation().hasOverlays() && content != RecipeContent.empty()) {
            entry.presentation().submitOverlays(
                batch,
                content,
                innerX,
                innerY,
                innerW,
                innerH,
                entry.context(),
                isEntryHovered(entry, sx, sy, mouseX, mouseY)
            );
        }
    }

    private void renderFallbackMarker(
        GuiGraphics graphics,
        ExecutionRecipePreviewLayout.SlotEntry entry,
        int baseX,
        int baseY
    ) {
        MaterialSlot slot = entry.slot();
        if (slot == null
                || ExecutionOverlayContentHelper.hasRenderableVisual(ExecutionRecipePreviewLayout.slotContent(slot))) {
            return;
        }
        int color = entry.presentation().group().accentColor();
        int cx = baseX + entry.x() + entry.width() / 2;
        int cy = baseY + entry.y() + entry.height() / 2;
        graphics.fill(cx - 2, cy - 2, cx + 2, cy + 2, color);
        graphics.fill(cx - 1, cy - 1, cx + 1, cy + 1, 0xFF1F242D);
    }

    private void renderAmount(
        Font font,
        GuiGraphics graphics,
        ExecutionRecipePreviewLayout.SlotEntry entry,
        int baseX,
        int baseY
    ) {
        MaterialSlot slot = entry.slot();
        if (slot == null) {
            return;
        }
        int slotX = baseX + entry.x();
        int slotY = baseY + entry.y();
        renderAmount(font, graphics, slot.amount(), slotX, slotY, entry.width(), entry.height());
    }

    private void renderAmount(
        Font font,
        GuiGraphics graphics,
        int amount,
        int slotX,
        int slotY,
        int slotW,
        int slotH
    ) {
        if (amount <= 1) {
            return;
        }
        CirrusPalette palette = CirrusUiTheme.palette(this);
        String text = OreUiSlotAmount.format(amount);
        if (text.isEmpty()) {
            return;
        }
        int tx = slotX + slotW - 1 - font.width(text);
        int ty = slotY + slotH - 9;
        graphics.pose().pushPose();
        graphics.pose().translate(tx, ty, 200);
        OreUiSlotAmount.drawAdaptiveText(graphics, font, text, OreUiSlotAmount.tierColor(amount, palette), palette);
        graphics.pose().popPose();
    }

    @Override
    public @Nullable Tooltip hoverTooltip(int mouseX, int mouseY) {
        if (CirrusUiTheme.shellContext(this) != null && richTooltipAt(mouseX, mouseY) != null) {
            return null;
        }
        return super.hoverTooltip(mouseX, mouseY);
    }

    @Override
    public @Nullable OreUiRichTooltip richTooltipAt(double localX, double localY) {
        ExecutionRecipePreviewLayout.AuxiliaryBox box = layout
                .auxiliaryAt(localX - frameOffsetX(), localY - frameOffsetY());
        if (box != null) {
            return null;
        }
        ExecutionRecipePreviewLayout.SlotEntry entry = layout
                .slotAt(localX - frameOffsetX(), localY - frameOffsetY());
        if (entry == null) {
            return null;
        }
        if (entry.presentation().tooltipProvider() != null) {
            return null;
        }
        RecipeContent content = ExecutionRecipePreviewLayout.slotContent(entry.slot());
        if (content.isEmpty()) {
            return null;
        }
        return RecipeContentSlotWidget.richTooltipFor(content, null);
    }

    private @Nullable Tooltip tooltipAt(double localX, double localY) {
        ExecutionRecipePreviewLayout.AuxiliaryBox box = layout
                .auxiliaryAt(localX - frameOffsetX(), localY - frameOffsetY());
        if (box != null) {
            return box.presentation().resolveTooltip(box.content(), box.context(), null);
        }
        ExecutionRecipePreviewLayout.SlotEntry entry = layout
                .slotAt(localX - frameOffsetX(), localY - frameOffsetY());
        if (entry == null) {
            return null;
        }
        RecipeContent content = ExecutionRecipePreviewLayout.slotContent(entry.slot());
        if (content == RecipeContent.empty()) {
            return null;
        }
        return entry.presentation().resolveTooltip(
            content,
            entry.context(),
            () -> baseRendererTooltip(content)
        );
    }

    private static @Nullable Tooltip baseRendererTooltip(RecipeContent content) {
        if (content.isEmpty()) {
            return null;
        }
        try {
            @SuppressWarnings("unchecked")
            RecipeContentRenderer<RecipeContent> renderer = (RecipeContentRenderer<RecipeContent>) RecipeContentRenderer
                    .getRenderer(content);
            return renderer.tooltip(
                content,
                ExecutionOverlayContentHelper.currentVisualIndex(content),
                TooltipContext.create()
            );
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private int frameOffsetX() {
        return Math.max(framePadding, (width() - layout.width()) / 2);
    }

    private int frameOffsetY() {
        return Math.max(framePadding, (height() - layout.height()) / 2);
    }
}
