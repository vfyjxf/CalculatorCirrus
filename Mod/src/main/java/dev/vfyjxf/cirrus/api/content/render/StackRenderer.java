package dev.vfyjxf.cirrus.api.content.render;

import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.content.ClientContentApiImpl;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

/**
 * Unified, batch-first renderer contract for {@link ContentStack} types (items, fluids, Mekanism
 * chemicals, and third-party modded stacks).
 *
 * <p>All rendering goes through {@link ContentRenderBatch} ({@link #submit},
 * {@link ContentRenderBatch#submitStack}, or {@link ContentRenderBatch#render}).
 */
public interface StackRenderer<T, S> {

    static <T, S> StackRenderer<T, S> getStackRenderer(StackType<T, S> stackType) {
        return ClientContentApiImpl.instance().getStackRenderer(stackType);
    }

    static <T, S> StackRenderer<T, S> emptyRenderer() {
        return EmptyStackRenderer.castStackRenderer();
    }

    static <T, S> StackRenderer<T, S> getStackRenderer(ContentStack<T, S> stack) {
        return stack.isEmpty() ? emptyRenderer() : getStackRenderer(stack.type());
    }

    /**
     * Submits {@code stack} into {@code batch} at {@code (x, y, width, height)} honoring all
     * pass/decoration/tint controls in {@code options}.
     */
    void submit(
        ContentRenderBatch batch,
        ContentStack<T, S> stack,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    );

    default void submit(ContentRenderBatch batch, ContentStack<T, S> stack, int x, int y, int width, int height) {
        submit(batch, stack, x, y, width, height, RenderOptions.decorated);
    }

    default void submitBase(ContentRenderBatch batch, ContentStack<T, S> stack, int x, int y, int width, int height) {
        submit(batch, stack, x, y, width, height, RenderOptions.baseOnly);
    }

    /**
     * Default human-readable count/amount overlay text for this stack type (empty when omitted).
     * Callers can override per submission via {@link RenderOptions#countFormatter()} or
     * {@link RenderOptions#countLabelOverride()}.
     */
    default String formatCount(ContentStack<T, S> stack) {
        return "";
    }

    default Font getFont(S stack, Minecraft minecraft) {
        return minecraft.font;
    }

    Tooltip getTooltip(S stack, TooltipContext context);

    Component getName(S stack);
}
