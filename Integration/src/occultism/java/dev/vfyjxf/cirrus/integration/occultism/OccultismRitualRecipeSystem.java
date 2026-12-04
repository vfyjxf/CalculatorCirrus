package dev.vfyjxf.cirrus.integration.occultism;

import com.klikli_dev.occultism.crafting.recipe.RitualRecipe;
import com.klikli_dev.occultism.registry.OccultismBlocks;
import com.klikli_dev.occultism.registry.OccultismRecipes;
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
import dev.vfyjxf.cirrus.helper.RecipeHelper;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Occultism {@link RitualRecipe}s.
 */
public final class OccultismRitualRecipeSystem extends BasicVanillaSystem<RitualRecipe> {

    public static final Namespace systemId = Namespace.of("occultism", "ritual");
    public static final RecipeSystemKey<RecipeHolder<RitualRecipe>> key = RecipeSystemKey.ofHolder(systemId);

    public OccultismRitualRecipeSystem() {
        super(systemId, OccultismRecipes.RITUAL_TYPE);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(OccultismBlocks.GOLDEN_SACRIFICIAL_BOWL);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<RitualRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<RitualRecipe> holder) {
        RitualRecipe recipe = holder.value();
        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));

        int inputCount = 0;
        Ingredient activation = recipe.getActivationItem();
        if (!activation.isEmpty()) {
            InputContent content = InputContent.fromItemIngredient(activation);
            if (!content.isEmpty()) {
                builder.namedInput("activation", content);
                inputCount++;
            }
        }
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (!ingredient.isEmpty()) {
                InputContent content = InputContent.fromItemIngredient(ingredient);
                if (!content.isEmpty()) {
                    builder.input(content);
                    inputCount++;
                }
            }
        }
        if (recipe.requiresItemUse()) {
            Ingredient itemToUse = recipe.getItemToUse();
            if (!itemToUse.isEmpty()) {
                InputContent content = InputContent.fromItemIngredient(itemToUse);
                if (!content.isEmpty()) {
                    builder.namedInput("item_to_use", content);
                    inputCount++;
                }
            }
        }

        int durationSeconds = recipe.getDuration();
        if (durationSeconds > 0) {
            builder.input(InputContent.fromTimeSeconds(durationSeconds));
        }

        ItemStack output = RecipeHelper.getOutput(recipe);
        ItemStack ritualDummy = recipe.getRitualDummy();
        if (output.isEmpty() || (recipe.getEntityToSummon() != null && !ritualDummy.isEmpty())) {
            output = ritualDummy;
        }
        if (inputCount == 0 || output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }
        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }

    /**
     * Attaches pentacle and entity-sacrifice constraint descriptors from {@link RitualRecipe}.
     */
    static final class RitualRequirementExtension implements RecipeSystemExtension<RecipeHolder<RitualRecipe>> {

        private static final Namespace extId = Namespace.of("occultism", "ritual_requirement_constraints");
        private static final Namespace pentacleConstraintId = Namespace.of("occultism", "constraint/pentacle");
        private static final Namespace sacrificeConstraintId = Namespace.of("occultism", "constraint/entity_sacrifice");

        @Override
        public Namespace extensionId() {
            return extId;
        }

        @Override
        public Set<ExtensionAspect> aspects() {
            return Set.of(ExtensionAspect.recipeConstraint);
        }

        @Override
        public boolean matches(RecipeHolder<RitualRecipe> holder) {
            RitualRecipe recipe = holder.value();
            return recipe.getPentacleId() != null || recipe.requiresSacrifice();
        }

        @Override
        public @Nullable ConstraintContribution<RecipeHolder<RitualRecipe>> recipeConstraint(RecipeHolder<RitualRecipe> holder) {
            RitualRecipe recipe = holder.value();
            List<RecipeConstraintDescriptor> descriptors = new ArrayList<>(2);
            ResourceLocation pentacleId = recipe.getPentacleId();
            if (pentacleId != null) {
                descriptors.add(
                    RecipeConstraintDescriptor.deterministic(
                        pentacleConstraintId,
                        Component.literal("Pentacle: " + pentacleId.getPath())
                    )
                );
            }
            if (recipe.requiresSacrifice()) {
                String sacrificeName = recipe.getEntityToSacrificeDisplayName();
                descriptors.add(
                    RecipeConstraintDescriptor.opaque(
                        sacrificeConstraintId,
                        Component.literal("Requires entity sacrifice: " + sacrificeName)
                    )
                );
            }
            if (descriptors.isEmpty()) {
                return null;
            }
            return ConstraintContribution.describeOnly(descriptors.toArray(RecipeConstraintDescriptor[]::new));
        }
    }
}
