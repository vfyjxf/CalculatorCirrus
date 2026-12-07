package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Pure IoC delegating router for {@link ComplexContent}.
 *
 * <p>All visual/rendering responsibilities are delegated to subtype-registered
 * {@link ComplexContentRenderer} instances via {@link RecipeContentRendererApi#getComplexRenderer},
 * and all UI presentation decisions are delegated to {@link ContentPresentationRegistry#resolve}.
 */
public final class ComplexRecipeContentRenderer implements RecipeContentRenderer<ComplexContent> {

    public static final ComplexRecipeContentRenderer instance = new ComplexRecipeContentRenderer();

    private ComplexRecipeContentRenderer() {}

    @Override
    public int visualCount(ComplexContent content) {
        return delegate(content).visualCount(content);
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
        delegate(content).submit(batch, content, visualIndex, x, y, width, height, options);
    }

    @Override
    public @Nullable Tooltip tooltip(ComplexContent content, int visualIndex, TooltipContext context) {
        return delegate(content).tooltip(content, visualIndex, context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(ComplexContent content, int visualIndex) {
        return delegate(content).tooltipStack(content, visualIndex);
    }

    @Override
    public ContentPresentation resolvePresentation(ComplexContent content, PresentationContext context) {
        return ContentPresentationRegistry.instance().resolve(content, context);
    }

    @Override
    public Component getName(ComplexContent content) {
        return delegate(content).getName(content);
    }

    private static ComplexContentRenderer<ComplexContent> delegate(ComplexContent content) {
        return RecipeContentRendererApi.instance().getComplexRenderer(content);
    }
}
