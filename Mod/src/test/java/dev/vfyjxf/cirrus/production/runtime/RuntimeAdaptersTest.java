package dev.vfyjxf.cirrus.production.runtime;

import com.google.gson.JsonPrimitive;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.PlanMaterializer;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.UnifiedProductionSolver;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeAdaptersTest {

    private static ComponentStackKey item(String id) {
        return OfflineContentTypes.item(ResourceLocation.parse(id));
    }

    @Test
    void adaptsRawCatalogPreservingContainerReturnsAndMetadataAvailability() {
        ComponentStackKey waterBucket = item("testmod:water_bucket");
        ComponentStackKey emptyBucket = item("testmod:empty_bucket");
        ComponentStackKey flour = item("testmod:flour");
        ComponentStackKey dough = item("testmod:dough");
        ComponentStackKey press = item("testmod:press");

        RawRecipeRecord doughCraft = new RawRecipeRecord(
            Namespace.ofMc("crafting"),
            "vanilla",
            Optional.of(ResourceLocation.parse("testmod:make_dough")),
            List.of(),
            List.of(
                new RawIngredientSlot(Optional.empty(), List.of(waterBucket), 1L, SlotMatchMode.identity),
                new RawIngredientSlot(Optional.empty(), List.of(flour), 2L, SlotMatchMode.identity)
            ),
            List.of(new RawOutputSlot(dough, 2L, 1.0f)),
            Map.of()
        );

        RawRecipeRecord timedPress = new RawRecipeRecord(
            OfflineContentTypes.parseNamespace("testmod:pressing"),
            "machine",
            Optional.of(ResourceLocation.parse("testmod:press_dough")),
            List.of(OfflineContentTypes.machine(ResourceLocation.parse("testmod:press"))),
            List.of(new RawIngredientSlot(Optional.empty(), List.of(dough), 1L, SlotMatchMode.identity)),
            List.of(new RawOutputSlot(flour, 1L, 0.5f)),
            Map.of(
                OfflineContentTypes.parseNamespace("cirrus:time"), 80.0,
                OfflineContentTypes.parseNamespace("cirrus:energy"), 1200.0
            )
        );

        RawRecipeCatalogSnapshot rawSnap = new RawRecipeCatalogSnapshot(7L, List.of(doughCraft, timedPress));
        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(flour, WorldSourceKind.blockDrop, 1.0, false)
                .build();

        RuntimeUniverseAdapter adapter = new RuntimeUniverseAdapter(
            key -> key.equals(waterBucket) ? Optional.of(emptyBucket) : Optional.empty()
        );
        RecipeUniverse universe = adapter.adapt(rawSnap, truth);

        assertEquals(7L, universe.catalogVersion());
        assertEquals(2, universe.recipeCount());
        assertTrue(universe.metadataAvailability().hasWorldTruth());
        assertTrue(universe.metadataAvailability().hasDurations());
        assertTrue(universe.metadataAvailability().hasEnergy());
        assertTrue(universe.metadataAvailability().hasChances());
        assertTrue(universe.metadataAvailability().hasExplicitContainerReturns());

        // Verify crafting remainder (emptyBucket) was recorded as an explicit ContainerReturnSlot!
        var firstRec = universe.recipeOf(0);
        assertEquals(1, firstRec.containerReturns().size());
        assertEquals(emptyBucket, universe.resourceOf(firstRec.containerReturns().getFirst().resourceId()));
        assertEquals(1L, firstRec.containerReturns().getFirst().amount());

        // Verify duration & energy on second recipe.
        var secondRec = universe.recipeOf(1);
        assertEquals(80L, secondRec.durationTicks());
        assertEquals(1200L, secondRec.energyFe());
        assertFalse(secondRec.handCraftable());

        // Verify full Phase 1 analysis runs cleanly on adapted universe.
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(universe);
        assertEquals(2, model.quotientGraph().recipeCount());
        assertTrue(universe.resourceIdOf(press) >= 0 || universe.resourceIdOf(dough) >= 0);
    }

    @Test
    void splitsOneOfNSelectorRecipesIntoSingleOutputChoicesWhilePreservingTrueMultiOutput() {
        ComponentStackKey stoneA = item("testmod:stone_a");
        ComponentStackKey stoneB = item("testmod:stone_b");
        ComponentStackKey stoneC = item("testmod:stone_c");
        ComponentStackKey stoneD = item("testmod:stone_d");

        // 1. Self-pool 1-of-N selector (Chipped / Chisel workbench style):
        //    input pool = {stoneA, stoneB, stoneC, stoneD} (x1), outputs = 4 separate OUTPUT slots (all x1, chance 1.0).
        RawRecipeRecord chiselGrid = new RawRecipeRecord(
            OfflineContentTypes.parseNamespace("testmod:chisel_bench"),
            "jei",
            Optional.of(ResourceLocation.parse("testmod:chisel_stone")),
            List.of(),
            List.of(
                new RawIngredientSlot(
                    Optional.empty(),
                    List.of(stoneA, stoneB, stoneC, stoneD),
                    1L,
                    SlotMatchMode.identity
                )
            ),
            List.of(
                new RawOutputSlot(stoneA, 1L, 1.0f),
                new RawOutputSlot(stoneB, 1L, 1.0f),
                new RawOutputSlot(stoneC, 1L, 1.0f),
                new RawOutputSlot(stoneD, 1L, 1.0f)
            ),
            Map.of(),
            0L,
            Set.of(),
            Set.of(),
            RecipeEvidenceTier.tierC,
            0.70,
            Optional.empty(),
            false
        );

        // 2. Same-item NBT/component variant selector (e.g. dyed/upgraded backpack showcase):
        ComponentStackKey basePack = item("testmod:pack");
        ComponentStackKey redPack = OfflineContentTypes.withComponents(
            OfflineContentTypes.itemContentType,
            "testmod:pack",
            new JsonPrimitive("color=red")
        );
        ComponentStackKey bluePack = OfflineContentTypes.withComponents(
            OfflineContentTypes.itemContentType,
            "testmod:pack",
            new JsonPrimitive("color=blue")
        );
        ComponentStackKey dye = item("testmod:dye");
        RawRecipeRecord packVariantShowcase = new RawRecipeRecord(
            OfflineContentTypes.parseNamespace("testmod:dye_bench"),
            "jei",
            Optional.of(ResourceLocation.parse("testmod:dye_pack")),
            List.of(),
            List.of(
                new RawIngredientSlot(Optional.empty(), List.of(basePack), 1L, SlotMatchMode.identity),
                new RawIngredientSlot(Optional.empty(), List.of(dye), 1L, SlotMatchMode.identity)
            ),
            List.of(
                new RawOutputSlot(redPack, 1L, 1.0f),
                new RawOutputSlot(bluePack, 1L, 1.0f)
            ),
            Map.of(),
            0L,
            Set.of(),
            Set.of(),
            RecipeEvidenceTier.tierC,
            0.70,
            Optional.empty(),
            false
        );

        // 3. Genuine simultaneous multi-output (Tier A disassembly: 1 cell -> 1 housing + 1 core): MUST NOT split!
        ComponentStackKey cell = item("testmod:cell");
        ComponentStackKey housing = item("testmod:housing");
        ComponentStackKey core = item("testmod:core");
        RawRecipeRecord realMultiOutput = new RawRecipeRecord(
            OfflineContentTypes.parseNamespace("testmod:disassemble"),
            "mod_native",
            Optional.of(ResourceLocation.parse("testmod:split_cell")),
            List.of(),
            List.of(new RawIngredientSlot(Optional.empty(), List.of(cell), 1L, SlotMatchMode.identity)),
            List.of(
                new RawOutputSlot(housing, 1L, 1.0f),
                new RawOutputSlot(core, 1L, 1.0f)
            ),
            Map.of(),
            0L,
            Set.of(),
            Set.of(),
            RecipeEvidenceTier.tierA,
            1.0,
            Optional.empty(),
            false
        );

        RawRecipeCatalogSnapshot snap = new RawRecipeCatalogSnapshot(
            1L,
            List.of(chiselGrid, packVariantShowcase, realMultiOutput)
        );
        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(stoneA, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(basePack, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(dye, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(cell, WorldSourceKind.blockDrop, 1.0, false)
                .build();

        RecipeUniverse universe = new RuntimeUniverseAdapter(k -> Optional.empty()).adapt(snap, truth, true);
        // 4 split chisel choices + 2 split backpack variants + 1 intact multi-output disassembly = 7 recipes!
        assertEquals(7, universe.recipeCount());
        long multiOutCount = universe.recipes().stream().filter(r -> r.outputs().size() > 1).count();
        assertEquals(1L, multiOutCount, "Only the genuine Tier A disassembly must remain multi-output");

        // Solving for 4x stoneB must consume 4x stoneA (1:1 conservation, zero 4x mass duplication!).
        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(universe);
        UnifiedProductionSolver solver = new UnifiedProductionSolver();
        ProductionQuery query = ProductionQuery.transientCraft(stoneB, 4L);
        SolvedFlowResult flow = solver.solve(model, ProductionBeliefSnapshot.empty(), query, new PureJavaMipBackend());
        MaterializedProductionPlan plan = new PlanMaterializer().materialize(
            model, ProductionBeliefSnapshot.empty(), query, flow
        );
        assertTrue(plan.isFeasible());
        assertTrue(plan.conservationAudit().transientExactConserved());
        assertEquals(4L, plan.worldResourcesAcquired().getOrDefault(stoneA, 0L));
    }

    @Test
    void marksCrossModJeiInfoShowcaseAsDisplayOnlyInsteadOfSplittingIntoFakeRecipes() {
        ComponentStackKey connector = item("pipe_connector:pipe_connector");
        ComponentStackKey cableA = item("moda:superconductor_cable");
        ComponentStackKey pipeB = item("modb:universal_cable");
        ComponentStackKey tubeC = item("modc:item_pipe");
        ComponentStackKey conduitD = item("modd:energy_conduit");
        ComponentStackKey rawMetal = item("moda:raw_metal");

        // Tier-C JEI compatibility info showcase (e.g. pipe_connector/supported_pipes):
        // 1x connector -> 4 pipes from 4 different mod namespaces. MUST be displayOnly, NOT split!
        RawRecipeRecord supportedPipesShowcase = new RawRecipeRecord(
            OfflineContentTypes.parseNamespace("pipe_connector:supported_pipes"),
            "jei",
            Optional.of(ResourceLocation.parse("pipe_connector:supported_pipes_info")),
            List.of(),
            List.of(new RawIngredientSlot(Optional.empty(), List.of(connector), 1L, SlotMatchMode.identity)),
            List.of(
                new RawOutputSlot(cableA, 1L, 1.0f),
                new RawOutputSlot(pipeB, 1L, 1.0f),
                new RawOutputSlot(tubeC, 1L, 1.0f),
                new RawOutputSlot(conduitD, 1L, 1.0f)
            ),
            Map.of(),
            0L,
            Set.of(),
            Set.of(),
            RecipeEvidenceTier.tierC,
            0.70,
            Optional.empty(),
            false
        );

        // Genuine Tier-A recipe to craft cableA from 4x rawMetal.
        RawRecipeRecord realCableCraft = new RawRecipeRecord(
            Namespace.ofMc("crafting"),
            "vanilla",
            Optional.of(ResourceLocation.parse("moda:craft_cable")),
            List.of(),
            List.of(new RawIngredientSlot(Optional.empty(), List.of(rawMetal), 4L, SlotMatchMode.identity)),
            List.of(new RawOutputSlot(cableA, 1L, 1.0f)),
            Map.of(),
            0L,
            Set.of(),
            Set.of(),
            RecipeEvidenceTier.tierA,
            1.0,
            Optional.empty(),
            false
        );

        RawRecipeCatalogSnapshot snap = new RawRecipeCatalogSnapshot(
            1L,
            List.of(supportedPipesShowcase, realCableCraft)
        );
        WorldTruthSnapshot truth = WorldTruthSnapshot.builder()
                .worldSource(connector, WorldSourceKind.blockDrop, 1.0, false)
                .worldSource(rawMetal, WorldSourceKind.blockDrop, 1.0, false)
                .build();

        RecipeUniverse universe = new RuntimeUniverseAdapter(k -> Optional.empty()).adapt(snap, truth, true);
        // Must NOT split the 4-output cross-mod JEI info showcase into 4 craftable recipes!
        assertEquals(2, universe.recipeCount(), "Cross-mod JEI info showcase must stay intact and not split");
        assertEquals(RecipeOriginKind.displayOnly, universe.recipeOf(0).originKind(), "Cross-mod JEI info showcase must be flagged displayOnly");
        assertEquals(RecipeOriginKind.standard, universe.recipeOf(1).originKind(), "Real crafting recipe must stay craftable");

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(universe);
        UnifiedProductionSolver solver = new UnifiedProductionSolver();
        ProductionQuery query = ProductionQuery.transientCraft(cableA, 2L);
        SolvedFlowResult flow = solver.solve(model, ProductionBeliefSnapshot.empty(), query, new PureJavaMipBackend());
        MaterializedProductionPlan plan = new PlanMaterializer().materialize(
            model, ProductionBeliefSnapshot.empty(), query, flow
        );
        assertTrue(plan.isFeasible());
        assertEquals(8L, plan.worldResourcesAcquired().getOrDefault(rawMetal, 0L), "Must craft cableA from real rawMetal");
        assertEquals(0L, plan.worldResourcesAcquired().getOrDefault(connector, 0L), "Must never route via JEI info showcase");
    }
}
