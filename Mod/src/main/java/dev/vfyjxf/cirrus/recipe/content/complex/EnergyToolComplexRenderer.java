package dev.vfyjxf.cirrus.recipe.content.complex;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.recipe.content.EnergyToolContentVisual;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public final class EnergyToolComplexRenderer implements ComplexContentRenderer<EnergyToolContent> {

    public static final EnergyToolComplexRenderer instance = new EnergyToolComplexRenderer();

    private EnergyToolComplexRenderer() {}

    @Override
    public int visualCount(EnergyToolContent content) {
        return ingredientRenderer(content).visualCount(content.ingredient());
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        EnergyToolContent content,
        int visualIndex,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (options.drawBase()) {
            ingredientRenderer(content).submit(
                batch,
                content.ingredient(),
                visualIndex,
                x,
                y,
                width,
                height,
                options.withoutDecorations()
            );
        }
        if (options.drawOverlay()) {
            EnergyToolContentVisual.submitUnderlay(batch, content, x, y, width, height, options.tintColor());
            EnergyToolContentVisual.submitOverlay(batch, content, x, y, width, height, options.tintColor());
        }
    }

    @Override
    public @Nullable Tooltip tooltip(EnergyToolContent content, int visualIndex, TooltipContext context) {
        return ingredientRenderer(content).tooltip(content.ingredient(), visualIndex, context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(EnergyToolContent content, int visualIndex) {
        return ingredientRenderer(content).tooltipStack(content.ingredient(), visualIndex);
    }

    @Override
    public Component getName(EnergyToolContent content) {
        Component baseName = ingredientRenderer(content).getName(content.ingredient());
        return CirrusLangs.Content.energyToolCostName.component(baseName, content.energyCost());
    }

    @SuppressWarnings("unchecked")
    private static RecipeContentRenderer<InputContent> ingredientRenderer(EnergyToolContent content) {
        return (RecipeContentRenderer<InputContent>) (RecipeContentRenderer<?>) RecipeContentRenderer
                .getRenderer((RecipeContent) content.ingredient());
    }
}
