package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultRecipeGraphCompiler;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cirrus.planning.normalize.JeiRecipeNormalizer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards {@link DefaultAcquisitionOracle} closed source-SCC classification against two real
 * ATM 10 Lite regressions:
 * <ol>
 *   <li>A downstream craftable product participating in a reversible packing pair
 *       ({@code atm_star <-> atm_star_block}) must never be misclassified as a gatherable
 *       {@code sourcePackingLeaf} when an upstream ingredient of its crafting recipe is
 *       unreachable or unresolved.</li>
 *   <li>A resource present in {@code unresolvedOutputs} that also has a valid compiled recipe
 *       with reachable inputs must still become reachable via Horn-SAT.</li>
 * </ol>
 */
class SourcePackingSccRegressionTest {

    @Test
    void downstreamCraftablePackingPairIsNeverAdmittedAsSourcePackingLeaf() {
        ComponentStackKey iron = OfflineContentTypes.item("minecraft:iron_ingot");
        ComponentStackKey brokenUpstream = OfflineContentTypes.item("extendedcrafting:ultimate_singularity");
        ComponentStackKey atmStar = OfflineContentTypes.item("allthetweaks:atm_star");
        ComponentStackKey atmStarBlock = OfflineContentTypes.item("allthetweaks:atm_star_block");
        ComponentStackKey piglichHeart = OfflineContentTypes.item("allthemodium:piglich_heart");
        ComponentStackKey piglichHeartBlock = OfflineContentTypes.item("allthemodium:piglich_heart_block");

        List<RawRecipeRecord> records = List.of(
            PlanningTestSupport.rec(
                "extendedcrafting:ultimate_crafting",
                "allthemods:allthetweaks/extended_atm_star",
                List.of("extendedcrafting:ultimate_table"),
                List.of(PlanningTestSupport.slot(iron, 4L), PlanningTestSupport.slot(brokenUpstream, 1L)),
                List.of(PlanningTestSupport.out(atmStar, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "allthetweaks:atm_star_block",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(atmStar, 9L)),
                List.of(PlanningTestSupport.out(atmStarBlock, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "allthetweaks:atm_star_from_atmstar_block",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(atmStarBlock, 1L)),
                List.of(PlanningTestSupport.out(atmStar, 9L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "allthemodium:piglich_heart_block",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(piglichHeart, 9L)),
                List.of(PlanningTestSupport.out(piglichHeartBlock, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "allthemodium:piglich_heart_from_block",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(piglichHeartBlock, 1L)),
                List.of(PlanningTestSupport.out(piglichHeart, 9L))
            )
        );

        JeiRecipeNormalizer.NormalizationResult normalized = JeiRecipeNormalizer.normalize(records, List.of(), List.of());
        RawRecipeCatalogSnapshot snapshot = new RawRecipeCatalogSnapshot(
            1L,
            normalized.normalizedRecords(),
            Set.of(brokenUpstream)
        );
        CompiledRecipeGraph graph = new DefaultRecipeGraphCompiler()
                .compile(snapshot, DefaultSystemAdmissionPolicy.defaults());

        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(Map.of(), Set.of(), Set.of(), Set.of(iron), List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, null, true);

        assertTrue(
            oracle.assess(atmStar, 1L, ProgressionState.overworldDefault).isEmpty(),
            "atm_star must NOT be directly gatherable via sourcePackingLeaves"
        );
        assertEquals("has_producer_not_base", oracle.diagnose(atmStar, 1L, ProgressionState.overworldDefault));
        assertTrue(
            oracle.assess(atmStarBlock, 1L, ProgressionState.overworldDefault).isEmpty(),
            "atm_star_block must NOT be directly gatherable via sourcePackingLeaves"
        );
        assertEquals("has_producer_not_base", oracle.diagnose(atmStarBlock, 1L, ProgressionState.overworldDefault));

        assertTrue(
            oracle.assess(piglichHeart, 1L, ProgressionState.overworldDefault).isPresent(),
            "genuine source packing leaf piglich_heart must remain acquirable"
        );
    }

    @Test
    void unresolvedOutputWithValidCompiledProducerStillPropagatesReachability() {
        ComponentStackKey iron = OfflineContentTypes.item("minecraft:iron_ingot");
        ComponentStackKey dualItem = OfflineContentTypes.item("example:dual_item");
        ComponentStackKey product = OfflineContentTypes.item("example:final_product");
        ComponentStackKey productBlock = OfflineContentTypes.item("example:final_product_block");

        List<RawRecipeRecord> records = List.of(
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "example:dual_item_valid",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(iron, 2L)),
                List.of(PlanningTestSupport.out(dualItem, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "example:final_product",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(dualItem, 1L)),
                List.of(PlanningTestSupport.out(product, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "example:final_product_block",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(product, 9L)),
                List.of(PlanningTestSupport.out(productBlock, 1L))
            ),
            PlanningTestSupport.rec(
                "minecraft:crafting",
                "example:final_product_from_block",
                List.of("minecraft:crafting_table"),
                List.of(PlanningTestSupport.slot(productBlock, 1L)),
                List.of(PlanningTestSupport.out(product, 9L))
            )
        );

        JeiRecipeNormalizer.NormalizationResult normalized = JeiRecipeNormalizer.normalize(records, List.of(), List.of());
        RawRecipeCatalogSnapshot snapshot = new RawRecipeCatalogSnapshot(
            1L,
            normalized.normalizedRecords(),
            Set.of(dualItem)
        );
        CompiledRecipeGraph graph = new DefaultRecipeGraphCompiler()
                .compile(snapshot, DefaultSystemAdmissionPolicy.defaults());

        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(Map.of(), Set.of(), Set.of(), Set.of(iron), List.of());
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, null, true);

        assertTrue(
            oracle.assess(product, 1L, ProgressionState.overworldDefault).isEmpty(),
            "product crafted from a reachable dualItem must remain craftable rather than falling back to leaf"
        );
    }
}
