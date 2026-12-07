package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.TagStackContent;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public final class TagStackRecipeContentRenderer implements RecipeContentRenderer<TagStackContent<?>> {

    public static final TagStackRecipeContentRenderer instance = new TagStackRecipeContentRenderer();

    private TagStackRecipeContentRenderer() {}

    @Override
    public int visualCount(TagStackContent<?> content) {
        return RecipeContentRenderSupport.enumeratedVisuals(content).size();
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        TagStackContent<?> content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        ContentStack<?, ?> candidate = RecipeContentRenderSupport
                .visualAt(RecipeContentRenderSupport.enumeratedVisuals(content), visualIndex);
        RecipeContentRenderSupport.submitContentStack(batch, content, candidate, x, y, width, height, options);
    }

    @Override
    public @Nullable Tooltip tooltip(TagStackContent<?> content, int visualIndex, TooltipContext context) {
        ContentStack<?, ?> stack = RecipeContentRenderSupport.stackForTooltipDisplay(
            content,
            RecipeContentRenderSupport.visualAt(RecipeContentRenderSupport.enumeratedVisuals(content), visualIndex)
        );
        return stack.isEmpty() ? null : RecipeContentRenderSupport.tooltipForStack(stack, context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(TagStackContent<?> content, int visualIndex) {
        return RecipeContentRenderSupport
                .tooltipStackForStack(
                    RecipeContentRenderSupport.stackForTooltipDisplay(
                        content,
                        RecipeContentRenderSupport
                                .visualAt(RecipeContentRenderSupport.enumeratedVisuals(content), visualIndex)
                    )
                );
    }

    @Override
    public ContentPresentation resolvePresentation(TagStackContent<?> content, PresentationContext context) {
        return ContentPresentationRegistry.instance().resolve(content, context);
    }

    @Override
    public Component getName(TagStackContent<?> content) {
        return Component.literal("#" + content.tagKey().location());
    }
}
