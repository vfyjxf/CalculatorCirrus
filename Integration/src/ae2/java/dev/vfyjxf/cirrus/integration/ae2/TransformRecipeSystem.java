package dev.vfyjxf.cirrus.integration.ae2;

import appeng.recipes.AERecipeTypes;
import appeng.recipes.transform.TransformCircumstance;
import appeng.recipes.transform.TransformRecipe;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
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
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * Strongly-typed {@link BasicVanillaSystem} for AE2 in-world {@link TransformRecipe}s.
 */
public final class TransformRecipeSystem extends BasicVanillaSystem<TransformRecipe> {

    public static final Namespace systemId = Namespace.of("ae2", "transform");
    public static final RecipeSystemKey<RecipeHolder<TransformRecipe>> key = RecipeSystemKey.ofHolder(systemId);

    public TransformRecipeSystem() {
        super(systemId, () -> AERecipeTypes.TRANSFORM);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<TransformRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<TransformRecipe> holder) {
        TransformRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));

        int inputCount = 0;
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (!ingredient.isEmpty()) {
                InputContent content = InputContent.fromItemIngredient(ingredient);
                if (!content.isEmpty()) {
                    builder.input(content);
                    inputCount++;
                }
            }
        }

        TransformCircumstance circumstance = recipe.getCircumstance();
        if (circumstance.isFluid()) {
            FluidStack fluid = firstRenderFluid(circumstance.getFluidsForRendering());
            builder.namedInput(
                "fluid_catalyst",
                InputContent.fromFluidStack(fluid, 1000, RecipeContent.MIN_CHANCE),
                ProjectionAttributes.empty(),
                ProjectionTags.of(ProjectionKeys.Tags.catalyst)
            );
        }

        ItemStack result = recipe.getResultItem();
        if (inputCount == 0 || result.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        builder.output(OutputContent.fromItemStack(result));
        return ResolveResult.resolved(builder.build());
    }

    private static FluidStack firstRenderFluid(List<Fluid> fluids) {
        for (Fluid fluid : fluids) {
            if (fluid != null && fluid != Fluids.EMPTY) {
                return new FluidStack(fluid, 1000);
            }
        }
        return new FluidStack(Fluids.WATER, 1000);
    }

    /**
     * Attaches structured in-world circumstance descriptors (e.g. explosion trigger) to transform recipes.
     */
    static final class CircumstanceConstraintExtension implements RecipeSystemExtension<RecipeHolder<TransformRecipe>> {

        private static final Namespace extId = Namespace.of("ae2", "transform_circumstance_constraint");
        private static final Namespace explosionConstraintId = Namespace.of("ae2", "constraint/explosion_transform");

        @Override
        public Namespace extensionId() {
            return extId;
        }

        @Override
        public Set<ExtensionAspect> aspects() {
            return Set.of(ExtensionAspect.recipeConstraint);
        }

        @Override
        public boolean matches(RecipeHolder<TransformRecipe> holder) {
            return holder.value().getCircumstance().isExplosion();
        }

        @Override
        public ConstraintContribution<RecipeHolder<TransformRecipe>> recipeConstraint(RecipeHolder<TransformRecipe> holder) {
            return ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.opaque(
                    explosionConstraintId,
                    Component.literal("Requires in-world explosion to trigger transformation")
                )
            );
        }
    }
}
