package dev.vfyjxf.cirrus.api.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Extensible visual/rendering delegate for a concrete {@link ComplexContent} subtype.
 *
 * <p>Registered via {@link dev.vfyjxf.cirrus.api.register.RecipeContentRendererRegister#registerComplexRenderer}
 * so built-in and third-party {@link ComplexContent} implementations own their visual enumeration,
 * batch submission, base tooltip, tooltip stack, and display name without centralized
 * {@code instanceof} chains in {@link dev.vfyjxf.cirrus.recipe.content.ComplexRecipeContentRenderer}.
 */
public interface ComplexContentRenderer<C extends ComplexContent> {

    default int visualCount(C content) {
        return 0;
    }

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

    default @Nullable Tooltip tooltip(C content, int visualIndex, TooltipContext context) {
        return null;
    }

    default @Nullable TooltipStack<?> tooltipStack(C content, int visualIndex) {
        return null;
    }

    Component getName(C content);
}
