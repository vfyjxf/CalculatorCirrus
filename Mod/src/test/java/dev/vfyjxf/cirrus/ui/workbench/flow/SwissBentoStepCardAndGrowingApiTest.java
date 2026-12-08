package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.MachineRequirement;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.human.HumanFeedback;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.planning.service.PlanningDiagnostics;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionAttributes;
import dev.vfyjxf.cirrus.api.recipe.projection.ProjectionTags;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionResult;
import dev.vfyjxf.cirrus.api.recipe.projection.pipeline.ProjectionStage;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.api.ui.card.CardBodyLayoutProvider;
import dev.vfyjxf.cirrus.api.ui.card.CardExtensionTile;
import dev.vfyjxf.cirrus.api.ui.card.CardLodTier;
import dev.vfyjxf.cirrus.api.ui.card.CardSurfaceMode;
import dev.vfyjxf.cirrus.api.ui.card.IoTopologyMode;
import dev.vfyjxf.cirrus.api.ui.card.StepCardContext;
import dev.vfyjxf.cirrus.api.ui.card.StepCardPredicate;
import dev.vfyjxf.cirrus.api.ui.card.StepCardRegistry;
import dev.vfyjxf.cirrus.api.ui.card.SwissBentoBodyLayout;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotHost;
import dev.vfyjxf.cirrus.ui.workbench.copilot.StepInspectorWidget;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayout;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cirrus.ui.workbench.state.FlowViewMode;
import dev.vfyjxf.cirrus.ui.workbench.state.HistoryEntry;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchPhase;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.data.lang.LangEntry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SwissBentoStepCardAndGrowingApiTest {

    @Test
    void swissBentoClassifiesAllFiveTopologiesAndPreservesMultiColumnOutputScroll() {
        assertSame(IoTopologyMode.symmetricPair, SwissBentoBodyLayout.classifyTopology(1, 1));
        assertSame(IoTopologyMode.inputHeavyHero, SwissBentoBodyLayout.classifyTopology(9, 1));
        assertSame(IoTopologyMode.equalMultiOutput, SwissBentoBodyLayout.classifyTopology(4, 3));
        assertSame(IoTopologyMode.outputHeavySplit, SwissBentoBodyLayout.classifyTopology(2, 7));
        assertSame(IoTopologyMode.dualHeavyStacked, SwissBentoBodyLayout.classifyTopology(8, 6));

        // 2 -> 10 centrifuge recipe: output well must NEVER collapse to 1 column when scrollable!
        CompiledRecipe centrifuge = recipe("gtceu:centrifuge", "rare_earth", 2, 10, Map.of(Namespace.parse("cirrus:energy_fe"), 48000.0));
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(centrifuge);
        CraftStep step = craftStep("centrifuge", centrifuge, 2L, 24.0);
        ProductionPlan plan = SpatialDagFixtures.plan("multi-out", List.of(step), List.of());
        PlanDagLayoutResult layout = PlanDagLayout.compute(plan, null, graph, DagLayoutMode.horizontalLr, Set.of(), Map.of(), Set.of());
        DagNodeBox box = layout.nodes().get(0);

        StepNodeCardRenderer.StepVisuals vis = StepNodeCardRenderer.resolve(step, graph, null, false);
        StepCardContext ctx = StepNodeCardRenderer.buildCardContext(step, vis, graph, CardLodTier.standard, CardSurfaceMode.dagCardRail, true);
        SwissBentoCardGeometry.CraftLayout craftLayout = SwissBentoCardGeometry.computeCraftLayout(
            Math.round(box.x()),
            Math.round(box.y()),
            Math.round(box.width()),
            Math.round(box.height()),
            ctx,
            StepCardRegistry.instance().compose(ctx),
            null
        );

        assertSame(IoTopologyMode.outputHeavySplit, craftLayout.topology());
        assertTrue(craftLayout.outputCols() >= 3, "multi-output well must keep >=3 columns even with scrollbar, got " + craftLayout.outputCols());
        assertTrue(craftLayout.outputMaxScroll() > 0.0f, "10 outputs in 3x3 well should scroll cleanly");
        assertTrue(
            craftLayout.outputWellRect().width() > craftLayout.inputWellRect().width(),
            "output-heavy recipe must allocate wider well to outputs than inputs"
        );
        // Spine must flank ONLY upper Header+IO Body, never extending through ValueType band
        assertTrue(craftLayout.spineRect().maxY() <= craftLayout.valueBandRect().y() + 1.0f);
        assertEquals(
            craftLayout.cardW() - craftLayout.inset() * 2,
            Math.round(craftLayout.valueBandRect().width()),
            "ValueType band must span full card width"
        );
    }

    @Test
    void dualHeavyRecipeStacksFullWidthInputAndOutputWells() {
        CompiledRecipe dist = recipe("gtceu:distillation_tower", "cracked_oil", 8, 6, Map.of(Namespace.parse("cirrus:energy_fe"), 480000.0));
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(dist);
        CraftStep step = craftStep("dist", dist, 5L, 50.0);
        ProductionPlan plan = SpatialDagFixtures.plan("dual-heavy", List.of(step), List.of());
        PlanDagLayoutResult layout = PlanDagLayout.compute(plan, null, graph, DagLayoutMode.horizontalLr, Set.of(), Map.of(), Set.of());
        DagNodeBox box = layout.nodes().get(0);

        StepNodeCardRenderer.StepVisuals vis = StepNodeCardRenderer.resolve(step, graph, null, false);
        StepCardContext ctx = StepNodeCardRenderer.buildCardContext(step, vis, graph, CardLodTier.standard, CardSurfaceMode.dagCardRail, true);
        SwissBentoCardGeometry.CraftLayout craftLayout = SwissBentoCardGeometry.computeCraftLayout(
            Math.round(box.x()),
            Math.round(box.y()),
            Math.round(box.width()),
            Math.round(box.height()),
            ctx,
            StepCardRegistry.instance().compose(ctx),
            null
        );

        assertSame(IoTopologyMode.dualHeavyStacked, craftLayout.topology());
        assertTrue(craftLayout.inputWellRect().maxY() < craftLayout.outputWellRect().y(), "inputs must sit above outputs");
        assertTrue(craftLayout.inputCols() >= 4, "stacked inputs should keep >=4 columns");
        assertTrue(craftLayout.outputCols() >= 4, "stacked outputs should keep >=4 columns");
    }

    @Test
    void growingApiSupportsExternalExtensionsCustomBodyAndInspectorProjectionPipeline() {
        StepCardRegistry previous = StepCardRegistry.instance();
        AtomicBoolean actionClicked = new AtomicBoolean(false);
        StackKey coilItem = OfflineContentTypes.item("minecraft:blaze_rod");
        try {
            StepCardRegistry.Builder builder = StepCardRegistry.builder();
            StepCardRegistry.registerBuiltinDefaults(builder);
            builder.registerExtension(
                Namespace.of("testmod", "conditions"),
                50,
                StepCardPredicate.recipeSystemNamespace("gtceu"),
                (ctx, out) -> {
                    out.add(
                        CardExtensionTile.IconChipTile.of(
                            Namespace.of("testmod", "cleanroom"),
                            "C",
                            Component.literal("Cleanroom"),
                            Component.literal("Sterile"),
                            0xFF2DD4BF
                        )
                    );
                    out.add(
                        CardExtensionTile.ContentSlotTile.of(
                            Namespace.of("testmod", "coil"),
                            coilItem,
                            1L,
                            Component.literal("Nichrome"),
                            Component.literal("3600K"),
                            0xFFFA9D52
                        )
                    );
                    out.add(
                        new CardExtensionTile.TierStepperTile(
                            Namespace.of("testmod", "voltage"),
                            Component.literal("Voltage"),
                            Component.literal("4x OC"),
                            List.of("LV", "MV", "HV", "EV", "IV"),
                            3,
                            0xFFC084FC,
                            2,
                            null
                        )
                    );
                    out.add(
                        new CardExtensionTile.ActionTile(
                            Namespace.of("testmod", "encode"),
                            Component.literal("AE2 Pattern"),
                            Component.literal("Encode"),
                            0xFF56DB8B,
                            2,
                            () -> actionClicked.set(true)
                        )
                    );
                }
            );
            builder.registerBodyLayout(
                Namespace.of("testmod", "custom_3x3"),
                20,
                StepCardPredicate.recipeSystem(Namespace.of("testmod", "shaped3x3")),
                ctx -> new CardBodyLayoutProvider.BodyMetrics(150, 150, 68, IoTopologyMode.inputHeavyHero, 3, 1, 3, 1)
            );
            StepCardRegistry.attach(builder.build());

            CompiledRecipe gtRec = recipe("gtceu:large_chem", "pbi", 5, 3, Map.of(Namespace.parse("cirrus:energy_fe"), 192000.0));
            CompiledRecipe shapedRec = recipe("testmod:shaped3x3", "beacon", 2, 1, Map.of());
            CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(gtRec, shapedRec);
            CraftStep gtStep = craftStep("gt_step", gtRec, 3L, 36.0);
            CraftStep shapedStep = craftStep("shaped_step", shapedRec, 1L, 0.0);
            ProductionPlan plan = SpatialDagFixtures.plan("growing-api", List.of(gtStep, shapedStep), List.of());

            PlanDagLayoutResult layout = PlanDagLayout.compute(plan, null, graph, DagLayoutMode.horizontalLr, Set.of(), Map.of(), Set.of());
            DagNodeBox gtBox = layout.nodes().stream().filter(n -> "gt_step".equals(n.stepId())).findFirst().orElseThrow();
            DagNodeBox shapedBox = layout.nodes().stream().filter(n -> "shaped_step".equals(n.stepId())).findFirst().orElseThrow();

            // Custom body layout provider directly drives DAG node sizing!
            assertTrue(shapedBox.height() >= 84.0f, "custom 3x3 body layout height must propagate to PlanDagLayout");

            // Extension rail scrolling & hit-testing on the DAG card
            StepNodeCardRenderer.StepVisuals gtVis = StepNodeCardRenderer.resolve(gtStep, graph, null, false);
            StepNodeCardRenderer.CardScrollRegions regions = StepNodeCardRenderer.scrollRegions(gtBox, gtVis, null);
            assertTrue(regions.extensionBox().height() >= 18.0f, "extension rail must allocate height when tiles exist");
            assertTrue(regions.extensionMaxScroll() > 0.0f, "4 rich extension tiles should scroll horizontally in the rail");

            StepNodeCardRenderer.CardSubRegion extHit = StepNodeCardRenderer.hitTestSubRegion(
                gtBox,
                gtVis,
                StepNodeCardRenderer.CardScrollOffsets.zero,
                null,
                regions.extensionBox().x() + 14.0f,
                regions.extensionBox().centerY()
            );
            assertTrue(extHit instanceof StepNodeCardRenderer.CardSubRegion.ExtensionTile);
            StepNodeCardRenderer.CardSubRegion.ExtensionTile tileHit = (StepNodeCardRenderer.CardSubRegion.ExtensionTile) Objects
                    .requireNonNull(extHit);
            OreUiRichTooltip tip = DagRichTooltips.cardExtensionTooltip(gtBox, tileHit.tile(), CirrusPalette.obsidianBlueprint);
            assertNotNull(tip.title());

            // Right-hand StepInspector shares the exact same Growing API + Projection Pipeline trace
            RecipeProjection emptyProj = new RecipeProjection(
                RecipeEntry.of(dummyRecipeSystem(), "pbi"),
                Lists.immutable.empty(),
                Lists.immutable.empty(),
                ProjectionAttributes.empty(),
                ProjectionTags.empty()
            );
            ProjectionResult mockTrace = new ProjectionResult(
                emptyProj,
                emptyProj,
                true,
                Lists.immutable.empty(),
                Lists.immutable.empty(),
                null
            );
            WorkbenchUiSnapshot snapshot = snapshotWithSelectedStep(plan, "gt_step");
            StepInspectorWidget inspector = new StepInspectorWidget(stubHost(snapshot))
                    .graph(graph)
                    .projectionTraceOverride(mockTrace);

            List<CardExtensionTile> inspectorExt = inspector.inspectorExtensions();
            assertEquals(4, inspectorExt.size(), "inspector must resolve all registered Growing API extension tiles");
            List<StepInspectorWidget.ExtensionLayoutEntry> tileLayout = inspector.extensionTileLayout();
            assertEquals(4, tileLayout.size());
            // First 2 tiles are 1-col side-by-side; 3rd (TierStepperTile) spans 2 cols (full width)
            assertEquals(tileLayout.get(0).rect().y(), tileLayout.get(1).rect().y(), "1-col tiles should pair side-by-side");
            assertTrue(tileLayout.get(2).rect().width() > tileLayout.get(0).rect().width(), "2-col TierStepperTile must span full width");

            // Action tile callback invocation
            assertNotNull(inspectorExt.get(3).onClick());
            inspectorExt.get(3).onClick().run();
            assertTrue(actionClicked.get());

            // Projection pipeline stages exist and are selectable
            assertSame(ProjectionStage.transform, inspector.selectedPipelineStage());
            inspector.selectPipelineStage(ProjectionStage.validate);
            assertSame(ProjectionStage.validate, inspector.selectedPipelineStage());
            assertTrue(inspector.pipelineStageRect(ProjectionStage.prepare).width() > 0);
            assertTrue(inspector.pipelineStageRect(ProjectionStage.validate).x() > inspector.pipelineStageRect(ProjectionStage.prepare).x());
            assertNotNull(
                inspector.richTooltipAt(
                    inspector.pipelineStageRect(ProjectionStage.validate).centerX(),
                    inspector.pipelineStageRect(ProjectionStage.validate).centerY()
                )
            );
        } finally {
            StepCardRegistry.attach(previous);
        }
    }

    private static CompiledRecipe recipe(String system, String id, int inCount, int outCount, Map<Namespace, Double> values) {
        List<InputSlot> inputs = new ArrayList<>(inCount);
        for (int i = 0; i < inCount; i++) {
            inputs.add(new InputSlot(i, i + 1L, Optional.empty(), List.of(OfflineContentTypes.item("minecraft:in_" + i)), SlotMatchMode.identity));
        }
        List<OutputSlot> outputs = new ArrayList<>(outCount);
        for (int i = 0; i < outCount; i++) {
            outputs.add(new OutputSlot(OfflineContentTypes.item("minecraft:out_" + i), 1L + (i % 3)));
        }
        MachineEntry machine = OfflineContentTypes.machine("minecraft:furnace");
        return new CompiledRecipe(
            0,
            SpatialDagFixtures.key(system, id),
            RecipeRole.standardProduction,
            inputs,
            List.of(),
            outputs,
            new MachineRequirement(Optional.empty(), List.of(machine), false),
            values
        );
    }

    private static CraftStep craftStep(String stepId, CompiledRecipe recipe, long batches, double passiveSeconds) {
        Map<Integer, SlotBinding> bindings = new LinkedHashMap<>();
        for (InputSlot slot : recipe.inputs()) {
            bindings.put(slot.slotIndex(), new SlotBinding(slot.candidates().get(0), List.of()));
        }
        return new CraftStep(
            stepId,
            List.of(),
            recipe.key(),
            batches,
            recipe.machineRequirement().compatibleMachines().stream().findFirst(),
            false,
            bindings,
            Map.of(),
            new CostVector(0.0, passiveSeconds, 0.0, 0.0, 0.0)
        );
    }

    private static WorkbenchUiSnapshot snapshotWithSelectedStep(ProductionPlan plan, String stepId) {
        PlanningDiagnostics diag = new PlanningDiagnostics(1L, 1, 1, 0, 0, false, Optional.empty());
        PlanningResult result = new PlanningResult(PlanningStatus.feasible, List.of(plan), List.of(), diag);
        return new WorkbenchUiSnapshot(
            "tab-1",
            "Test",
            WorkbenchPhase.readyPareto,
            false,
            1L,
            List.of(),
            PlanningProfile.defaultBalanced(),
            PlanningBudget.defaultInteractive(),
            false,
            StockLedger.empty,
            ProgressionState.overworldDefault,
            result,
            result,
            plan.planId(),
            null,
            Set.of(stepId),
            null,
            null,
            FlowViewMode.spatialDag,
            DagLayoutMode.horizontalLr,
            Set.of(),
            Map.of(),
            List.of(),
            List.of(),
            List.of(),
            null
        );
    }

    private static RecipeSystem<String> dummyRecipeSystem() {
        Namespace id = Namespace.of("gtceu", "large_chem");
        return new RecipeSystem<>() {
            @Override
            public Namespace systemId() {
                return id;
            }

            @Override
            public Class<?> basicType() {
                return String.class;
            }

            @Override
            public @Nullable ResourceLocation getId(String recipe) {
                return ResourceLocation.fromNamespaceAndPath("gtceu", recipe);
            }

            @Override
            public @Nullable String findRecipe(String uniqueId) {
                return uniqueId;
            }

            @Override
            public @Nullable String findRecipe(ResourceLocation registryName) {
                return registryName.getPath();
            }

            @Override
            public int hash(String recipe) {
                return recipe.hashCode();
            }

            @Override
            public boolean sameRecipe(String r1, String r2) {
                return r1.equals(r2);
            }

            @Override
            public RichIterable<String> allRecipes() {
                return Lists.immutable.empty();
            }
        };
    }

    private static CoPilotHost stubHost(WorkbenchUiSnapshot snapshot) {
        return new CoPilotHost() {
            @Override
            public WorkbenchUiSnapshot snapshot() {
                return snapshot;
            }

            @Override
            public CirrusPalette palette() {
                return CirrusPalette.obsidianBlueprint;
            }

            @Override
            public void refine(HumanFeedback feedback, @Nullable HistoryEntry entry) {}

            @Override
            public void jumpToHistory(int index) {}

            @Override
            public void relaxConflictRules(List<String> ruleIds) {}

            @Override
            public void promoteSessionRulesToWorld(@Nullable String singleRuleId) {}

            @Override
            public void selectPlan(@Nullable String planId) {}

            @Override
            public void setComparePlan(@Nullable String planId) {}

            @Override
            public void setSelectedSteps(Set<String> stepIds) {}

            @Override
            public void focusStepInDag(String stepId) {}

            @Override
            public void openAlternativesFor(StackKey resource) {}

            @Override
            public void toast(LangEntry message) {}

            @Override
            public boolean isReducedMotion() {
                return true;
            }
        };
    }
}
