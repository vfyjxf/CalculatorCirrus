package dev.vfyjxf.cirrus.integration.extendedcrafting;

import com.blakebr0.cucumber.crafting.recipe.ShapedTransferComponentsRecipe;
import com.blakebr0.cucumber.crafting.recipe.ShapedTransferDamageRecipe;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionSlot;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionContext;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionOrder;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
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
 * {@link RecipeSystemExtension} for vanilla crafting that models Cucumber's component- and
 * damage-transferring shaped recipes ({@link ShapedTransferComponentsRecipe} and
 * {@link ShapedTransferDamageRecipe}) using AccessTransformer-opened fields (zero reflection).
 */
public final class CucumberCraftingExtension implements RecipeSystemExtension<RecipeHolder<CraftingRecipe>> {

    public static final Namespace extensionId = Namespace.of("extendedcrafting", "cucumber_transfer_extension");
    private static final Namespace transferComponentsConstraintId = Namespace.of("extendedcrafting", "cucumber_transfer_components");
    private static final Namespace transferDamageConstraintId = Namespace.of("extendedcrafting", "cucumber_transfer_damage");

    private static final Set<ExtensionAspect> declaredAspects = EnumSet.of(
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
        return recipe instanceof ShapedTransferComponentsRecipe
                || recipe instanceof ShapedTransferDamageRecipe;
    }

    @Override
    public RecipeProjection augment(
        ExtensionContext<RecipeHolder<CraftingRecipe>> context,
        RecipeHolder<CraftingRecipe> holder,
        RecipeProjection current
    ) {
        CraftingRecipe recipe = holder.value();
        if (recipe instanceof ShapedTransferComponentsRecipe transfer) {
            int inputIdx = mapGridSlotToNonEmptyIndex(transfer.getIngredients(), transfer.transferSlot);
            if (inputIdx < 0 || inputIdx >= current.inputs().size()) {
                return current;
            }
            SlotAddress sourceSlot = current.inputs().get(inputIdx).address();
            return attachInheritance(current, inputIdx, sourceSlot, ComponentInheritanceSpec.inheritAll(sourceSlot));
        }
        if (recipe instanceof ShapedTransferDamageRecipe damage) {
            int inputIdx = findFirstDamageableInputIndex(damage.getIngredients());
            if (inputIdx < 0 || inputIdx >= current.inputs().size()) {
                return current;
            }
            SlotAddress sourceSlot = current.inputs().get(inputIdx).address();
            ComponentInheritanceSpec spec = damage.transferComponents
                    ? ComponentInheritanceSpec.inheritAll(sourceSlot)
                    : ComponentInheritanceSpec.inheritOnly(sourceSlot, DataComponents.DAMAGE);
            return attachInheritance(current, inputIdx, sourceSlot, spec);
        }
        return current;
    }

    @Override
    public @Nullable ConstraintContribution<RecipeHolder<CraftingRecipe>> recipeConstraint(RecipeHolder<CraftingRecipe> holder) {
        CraftingRecipe recipe = holder.value();
        if (recipe instanceof ShapedTransferComponentsRecipe transfer) {
            return ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.deterministic(
                    transferComponentsConstraintId,
                    Component.literal("Transfers item components from slot " + transfer.transferSlot)
                )
            );
        }
        if (recipe instanceof ShapedTransferDamageRecipe damage) {
            String desc = damage.transferComponents
                    ? "Transfers durability damage and item components from base tool"
                    : "Transfers durability damage from base tool";
            return ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.deterministic(transferDamageConstraintId, Component.literal(desc))
            );
        }
        return null;
    }

    private static RecipeProjection attachInheritance(
        RecipeProjection current,
        int baseInputIndex,
        SlotAddress sourceSlot,
        ComponentInheritanceSpec inheritance
    ) {
        MutableList<ProjectionSlot<InputContent>> newInputs = Lists.mutable.ofInitialCapacity(current.inputs().size());
        for (int i = 0; i < current.inputs().size(); i++) {
            ProjectionSlot<InputContent> slot = current.inputs().get(i);
            if (i == baseInputIndex) {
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
                ProjectionAttributes attrs = slot.attributes()
                        .with(ProjectionKeys.componentInheritance, inheritance)
                        .with(ProjectionKeys.upgradeSourceSlot, sourceSlot);
                newOutputs.add(
                    ProjectionSlot.of(
                        slot.address(),
                        slot.content(),
                        attrs,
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

    private static int mapGridSlotToNonEmptyIndex(List<Ingredient> ingredients, int targetGridSlot) {
        if (targetGridSlot < 0 || targetGridSlot >= ingredients.size()) {
            return -1;
        }
        int nonEmptyIndex = 0;
        for (int i = 0; i < ingredients.size(); i++) {
            if (!ingredients.get(i).isEmpty()) {
                if (i == targetGridSlot) {
                    return nonEmptyIndex;
                }
                nonEmptyIndex++;
            }
        }
        return -1;
    }

    private static int findFirstDamageableInputIndex(List<Ingredient> ingredients) {
        int nonEmptyIndex = 0;
        for (Ingredient ingredient : ingredients) {
            if (ingredient.isEmpty()) {
                continue;
            }
            for (ItemStack candidate : ingredient.getItems()) {
                if (candidate.isDamageableItem()) {
                    return nonEmptyIndex;
                }
            }
            nonEmptyIndex++;
        }
        return -1;
    }
}
