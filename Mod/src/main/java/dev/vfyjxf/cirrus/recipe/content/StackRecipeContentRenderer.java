package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public final class StackRecipeContentRenderer implements RecipeContentRenderer<StackContent<?, ?>> {

    public static final StackRecipeContentRenderer instance = new StackRecipeContentRenderer();

    private StackRecipeContentRenderer() {}

    @Override
    public int visualCount(StackContent<?, ?> content) {
        return content.notEmpty() ? 1 : 0;
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        StackContent<?, ?> content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        RecipeContentRenderSupport.submitContentStack(batch, content, content.content(), x, y, width, height, options);
    }

    @Override
    public @Nullable Tooltip tooltip(StackContent<?, ?> content, int visualIndex, TooltipContext context) {
        return RecipeContentRenderSupport.tooltipForStack(
            RecipeContentRenderSupport.stackForTooltipDisplay(content, content.content()),
            context
        );
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(StackContent<?, ?> content, int visualIndex) {
        return RecipeContentRenderSupport
                .tooltipStackForStack(RecipeContentRenderSupport.stackForTooltipDisplay(content, content.content()));
    }

    @Override
    public ContentPresentation resolvePresentation(StackContent<?, ?> content, PresentationContext context) {
        return ContentPresentationRegistry.instance().resolve(content, context);
    }

    @Override
    public Component getName(StackContent<?, ?> content) {
        ContentStack<?, ?> stack = content.content();
        return Component.literal(RecipeContentRenderSupport.stackLabel(stack));
    }
}
