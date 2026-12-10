package dev.vfyjxf.cirrus.recipe.system;

import dev.vfyjxf.cirrus.api.recipe.content.StackContent;
import dev.vfyjxf.cirrus.api.recipe.projection.ComponentInheritanceSpec;
import dev.vfyjxf.cirrus.api.recipe.projection.ExecutionContext;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionKeys;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionPipeline;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.recipe.projection.BuiltinProjectionEffects;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(EphemeralTestServerProvider.class)
public class SmithingRecipeSystemTest {

    @Test
    void smithingTransformResolvesWithComponentInheritanceProjection(MinecraftServer server) {
        SmithingRecipeSystem system = new SmithingRecipeSystem();
        SmithingTransformRecipe recipe = new SmithingTransformRecipe(
            Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
            Ingredient.of(Items.DIAMOND_PICKAXE),
            Ingredient.of(Items.NETHERITE_INGOT),
            new ItemStack(Items.NETHERITE_PICKAXE)
        );
        RecipeHolder<SmithingRecipe> holder = new RecipeHolder<>(
            ResourceLocation.withDefaultNamespace("test_netherite_pickaxe_smithing"),
            recipe
        );

        assertNull(system.routingView(ResolveContext.empty(), holder));

        ResolveResult resolved = system.resolveFallback(ResolveContext.empty(), holder);
        assertTrue(resolved.resolved());
        RecipeProjection projection = Objects.requireNonNull(resolved.projection());
        assertTrue(projection.hasTag(ProjectionKeys.Tags.componentUpgrade));

        SlotAddress baseAddr = SlotAddress.inputGrid(1, 0, 3);
        var baseSlot = projection.slot(baseAddr);
        var outSlot = projection.slot(SlotAddress.output(0));
        assertNotNull(baseSlot);
        assertNotNull(outSlot);
        assertTrue(baseSlot.hasTag(ProjectionKeys.Tags.upgradeBase));
        assertTrue(outSlot.hasTag(ProjectionKeys.Tags.upgradeResult));
        assertEquals(baseAddr, outSlot.attribute(ProjectionKeys.upgradeSourceSlot));

        ComponentInheritanceSpec spec = outSlot.attribute(ProjectionKeys.componentInheritance);
        assertNotNull(spec);
        assertEquals(ComponentInheritanceSpec.Mode.all, spec.mode());
        assertEquals(baseAddr, spec.sourceSlot());

        ItemStack namedDiamond = new ItemStack(Items.DIAMOND_PICKAXE);
        namedDiamond.set(DataComponents.CUSTOM_NAME, Component.literal("Deep Digger"));
        ExecutionContext ctx = new ExecutionContext().set(ProjectionKeys.upgradeSourceStack, namedDiamond);
        ProjectionResult evaluated = ProjectionPipeline.of(BuiltinProjectionEffects.componentInheritance)
                .trace(ctx, projection);

        assertTrue(evaluated.runnable());
        var projectedOut = evaluated.projected().slot(SlotAddress.output(0));
        assertNotNull(projectedOut);
        ItemStack outStack = ((StackContent<?, ?>) projectedOut.content()).<Item, ItemStack>cast().content().value();
        assertEquals(Items.NETHERITE_PICKAXE, outStack.getItem());
        assertEquals(Component.literal("Deep Digger"), outStack.get(DataComponents.CUSTOM_NAME));
    }

    @Test
    void smithingTrimResolvesWithDenyListForTrimComponent(MinecraftServer server) {
        SmithingRecipeSystem system = new SmithingRecipeSystem();
        SmithingTrimRecipe recipe = new SmithingTrimRecipe(
            Ingredient.of(Items.WARD_ARMOR_TRIM_SMITHING_TEMPLATE),
            Ingredient.of(Items.DIAMOND_CHESTPLATE),
            Ingredient.of(Items.GOLD_INGOT)
        );
        RecipeHolder<SmithingRecipe> holder = new RecipeHolder<>(
            ResourceLocation.withDefaultNamespace("test_ward_armor_trim"),
            recipe
        );

        ResolveResult resolved = system.resolveFallback(ResolveContext.empty(), holder);
        assertTrue(resolved.resolved());
        RecipeProjection projection = Objects.requireNonNull(resolved.projection());
        assertTrue(projection.hasTag(ProjectionKeys.Tags.componentUpgrade));

        var outSlot = projection.slot(SlotAddress.output(0));
        assertNotNull(outSlot);
        ComponentInheritanceSpec spec = outSlot.attribute(ProjectionKeys.componentInheritance);
        assertNotNull(spec);
        assertEquals(ComponentInheritanceSpec.Mode.denyList, spec.mode());
        assertFalse(spec.shouldInherit(DataComponents.TRIM));
        assertTrue(spec.shouldInherit(DataComponents.CUSTOM_NAME));
    }
}
