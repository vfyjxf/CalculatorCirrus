package dev.vfyjxf.cirrus.api.recipe;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.OwnedMachineGroup;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.CompoundContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DataComponentContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DifferenceComponent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FallbackComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.IntersectionContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.bridge.CirrusContentBridge;
import dev.vfyjxf.cirrus.planning.bridge.ConcreteStackIndex;
import dev.vfyjxf.cirrus.planning.bridge.PredicateUniversePropagator;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.engine.CirrusPlanningService;
import dev.vfyjxf.cirrus.planning.engine.PlanningTraceRecorder;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedCompiledGraphView;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.common.crafting.DataComponentIngredient;
import net.neoforged.neoforge.common.crafting.ICustomIngredient;
import net.neoforged.neoforge.common.crafting.IngredientType;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies non-enumerable {@link dev.vfyjxf.cirrus.api.recipe.content.ComplexContent} semantics,
 * finite-universe predicate resolution via {@link ConcreteStackIndex} (Phase 1), and live-inventory
 * dynamic predicate binding inside {@link CirrusPlanningService} (Phase 2).
 */
@ExtendWith(EphemeralTestServerProvider.class)
class ComplexPredicateResolutionTest {

    @Test
    void twoArgIntAmountResolvesToAmountNotChance(MinecraftServer server) {
        int amount = 64;
        InputContent content = InputContent.fromItemIngredient(Ingredient.of(Items.IRON_INGOT), amount);
        assertEquals(64L, content.amount());
        assertEquals(RecipeContent.MAX_CHANCE, content.chance());
    }

    @Test
    void dataComponentContentStaysNonEnumerableAndFinitizesAgainstUniverse(MinecraftServer server) {
        ItemStack plainDiamond = new ItemStack(Items.DIAMOND);
        ItemStack relicDiamond = new ItemStack(Items.DIAMOND);
        relicDiamond.set(DataComponents.CUSTOM_NAME, Component.literal("Relic"));

        ItemStack relicUnbreakableDiamond = relicDiamond.copy();
        relicUnbreakableDiamond.set(DataComponents.UNBREAKABLE, new Unbreakable(true));

        ItemStack otherNamedDiamond = new ItemStack(Items.DIAMOND);
        otherNamedDiamond.set(DataComponents.CUSTOM_NAME, Component.literal("Other"));

        // Non-strict DataComponentIngredient: matches any diamond with CUSTOM_NAME="Relic" (including extra components!)
        Ingredient nonStrictIng = DataComponentIngredient.of(false, relicDiamond);
        DataComponentIngredient nonStrictDci = (DataComponentIngredient) nonStrictIng.getCustomIngredient();
        assertNotNull(nonStrictDci);
        InputContent nonStrictContent = DataComponentContent.fromItemIngredient(nonStrictDci, 2L, RecipeContent.MAX_CHANCE);

        // Must NEVER pretend to be enumerable
        assertFalse(nonStrictContent.isEnumerable(), "DataComponentContent must remain non-enumerable");
        assertTrue(nonStrictContent.enumerate().isEmpty());

        // First-pass mapping defers instead of dropping as complexSlot
        CirrusContentBridge.InputMapping firstPass = CirrusContentBridge.mapInput(nonStrictContent, 0);
        assertNull(firstPass.dropReason());
        assertNotNull(firstPass.deferredPredicate());

        // Concrete universe built from real observed stacks (no fabrication)
        ConcreteStackIndex universe = ConcreteStackIndex.builder()
                .add(ContentStack.fromStack(plainDiamond))
                .add(ContentStack.fromStack(relicDiamond))
                .add(ContentStack.fromStack(relicUnbreakableDiamond))
                .add(ContentStack.fromStack(otherNamedDiamond))
                .build();

        CirrusContentBridge.InputMapping resolved = CirrusContentBridge.resolveDeferredPredicate(
            firstPass.deferredPredicate(),
            universe
        );
        assertNull(resolved.dropReason());
        assertNotNull(resolved.slot());
        assertEquals(2L, resolved.slot().amount());
        assertEquals(SlotMatchMode.identityAndComponent, resolved.slot().matchMode());
        assertTrue(resolved.slot().predicate().isPresent());

        ComponentStackKey relicKey = ComponentStackKey.fromItemStack(relicDiamond).orElseThrow();
        ComponentStackKey relicUnbreakableKey = ComponentStackKey.fromItemStack(relicUnbreakableDiamond).orElseThrow();
        assertEquals(Set.of(relicKey, relicUnbreakableKey), Set.copyOf(resolved.slot().candidates()));

        // Strict DataComponentIngredient matches ONLY exact component patch
        Ingredient strictIng = DataComponentIngredient.of(true, relicDiamond);
        DataComponentIngredient strictDci = (DataComponentIngredient) strictIng.getCustomIngredient();
        assertNotNull(strictDci);
        InputContent strictContent = DataComponentContent.fromItemIngredient(strictDci, 1L, RecipeContent.MAX_CHANCE);
        assertFalse(strictContent.isEnumerable());

        CirrusContentBridge.InputMapping strictResolved = CirrusContentBridge.mapInput(strictContent, 0, universe);
        assertNull(strictResolved.dropReason());
        assertNotNull(strictResolved.slot());
        assertEquals(List.of(relicKey), strictResolved.slot().candidates());
    }

    @Test
    void fallbackComplexContentStaysNonEnumerableValidatesChanceAndFinitizes(MinecraftServer server) {
        ICustomIngredient unbreakablePredicate = new ICustomIngredient() {
            @Override
            public boolean test(ItemStack stack) {
                return stack.has(DataComponents.UNBREAKABLE);
            }

            @Override
            public Stream<ItemStack> getItems() {
                return Stream.empty();
            }

            @Override
            public boolean isSimple() {
                return false;
            }

            @Override
            public IngredientType<?> getType() {
                throw new UnsupportedOperationException("Test stub");
            }
        };

        assertThrows(
            IllegalArgumentException.class,
            () -> FallbackComplexContent.from(unbreakablePredicate, 1L, 512.0f),
            "Out-of-range chance must fail fast"
        );

        InputContent content = FallbackComplexContent.from(unbreakablePredicate, 3L, RecipeContent.MAX_CHANCE);
        assertFalse(content.isEnumerable(), "FallbackComplexContent must remain non-enumerable");
        assertTrue(content.enumerate().isEmpty());

        ItemStack plainGold = new ItemStack(Items.GOLD_INGOT);
        ItemStack unbreakableGold = new ItemStack(Items.GOLD_INGOT);
        unbreakableGold.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        ConcreteStackIndex universe = ConcreteStackIndex.builder()
                .add(ContentStack.fromStack(plainGold))
                .add(ContentStack.fromStack(unbreakableGold))
                .build();

        CirrusContentBridge.InputMapping mapped = CirrusContentBridge.mapInput(content, 0, universe);
        assertNull(mapped.dropReason());
        assertNotNull(mapped.slot());
        assertEquals(3L, mapped.slot().amount());
        assertEquals(
            List.of(ComponentStackKey.fromItemStack(unbreakableGold).orElseThrow()),
            mapped.slot().candidates()
        );
    }

    @Test
    void plannerMatchesExtraComponentLiveInventoryForZeroStaticCandidatePredicateSlot(MinecraftServer server) {
        PlanningTraceRecorder.setMode(PlanningTraceRecorder.Mode.off);

        ItemStack requiredPrototype = new ItemStack(Items.DIAMOND_SWORD);
        requiredPrototype.set(DataComponents.UNBREAKABLE, new Unbreakable(true));

        // Non-strict predicate: any unbreakable diamond sword (regardless of custom name / glint!)
        Ingredient swordIng = DataComponentIngredient.of(false, requiredPrototype);
        DataComponentIngredient swordDci = (DataComponentIngredient) swordIng.getCustomIngredient();
        assertNotNull(swordDci);
        InputContent predicateContent = DataComponentContent.fromItemIngredient(swordDci, 1L, RecipeContent.MAX_CHANCE);

        // Catalog universe does NOT contain any unbreakable diamond sword (e.g. dungeon-loot-only item)
        CirrusContentBridge.InputMapping mappedSlot = CirrusContentBridge.mapInput(
            predicateContent,
            0,
            ConcreteStackIndex.empty
        );
        assertNull(mappedSlot.dropReason());
        RawIngredientSlot predSlot = mappedSlot.slot();
        assertNotNull(predSlot);
        assertTrue(predSlot.candidates().isEmpty(), "Static catalog candidates must stay empty");
        assertTrue(predSlot.predicate().isPresent(), "Slot must retain runtime predicate");

        ComponentStackKey outputKey = ComponentStackKey.ofItem(Items.NETHER_STAR);
        RawRecipeRecord recipe = new RawRecipeRecord(
            Namespace.of("minecraft", "crafting"),
            "vanilla",
            Optional.of(ResourceLocation.fromNamespaceAndPath("test", "salvage_relic_sword")),
            List.of(MachineEntry.fromItemStack(new ItemStack(Items.CRAFTING_TABLE))),
            List.of(predSlot),
            List.of(new RawOutputSlot(outputKey, 1L)),
            Map.of(),
            1L
        );

        CompiledRecipeGraph graph = PurifiedCompiledGraphView.fromCatalog(
            new RawRecipeCatalogSnapshot(1L, List.of(recipe)),
            DefaultSystemAdmissionPolicy.defaults()
        );
        assertEquals(1, graph.stats().compiledRecipes(), "Predicate-backed recipe must compile cleanly");

        CirrusPlanningService service = CirrusPlanningService.fromCompiledGraph(graph, null, null, null);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(Map.of(), Set.of(), Set.of(), Set.of(), List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, null, true);
        PlanningProfile profile = PlanningProfile.defaultBalanced();
        PlanningBudget budget = new PlanningBudget(
            Duration.ofSeconds(2),
            Duration.ofSeconds(5),
            2000,
            4000,
            2,
            2,
            false,
            false
        );

        FacilitySnapshot ownedTable = new FacilitySnapshot(
            List.of(
                new OwnedMachineGroup(
                    MachineEntry.fromItemStack(new ItemStack(Items.CRAFTING_TABLE)),
                    MachineCapabilityGroups.capabilityOf(Namespace.of("minecraft", "crafting")),
                    1,
                    1.0,
                    true
                )
            ),
            List.of(),
            List.of(),
            Set.of()
        );

        // 1. Without inventory: must NOT fabricate a fake leaf; target is infeasible!
        PlanningContext emptyCtx = new PlanningContext(
            InventorySnapshot.empty,
            ownedTable,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault
        );
        PlanningResult noStockRes = service.planOnce(
            new PlanningRequest(List.of(new TargetDemand(outputKey, 1L)), emptyCtx, profile, budget)
        );
        assertTrue(
            noStockRes.status().isInfeasible(),
            "Predicate recipe with 0 catalog candidates and 0 matching stock must be infeasible, got " + noStockRes.status()
        );

        // 2. With a renamed + glint unbreakable sword in live inventory (unseen in catalog!):
        // Phase 2 must dynamically bind the player's actual sword and pass DefaultPlanVerifier!
        ItemStack playerLootSword = new ItemStack(Items.DIAMOND_SWORD);
        playerLootSword.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        playerLootSword.set(DataComponents.CUSTOM_NAME, Component.literal("Excalibur"));
        playerLootSword.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        ComponentStackKey playerSwordKey = ComponentStackKey.fromItemStack(playerLootSword).orElseThrow();

        InventorySnapshot stock = new InventorySnapshot(new StockLedger(Map.of(playerSwordKey, 1L)), StockLedger.empty);
        PlanningContext withStockCtx = new PlanningContext(
            stock,
            ownedTable,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault
        );
        PlanningResult withStockRes = service.planOnce(
            new PlanningRequest(List.of(new TargetDemand(outputKey, 1L)), withStockCtx, profile, budget)
        );
        assertEquals(
            PlanningStatus.feasible,
            withStockRes.status(),
            "Live inventory item satisfying non-strict predicate must make recipe feasible"
        );
        assertFalse(withStockRes.paretoPlans().isEmpty());
        ProductionPlan plan = withStockRes.paretoPlans().get(0);
        assertTrue(plan.certificate().valid(), "Plan using dynamically matched stock must pass verifier");
        List<CraftStep> craftSteps = plan.steps().stream()
                .filter(CraftStep.class::isInstance)
                .map(CraftStep.class::cast)
                .toList();
        assertEquals(1, craftSteps.size());
        var binding = craftSteps.get(0).slotBindings().get(0);
        assertNotNull(binding);
        assertEquals(playerSwordKey, binding.chosenResource());
    }

    private static InputContent dataComponentContent(boolean strict, ItemStack prototype) {
        DataComponentIngredient dci = (DataComponentIngredient) DataComponentIngredient.of(strict, prototype).getCustomIngredient();
        assertNotNull(dci);
        return DataComponentContent.fromItemIngredient(dci, 1L, RecipeContent.MAX_CHANCE);
    }

    @Test
    void contentDomainAlgebraAndCombinatorsNarrowAndEvaluateStructurally(MinecraftServer server) {
        // 1. Cross-type intersection collapses to empty domain (Bottom).
        InputContent ironItem = InputContent.fromItemStack(new ItemStack(Items.IRON_INGOT));
        InputContent waterFluid = InputContent.fromStack(
            CirrusTypes.Contents.fluidStack,
            new FluidStack(Fluids.WATER, 1000)
        );
        InputContent impossibleIntersection = IntersectionContent.fromContents(
            List.of(ironItem, waterFluid),
            1L,
            RecipeContent.MAX_CHANCE
        );
        assertTrue(impossibleIntersection.contentDomain().isEmpty(), "item ∩ fluid must collapse to empty domain");

        // 2. CompoundContent = simple(IRON_INGOT) ∪ complex(unbreakable DIAMOND_SWORD) ∪ unbounded FallbackComplexContent.
        //    Even though one sibling is unbounded, per-child structural resolveAgainst must still evaluate narrowed siblings
        //    AND CirrusContentBridge.collectConcreteInputStacks must harvest the simple IRON_INGOT seed!
        ItemStack unbreakableSword = new ItemStack(Items.DIAMOND_SWORD);
        unbreakableSword.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        InputContent swordPred = dataComponentContent(false, unbreakableSword);

        ItemStack namedGold = new ItemStack(Items.GOLD_INGOT);
        namedGold.set(DataComponents.CUSTOM_NAME, Component.literal("Solar Ingot"));
        ICustomIngredient customGold = new ICustomIngredient() {
            @Override
            public boolean test(ItemStack stack) {
                return stack.is(Items.GOLD_INGOT) && stack.has(DataComponents.CUSTOM_NAME);
            }

            @Override
            public Stream<ItemStack> getItems() {
                return Stream.empty();
            }

            @Override
            public boolean isSimple() {
                return false;
            }

            @Override
            public IngredientType<?> getType() {
                throw new UnsupportedOperationException("Test stub");
            }
        };
        InputContent fallbackGold = FallbackComplexContent.from(customGold, 1L, RecipeContent.MAX_CHANCE);
        assertEquals(ContentDomain.ofType(CirrusTypes.Contents.item), fallbackGold.contentDomain());

        InputContent compound = CompoundContent.fromContents(
            List.of(ironItem, swordPred, fallbackGold),
            1L,
            RecipeContent.MAX_CHANCE
        );
        assertFalse(compound.isEnumerable());
        assertEquals(
            ContentDomain.ofType(CirrusTypes.Contents.item),
            compound.contentDomain(),
            "Union of item-typed children with wildcard item predicate narrows to item-only domain (excludes fluids)"
        );
        assertFalse(compound.contentDomain().mayContain(CirrusTypes.Contents.fluidStack.contentType(), Fluids.WATER));

        // Simple seed harvesting recurses into CompoundContent without touching non-enumerable siblings.
        List<ContentStack<?, ?>> seeds = new ArrayList<>();
        CirrusContentBridge.collectConcreteInputStacks(compound, seeds::add);
        assertEquals(1, seeds.size(), "Must harvest concrete simple seed from CompoundContent");
        assertEquals(Items.IRON_INGOT, seeds.get(0).content());

        ConcreteStackIndex index = ConcreteStackIndex.builder()
                .add(ContentStack.fromStack(new ItemStack(Items.IRON_INGOT)))
                .add(ContentStack.fromStack(unbreakableSword))
                .add(ContentStack.fromStack(namedGold))
                .add(ContentStack.fromStack(new ItemStack(Items.COBBLESTONE)))
                .build();

        List<ComponentStackKey> compoundMatches = index.findSatisfying(compound);
        assertEquals(3, compoundMatches.size(), "CompoundContent must match all 3 valid concrete stacks and reject cobblestone");

        // 3. IntersectionContent(swordPred ∩ unbounded customName) tightens domain to DIAMOND_SWORD!
        ICustomIngredient anyNamed = new ICustomIngredient() {
            @Override
            public boolean test(ItemStack stack) {
                return stack.has(DataComponents.CUSTOM_NAME);
            }

            @Override
            public Stream<ItemStack> getItems() {
                return Stream.empty();
            }

            @Override
            public boolean isSimple() {
                return false;
            }

            @Override
            public IngredientType<?> getType() {
                throw new UnsupportedOperationException("Test stub");
            }
        };
        InputContent namedUnbreakableSword = IntersectionContent.fromContents(
            List.of(swordPred, FallbackComplexContent.from(anyNamed, 1L, RecipeContent.MAX_CHANCE)),
            1L,
            RecipeContent.MAX_CHANCE
        );
        ContentDomain narrowed = namedUnbreakableSword.contentDomain();
        assertFalse(narrowed.isUnbounded(), "Intersection with narrowed child must tighten domain");
        assertTrue(narrowed.mayContain(CirrusTypes.Contents.itemStack.contentType(), Items.DIAMOND_SWORD));
        assertFalse(narrowed.mayContain(CirrusTypes.Contents.itemStack.contentType(), Items.GOLD_INGOT));

        ItemStack namedSword = unbreakableSword.copy();
        namedSword.set(DataComponents.CUSTOM_NAME, Component.literal("Dawnbreaker"));
        ComponentStackKey namedSwordKey = ComponentStackKey.fromItemStack(namedSword).orElseThrow();
        ComponentStackKey unbreakableSwordKey = ComponentStackKey.fromItemStack(unbreakableSword).orElseThrow();
        index.addIncremental(ContentStack.fromStack(namedSword));
        List<ComponentStackKey> interMatches = index.findSatisfying(namedUnbreakableSword);
        assertEquals(List.of(namedSwordKey), interMatches);

        // 4. DifferenceComponent(swordPred \ anyNamed) must exclude namedSword and keep unnamed unbreakableSword.
        InputContent unnamedUnbreakableSword = DifferenceComponent.from(
            swordPred,
            FallbackComplexContent.from(anyNamed, 1L, RecipeContent.MAX_CHANCE),
            1L,
            RecipeContent.MAX_CHANCE
        );
        List<ComponentStackKey> diffMatches = index.findSatisfying(unnamedUnbreakableSword);
        assertEquals(List.of(unbreakableSwordKey), diffMatches);
    }

    @Test
    void simpleSeededFixedPointPropagatesMultiHopAndBlocksDeadRecipePollution(MinecraftServer server) {
        // Seed U0 contains ONLY unbreakable iron sword (produced by some simple recipe).
        ItemStack stage1Sword = new ItemStack(Items.IRON_SWORD);
        stage1Sword.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        ItemStack stage2Sword = new ItemStack(Items.DIAMOND_SWORD);
        stage2Sword.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        ItemStack stage3Relic = new ItemStack(Items.NETHERITE_SWORD);
        stage3Relic.set(DataComponents.UNBREAKABLE, new Unbreakable(true));

        // Dead recipe requires an unobtainable renamed emerald that NEVER exists in U0.
        ItemStack unreachableEmerald = new ItemStack(Items.EMERALD);
        unreachableEmerald.set(DataComponents.CUSTOM_NAME, Component.literal("Unreachable"));
        ItemStack phantomGoldSword = new ItemStack(Items.GOLDEN_SWORD);
        phantomGoldSword.set(DataComponents.UNBREAKABLE, new Unbreakable(true));

        InputContent needStage1 = dataComponentContent(false, stage1Sword);
        InputContent needStage2 = dataComponentContent(false, stage2Sword);
        InputContent needDead = dataComponentContent(true, unreachableEmerald);
        InputContent needPhantom = dataComponentContent(false, phantomGoldSword);

        ConcreteStackIndex universe = ConcreteStackIndex.builder()
                .add(ContentStack.fromStack(stage1Sword))
                .build();

        // Deliberately put hop2 BEFORE hop1 to prove order-independent fixed-point propagation.
        List<PredicateUniversePropagator.DeferredEntry<String>> deferred = List.of(
            new PredicateUniversePropagator.DeferredEntry<>(
                "hop2",
                List.of(needStage2),
                List.of(ContentStack.fromStack(stage3Relic))
            ),
            new PredicateUniversePropagator.DeferredEntry<>(
                "hop1",
                List.of(needStage1),
                List.of(ContentStack.fromStack(stage2Sword))
            ),
            new PredicateUniversePropagator.DeferredEntry<>(
                "dead_producer",
                List.of(needDead),
                List.of(ContentStack.fromStack(phantomGoldSword))
            ),
            new PredicateUniversePropagator.DeferredEntry<>(
                "dead_consumer",
                List.of(needPhantom),
                List.of(ContentStack.fromStack(new ItemStack(Items.NETHER_STAR)))
            )
        );

        PredicateUniversePropagator.PropagationStats stats = PredicateUniversePropagator.propagate(universe, deferred);
        assertEquals(2, stats.activatedCount(), "Only hop1 and hop2 should activate");
        assertTrue(stats.waves() >= 2, "hop2 must wake in a subsequent wave after hop1 releases stage2Sword");

        // Multi-hop propagated outputs are in U*:
        assertFalse(universe.findSatisfying(needStage2).isEmpty(), "hop1 output must enter U*");
        assertEquals(
            1,
            universe.findSatisfying(dataComponentContent(false, stage3Relic)).size(),
            "hop2 output must enter U*"
        );

        // Dead complex recipe outputs MUST NOT pollute U*:
        assertTrue(universe.findSatisfying(needPhantom).isEmpty(), "Dead complex producer must not leak phantom output into U*");
        assertTrue(
            universe.findSatisfying(InputContent.fromItemStack(new ItemStack(Items.NETHER_STAR))).isEmpty(),
            "Downstream consumer of dead recipe must remain unactivated"
        );
    }

    @Test
    void plannerSolvesMultiHopLiveInventoryComplexChain(MinecraftServer server) {
        PlanningTraceRecorder.setMode(PlanningTraceRecorder.Mode.off);

        // Two chained complex recipes, BOTH having 0 static candidates in the catalog:
        //   R1: [non-strict unbreakable IRON_SWORD] -> unbreakable DIAMOND_SWORD (with custom glint)
        //   R2: [non-strict unbreakable DIAMOND_SWORD] -> NETHER_STAR
        // Player only holds a renamed unbreakable IRON_SWORD in live inventory!
        ItemStack ironReq = new ItemStack(Items.IRON_SWORD);
        ironReq.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        InputContent ironPred = dataComponentContent(false, ironReq);

        ItemStack midSword = new ItemStack(Items.DIAMOND_SWORD);
        midSword.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        midSword.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        ComponentStackKey midKey = ComponentStackKey.fromItemStack(midSword).orElseThrow();

        ItemStack diamondReq = new ItemStack(Items.DIAMOND_SWORD);
        diamondReq.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        InputContent diamondPred = dataComponentContent(false, diamondReq);

        RawIngredientSlot slot1 = CirrusContentBridge.mapInput(ironPred, 0, ConcreteStackIndex.empty).slot();
        RawIngredientSlot slot2 = CirrusContentBridge.mapInput(diamondPred, 0, ConcreteStackIndex.empty).slot();
        assertNotNull(slot1);
        assertNotNull(slot2);
        assertTrue(slot1.candidates().isEmpty() && slot1.predicate().isPresent());
        assertTrue(slot2.candidates().isEmpty() && slot2.predicate().isPresent());

        ComponentStackKey starKey = ComponentStackKey.ofItem(Items.NETHER_STAR);
        RawRecipeRecord r1 = new RawRecipeRecord(
            Namespace.of("minecraft", "crafting"),
            "vanilla",
            Optional.of(ResourceLocation.fromNamespaceAndPath("test", "upgrade_iron_to_diamond")),
            List.of(MachineEntry.fromItemStack(new ItemStack(Items.CRAFTING_TABLE))),
            List.of(slot1),
            List.of(new RawOutputSlot(midKey, 1L)),
            Map.of(),
            1L
        );
        RawRecipeRecord r2 = new RawRecipeRecord(
            Namespace.of("minecraft", "crafting"),
            "vanilla",
            Optional.of(ResourceLocation.fromNamespaceAndPath("test", "forge_star_from_diamond")),
            List.of(MachineEntry.fromItemStack(new ItemStack(Items.CRAFTING_TABLE))),
            List.of(slot2),
            List.of(new RawOutputSlot(starKey, 1L)),
            Map.of(),
            1L
        );

        CompiledRecipeGraph graph = PurifiedCompiledGraphView.fromCatalog(
            new RawRecipeCatalogSnapshot(1L, List.of(r1, r2)),
            DefaultSystemAdmissionPolicy.defaults()
        );
        assertEquals(2, graph.stats().compiledRecipes());

        CirrusPlanningService service = CirrusPlanningService.fromCompiledGraph(graph, null, null, null);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(Map.of(), Set.of(), Set.of(), Set.of(), List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, null, true);
        PlanningProfile profile = PlanningProfile.defaultBalanced();
        PlanningBudget budget = new PlanningBudget(
            Duration.ofSeconds(2),
            Duration.ofSeconds(5),
            2000,
            4000,
            2,
            2,
            false,
            false
        );

        // Player holds a renamed unbreakable IRON_SWORD (never seen in catalog):
        // ConeExtractor must propagate R1 -> midKey -> R2 -> starKey!
        ItemStack playerIron = ironReq.copy();
        playerIron.set(DataComponents.CUSTOM_NAME, Component.literal("Heirloom Blade"));
        ComponentStackKey playerIronKey = ComponentStackKey.fromItemStack(playerIron).orElseThrow();

        FacilitySnapshot ownedTable = new FacilitySnapshot(
            List.of(
                new OwnedMachineGroup(
                    MachineEntry.fromItemStack(new ItemStack(Items.CRAFTING_TABLE)),
                    MachineCapabilityGroups.capabilityOf(Namespace.of("minecraft", "crafting")),
                    1,
                    1.0,
                    true
                )
            ),
            List.of(),
            List.of(),
            Set.of()
        );
        PlanningContext ctx = new PlanningContext(
            new InventorySnapshot(new StockLedger(Map.of(playerIronKey, 1L)), StockLedger.empty),
            ownedTable,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault
        );
        PlanningResult res = service.planOnce(
            new PlanningRequest(List.of(new TargetDemand(starKey, 1L)), ctx, profile, budget)
        );
        assertEquals(PlanningStatus.feasible, res.status(), "2-hop live-inventory complex chain must solve");
        ProductionPlan plan = res.paretoPlans().get(0);
        assertTrue(plan.certificate().valid(), "2-hop dynamic predicate plan must pass verifier");
        List<CraftStep> steps = plan.steps().stream()
                .filter(CraftStep.class::isInstance)
                .map(CraftStep.class::cast)
                .toList();
        assertEquals(2, steps.size(), "Must execute both R1 and R2");
    }
}
