package dev.vfyjxf.cirrus.ui.execution.tooltip;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.render.RenderPass;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.config.ExecutionOverlayClientConfig;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.WorkbenchThemeMode;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionRecipePreviewLayout;
import dev.vfyjxf.cirrus.ui.process.ProcessNode.MaterialSlot;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusSlotGroupRenderer;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import dev.vfyjxf.cloudlib.api.ui.base.UiScaleScope;
import dev.vfyjxf.cloudlib.api.ui.base.UiViewportScale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import org.jspecify.annotations.Nullable;

import java.util.List;

public record ExecutionRecipeLayoutTooltipComponent(
    ExecutionRecipePreviewLayout.Layout layout,
    int leftPadding,
    int topPadding,
    int rightPadding,
    int bottomPadding
) implements TooltipComponent {
    private static final int padding = 3;

    public ExecutionRecipeLayoutTooltipComponent(ExecutionRecipePreviewLayout.Layout layout) {
        this(layout, padding, padding, padding, padding);
    }

    public ExecutionRecipeLayoutTooltipComponent(List<@Nullable MaterialSlot> inputs, List<MaterialSlot> outputs) {
        this(ExecutionRecipePreviewLayout.build(inputs, outputs));
    }

    public static ExecutionRecipeLayoutTooltipComponent leftAligned(
        List<@Nullable MaterialSlot> inputs,
        List<MaterialSlot> outputs
    ) {
        return new ExecutionRecipeLayoutTooltipComponent(
            ExecutionRecipePreviewLayout.build(inputs, outputs),
            4,
            padding,
            padding,
            padding
        );
    }

    public static ClientTooltipComponent toClient(ExecutionRecipeLayoutTooltipComponent data) {
        return new Client(data);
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

    private static final class Client implements ClientTooltipComponent {
        private final ExecutionRecipeLayoutTooltipComponent data;

        private Client(ExecutionRecipeLayoutTooltipComponent data) {
            this.data = data;
        }

        private int rawWidth() {
            return Math.max(1, data.layout().width() + data.leftPadding() + data.rightPadding());
        }

        private int rawHeight() {
            return Math.max(1, data.layout().height() + data.topPadding() + data.bottomPadding());
        }

        private float previewScale() {
            int viewW = 640;
            int viewH = 360;
            UiViewportScale active = UiScaleScope.current();
            if (active != null) {
                viewW = active.logicalWidth();
                viewH = active.logicalHeight();
            } else {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.getWindow() != null) {
                    viewW = Math.max(1, mc.getWindow().getGuiScaledWidth());
                    viewH = Math.max(1, mc.getWindow().getGuiScaledHeight());
                }
            }
            int budgetW = Math.max(96, Math.min(220, Math.round(viewW * 0.45f)));
            int budgetH = Math.max(64, Math.min(136, Math.round(viewH * 0.40f)));
            return Math.min(1.0f, Math.min(budgetW / (float) rawWidth(), budgetH / (float) rawHeight()));
        }

        @Override
        public int getWidth(Font font) {
            return Math.max(1, Math.round(rawWidth() * previewScale()));
        }

        @Override
        public int getHeight() {
            return Math.max(1, Math.round(rawHeight() * previewScale()));
        }

        @Override
        public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
            float scale = previewScale();
            if (scale >= 0.999f) {
                renderUnscaled(font, x, y, graphics);
                return;
            }
            graphics.pose().pushPose();
            graphics.pose().translate(x, y, 0.0f);
            graphics.pose().scale(scale, scale, 1.0f);
            try {
                renderUnscaled(font, 0, 0, graphics);
            } finally {
                graphics.pose().popPose();
            }
        }

        private void renderUnscaled(Font font, int x, int y, GuiGraphics graphics) {
            ExecutionRecipePreviewLayout.Layout layout = data.layout();
            CirrusTextures.Background.Outlined.flat.render(graphics, x, y, rawWidth(), rawHeight());
            int baseX = x + data.leftPadding();
            int baseY = y + data.topPadding();
            for (ExecutionRecipePreviewLayout.Section section : layout.inputSections()) {
                renderSection(graphics, section, baseX, baseY);
            }
            for (ExecutionRecipePreviewLayout.Section section : layout.outputSections()) {
                renderSection(graphics, section, baseX, baseY);
            }

            if (layout.showArrow()) {
                CirrusTextures.Icon.Middle.arrowRight.render(
                    graphics,
                    baseX + layout.arrowX(),
                    baseY + layout.arrowY(),
                    CirrusTextures.Icon.Middle.arrowRight.width(),
                    CirrusTextures.Icon.Middle.arrowRight.height()
                );
            }

            ContentRenderBatch.render(graphics, 0.0f, batch -> {
                for (ExecutionRecipePreviewLayout.SlotEntry entry : layout.inputs()) {
                    submitSlot(batch, entry.slot(), baseX + entry.x(), baseY + entry.y());
                }
                for (ExecutionRecipePreviewLayout.SlotEntry entry : layout.outputs()) {
                    submitSlot(batch, entry.slot(), baseX + entry.x(), baseY + entry.y());
                }
            });

            for (ExecutionRecipePreviewLayout.SlotEntry entry : layout.inputs()) {
                if (entry.slot() != null) {
                    renderAmount(font, graphics, entry.slot().amount(), baseX + entry.x(), baseY + entry.y());
                }
            }
            for (ExecutionRecipePreviewLayout.SlotEntry entry : layout.outputs()) {
                if (entry.slot() != null) {
                    renderAmount(font, graphics, entry.slot().amount(), baseX + entry.x(), baseY + entry.y());
                }
            }
        }

        private static void renderSection(
            GuiGraphics graphics,
            ExecutionRecipePreviewLayout.Section section,
            int baseX,
            int baseY
        ) {
            int slotSize = ExecutionRecipePreviewLayout.slotSize;
            for (var cell : section.cells()) {
                CirrusTextures.Background.Slot.base.render(
                    graphics,
                    baseX + section.x() + cell.column() * slotSize,
                    baseY + section.y() + cell.row() * slotSize,
                    slotSize,
                    slotSize
                );
            }
            for (var border : CirrusSlotGroupRenderer.borderSegments(section.cells(), slotSize)) {
                graphics.fill(
                    baseX + section.x() + border.x(),
                    baseY + section.y() + border.y(),
                    baseX + section.x() + border.x() + border.width(),
                    baseY + section.y() + border.y() + border.height(),
                    0xFFFFFFFF
                );
            }
        }

        private static void submitSlot(ContentRenderBatch batch, @Nullable MaterialSlot slot, int x, int y) {
            if (slot == null) {
                return;
            }
            RecipeContent content = ExecutionRecipePreviewLayout.slotContent(slot);
            if (!ExecutionOverlayContentHelper.hasRenderableVisual(content)) {
                submitFallbackMarker(batch, slot, x, y);
            } else {
                batch.submitRecipeContent(
                    content,
                    x + 1,
                    y + 1,
                    ExecutionRecipePreviewLayout.slotInnerSize,
                    ExecutionRecipePreviewLayout.slotInnerSize,
                    RenderOptions.baseOnly
                );
            }
        }

        private static void submitFallbackMarker(ContentRenderBatch batch, MaterialSlot slot, int x, int y) {
            int color = slot.isCatalyst() ? 0xFFE5B567 : 0xFF7FA6C4;
            int cx = x + ExecutionRecipePreviewLayout.slotSize / 2;
            int cy = y + ExecutionRecipePreviewLayout.slotSize / 2;
            batch.fill(RenderPass.underlay, cx - 2, cy - 2, 4, 4, color);
            batch.fill(RenderPass.underlay, cx - 1, cy - 1, 2, 2, 0xFF1F242D);
        }

        private static void renderAmount(Font font, GuiGraphics graphics, int amount, int x, int y) {
            if (amount <= 1) {
                return;
            }
            WorkbenchThemeMode mode;
            try {
                mode = ExecutionOverlayClientConfig.workbenchTheme();
            } catch (RuntimeException | LinkageError ignored) {
                mode = WorkbenchThemeMode.defaultMode();
            }
            CirrusPalette palette = CirrusPalette.of(mode == null ? WorkbenchThemeMode.defaultMode() : mode);
            String text = OreUiSlotAmount.format(amount);
            if (text.isEmpty()) {
                return;
            }
            int tx = x + ExecutionRecipePreviewLayout.slotSize - 1 - font.width(text);
            int ty = y + ExecutionRecipePreviewLayout.slotSize - 9;
            graphics.pose().pushPose();
            graphics.pose().translate(tx, ty, 200);
            OreUiSlotAmount.drawAdaptiveText(graphics, font, text, OreUiSlotAmount.tierColor(amount, palette), palette);
            graphics.pose().popPose();
        }
    }
}
