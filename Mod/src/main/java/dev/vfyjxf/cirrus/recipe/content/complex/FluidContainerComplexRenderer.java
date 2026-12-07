package dev.vfyjxf.cirrus.recipe.content.complex;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FluidContainerContent;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRenderSupport;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public final class FluidContainerComplexRenderer implements ComplexContentRenderer<FluidContainerContent> {

    public static final FluidContainerComplexRenderer instance = new FluidContainerComplexRenderer();

    private FluidContainerComplexRenderer() {}

    @Override
    public int visualCount(FluidContainerContent content) {
        return content.sampleContainer().notEmpty() ? 1 : 0;
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        FluidContainerContent content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        RecipeContentRenderSupport.submitContentStack(
            batch,
            content,
            content.sampleContainer(),
            x,
            y,
            width,
            height,
            options
        );
    }

    @Override
    public @Nullable Tooltip tooltip(FluidContainerContent content, int visualIndex, TooltipContext context) {
        return RecipeContentRenderSupport
                .tooltipForStack(content.sampleContainer().copyWithAmount(content.amount()), context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(FluidContainerContent content, int visualIndex) {
        return RecipeContentRenderSupport
                .tooltipStackForStack(content.sampleContainer().copyWithAmount(content.amount()));
    }

    @Override
    public Component getName(FluidContainerContent content) {
        return CirrusLangs.Content.fluidContainer.component();
    }
}
