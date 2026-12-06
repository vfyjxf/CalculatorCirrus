package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.OwnedMachineGroup;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.human.AnswerPromptFeedback;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPrompt;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.OverrideStockFeedback;
import dev.vfyjxf.cirrus.api.planning.human.PinResourceRecipeFeedback;
import dev.vfyjxf.cirrus.api.planning.human.RejectStepFeedback;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningSession;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.graph.MachineCapabilityGroups;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedCompiledGraphView;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RecipeGraphPurifier;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig.StrategyPreset;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig.ThroughputConfig;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfileStore;
import dev.vfyjxf.cirrus.ui.workbench.chrome.ChromeProfiles;
import dev.vfyjxf.cirrus.ui.workbench.hosts.ShellSettingsHost;
import dev.vfyjxf.cirrus.ui.workbench.settings.SettingsHost;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 3 integration tests verifying {@link CirrusPlanningService}, {@link PurifiedCompiledGraphView},
 * composable {@link StrategyConfig} custom presets, interactive prompt writeback into Layer 2
 * {@link WorldPlanningProfileStore}, and multi-profile JSON import/export via {@link ShellSettingsHost}.
 */
class CirrusPlanningServiceUiTest {

    private static final Namespace craftingSys = Namespace.ofMc("crafting");
    private static final Namespace smeltingSys = Namespace.ofMc("smelting");
    private static final Namespace crushingSys = Namespace.of("testmod", "crushing");

    private static ComponentStackKey item(String ns, String path) {
        return OfflineContentTypes.item(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    private static MachineEntry machine(String ns, String path) {
        return OfflineContentTypes.machine(ResourceLocation.fromNamespaceAndPath(ns, path));
    }

    @Test
    void serviceSessionRefinesPromptsPinsBansStockAndPersistsToLayer2ProfileStore() {
        ComponentStackKey rawIron = item("minecraft", "raw_iron");
        ComponentStackKey baseSteel = item("testmod", "base_steel");
        ComponentStackKey ironIngot = item("minecraft", "iron_ingot");
        ComponentStackKey crusherItem = item("testmod", "crusher");
        MachineEntry furnaceMachine = machine("minecraft", "furnace");
        MachineEntry crusherMachine = machine("testmod", "crusher");

        RawRecipeGraph.Builder b = RawRecipeGraph.builder(42L);
        int rawId = b.internResource(rawIron);
        int steelId = b.internResource(baseSteel);
        int ingotId = b.internResource(ironIngot);
        int crusherId = b.internResource(crusherItem);

        b.addRecipe(
            smeltingSys,
            Optional.of(ResourceLocation.fromNamespaceAndPath("testmod", "smelt_iron")),
            MachineCapabilityGroups.capabilityOf(smeltingSys),
            List.of(furnaceMachine),
            false,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            List.of(new ConsumedInputSlot(Optional.empty(), new int[]{rawId}, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(new OutputSlot(ingotId, 1L, 1.0f)),
            200L,
            0L,
            101L,
            false
        );
        b.addRecipe(
            crushingSys,
            Optional.of(ResourceLocation.fromNamespaceAndPath("testmod", "crush_iron")),
            MachineCapabilityGroups.capabilityOf(crushingSys),
            List.of(crusherMachine),
            false,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            List.of(new ConsumedInputSlot(Optional.empty(), new int[]{rawId}, 1L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(new OutputSlot(ingotId, 2L, 1.0f)),
            100L,
            0L,
            102L,
            false
        );
        b.addRecipe(
            craftingSys,
            Optional.of(ResourceLocation.fromNamespaceAndPath("testmod", "craft_crusher")),
            MachineCapabilityGroups.capabilityOf(craftingSys),
            List.of(),
            true,
            RecipeEvidenceTier.tierA,
            1.0,
            Set.of(),
            List.of(new ConsumedInputSlot(Optional.empty(), new int[]{steelId}, 28L, SlotMatchMode.identity, Optional.empty())),
            List.of(),
            List.of(new OutputSlot(crusherId, 1L, 1.0f)),
            0L,
            0L,
            103L,
            false
        );

        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(b.build());
        CompiledRecipeGraph view = PurifiedCompiledGraphView.of(purified);

        // Verify PurifiedCompiledGraphView indexes recipes & preserves exact sourceRef for JEI preview lookup!
        List<CompiledRecipe> ingotProds = view.producersOf(ironIngot);
        assertEquals(2, ingotProds.size());
        CompiledRecipe crushRecipe = ingotProds.stream()
                .filter(r -> r.key().systemId().equals(crushingSys))
                .findFirst()
                .orElseThrow();
        assertEquals(102L, view.sourceRefOf(crushRecipe.compactId()));
        assertTrue(view.recipeByKey(crushRecipe.key()).isPresent());

        WorldPlanningProfileStore store = WorldPlanningProfileStore.createDetached();
        store.putProfile(
            WorldPlanningProfile.builder(WorldPlanningProfile.defaultProfileId)
                    .promoteBaseSource(rawIron)
                    .promoteBaseSource(baseSteel)
                    .ownMachine(furnaceMachine, 1)
                    .ownMachineCapability(MachineCapabilityGroups.capabilityOf(smeltingSys), 1)
                    .build()
        );

        CirrusPlanningService service = new CirrusPlanningService(purified, view, store, null, null);
        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            new FacilitySnapshot(
                List.of(new OwnedMachineGroup(furnaceMachine, MachineCapabilityGroups.capabilityOf(smeltingSys), 1, 1.0, false)),
                List.of(),
                List.of(),
                Set.of()
            ),
            new DefaultAcquisitionOracle(view),
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault
        );

        // Close-cost interactive query triggers NeedsDecision -> PlanningStatus.conditional with preview + prompt!
        PlanningProfile closeProfile = PlanningProfile.fromStrategy(
            "balanced",
            "Balanced",
            StrategyConfig.builder().closeCostRatioThreshold(0.20).build()
        );
        PlanningBudget interactiveBudget = new PlanningBudget(
            Duration.ofSeconds(2),
            Duration.ofSeconds(5),
            2000,
            4000,
            3,
            3,
            true,
            true
        );
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(ironIngot, 60L)),
            ctx,
            closeProfile,
            interactiveBudget
        );

        try (PlanningSession session = service.openSession(req)) {
            PlanningResult initial = session.currentResult();
            assertEquals(PlanningStatus.conditional, initial.status(), "Close-cost routes must surface interactive conditional prompt");
            assertFalse(initial.decisionPrompts().isEmpty());
            assertFalse(initial.conditionalPlans().isEmpty());

            DecisionPrompt prompt = initial.decisionPrompts().get(0);
            assertTrue(prompt.routeFork().isPresent(), "Projected decision prompt must carry structured RouteForkDescriptor");
            String crushOptId = prompt.options().stream()
                    .filter(o -> o.optionId().contains("crushing"))
                    .findFirst()
                    .orElseThrow()
                    .optionId();

            // Answering the prompt with persistToWorld=true writes back into Layer 2 WorldPlanningProfileStore!
            PlanningResult afterAnswer = session.refine(new AnswerPromptFeedback(prompt.promptId(), crushOptId, true));
            assertEquals(PlanningStatus.feasible, afterAnswer.status());
            assertEquals(1, afterAnswer.paretoPlans().size());
            assertTrue(store.activeProfile().pinnedRecipes().contains(crushRecipe.key()));

            // Undo restores conditional state; redo restores feasible plan!
            assertEquals(PlanningStatus.conditional, session.undo().status());
            assertEquals(PlanningStatus.feasible, session.redo().status());

            // DeclareOwnedMachineFeedback eliminates crusher provisioning step & persists to store!
            PlanningResult afterOwn = session.refine(new DeclareOwnedMachineFeedback(crusherMachine, 1, true));
            assertEquals(PlanningStatus.feasible, afterOwn.status());
            assertTrue(afterOwn.paretoPlans().get(0).preparation().machinesToProvision().isEmpty());
            assertEquals(1, store.activeProfile().ownedMachines().getOrDefault(crusherMachine, 0));

            // OverrideStockFeedback reduces raw_iron acquisition!
            PlanningResult afterStock = session.refine(new OverrideStockFeedback(ironIngot, 40L));
            assertEquals(PlanningStatus.feasible, afterStock.status());
            assertEquals(10L, afterStock.paretoPlans().get(0).preparation().toAcquireFromWorld().amountOf(rawIron));

            // RejectStepFeedback bans crushing route; session falls back to smelting cleanly!
            ProductionPlan cur = afterStock.paretoPlans().get(0);
            CraftStep crushStep = cur.steps().stream()
                    .filter(CraftStep.class::isInstance)
                    .map(CraftStep.class::cast)
                    .findFirst()
                    .orElseThrow();
            PlanningResult afterReject = session.refine(new RejectStepFeedback(cur.planId(), crushStep.stepId(), false, false));
            assertEquals(PlanningStatus.feasible, afterReject.status());
            CraftStep smeltStep = afterReject.paretoPlans().get(0).steps().stream()
                    .filter(CraftStep.class::isInstance)
                    .map(CraftStep.class::cast)
                    .findFirst()
                    .orElseThrow();
            assertEquals(smeltingSys, smeltStep.recipeKey().systemId());

            // PinResourceRecipeFeedback pins crushing back in session!
            PlanningResult afterPin = session.refine(new PinResourceRecipeFeedback(ironIngot, crushRecipe.key(), false));
            assertEquals(PlanningStatus.feasible, afterPin.status());
        }
    }

    @Test
    void composableStrategyCustomPresetsAndWorldProfileJsonRoundTripViaSettingsHost() {
        ShellSettingsHost host = new ShellSettingsHost(
            new SettingsHost.Detached(msg -> {}, Path.of("logs")),
            msg -> {}
        );

        StrategyConfig customCfg = StrategyConfig.builder()
                .allowBuildNewChannels(false)
                .materialWeight(2.2)
                .newChannelSetupWeight(1.7)
                .allowExoticTransmutation(true)
                .closeCostRatioThreshold(0.10)
                .throughputConfig(new ThroughputConfig(0.5, 2))
                .build();
        StrategyPreset preset = ChromeProfiles.saveCustomPreset("Factory Eco", customCfg);
        assertEquals("Factory Eco", preset.displayName());
        assertEquals(customCfg, preset.config());

        PlanningProfile prof = PlanningProfile.fromPreset(preset);
        assertEquals(customCfg, prof.strategy());
        assertFalse(prof.strategy().allowBuildNewChannels());
        assertTrue(prof.strategy().allowExoticTransmutation());
        assertEquals(0.5, prof.strategy().throughputConfig().orElseThrow().targetCraftsPerSecond());

        // Multi-profile JSON export/import round-trip on ShellSettingsHost!
        ResourceLocation speedrunId = ResourceLocation.fromNamespaceAndPath("modpack", "speedrun");
        WorldPlanningProfile speedrunProfile = WorldPlanningProfile.builder(speedrunId)
                .displayName("Speedrun")
                .promoteBaseSource(item("minecraft", "oak_log"))
                .strategy(customCfg)
                .saveStrategyPreset(preset)
                .build();
        WorldPlanningProfileStore store = host.profileStore();
        store.putProfile(speedrunProfile);
        assertTrue(host.switchWorldProfile(speedrunId));
        assertEquals(speedrunId, host.activeWorldProfile().profileId());

        String exportedJson = host.exportActiveProfileJson().result().orElseThrow();
        WorldPlanningProfile reimported = WorldPlanningProfileStore.parseProfileJsonString(exportedJson).result().orElseThrow();
        assertEquals(speedrunProfile, reimported);
    }
}
