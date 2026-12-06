package dev.vfyjxf.cirrus.production.session;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.belief.ScanCandidateBatch;
import dev.vfyjxf.cirrus.production.belief.ScanObservation;
import dev.vfyjxf.cirrus.production.belief.ScanSourceKind;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.universe.MetadataAvailability;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceKind;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionSessionTest {

    private static ComponentStackKey item(String id) {
        return OfflineContentTypes.item(ResourceLocation.parse(id));
    }

    private static void addRecipe(
        RecipeUniverse.Builder ub,
        Namespace sys,
        String id,
        @Nullable ComponentStackKey machine,
        boolean handCraftable,
        ComponentStackKey in,
        long inAmt,
        ComponentStackKey out,
        long outAmt,
        long ticks
    ) {
        int inRes = ub.internResource(in);
        int outRes = ub.internResource(out);
        int pool = ub.internSingletonPool(inRes);
        List<MachineEntry> machines = machine == null
                ? List.of()
                : List.of(OfflineContentTypes.machine(Objects.requireNonNull(machine.location())));
        ub.addRecipe(
            sys,
            Optional.of(ResourceLocation.parse(id)),
            new MachineCapabilityId(sys),
            machines,
            handCraftable,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            Set.of(),
            false,
            List.of(new ConsumedInputSlot(pool, inAmt, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(),
            List.of(new ProducedOutputSlot(outRes, outAmt, 1.0f)),
            ticks,
            0L
        );
    }

    @Test
    void interactiveBlockerResolutionScanConfirmUndoAndAnalyticsExport() {
        ComponentStackKey rawA = item("testmod:cyc_a");
        ComponentStackKey rawB = item("testmod:cyc_b");
        ComponentStackKey ingot = item("testmod:alloy");
        ComponentStackKey smelter = item("testmod:smelter");
        ComponentStackKey brick = item("testmod:brick");

        RecipeUniverse.Builder ub = RecipeUniverse.builder(1L)
                .worldTruth(
                    WorldTruthSnapshot.builder()
                            .worldSource(brick, WorldSourceKind.blockDrop, 1.0, false)
                            .build()
                )
                .metadataAvailability(MetadataAvailability.fullRuntime);
        // Unreachable 2-node source cycle: cyc_a <-> cyc_b
        addRecipe(ub, Namespace.ofMc("crafting"), "testmod:a_to_b", null, true, rawA, 1L, rawB, 1L, 0L);
        addRecipe(ub, Namespace.ofMc("crafting"), "testmod:b_to_a", null, true, rawB, 1L, rawA, 1L, 0L);
        // Smelter buildable from brick, smelts cyc_a -> alloy.
        addRecipe(ub, Namespace.ofMc("crafting"), "testmod:craft_smelter", null, true, brick, 4L, smelter, 1L, 0L);
        addRecipe(
            ub,
            OfflineContentTypes.parseNamespace("testmod:smelting"),
            "testmod:smelt_alloy",
            smelter,
            false,
            rawA,
            1L,
            ingot,
            1L,
            40L
        );

        AnalyzedProductionModel model = AnalyzedProductionModel.analyze(ub.build());
        ProductionSession session = new ProductionSession(model);

        // 1. Initial solve surfaces the minimal unreachable source SCC blocker.
        MaterializedProductionPlan initial = session.solve(ProductionQuery.transientCraft(ingot, 4L));
        assertTrue(initial.isFeasible());
        assertFalse(initial.blockerDecisions().isEmpty());
        assertEquals(1, initial.newFacilitiesToBuild().size());

        // 2. Apply one-click blocker decision ("Mark world-obtainable") -> blockers drop to 0!
        List<DecisionAction> actions = session.blockerActions();
        assertFalse(actions.isEmpty());
        MaterializedProductionPlan resolved = session.applyAction(actions.getFirst());
        assertNotNull(resolved);
        assertTrue(resolved.blockerDecisions().isEmpty());
        assertTrue(resolved.conservationAudit().transientExactConserved());

        // 3. Scan nearby smelter block -> confirm -> newFacilitiesToBuild drops from 1 to 0!
        ScanCandidateBatch batch = session.scanObservations(
            List.of(new ScanObservation(smelter, 1L, ScanSourceKind.nearbyBlocks, "Nearby (8m)"))
        );
        assertEquals(1, batch.facilityCandidateCount());
        int applied = session.applyScanSelection(batch.defaultSelectedIds());
        assertEquals(1, applied);
        MaterializedProductionPlan afterScan = Objects.requireNonNull(session.latestPlan());
        assertTrue(afterScan.newFacilitiesToBuild().isEmpty());

        // 4. Multi-entry analytics hub & JSON export work cleanly.
        assertEquals(2, session.beliefLedger().totalEntryCount());
        assertNotNull(session.latestPlanTelemetry());
        String json = session.exportAnalyticsJson();
        assertTrue(json.contains("\"packAudit\""));
        assertTrue(json.contains("\"beliefLedger\""));
        assertTrue(json.contains("\"planTelemetry\""));

        // 5. Undo reverts the scan confirmation and restores building the smelter.
        assertTrue(session.canUndo());
        assertTrue(session.undoLastBeliefChange());
        assertEquals(1, session.beliefLedger().totalEntryCount());
        assertEquals(1, Objects.requireNonNull(session.latestPlan()).newFacilitiesToBuild().size());
    }
}
