package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionEstimate;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.ContextAttributeView;
import dev.vfyjxf.cirrus.api.planning.context.ContextKey;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPrompt;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.spi.AcquisitionEstimatorSpi;
import dev.vfyjxf.cirrus.api.planning.spi.BaseBoundaryProvider;
import dev.vfyjxf.cirrus.api.planning.spi.ContextContributor;
import dev.vfyjxf.cirrus.api.planning.spi.DecisionDetectorExtension;
import dev.vfyjxf.cirrus.api.planning.spi.PlanningTelemetrySink;
import dev.vfyjxf.cirrus.api.planning.spi.RecipeMetadataEnricher;
import dev.vfyjxf.cirrus.api.planning.spi.ScoringContributor;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.planning.telemetry.ExecutionFailureCategory;
import dev.vfyjxf.cirrus.api.planning.telemetry.PlanningTelemetryEvent;
import dev.vfyjxf.cirrus.api.recipe.execution.PauseReason;
import dev.vfyjxf.cirrus.api.recipe.execution.util.PauseReasonKey;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.planning.bridge.DefaultDomainProfileProvider;
import dev.vfyjxf.cirrus.planning.bridge.PlanningExtensionRegistry;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.core.learn.ExecutionFailureTracker;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedCompiledGraphView;
import dev.vfyjxf.cirrus.planning.normalize.GovernanceOverlayApplier;
import dev.vfyjxf.cirrus.planning.normalize.JeiNormalizationPatch;
import dev.vfyjxf.cirrus.planning.telemetry.ExecutionTelemetryBridge;
import dev.vfyjxf.cirrus.planning.telemetry.LocalAnalyticsAdvisor;
import dev.vfyjxf.cirrus.planning.telemetry.PlanningTelemetryBus;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.compile;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.item;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.machine;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.ns;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.out;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.rec;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.slot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers Layer 0 governance patching & enrichers, Layer 1 isomorphic mirror folding,
 * the telemetry bus/advisor/execution bridge, and all seven planning SPI extension points.
 */
class PlanningTelemetryAndExtensionTest {

    @Test
    void layer0GovernanceApplierPatchesRecordsAndFeedsLayer1Purification() {
        ComponentStackKey ore = item("test:ore");
        ComponentStackKey ingot = item("test:ingot");
        ComponentStackKey catalyst = item("test:press_mold");
        ComponentStackKey plate = item("test:plate");

        RawRecipeRecord nativeSmelt = new RawRecipeRecord(
            ns("minecraft:smelting"), "vanilla", Optional.of(ResourceLocation.parse("vanilla:smelt_ingot")),
            List.of(machine("minecraft:furnace")),
            List.of(slot(ore, 1)), List.of(out(ingot, 1)), Map.of(),
            1L, Set.of(RecipeSystemTags.vanilla), Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierA, 1.0, Optional.empty(), false
        );
        RawRecipeRecord jeiMirror = new RawRecipeRecord(
            ns("jei:category/minecraft/furnace"), "jei_fallback", Optional.empty(),
            List.of(machine("minecraft:furnace")),
            List.of(slot(ore, 1)), List.of(out(ingot, 1)), Map.of(),
            2L, Set.of(RecipeSystemTags.jeiFallback), Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierC, 1.0, Optional.empty(), false
        );
        RawRecipeRecord jeiMoldRecipe = new RawRecipeRecord(
            ns("jei:category/mod/inscriber"), "jei_fallback", Optional.of(ResourceLocation.parse("mod:press_plate")),
            List.of(),
            List.of(slot(catalyst, 1), slot(ingot, 1)), List.of(out(plate, 1)), Map.of(),
            3L, Set.of(RecipeSystemTags.jeiFallback), Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierC, 1.0, Optional.empty(), false
        );

        JeiNormalizationPatch patch = new JeiNormalizationPatch(
            "patch:inscriber_mold",
            Set.of(ns("jei:category/mod/inscriber")),
            "press_plate",
            Set.of(),
            List.of(machine("mod:inscriber")),
            Set.of(0),
            Set.of(),
            Set.of(),
            RecipeEvidenceTier.tierB,
            0.92
        );
        RecipeMetadataEnricher enricher = new RecipeMetadataEnricher() {
            @Override
            public String enricherId() {
                return "test:tag_enricher";
            }

            @Override
            public EnrichmentDelta enrich(RawRecipeRecord record) {
                if (record.systemId().equals(ns("jei:category/mod/inscriber"))) {
                    return new EnrichmentDelta(
                        Set.of(RecipeSystemTags.modNative),
                        Set.of(),
                        Set.of(),
                        null,
                        null
                    );
                }
                return EnrichmentDelta.none;
            }
        };

        List<RawRecipeRecord> governed = GovernanceOverlayApplier.apply(
            List.of(nativeSmelt, jeiMirror, jeiMoldRecipe),
            List.of(patch),
            List.of(enricher)
        );
        assertEquals(3, governed.size());

        RawRecipeRecord outPatched = governed.get(2);
        assertTrue(outPatched.machines().contains(machine("mod:inscriber")));
        assertTrue(outPatched.inputs().get(0).catalyst(), "Governance patch must promote slot 0 to catalyst");
        assertEquals(RecipeEvidenceTier.tierB, outPatched.evidenceTier());
        assertEquals(0.92, outPatched.structuralFidelity(), 1e-9);
        assertTrue(outPatched.systemTags().contains(RecipeSystemTags.modNative));

        PurifiedCompiledGraphView compiled = (PurifiedCompiledGraphView) compile(governed);
        var purified = compiled.purifiedGraph();
        int ingotId = purified.resourceIdOf(ingot);
        int[] ingotProducers = purified.mainPrimaryProducersOf(ingotId);
        assertEquals(
            1,
            ingotProducers.length,
            "Layer 1 R1 must merge isomorphic native + JEI mirror recipes into a single multi-branch primary recipe"
        );
        assertEquals(2, purified.mainRecipe(ingotProducers[0]).branches().size());
        assertEquals(1, compiled.producersOf(plate).size());

        Set<Namespace> t1 = CompiledRecipe.internSystemTags(Set.of(RecipeSystemTags.modNative, RecipeSystemTags.vanilla));
        Set<Namespace> t2 = CompiledRecipe.internSystemTags(Set.of(RecipeSystemTags.vanilla, RecipeSystemTags.modNative));
        assertTrue(t1 == t2);
    }

    @Test
    void telemetryBusLocalAnalyticsAndExecutionBridgeWorkEndToEnd() {
        LocalAnalyticsAdvisor advisor = new LocalAnalyticsAdvisor();
        List<PlanningTelemetryEvent> seen = new ArrayList<>();
        try (PlanningTelemetryBus bus = new PlanningTelemetryBus(true)) {
            bus.addSink(advisor);
            bus.addSink(new PlanningTelemetrySink() {
                @Override
                public String sinkId() {
                    return "test:capture";
                }

                @Override
                public void onEvent(PlanningTelemetryEvent event) {
                    seen.add(event);
                }
            });

            ComponentStackKey gear = item("test:gear");
            for (int i = 0; i < 4; i++) {
                bus.publish(
                    new PlanningTelemetryEvent.PlanInteractionEvent(
                        "pi-" + i, 1000L + i, "w1", "p1", gear, 8L, PlanningProfile.defaultPresetId,
                        "plan_a", List.of("plan_b"),
                        Map.of("sys:mod:press", 1.0), List.of(Map.of("sys:mod:cast", 1.0)),
                        1.0, List.of(1.0)
                    )
                );
            }
            bus.publish(
                new PlanningTelemetryEvent.CraftingExecutionEvent(
                    "ce-1", 2000L, "w1", "p1", "sem:press", ns("mod:press"), "c1", "v1", 4L, 2.5, true, ExecutionFailureCategory.other
                )
            );
            bus.publish(
                new PlanningTelemetryEvent.CraftingExecutionEvent(
                    "ce-2", 2001L, "w1", "p1", "sem:press", ns("mod:press"), "c1", "v1", 4L, 4.5, true, ExecutionFailureCategory.other
                )
            );
            bus.publish(
                new PlanningTelemetryEvent.CraftingExecutionEvent(
                    "ce-cancel", 2002L, "w1", "p1", "sem:press", ns("mod:press"), "c1", "v1", 0L, 0.0, false, ExecutionFailureCategory.userCancel
                )
            );

            assertEquals(7, seen.size());
            assertEquals(List.of(gear), advisor.suggestFrequentBaseCandidates(3L, 5));
            Double ema = advisor.calibratedSecondsPerBatchOrNull(ns("mod:press"));
            assertNotNull(ema);
            assertEquals(2.5 * 0.85 + 4.5 * 0.15, ema, 1e-9);
            assertEquals(
                0.0,
                advisor.failureTracker().currentFailureBurden(
                    new ExecutionFailureTracker.Key("sem:press", "c1", "v1"),
                    advisor.currentLogicTick()
                ),
                1e-12
            );
        }

        assertEquals(
            ExecutionFailureCategory.userCancel,
            ExecutionTelemetryBridge.classifyPauseReason(new PauseReason(new PauseReasonKey(Namespace.of("cirrus", "user_cancel")), null))
        );
        assertEquals(
            ExecutionFailureCategory.outOfStock,
            ExecutionTelemetryBridge.classifyPauseReason(new PauseReason(new PauseReasonKey(Namespace.of("cirrus", "stock_shortage")), null))
        );
        assertEquals(
            ExecutionFailureCategory.wrongBinding,
            ExecutionTelemetryBridge.classifyPauseReason(new PauseReason(new PauseReasonKey(Namespace.of("cirrus", "slot_mismatch")), null))
        );
        assertEquals(
            ExecutionFailureCategory.hiddenRequirement,
            ExecutionTelemetryBridge.classifyPauseReason(new PauseReason(new PauseReasonKey(Namespace.of("cirrus", "constraint_failed")), null))
        );
    }

    @Test
    void spiRegistryAndDomainProfileProviderAreComposableAndDeterministic() {
        ComponentStackKey ore = item("test:ore");
        ComponentStackKey gear = item("test:gear");
        CompiledRecipeGraph graph = compile(
            List.of(rec("minecraft:crafting", "test:gear", List.of("minecraft:crafting_table"), List.of(slot(ore, 1)), List.of(out(gear, 1))))
        );
        PlanningContext baseCtx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            new DefaultAcquisitionOracle(graph),
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault
        );

        PlanningExtensionRegistry reg = new PlanningExtensionRegistry();
        ContextKey<String> customKey = new ContextKey<>("test:tier", String.class);
        ContextContributor contributor = new ContextContributor() {
            @Override
            public String contributorId() {
                return "test:ctx";
            }

            @Override
            public void contribute(ContextAttributeView.Builder target, PlanningContext baseContext) {
                target.put(customKey, "lv");
            }
        };
        reg.registerContextContributor(contributor);
        reg.registerBaseBoundaryProvider(new BaseBoundaryProvider() {
            @Override
            public String providerId() {
                return "test:base";
            }

            @Override
            public BaseBoundarySnapshot provide(CompiledRecipeGraph graph, PlanningContext context) {
                return DefaultDomainProfileProvider.instance.provide(graph, context);
            }
        });
        reg.registerAcquisitionEstimator(new AcquisitionEstimatorSpi() {
            @Override
            public String estimatorId() {
                return "test:jer_stub";
            }

            @Override
            public int priority() {
                return 100;
            }

            @Override
            public Optional<AcquisitionEstimate> estimate(ComponentStackKey resource, long quantity, PlanningContext context) {
                return Optional.empty();
            }
        });
        reg.registerRecipeMetadataEnricher(new RecipeMetadataEnricher() {
            @Override
            public String enricherId() {
                return "test:enricher";
            }

            @Override
            public EnrichmentDelta enrich(RawRecipeRecord record) {
                return RecipeMetadataEnricher.EnrichmentDelta.none;
            }
        });
        ScoringContributor scoring = new ScoringContributor() {
            @Override
            public String contributorId() {
                return "test:scoring";
            }

            @Override
            public double recipeSoftBiasSeconds(CompiledRecipe recipe, PlanningContext context) {
                return 1.5;
            }

            @Override
            public double resourceSoftBiasSeconds(ComponentStackKey resource, PlanningContext context) {
                return 2.0;
            }
        };
        reg.registerScoringContributor(scoring);
        reg.registerDecisionDetector(new DecisionDetectorExtension() {
            @Override
            public String detectorId() {
                return "test:detector";
            }

            @Override
            public List<DecisionPrompt> detect(PlanningRequest request, List<ProductionPlan> plans, CompiledRecipeGraph graph) {
                return List.of();
            }
        });
        reg.registerTelemetrySink(new PlanningTelemetrySink() {
            @Override
            public String sinkId() {
                return "test:sink";
            }

            @Override
            public void onEvent(PlanningTelemetryEvent event) {}
        });

        assertEquals(1, reg.contextContributors().size());
        assertEquals(1, reg.baseProviders().size());
        assertEquals(1, reg.acquisitionEstimators().size());
        assertEquals(1, reg.recipeEnrichers().size());
        assertEquals(1, reg.scoringContributors().size());
        assertEquals(1, reg.decisionDetectors().size());
        assertEquals(1, reg.telemetrySinks().size());

        ContextAttributeView.Builder attributes = ContextAttributeView.builder();
        contributor.contribute(attributes, baseCtx);
        assertEquals(Optional.of("lv"), attributes.build().get(customKey));

        CompiledRecipe recipe = graph.producersOf(gear).get(0);
        assertEquals(1.5, scoring.recipeSoftBiasSeconds(recipe, baseCtx), 1e-12);
        assertEquals(2.0, scoring.resourceSoftBiasSeconds(ore, baseCtx), 1e-12);

        BaseBoundarySnapshot defaultMc = DefaultDomainProfileProvider.instance.provide(graph, baseCtx);
        assertTrue(defaultMc.isProtectedRare(ComponentStackKey.ofItem(Items.DIAMOND)));
        assertTrue(defaultMc.isCertifiedNatural(ComponentStackKey.ofItem(Items.COBBLESTONE)));
        assertFalse(defaultMc.pricePartialOrders().isEmpty());
        assertEquals(3, defaultMc.pricePartialOrders().size());
    }
}
