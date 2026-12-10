package dev.vfyjxf.cirrus.integration.malum;

import com.sammy.malum.common.recipe.SpiritFocusingRecipe;
import com.sammy.malum.core.systems.recipe.SpiritIngredient;
import com.sammy.malum.registry.common.block.MalumBlocks;
import com.sammy.malum.registry.common.recipe.MalumRecipeTypes;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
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
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Malum {@link SpiritFocusingRecipe}s in the Spirit Crucible.
 */
public final class SpiritFocusingRecipeSystem extends BasicVanillaSystem<SpiritFocusingRecipe> {

    public static final Namespace systemId = Namespace.of("malum", "spirit_focusing");
    public static final RecipeSystemKey<RecipeHolder<SpiritFocusingRecipe>> key = RecipeSystemKey.ofHolder(systemId);

    public SpiritFocusingRecipeSystem() {
        super(systemId, MalumRecipeTypes.SPIRIT_FOCUSING);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(MalumBlocks.SPIRIT_CRUCIBLE.get());
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<SpiritFocusingRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<SpiritFocusingRecipe> holder) {
        SpiritFocusingRecipe recipe = holder.value();
        if (recipe.output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        int inputCount = 0;

        if (recipe.input != null && !recipe.input.isEmpty()) {
            if (recipe.durabilityCost <= 0) {
                InputContent focus = InputContent.fromItemIngredient(recipe.input, 1, RecipeContent.MIN_CHANCE);
                if (!focus.isEmpty()) {
                    builder.namedInput(
                        "focus",
                        focus,
                        ProjectionAttributes.empty(),
                        ProjectionTags.of(ProjectionKeys.Tags.catalyst)
                    );
                    inputCount++;
                }
            } else {
                InputContent focus = InputContent.fromItemIngredient(recipe.input);
                if (!focus.isEmpty()) {
                    builder.namedInput("focus", focus);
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

        if (recipe.time > 0) {
            builder.input(InputContent.fromTimeTick(recipe.time));
        }
        builder.output(OutputContent.fromItemStack(recipe.output));
        return ResolveResult.resolved(builder.build());
    }

    /**
     * Attaches the focus/impetus durability cost as a deterministic recipe constraint when positive.
     */
    static final class FocusDurabilityExtension implements RecipeSystemExtension<RecipeHolder<SpiritFocusingRecipe>> {

        private static final Namespace extId = Namespace.of("malum", "spirit_focusing_durability");
        private static final Namespace constraintId = Namespace.of("malum", "focus_durability_cost");

        @Override
        public Namespace extensionId() {
            return extId;
        }

        @Override
        public Set<ExtensionAspect> aspects() {
            return Set.of(ExtensionAspect.recipeConstraint);
        }

        @Override
        public boolean matches(RecipeHolder<SpiritFocusingRecipe> holder) {
            return holder.value().durabilityCost > 0;
        }

        @Override
        public @Nullable ConstraintContribution<RecipeHolder<SpiritFocusingRecipe>> recipeConstraint(RecipeHolder<SpiritFocusingRecipe> holder) {
            int cost = holder.value().durabilityCost;
            return ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.deterministic(
                    constraintId,
                    Component.literal("Consumes " + cost + " impetus durability per focus")
                )
            );
        }
    }
}
