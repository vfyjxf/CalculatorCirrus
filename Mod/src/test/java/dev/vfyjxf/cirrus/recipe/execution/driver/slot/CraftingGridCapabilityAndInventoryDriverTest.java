package dev.vfyjxf.cirrus.recipe.execution.driver.slot;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.execution.ExecutionCapability;
import dev.vfyjxf.cirrus.api.recipe.execution.ExecutionSession;
import dev.vfyjxf.cirrus.api.recipe.execution.ExecutionSideRequirement;
import dev.vfyjxf.cirrus.api.recipe.execution.InputBinding;
import dev.vfyjxf.cirrus.api.recipe.execution.InteractionExecutionPlan;
import dev.vfyjxf.cirrus.api.recipe.execution.InteractionStep;
import dev.vfyjxf.cirrus.api.recipe.execution.core.PauseReasons;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.DriverLookup;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.MenuContext;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.context.MenuTypeContext;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.slot.SlotAccess;
import dev.vfyjxf.cirrus.api.recipe.execution.driver.slot.SlotLayout;
import dev.vfyjxf.cirrus.api.recipe.execution.interaction.InteractionProbeResult;
import dev.vfyjxf.cirrus.api.recipe.execution.view.ExecutionFlowNode;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionDriverApiImpl;
import dev.vfyjxf.cirrus.recipe.execution.ExecutionDriverRegistry;
import dev.vfyjxf.cirrus.recipe.execution.interaction.CraftingGridCapability;
import dev.vfyjxf.cirrus.recipe.execution.interaction.CraftingTableLikeInteraction;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapedRecipePattern;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(EphemeralTestServerProvider.class)
class CraftingGridCapabilityAndInventoryDriverTest {

    private static final StubSystem craftingSystem = new StubSystem(Namespace.ofMc("crafting"));
    private static final StubSystem smeltingSystem = new StubSystem(Namespace.ofMc("smelting"));

    @Test
    void classifies2x2Vs3x3VsNonCraftingRecipes(MinecraftServer server) {
        RecipeEntry<?> planks = RecipeEntry.of(
            craftingSystem,
            new ShapelessRecipe(
                "",
                CraftingBookCategory.BUILDING,
                new ItemStack(Items.OAK_PLANKS, 4),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.OAK_LOG))
            )
        );
        RecipeEntry<?> sticks = RecipeEntry.of(
            craftingSystem,
            shaped(
                Map.of('P', Ingredient.of(Items.OAK_PLANKS)),
                List.of("P", "P"),
                new ItemStack(Items.STICK, 4)
            )
        );
        RecipeEntry<?> craftingTable = RecipeEntry.of(
            craftingSystem,
            shaped(
                Map.of('P', Ingredient.of(Items.OAK_PLANKS)),
                List.of("PP", "PP"),
                new ItemStack(Items.CRAFTING_TABLE)
            )
        );
        RecipeEntry<?> furnace = RecipeEntry.of(
            craftingSystem,
            shaped(
                Map.of('C', Ingredient.of(Items.COBBLESTONE)),
                List.of("CCC", "C C", "CCC"),
                new ItemStack(Items.FURNACE)
            )
        );
        RecipeEntry<?> shapeless5 = RecipeEntry.of(
            craftingSystem,
            new ShapelessRecipe(
                "",
                CraftingBookCategory.MISC,
                new ItemStack(Items.DIAMOND),
                NonNullList.of(
                    Ingredient.EMPTY,
                    Ingredient.of(Items.COAL),
                    Ingredient.of(Items.COAL),
                    Ingredient.of(Items.COAL),
                    Ingredient.of(Items.COAL),
                    Ingredient.of(Items.COAL)
                )
            )
        );
        RecipeEntry<?> smeltingStub = RecipeEntry.of(smeltingSystem, "iron_smelt");

        assertEquals(CraftingGridCapability.GridFit.fits2x2, CraftingGridCapability.classify(planks));
        assertEquals(CraftingGridCapability.GridFit.fits2x2, CraftingGridCapability.classify(sticks));
        assertEquals(CraftingGridCapability.GridFit.fits2x2, CraftingGridCapability.classify(craftingTable));
        assertEquals(CraftingGridCapability.GridFit.requires3x3, CraftingGridCapability.classify(furnace));
        assertEquals(CraftingGridCapability.GridFit.requires3x3, CraftingGridCapability.classify(shapeless5));
        assertEquals(CraftingGridCapability.GridFit.unsupported, CraftingGridCapability.classify(smeltingStub));

        assertTrue(CraftingGridCapability.check(craftingTable, 2, 2).supported());
        assertFalse(CraftingGridCapability.check(furnace, 2, 2).supported());
        assertTrue(CraftingGridCapability.check(furnace, 3, 3).supported());
        assertFalse(CraftingGridCapability.check(smeltingStub, 3, 3).supported());
    }

    @Test
    void inventory2x2AndCraftingTable3x3DriversExposeDistinctCapabilitiesAndFacilities(MinecraftServer server) {
        var invDriver = new PlayerInventoryCraftingExecutionDriver();
        var tableDriver = new CraftingTableExecutionDriver();

        assertEquals(CraftingGridSpec.playerInventory2x2, invDriver.gridSpec());
        assertEquals(CraftingGridSpec.craftingTable3x3, tableDriver.gridSpec());
        assertTrue(invDriver.interaction().providedFacilities().isEmpty());
        assertEquals(Set.of(StackKey.ofItem(Items.CRAFTING_TABLE)), tableDriver.interaction().providedFacilities());

        RecipeEntry<?> craftingTableRecipe = RecipeEntry.of(
            craftingSystem,
            shaped(Map.of('P', Ingredient.of(Items.OAK_PLANKS)), List.of("PP", "PP"), new ItemStack(Items.CRAFTING_TABLE))
        );
        RecipeEntry<?> furnaceRecipe = RecipeEntry.of(
            craftingSystem,
            shaped(
                Map.of('C', Ingredient.of(Items.COBBLESTONE)),
                List.of("CCC", "C C", "CCC"),
                new ItemStack(Items.FURNACE)
            )
        );

        assertTrue(invDriver.interactionApi().probe(craftingTableRecipe) instanceof InteractionProbeResult.Supported);
        InteractionProbeResult furnaceInInv = invDriver.interactionApi().probe(furnaceRecipe);
        assertTrue(furnaceInInv instanceof InteractionProbeResult.Unsupported);
        InteractionProbeResult.Unsupported unsupported = (InteractionProbeResult.Unsupported) furnaceInInv;
        assertNotNull(unsupported.guidance());
        assertEquals(
            CraftingTableLikeInteraction.requiresCraftingTableSummaryKey,
            ((TranslatableContents) unsupported.guidance().summary().getContents()).getKey()
        );

        assertTrue(tableDriver.interactionApi().probe(craftingTableRecipe) instanceof InteractionProbeResult.Supported);
        assertTrue(tableDriver.interactionApi().probe(furnaceRecipe) instanceof InteractionProbeResult.Supported);
    }

    @Test
    void inventory2x2DriverMapsShapedRecipesOnto2x2SlotsAndRejects3x3(MinecraftServer server) {
        ShapedRecipe sticks = shaped(
            Map.of('P', Ingredient.of(Items.OAK_PLANKS)),
            List.of("P", "P"),
            new ItemStack(Items.STICK, 4)
        );
        var stickInputs = Lists.immutable.of(
            new InputBinding(InputContent.fromItemStack(new ItemStack(Items.OAK_PLANKS), 2), 2)
        );

        var ctx2x2 = inventory2x2Context(
            Map.of(
                new SlotLayout.Reference.Index(9),
                new ItemStack(Items.OAK_PLANKS, 16),
                new SlotLayout.Reference.Index(10),
                new ItemStack(Items.COBBLESTONE, 16)
            )
        );
        var stickPlacements = CraftingTableExecutionDriver.resolvePlacementsForTesting(
            CraftingGridSpec.playerInventory2x2,
            sticks.getIngredients(),
            sticks.getWidth(),
            sticks.getHeight(),
            ctx2x2,
            stickInputs
        );
        assertEquals(2, stickPlacements.size());
        // In 2x2 grid [1, 2; 3, 4], a 1x2 vertical recipe occupies slots 1 and 3!
        assertEquals(new SlotLayout.Reference.Index(1), stickPlacements.get(0).slot());
        assertEquals(new SlotLayout.Reference.Index(3), stickPlacements.get(1).slot());

        ShapedRecipe furnace = shaped(
            Map.of('C', Ingredient.of(Items.COBBLESTONE)),
            List.of("CCC", "C C", "CCC"),
            new ItemStack(Items.FURNACE)
        );
        var furnaceInputs = Lists.immutable.of(
            new InputBinding(InputContent.fromItemStack(new ItemStack(Items.COBBLESTONE), 8), 8)
        );
        var furnaceIn2x2 = CraftingTableExecutionDriver.resolvePlacementsForTesting(
            CraftingGridSpec.playerInventory2x2,
            furnace.getIngredients(),
            furnace.getWidth(),
            furnace.getHeight(),
            ctx2x2,
            furnaceInputs
        );
        assertTrue(furnaceIn2x2.isEmpty());
    }

    @Test
    void inventory2x2DriverPausesWithStationMismatchWhenAdvancing3x3Step(MinecraftServer server) {
        RecipeEntry<?> furnaceRecipe = RecipeEntry.of(
            craftingSystem,
            shaped(
                Map.of('C', Ingredient.of(Items.COBBLESTONE)),
                List.of("CCC", "C C", "CCC"),
                new ItemStack(Items.FURNACE)
            )
        );
        var openStep = new InteractionStep.OpenInteractionStep(
            ExecutionSideRequirement.clientSide,
            ExecutionCapability.interactionAccess,
            furnaceRecipe,
            1,
            CraftingGridCapability.craftingTableInteractionId
        );
        var plan = new InteractionExecutionPlan(furnaceRecipe, 1, Lists.immutable.of(openStep));
        var root = ExecutionFlowNode.pending("root", Component.literal("Furnace"), plan.steps(), null, Lists.immutable.empty());
        var session = ExecutionSession.start(plan, root);

        var invDriver = new PlayerInventoryCraftingExecutionDriver();
        invDriver.initialize(session);
        invDriver.advanceSteps(1);

        assertTrue(invDriver.session().paused());
        var pauseReason = invDriver.session().pauseReason();
        assertNotNull(pauseReason);
        assertEquals(PauseReasons.noAccessibleProcessor, pauseReason.key());
        var guidance = pauseReason.guidance();
        assertNotNull(guidance);
        assertEquals(
            CraftingTableLikeInteraction.requiresCraftingTableSummaryKey,
            ((TranslatableContents) guidance.summary().getContents()).getKey()
        );
    }

    @Test
    void driverRegistryResolvesInventoryAndCraftingTableSeparately(MinecraftServer server) {
        var registry = new ExecutionDriverRegistry();
        registry.registerClient(CraftingTableExecutionDriver.selector, CraftingTableExecutionDriver::create);
        registry.registerClient(
            PlayerInventoryCraftingExecutionDriver.selector,
            PlayerInventoryCraftingExecutionDriver::create
        );
        var api = new ExecutionDriverApiImpl(registry);

        var invHandle = api.resolveClient(DriverLookup.of(new MenuContext(InventoryMenu.class)));
        assertNotNull(invHandle);
        assertTrue(invHandle.create() instanceof PlayerInventoryCraftingExecutionDriver);

        var tableHandle = api.resolveClient(
            DriverLookup.of(new MenuContext(CraftingMenu.class), new MenuTypeContext(MenuType.CRAFTING))
        );
        assertNotNull(tableHandle);
        var tableDriver = tableHandle.create();
        assertEquals(CraftingTableExecutionDriver.class, tableDriver.getClass());

        assertNull(api.resolveClient(DriverLookup.of(new MenuContext(ChestMenu.class))));
    }

    private static SlotFlow.Context inventory2x2Context(Map<SlotLayout.Reference, ItemStack> slots) {
        SlotLayout.Builder builder = SlotLayout.builder();
        for (int index = 0; index < 4; index++) {
            builder.add(
                SlotLayout.Role.input,
                new SlotLayout.Key(Namespace.of("test", "inv_input/" + index), index),
                new SlotLayout.Reference.Index(index + 1)
            );
        }
        for (int index = 0; index < 36; index++) {
            builder.add(
                SlotLayout.Role.inventory,
                new SlotLayout.Key(Namespace.of("test", "inv_slot/" + index), index),
                new SlotLayout.Reference.Index(index + 9)
            );
        }
        SlotAccess access = new SlotAccess() {
            @Override
            public State state() {
                return new State(
                    true,
                    CraftingGridSpec.playerInventory2x2.interactionId(),
                    ExecutionSideRequirement.environmentAgnostic
                );
            }

            @Override
            public ItemStack stack(SlotLayout.Reference slot) {
                ItemStack found = slots.get(slot);
                return found == null ? ItemStack.EMPTY : found.copy();
            }
        };
        return new SlotFlow.Context(builder.build(), access, null, null);
    }

    private static ShapedRecipe shaped(Map<Character, Ingredient> key, List<String> pattern, ItemStack result) {
        return new ShapedRecipe("", CraftingBookCategory.MISC, ShapedRecipePattern.of(key, pattern), result);
    }

    private static final class StubSystem implements RecipeSystem<Object> {
        private final Namespace id;

        private StubSystem(Namespace id) {
            this.id = id;
        }

        @Override
        public Namespace systemId() {
            return id;
        }

        @Override
        public Class<?> basicType() {
            return Object.class;
        }

        @Override
        public @Nullable ResourceLocation getId(Object recipe) {
            return null;
        }

        @Override
        public @Nullable Object findRecipe(String uniqueId) {
            return null;
        }

        @Override
        public @Nullable Object findRecipe(ResourceLocation registryName) {
            return null;
        }

        @Override
        public RichIterable<Object> allRecipes() {
            return Lists.immutable.empty();
        }

        @Override
        public int hash(Object recipe) {
            return Objects.hashCode(recipe);
        }

        @Override
        public boolean sameRecipe(Object first, Object second) {
            return Objects.equals(first, second);
        }
    }
}
