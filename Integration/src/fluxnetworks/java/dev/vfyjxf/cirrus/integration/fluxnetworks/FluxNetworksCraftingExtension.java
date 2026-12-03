package dev.vfyjxf.cirrus.integration.fluxnetworks;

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
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.eclipse.collections.api.factory.Lists;
import org.eclipse.collections.api.list.MutableList;
import org.jspecify.annotations.Nullable;
import sonar.fluxnetworks.common.crafting.ConfigWipeRecipe;
import sonar.fluxnetworks.common.crafting.FluxStorageRecipe;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * {@link RecipeSystemExtension} for vanilla crafting that models Flux Networks' specialized
 * crafting recipes:
 * <ul>
 *   <li>{@link ConfigWipeRecipe}: explicitly rejected so 1-to-1 self-reset recipes do not create
 *       trivial self-loops in planning.</li>
 *   <li>{@link FluxStorageRecipe}: marks the center Flux Storage input as upgrade base and attaches
 *       full {@link ComponentInheritanceSpec} so stored energy and network settings are preserved.</li>
 * </ul>
 */
public final class FluxNetworksCraftingExtension implements RecipeSystemExtension<RecipeHolder<CraftingRecipe>> {

    public static final Namespace extensionId = Namespace.of("fluxnetworks", "crafting_extension");
    private static final Namespace storageConstraintId = Namespace.of("fluxnetworks", "flux_storage_upgrade");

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
        return recipe instanceof FluxStorageRecipe || recipe instanceof ConfigWipeRecipe;
    }

    @Override
    public ParseDecision resolveOverride(
        ExtensionContext<RecipeHolder<CraftingRecipe>> context,
        RecipeHolder<CraftingRecipe> holder
    ) {
        if (holder.value() instanceof ConfigWipeRecipe) {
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
        if (!(holder.value() instanceof FluxStorageRecipe storage)) {
            return current;
        }
        int centerIndex = findCenterNonEmptyIndex(storage.getIngredients());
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
                ProjectionAttributes attrs = slot.attributes()
                        .with(ProjectionKeys.componentInheritance, inheritance)
                        .with(ProjectionKeys.upgradeSourceSlot, baseSlot);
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

    @Override
    public @Nullable ConstraintContribution<RecipeHolder<CraftingRecipe>> recipeConstraint(RecipeHolder<CraftingRecipe> holder) {
        if (!(holder.value() instanceof FluxStorageRecipe)) {
            return null;
        }
        return ConstraintContribution.describeOnly(
            RecipeConstraintDescriptor.deterministic(
                storageConstraintId,
                Component.literal("Preserves stored Flux energy and network settings on upgrade")
            )
        );
    }

    private static int findCenterNonEmptyIndex(List<Ingredient> ingredients) {
        int centerSlot = ingredients.size() / 2;
        int nonEmpty = 0;
        for (int i = 0; i < ingredients.size(); i++) {
            if (!ingredients.get(i).isEmpty()) {
                if (i == centerSlot) {
                    return nonEmpty;
                }
                nonEmpty++;
            }
        }
        return -1;
    }
}
