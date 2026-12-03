package dev.vfyjxf.cirrus.integration.ae2;

import appeng.core.definitions.AEItems;
import appeng.recipes.AERecipeTypes;
import appeng.recipes.entropy.EntropyMode;
import appeng.recipes.entropy.EntropyRecipe;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemKey;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * Strongly-typed {@link BasicVanillaSystem} for AE2 {@link EntropyRecipe}s (Entropy Manipulator
 * heat/cool world transformations).
 */
public final class EntropyRecipeSystem extends BasicVanillaSystem<EntropyRecipe> {

    public static final Namespace systemId = Namespace.of("ae2", "entropy");
    public static final RecipeSystemKey<RecipeHolder<EntropyRecipe>> key = RecipeSystemKey.ofHolder(systemId);

    public EntropyRecipeSystem() {
        super(systemId, AERecipeTypes.ENTROPY);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(AEItems.ENTROPY_MANIPULATOR);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<EntropyRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<EntropyRecipe> holder) {
        EntropyRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));

        int inputCount = 0;
        EntropyRecipe.Input input = recipe.getInput();
        if (input.block().isPresent()) {
            Item item = input.block().get().block().asItem();
            if (item != Items.AIR) {
                builder.input(InputContent.fromItemStack(new ItemStack(item)));
                inputCount++;
            }
        }
        if (input.fluid().isPresent()) {
            Fluid fluid = input.fluid().get().fluid();
            if (fluid != Fluids.EMPTY) {
                builder.input(InputContent.fromFluidStack(new FluidStack(fluid, 1000)));
                inputCount++;
            }
        }

        int outputCount = 0;
        EntropyRecipe.Output output = recipe.getOutput();
        if (output.block().isPresent()) {
            Item item = output.block().get().block().asItem();
            if (item != Items.AIR) {
                builder.output(OutputContent.fromItemStack(new ItemStack(item)));
                outputCount++;
            }
        }
        if (output.fluid().isPresent()) {
            Fluid fluid = output.fluid().get().fluid();
            if (fluid != Fluids.EMPTY) {
                builder.output(OutputContent.fromFluidStack(new FluidStack(fluid, 1000)));
                outputCount++;
            }
        }
        for (ItemStack drop : output.drops()) {
            if (!drop.isEmpty()) {
                builder.output(OutputContent.fromItemStack(drop));
                outputCount++;
            }
        }

        if (inputCount == 0 || outputCount == 0) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        return ResolveResult.resolved(builder.build());
    }

    /**
     * Attaches the required Entropy Manipulator mode ({@link EntropyMode#HEAT} or
     * {@link EntropyMode#COOL}) as a deterministic recipe constraint.
     */
    static final class ModeConstraintExtension implements RecipeSystemExtension<RecipeHolder<EntropyRecipe>> {

        private static final Namespace extId = Namespace.of("ae2", "entropy_mode_constraint");
        private static final Namespace constraintId = Namespace.of("ae2", "entropy_mode");

        @Override
        public Namespace extensionId() {
            return extId;
        }

        @Override
        public Set<ExtensionAspect> aspects() {
            return Set.of(ExtensionAspect.recipeConstraint);
        }

        @Override
        public boolean matches(RecipeHolder<EntropyRecipe> holder) {
            return holder.value().getMode() != null;
        }

        @Override
        public @Nullable ConstraintContribution<RecipeHolder<EntropyRecipe>> recipeConstraint(RecipeHolder<EntropyRecipe> holder) {
            EntropyMode mode = holder.value().getMode();
            String label = mode == EntropyMode.HEAT
                    ? "Entropy Manipulator: Heat mode"
                    : "Entropy Manipulator: Cool mode";
            return ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.deterministic(constraintId, Component.literal(label))
            );
        }
    }
}
