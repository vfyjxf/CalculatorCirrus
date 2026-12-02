package dev.vfyjxf.cirrus.api.content.render;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import net.minecraft.network.chat.Component;

@SuppressWarnings({"rawtypes", "unchecked"})
final class EmptyStackRenderer implements StackRenderer {

    private static final EmptyStackRenderer instance = new EmptyStackRenderer();

    static <T, S> StackRenderer<T, S> castStackRenderer() {
        return instance;
    }

    private EmptyStackRenderer() {}

    @Override
    public void submit(
        ContentRenderBatch batch,
        ContentStack stack,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {}

    @Override
    public Tooltip getTooltip(Object stack, TooltipContext context) {
        return Tooltip.create();
    }

    @Override
    public Component getName(Object stack) {
        return Component.empty();
    }
}
