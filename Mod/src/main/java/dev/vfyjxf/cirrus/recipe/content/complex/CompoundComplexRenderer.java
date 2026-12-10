package dev.vfyjxf.cirrus.recipe.content.complex;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.complex.CompoundContent;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashSet;

public final class CompoundComplexRenderer implements ComplexContentRenderer<CompoundContent> {

    public static final CompoundComplexRenderer instance = new CompoundComplexRenderer();

    private CompoundComplexRenderer() {}

    @Override
    public int visualCount(CompoundContent content) {
        int total = 0;
        for (InputContent child : content.contents()) {
            total += Math.max(0, childRenderer(child).visualCount(child));
        }
        return total;
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        CompoundContent content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        ChildVisual target = locateChildVisual(content, visualIndex);
        if (target == null) {
            return;
        }
        target.renderer().submit(batch, target.child(), target.localIndex(), x, y, width, height, options);
    }

    @Override
    public @Nullable Tooltip tooltip(CompoundContent content, int visualIndex, TooltipContext context) {
        ChildVisual target = locateChildVisual(content, visualIndex);
        if (target == null) {
            return null;
        }
        return target.renderer().tooltip(target.child(), target.localIndex(), context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(CompoundContent content, int visualIndex) {
        ChildVisual target = locateChildVisual(content, visualIndex);
        if (target == null) {
            return null;
        }
        return target.renderer().tooltipStack(target.child(), target.localIndex());
    }

    @Override
    public Component getName(CompoundContent content) {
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
        if (names.isEmpty()) {
            return Component.literal("-");
        }
        String joined = String.join(" | ", names);
        if (content.contents().size() > names.size()) {
            joined = joined + " | ...";
        }
        return Component.literal(joined);
    }

    private @Nullable ChildVisual locateChildVisual(CompoundContent content, int visualIndex) {
        int total = visualCount(content);
        if (total <= 0) {
            return null;
        }
        int remaining = Math.floorMod(visualIndex, total);
        for (InputContent child : content.contents()) {
            RecipeContentRenderer<InputContent> renderer = childRenderer(child);
            int count = Math.max(0, renderer.visualCount(child));
            if (remaining < count) {
                return new ChildVisual(child, renderer, remaining);
            }
            remaining -= count;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static RecipeContentRenderer<InputContent> childRenderer(InputContent child) {
        return (RecipeContentRenderer<InputContent>) (RecipeContentRenderer<?>) RecipeContentRenderer
                .getRenderer((RecipeContent) child);
    }

    private record ChildVisual(InputContent child, RecipeContentRenderer<InputContent> renderer, int localIndex) {}
}
