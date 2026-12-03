package dev.vfyjxf.cirrus.recipe.content;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FluidContainerContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.ToolUsageContent;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipStack;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public final class ComplexRecipeContentRenderer implements RecipeContentRenderer<ComplexContent> {

    public static final ComplexRecipeContentRenderer instance = new ComplexRecipeContentRenderer();

    private ComplexRecipeContentRenderer() {}

    @Override
    public int visualCount(ComplexContent content) {
        if (content instanceof ToolUsageContent tool) {
            return ingredientRenderer(tool).visualCount(tool.ingredient());
        }
        if (content instanceof FluidContainerContent fluidContainer && fluidContainer.sampleContainer().notEmpty()) {
            return 1;
        }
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
        if (content instanceof DurabilityContent durability) {
            if (options.drawBase()) {
                DurabilityContentVisual.submitUnderlay(batch, durability, x, y, width, height, options.tintColor());
                ingredientRenderer(durability).submit(
                    batch,
                    durability.ingredient(),
                    visualIndex,
                    x,
                    y,
                    width,
                    height,
                    options.withoutDecorations()
                );
            }
            if (options.drawBase() || options.drawOverlay()) {
                DurabilityContentVisual.submitOverlay(batch, durability, x, y, width, height, options.tintColor());
            }
            return;
        }
        if (content instanceof EnergyToolContent powered) {
            if (options.drawBase()) {
                EnergyToolContentVisual.submitUnderlay(batch, powered, x, y, width, height, options.tintColor());
                ingredientRenderer(powered).submit(
                    batch,
                    powered.ingredient(),
                    visualIndex,
                    x,
                    y,
                    width,
                    height,
                    options.withoutDecorations()
                );
            }
            if (options.drawBase() || options.drawOverlay()) {
                EnergyToolContentVisual.submitOverlay(batch, powered, x, y, width, height, options.tintColor());
            }
            return;
        }
        if (content instanceof FluidContainerContent fluidContainer) {
            RecipeContentRenderSupport.submitContentStack(
                batch,
                content,
                fluidContainer.sampleContainer(),
                x,
                y,
                width,
                height,
                options
            );
            return;
        }
        ContentStack<?, ?> candidate = RecipeContentRenderSupport
                .visualAt(RecipeContentRenderSupport.enumeratedVisuals(content), visualIndex);
        RecipeContentRenderSupport.submitContentStack(batch, content, candidate, x, y, width, height, options);
    }

    @Override
    public @Nullable Tooltip tooltip(ComplexContent content, int visualIndex, TooltipContext context) {
        if (content instanceof DurabilityContent durability) {
            Tooltip tooltip = ingredientRenderer(durability).tooltip(durability.ingredient(), visualIndex, context);
            if (tooltip == null) {
                tooltip = Tooltip.create();
            }
            tooltip.add(CirrusLangs.Content.durabilityCost.component(), Tooltip.title);
            tooltip.add(CirrusLangs.Content.durabilityCostDesc.component(durability.durabilityCost()));
            int maxDur = durability.maxDurability();
            if (maxDur > 0) {
                tooltip.add(CirrusLangs.Content.durabilityCostUses.component(durability.usesPerTool(), maxDur));
            }
            return tooltip;
        }
        if (content instanceof EnergyToolContent powered) {
            Tooltip tooltip = ingredientRenderer(powered).tooltip(powered.ingredient(), visualIndex, context);
            if (tooltip == null) {
                tooltip = Tooltip.create();
            }
            tooltip.add(CirrusLangs.Content.energyToolCost.component(), Tooltip.title);
            tooltip.add(CirrusLangs.Content.energyToolCostDesc.component(powered.energyCost()));
            long maxCap = powered.maxCapacity();
            if (maxCap > 0L) {
                tooltip.add(CirrusLangs.Content.energyToolCostUses.component(powered.usesPerTool(), maxCap));
            }
            return tooltip;
        }
        if (content instanceof FluidContainerContent fluidContainer) {
            Tooltip tooltip = RecipeContentRenderSupport
                    .tooltipForStack(fluidContainer.sampleContainer().copyWithAmount(content.amount()), context);
            if (tooltip == null) {
                tooltip = Tooltip.create();
            }
            tooltip.add(CirrusLangs.Content.fluidContainer.component(), Tooltip.title);
            tooltip.add(CirrusLangs.Content.fluidContainerDesc.component());
            for (ContentStack<?, ?> required : fluidContainer.requiredFluids()) {
                tooltip.add(
                    Component.literal(
                        RecipeContentRenderSupport.stackLabel(required.copyWithAmount(Math.max(1L, required.amount())))
                    )
                );
            }
            return tooltip;
        }
        ContentStack<?, ?> stack = RecipeContentRenderSupport.stackForTooltipDisplay(
            content,
            RecipeContentRenderSupport.visualAt(RecipeContentRenderSupport.enumeratedVisuals(content), visualIndex)
        );
        return stack.isEmpty() ? null : RecipeContentRenderSupport.tooltipForStack(stack, context);
    }

    @Override
    public @Nullable TooltipStack<?> tooltipStack(ComplexContent content, int visualIndex) {
        if (content instanceof ToolUsageContent tool) {
            return ingredientRenderer(tool).tooltipStack(tool.ingredient(), visualIndex);
        }
        if (content instanceof FluidContainerContent fluidContainer) {
            return RecipeContentRenderSupport
                    .tooltipStackForStack(fluidContainer.sampleContainer().copyWithAmount(content.amount()));
        }
        return RecipeContentRenderSupport
                .tooltipStackForStack(
                    RecipeContentRenderSupport.stackForTooltipDisplay(
                        content,
                        RecipeContentRenderSupport
                                .visualAt(RecipeContentRenderSupport.enumeratedVisuals(content), visualIndex)
                    )
                );
    }

    @Override
    public Component getName(ComplexContent content) {
        if (content instanceof DurabilityContent durability) {
            Component baseName = ingredientRenderer(durability).getName(durability.ingredient());
            return CirrusLangs.Content.durabilityCostName.component(baseName, durability.durabilityCost());
        }
        if (content instanceof EnergyToolContent powered) {
            Component baseName = ingredientRenderer(powered).getName(powered.ingredient());
            return CirrusLangs.Content.energyToolCostName.component(baseName, powered.energyCost());
        }
        if (content instanceof FluidContainerContent) {
            return CirrusLangs.Content.fluidContainer.component();
        }
        return Component.literal(RecipeContentRenderSupport.labelForEnumeratedInput(content));
    }

    @SuppressWarnings("unchecked")
    private static RecipeContentRenderer<InputContent> ingredientRenderer(ToolUsageContent tool) {
        return (RecipeContentRenderer<InputContent>) (RecipeContentRenderer<?>) RecipeContentRenderer
                .getRenderer((RecipeContent) tool.ingredient());
    }
}
