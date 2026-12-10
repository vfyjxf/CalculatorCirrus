package dev.vfyjxf.cirrus.integration.ae2;

import appeng.recipes.game.AddItemUpgradeRecipe;
import appeng.recipes.game.FacadeRecipe;
import appeng.recipes.game.RemoveItemUpgradeRecipe;
import appeng.recipes.game.StorageCellUpgradeRecipe;
import appeng.recipes.quartzcutting.QuartzCuttingRecipe;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

import java.util.EnumSet;
import java.util.Set;

/**
 * {@link RecipeSystemExtension} for vanilla crafting that models AE2's specialized crafting recipes:
 * <ul>
 *   <li>{@link StorageCellUpgradeRecipe}: parsed directly from typed cell/component accessors with
 *       component inheritance from the input cell and remainder output for the swapped component.</li>
 *   <li>{@link QuartzCuttingRecipe}: annotated with quartz-knife durability tool constraint.</li>
 *   <li>{@link AddItemUpgradeRecipe}, {@link RemoveItemUpgradeRecipe}, {@link FacadeRecipe}:
 *       cleanly rejected as dynamic upgrade-card / arbitrary-block facade recipes.</li>
 * </ul>
 */
public final class Ae2CraftingExtension implements RecipeSystemExtension<RecipeHolder<CraftingRecipe>> {

    public static final Namespace extensionId = Namespace.of("ae2", "crafting_extension");
    private static final Namespace cellUpgradeConstraintId = Namespace.of("ae2", "storage_cell_upgrade");
    private static final Namespace knifeConstraintId = Namespace.of("ae2", "quartz_cutting_knife");
    private static final SlotAddress cellSlotAddress = SlotAddress.inputNamed("cell");

    private static final Set<ExtensionAspect> declaredAspects = EnumSet.of(
        ExtensionAspect.parseOverride,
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
        return recipe instanceof StorageCellUpgradeRecipe
                || recipe instanceof QuartzCuttingRecipe
                || recipe instanceof AddItemUpgradeRecipe
                || recipe instanceof RemoveItemUpgradeRecipe
                || recipe instanceof FacadeRecipe;
    }

    @Override
    public ParseDecision resolveOverride(
        ExtensionContext<RecipeHolder<CraftingRecipe>> context,
        RecipeHolder<CraftingRecipe> holder
    ) {
        CraftingRecipe recipe = holder.value();
        if (recipe instanceof AddItemUpgradeRecipe
                || recipe instanceof RemoveItemUpgradeRecipe
                || recipe instanceof FacadeRecipe) {
            return ParseDecision.rejected(ResolveError.unsupported);
        }
        if (recipe instanceof StorageCellUpgradeRecipe upgrade) {
            if (upgrade.getInputCell() == Items.AIR
                    || upgrade.getInputComponent() == Items.AIR
                    || upgrade.getResultCell() == Items.AIR) {
                return ParseDecision.rejected(ResolveError.invalidRecipe);
            }
            ComponentInheritanceSpec inheritance = ComponentInheritanceSpec.inheritAll(cellSlotAddress);
            ProjectionAttributes resultAttrs = ProjectionAttributes
                    .of(ProjectionKeys.componentInheritance, inheritance)
                    .with(ProjectionKeys.upgradeSourceSlot, cellSlotAddress);

            RecipeProjection.Builder builder = RecipeProjection.builder(RecipeEntry.of(context.system(), holder))
                    .tag(ProjectionKeys.Tags.componentUpgrade)
                    .namedInput(
                        "cell",
                        InputContent.fromItemStack(new ItemStack(upgrade.getInputCell())),
                        ProjectionAttributes.empty(),
                        ProjectionTags.of(ProjectionKeys.Tags.upgradeBase)
                    )
                    .namedInput(
                        "component",
                        InputContent.fromItemStack(new ItemStack(upgrade.getInputComponent()))
                    )
                    .output(
                        OutputContent.fromItemStack(new ItemStack(upgrade.getResultCell())),
                        resultAttrs,
                        ProjectionTags.of(ProjectionKeys.Tags.upgradeResult)
                    );
            if (upgrade.getResultComponent() != Items.AIR) {
                builder.output(OutputContent.fromItemStack(new ItemStack(upgrade.getResultComponent())));
            }
            return ParseDecision.resolved(builder.build());
        }
        return ParseDecision.pass();
    }

    @Override
    public @Nullable ConstraintContribution<RecipeHolder<CraftingRecipe>> recipeConstraint(RecipeHolder<CraftingRecipe> holder) {
        CraftingRecipe recipe = holder.value();
        if (recipe instanceof StorageCellUpgradeRecipe) {
            return ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.deterministic(
                    cellUpgradeConstraintId,
                    Component.literal("Preserves stored cell contents and returns replaced storage component")
                )
            );
        }
        if (recipe instanceof QuartzCuttingRecipe) {
            return ConstraintContribution.describeOnly(
                RecipeConstraintDescriptor.deterministic(
                    knifeConstraintId,
                    Component.literal("Consumes 1 durability from Quartz Cutting Knife")
                )
            );
        }
        return null;
    }
}
