package dev.vfyjxf.cirrus.integration.occultism;

import com.klikli_dev.occultism.crafting.recipe.CrystallizeRecipe;
import com.klikli_dev.occultism.registry.OccultismItems;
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
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.MachinePolicy;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cirrus.helper.RecipeHelper;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Occultism {@link CrystallizeRecipe}s.
 */
public final class OccultismCrystallizeRecipeSystem extends BasicVanillaSystem<CrystallizeRecipe> {

    public static final Namespace systemId = Namespace.of("occultism", "crystallize");
    public static final RecipeSystemKey<RecipeHolder<CrystallizeRecipe>> key = RecipeSystemKey.ofHolder(systemId);

    public OccultismCrystallizeRecipeSystem() {
        super(systemId, OccultismRecipes.CRYSTALLIZE_TYPE);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_MARID_CRYSTALLIZER);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CrystallizeRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CrystallizeRecipe> holder) {
        CrystallizeRecipe recipe = holder.value();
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
        ItemStack output = RecipeHelper.getOutput(recipe);
        if (inputCount == 0 || output.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        int time = recipe.getCrystallizeTime();
        if (time > 0) {
            builder.input(InputContent.fromTimeTick(time));
        }
        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }

    /**
     * Restricts crystallizer spirit machines to tiers within {@code [minTier, maxTier]} when bounded.
     */
    static final class TierMachinePolicyExtension implements RecipeSystemExtension<RecipeHolder<CrystallizeRecipe>> {

        private static final Namespace extId = Namespace.of("occultism", "crystallize_tier_machine_policy");

        @Override
        public Namespace extensionId() {
            return extId;
        }

        @Override
        public Set<ExtensionAspect> aspects() {
            return Set.of(ExtensionAspect.machinePolicy);
        }

        @Override
        public boolean matches(RecipeHolder<CrystallizeRecipe> holder) {
            CrystallizeRecipe recipe = holder.value();
            return recipe.getMinTier() > 1 || (recipe.getMaxTier() > 0 && recipe.getMaxTier() < 4);
        }

        @Override
        public @Nullable MachinePolicy machinePolicy(RecipeHolder<CrystallizeRecipe> holder) {
            CrystallizeRecipe recipe = holder.value();
            int min = Math.max(1, recipe.getMinTier());
            int max = recipe.getMaxTier() > 0 ? Math.min(4, recipe.getMaxTier()) : 4;
            List<MachineEntry> allowed = new ArrayList<>(4);
            if (4 >= min && 4 <= max) allowed.add(MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_MARID_CRYSTALLIZER));
            if (3 >= min && 3 <= max) allowed.add(MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_AFRIT_CRYSTALLIZER));
            if (2 >= min && 2 <= max) allowed.add(MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_DJINNI_CRYSTALLIZER));
            if (1 >= min && 1 <= max) allowed.add(MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_FOLIOT_CRYSTALLIZER));
            return allowed.isEmpty() ? null : MachinePolicy.restrictTo(allowed);
        }
    }
}
