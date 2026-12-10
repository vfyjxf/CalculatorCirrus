package dev.vfyjxf.cirrus.integration.occultism;

import com.klikli_dev.occultism.crafting.recipe.SpiritTradeRecipe;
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
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.MachinePolicy;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cirrus.helper.RecipeHelper;
import dev.vfyjxf.cirrus.integration.common.MachineEntries;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Occultism {@link SpiritTradeRecipe}s.
 */
public final class OccultismSpiritTradeRecipeSystem extends BasicVanillaSystem<SpiritTradeRecipe> {

    public static final Namespace systemId = Namespace.of("occultism", "spirit_trade");
    public static final RecipeSystemKey<RecipeHolder<SpiritTradeRecipe>> key = RecipeSystemKey.ofHolder(systemId);

    public OccultismSpiritTradeRecipeSystem() {
        super(systemId, OccultismRecipes.SPIRIT_TRADE_TYPE);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_FOLIOT_OTHERSTONE_TRADER);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<SpiritTradeRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<SpiritTradeRecipe> holder) {
        SpiritTradeRecipe recipe = holder.value();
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

        builder.output(OutputContent.fromItemStack(output));
        return ResolveResult.resolved(builder.build());
    }

    /**
     * Maps {@link SpiritTradeRecipe#getTrader()} to the specific trader spirit machine and attaches
     * a descriptive trader constraint.
     */
    static final class TraderConstraintExtension implements RecipeSystemExtension<RecipeHolder<SpiritTradeRecipe>> {

        private static final Namespace extId = Namespace.of("occultism", "spirit_trade_trader_policy");
        private static final Namespace constraintId = Namespace.of("occultism", "spirit_trader");
        private static final Set<ExtensionAspect> declaredAspects = EnumSet.of(
            ExtensionAspect.machinePolicy,
            ExtensionAspect.recipeConstraint
        );

        @Override
        public Namespace extensionId() {
            return extId;
        }

        @Override
        public Set<ExtensionAspect> aspects() {
            return declaredAspects;
        }

        @Override
        public boolean matches(RecipeHolder<SpiritTradeRecipe> holder) {
            String trader = holder.value().getTrader();
            return trader != null && !trader.isBlank();
        }

        @Override
        public @Nullable MachinePolicy machinePolicy(RecipeHolder<SpiritTradeRecipe> holder) {
            String trader = holder.value().getTrader();
            if (trader == null || trader.isBlank()) {
                return null;
            }
            String lower = trader.toLowerCase(Locale.ROOT);
            if (lower.contains("otherstone")) {
                return MachinePolicy.restrictTo(List.of(MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_FOLIOT_OTHERSTONE_TRADER)));
            }
            if (lower.contains("otherrock")) {
                return MachinePolicy.restrictTo(List.of(MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_FOLIOT_OTHERROCK_TRADER)));
            }
            if (lower.contains("sapling")) {
                return MachinePolicy.restrictTo(List.of(MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_FOLIOT_SAPLING_TRADER)));
            }
            if (lower.contains("gambler")) {
                return MachinePolicy.restrictTo(List.of(MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_DJINNI_GAMBLER)));
            }
            if (lower.contains("wandering") || lower.contains("wondering")) {
                return MachinePolicy.restrictTo(List.of(MachineEntries.of(OccultismItems.RITUAL_DUMMY_SUMMON_WONDERING_TRADER)));
            }
            return null;
        }

        @Override
        public @Nullable ConstraintContribution<RecipeHolder<SpiritTradeRecipe>> recipeConstraint(RecipeHolder<SpiritTradeRecipe> holder) {
            String trader = holder.value().getTrader();
            if (trader == null || trader.isBlank()) {
                return null;
            }
            return ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.deterministic(constraintId, Component.literal("Trader spirit: " + trader))
            );
        }
    }
}
