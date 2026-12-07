package dev.vfyjxf.cirrus.recipe.content.complex;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRenderSupport;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Generic fallback {@link ComplexContentRenderer} used for {@link dev.vfyjxf.cirrus.api.recipe.content.complex.FallbackComplexContent}
 * and any unregistered third-party {@link ComplexContent} implementation.
 */
public final class FallbackComplexRenderer implements ComplexContentRenderer<ComplexContent> {

    public static final FallbackComplexRenderer instance = new FallbackComplexRenderer();

    private FallbackComplexRenderer() {}

    @Override
    public int visualCount(ComplexContent content) {
        return RecipeContentRenderSupport.enumeratedVisuals(content).size();
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        ComplexContent content,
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
    public @Nullable Tooltip tooltip(ComplexContent content, int visualIndex, TooltipContext context) {
        ContentStack<?, ?> stack = RecipeContentRenderSupport.stackForTooltipDisplay(
            content,
            RecipeContentRenderSupport.visualAt(RecipeContentRenderSupport.enumeratedVisuals(content), visualIndex)
        );
        return stack.isEmpty() ? null : RecipeContentRenderSupport.tooltipForStack(stack, context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(ComplexContent content, int visualIndex) {
        return RecipeContentRenderSupport.tooltipStackForStack(
            RecipeContentRenderSupport.stackForTooltipDisplay(
                content,
                RecipeContentRenderSupport.visualAt(RecipeContentRenderSupport.enumeratedVisuals(content), visualIndex)
            )
        );
    }

    @Override
    public Component getName(ComplexContent content) {
        String label = RecipeContentRenderSupport.labelForEnumeratedInput(content);
        if (!"-".equals(label)) {
            return Component.literal(label);
        }
        String simple = content.getClass().getSimpleName();
        return Component.literal(simple.isEmpty() ? "-" : simple);
    }
}
