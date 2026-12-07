package dev.vfyjxf.cirrus.recipe.content.complex;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.complex.IntersectionContent;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRenderSupport;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.eclipse.collections.api.list.ImmutableList;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashSet;

public final class IntersectionComplexRenderer implements ComplexContentRenderer<IntersectionContent> {

    public static final IntersectionComplexRenderer instance = new IntersectionComplexRenderer();

    private IntersectionComplexRenderer() {}

    @Override
    public int visualCount(IntersectionContent content) {
        ImmutableList<ContentStack<?, ?>> visuals = RecipeContentRenderSupport.enumeratedVisuals(content);
        if (!visuals.isEmpty()) {
            return visuals.size();
        }
        InputContent primary = primaryChild(content);
        return primary == null ? 0 : childRenderer(primary).visualCount(primary);
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        IntersectionContent content,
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
        InputContent primary = primaryChild(content);
        if (primary != null) {
            childRenderer(primary).submit(batch, primary, visualIndex, x, y, width, height, options);
        }
    }

    @Override
    public @Nullable Tooltip tooltip(IntersectionContent content, int visualIndex, TooltipContext context) {
        ImmutableList<ContentStack<?, ?>> visuals = RecipeContentRenderSupport.enumeratedVisuals(content);
        if (!visuals.isEmpty()) {
            ContentStack<?, ?> stack = RecipeContentRenderSupport
                    .stackForTooltipDisplay(content, RecipeContentRenderSupport.visualAt(visuals, visualIndex));
            return stack.isEmpty() ? null : RecipeContentRenderSupport.tooltipForStack(stack, context);
        }
        InputContent primary = primaryChild(content);
        return primary == null ? null : childRenderer(primary).tooltip(primary, visualIndex, context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(IntersectionContent content, int visualIndex) {
        ImmutableList<ContentStack<?, ?>> visuals = RecipeContentRenderSupport.enumeratedVisuals(content);
        if (!visuals.isEmpty()) {
            ContentStack<?, ?> stack = RecipeContentRenderSupport
                    .stackForTooltipDisplay(content, RecipeContentRenderSupport.visualAt(visuals, visualIndex));
            return RecipeContentRenderSupport.tooltipStackForStack(stack);
        }
        InputContent primary = primaryChild(content);
        return primary == null ? null : childRenderer(primary).tooltipStack(primary, visualIndex);
    }

    @Override
    public Component getName(IntersectionContent content) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (InputContent child : content.contents()) {
            Component childName = childRenderer(child).getName(child);
            if (childName != null && !childName.getString().isBlank()) {
                names.add(childName.getString());
            }
            if (names.size() >= 3) {
                break;
            }
        }
        return names.isEmpty() ? Component.literal("-") : Component.literal(String.join(" & ", names));
    }

    private static @Nullable InputContent primaryChild(IntersectionContent content) {
        return content.contents().isEmpty() ? null : content.contents().get(0);
    }

    @SuppressWarnings("unchecked")
    private static RecipeContentRenderer<InputContent> childRenderer(InputContent child) {
        return (RecipeContentRenderer<InputContent>) (RecipeContentRenderer<?>) RecipeContentRenderer
                .getRenderer((RecipeContent) child);
    }
}
