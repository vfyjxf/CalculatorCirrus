package dev.vfyjxf.cirrus.ui.workbench.flow;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.MachineRequirement;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.model.CompiledCycleMacroKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleChamberGeometry;
import dev.vfyjxf.cirrus.ui.workbench.layout.CycleTopologyModel;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagEdgeRoute;
import dev.vfyjxf.cirrus.ui.workbench.layout.DagNodeBox;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayout;
import dev.vfyjxf.cirrus.ui.workbench.layout.PlanDagLayoutResult;
import dev.vfyjxf.cirrus.ui.workbench.state.DagLayoutMode;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltip;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltipOverlayWidget;
import dev.vfyjxf.cirrus.ui.workbench.tooltip.OreUiRichTooltipRenderer;
import dev.vfyjxf.cloudlib.api.math.Rect;
import dev.vfyjxf.cloudlib.api.ui.base.Scene;
import dev.vfyjxf.cloudlib.api.ui.base.SceneContext;
import dev.vfyjxf.cloudlib.api.ui.base.SceneHost;
import dev.vfyjxf.cloudlib.api.ui.base.Widget;
import dev.vfyjxf.cloudlib.api.ui.base.WidgetGroup;
import dev.vfyjxf.cloudlib.api.ui.style.UIStyles;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CycleSubgraphPresentationTest {

    private static CompiledRecipe recipe(
        int index,
        CompiledRecipeKey key,
        List<InputSlot> inputs,
        List<OutputSlot> outputs,
        MachineEntry machine
    ) {
        return new CompiledRecipe(
            index,
            key,
            RecipeRole.standardProduction,
            inputs,
            List.of(),
            outputs,
            new MachineRequirement(Optional.empty(), List.of(machine), false),
            Map.of()
        );
    }

    private static CraftStep craft(
        String id,
        CompiledRecipeKey key,
        long batches,
        MachineEntry machine,
        Map<Integer, SlotBinding> bindings
    ) {
        return new CraftStep(
            id,
            List.of(),
            key,
            batches,
            Optional.of(machine),
            false,
            bindings,
            Map.of(),
            new CostVector(1.0, 2.0, 0.0, 0.0, 0.0)
        );
    }

    @Test
    void selfAmplifyingSingleStepLoopEmitsSelfReturnArcAndCleanMassBalance() {
        ComponentStackKey seed = OfflineContentTypes.item("ae2:certus_quartz_crystal");
        ComponentStackKey water = OfflineContentTypes.item("minecraft:water_bucket");
        MachineEntry charger = OfflineContentTypes.machine("ae2:crystal_assembler");

        CompiledRecipeKey ampKey = SpatialDagFixtures.key("ae2:crystal_assembler", "certus_dup");
        CompiledRecipe ampRec = recipe(
            0,
            ampKey,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(seed), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(water), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(seed, 2L)),
            charger
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(ampRec);

        CraftStep inner = craft(
            "t1",
            ampKey,
            1L,
            charger,
            Map.of(0, new SlotBinding(seed, List.of()), 1, new SlotBinding(water, List.of()))
        );
        CycleLoopStep loop = new CycleLoopStep(
            "loop_amp",
            List.of(),
            new CompiledCycleMacroKey("macro_amp"),
            8L,
            Map.of(seed, 1L),
            List.of(inner),
            Map.of(water, -1L, seed, 1L),
            new CostVector(2.0, 16.0, 0.0, 0.0, 0.0)
        );

        CycleTopologyModel.Analysis analysis = CycleTopologyModel.analyze(loop, graph);
        assertEquals(CycleTopologyModel.CycleArchetype.selfAmplifying, analysis.archetype());
        assertEquals(1, analysis.workingSeeds().size());
        assertTrue(analysis.workingSeeds().get(0).selfAmplified());
        assertEquals(1, analysis.feedInputs().size());
        assertEquals(water, analysis.feedInputs().get(0).resource());
        assertEquals(8L, analysis.feedInputs().get(0).totalAmount());
        assertEquals(1, analysis.netOutputs().size());
        assertEquals(seed, analysis.netOutputs().get(0).resource());
        assertEquals(8L, analysis.netOutputs().get(0).totalAmount());
        assertEquals(1, analysis.returnArcs().size());
        assertTrue(analysis.returnArcs().get(0).isSelfLoop());
        assertEquals(seed, analysis.returnArcs().get(0).resource());

        // Regression: StepNodeCardRenderer.resolve must NEVER leak negative-delta feeds into outputs
        StepNodeCardRenderer.StepVisuals visuals = StepNodeCardRenderer.resolve(loop, graph, null, false);
        assertEquals(seed, visuals.primaryOutput());
        assertFalse(visuals.outputs().isEmpty());
        assertFalse(visuals.outputs().contains(water), "negative-delta feed input must never appear in outputs");
        assertTrue(visuals.inputs().contains(water), "negative-delta feed input must appear in inputs");
        assertNotNull(visuals.cycleAnalysis());

        // Expanded layout emits a 1-step self-loop return arc with real carrier metadata
        ProductionPlan plan = SpatialDagFixtures.plan("amp-plan", List.of(loop), List.of());
        PlanDagLayoutResult expanded = PlanDagLayout.compute(
            plan,
            null,
            graph,
            DagLayoutMode.horizontalLr,
            Set.of("loop_amp"),
            Map.of(),
            Set.of()
        );
        List<DagEdgeRoute> loopBacks = expanded.edges().stream()
                .filter(e -> e.kind() == DagEdgeRoute.EdgeKind.loopBack)
                .toList();
        assertEquals(1, loopBacks.size(), "single-step self-amplifying loop must emit a visible self-loop return arc");
        DagEdgeRoute selfArc = loopBacks.get(0);
        assertEquals("loop_amp/t1", selfArc.fromStepId());
        assertEquals("loop_amp/t1", selfArc.toStepId());
        assertEquals(seed, selfArc.resource());
        assertEquals(1L, selfArc.amountFlow());
        assertEquals(8L, selfArc.sourceTotalProduced());
        assertNotEquals(selfArc.x0(), selfArc.x1(), "self-loop exit and entry X must be separated for a legible arc");
    }

    @Test
    void regenerativeAndByproductRecycleArchetypesClassifyAndExposePorts() {
        ComponentStackKey catalyst = OfflineContentTypes.item("minecraft:blaze_powder");
        ComponentStackKey spent = OfflineContentTypes.item("minecraft:gunpowder");
        ComponentStackKey raw = OfflineContentTypes.item("minecraft:iron_ore");
        ComponentStackKey reagent = OfflineContentTypes.item("minecraft:coal");
        ComponentStackKey product = OfflineContentTypes.item("minecraft:iron_ingot");
        ComponentStackKey byproduct = OfflineContentTypes.item("minecraft:gold_nugget");
        MachineEntry reactor = OfflineContentTypes.machine("gtceu:chemical_reactor");

        CompiledRecipeKey k1 = SpatialDagFixtures.key("gtceu:chemical_reactor", "react_main");
        CompiledRecipeKey k2 = SpatialDagFixtures.key("gtceu:chemical_reactor", "regen_cat");
        CompiledRecipe r1 = recipe(
            0,
            k1,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(catalyst), SlotMatchMode.identity),
                new InputSlot(1, 2L, Optional.empty(), List.of(raw), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(spent, 1L), new OutputSlot(product, 2L)),
            reactor
        );
        CompiledRecipe r2 = recipe(
            1,
            k2,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(spent), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(reagent), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(catalyst, 1L)),
            reactor
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(r1, r2);

        CraftStep s1 = craft(
            "t1",
            k1,
            1L,
            reactor,
            Map.of(0, new SlotBinding(catalyst, List.of()), 1, new SlotBinding(raw, List.of()))
        );
        CraftStep s2 = craft(
            "t2",
            k2,
            1L,
            reactor,
            Map.of(0, new SlotBinding(spent, List.of()), 1, new SlotBinding(reagent, List.of()))
        );

        CycleLoopStep regenLoop = new CycleLoopStep(
            "loop_regen",
            List.of(),
            new CompiledCycleMacroKey("macro_regen"),
            4L,
            Map.of(catalyst, 1L),
            List.of(s1, s2),
            Map.of(raw, -2L, reagent, -1L, product, 2L),
            new CostVector(2.0, 12.0, 0.0, 0.0, 0.0)
        );
        CycleTopologyModel.Analysis regen = CycleTopologyModel.analyze(regenLoop, graph);
        assertEquals(CycleTopologyModel.CycleArchetype.regenerativeCycle, regen.archetype());
        assertEquals(1, regen.forwardEdges().size(), "t1 -> t2 transfers spent catalyst");
        assertEquals(spent, regen.forwardEdges().get(0).resource());
        assertEquals(1, regen.returnArcs().size(), "t2 -> t1 returns regenerated catalyst");
        assertEquals(catalyst, regen.returnArcs().get(0).resource());
        assertTrue(regen.leftPorts().stream().anyMatch(p -> p.role() == CycleTopologyModel.PortRole.seed));
        assertTrue(regen.leftPorts().stream().anyMatch(p -> p.role() == CycleTopologyModel.PortRole.feed));
        assertEquals(1, regen.rightPorts().size());
        assertEquals(CycleTopologyModel.PortRole.primaryOutput, regen.rightPorts().get(0).role());

        // Add a positive-net byproduct -> classifies as byproductRecycle with primaryOutput + byproduct right ports
        CycleLoopStep recycleLoop = new CycleLoopStep(
            "loop_byp",
            List.of(),
            new CompiledCycleMacroKey("macro_byp"),
            4L,
            Map.of(catalyst, 1L),
            List.of(s1, s2),
            Map.of(raw, -2L, reagent, -1L, product, 2L, byproduct, 1L),
            new CostVector(2.0, 12.0, 0.0, 0.0, 0.0)
        );
        CycleTopologyModel.Analysis recycle = CycleTopologyModel.analyze(recycleLoop, graph);
        assertEquals(CycleTopologyModel.CycleArchetype.byproductRecycle, recycle.archetype());
        assertEquals(2, recycle.netOutputs().size());
        assertTrue(recycle.rightPorts().stream().anyMatch(p -> p.role() == CycleTopologyModel.PortRole.byproduct));
    }

    @Test
    void coupledChemicalLoopAllocatesNonOverlappingReturnTracksAndRichTooltip() {
        ComponentStackKey acidA = OfflineContentTypes.item("gtceu:sulfuric_acid");
        ComponentStackKey acidC = OfflineContentTypes.item("gtceu:nitric_acid");
        ComponentStackKey interB = OfflineContentTypes.item("gtceu:platinum_sludge");
        ComponentStackKey interD = OfflineContentTypes.item("gtceu:rep_residue");
        ComponentStackKey ore = OfflineContentTypes.item("gtceu:cooperite_dust");
        ComponentStackKey feed = OfflineContentTypes.item("minecraft:redstone");
        ComponentStackKey platinum = OfflineContentTypes.item("gtceu:platinum_ingot");
        MachineEntry lcr = OfflineContentTypes.machine("gtceu:large_chemical_reactor");

        CompiledRecipeKey k1 = SpatialDagFixtures.key("gtceu:large_chemical_reactor", "leach");
        CompiledRecipeKey k2 = SpatialDagFixtures.key("gtceu:large_chemical_reactor", "precipitate");
        CompiledRecipeKey k3 = SpatialDagFixtures.key("gtceu:large_chemical_reactor", "recover_acids");

        CompiledRecipe r1 = recipe(
            0,
            k1,
            List.of(
                new InputSlot(0, 2L, Optional.empty(), List.of(acidA), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(ore), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(interB, 1L)),
            lcr
        );
        CompiledRecipe r2 = recipe(
            1,
            k2,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(interB), SlotMatchMode.identity),
                new InputSlot(1, 3L, Optional.empty(), List.of(acidC), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(platinum, 1L), new OutputSlot(interD, 1L)),
            lcr
        );
        CompiledRecipe r3 = recipe(
            2,
            k3,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(interD), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(feed), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(acidA, 2L), new OutputSlot(acidC, 3L)),
            lcr
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(r1, r2, r3);

        CraftStep s1 = craft(
            "t1",
            k1,
            1L,
            lcr,
            Map.of(0, new SlotBinding(acidA, List.of()), 1, new SlotBinding(ore, List.of()))
        );
        CraftStep s2 = craft(
            "t2",
            k2,
            1L,
            lcr,
            Map.of(0, new SlotBinding(interB, List.of()), 1, new SlotBinding(acidC, List.of()))
        );
        CraftStep s3 = craft(
            "t3",
            k3,
            1L,
            lcr,
            Map.of(0, new SlotBinding(interD, List.of()), 1, new SlotBinding(feed, List.of()))
        );

        CycleLoopStep coupled = new CycleLoopStep(
            "loop_pt",
            List.of(),
            new CompiledCycleMacroKey("macro_pt"),
            6L,
            Map.of(acidA, 2L, acidC, 3L),
            List.of(s1, s2, s3),
            Map.of(ore, -1L, feed, -1L, platinum, 1L),
            new CostVector(4.0, 30.0, 0.0, 0.0, 0.0)
        );

        CycleTopologyModel.Analysis analysis = CycleTopologyModel.analyze(coupled, graph);
        assertEquals(CycleTopologyModel.CycleArchetype.coupledChemical, analysis.archetype());
        assertEquals(2, analysis.returnArcs().size(), "both acidA (t3->t1) and acidC (t3->t2) must emit return arcs");
        assertTrue(analysis.returnTrackCount() >= 2, "overlapping return arcs must occupy distinct vertical tracks");

        ProductionPlan plan = SpatialDagFixtures.plan("pt-plan", List.of(coupled), List.of());
        PlanDagLayoutResult expanded = PlanDagLayout.compute(
            plan,
            null,
            graph,
            DagLayoutMode.horizontalLr,
            Set.of("loop_pt"),
            Map.of(),
            Set.of()
        );
        List<DagEdgeRoute> loopBacks = expanded.edges().stream()
                .filter(e -> e.kind() == DagEdgeRoute.EdgeKind.loopBack)
                .toList();
        assertEquals(2, loopBacks.size());
        Set<Integer> distinctDropLanes = new HashSet<>();
        for (DagEdgeRoute arc : loopBacks) {
            float[] pts = DagHitTester.orthogonalPoints(arc, 0.5f, DagLayoutMode.horizontalLr, 0.0f, 0.0f);
            assertTrue(pts.length >= 8, "loopBack orthogonal route must form a chamfered bottom U-turn");
            float maxY = -Float.MAX_VALUE;
            for (int i = 1; i < pts.length; i += 2) {
                if (pts[i] > maxY) {
                    maxY = pts[i];
                }
            }
            distinctDropLanes.add(Math.round(maxY));
        }
        assertEquals(2, distinctDropLanes.size(), "coupled chemical return tracks must not overlap on the same Y lane");

        // Rich tooltip exposes working seeds, net mass-balance flow, and single-iteration pipeline
        DagNodeBox box = expanded.nodes().stream()
                .filter(n -> "loop_pt".equals(n.stepId()))
                .findFirst()
                .orElseThrow();
        StepNodeCardRenderer.StepVisuals visuals = StepNodeCardRenderer.resolve(coupled, graph, null, false);
        OreUiRichTooltip tooltip = DagRichTooltips.stepNode(
            box,
            visuals,
            null,
            CirrusPalette.obsidianBlueprint,
            false,
            false,
            2,
            1
        );
        assertNotNull(tooltip.badge(), "cycle tooltip must carry archetype badge");
        assertTrue(
            tooltip.blocks().stream().anyMatch(OreUiRichTooltip.Block.FooterHint.class::isInstance),
            "cycle tooltip must carry expand/collapse hint footer"
        );
        long itemListCount = tooltip.blocks().stream()
                .filter(OreUiRichTooltip.Block.ItemList.class::isInstance)
                .count();
        long itemFlowCount = tooltip.blocks().stream()
                .filter(OreUiRichTooltip.Block.ItemFlow.class::isInstance)
                .count();
        long keyValueCount = tooltip.blocks().stream()
                .filter(OreUiRichTooltip.Block.KeyValue.class::isInstance)
                .count();
        List<OreUiRichTooltip.Block.RecipeFlowRows> recipeBlocks = tooltip.blocks().stream()
                .filter(OreUiRichTooltip.Block.RecipeFlowRows.class::isInstance)
                .map(OreUiRichTooltip.Block.RecipeFlowRows.class::cast)
                .toList();
        assertEquals(0L, itemListCount, "cycle tooltip must not emit verbose seed or text-wall ItemLists");
        assertEquals(0L, keyValueCount, "cycle tooltip must not emit redundant topology key-value noise");
        assertEquals(1L, itemFlowCount, "cycle tooltip must show feed -> net output mass-balance flow");
        assertEquals(1, recipeBlocks.size(), "cycle tooltip must show graphical bookmark-style recipe flow rows");
        assertEquals(3, recipeBlocks.get(0).rows().size());
        for (OreUiRichTooltip.RecipeRow row : recipeBlocks.get(0).rows()) {
            assertNotNull(row.prefix());
            assertFalse(row.inputs().isEmpty(), "graphical recipe row must include input icons");
            assertFalse(row.outputs().isEmpty(), "graphical recipe row must include output icons");
        }
    }

    @Test
    void collapsedCycleCardCentersMachinePlateAtBottomAndHitTestsMachineAnchor() {
        ComponentStackKey seed = OfflineContentTypes.item("ae2:certus_quartz_crystal");
        ComponentStackKey water = OfflineContentTypes.item("minecraft:water_bucket");
        MachineEntry charger = OfflineContentTypes.machine("ae2:crystal_assembler");

        CompiledRecipeKey ampKey = SpatialDagFixtures.key("ae2:crystal_assembler", "certus_dup");
        CompiledRecipe ampRec = recipe(
            0,
            ampKey,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(seed), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(water), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(seed, 2L)),
            charger
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(ampRec);
        CraftStep inner = craft(
            "t1",
            ampKey,
            1L,
            charger,
            Map.of(0, new SlotBinding(seed, List.of()), 1, new SlotBinding(water, List.of()))
        );
        CycleLoopStep loop = new CycleLoopStep(
            "loop_center_machine",
            List.of(),
            new CompiledCycleMacroKey("macro_center"),
            4L,
            Map.of(seed, 1L),
            List.of(inner),
            Map.of(water, -1L, seed, 1L),
            new CostVector(2.0, 8.0, 0.0, 0.0, 0.0)
        );
        ProductionPlan plan = SpatialDagFixtures.plan("center-machine-plan", List.of(loop), List.of());
        PlanDagLayoutResult collapsed = PlanDagLayout.compute(
            plan,
            null,
            graph,
            DagLayoutMode.horizontalLr,
            Set.of(),
            Map.of(),
            Set.of()
        );
        DagNodeBox box = collapsed.nodes().get(0);
        assertFalse(box.expandedLoop());
        StepNodeCardRenderer.StepVisuals visuals = StepNodeCardRenderer.resolve(loop, graph, null, false);

        DagHitTester.RectF plate = StepNodeCardRenderer.cycleMachinePlate(box, 1);
        assertTrue(plate.width() > 0.0f && plate.height() > 0.0f);
        assertEquals(box.centerX(), plate.centerX(), 1.0f, "cycle machine plate must be horizontally centered");
        assertTrue(plate.y() > box.centerY(), "cycle machine plate must sit in the bottom footer band");
        assertTrue(plate.maxY() <= box.maxY(), "cycle machine plate must stay inside the card bounds");

        StepNodeCardRenderer.CardSubRegion hit = StepNodeCardRenderer.hitTestSubRegion(
            box,
            visuals,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            plate.centerX(),
            plate.centerY()
        );
        assertEquals(
            new StepNodeCardRenderer.CardSubRegion.MachineAnchor(charger),
            hit,
            "pointing at the centered cycle machine plate must hit-test as a MachineAnchor"
        );
    }

    @Test
    void expandButtonAndDoubleClickToggleCycleLoopThroughSpatialDagHost() {
        ComponentStackKey seed = OfflineContentTypes.item("ae2:certus_quartz_crystal");
        ComponentStackKey water = OfflineContentTypes.item("minecraft:water_bucket");
        MachineEntry charger = OfflineContentTypes.machine("ae2:crystal_assembler");

        CompiledRecipeKey ampKey = SpatialDagFixtures.key("ae2:crystal_assembler", "certus_dup");
        CompiledRecipe ampRec = recipe(
            0,
            ampKey,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(seed), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(water), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(seed, 2L)),
            charger
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(ampRec);
        CraftStep inner = craft(
            "t1",
            ampKey,
            1L,
            charger,
            Map.of(0, new SlotBinding(seed, List.of()), 1, new SlotBinding(water, List.of()))
        );
        CycleLoopStep loop = new CycleLoopStep(
            "loop_toggle",
            List.of(),
            new CompiledCycleMacroKey("macro_toggle"),
            6L,
            Map.of(seed, 1L),
            List.of(inner),
            Map.of(water, -1L, seed, 1L),
            new CostVector(2.0, 10.0, 0.0, 0.0, 0.0)
        );
        ProductionPlan plan = SpatialDagFixtures.plan("toggle-plan", List.of(loop), List.of());
        Set<String> expandedIds = new TreeSet<>();
        SpatialDagFixtures.RecordingHost host = new SpatialDagFixtures.RecordingHost(
            SpatialDagFixtures.snapshot(plan, DagLayoutMode.horizontalLr, Set.of(), expandedIds)
        );
        host.onToggleLoop = stepId -> {
            if (!expandedIds.add(stepId)) {
                expandedIds.remove(stepId);
            }
            host.snapshot(SpatialDagFixtures.snapshot(plan, DagLayoutMode.horizontalLr, Set.of(), expandedIds));
        };

        SpatialDagCanvasWidget dag = SpatialDagCanvasWidget.create().host(host).graph(graph);
        dag.embeddedInStageHeader(true);
        WidgetGroup<Widget> root = new WidgetGroup<>();
        root.useStyle(UIStyles.sizeOf(800, 600));
        root.addWidget(dag);
        Scene scene = new Scene(root);
        scene.init();
        scene.mount(SceneContext.create(new SceneHost() {
            @Override
            @SuppressWarnings("NullAway")
            public Font font() {
                return null;
            }

            @Override
            public int width() {
                return 800;
            }

            @Override
            public int height() {
                return 600;
            }
        }));
        try {
            scene.setLayoutArea(800, 600);
            scene.stabilize();
            scene.layout();
            root.applyLayout();

            DagNodeBox collapsedBox = dag.dagLayout().nodes().get(0);
            assertFalse(collapsedBox.expandedLoop());
            dag.camera().setZoom(1.0f);
            dag.camera().centerOnWorld(collapsedBox.centerX(), collapsedBox.centerY(), 800, 600);

            // 1. Click [+] expand button without wiring optional onToggleLoopExpanded callback -> expands via host!
            DagHitTester.RectF plusBtn = StepNodeCardRenderer.expandButton(collapsedBox);
            float[] plusScreen = dag.camera().worldToScreen(plusBtn.centerX(), plusBtn.centerY());
            assertTrue(scene.mouseClicked(plusScreen[0], plusScreen[1], 0));
            assertTrue(scene.mouseReleased(plusScreen[0], plusScreen[1], 0));
            assertEquals(List.of("loop_toggle"), host.toggledLoops);
            DagNodeBox expandedBox = dag.dagLayout().nodes().get(0);
            assertTrue(expandedBox.expandedLoop(), "clicking [+] must expand CycleLoopStep through SpatialDagHost");
            assertEquals(1, expandedBox.innerLoopNodes().size());

            // 2. Click [-] collapse button on the expanded container header -> collapses back!
            dag.camera().centerOnWorld(expandedBox.centerX(), expandedBox.centerY(), 800, 600);
            DagHitTester.RectF minusBtn = StepNodeCardRenderer.expandButton(expandedBox);
            float[] minusScreen = dag.camera().worldToScreen(minusBtn.centerX(), minusBtn.centerY());
            assertTrue(scene.mouseClicked(minusScreen[0], minusScreen[1], 0));
            assertTrue(scene.mouseReleased(minusScreen[0], minusScreen[1], 0));
            DagNodeBox collapsedAgain = dag.dagLayout().nodes().get(0);
            assertFalse(collapsedAgain.expandedLoop(), "clicking [-] on expanded loop header must collapse it");

            // 3. Double-click collapsed card body -> expands!
            dag.camera().centerOnWorld(collapsedAgain.centerX(), collapsedAgain.centerY(), 800, 600);
            float[] bodyScreen = dag.camera().worldToScreen(collapsedAgain.centerX(), collapsedAgain.centerY());
            assertTrue(scene.mouseClicked(bodyScreen[0], bodyScreen[1], 0));
            assertTrue(scene.mouseReleased(bodyScreen[0], bodyScreen[1], 0));
            assertFalse(dag.dagLayout().nodes().get(0).expandedLoop(), "single click only selects");
            assertTrue(scene.mouseClicked(bodyScreen[0], bodyScreen[1], 0));
            assertTrue(scene.mouseReleased(bodyScreen[0], bodyScreen[1], 0));
            assertTrue(dag.dagLayout().nodes().get(0).expandedLoop(), "double-clicking cycle card must expand it");
        } finally {
            scene.destroy();
        }
    }

    @Test
    void expandedFiveStepCycleRoutesAllInternalEdgesAroundInnerCardsWithGenerousHeaderButtonsAndTerminalBays() {
        ComponentStackKey seedA = OfflineContentTypes.item("minecraft:blaze_powder");
        ComponentStackKey seedB = OfflineContentTypes.item("minecraft:sugar");
        ComponentStackKey feed1 = OfflineContentTypes.item("minecraft:emerald");
        ComponentStackKey feed2 = OfflineContentTypes.item("minecraft:water_bucket");
        ComponentStackKey inter1 = OfflineContentTypes.item("minecraft:magma_cream");
        ComponentStackKey inter2 = OfflineContentTypes.item("minecraft:gunpowder");
        ComponentStackKey inter3 = OfflineContentTypes.item("minecraft:glowstone_dust");
        ComponentStackKey inter4 = OfflineContentTypes.item("minecraft:redstone");
        ComponentStackKey outMain = OfflineContentTypes.item("minecraft:nether_star");
        ComponentStackKey outByp = OfflineContentTypes.item("minecraft:slime_ball");
        MachineEntry reactor = OfflineContentTypes.machine("gtceu:chemical_reactor");

        CompiledRecipeKey k1 = SpatialDagFixtures.key("gtceu:chemical_reactor", "step1");
        CompiledRecipeKey k2 = SpatialDagFixtures.key("gtceu:chemical_reactor", "step2");
        CompiledRecipeKey k3 = SpatialDagFixtures.key("gtceu:chemical_reactor", "step3");
        CompiledRecipeKey k4 = SpatialDagFixtures.key("gtceu:chemical_reactor", "step4");
        CompiledRecipeKey k5 = SpatialDagFixtures.key("gtceu:chemical_reactor", "step5");

        CompiledRecipe r1 = recipe(
            0,
            k1,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(seedA), SlotMatchMode.identity),
                new InputSlot(1, 2L, Optional.empty(), List.of(feed1), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(inter1, 1L)),
            reactor
        );
        CompiledRecipe r2 = recipe(
            1,
            k2,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(inter1), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(seedB), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(inter2, 1L), new OutputSlot(inter3, 1L)),
            reactor
        );
        CompiledRecipe r3 = recipe(
            2,
            k3,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(inter2), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(feed1), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(outMain, 1L), new OutputSlot(inter4, 1L)),
            reactor
        );
        CompiledRecipe r4 = recipe(
            3,
            k4,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(inter3), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(feed2), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(seedA, 1L), new OutputSlot(outByp, 1L)),
            reactor
        );
        CompiledRecipe r5 = recipe(
            4,
            k5,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(inter4), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(feed2), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(seedB, 1L)),
            reactor
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(r1, r2, r3, r4, r5);

        CraftStep s1 = craft("t1", k1, 1L, reactor, Map.of(0, new SlotBinding(seedA, List.of()), 1, new SlotBinding(feed1, List.of())));
        CraftStep s2 = craft("t2", k2, 1L, reactor, Map.of(0, new SlotBinding(inter1, List.of()), 1, new SlotBinding(seedB, List.of())));
        CraftStep s3 = craft("t3", k3, 1L, reactor, Map.of(0, new SlotBinding(inter2, List.of()), 1, new SlotBinding(feed1, List.of())));
        CraftStep s4 = craft("t4", k4, 1L, reactor, Map.of(0, new SlotBinding(inter3, List.of()), 1, new SlotBinding(feed2, List.of())));
        CraftStep s5 = craft("t5", k5, 1L, reactor, Map.of(0, new SlotBinding(inter4, List.of()), 1, new SlotBinding(feed2, List.of())));

        CycleLoopStep loop = new CycleLoopStep(
            "loop_5step",
            List.of(),
            new CompiledCycleMacroKey("macro_5step"),
            3L,
            Map.of(seedA, 1L, seedB, 1L),
            List.of(s1, s2, s3, s4, s5),
            Map.of(feed1, -3L, feed2, -2L, outMain, 1L, outByp, 1L),
            new CostVector(5.0, 20.0, 0.0, 0.0, 0.0)
        );
        ProductionPlan plan = SpatialDagFixtures.plan("5step-plan", List.of(loop), List.of());
        PlanDagLayoutResult expanded = PlanDagLayout.compute(
            plan,
            null,
            graph,
            DagLayoutMode.horizontalLr,
            Set.of("loop_5step"),
            Map.of(),
            Set.of()
        );
        DagNodeBox loopBox = expanded.nodes().get(0);
        assertTrue(loopBox.expandedLoop());
        assertEquals(5, loopBox.innerLoopNodes().size());

        // 1. Header buttons are generous (>= 16x16), well-padded from outer border (>= 6px), and cleanly separated
        DagHitTester.RectF expandBtn = StepNodeCardRenderer.expandButton(loopBox);
        DagHitTester.RectF focusBtn = StepNodeCardRenderer.focusLoopButton(loopBox);
        assertTrue(expandBtn.width() >= 16.0f && expandBtn.height() >= 16.0f);
        assertTrue(focusBtn.width() >= 16.0f && focusBtn.height() >= 16.0f);
        assertTrue(loopBox.maxX() - expandBtn.maxX() >= 6.0f, "expand button must not hug the right frame");
        assertTrue(expandBtn.y() - loopBox.y() >= 4.0f, "expand button must not hug the top frame");
        assertTrue(expandBtn.x() - focusBtn.maxX() >= 4.0f, "focus and expand buttons must have clear spacing");

        // 2. Real routed DagEdgeRoutes exist for cycleFeed (external feeds only), cycleTransfer, cycleOutput, and loopBack
        long feedCount = expanded.edges().stream().filter(e -> e.kind() == DagEdgeRoute.EdgeKind.cycleFeed).count();
        long transferCount = expanded.edges().stream().filter(e -> e.kind() == DagEdgeRoute.EdgeKind.cycleTransfer).count();
        long outCount = expanded.edges().stream().filter(e -> e.kind() == DagEdgeRoute.EdgeKind.cycleOutput).count();
        long backCount = expanded.edges().stream().filter(e -> e.kind() == DagEdgeRoute.EdgeKind.loopBack).count();
        assertTrue(feedCount >= 2L, "must emit real cycleFeed edges from Left Terminal Bay");
        assertTrue(transferCount >= 3L, "must emit real cycleTransfer edges between inner steps");
        assertTrue(outCount >= 2L, "must emit real cycleOutput edges to Right Terminal Bay");
        assertTrue(backCount >= 2L, "must emit real loopBack return arcs");

        // 3. Obstacle-aware router keeps EVERY cycleFeed/cycleTransfer/cycleOutput polyline clear of all inner cards AND #1..#5 badges
        Map<DagEdgeRoute, float[]> routed = DagHitTester.computeOrthogonalPolylines(
            expanded.edges(),
            expanded.nodes(),
            DagLayoutMode.horizontalLr
        );
        for (DagEdgeRoute edge : expanded.edges()) {
            if (edge.kind() != DagEdgeRoute.EdgeKind.cycleFeed
                    && edge.kind() != DagEdgeRoute.EdgeKind.cycleTransfer
                    && edge.kind() != DagEdgeRoute.EdgeKind.cycleOutput) {
                continue;
            }
            float[] pts = routed.get(edge);
            assertNotNull(pts, "cycle edge must have a routed polyline: " + edge);
            assertTrue(pts.length >= 4);
            // Final approach segment entering arrowhead must be strictly horizontal and longer than hovered arrowhead trim (8.2px)
            int last = pts.length;
            float lastDx = pts[last - 2] - pts[last - 4];
            float lastDy = pts[last - 1] - pts[last - 3];
            assertTrue(
                Math.abs(lastDy) < 0.1f && lastDx >= 8.5f,
                "final entry segment of " + edge.kind() + " (" + edge.fromStepId() + " -> " + edge.toStepId()
                        + ") must be a horizontal lead-in >= 8.5px for clean arrowhead join, got dx=" + lastDx + " dy=" + lastDy
            );
            for (int seg = 0; seg + 3 < pts.length; seg += 2) {
                float ax = pts[seg];
                float ay = pts[seg + 1];
                float bx = pts[seg + 2];
                float by = pts[seg + 3];
                float mx = (ax + bx) * 0.5f;
                float my = (ay + by) * 0.5f;
                for (DagNodeBox card : loopBox.innerLoopNodes()) {
                    boolean insideCard = mx > card.x() + 2.0f
                            && mx < card.maxX() - 2.0f
                            && my > card.y() + 2.0f
                            && my < card.maxY() - 2.0f;
                    assertFalse(
                        insideCard,
                        "routed " + edge.kind() + " (" + edge.fromStepId() + " -> " + edge.toStepId()
                                + ") must never cut through inner card " + card.stepId()
                    );
                    boolean insideBadge = mx >= card.x()
                            && mx <= card.x() + 22.0f
                            && my >= card.y() - 12.0f
                            && my <= card.y() - 1.0f;
                    assertFalse(
                        insideBadge,
                        "routed " + edge.kind() + " (" + edge.fromStepId() + " -> " + edge.toStepId()
                                + ") must never cut through #N badge above " + card.stepId()
                    );
                }
            }
        }

        // 4. Dedicated Left (external feeds only), Catalyst (non-consumed/reusable), & Right Terminal Bays sit cleanly inside chamber
        StepNodeCardRenderer.StepVisuals visuals = StepNodeCardRenderer.resolve(loop, graph, null, false);
        CycleTopologyModel.Analysis analysis = visuals.cycleAnalysis();
        assertNotNull(analysis);
        CycleChamberGeometry.ChamberLayout chamber = CycleChamberGeometry.compute(loopBox, analysis);
        assertNotNull(chamber.leftBay());
        assertNotNull(chamber.catalystBay(), "non-consumed circulating carriers/catalysts must have a dedicated bay beside inputs");
        assertNotNull(chamber.rightBay());
        assertTrue(
            chamber.catalystBay().y() - chamber.leftBay().maxY() >= 8,
            "catalyst bay must sit cleanly separated below the feed input bay"
        );
        assertEquals(CycleChamberGeometry.feedPortsOf(analysis).size(), chamber.leftAnchors().size());
        assertEquals(CycleChamberGeometry.catalystPortsOf(analysis).size(), chamber.catalystAnchors().size());
        assertTrue(
            chamber.leftAnchors().stream().noneMatch(a -> a.port().role() == CycleTopologyModel.PortRole.seed),
            "left feed bay must omit redundant circulating seed ports"
        );
        assertEquals(analysis.rightPorts().size(), chamber.rightAnchors().size());
        CycleChamberGeometry.PortAnchor firstLeft = chamber.leftAnchors().get(0);
        StepNodeCardRenderer.CardSubRegion bayHit = StepNodeCardRenderer.hitTestSubRegion(
            loopBox,
            visuals,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            firstLeft.itemX() + 9.0f,
            firstLeft.itemY() + 9.0f
        );
        assertTrue(bayHit instanceof StepNodeCardRenderer.CardSubRegion.ResourceSlot, "terminal bay item must hit-test as ResourceSlot");
        CycleChamberGeometry.PortAnchor firstCat = chamber.catalystAnchors().get(0);
        StepNodeCardRenderer.CardSubRegion catHit = StepNodeCardRenderer.hitTestSubRegion(
            loopBox,
            visuals,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            firstCat.itemX() + 9.0f,
            firstCat.itemY() + 9.0f
        );
        assertTrue(catHit instanceof StepNodeCardRenderer.CardSubRegion.ResourceSlot, "catalyst bay item must hit-test as ResourceSlot");

        // 5. Focusing an inner step or internal edge in a strongly connected cycle dims unrelated inner cards instead of lighting up 100%
        Set<String> allIds = new HashSet<>();
        allIds.add(loopBox.stepId());
        for (DagNodeBox inner : loopBox.innerLoopNodes()) {
            allIds.add(inner.stepId());
        }
        String step5Id = loopBox.innerLoopNodes().get(4).stepId();
        DagSelectionMath.TraceSets step5Trace = SpatialDagCanvasWidget.computeCycleAwareTraceSets(
            step5Id,
            null,
            expanded.edges(),
            allIds
        );
        assertFalse(
            step5Trace.unrelated().isEmpty(),
            "focusing an inner step in a cycle must dim unrelated sibling inner cards instead of lighting up the whole loop"
        );
        String step1Id = loopBox.innerLoopNodes().get(0).stepId();
        String step2Id = loopBox.innerLoopNodes().get(1).stepId();
        String step3Id = loopBox.innerLoopNodes().get(2).stepId();
        String step4Id = loopBox.innerLoopNodes().get(3).stepId();
        assertTrue(step5Trace.upstream().contains(step3Id), "direct upstream #3 must be highlighted when focusing #5");
        assertTrue(step5Trace.downstream().contains(step2Id), "direct downstream #2 must be highlighted when focusing #5");
        assertTrue(step5Trace.unrelated().contains(step1Id), "unrelated inner step #1 must be dimmed when focusing #5");
        assertTrue(step5Trace.unrelated().contains(step4Id), "unrelated inner step #4 must be dimmed when focusing #5");

        DagEdgeRoute transferEdge = expanded.edges().stream()
                .filter(e -> e.kind() == DagEdgeRoute.EdgeKind.cycleTransfer)
                .findFirst()
                .orElseThrow();
        DagSelectionMath.TraceSets edgeTrace = SpatialDagCanvasWidget.computeCycleAwareTraceSets(
            null,
            transferEdge,
            expanded.edges(),
            allIds
        );
        assertTrue(edgeTrace.upstream().contains(transferEdge.fromStepId()));
        assertTrue(edgeTrace.downstream().contains(transferEdge.toStepId()));
        assertTrue(edgeTrace.unrelated().size() >= 3, "hovering a single internal wire must dim non-endpoint inner cards");
    }

    @Test
    void expandedLoopTooltipOnlyTriggersOnHeaderBaysEdgesAndNotBlankInterior() {
        ComponentStackKey seed = OfflineContentTypes.item("minecraft:diamond");
        ComponentStackKey water = OfflineContentTypes.item("minecraft:water_bucket");
        MachineEntry charger = OfflineContentTypes.machine("ae2:crystal_assembler");

        CompiledRecipeKey ampKey = SpatialDagFixtures.key("ae2:crystal_assembler", "certus_dup_tooltip");
        CompiledRecipe ampRec = recipe(
            0,
            ampKey,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(seed), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(water), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(seed, 2L)),
            charger
        );
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(ampRec);
        CraftStep inner = craft(
            "t1",
            ampKey,
            1L,
            charger,
            Map.of(0, new SlotBinding(seed, List.of()), 1, new SlotBinding(water, List.of()))
        );
        CycleLoopStep loop = new CycleLoopStep(
            "loop_tip",
            List.of(),
            new CompiledCycleMacroKey("macro_tip"),
            6L,
            Map.of(seed, 1L),
            List.of(inner),
            Map.of(water, -1L, seed, 1L),
            new CostVector(2.0, 10.0, 0.0, 0.0, 0.0)
        );
        ProductionPlan plan = SpatialDagFixtures.plan("tooltip-plan", List.of(loop), List.of());
        Set<String> expandedIds = new TreeSet<>();
        SpatialDagFixtures.RecordingHost host = new SpatialDagFixtures.RecordingHost(
            SpatialDagFixtures.snapshot(plan, DagLayoutMode.horizontalLr, Set.of(), expandedIds)
        );
        SpatialDagCanvasWidget dag = SpatialDagCanvasWidget.create().host(host).graph(graph);
        dag.embeddedInStageHeader(true);
        WidgetGroup<Widget> root = new WidgetGroup<>();
        root.useStyle(UIStyles.sizeOf(900, 650));
        root.addWidget(dag);
        Scene scene = new Scene(root);
        scene.init();
        scene.mount(SceneContext.create(new SceneHost() {
            @Override
            @SuppressWarnings("NullAway")
            public Font font() {
                return null;
            }

            @Override
            public int width() {
                return 900;
            }

            @Override
            public int height() {
                return 650;
            }
        }));
        try {
            scene.setLayoutArea(900, 650);
            scene.stabilize();
            scene.layout();
            root.applyLayout();

            // 1. Collapsed mode unchanged: hovering card body still triggers loop tooltip
            DagNodeBox collapsedBox = dag.dagLayout().nodes().get(0);
            assertFalse(collapsedBox.expandedLoop());
            dag.camera().setZoom(1.0f);
            dag.camera().centerOnWorld(collapsedBox.centerX(), collapsedBox.centerY(), 900, 650);
            float[] collapsedBody = dag.camera().worldToScreen(collapsedBox.x() + 10.0f, collapsedBox.maxY() - 6.0f);
            assertNotNull(
                dag.richTooltipAt(collapsedBody[0], collapsedBody[1]),
                "collapsed loop card body must keep its full loop tooltip"
            );

            // 2. Expand loop subgraph
            expandedIds.add("loop_tip");
            host.snapshot(SpatialDagFixtures.snapshot(plan, DagLayoutMode.horizontalLr, Set.of(), expandedIds));
            DagNodeBox expandedBox = dag.dagLayout().nodes().get(0);
            assertTrue(expandedBox.expandedLoop());
            dag.camera().centerOnWorld(expandedBox.centerX(), expandedBox.centerY(), 900, 650);

            StepNodeCardRenderer.StepVisuals loopVis = StepNodeCardRenderer.resolve(loop, graph, null, false);
            CycleTopologyModel.Analysis analysis = loopVis.cycleAnalysis();
            assertNotNull(analysis);
            CycleChamberGeometry.ChamberLayout chamber = CycleChamberGeometry.compute(expandedBox, analysis);

            // 2a. Top header bar (outside buttons) -> loop's own dedicated tooltip
            float[] headerScreen = dag.camera().worldToScreen(expandedBox.x() + 24.0f, expandedBox.y() + 10.0f);
            OreUiRichTooltip headerTip = dag.richTooltipAt(headerScreen[0], headerScreen[1]);
            assertNotNull(headerTip, "expanded loop header must trigger the loop's own tooltip");

            // 2b. Focus & Collapse buttons -> their dedicated button tooltips
            DagHitTester.RectF focusBtn = StepNodeCardRenderer.focusLoopButton(expandedBox);
            float[] focusScreen = dag.camera().worldToScreen(focusBtn.centerX(), focusBtn.centerY());
            assertNotNull(dag.richTooltipAt(focusScreen[0], focusScreen[1]));
            DagHitTester.RectF collapseBtn = StepNodeCardRenderer.expandButton(expandedBox);
            float[] collapseScreen = dag.camera().worldToScreen(collapseBtn.centerX(), collapseBtn.centerY());
            assertNotNull(dag.richTooltipAt(collapseScreen[0], collapseScreen[1]));

            // 2c. Terminal bay headers & slots -> dedicated bay / slot tooltips
            CycleChamberGeometry.BayRect leftBay = chamber.leftBay();
            assertNotNull(leftBay);
            float[] leftBayHdrScreen = dag.camera().worldToScreen(leftBay.x() + 10.0f, leftBay.y() + 6.0f);
            assertNotNull(dag.richTooltipAt(leftBayHdrScreen[0], leftBayHdrScreen[1]), "left bay header must show feed bay tooltip");
            CycleChamberGeometry.PortAnchor firstFeed = chamber.leftAnchors().get(0);
            float[] feedSlotScreen = dag.camera().worldToScreen(firstFeed.itemX() + 9.0f, firstFeed.itemY() + 9.0f);
            assertNotNull(dag.richTooltipAt(feedSlotScreen[0], feedSlotScreen[1]), "left bay slot must show slot tooltip");

            CycleChamberGeometry.BayRect rightBay = chamber.rightBay();
            assertNotNull(rightBay);
            float[] rightBayHdrScreen = dag.camera().worldToScreen(rightBay.x() + 10.0f, rightBay.y() + 6.0f);
            assertNotNull(dag.richTooltipAt(rightBayHdrScreen[0], rightBayHdrScreen[1]), "right bay header must show output bay tooltip");

            // 2d. Inner step card -> its own step tooltip
            DagNodeBox innerCard = expandedBox.innerLoopNodes().get(0);
            float[] innerScreen = dag.camera().worldToScreen(innerCard.centerX(), innerCard.y() + 8.0f);
            assertNotNull(dag.richTooltipAt(innerScreen[0], innerScreen[1]), "inner card must show its own tooltip");

            // 2e. Blank background space inside expanded chamber (top-right corridor above inner card & bays) -> NULL!
            float blankWx = expandedBox.maxX() - 18.0f;
            float blankWy = expandedBox.y() + CycleChamberGeometry.topBarHeight + 8.0f;
            float[] blankScreen = dag.camera().worldToScreen(blankWx, blankWy);
            assertNull(
                dag.richTooltipAt(blankScreen[0], blankScreen[1]),
                "blank interior space inside expanded loop subgraph must NOT trigger any tooltip"
            );
        } finally {
            scene.destroy();
        }
    }

    @Test
    void collapsedCycleCardEnablesScrollOnlyWhenInputsOrOutputsOverflow() {
        ComponentStackKey seed = OfflineContentTypes.item("test:catalyst_seed");
        MachineEntry reactor = OfflineContentTypes.machine("test:reactor");

        // 1. Small cycle (1 feed, 1 net output): fits easily -> zero scroll enabled.
        ComponentStackKey smallFeed = OfflineContentTypes.item("test:small_feed");
        ComponentStackKey smallOut = OfflineContentTypes.item("test:small_out");
        CompiledRecipeKey smallKey = SpatialDagFixtures.key("test:reactor", "small_loop");
        CompiledRecipe smallRec = recipe(
            0,
            smallKey,
            List.of(
                new InputSlot(0, 1L, Optional.empty(), List.of(seed), SlotMatchMode.identity),
                new InputSlot(1, 1L, Optional.empty(), List.of(smallFeed), SlotMatchMode.identity)
            ),
            List.of(new OutputSlot(seed, 1L), new OutputSlot(smallOut, 1L)),
            reactor
        );
        CompiledRecipeGraph smallGraph = SpatialDagFixtures.graphOf(smallRec);
        CraftStep smallInner = craft(
            "s1",
            smallKey,
            1L,
            reactor,
            Map.of(0, new SlotBinding(seed, List.of()), 1, new SlotBinding(smallFeed, List.of()))
        );
        CycleLoopStep smallLoop = new CycleLoopStep(
            "loop_small",
            List.of(),
            new CompiledCycleMacroKey("macro_small"),
            2L,
            Map.of(seed, 1L),
            List.of(smallInner),
            Map.of(smallFeed, -1L, smallOut, 1L),
            new CostVector(1.0, 2.0, 0.0, 0.0, 0.0)
        );
        PlanDagLayoutResult smallLayout = PlanDagLayout.compute(
            SpatialDagFixtures.plan("small-plan", List.of(smallLoop), List.of()),
            null,
            smallGraph,
            DagLayoutMode.horizontalLr,
            Set.of(),
            Map.of(),
            Set.of()
        );
        DagNodeBox smallBox = smallLayout.nodes().get(0);
        StepNodeCardRenderer.StepVisuals smallVis = StepNodeCardRenderer.resolve(smallLoop, smallGraph, null, false);
        StepNodeCardRenderer.CardScrollRegions smallRegions = StepNodeCardRenderer.scrollRegions(smallBox, smallVis, null);
        assertEquals(0.0f, smallRegions.inputMaxScroll(), "small loop feed well must not enable scroll");
        assertEquals(0.0f, smallRegions.outputMaxScroll(), "small loop output well must not enable scroll");

        // 2. Large cycle (9 feeds, 9 net outputs): overflows both wells -> enables adaptive scroll with zero +N truncation.
        List<ComponentStackKey> feeds = new ArrayList<>();
        List<ComponentStackKey> outs = new ArrayList<>();
        List<InputSlot> inSlots = new ArrayList<>();
        Map<Integer, SlotBinding> bindings = new LinkedHashMap<>();
        inSlots.add(new InputSlot(0, 1L, Optional.empty(), List.of(seed), SlotMatchMode.identity));
        bindings.put(0, new SlotBinding(seed, List.of()));
        Map<ComponentStackKey, Long> netDelta = new LinkedHashMap<>();
        for (int i = 0; i < 9; i++) {
            ComponentStackKey f = OfflineContentTypes.item("test:feed_" + i);
            feeds.add(f);
            inSlots.add(new InputSlot(i + 1, 1L, Optional.empty(), List.of(f), SlotMatchMode.identity));
            bindings.put(i + 1, new SlotBinding(f, List.of()));
            netDelta.put(f, -1L);
        }
        List<OutputSlot> outSlots = new ArrayList<>();
        outSlots.add(new OutputSlot(seed, 1L));
        for (int i = 0; i < 9; i++) {
            ComponentStackKey o = OfflineContentTypes.item("test:out_" + i);
            outs.add(o);
            outSlots.add(new OutputSlot(o, 1L));
            netDelta.put(o, 1L);
        }
        CompiledRecipeKey largeKey = SpatialDagFixtures.key("test:reactor", "large_loop");
        CompiledRecipe largeRec = recipe(0, largeKey, inSlots, outSlots, reactor);
        CompiledRecipeGraph largeGraph = SpatialDagFixtures.graphOf(largeRec);
        CraftStep largeInner = craft("l1", largeKey, 1L, reactor, bindings);
        CycleLoopStep largeLoop = new CycleLoopStep(
            "loop_large",
            List.of(),
            new CompiledCycleMacroKey("macro_large"),
            3L,
            Map.of(seed, 1L),
            List.of(largeInner),
            netDelta,
            new CostVector(2.0, 5.0, 0.0, 0.0, 0.0)
        );
        ProductionPlan largePlan = SpatialDagFixtures.plan("large-plan", List.of(largeLoop), List.of());
        PlanDagLayoutResult largeLayout = PlanDagLayout.compute(
            largePlan,
            null,
            largeGraph,
            DagLayoutMode.horizontalLr,
            Set.of(),
            Map.of(),
            Set.of()
        );
        DagNodeBox largeBox = largeLayout.nodes().get(0);
        StepNodeCardRenderer.StepVisuals largeVis = StepNodeCardRenderer.resolve(largeLoop, largeGraph, null, false);
        StepNodeCardRenderer.CardScrollRegions largeRegions = StepNodeCardRenderer.scrollRegions(largeBox, largeVis, null);
        assertTrue(largeRegions.inputMaxScroll() > 0.0f, "overflowing feed well must enable vertical scroll");
        assertTrue(largeRegions.outputMaxScroll() > 0.0f, "overflowing output well must enable vertical scroll");

        // Scrolling reveals the bottom entries for hit-testing (proving all 8 feeds & 6 outputs are accessible).
        DagHitTester.RectF feedBox = largeRegions.inputBox();
        StepNodeCardRenderer.CardSubRegion topHit = StepNodeCardRenderer.hitTestSubRegion(
            largeBox,
            largeVis,
            StepNodeCardRenderer.CardScrollOffsets.zero,
            null,
            feedBox.x() + 10.0f,
            feedBox.y() + 15.0f
        );
        assertNotNull(topHit);
        assertTrue(topHit instanceof StepNodeCardRenderer.CardSubRegion.ResourceSlot);
        assertEquals(feeds.get(0), ((StepNodeCardRenderer.CardSubRegion.ResourceSlot) topHit).resource());

        StepNodeCardRenderer.CardSubRegion scrolledHit = StepNodeCardRenderer.hitTestSubRegion(
            largeBox,
            largeVis,
            new StepNodeCardRenderer.CardScrollOffsets(largeRegions.inputMaxScroll(), largeRegions.outputMaxScroll(), 0.0f),
            null,
            feedBox.x() + 10.0f,
            feedBox.maxY() - 8.0f
        );
        assertNotNull(scrolledHit);
        assertTrue(scrolledHit instanceof StepNodeCardRenderer.CardSubRegion.ResourceSlot);
        int scrolledIndex = ((StepNodeCardRenderer.CardSubRegion.ResourceSlot) scrolledHit).index();
        assertTrue(scrolledIndex >= 4, "scrolled feed well must expose lower items instead of +N truncation, got idx=" + scrolledIndex);

        // Wheel events over the overflowing feed well are consumed by SpatialDagCanvasWidget card scroll.
        SpatialDagFixtures.RecordingHost host = new SpatialDagFixtures.RecordingHost(
            SpatialDagFixtures.snapshot(largePlan, DagLayoutMode.horizontalLr, Set.of(), Set.of())
        );
        SpatialDagCanvasWidget dag = SpatialDagCanvasWidget.create().host(host).graph(largeGraph);
        dag.embeddedInStageHeader(true);
        WidgetGroup<Widget> root = new WidgetGroup<>();
        root.useStyle(UIStyles.sizeOf(900, 650));
        root.addWidget(dag);
        Scene scene = new Scene(root);
        scene.init();
        scene.mount(SceneContext.create(new SceneHost() {
            @Override
            @SuppressWarnings("NullAway")
            public Font font() {
                return null;
            }

            @Override
            public int width() {
                return 900;
            }

            @Override
            public int height() {
                return 650;
            }
        }));
        try {
            scene.setLayoutArea(900, 650);
            scene.stabilize();
            scene.layout();
            root.applyLayout();
            DagNodeBox mountedBox = dag.dagLayout().nodes().get(0);
            dag.camera().setZoom(1.0f);
            dag.camera().centerOnWorld(mountedBox.centerX(), mountedBox.centerY(), 900, 650);
            StepNodeCardRenderer.CardScrollRegions mountedRegions = StepNodeCardRenderer.scrollRegions(
                mountedBox,
                StepNodeCardRenderer.resolve(largeLoop, largeGraph, null, false),
                null
            );
            float[] feedScreen = dag.camera().worldToScreen(
                mountedRegions.inputBox().centerX(),
                mountedRegions.inputBox().centerY()
            );
            assertTrue(
                dag.handleScroll(feedScreen[0], feedScreen[1], 0.0, -1.0, false, false),
                "mouse wheel over overflowing collapsed loop feed well must scroll the card"
            );
        } finally {
            scene.destroy();
        }
    }

    @Test
    void expandedLongWideLoopTooltipSupportsShiftPinVerticalAndHorizontalScrollWithoutTruncation() {
        MachineEntry lcr = OfflineContentTypes.machine("gtceu:large_chemical_reactor");
        List<CompiledRecipe> allRecipes = new ArrayList<>();
        List<CraftStep> innerSteps = new ArrayList<>();
        List<ComponentStackKey> chainTokens = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            chainTokens.add(OfflineContentTypes.item("test:stage_token_" + i));
        }

        Map<ComponentStackKey, Long> netDelta = new LinkedHashMap<>();
        List<ComponentStackKey> step0ExtraInputs = new ArrayList<>();
        List<ComponentStackKey> step0ExtraOutputs = new ArrayList<>();
        for (int stepIdx = 0; stepIdx < 12; stepIdx++) {
            ComponentStackKey curToken = chainTokens.get(stepIdx);
            ComponentStackKey nextToken = chainTokens.get((stepIdx + 1) % 12);
            List<InputSlot> ins = new ArrayList<>();
            Map<Integer, SlotBinding> binds = new LinkedHashMap<>();
            ins.add(new InputSlot(0, 1L, Optional.empty(), List.of(curToken), SlotMatchMode.identity));
            binds.put(0, new SlotBinding(curToken, List.of()));
            List<OutputSlot> outs = new ArrayList<>();
            outs.add(new OutputSlot(nextToken, 1L));

            // Step #1 has 10 total inputs and 8 total outputs (must horizontally scroll with zero +N truncation!).
            // Steps #2..#12 have 1 input and 1 output (must NOT add horizontal scrollbars!).
            if (stepIdx == 0) {
                for (int k = 0; k < 9; k++) {
                    ComponentStackKey f = OfflineContentTypes.item("test:reagent_" + k);
                    step0ExtraInputs.add(f);
                    ins.add(new InputSlot(k + 1, 2L, Optional.empty(), List.of(f), SlotMatchMode.identity));
                    binds.put(k + 1, new SlotBinding(f, List.of()));
                    netDelta.put(f, -2L);
                }
                for (int k = 0; k < 7; k++) {
                    ComponentStackKey p = OfflineContentTypes.item("test:product_" + k);
                    step0ExtraOutputs.add(p);
                    outs.add(new OutputSlot(p, 1L));
                    netDelta.put(p, 1L);
                }
            }
            CompiledRecipeKey rKey = SpatialDagFixtures.key("gtceu:large_chemical_reactor", "step_" + stepIdx);
            allRecipes.add(recipe(stepIdx, rKey, ins, outs, lcr));
            innerSteps.add(craft("st_" + stepIdx, rKey, 1L, lcr, binds));
        }
        CompiledRecipeGraph graph = SpatialDagFixtures.graphOf(allRecipes.toArray(new CompiledRecipe[0]));
        CycleLoopStep longLoop = new CycleLoopStep(
            "loop_mega",
            List.of(),
            new CompiledCycleMacroKey("macro_mega"),
            4L,
            Map.of(chainTokens.get(0), 1L),
            innerSteps,
            netDelta,
            new CostVector(8.0, 40.0, 0.0, 0.0, 0.0)
        );
        ProductionPlan plan = SpatialDagFixtures.plan("mega-loop-plan", List.of(longLoop), List.of());

        Set<String> expandedIds = new TreeSet<>(Set.of("loop_mega"));
        SpatialDagFixtures.RecordingHost host = new SpatialDagFixtures.RecordingHost(
            SpatialDagFixtures.snapshot(plan, DagLayoutMode.horizontalLr, Set.of(), expandedIds)
        );
        SpatialDagCanvasWidget dag = SpatialDagCanvasWidget.create().host(host).graph(graph);
        dag.embeddedInStageHeader(true);
        AtomicBoolean shiftHeld = new AtomicBoolean(false);
        OreUiRichTooltipOverlayWidget overlay = new OreUiRichTooltipOverlayWidget(
            () -> CirrusPalette.obsidianBlueprint,
            () -> false
        );
        overlay.setShiftHeldSupplier(shiftHeld::get);

        WidgetGroup<Widget> root = new WidgetGroup<>();
        root.useStyle(UIStyles.sizeOf(960, 680));
        root.addWidget(dag);
        root.addWidget(overlay);
        Scene scene = new Scene(root);
        scene.init();
        scene.mount(SceneContext.create(new SceneHost() {
            @Override
            @SuppressWarnings("NullAway")
            public Font font() {
                return null;
            }

            @Override
            public int width() {
                return 960;
            }

            @Override
            public int height() {
                return 680;
            }
        }));
        try {
            scene.setLayoutArea(960, 680);
            scene.stabilize();
            scene.layout();
            root.applyLayout();

            DagNodeBox expandedBox = dag.dagLayout().nodes().get(0);
            assertTrue(expandedBox.expandedLoop());
            dag.camera().setZoom(1.0f);
            dag.camera().centerOnWorld(expandedBox.x() + 28.0f, expandedBox.y() + 10.0f, 960, 680);

            float[] headerScreen = dag.camera().worldToScreen(expandedBox.x() + 28.0f, expandedBox.y() + 10.0f);
            OreUiRichTooltip tip = dag.richTooltipAt(headerScreen[0], headerScreen[1]);
            assertNotNull(tip, "expanded loop header must produce loop flow tooltip");
            assertTrue(tip.hasInteractiveRecipeFlow(), "loop flow tooltip must expose Shift-pinnable interactive RecipeFlowRows");
            assertTrue(tip.hasInteractiveContent());

            OreUiRichTooltip.Block.RecipeFlowRows flowBlock = tip.interactiveRecipeFlow();
            assertNotNull(flowBlock);
            assertEquals(12, flowBlock.rows().size());
            assertEquals(10, flowBlock.rows().get(0).inputs().size(), "step #1 must retain all 10 inputs without truncation");
            assertEquals(8, flowBlock.rows().get(0).outputs().size(), "step #1 must retain all 8 outputs without truncation");

            OreUiRichTooltipRenderer.RecipeRowsMetrics metrics = OreUiRichTooltipRenderer
                    .measureRecipeFlowRows(flowBlock, null, OreUiRichTooltipRenderer.maxWidth - OreUiRichTooltipRenderer.padX * 2);
            assertTrue(metrics.hasVerticalScrollbar(), "12-step loop (>8 visible) must enable vertical scrollbar");
            assertTrue(metrics.anyHorizontalOverflow(), "10-input / 8-output step must enable horizontal strip scroll");
            assertEquals(OreUiRichTooltipRenderer.recipeScrollRowHeight, metrics.rowHeight());

            // Verify hover sub-tooltips for the 10th input, 8th output, and machine.
            CycleTopologyModel.Analysis megaAnalysis = CycleTopologyModel.analyze(longLoop, graph);
            List<ComponentStackKey> orderedStep0Ins = List.copyOf(megaAnalysis.steps().get(0).inputsPerIter().keySet());
            List<ComponentStackKey> orderedStep0Outs = List.copyOf(megaAnalysis.steps().get(0).outputsPerIter().keySet());
            OreUiRichTooltip.RecipeFlowInteraction interaction = flowBlock.interaction();
            assertNotNull(interaction);
            OreUiRichTooltip lastInTip = interaction.tooltipForBadge(0, false, 9, flowBlock.rows().get(0).inputs().get(9));
            assertNotNull(lastInTip, "10th input badge must resolve a rich sub-tooltip");
            assertEquals(Component.literal(orderedStep0Ins.get(9).displayId()), lastInTip.subtitle());
            OreUiRichTooltip lastOutTip = interaction.tooltipForBadge(0, true, 7, flowBlock.rows().get(0).outputs().get(7));
            assertNotNull(lastOutTip, "8th output badge must resolve a rich sub-tooltip");
            assertEquals(Component.literal(orderedStep0Outs.get(7).displayId()), lastOutTip.subtitle());
            OreUiRichTooltip machineTip = interaction.tooltipForMachine(0, flowBlock.rows().get(0).machine());
            assertNotNull(machineTip, "step machine icon must resolve a rich sub-tooltip");
            assertEquals(Component.literal(lcr.contentKey().orElseThrow().displayId()), machineTip.subtitle());

            // Shift-pin lifecycle on OreUiRichTooltipOverlayWidget!
            shiftHeld.set(true);
            overlay.syncInteractivePinAt(Math.round(headerScreen[0]), Math.round(headerScreen[1]), null);
            assertTrue(overlay.isInteractiveTooltipPinned(), "holding Shift over expanded loop header must pin the flow tooltip");

            OreUiRichTooltipRenderer.RecipeFlowGeometry geom = overlay.pinnedRecipeFlowGeometry();
            assertNotNull(geom, "pinned flow tooltip must immediately provide RecipeFlowGeometry");
            assertTrue(geom.isVerticallyScrollable(), "12-step pinned flow tooltip must be vertically scrollable");
            assertNotNull(geom.verticalScrollbarRect());

            // Row 0's input & output strips must be horizontally scrollable; Row 1's must NOT!
            OreUiRichTooltipRenderer.RecipeStripGeometry row0In = geom.visibleStrips().stream()
                    .filter(s -> s.rowIndex() == 0 && !s.output())
                    .findFirst()
                    .orElseThrow();
            OreUiRichTooltipRenderer.RecipeStripGeometry row0Out = geom.visibleStrips().stream()
                    .filter(s -> s.rowIndex() == 0 && s.output())
                    .findFirst()
                    .orElseThrow();
            OreUiRichTooltipRenderer.RecipeStripGeometry row1In = geom.visibleStrips().stream()
                    .filter(s -> s.rowIndex() == 1 && !s.output())
                    .findFirst()
                    .orElseThrow();
            assertTrue(row0In.isScrollable(), "row 0 (10 inputs) must have horizontal scroll");
            assertNotNull(row0In.scrollbarRect());
            assertTrue(row0Out.isScrollable(), "row 0 (8 outputs) must have horizontal scroll");
            assertNotNull(row0Out.scrollbarRect());
            assertFalse(row1In.isScrollable(), "row 1 (1 input) must NOT have horizontal scroll");
            assertNull(row1In.scrollbarRect(), "row 1 (1 input) must NOT render a horizontal scrollbar");

            // Verify all 10 inputs & 8 outputs on row 0 are hit-testable via horizontal scroll (0 -> maxScrollPx).
            Rect r0InRect = row0In.stripRect();
            assertEquals(0, row0In.badgeIndexAtPx(r0InRect.x() + 4, r0InRect.y() + 4, 0f));
            assertEquals(9, row0In.badgeIndexAtPx(r0InRect.right() - 4, r0InRect.y() + 4, row0In.maxScrollPx()));
            Rect r0OutRect = row0Out.stripRect();
            assertEquals(0, row0Out.badgeIndexAtPx(r0OutRect.x() + 4, r0OutRect.y() + 4, 0f));
            assertEquals(7, row0Out.badgeIndexAtPx(r0OutRect.right() - 4, r0OutRect.y() + 4, row0Out.maxScrollPx()));

            // Wheel scroll over row 0's input strip scrolls horizontally FIRST without moving vertical scroll.
            assertTrue(overlay.scrollPinnedAt(r0InRect.x() + 8, r0InRect.y() + 8, 0.0, -1.0));
            assertTrue(overlay.pinnedRecipeFlowRowScrollX(0, false) > 0f, "wheel over overflowing input strip must scroll it horizontally");
            assertEquals(0f, overlay.pinnedRecipeFlowScrollY(), "horizontal strip scroll must not shift vertical list while strip has room");

            // Wheel scroll over row 1 (non-overflowing) scrolls the 12-step list vertically!
            Rect r1InRect = row1In.stripRect();
            assertTrue(overlay.scrollPinnedAt(r1InRect.x() + 4, r1InRect.y() + 4, 0.0, -1.0));
            assertTrue(overlay.pinnedRecipeFlowScrollY() > 0f, "wheel outside overflowing strips must scroll the loop steps vertically");

            // Releasing Shift immediately unpins the tooltip.
            shiftHeld.set(false);
            overlay.syncInteractivePinAt(Math.round(headerScreen[0]), Math.round(headerScreen[1]), null);
            assertFalse(overlay.isInteractiveTooltipPinned(), "releasing Shift must unpin the loop flow tooltip");
        } finally {
            scene.destroy();
        }
    }
}
