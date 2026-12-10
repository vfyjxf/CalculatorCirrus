package dev.vfyjxf.cirrus.content.ui.tooltip;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.content.ui.ContentOverlayVisuals;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4f;

import java.util.List;

/**
 * Renders required fluid row(s) for {@code FluidContainerContent}: inline 12×12 fluid icon,
 * fluid name/id, and exact mB quantity in accent blue.
 */
public final class FluidRequirementTooltipComponent implements ClientTooltipComponent {

    public record FluidRow(ContentStack<?, ?> stack, Component name, String amountText) {}

    private static final int rowHeight = 14;
    private static final int iconSize = 12;
    private static final int nameColor = 0xFFD9E2F2;
    private static final int amountColor = ContentOverlayVisuals.accentBlue;

    private final List<FluidRow> rows;

    public FluidRequirementTooltipComponent(List<FluidRow> rows) {
        this.rows = List.copyOf(rows);
    }

    public List<FluidRow> rows() {
        return rows;
    }

    @Override
    public int getHeight() {
        return rows.isEmpty() ? 0 : rows.size() * rowHeight + 2;
    }

    @Override
    public int getWidth(Font font) {
        int maxW = 0;
        for (FluidRow row : rows) {
            int w = iconSize + 4 + font.width(row.name()) + 10 + font.width(row.amountText());
            if (w > maxW) {
                maxW = w;
            }
        }
        return maxW;
    }

    @Override
    public void renderText(Font font, int mouseX, int mouseY, Matrix4f matrix, MultiBufferSource.BufferSource buffer) {
        int totalW = getWidth(font);
        for (int i = 0; i < rows.size(); i++) {
            FluidRow row = rows.get(i);
            int ry = mouseY + 1 + i * rowHeight;
            font.drawInBatch(
                row.name(),
                mouseX + iconSize + 4,
                ry + 2,
                nameColor,
                true,
                matrix,
                buffer,
                Font.DisplayMode.NORMAL,
                0,
                15728880
            );
            int amtW = font.width(row.amountText());
            font.drawInBatch(
                row.amountText(),
                mouseX + totalW - amtW,
                ry + 2,
                amountColor,
                true,
                matrix,
                buffer,
                Font.DisplayMode.NORMAL,
                0,
                15728880
            );
        }
    }

    @Override
    public void renderImage(Font font, int x, int y, GuiGraphics graphics) {
        if (rows.isEmpty()) {
            return;
        }
        ContentRenderBatch.render(graphics, batch -> {
            for (int i = 0; i < rows.size(); i++) {
                ContentStack<?, ?> stack = rows.get(i).stack();
                if (stack != null && !stack.isEmpty()) {
                    batch.submitStackBase(stack, x, y + 1 + i * rowHeight, iconSize, iconSize);
                }
            }
        });
    }
}
