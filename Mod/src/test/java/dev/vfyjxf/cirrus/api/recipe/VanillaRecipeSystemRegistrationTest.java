package dev.vfyjxf.cirrus.api.recipe;

import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.SlotAddress;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveContext;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveError;
import dev.vfyjxf.cirrus.api.recipe.system.ResolveResult;
import dev.vfyjxf.cirrus.api.recipe.system.RoutingRecipeView;
import dev.vfyjxf.cirrus.api.recipe.system.VanillaRecipeSystem;
import dev.vfyjxf.cirrus.recipe.RecipeApiImpl;
import dev.vfyjxf.cirrus.recipe.RecipeApiRegistryBuilder;
import dev.vfyjxf.cirrus.recipe.system.BasicVanillaSystem;
import dev.vfyjxf.cirrus.recipe.system.BrewingRecipeSystem;
import dev.vfyjxf.cirrus.recipe.system.CookingRecipeSystem;
import dev.vfyjxf.cirrus.recipe.system.CraftingRecipeSystem;
import dev.vfyjxf.cirrus.recipe.system.SmithingRecipeSystem;
import dev.vfyjxf.cirrus.recipe.system.StonecuttingRecipeSystem;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(EphemeralTestServerProvider.class)
class VanillaRecipeSystemRegistrationTest {

    @Test
    void registersMissingVanillaSystemsAndMachines(MinecraftServer server) {
        RecipeApi api = RecipeApi.instance();

        assertTrue(api.hasSystem(CraftingRecipeSystem.systemId));
        assertTrue(api.hasSystem(CookingRecipeSystem.smeltingSystemId));
        assertTrue(api.hasSystem(CookingRecipeSystem.blastingSystemId));
        assertTrue(api.hasSystem(CookingRecipeSystem.smokingSystemId));
        assertTrue(api.hasSystem(CookingRecipeSystem.campfireCookingSystemId));
        assertTrue(api.hasSystem(StonecuttingRecipeSystem.systemId));
        assertTrue(api.hasSystem(SmithingRecipeSystem.systemId));
        assertTrue(api.hasSystem(BrewingRecipeSystem.systemId));

        assertTrue(
            api.getMachines(CookingRecipeSystem.smeltingSystemId, false)
                    .anySatisfy(machine -> machine.toItemStack().is(Items.FURNACE))
        );
        assertTrue(
            api.getMachines(CookingRecipeSystem.blastingSystemId, false)
                    .anySatisfy(machine -> machine.toItemStack().is(Items.BLAST_FURNACE))
        );
        assertTrue(
            api.getMachines(CookingRecipeSystem.smokingSystemId, false)
                    .anySatisfy(machine -> machine.toItemStack().is(Items.SMOKER))
        );
        assertTrue(
            api.getMachines(CookingRecipeSystem.campfireCookingSystemId, false)
                    .anySatisfy(machine -> machine.toItemStack().is(Items.CAMPFIRE))
        );
        assertTrue(
            api.getMachines(StonecuttingRecipeSystem.systemId, false)
                    .anySatisfy(machine -> machine.toItemStack().is(Items.STONECUTTER))
        );
        assertTrue(
            api.getMachines(SmithingRecipeSystem.systemId, false)
                    .anySatisfy(machine -> machine.toItemStack().is(Items.SMITHING_TABLE))
        );
        assertTrue(
            api.getMachines(BrewingRecipeSystem.systemId, false)
                    .anySatisfy(machine -> machine.toItemStack().is(Items.BREWING_STAND))
        );
    }

    @Test
    void resolvesCookingStonecuttingAndSmithing(MinecraftServer server) {
        RecipeApi api = RecipeApi.instance();

        assertResolved(api, CookingRecipeSystem.smeltingSystemId, AbstractCookingRecipe.class);
        assertResolved(api, StonecuttingRecipeSystem.systemId, StonecutterRecipe.class);
        assertResolved(api, SmithingRecipeSystem.systemId, SmithingRecipe.class);
    }

    @Test
    void shapedCraftingProjectionCarriesGridSchema(MinecraftServer server) {
        RecipeApi api = RecipeApi.instance();
        @SuppressWarnings("unchecked")
        VanillaRecipeSystem<CraftingRecipe> crafting = (VanillaRecipeSystem<CraftingRecipe>) api
                .getSystem(CraftingRecipeSystem.systemId);
        RecipeHolder<CraftingRecipe> shaped = crafting.allRecipes()
                .detect(holder -> holder.value() instanceof ShapedRecipe);

        assertNotNull(shaped);
        RecipeProjection projection = api.resolve(ResolveContext.empty(), crafting, shaped).projection();

        assertNotNull(projection);
        assertNotNull(projection.inputGrid());
        assertTrue(projection.inputs().anySatisfy(slot -> slot.address() instanceof SlotAddress.GridCell));
    }

    @Test
    void basicVanillaSystemSupportsLazyTypeSupplierFilterAndSharedRecipeTypes(MinecraftServer server) {
        BasicVanillaSystem<CraftingRecipe> shapedOnly = new BasicVanillaSystem<>(
            Namespace.of("testmod", "shaped_only"),
            () -> RecipeType.CRAFTING,
            holder -> holder.value() instanceof ShapedRecipe
        ) {
            @Override
            public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CraftingRecipe> recipe) {
                return ResolveResult.failed(ResolveError.unsupported);
            }

            @Override
            public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CraftingRecipe> recipe) {
                return null;
            }
        };
        BasicVanillaSystem<CraftingRecipe> shapelessOnly = new BasicVanillaSystem<>(
            Namespace.of("testmod", "shapeless_only"),
            () -> RecipeType.CRAFTING,
            holder -> holder.value() instanceof ShapelessRecipe
        ) {
            @Override
            public ResolveResult resolveFallback(ResolveContext context, RecipeHolder<CraftingRecipe> recipe) {
                return ResolveResult.failed(ResolveError.unsupported);
            }

            @Override
            public @Nullable RoutingRecipeView routingView(ResolveContext context, RecipeHolder<CraftingRecipe> recipe) {
                return null;
            }
        };

        RecipeApiRegistryBuilder builder = new RecipeApiRegistryBuilder();
        builder.registerSystem(shapedOnly);
        builder.registerSystem(shapelessOnly);
        RecipeApi isolatedApi = new RecipeApiImpl(builder);

        assertEquals(2, isolatedApi.findVanillaSystems(RecipeType.CRAFTING).size());

        RecipeHolder<CraftingRecipe> shaped = shapedOnly.allRecipes().getFirst();
        RecipeHolder<CraftingRecipe> shapeless = shapelessOnly.allRecipes().getFirst();
        assertNotNull(shaped);
        assertNotNull(shapeless);

        assertTrue(shapedOnly.claim(shaped).claimed());
        assertFalse(shapedOnly.claim(shapeless).claimed());
        assertNotNull(shapedOnly.findRecipe(shaped.id()));
        assertNull(shapedOnly.findRecipe(shapeless.id()));

        assertTrue(shapelessOnly.claim(shapeless).claimed());
        assertFalse(shapelessOnly.claim(shaped).claimed());
        assertNotNull(shapelessOnly.findRecipe(shapeless.id()));
        assertNull(shapelessOnly.findRecipe(shaped.id()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void assertResolved(RecipeApi api, Namespace systemId, Class<?> recipeClass) {
        VanillaRecipeSystem system = (VanillaRecipeSystem) api.getSystem(systemId);
        Object recipe = system.allRecipes().getFirst();
        assertTrue(
            api.resolve(ResolveContext.empty(), system, recipe).resolved(),
            systemId + " should resolve its first recipe"
        );
    }
}
