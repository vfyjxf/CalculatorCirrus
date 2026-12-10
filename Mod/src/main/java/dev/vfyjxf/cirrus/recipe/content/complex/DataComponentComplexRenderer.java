package dev.vfyjxf.cirrus.recipe.content.complex;

import dev.vfyjxf.cirrus.api.content.ContentApi;
import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DataComponentContent;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRenderSupport;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.eclipse.collections.api.list.ImmutableList;
import org.eclipse.collections.impl.factory.Lists;
import org.jspecify.annotations.Nullable;

public final class DataComponentComplexRenderer implements ComplexContentRenderer<DataComponentContent<?>> {

    public static final DataComponentComplexRenderer instance = new DataComponentComplexRenderer();

    private DataComponentComplexRenderer() {}

    @Override
    public int visualCount(DataComponentContent<?> content) {
        return sampleStacks(content).size();
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        DataComponentContent<?> content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        ContentStack<?, ?> sample = RecipeContentRenderSupport.visualAt(sampleStacks(content), visualIndex);
        RecipeContentRenderSupport.submitContentStack(batch, content, sample, x, y, width, height, options);
    }

    @Override
    public @Nullable Tooltip tooltip(DataComponentContent<?> content, int visualIndex, TooltipContext context) {
        ContentStack<?, ?> sample = RecipeContentRenderSupport
                .stackForTooltipDisplay(content, RecipeContentRenderSupport.visualAt(sampleStacks(content), visualIndex));
        return sample.isEmpty() ? null : RecipeContentRenderSupport.tooltipForStack(sample, context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(DataComponentContent<?> content, int visualIndex) {
        ContentStack<?, ?> sample = RecipeContentRenderSupport
                .stackForTooltipDisplay(content, RecipeContentRenderSupport.visualAt(sampleStacks(content), visualIndex));
        return RecipeContentRenderSupport.tooltipStackForStack(sample);
    }

    @Override
    public Component getName(DataComponentContent<?> content) {
        ImmutableList<ContentStack<?, ?>> samples = sampleStacks(content);
        if (!samples.isEmpty()) {
            return Component.literal(RecipeContentRenderSupport.labelForStacks(samples));
        }
        return Component.literal(content.contentType().typeId().toString());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static ImmutableList<ContentStack<?, ?>> sampleStacks(DataComponentContent<?> content) {
        if (content.contentObjects().isEmpty()) {
            return Lists.immutable.empty();
        }
        ContentType contentType = content.contentType();
        StackType stackType = resolveStackType(contentType);
        if (stackType == null) {
            return Lists.immutable.empty();
        }
        var out = Lists.mutable.<ContentStack<?, ?>>empty();
        long amount = Math.max(1L, content.amount());
        for (Object obj : content.contentObjects()) {
            try {
                Object rawStack = stackType.fromContent(obj, amount, content.componentPatch());
                ContentStack stack = ContentStack.fromStack(stackType, rawStack, amount);
                if (stack.notEmpty()) {
                    out.add(stack.normalize());
                }
            } catch (RuntimeException ignored) {
                // Skip entries that cannot be materialized into a preview stack.
            }
        }
        return out.toImmutable();
    }

    private static @Nullable StackType<?, ?> resolveStackType(ContentType<?> contentType) {
        try {
            ContentApi api = ContentApi.instance();
            return api.hasStackType(contentType) ? api.getStackType(contentType) : null;
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }
}
