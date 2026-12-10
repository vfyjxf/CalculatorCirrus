package dev.vfyjxf.cirrus.integration.apotheosis;

import dev.shadowsoffire.apothic_enchanting.Ench;
import dev.shadowsoffire.apothic_enchanting.table.EnchantingStatRegistry;
import dev.shadowsoffire.apothic_enchanting.table.infusion.InfusionRecipe;
import dev.shadowsoffire.apothic_enchanting.table.infusion.KeepNBTInfusionRecipe;
import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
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
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Set;

/**
 * Strongly-typed {@link BasicVanillaSystem} for Apothic Enchanting {@link InfusionRecipe}s.
 * Attaches {@link ComponentInheritanceSpec#inheritAll(SlotAddress)} specifically on
 * {@link KeepNBTInfusionRecipe} instances, and exposes Eterna/Quanta/Arcana table stat requirements
 * via {@link EnchantingStatConstraintExtension}.
 */
public final class ApothicEnchantingRecipeSystem extends BasicVanillaSystem<InfusionRecipe> {

    public static final Namespace systemId = Namespace.of("apothic_enchanting", "enchanting");
    public static final RecipeSystemKey<RecipeHolder<InfusionRecipe>> key = RecipeSystemKey.ofHolder(systemId);
    private static final SlotAddress baseSlotAddress = SlotAddress.input(0);

    public ApothicEnchantingRecipeSystem() {
        super(systemId, () -> Ench.RecipeTypes.INFUSION);
    }

    @Override
    public MachineEntry conventionMachine() {
        return MachineEntries.of(Blocks.ENCHANTING_TABLE);
    }

    @Override
    public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<InfusionRecipe> recipe) {
        return null;
    }

    @Override
    public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<InfusionRecipe> holder) {
        InfusionRecipe recipe = holder.value();
        Ingredient rawInput = recipe.getInput();
        ItemStack rawOutput = recipe.getOutput();
        if (rawInput.isEmpty() || rawOutput.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        boolean keepsComponents = recipe instanceof KeepNBTInfusionRecipe;
        InputContent input = InputContent.fromItemIngredient(rawInput);
        if (input.isEmpty()) {
            return ResolveResult.failed(ResolveError.invalidRecipe);
        }

        RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(this, holder));
        if (keepsComponents) {
            ItemStack[] items = rawInput.getItems();
            if (items.length == 1 && !items[0].isEmpty()) {
                input = InputContent.fromStack(
                    ContentStack.fromStack(CirrusTypes.Contents.itemStack, items[0]),
                    MatchStrategy.identity
                );
            }
            ComponentInheritanceSpec inheritance = ComponentInheritanceSpec.inheritAll(baseSlotAddress);
            ProjectionAttributes outAttrs = ProjectionAttributes
                    .of(ProjectionKeys.componentInheritance, inheritance)
                    .with(ProjectionKeys.upgradeSourceSlot, baseSlotAddress);
            builder.tag(ProjectionKeys.Tags.componentUpgrade)
                    .input(input, ProjectionAttributes.empty(), ProjectionTags.of(ProjectionKeys.Tags.upgradeBase))
                    .output(OutputContent.fromItemStack(rawOutput), outAttrs, ProjectionTags.of(ProjectionKeys.Tags.upgradeResult));
        } else {
            builder.input(input)
                    .output(OutputContent.fromItemStack(rawOutput));
        }
        return ResolveResult.resolved(builder.build());
    }

    /**
     * Emits Eterna / Quanta / Arcana enchanting table stat constraints from {@link InfusionRecipe#getRequirements()}.
     */
    static final class EnchantingStatConstraintExtension implements RecipeSystemExtension<RecipeHolder<InfusionRecipe>> {

        private static final Namespace extId = Namespace.of("apothic_enchanting", "infusion_stat_requirements");
        private static final Namespace statsConstraintId = Namespace.of("apothic_enchanting", "constraint/enchanting_stats");

        @Override
        public Namespace extensionId() {
            return extId;
        }

        @Override
        public Set<ExtensionAspect> aspects() {
            return Set.of(ExtensionAspect.recipeConstraint);
        }

        @Override
        public boolean matches(RecipeHolder<InfusionRecipe> holder) {
            EnchantingStatRegistry.Stats req = holder.value().getRequirements();
            return req != null && (req.eterna() > 0f || req.quanta() > 0f || req.arcana() > 0f);
        }

        @Override
        public ConstraintContribution<RecipeHolder<InfusionRecipe>> recipeConstraint(RecipeHolder<InfusionRecipe> holder) {
            EnchantingStatRegistry.Stats req = holder.value().getRequirements();
            String summary = String.format(
                Locale.ROOT,
                "Requires Eterna >= %.1f, Quanta >= %.1f%%, Arcana >= %.1f%%",
                req.eterna(),
                req.quanta(),
                req.arcana()
            );
            return ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.deterministic(statsConstraintId, Component.literal(summary))
            );
        }
    }
}
