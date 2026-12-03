package dev.vfyjxf.cirrus.integration.malum;

import com.sammy.malum.common.recipe.SpiritInfusionRecipe;
import com.sammy.malum.core.systems.recipe.SpiritIngredient;
import com.sammy.malum.registry.common.block.MalumBlocks;
import com.sammy.malum.registry.common.recipe.MalumRecipeTypes;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.neoforge.common.crafting.SizedIngredient;
import org.jspecify.annotations.Nullable;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Malum {@link SpiritInfusionRecipe}s,
 * including component carry-over via {@link SpiritInfusionRecipe#carryOverComponentData}.
 */
public final class SpiritInfusionRecipeSystem extends BasicVanillaSystem<SpiritInfusionRecipe> {

    public static final Namespace systemId = Namespace.of("malum", "spirit_infusion");
    private static final SlotAddress primarySlotAddress = SlotAddress.inputNamed("primary");

    public SpiritInfusionRecipeSystem() {
        super(systemId, MalumRecipeTypes.SPIRIT_INFUSION);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(MalumBlocks.SPIRIT_ALTAR.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<SpiritInfusionRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<SpiritInfusionRecipe> holder) {
        SpiritInfusionRecipe recipe = holder.value();
        if (recipe.result.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        int inputCount = 0;

        if (recipe.input != null) {
            InputContent primary = InputContent.fromItemIngredient(recipe.input);
            if (!primary.isEmpty()) {
                ProjectionTags primaryTags = recipe.carryOverComponentData
                        ? ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                        : ProjectionTags.empty();
                builder.namedInput("primary", primary, ProjectionAttributes.empty(), primaryTags);
                inputCount++;
            }
        }

        for (SizedIngredient extra : recipe.extraInputs) {
            if (extra != null) {
                InputContent content = InputContent.fromItemIngredient(extra);
                if (!content.isEmpty()) {
                    builder.input(content);
                    inputCount++;
                }
            }
        }

        for (SpiritIngredient spirit : recipe.spirits) {
            if (spirit != null) {
                ItemStack spiritStack = spirit.asItemStack();
                if (!spiritStack.isEmpty()) {
                    builder.input(InputContent.fromItemStack(spiritStack));
                    inputCount++;
                }
            }
        }

        if (inputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        if (recipe.carryOverComponentData) {
            ComponentInheritanceSpec inheritance = ComponentInheritanceSpec.inheritAll(primarySlotAddress);
            ProjectionAttributes outAttrs = ProjectionAttributes
                    .of(ProjectionKeys.componentInheritance, inheritance)
                    .with(ProjectionKeys.upgradeSourceSlot, primarySlotAddress);
            builder.tag(ProjectionKeys.Tags.componentUpgrade)
                    .output(OutputContent.fromItemStack(recipe.result), outAttrs, ProjectionTags.of(ProjectionKeys.Tags.upgradeResult));
        } else {
            builder.output(OutputContent.fromItemStack(recipe.result));
        }

        return ResolveResult.resolved(builder.build());
    }
}
