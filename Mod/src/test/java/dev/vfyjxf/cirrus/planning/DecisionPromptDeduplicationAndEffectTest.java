package dev.vfyjxf.cirrus.planning;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionKind;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.cost.PreferenceModifiers;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledCycleMacro;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.CoupledComponent;
import dev.vfyjxf.cirrus.api.planning.graph.EquivalenceClass;
import dev.vfyjxf.cirrus.api.planning.graph.GraphCompilationStats;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.MachineRequirement;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.QuerySubgraph;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.graph.SccTopology;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmission;
import dev.vfyjxf.cirrus.api.planning.human.AnswerPromptFeedback;
import dev.vfyjxf.cirrus.api.planning.human.DecisionOption;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPrompt;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPromptKind;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.OverrideStockFeedback;
import dev.vfyjxf.cirrus.api.planning.human.QuestionKey;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.human.VoIEstimate;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PreparationSummary;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningSession;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.human.DecisionPointDetector;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.core.service.DefaultPlanningService;
import dev.vfyjxf.cirrus.ui.workbench.state.PromptSubjectResolver;
import dev.vfyjxf.cirrus.ui.workbench.state.ResolvedPrompt;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.compile;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.generousBudget;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.item;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.machine;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.out;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.rec;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.request;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.slot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DecisionPromptDeduplicationAndEffectTest {

    private static final QuerySubgraph emptySubgraph = new QuerySubgraph() {
        @Override
        public List<ComponentStackKey> activeNodes() {
            return List.of();
        }

        @Override
        public List<CompiledRecipe> activeRecipes() {
            return List.of();
        }

        @Override
        public int acquisitionTierOf(ComponentStackKey resource) {
            return 0;
        }

        @Override
        public List<EquivalenceClass> reducedCandidates(int recipeCompactId, int slotIndex) {
            return List.of();
        }

        @Override
        public List<CoupledComponent> coupledComponents() {
            return List.of();
        }

        @Override
        public int collapsedOrCandidateCount() {
            return 0;
        }

        @Override
        public boolean truncatedByBudget() {
            return false;
        }
    };

    @Test
    void detectorEmitsAtMostOnePromptPerCanonicalResourceAcrossKinds() {
        ComponentStackKey crystal = item("mod:rare_crystal");
        ComponentStackKey dust = item("mod:crystal_dust");
        CompiledRecipeKey recKeyA = new CompiledRecipeKey(
            Namespace.parse("mod:unverified"),
            Optional.of(ResourceLocation.parse("mod:make_crystal_a")),
            101L
        );
        CompiledRecipeKey recKeyB = new CompiledRecipeKey(
            Namespace.parse("mod:unverified"),
            Optional.of(ResourceLocation.parse("mod:make_crystal_b")),
            102L
        );
        CompiledRecipe recA = new CompiledRecipe(
            0,
            recKeyA,
            RecipeRole.standardProduction,
            List.of(new InputSlot(0, 1L, Optional.empty(), List.of(dust), SlotMatchMode.identity)),
            List.of(),
            List.of(new OutputSlot(crystal, 1L)),
            new MachineRequirement(Optional.empty(), List.of(), true),
            Map.of(),
            RecipeAdvisory.discouraged,
            Set.of(),
            Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierC,
            0.3,
            Optional.empty()
        );
        CompiledRecipe recB = new CompiledRecipe(
            1,
            recKeyB,
            RecipeRole.standardProduction,
            List.of(new InputSlot(0, 2L, Optional.empty(), List.of(dust), SlotMatchMode.identity)),
            List.of(),
            List.of(new OutputSlot(crystal, 1L)),
            new MachineRequirement(Optional.empty(), List.of(), true),
            Map.of(),
            RecipeAdvisory.discouraged,
            Set.of(),
            Set.of(CanonicalRecipeTag.normalProduction),
            RecipeEvidenceTier.tierC,
            0.3,
            Optional.empty()
        );
        CompiledRecipeGraph graph = graphOf(recA, recB);

        AcquireStep acq = new AcquireStep(
            "s-acq",
            List.of(),
            crystal,
            16L,
            AcquisitionKind.manualGather,
            new CostVector(30.0, 0.0, 0.0, 25.0, 1.0, 20.0)
        );
        CraftStep craftA = new CraftStep(
            "s-ca",
            List.of(),
            recKeyA,
            1L,
            Optional.empty(),
            false,
            Map.of(0, new SlotBinding(dust, List.of())),
            Map.of(0, crystal),
            new CostVector(5.0, 5.0, 0.0, 5.0, 1.0)
        );
        CraftStep craftB = new CraftStep(
            "s-cb",
            List.of(),
            recKeyB,
            1L,
            Optional.empty(),
            false,
            Map.of(0, new SlotBinding(dust, List.of())),
            Map.of(),
            new CostVector(5.0, 5.0, 0.0, 5.0, 1.0)
        );
        ProductionPlan plan = new ProductionPlan(
            "p1",
            "strategy.balanced",
            List.of(acq, craftA, craftB),
            PreparationSummary.empty,
            List.of(),
            new CostVector(40.0, 10.0, 0.0, 35.0, 3.0, 20.0),
            new VerificationCertificate(true, true, true, true, true, true, List.of())
        );
        PlanningRequest req = request(
            graph,
            List.of(new TargetDemand(crystal, 16L)),
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            DefaultHumanGuidanceView.empty(),
            PlanningProfile.defaultBalanced(),
            generousBudget()
        );

        DecisionPointDetector detector = new DecisionPointDetector();
        List<DecisionPrompt> prompts = detector.detect(req, List.of(plan), emptySubgraph, graph);
        assertEquals(
            1,
            prompts.size(),
            "same item across supply, catalyst, and 2 unverified recipes must deduplicate to 1 prompt"
        );

        DecisionPrompt dupSupply = new DecisionPrompt(
            "prompt:supply:" + crystal.canonicalKey(),
            new QuestionKey(DecisionPromptKind.baseOrSupplyBoundary, crystal.canonicalKey(), GuidanceScope.worldSave, 0L),
            DecisionPromptKind.baseOrSupplyBoundary,
            "cirrus.prompt.supply_boundary.title",
            "cirrus.prompt.supply_boundary.explanation",
            0.8,
            VoIEstimate.zero,
            GuidanceScope.worldSave,
            List.of(
                new DecisionOption(
                    "set_world_base",
                    "cirrus.prompt.supply_boundary.option.set_base",
                    CostVector.zero,
                    List.of(new ResourceRule("r-sup", GuidanceScope.worldSave, RuleStrength.hardPin, crystal, true))
                ),
                new DecisionOption(
                    "keep_expanded",
                    "cirrus.prompt.supply_boundary.option.keep_expanded",
                    CostVector.zero,
                    List.of()
                )
            )
        );
        DecisionPrompt dupRecipe = new DecisionPrompt(
            "prompt:unverified:" + recKeyA.shortString(),
            new QuestionKey(DecisionPromptKind.suspiciousJeiVerify, recKeyA.shortString(), GuidanceScope.modpackDefault, 0L),
            DecisionPromptKind.suspiciousJeiVerify,
            "cirrus.prompt.unverified_recipe.title",
            "cirrus.prompt.unverified_recipe.explanation",
            0.7,
            VoIEstimate.zero,
            GuidanceScope.modpackDefault,
            List.of(
                new DecisionOption(
                    "confirm_trusted",
                    "cirrus.prompt.unverified_recipe.option.confirm_trusted",
                    CostVector.zero,
                    List.of(new RecipeRule("r-rec", GuidanceScope.modpackDefault, RuleStrength.softPrefer, recKeyA))
                ),
                new DecisionOption(
                    "forbid_recipe",
                    "cirrus.prompt.unverified_recipe.option.forbid",
                    CostVector.zero,
                    List.of(new RecipeRule("r-forbid", GuidanceScope.modpackDefault, RuleStrength.hardBan, recKeyA))
                )
            )
        );
        List<ResolvedPrompt> resolved = PromptSubjectResolver.resolveAll(List.of(dupSupply, dupRecipe), plan, graph);
        assertEquals(1, resolved.size(), "PromptSubjectResolver must deduplicate prompts targeting the same display item");
    }

    @Test
    void declareOwnedAndOverrideStockAndAnswerPromptActuallyDismissAndRefinePlan() {
        ComponentStackKey ore = item("minecraft:diamond_ore");
        ComponentStackKey plate = item("mod:heavy_plate");
        MachineEntry press = machine("mod:heavy_press");
        CompiledRecipeGraph graph = compile(
            List.of(
                rec(
                    "mod:pressing",
                    "press_plate",
                    List.of("mod:heavy_press"),
                    List.of(slot(ore, 2)),
                    List.of(out(plate, 1))
                )
            )
        );
        PlanningProfile ignoreStockProfile = PlanningProfile.defaultBalanced()
                .withModifiers(PreferenceModifiers.defaults.withStockMode(PreferenceModifiers.StockReferenceMode.ignore));
        PlanningRequest req = request(
            graph,
            List.of(new TargetDemand(plate, 2L)),
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            DefaultHumanGuidanceView.empty(),
            ignoreStockProfile,
            generousBudget()
        );

        DefaultPlanningService svc = new DefaultPlanningService(graph);
        try (PlanningSession session = svc.openSession(req)) {
            PlanningResult r0 = session.currentResult();
            assertFalse(r0.paretoPlans().isEmpty());
            assertTrue(r0.paretoPlans().get(0).preparation().machinesToProvision().containsKey(press));

            // 1. Declaring owned machine dismisses machine prompt and removes ProvisionMachineStep.
            PlanningResult r1 = session.refine(new DeclareOwnedMachineFeedback(press, 1, false));
            assertTrue(r1.paretoPlans().get(0).preparation().machinesToProvision().isEmpty());
            for (DecisionPrompt p : r1.decisionPrompts()) {
                assertFalse(p.kind() == DecisionPromptKind.machineAvailability, "owned machine prompt must be dismissed");
            }

            // 2. Overriding stock must take effect even if initial profile ignored stock!
            PlanningResult r2 = session.refine(new OverrideStockFeedback(ore, 100L));
            assertFalse(r2.paretoPlans().isEmpty());
            assertTrue(
                r2.paretoPlans().get(0).preparation().toAcquireFromWorld().isEmpty(),
                "explicit stock override must satisfy raw acquisition even when initial stockMode was ignore"
            );

            // 3. Answering an already-dismissed or stale promptId must not throw and break the session.
            PlanningResult r3 = session.refine(new AnswerPromptFeedback("prompt:stale:missing", "any", false));
            assertFalse(r3.paretoPlans().isEmpty());
        }
    }

    private static CompiledRecipeGraph graphOf(CompiledRecipe... recipes) {
        Map<CompiledRecipeKey, CompiledRecipe> byKey = new TreeMap<>();
        for (CompiledRecipe recipe : recipes) {
            byKey.put(recipe.key(), recipe);
        }
        return new CompiledRecipeGraph() {
            @Override
            public long catalogVersion() {
                return 1L;
            }

            @Override
            public SystemAdmission admissionOf(Namespace systemId) {
                return SystemAdmission.enabled;
            }

            @Override
            public List<CompiledRecipe> producersOf(ComponentStackKey output) {
                List<CompiledRecipe> producers = new ArrayList<>();
                for (CompiledRecipe recipe : byKey.values()) {
                    for (OutputSlot slot : recipe.outputs()) {
                        if (slot.resource().equals(output)) {
                            producers.add(recipe);
                            break;
                        }
                    }
                }
                return producers;
            }

            @Override
            public List<CompiledRecipe> consumersOf(ComponentStackKey input) {
                List<CompiledRecipe> consumers = new ArrayList<>();
                for (CompiledRecipe recipe : byKey.values()) {
                    for (InputSlot slot : recipe.inputs()) {
                        if (slot.candidates().contains(input)) {
                            consumers.add(recipe);
                            break;
                        }
                    }
                }
                return consumers;
            }

            @Override
            public List<CompiledCycleMacro> cycleMacrosProducing(ComponentStackKey output) {
                return List.of();
            }

            @Override
            public Optional<CompiledRecipe> recipeByCompactId(int compactId) {
                for (CompiledRecipe recipe : byKey.values()) {
                    if (recipe.compactId() == compactId) {
                        return Optional.of(recipe);
                    }
                }
                return Optional.empty();
            }

            @Override
            public Optional<CompiledRecipe> recipeByKey(CompiledRecipeKey key) {
                return Optional.ofNullable(byKey.get(key));
            }

            @Override
            public Set<ComponentStackKey> allProducibleResources() {
                return Set.of();
            }

            @Override
            public SccTopology sccTopology() {
                return new SccTopology() {
                    @Override
                    public int sccIdOf(ComponentStackKey resource) {
                        return 0;
                    }

                    @Override
                    public int sccSize(int sccId) {
                        return 0;
                    }

                    @Override
                    public boolean isInNonTrivialScc(ComponentStackKey resource) {
                        return false;
                    }

                    @Override
                    public Set<ComponentStackKey> membersOfScc(int sccId) {
                        return Set.of();
                    }

                    @Override
                    public int largestSccSize() {
                        return 0;
                    }
                };
            }

            @Override
            public GraphCompilationStats stats() {
                return new GraphCompilationStats(0, byKey.size(), 0, 0, 0, 0, 0, 0);
            }
        };
    }
}
