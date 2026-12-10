package dev.vfyjxf.cirrus.integration.industrialforegoing;

import com.buuz135.industrial.recipe.DrillRecipe;
import com.buuz135.industrial.recipe.LaserDrillRarity;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ConstraintContribution;
import dev.vfyjxf.cirrus.api.recipe.system.extension.ExtensionAspect;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeConstraintDescriptor;
import dev.vfyjxf.cirrus.api.recipe.system.extension.RecipeSystemExtension;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * {@link RecipeSystemExtension} attaching depth, biome/dimension, and target-entity constraint
 * descriptors to Industrial Foregoing {@link DrillRecipe}s.
 */
final class LaserDrillConstraintExtension<T extends DrillRecipe<?>> implements RecipeSystemExtension<RecipeHolder<T>> {

    private static final Namespace extId = Namespace.of("industrialforegoing", "laser_drill_constraints");
    private static final Namespace depthConstraintId = Namespace.of("industrialforegoing", "constraint/laser_depth");
    private static final Namespace entityConstraintId = Namespace.of("industrialforegoing", "constraint/laser_entity");

    @Override
    public Namespace extensionId() {
        return extId;
    }

    @Override
    public Set<ExtensionAspect> aspects() {
        return Set.of(ExtensionAspect.recipeConstraint);
    }

    @Override
    public boolean matches(RecipeHolder<T> holder) {
        T recipe = holder.value();
        return (recipe.rarity != null && !recipe.rarity.isEmpty())
                || (recipe.entityData != null && recipe.entityData.isPresent());
    }

    @Override
    public @Nullable ConstraintContribution<RecipeHolder<T>> recipeConstraint(RecipeHolder<T> holder) {
        T recipe = holder.value();
        List<RecipeConstraintDescriptor> descriptors = new ArrayList<>(2);
        if (recipe.rarity != null && !recipe.rarity.isEmpty()) {
            int minDepth = Integer.MAX_VALUE;
            int maxDepth = Integer.MIN_VALUE;
            for (LaserDrillRarity r : recipe.rarity) {
                minDepth = Math.min(minDepth, r.depth_min());
                maxDepth = Math.max(maxDepth, r.depth_max());
            }
            descriptors.add(
                RecipeConstraintDescriptor.deterministic(
                    depthConstraintId,
                    Component.literal("Laser depth Y=" + minDepth + ".." + maxDepth)
                )
            );
        }
        if (recipe.entityData != null && recipe.entityData.isPresent()) {
            descriptors.add(
                RecipeConstraintDescriptor.opaque(
                    entityConstraintId,
                    Component.literal("Requires target entity beneath laser base")
                )
            );
        }
        if (descriptors.isEmpty()) {
            return null;
        }
        return ConstraintContribution.describeOnly(descriptors.toArray(RecipeConstraintDescriptor[]::new));
    }
}
