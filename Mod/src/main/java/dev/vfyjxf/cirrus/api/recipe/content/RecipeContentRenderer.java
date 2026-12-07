package dev.vfyjxf.cirrus.api.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRendererApi;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Unified, batch-first renderer contract for {@link RecipeContent} types.
 *
 * <p>All rendering goes through {@link ContentRenderBatch} ({@link #submit},
 * {@link ContentRenderBatch#submitRecipeContent}, or {@link ContentRenderBatch#render}).
 */
public interface RecipeContentRenderer<C extends RecipeContent> {

    static <C extends RecipeContent> RecipeContentRenderer<C> getRenderer(RecipeContentType<C> type) {
        Checks.checkNotNull(type, "type");
        return RecipeContentRendererApi.instance().getRenderer(type);
    }

    @SuppressWarnings("unchecked")
    static <C extends RecipeContent> RecipeContentRenderer<C> getRenderer(C content) {
        Checks.checkNotNull(content, "content");
        return (RecipeContentRenderer<C>) getRenderer(
            (RecipeContentType<? extends RecipeContent>) content.recipeType()
        );
    }

    default int visualCount(C content) {
        return 0;
    }

    /**
     * Submits the visual at {@code visualIndex} into {@code batch}, honoring {@link RenderOptions}.
     */
    void submit(
        ContentRenderBatch batch,
        C content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    );

    default void submit(
        ContentRenderBatch batch,
        C content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height
    ) {
        submit(batch, content, visualIndex, x, y, width, height, RenderOptions.baseOnly);
    }

    default @Nullable Tooltip tooltip(C content, int visualIndex, TooltipContext context) {
        return null;
    }

    default @Nullable Tooltip tooltip(C content, TooltipContext context) {
        return tooltip(content, 0, context);
    }

    default @Nullable TooltipStack<?> tooltipStack(C content, int visualIndex) {
        return null;
    }

    default @Nullable TooltipStack<?> tooltipStack(C content) {
        return tooltipStack(content, 0);
    }

    default ContentPresentation resolvePresentation(C content, PresentationContext context) {
        return ContentPresentation.standardSlot(
            context.catalyst() ? PresentationGroups.catalyst : PresentationGroups.unknown
        );
    }

    Component getName(C content);
}
