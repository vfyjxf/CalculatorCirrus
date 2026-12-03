package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionContext;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionOrder;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ParseDecision;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import mekanism.common.recipe.ClearConfigurationRecipe;
import mekanism.common.recipe.bin.BinRecipe;
import mekanism.common.recipe.upgrade.MekanismShapedRecipe;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.eclipse.collections.api.factory.Lists;
import org.eclipse.collections.api.list.MutableList;
import org.jspecify.annotations.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * {@link RecipeSystemExtension} for vanilla crafting that accurately models Mekanism's specialized
 * crafting recipes:
 * <ul>
 *   <li>{@link MekanismShapedRecipe}: preserves stored energy, chemical/fluid/item buffers, security,
 *       and installed upgrades across tier-upgrade crafting recipes.</li>
 *   <li>{@link BinRecipe} and {@link ClearConfigurationRecipe}: explicitly rejected as dynamic
 *       inventory/configuration manipulation rather than static crafting recipes.</li>
 * </ul>
 */
public final class MekanismCraftingExtension implements RecipeSystemExtension<RecipeHolder<CraftingRecipe>> {

    public static final Namespace extensionId = Namespace.of("mekanism", "crafting_upgrade_extension");
    private static final Namespace upgradeConstraintId = Namespace.of("mekanism", "data_transfer_upgrade");

    private static final Set<ExtensionAspect> declaredAspects = EnumSet.of(
        ExtensionAspect.parseOverride,
        ExtensionAspect.projectionAugment,
        ExtensionAspect.recipeConstraint
    );

    @Override
    public Namespace extensionId() {
        return extensionId;
    }

    @Override
    public ExtensionOrder order() {
        return ExtensionOrder.early();
    }

    @Override
    public Set<ExtensionAspect> aspects() {
        return declaredAspects;
    }

    @Override
    public boolean matches(RecipeHolder<CraftingRecipe> holder) {
        CraftingRecipe recipe = holder.value();
        return recipe instanceof MekanismShapedRecipe
                || recipe instanceof BinRecipe
                || recipe instanceof ClearConfigurationRecipe;
    }

    @Override
    public ParseDecision resolveOverride(ExtensionContext<RecipeHolder<CraftingRecipe>> context, RecipeHolder<CraftingRecipe> holder) {
        CraftingRecipe recipe = holder.value();
        if (recipe instanceof BinRecipe || recipe instanceof ClearConfigurationRecipe) {
            return ParseDecision.rejected(ResolveError.unsupported);
        }
        return ParseDecision.pass();
    }

    @Override
    public RecipeProjection augment(
        ExtensionContext<RecipeHolder<CraftingRecipe>> context,
        RecipeHolder<CraftingRecipe> holder,
        RecipeProjection current
    ) {
        if (!(holder.value() instanceof MekanismShapedRecipe shaped)) {
            return current;
        }
        int centerIndex = findUpgradeBaseInputIndex(shaped.getIngredients());
        if (centerIndex < 0 || centerIndex >= current.inputs().size()) {
            return current;
        }

        SlotAddress baseSlot = current.inputs().get(centerIndex).address();
        ComponentInheritanceSpec inheritance = ComponentInheritanceSpec.inheritAll(baseSlot);

        MutableList<ProjectionSlot<InputContent>> newInputs = Lists.mutable.ofInitialCapacity(current.inputs().size());
        for (int i = 0; i < current.inputs().size(); i++) {
            ProjectionSlot<InputContent> slot = current.inputs().get(i);
            if (i == centerIndex) {
                newInputs.add(
                    ProjectionSlot.of(
                        slot.address(),
                        slot.content(),
                        slot.attributes(),
                        slot.tags().with(ProjectionKeys.Tags.upgradeBase)
                    )
                );
            } else {
                newInputs.add(slot);
            }
        }

        MutableList<ProjectionSlot<OutputContent>> newOutputs = Lists.mutable.ofInitialCapacity(current.outputs().size());
        for (int i = 0; i < current.outputs().size(); i++) {
            ProjectionSlot<OutputContent> slot = current.outputs().get(i);
            if (i == 0) {
                ProjectionAttributes outAttrs = slot.attributes()
                        .with(ProjectionKeys.componentInheritance, inheritance)
                        .with(ProjectionKeys.upgradeSourceSlot, baseSlot);
                newOutputs.add(
                    ProjectionSlot.of(
                        slot.address(),
                        slot.content(),
                        outAttrs,
                        slot.tags().with(ProjectionKeys.Tags.upgradeResult)
                    )
                );
            } else {
                newOutputs.add(slot);
            }
        }

        return new RecipeProjection(
            current.recipe(),
            newInputs.toImmutable(),
            newOutputs.toImmutable(),
            current.attributes(),
            current.tags().with(ProjectionKeys.Tags.componentUpgrade)
        );
    }

    @Override
    public @Nullable ConstraintContribution<RecipeHolder<CraftingRecipe>> recipeConstraint(RecipeHolder<CraftingRecipe> holder) {
        if (!(holder.value() instanceof MekanismShapedRecipe)) {
            return null;
        }
        return ConstraintContribution.describeOnly(
            RecipeConstraintDescriptor.deterministic(
                upgradeConstraintId,
                Component.literal("Preserves stored Mekanism data and upgrades")
            )
        );
    }

    private static int findUpgradeBaseInputIndex(List<Ingredient> ingredients) {
        int nonEmptyIndex = 0;
        int centerSlot = ingredients.size() / 2;
        for (int i = 0; i < ingredients.size(); i++) {
            Ingredient ing = ingredients.get(i);
            if (!ing.isEmpty()) {
                if (i == centerSlot) {
                    return nonEmptyIndex;
                }
                nonEmptyIndex++;
            }
        }
        return -1;
    }
}
