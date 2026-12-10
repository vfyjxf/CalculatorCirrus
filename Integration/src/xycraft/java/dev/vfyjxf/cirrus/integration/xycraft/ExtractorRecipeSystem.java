package dev.vfyjxf.cirrus.integration.xycraft;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;
import tv.soaryn.xycraft.core.utils.rules.IRule;
import tv.soaryn.xycraft.machines.content.recipes.producers.extractor.ExtractorRecipe;
import tv.soaryn.xycraft.machines.content.registries.MachinesContent;
import tv.soaryn.xycraft.machines.content.registries.MachinesRecipeTypes;

/**
 * Strongly-typed {@link BasicVanillaSystem} for XyCraft Machines {@link ExtractorRecipe}s.
 * Directly interprets {@link IRule} block/fluid environment requirements as non-consumed catalysts.
 */
public final class ExtractorRecipeSystem extends BasicVanillaSystem<ExtractorRecipe> {

    public static final Namespace systemId = Namespace.of("xycraft_machines", "extractor");

    public ExtractorRecipeSystem() {
        super(systemId, MachinesRecipeTypes.Extractor.type(), holder -> !holder.value().hidden());
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(MachinesContent.Block.Extractor);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<ExtractorRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<ExtractorRecipe> holder) {
        ExtractorRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));

        XyCraftRuleHelper.addRuleCatalyst(builder, "target", recipe.target());
        int adjIndex = 0;
        for (IRule adj : recipe.adjacentRules()) {
            XyCraftRuleHelper.addRuleCatalyst(builder, "adjacent_" + adjIndex++, adj);
        }
        recipe.catalyst().ifPresent(cat -> XyCraftRuleHelper.addRuleCatalyst(builder, "catalyst", cat));
        recipe.waterloggedFluid().ifPresent(fluidType -> {
            InputContent content = XyCraftRuleHelper.fromFluidType(fluidType);
            if (!content.isEmpty()) {
                builder.namedInput(
                    "waterlogged",
                    content,
                    ProjectionAttributes.empty(),
                    ProjectionTags.of(ProjectionKeys.Tags.catalyst)
                );
            }
        });

        XyCraftRuleHelper.addTicks(builder, recipe.ticks());

        int outputCount = 0;
        if (recipe.isFluidRecipe()) {
            FluidStack fluidOut = recipe.getFluidOutput();
            if (!fluidOut.isEmpty()) {
                builder.output(OutputContent.fromFluidStack(fluidOut));
                outputCount++;
            }
        } else {
            ItemStack itemOut = recipe.getItemOutput();
            if (!itemOut.isEmpty()) {
                builder.output(OutputContent.fromItemStack(itemOut));
                outputCount++;
            }
        }

        if (outputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        return ResolveResult.resolved(builder.build());
    }
}
