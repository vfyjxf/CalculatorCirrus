package dev.vfyjxf.cirrus.integration.apotheosis;

import dev.shadowsoffire.apotheosis.recipe.PotionCharmRecipe;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * {@link RecipeSystemExtension} for vanilla crafting that annotates Apotheosis's
 * {@link PotionCharmRecipe} with its matching-potion component requirement.
 */
public final class ApotheosisCraftingExtension implements RecipeSystemExtension<RecipeHolder<CraftingRecipe>> {

    public static final Namespace extensionId = Namespace.of("apotheosis", "potion_charm_extension");
    private static final Namespace constraintId = Namespace.of("apotheosis", "matching_potion_contents");

    @Override
    public Namespace extensionId() {
        return extensionId;
    }

    @Override
    public Set<ExtensionAspect> aspects() {
        return Set.of(ExtensionAspect.recipeConstraint);
    }

    @Override
    public boolean matches(RecipeHolder<CraftingRecipe> holder) {
        return holder.value() instanceof PotionCharmRecipe;
    }

    @Override
    public @Nullable ConstraintContribution<RecipeHolder<CraftingRecipe>> recipeConstraint(RecipeHolder<CraftingRecipe> holder) {
        return ConstraintContribution.describeOnly(
            RecipeConstraintDescriptor.deterministic(
                constraintId,
                Component.literal("All potion inputs must share the same PotionContents and transfer to the charm")
            )
        );
    }
}
