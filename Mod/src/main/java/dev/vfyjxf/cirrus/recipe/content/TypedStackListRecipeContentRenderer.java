package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.TypedStackListContent;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public final class TypedStackListRecipeContentRenderer implements RecipeContentRenderer<TypedStackListContent<?, ?>> {

    public static final TypedStackListRecipeContentRenderer instance = new TypedStackListRecipeContentRenderer();

    private TypedStackListRecipeContentRenderer() {}

    @Override
    public int visualCount(TypedStackListContent<?, ?> content) {
        return content.stacks().size();
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        TypedStackListContent<?, ?> content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        ContentStack<?, ?> candidate = RecipeContentRenderSupport.visualAt(content.stacks(), visualIndex);
        RecipeContentRenderSupport.submitContentStack(batch, content, candidate, x, y, width, height, options);
    }

    @Override
    public @Nullable Tooltip tooltip(TypedStackListContent<?, ?> content, int visualIndex, TooltipContext context) {
        ContentStack<?, ?> stack = RecipeContentRenderSupport
                .stackForTooltipDisplay(content, RecipeContentRenderSupport.visualAt(content.stacks(), visualIndex));
        return stack.isEmpty() ? null : RecipeContentRenderSupport.tooltipForStack(stack, context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(TypedStackListContent<?, ?> content, int visualIndex) {
        return RecipeContentRenderSupport.tooltipStackForStack(
            RecipeContentRenderSupport
                    .stackForTooltipDisplay(content, RecipeContentRenderSupport.visualAt(content.stacks(), visualIndex))
        );
    }

    @Override
    public ContentPresentation resolvePresentation(TypedStackListContent<?, ?> content, PresentationContext context) {
        return ContentPresentationRegistry.instance().resolve(content, context);
    }

    @Override
    public Component getName(TypedStackListContent<?, ?> content) {
        return Component.literal(RecipeContentRenderSupport.labelForStacks(content.stacks()));
    }
}
