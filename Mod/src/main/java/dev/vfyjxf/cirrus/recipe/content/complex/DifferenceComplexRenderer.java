package dev.vfyjxf.cirrus.recipe.content.complex;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DifferenceComponent;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRenderSupport;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.eclipse.collections.api.list.ImmutableList;
import org.jspecify.annotations.Nullable;

public final class DifferenceComplexRenderer implements ComplexContentRenderer<DifferenceComponent> {

    public static final DifferenceComplexRenderer instance = new DifferenceComplexRenderer();

    private DifferenceComplexRenderer() {}

    @Override
    public int visualCount(DifferenceComponent content) {
        ImmutableList<ContentStack<?, ?>> visuals = RecipeContentRenderSupport.enumeratedVisuals(content);
        if (!visuals.isEmpty()) {
            return visuals.size();
        }
        return childRenderer(content.required()).visualCount(content.required());
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        DifferenceComponent content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        ImmutableList<ContentStack<?, ?>> visuals = RecipeContentRenderSupport.enumeratedVisuals(content);
        if (!visuals.isEmpty()) {
            ContentStack<?, ?> stack = RecipeContentRenderSupport.visualAt(visuals, visualIndex);
            RecipeContentRenderSupport.submitContentStack(batch, content, stack, x, y, width, height, options);
            return;
        }
        childRenderer(content.required()).submit(batch, content.required(), visualIndex, x, y, width, height, options);
    }

    @Override
    public @Nullable Tooltip tooltip(DifferenceComponent content, int visualIndex, TooltipContext context) {
        ImmutableList<ContentStack<?, ?>> visuals = RecipeContentRenderSupport.enumeratedVisuals(content);
        if (!visuals.isEmpty()) {
            ContentStack<?, ?> stack = RecipeContentRenderSupport
                    .stackForTooltipDisplay(content, RecipeContentRenderSupport.visualAt(visuals, visualIndex));
            return stack.isEmpty() ? null : RecipeContentRenderSupport.tooltipForStack(stack, context);
        }
        return childRenderer(content.required()).tooltip(content.required(), visualIndex, context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(DifferenceComponent content, int visualIndex) {
        ImmutableList<ContentStack<?, ?>> visuals = RecipeContentRenderSupport.enumeratedVisuals(content);
        if (!visuals.isEmpty()) {
            ContentStack<?, ?> stack = RecipeContentRenderSupport
                    .stackForTooltipDisplay(content, RecipeContentRenderSupport.visualAt(visuals, visualIndex));
            return RecipeContentRenderSupport.tooltipStackForStack(stack);
        }
        return childRenderer(content.required()).tooltipStack(content.required(), visualIndex);
    }

    @Override
    public Component getName(DifferenceComponent content) {
        Component req = childRenderer(content.required()).getName(content.required());
        Component rej = childRenderer(content.rejected()).getName(content.rejected());
        return Component.literal(req.getString() + " - " + rej.getString());
    }

    @SuppressWarnings("unchecked")
    private static RecipeContentRenderer<InputContent> childRenderer(InputContent child) {
        return (RecipeContentRenderer<InputContent>) (RecipeContentRenderer<?>) RecipeContentRenderer
                .getRenderer((RecipeContent) child);
    }
}
