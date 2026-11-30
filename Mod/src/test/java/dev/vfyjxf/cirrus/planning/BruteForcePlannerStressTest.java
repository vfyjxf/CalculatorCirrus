package dev.vfyjxf.cirrus.planning;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOracle;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.ContextAttributeView;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.ObjectivePreset;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.cost.PreferenceModifiers;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.human.AnswerPromptFeedback;
import dev.vfyjxf.cirrus.api.planning.human.CostOverrideRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.OverrideStockFeedback;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.bridge.PlanningContextFactory;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultCostMetadataProvider;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import dev.vfyjxf.cirrus.planning.core.service.DefaultPlanningService;
import dev.vfyjxf.cirrus.planning.core.service.PlanningTraceRecorder;
import dev.vfyjxf.cirrus.planning.core.verify.DefaultPlanVerifier;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.compile;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.durabilityCatalyst;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.item;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.itemTag;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.out;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.slot;
import static dev.vfyjxf.cirrus.planning.PlanningTestSupport.tagSlot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Large-sample brute-force & metamorphic stress test suite for the planning engine:
 * 1. Full real Minecraft 1.21.1 vanilla recipe corpus (~1,300+ recipes, ~800+ producible items)
 * 2. Metamorphic partial-stock monotonicity fuzzing across real vanilla items & stock modes
 * 3. All presets x quantity scaling sweep
 * 4. Human guidance mutation fuzzing (bans, pins, treat-as-base, cost overrides)
 * 5. 120-seed adversarial synthetic graph fuzzer (multi-node SCCs, high-fanout tags, catalysts, machines, partial stock)
 */
class BruteForcePlannerStressTest {

    private static CompiledRecipeGraph vanillaGraph;
    private static PlanningContextFactory vanillaFactory;
    private static DefaultPlanningService vanillaService;
    private static DefaultPlanVerifier vanillaVerifier;
    private static List<ComponentStackKey> allProducibleVanillaItems;
    private static List<ComponentStackKey> feasibleVanillaItems;
    private static Map<ComponentStackKey, ProductionPlan> cleanVanillaPlans;
    private static List<String> corpusFailures;

    @BeforeAll
    static void loadFullVanillaCorpus() throws Exception {
        PlanningTraceRecorder.setFileOutputEnabled(false);
        List<RawRecipeRecord> records = loadVanilla1211RecipesFromClasspath();
        assertTrue(
            records.size() >= 900,
            () -> "Expected full vanilla 1.21.1 recipe corpus (>= 900 recipes), loaded only " + records.size()
        );
        vanillaGraph = compile(records);
        vanillaFactory = new PlanningContextFactory(vanillaGraph);
        vanillaService = new DefaultPlanningService(vanillaGraph);
        vanillaVerifier = new DefaultPlanVerifier(vanillaGraph, DefaultCostMetadataProvider.instance);

        allProducibleVanillaItems = List.copyOf(new TreeSet<>(vanillaGraph.allProducibleResources()));
        feasibleVanillaItems = new ArrayList<>();
        cleanVanillaPlans = new LinkedHashMap<>();

        List<String> failures = new ArrayList<>();
        int feasibleCount = 0;
        int infeasibleCount = 0;
        for (ComponentStackKey target : allProducibleVanillaItems) {
            PlanningRequest req = vanillaFactory.createRequest(target, 1L, null, null, null);
            PlanningResult res = vanillaService.planOnce(req);
            if (res.status() == PlanningStatus.feasible) {
                feasibleCount++;
                assertFalse(res.paretoPlans().isEmpty(), () -> "Feasible result had empty paretoPlans for " + target);
                for (ProductionPlan plan : res.paretoPlans()) {
                    var cert = vanillaVerifier.verify(plan, req);
                    if (!cert.valid()) {
                        failures.add("VERIFIER_FAIL " + target + ": " + cert.violations());
                    }
                }
                feasibleVanillaItems.add(target);
                cleanVanillaPlans.put(target, res.paretoPlans().get(0));
            } else {
                infeasibleCount++;
                // Check if any unmet reason is unexpected (protected rare like netherite/elytra/heavy_core is expected
                // when not certified natural, or budget/special recipes). Flag NO_SOURCE on normal producible items!
                var unmet = res.diagnostics().unmetResources();
                for (var e : unmet.entrySet()) {
                    if ("NO_SOURCE".equals(e.getValue())) {
                        failures.add(
                            "PRODUCIBLE_NO_SOURCE target=" + target + " status=" + res.status() + " unmet=" + unmet
                        );
                    }
                }
            }
        }
        System.out.printf(
            "[BruteForcePlannerStressTest] Vanilla 1.21.1 corpus: rawRecipes=%d, compiled=%d, producible=%d, feasible=%d, infeasible=%d, failures=%d%n",
            records.size(),
            vanillaGraph.stats().compiledRecipes(),
            allProducibleVanillaItems.size(),
            feasibleCount,
            infeasibleCount,
            failures.size()
        );
        corpusFailures = List.copyOf(failures);
        assertTrue(
            feasibleVanillaItems.size() >= 600,
            () -> "Expected >= 600 feasible vanilla items, got " + feasibleVanillaItems.size()
        );
    }

    @Test
    void vanillaFullCorpusKeyItemsAndVerifierHealth() {
        List<String> mustBeFeasible = List.of(
            "minecraft:campfire",
            "minecraft:soul_campfire",
            "minecraft:anvil",
            "minecraft:piston",
            "minecraft:sticky_piston",
            "minecraft:observer",
            "minecraft:hopper_minecart",
            "minecraft:blast_furnace",
            "minecraft:smoker",
            "minecraft:stonecutter",
            "minecraft:grindstone",
            "minecraft:smithing_table",
            "minecraft:lectern",
            "minecraft:scaffolding",
            "minecraft:crossbow",
            "minecraft:lantern",
            "minecraft:compass",
            "minecraft:clock",
            "minecraft:bookshelf",
            "minecraft:redstone_lamp",
            "minecraft:repeater",
            "minecraft:comparator",
            "minecraft:dispenser",
            "minecraft:dropper",
            "minecraft:daylight_detector",
            "minecraft:target",
            "minecraft:powered_rail",
            "minecraft:shield",
            "minecraft:loom",
            "minecraft:cartography_table",
            "minecraft:fletching_table",
            "minecraft:barrel",
            "minecraft:cauldron",
            "minecraft:jukebox",
            "minecraft:note_block",
            "minecraft:tnt",
            "minecraft:cake",
            "minecraft:enchanting_table",
            "minecraft:white_bed",
            "minecraft:red_bed",
            "minecraft:black_bed"
        );
        List<String> missing = new ArrayList<>();
        for (String id : mustBeFeasible) {
            ComponentStackKey k = realItem(id);
            if (!cleanVanillaPlans.containsKey(k)) {
                PlanningResult r = vanillaService.planOnce(vanillaFactory.createRequest(k, 1L, null, null, null));
                missing.add(id + " -> status=" + r.status() + " unmet=" + r.diagnostics().unmetResources());
            }
        }
        assertTrue(missing.isEmpty(), () -> "Key vanilla items were not feasible:\n" + String.join("\n", missing));
    }

    @Test
    void vanillaMetamorphicPartialStockMonotonicityFuzz() {
        Random rng = new Random(20261129L);
        List<ComponentStackKey> sample = pickDiverseVanillaSample(120, rng);
        List<String> violations = new ArrayList<>();
        int totalChecks = 0;

        PreferenceModifiers.StockReferenceMode[] modes = {
                PreferenceModifiers.StockReferenceMode.expectedFirst,
                PreferenceModifiers.StockReferenceMode.protectedStrict,
                PreferenceModifiers.StockReferenceMode.aggressiveClear
        };

        for (ComponentStackKey target : sample) {
            ProductionPlan baseline = cleanVanillaPlans.get(target);
            assertNotNull(baseline);

            // Collect intermediates & inputs actually touched by the baseline plan.
            Map<ComponentStackKey, Long> stepInputs = new LinkedHashMap<>();
            for (PlanStep s : baseline.steps()) {
                if (s instanceof CraftStep cs) {
                    var recOpt = vanillaGraph.recipeByKey(cs.recipeKey());
                    if (recOpt.isPresent()) {
                        var rec = recOpt.get();
                        for (int idx = 0; idx < rec.inputs().size(); idx++) {
                            var bind = cs.slotBindings().get(rec.inputs().get(idx).slotIndex());
                            if (bind != null) {
                                stepInputs.merge(bind.chosenResource(), rec.inputs().get(idx).amountPerBatch() * cs.batches(), Long::sum);
                            }
                        }
                    }
                } else if (s instanceof AcquireStep as) {
                    stepInputs.merge(as.resource(), as.amount(), Long::sum);
                }
            }
            if (stepInputs.isEmpty()) continue;

            List<Map.Entry<ComponentStackKey, Long>> entries = new ArrayList<>(stepInputs.entrySet());
            Collections.shuffle(entries, rng);

            // 1. Single-resource partial stock (1 and needed - 1) across stock modes.
            int singleLimit = Math.min(3, entries.size());
            for (int i = 0; i < singleLimit; i++) {
                var e = entries.get(i);
                long partial = e.getValue() > 1L ? Math.max(1L, e.getValue() - 1L) : 1L;
                Map<ComponentStackKey, Long> stock = Map.of(e.getKey(), partial);
                var mode = modes[totalChecks % modes.length];
                checkPartialStockFeasibility(target, 1L, stock, mode, violations);
                totalChecks++;
            }

            // 2. Multi-resource partial stock (2..4 intermediates simultaneously) for amount=3.
            Map<ComponentStackKey, Long> multiStock = new LinkedHashMap<>();
            int multiCount = Math.min(4, entries.size());
            for (int i = 0; i < multiCount; i++) {
                var e = entries.get(i);
                long needFor3 = e.getValue() * 3L;
                long partial = Math.max(1L, 1L + rng.nextLong(Math.max(1L, needFor3 - 1L)));
                multiStock.put(e.getKey(), Math.min(partial, Math.max(1L, needFor3 - 1L)));
            }
            checkPartialStockFeasibility(
                target,
                3L,
                multiStock,
                PreferenceModifiers.StockReferenceMode.expectedFirst,
                violations
            );
            totalChecks++;
        }

        System.out.printf(
            "[BruteForcePlannerStressTest] Partial-stock monotonicity checks=%d, violations=%d%n",
            totalChecks,
            violations.size()
        );
        assertTrue(
            violations.isEmpty(), () -> "Partial-stock monotonicity violated in " + violations.size() + " cases (first 25):\n"
                    + String.join("\n", violations.subList(0, Math.min(25, violations.size())))
        );
    }

    @Test
    void vanillaAllPresetsAndQuantityScalingSweep() {
        Random rng = new Random(987654321L);
        List<ComponentStackKey> sample = pickDiverseVanillaSample(60, rng);
        ObjectivePreset[] presets = ObjectivePreset.values();
        long[] quantities = {1L, 7L, 64L};
        List<String> failures = new ArrayList<>();
        int totalChecks = 0;

        for (ComponentStackKey target : sample) {
            for (ObjectivePreset preset : presets) {
                PlanningProfile profile = PlanningProfile.forPreset(preset);
                for (long qty : quantities) {
                    var ctx = vanillaFactory.createContext(
                        null,
                        null,
                        null,
                        StockLedger.empty,
                        ProgressionState.overworldDefault,
                        List.of(),
                        List.of()
                    );
                    PlanningRequest req = new PlanningRequest(
                        List.of(new TargetDemand(target, qty)),
                        ctx,
                        profile,
                        PlanningBudget.defaultInteractive()
                    );
                    PlanningResult res = vanillaService.planOnce(req);
                    totalChecks++;
                    if (res.status() != PlanningStatus.feasible) {
                        failures.add(
                            "PRESET_SCALE_FAIL target=" + target + " preset=" + preset + " qty=" + qty
                                    + " status=" + res.status() + " unmet=" + res.diagnostics().unmetResources()
                        );
                    } else {
                        for (ProductionPlan p : res.paretoPlans()) {
                            var cert = vanillaVerifier.verify(p, req);
                            if (!cert.valid()) {
                                failures.add(
                                    "PRESET_VERIFIER_FAIL target=" + target + " preset=" + preset + " qty=" + qty
                                            + " violations=" + cert.violations()
                                );
                            }
                        }
                    }
                }
            }
        }

        System.out.printf(
            "[BruteForcePlannerStressTest] Preset x Quantity checks=%d, failures=%d%n",
            totalChecks,
            failures.size()
        );
        assertTrue(
            failures.isEmpty(), () -> "Preset/scaling sweep found " + failures.size() + " failures (first 25):\n"
                    + String.join("\n", failures.subList(0, Math.min(25, failures.size())))
        );
    }

    @Test
    void vanillaGuidanceMutationFuzz() {
        Random rng = new Random(135792468L);
        List<ComponentStackKey> sample = pickDiverseVanillaSample(50, rng);
        List<String> failures = new ArrayList<>();
        int totalChecks = 0;

        for (ComponentStackKey target : sample) {
            ProductionPlan baseline = cleanVanillaPlans.get(target);
            assertNotNull(baseline);

            // 1. Treat a random intermediate as base -> MUST remain feasible!
            List<ComponentStackKey> intermediates = new ArrayList<>();
            CraftStep firstCraft = null;
            for (PlanStep s : baseline.steps()) {
                if (s instanceof CraftStep cs) {
                    if (firstCraft == null) firstCraft = cs;
                    var recOpt = vanillaGraph.recipeByKey(cs.recipeKey());
                    if (recOpt.isPresent()) {
                        for (var o : recOpt.get().outputs()) {
                            if (!o.resource().equals(target)) intermediates.add(o.resource());
                        }
                    }
                }
            }
            if (!intermediates.isEmpty()) {
                ComponentStackKey pick = intermediates.get(rng.nextInt(intermediates.size()));
                List<GuidanceRule> rules = List.of(
                    new ResourceRule("base_" + totalChecks, GuidanceScope.session, RuleStrength.hardPin, pick, true)
                );
                checkGuidanceFeasibility("TREAT_AS_BASE", target, rules, failures);
                totalChecks++;

                // 2. Cost override on an intermediate -> MUST remain feasible!
                List<GuidanceRule> overrideRules = List.of(
                    new CostOverrideRule(
                        "cost_" + totalChecks,
                        GuidanceScope.session,
                        RuleStrength.softPrefer,
                        pick,
                        new CostVector(2.0, 0.0, 0.0, 0.0, 1.0, 0.0)
                    )
                );
                checkGuidanceFeasibility("COST_OVERRIDE", target, overrideRules, failures);
                totalChecks++;
            }

            // 3. Hard-pin a recipe already used in the feasible baseline plan -> MUST remain feasible!
            if (firstCraft != null) {
                List<GuidanceRule> pinRules = List.of(
                    new RecipeRule(
                        "pin_" + totalChecks,
                        GuidanceScope.session,
                        RuleStrength.hardPin,
                        firstCraft.recipeKey()
                    )
                );
                checkGuidanceFeasibility("PIN_BASELINE_RECIPE", target, pinRules, failures);
                totalChecks++;
            }
        }

        System.out.printf(
            "[BruteForcePlannerStressTest] Guidance mutation checks=%d, failures=%d%n",
            totalChecks,
            failures.size()
        );
        assertTrue(
            failures.isEmpty(), () -> "Guidance mutation fuzz found " + failures.size() + " failures (first 25):\n"
                    + String.join("\n", failures.subList(0, Math.min(25, failures.size())))
        );
    }

    @Test
    void adversarialSyntheticGraphFuzz120Seeds() {
        List<String> failures = new ArrayList<>();
        int totalPlansChecked = 0;

        for (int seed = 1; seed <= 120; seed++) {
            Random rng = new Random(seed * 7919L + 17L);
            SyntheticScenario sc = buildAdversarialGraph(seed, rng);
            DefaultPlanningService service = new DefaultPlanningService(sc.graph());
            DefaultPlanVerifier verifier = new DefaultPlanVerifier(sc.graph(), DefaultCostMetadataProvider.instance);

            // Clean query (empty stock)
            PlanningRequest cleanReq = new PlanningRequest(
                List.of(new TargetDemand(sc.target(), sc.amount())),
                sc.baseContext(),
                PlanningProfile.defaultAutoSmart(),
                PlanningBudget.defaultInteractive()
            );
            PlanningResult cleanRes = service.planOnce(cleanReq);
            totalPlansChecked++;
            if (cleanRes.status() != PlanningStatus.feasible) {
                failures.add(
                    "SYNTH_CLEAN_FAIL seed=" + seed + " status=" + cleanRes.status()
                            + " unmet=" + cleanRes.diagnostics().unmetResources()
                );
                continue;
            }
            for (ProductionPlan p : cleanRes.paretoPlans()) {
                var cert = verifier.verify(p, cleanReq);
                if (!cert.valid()) {
                    failures.add("SYNTH_CLEAN_VERIFIER seed=" + seed + " violations=" + cert.violations());
                }
            }

            // Inject partial stock on SCC nodes + random intermediates (must NEVER become infeasible!)
            Map<ComponentStackKey, Long> partialStock = new LinkedHashMap<>();
            for (ComponentStackKey sccNode : sc.sccNodes()) {
                if (rng.nextBoolean()) {
                    partialStock.put(sccNode, 1L + rng.nextInt(3));
                }
            }
            if (partialStock.isEmpty() && !sc.sccNodes().isEmpty()) {
                partialStock.put(sc.sccNodes().get(0), 1L);
            }
            for (ComponentStackKey inter : sc.intermediates()) {
                if (rng.nextInt(3) == 0) {
                    partialStock.put(inter, 1L + rng.nextInt(2));
                }
            }
            PlanningContext stockCtx = sc.baseContext().withInventory(
                new InventorySnapshot(new StockLedger(partialStock), StockLedger.empty)
            );
            PlanningRequest stockReq = new PlanningRequest(
                List.of(new TargetDemand(sc.target(), sc.amount())),
                stockCtx,
                PlanningProfile.defaultAutoSmart(),
                PlanningBudget.defaultInteractive()
            );
            PlanningResult stockRes = service.planOnce(stockReq);
            totalPlansChecked++;
            if (stockRes.status() != PlanningStatus.feasible) {
                failures.add(
                    "SYNTH_PARTIAL_STOCK_FAIL seed=" + seed + " stock=" + partialStock
                            + " status=" + stockRes.status() + " unmet=" + stockRes.diagnostics().unmetResources()
                );
                continue;
            }
            for (ProductionPlan p : stockRes.paretoPlans()) {
                var cert = verifier.verify(p, stockReq);
                if (!cert.valid()) {
                    failures.add("SYNTH_STOCK_VERIFIER seed=" + seed + " violations=" + cert.violations());
                }
            }
        }

        System.out.printf(
            "[BruteForcePlannerStressTest] Synthetic adversarial fuzz: checks=%d, failures=%d%n",
            totalPlansChecked,
            failures.size()
        );
        assertTrue(
            failures.isEmpty(), () -> "Synthetic adversarial fuzz found " + failures.size() + " failures (first 25):\n"
                    + String.join("\n", failures.subList(0, Math.min(25, failures.size())))
        );
    }

    @Test
    void vanillaInfeasibleBoundaryAuditAndSeededRareRecovery() {
        // Every single infeasible item in the full 837-item vanilla 1.21.1 corpus must be strictly explained
        // by either self-duplicating smithing templates or protected-rare non-natural materials.
        Set<String> expectedGated = Set.of(
            "minecraft:netherite_axe",
            "minecraft:netherite_boots",
            "minecraft:netherite_chestplate",
            "minecraft:netherite_helmet",
            "minecraft:netherite_hoe",
            "minecraft:netherite_leggings",
            "minecraft:netherite_pickaxe",
            "minecraft:netherite_shovel",
            "minecraft:netherite_sword"
        );
        List<String> unexpected = new ArrayList<>();
        for (ComponentStackKey target : allProducibleVanillaItems) {
            if (cleanVanillaPlans.containsKey(target)) continue;
            String id = target.location() == null ? target.toString() : target.location().toString();
            if (!id.endsWith("_smithing_template") && !expectedGated.contains(id)) {
                unexpected.add(id);
            }
        }
        assertTrue(
            unexpected.isEmpty(),
            () -> "Unexpected infeasible vanilla 1.21.1 items (" + unexpected.size() + "): " + unexpected
        );

        // When player provides the gated seed item in inventory, gated targets must become feasible & valid!
        Map<String, Map<ComponentStackKey, Long>> seededCases = Map.of(
            "minecraft:beacon", Map.of(realItem("minecraft:nether_star"), 1L),
            "minecraft:brewing_stand", Map.of(realItem("minecraft:blaze_rod"), 1L),
            "minecraft:netherite_ingot", Map.of(realItem("minecraft:ancient_debris"), 4L),
            "minecraft:copper_bulb", Map.of(realItem("minecraft:blaze_rod"), 1L)
        );
        List<String> seededFailures = new ArrayList<>();
        for (var e : seededCases.entrySet()) {
            ComponentStackKey tgt = realItem(e.getKey());
            var ctx = vanillaFactory.createContext(
                null,
                null,
                null,
                StockLedger.empty,
                ProgressionState.overworldDefault,
                List.of(),
                List.of()
            ).withInventory(new InventorySnapshot(new StockLedger(e.getValue()), StockLedger.empty));
            PlanningRequest req = new PlanningRequest(
                List.of(new TargetDemand(tgt, 1L)),
                ctx,
                PlanningProfile.defaultAutoSmart(),
                PlanningBudget.defaultInteractive()
            );
            PlanningResult res = vanillaService.planOnce(req);
            if (res.status() != PlanningStatus.feasible) {
                seededFailures.add(e.getKey() + " -> " + res.status() + " unmet=" + res.diagnostics().unmetResources());
            } else {
                for (ProductionPlan plan : res.paretoPlans()) {
                    var cert = vanillaVerifier.verify(plan, req);
                    if (!cert.valid()) {
                        seededFailures.add(e.getKey() + " verifier=" + cert.violations());
                    }
                }
            }
        }
        assertTrue(seededFailures.isEmpty(), () -> "Seeded rare recovery failed: " + seededFailures);
    }

    @Test
    void vanillaMultiTargetSharedPartialStockFuzz100Cases() {
        Random rng = new Random(2026112902L);
        List<ComponentStackKey> pool = pickDiverseVanillaSample(100, rng);
        List<String> failures = new ArrayList<>();

        for (int i = 0; i < 100; i++) {
            int nTargets = 2 + rng.nextInt(3); // 2..4 targets simultaneously
            List<TargetDemand> demands = new ArrayList<>(nTargets);
            Set<ComponentStackKey> picked = new LinkedHashSet<>();
            while (picked.size() < nTargets) {
                picked.add(pool.get(rng.nextInt(pool.size())));
            }
            Map<ComponentStackKey, Long> sharedStock = new LinkedHashMap<>();
            for (ComponentStackKey tgt : picked) {
                long qty = 1L + rng.nextInt(8);
                demands.add(new TargetDemand(tgt, qty));
                ProductionPlan bp = cleanVanillaPlans.get(tgt);
                if (bp != null) {
                    for (PlanStep s : bp.steps()) {
                        if (s instanceof CraftStep cs) {
                            var recOpt = vanillaGraph.recipeByKey(cs.recipeKey());
                            if (recOpt.isPresent()) {
                                for (var bind : cs.slotBindings().values()) {
                                    if (rng.nextInt(4) == 0 && sharedStock.size() < 6) {
                                        sharedStock.putIfAbsent(bind.chosenResource(), 1L + rng.nextInt(3));
                                    }
                                }
                            }
                        }
                    }
                }
            }

            var ctx = vanillaFactory.createContext(
                null,
                null,
                null,
                StockLedger.empty,
                ProgressionState.overworldDefault,
                List.of(),
                List.of()
            ).withInventory(new InventorySnapshot(new StockLedger(sharedStock), StockLedger.empty));
            PlanningRequest req = new PlanningRequest(
                demands,
                ctx,
                PlanningProfile.defaultAutoSmart(),
                PlanningBudget.defaultInteractive()
            );
            PlanningResult res = vanillaService.planOnce(req);
            if (res.status() != PlanningStatus.feasible) {
                failures.add(
                    "MULTI_TARGET_FAIL case=" + i + " targets=" + demands + " stock=" + sharedStock
                            + " status=" + res.status() + " unmet=" + res.diagnostics().unmetResources()
                );
            } else {
                for (ProductionPlan plan : res.paretoPlans()) {
                    var cert = vanillaVerifier.verify(plan, req);
                    if (!cert.valid()) {
                        failures.add("MULTI_TARGET_VERIFIER case=" + i + " violations=" + cert.violations());
                    }
                }
            }
        }
        System.out.printf(
            "[BruteForcePlannerStressTest] Multi-target shared-partial-stock fuzz: checks=100, failures=%d%n",
            failures.size()
        );
        assertTrue(
            failures.isEmpty(),
            () -> "Multi-target shared-partial-stock fuzz found " + failures.size() + " failures (first 20):\n"
                    + String.join("\n", failures.subList(0, Math.min(20, failures.size())))
        );
    }

    @Test
    void coneCacheInvalidatesOnForbidFieldTripsAndIgnoreStockToggle() {
        // Use a dedicated service instance to verify ConeCacheKey does NOT serve stale cones across
        // forbidFieldTrips and StockReferenceMode.ignore toggles.
        DefaultPlanningService service = new DefaultPlanningService(vanillaGraph);
        ComponentStackKey scaffolding = realItem("minecraft:scaffolding"); // requires bamboo + string (field trips)

        var emptyCtx = vanillaFactory.createContext(
            null,
            null,
            null,
            StockLedger.empty,
            ProgressionState.overworldDefault,
            List.of(),
            List.of()
        );
        PlanningProfile forbidProfile = PlanningProfile.defaultAutoSmart()
                .withModifiers(PreferenceModifiers.defaults.withForbidFieldTrips(true));
        PlanningProfile allowProfile = PlanningProfile.defaultAutoSmart()
                .withModifiers(PreferenceModifiers.defaults.withForbidFieldTrips(false));

        PlanningResult blocked = service.planOnce(
            new PlanningRequest(List.of(new TargetDemand(scaffolding, 1L)), emptyCtx, forbidProfile, PlanningBudget.defaultInteractive())
        );
        assertEquals(PlanningStatus.provenInfeasible, blocked.status(), "scaffolding needs bamboo/string field trips");

        PlanningResult recovered = service.planOnce(
            new PlanningRequest(List.of(new TargetDemand(scaffolding, 1L)), emptyCtx, allowProfile, PlanningBudget.defaultInteractive())
        );
        assertEquals(
            PlanningStatus.feasible,
            recovered.status(),
            () -> "Toggling forbidFieldTrips false after true must not reuse stale infeasible cone; unmet="
                    + recovered.diagnostics().unmetResources()
        );
        assertTrue(
            vanillaVerifier.verify(
                recovered.paretoPlans().get(0),
                new PlanningRequest(List.of(new TargetDemand(scaffolding, 1L)), emptyCtx, allowProfile, PlanningBudget.defaultInteractive())
            ).valid()
        );

        // Now verify ignoreStock toggle on the same service with a seeded protected-rare item (beacon + 1 nether_star).
        ComponentStackKey beacon = realItem("minecraft:netherite_sword");
        var seededCtx = emptyCtx.withInventory(
            new InventorySnapshot(new StockLedger(Map.of(realItem("minecraft:netherite_upgrade_smithing_template"), 1L)), StockLedger.empty)
        );
        PlanningProfile ignoreStockProfile = PlanningProfile.defaultAutoSmart()
                .withModifiers(PreferenceModifiers.defaults.withStockMode(PreferenceModifiers.StockReferenceMode.ignore));
        PlanningProfile useStockProfile = PlanningProfile.defaultAutoSmart()
                .withModifiers(PreferenceModifiers.defaults.withStockMode(PreferenceModifiers.StockReferenceMode.expectedFirst));

        PlanningResult ignoredRes = service.planOnce(
            new PlanningRequest(List.of(new TargetDemand(beacon, 1L)), seededCtx, ignoreStockProfile, PlanningBudget.defaultInteractive())
        );
        assertEquals(PlanningStatus.provenInfeasible, ignoredRes.status(), "Ignoring stock should hide seeded upgrade template");
        assertNotNull(PlanningTraceRecorder.lastTrace());
        assertTrue(
            PlanningTraceRecorder.lastTrace().jsonPayload()
                    .contains("netherite_upgrade_smithing_template"),
            "Trace JSON must record actual unreachable leaf ingredient"
        );

        PlanningResult usedRes = service.planOnce(
            new PlanningRequest(List.of(new TargetDemand(beacon, 1L)), seededCtx, useStockProfile, PlanningBudget.defaultInteractive())
        );
        assertEquals(
            PlanningStatus.feasible,
            usedRes.status(),
            () -> "Switching from StockReferenceMode.ignore to expectedFirst must not hit stale cone; unmet="
                    + usedRes.diagnostics().unmetResources()
        );
        assertTrue(
            vanillaVerifier.verify(
                usedRes.paretoPlans().get(0),
                new PlanningRequest(List.of(new TargetDemand(beacon, 1L)), seededCtx, useStockProfile, PlanningBudget.defaultInteractive())
            ).valid()
        );
    }

    @Test
    void modpackScaleMegaTagContainerReturnAndDeepMachineChainStress() {
        List<RawRecipeRecord> recs = new ArrayList<>();
        ComponentStackKey ore = item("modpack:raw_ore");
        ComponentStackKey wood = item("modpack:base_wood");
        ComponentStackKey milkBucket = item("modpack:milk_bucket");
        ComponentStackKey emptyBucket = item("modpack:bucket");
        ComponentStackKey hammer = item("modpack:hammer");
        Set<ComponentStackKey> naturals = Set.of(ore, wood, milkBucket);

        // 1. Mega-fanout tag (120 members: 118 dead modded variants + 2 valid craftable/natural members).
        List<ComponentStackKey> megaTagMembers = new ArrayList<>(120);
        for (int i = 0; i < 118; i++) {
            megaTagMembers.add(item("modpack:dead_plank_" + i));
        }
        ComponentStackKey goodPlank = item("modpack:good_plank");
        recs.add(synthRec("modpack:craft", "modpack:wood_to_plank", List.of(), List.of(slot(wood, 1)), List.of(out(goodPlank, 4))));
        megaTagMembers.add(goodPlank);
        megaTagMembers.add(wood);

        // 2. Depth-4 unowned machine bootstrap chain: mach1 -> mach2 -> mach3 -> mach4 -> final_product.
        ComponentStackKey ingot = item("modpack:ingot");
        ComponentStackKey plate = item("modpack:plate");
        ComponentStackKey gear = item("modpack:gear");
        ComponentStackKey circuit = item("modpack:circuit");
        ComponentStackKey m1 = item("modpack:smelter");
        ComponentStackKey m2 = item("modpack:roller");
        ComponentStackKey m3 = item("modpack:lathe");
        ComponentStackKey m4 = item("modpack:assembler");
        ComponentStackKey cheese = item("modpack:cheese");
        ComponentStackKey finalTarget = item("modpack:hyper_core");

        recs.add(synthRec("modpack:craft", "modpack:make_hammer", List.of(), List.of(slot(wood, 2), slot(ore, 1)), List.of(out(hammer, 1))));
        recs.add(synthRec("modpack:craft", "modpack:make_m1", List.of(), List.of(tagSlot(itemTag("modpack:mega_planks"), megaTagMembers, 4), slot(ore, 2)), List.of(out(m1, 1))));
        recs.add(synthRec("modpack:smelting", "modpack:ore_to_ingot", List.of("modpack:smelter"), List.of(slot(ore, 1)), List.of(out(ingot, 1))));
        recs.add(synthRec("modpack:craft", "modpack:make_m2", List.of(), List.of(slot(ingot, 4), durabilityCatalyst(hammer, 1, 16)), List.of(out(m2, 1))));
        recs.add(synthRec("modpack:rolling", "modpack:ingot_to_plate", List.of("modpack:roller"), List.of(slot(ingot, 1)), List.of(out(plate, 1))));
        recs.add(synthRec("modpack:craft", "modpack:make_m3", List.of(), List.of(slot(plate, 4), slot(ingot, 2)), List.of(out(m3, 1))));
        recs.add(synthRec("modpack:lathing", "modpack:plate_to_gear", List.of("modpack:lathe"), List.of(slot(plate, 2)), List.of(out(gear, 1))));
        recs.add(synthRec("modpack:craft", "modpack:make_m4", List.of(), List.of(slot(gear, 3), slot(plate, 2)), List.of(out(m4, 1))));
        // Container-return byproduct recipe (milk_bucket -> cheese + emptyBucket)
        recs.add(synthRec("modpack:craft", "modpack:milk_to_cheese", List.of(), List.of(slot(milkBucket, 2)), List.of(out(cheese, 1), out(emptyBucket, 2))));
        recs.add(synthRec("modpack:assembling", "modpack:make_circuit", List.of("modpack:assembler"), List.of(slot(gear, 2), slot(cheese, 1), durabilityCatalyst(hammer, 2, 16)), List.of(out(circuit, 1))));
        recs.add(synthRec("modpack:assembling", "modpack:make_final", List.of("modpack:assembler"), List.of(slot(circuit, 2), slot(plate, 3), tagSlot(itemTag("modpack:mega_planks"), megaTagMembers, 2)), List.of(out(finalTarget, 1))));

        CompiledRecipeGraph graph = compile(recs);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(Map.of(), Set.of(), Set.of(), naturals, List.of());
        AcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, DefaultHumanGuidanceView.empty(), false);
        PlanningContext baseCtx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            boundary,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault,
            ContextAttributeView.empty
        );
        DefaultPlanningService service = new DefaultPlanningService(graph);
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(graph, DefaultCostMetadataProvider.instance);

        // Clean run (no stock)
        PlanningRequest cleanReq = new PlanningRequest(
            List.of(new TargetDemand(finalTarget, 3L)),
            baseCtx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult cleanRes = service.planOnce(cleanReq);
        assertEquals(
            PlanningStatus.feasible,
            cleanRes.status(),
            () -> "Mega-tag + depth-4 machine chain failed: " + cleanRes.diagnostics().unmetResources()
        );
        assertTrue(verifier.verify(cleanRes.paretoPlans().get(0), cleanReq).valid());

        // Partial-stock run on deep intermediates & catalysts
        PlanningContext partialCtx = baseCtx.withInventory(
            new InventorySnapshot(
                new StockLedger(Map.of(ingot, 2L, plate, 1L, gear, 1L, circuit, 1L)),
                StockLedger.empty
            )
        );
        PlanningRequest partialReq = new PlanningRequest(
            List.of(new TargetDemand(finalTarget, 3L)),
            partialCtx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult partialRes = service.planOnce(partialReq);
        assertEquals(
            PlanningStatus.feasible,
            partialRes.status(),
            () -> "Mega-tag + depth-4 machine chain with partial stock failed: " + partialRes.diagnostics().unmetResources()
        );
        assertTrue(verifier.verify(partialRes.paretoPlans().get(0), partialReq).valid());
    }

    @Test
    void multiTurnInteractiveSessionDecisionLoopStaysFeasible() {
        // Simulate multi-turn user interaction on campfire: open session -> answer prompts -> scale quantity -> toggle stock.
        ComponentStackKey campfire = realItem("minecraft:campfire");
        var ctx = vanillaFactory.createContext(
            null,
            null,
            null,
            StockLedger.empty,
            ProgressionState.overworldDefault,
            List.of(),
            List.of()
        ).withInventory(new InventorySnapshot(new StockLedger(Map.of(realItem("minecraft:stick"), 2L)), StockLedger.empty));

        PlanningRequest initReq = new PlanningRequest(
            List.of(new TargetDemand(campfire, 1L)),
            ctx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        var session = vanillaService.openSession(initReq);
        PlanningResult r1 = session.currentResult();
        assertEquals(PlanningStatus.feasible, r1.status());
        assertTrue(vanillaVerifier.verify(r1.paretoPlans().get(0), initReq).valid());

        // Turn 2: override stock for sticks mid-session (e.g. player picked up 1 more stick -> 1 total) and verify.
        PlanningResult r2 = session.refine(
            new OverrideStockFeedback(realItem("minecraft:stick"), 1L)
        );
        assertEquals(PlanningStatus.feasible, r2.status());
        assertFalse(r2.paretoPlans().isEmpty());

        // Turn 3: if any decision prompt was surfaced, apply its first option, then verify undo + redo!
        PlanningResult answered = r2;
        PlanningResult undone = r2;
        PlanningResult finalRes = r2;
        if (!r2.decisionPrompts().isEmpty() && !r2.decisionPrompts().get(0).options().isEmpty()) {
            var prompt = r2.decisionPrompts().get(0);
            var opt = prompt.options().get(0);
            answered = session.refine(
                new AnswerPromptFeedback(
                    prompt.promptId(),
                    opt.optionId(),
                    false
                )
            );
            undone = session.undo();
            finalRes = session.redo();
        }
        assertEquals(PlanningStatus.feasible, answered.status());
        assertEquals(PlanningStatus.feasible, undone.status());
        assertEquals(PlanningStatus.feasible, finalRes.status());
        assertFalse(finalRes.paretoPlans().isEmpty());
        session.close();
    }

    @Test
    void atm10LiteRegression_zeroInputCondenser_competingPacking_andSourceSccLeaf() {
        // Reproduces all 3 ATM 10 Lite flight-recorder root causes in a single combined graph:
        // 1) Zero-input condenser recipe (ae2:singularity) with 0 input & 0 catalyst slots
        // 2) Storage-block packing chain (diamond -> diamond_block -> 1x -> 2x) competing with an unreachable mod recipe
        // 3) Closed reversible-packing source SCC (piglich_heart <-> piglich_heart_block <-> 1x) with no external entry
        // Plus negative guard: non-reversible self-duplicating smithing template must remain non-acquirable.
        ComponentStackKey diamond = item("atm:diamond");
        ComponentStackKey diamondBlock = item("atm:diamond_block");
        ComponentStackKey diamondBlock1x = item("atm:diamond_block_1x");
        ComponentStackKey diamondBlock2x = item("atm:diamond_block_2x");
        ComponentStackKey brokenModEssence = item("atm:broken_mod_essence");
        ComponentStackKey brokenModSeed = item("atm:broken_mod_seed");

        ComponentStackKey singularity = item("atm:singularity");

        ComponentStackKey piglichHeart = item("atm:piglich_heart");
        ComponentStackKey piglichBlock = item("atm:piglich_heart_block");
        ComponentStackKey piglichBlock1x = item("atm:piglich_heart_block_1x");

        ComponentStackKey smithingTemplate = item("atm:netherite_template");
        ComponentStackKey mockStar = item("atm:mock_atm_star");

        List<RawRecipeRecord> recs = List.of(
            // 1) Zero-input condenser recipe
            synthRec("atm:condenser", "atm:make_singularity", List.of(), List.of(), List.of(out(singularity, 1))),

            // 2) Diamond packing/unpacking ladder + competing unreachable non-reversible mod recipe for diamond_block
            synthRec("atm:craft", "atm:diamond_pack", List.of(), List.of(slot(diamond, 9)), List.of(out(diamondBlock, 1))),
            synthRec("atm:craft", "atm:diamond_unpack", List.of(), List.of(slot(diamondBlock, 1)), List.of(out(diamond, 9))),
            synthRec("atm:craft", "atm:diamond_1x_pack", List.of(), List.of(slot(diamondBlock, 9)), List.of(out(diamondBlock1x, 1))),
            synthRec("atm:craft", "atm:diamond_1x_unpack", List.of(), List.of(slot(diamondBlock1x, 1)), List.of(out(diamondBlock, 9))),
            synthRec("atm:craft", "atm:diamond_2x_pack", List.of(), List.of(slot(diamondBlock1x, 9)), List.of(out(diamondBlock2x, 1))),
            synthRec("atm:craft", "atm:diamond_2x_unpack", List.of(), List.of(slot(diamondBlock2x, 1)), List.of(out(diamondBlock1x, 9))),
            // Unreachable non-reversible mod recipe (brokenModEssence <-> brokenModSeed self-loop, non-reversible)
            synthRec("atm:mod_synth", "atm:broken_diamond_block", List.of(), List.of(slot(brokenModEssence, 4)), List.of(out(diamondBlock, 1))),
            synthRec("atm:mod_synth", "atm:broken_essence_loop", List.of(), List.of(slot(brokenModSeed, 1), slot(diamond, 1)), List.of(out(brokenModEssence, 1))),
            synthRec("atm:mod_synth", "atm:broken_seed_loop", List.of(), List.of(slot(brokenModEssence, 1), slot(diamond, 1)), List.of(out(brokenModSeed, 1))),

            // 3) Closed reversible-packing source SCC (mob drop with storage blocks, zero external recipes)
            synthRec("atm:craft", "atm:heart_pack", List.of(), List.of(slot(piglichHeart, 9)), List.of(out(piglichBlock, 1))),
            synthRec("atm:craft", "atm:heart_unpack", List.of(), List.of(slot(piglichBlock, 1)), List.of(out(piglichHeart, 9))),
            synthRec("atm:craft", "atm:heart_1x_pack", List.of(), List.of(slot(piglichBlock, 9)), List.of(out(piglichBlock1x, 1))),
            synthRec("atm:craft", "atm:heart_1x_unpack", List.of(), List.of(slot(piglichBlock1x, 1)), List.of(out(piglichBlock, 9))),

            // 4) Negative guard: non-reversible self-duplicating smithing template
            synthRec(
                "atm:craft",
                "atm:dup_template",
                List.of(),
                List.of(slot(smithingTemplate, 1), slot(diamond, 7)),
                List.of(out(smithingTemplate, 2))
            ),

            // 5) Final combined ATM-star-like target
            synthRec(
                "atm:craft",
                "atm:make_mock_star",
                List.of(),
                List.of(slot(singularity, 1), slot(diamondBlock2x, 1), slot(piglichBlock, 1)),
                List.of(out(mockStar, 1))
            )
        );

        CompiledRecipeGraph graph = compile(recs);

        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(diamond),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, DefaultHumanGuidanceView.empty(), true);

        // Verify oracle classification for source-SCC packing leaves vs blocks vs smithing template
        assertTrue(
            oracle.assess(piglichHeart, 1L, ProgressionState.overworldDefault).isPresent(),
            "Unpacked base leaf of a closed reversible-packing source SCC must be acquirable"
        );
        assertFalse(
            oracle.assess(piglichBlock, 1L, ProgressionState.overworldDefault).isPresent(),
            "Packed storage block in a source SCC must be crafted, not gathered directly"
        );
        assertFalse(
            oracle.assess(piglichBlock1x, 1L, ProgressionState.overworldDefault).isPresent(),
            "Compressed 1x block in a source SCC must be crafted, not gathered directly"
        );
        assertFalse(
            oracle.assess(smithingTemplate, 1L, ProgressionState.overworldDefault).isPresent(),
            "Self-duplicating non-reversible smithing template must NOT be treated as a source packing leaf"
        );

        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            boundary,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault,
            ContextAttributeView.empty
        );
        DefaultPlanningService service = new DefaultPlanningService(graph);
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(graph, DefaultCostMetadataProvider.instance);

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(mockStar, 1L)),
            ctx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = service.planOnce(req);
        assertEquals(
            PlanningStatus.feasible,
            res.status(),
            () -> "Combined ATM 10 Lite regression target failed: " + res.diagnostics().unmetResources()
        );
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(verifier.verify(res.paretoPlans().get(0), req).valid());
    }

    @Test
    void atm10LiteRegression_sccExitPriority_andClosedSourceSccHub() {
        // 1) SCC-exit priority in rankProducers:
        //    certus_crystal has 4 hand-craftable intra-SCC deconstruction cycles (bricks/pillar/chiseled/smooth)
        //    plus 1 unowned-machine external-entry recipe (crusher: certus_ore -> certus_crystal).
        //    With maxProdPerRes = 3, the external-entry machine recipe MUST outrank the 4 hand-craftable cycles!
        ComponentStackKey certusOre = item("atm2:certus_ore");
        ComponentStackKey certus = item("atm2:certus_crystal");
        ComponentStackKey qBlock = item("atm2:quartz_block");
        ComponentStackKey qBricks = item("atm2:quartz_bricks");
        ComponentStackKey qPillar = item("atm2:quartz_pillar");
        ComponentStackKey qChiseled = item("atm2:chiseled_quartz");
        ComponentStackKey qSmooth = item("atm2:smooth_quartz");
        ComponentStackKey crusher = item("atm2:crusher");
        ComponentStackKey iron = item("atm2:iron");

        // 2) Closed multi-node non-packing source SCC (blank_rune <-> fire_rune / lightning_rune):
        //    Zero external entry recipes anywhere -> canonical hub (blank_rune) is admitted as leaf,
        //    while derived fire_rune/lightning_rune remain craftable from blank_rune.
        ComponentStackKey blankRune = item("atm2:blank_rune");
        ComponentStackKey fireRune = item("atm2:fire_rune");
        ComponentStackKey lightningRune = item("atm2:lightning_rune");
        ComponentStackKey blaze = item("atm2:blaze_powder");
        ComponentStackKey copper = item("atm2:copper");

        // 3) Target SCC WITH an external entry (mock_star <-> mock_star_block):
        //    Must NEVER be admitted as a source-SCC leaf!
        ComponentStackKey mockStar = item("atm2:mock_star");
        ComponentStackKey mockStarBlock = item("atm2:mock_star_block");

        List<RawRecipeRecord> recs = List.of(
            // Machine to build crusher
            synthRec("atm2:craft", "atm2:make_crusher", List.of(), List.of(slot(iron, 4)), List.of(out(crusher, 1))),
            // 4 hand-craftable intra-SCC deconstruction cycles for certus_crystal
            synthRec("atm2:craft", "atm2:q_block", List.of(), List.of(slot(certus, 4)), List.of(out(qBlock, 1))),
            synthRec("atm2:craft", "atm2:q_bricks", List.of(), List.of(slot(qBlock, 4)), List.of(out(qBricks, 4))),
            synthRec("atm2:craft", "atm2:q_pillar", List.of(), List.of(slot(qBlock, 2)), List.of(out(qPillar, 2))),
            synthRec("atm2:craft", "atm2:q_chiseled", List.of(), List.of(slot(qBlock, 1)), List.of(out(qChiseled, 1))),
            synthRec("atm2:craft", "atm2:q_smooth", List.of(), List.of(slot(qBlock, 1)), List.of(out(qSmooth, 1))),
            synthRec("atm2:craft", "atm2:decon_bricks", List.of(), List.of(slot(qBricks, 1)), List.of(out(certus, 4))),
            synthRec("atm2:craft", "atm2:decon_pillar", List.of(), List.of(slot(qPillar, 1)), List.of(out(certus, 4))),
            synthRec("atm2:craft", "atm2:decon_chiseled", List.of(), List.of(slot(qChiseled, 1)), List.of(out(certus, 4))),
            synthRec("atm2:craft", "atm2:decon_smooth", List.of(), List.of(slot(qSmooth, 1)), List.of(out(certus, 4))),
            // 1 unowned-machine external-entry producer for certus_crystal
            synthRec("atm2:crushing", "atm2:crush_certus_ore", List.of("atm2:crusher"), List.of(slot(certusOre, 1)), List.of(out(certus, 2))),

            // Primary closed source SCC (reagent <-> reagent_block) that feeds into a secondary closed
            // source SCC (blank_rune <-> fire_rune / lightning_rune / nature_rune / holy_rune).
            // Pass 1 admits reagent; Pass 2 eliminates reagent and exposes blank_rune!
            synthRec("atm2:craft", "atm2:pack_reagent", List.of(), List.of(slot(item("atm2:closed_reagent"), 9)), List.of(out(item("atm2:closed_reagent_block"), 1))),
            synthRec("atm2:craft", "atm2:unpack_reagent", List.of(), List.of(slot(item("atm2:closed_reagent_block"), 1)), List.of(out(item("atm2:closed_reagent"), 9))),
            synthRec("atm2:craft", "atm2:make_holy_rune", List.of(), List.of(slot(blankRune, 1), slot(item("atm2:closed_reagent"), 1)), List.of(out(item("atm2:holy_rune"), 1))),
            // Closed multi-node non-packing source SCC (blank_rune <-> fire_rune / lightning_rune / nature_rune)
            // where nature_rune also depends on a dead 1-node self-duplicating catalyst (deadPotato -> deadPotato).
            synthRec("atm2:craft", "atm2:dup_dead_potato", List.of(), List.of(slot(iron, 1), durabilityCatalyst(item("atm2:dead_potato"), 0, 1)), List.of(out(item("atm2:dead_potato"), 1))),
            synthRec("atm2:craft", "atm2:make_fire_rune", List.of(), List.of(slot(blankRune, 1), slot(blaze, 1)), List.of(out(fireRune, 1))),
            synthRec("atm2:craft", "atm2:make_lightning_rune", List.of(), List.of(slot(blankRune, 1), slot(copper, 1)), List.of(out(lightningRune, 1))),
            synthRec("atm2:craft", "atm2:make_nature_rune", List.of(), List.of(slot(blankRune, 1), slot(item("atm2:dead_potato"), 1)), List.of(out(item("atm2:nature_rune"), 1))),
            synthRec("atm2:craft", "atm2:uninscribe_rune", List.of(), List.of(tagSlot(itemTag("atm2:runes"), List.of(fireRune, lightningRune, item("atm2:nature_rune"), item("atm2:holy_rune")), 1), slot(iron, 1)), List.of(out(blankRune, 1))),

            // Final target with its own packing SCC (must NOT be treated as a source-SCC leaf!)
            synthRec("atm2:craft", "atm2:make_mock_star", List.of(), List.of(slot(certus, 4), slot(fireRune, 1), slot(lightningRune, 1)), List.of(out(mockStar, 1))),
            synthRec("atm2:craft", "atm2:pack_mock_star", List.of(), List.of(slot(mockStar, 9)), List.of(out(mockStarBlock, 1))),
            synthRec("atm2:craft", "atm2:unpack_mock_star", List.of(), List.of(slot(mockStarBlock, 1)), List.of(out(mockStar, 9)))
        );

        CompiledRecipeGraph graph = compile(recs);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(certusOre, iron, blaze, copper),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, DefaultHumanGuidanceView.empty(), true);

        // Verify closed multi-node source-SCC hub classification
        assertTrue(
            oracle.assess(blankRune, 1L, ProgressionState.overworldDefault).isPresent(),
            "Canonical hub (blank_rune) of closed source SCC must be acquirable"
        );
        assertFalse(
            oracle.assess(fireRune, 1L, ProgressionState.overworldDefault).isPresent(),
            "Derived fire_rune must be crafted from blank_rune, not gathered directly"
        );
        assertFalse(
            oracle.assess(mockStar, 1L, ProgressionState.overworldDefault).isPresent(),
            "Target SCC with external entry (mock_star) must NEVER be admitted as a source-SCC leaf"
        );
        assertFalse(
            oracle.assess(certus, 1L, ProgressionState.overworldDefault).isPresent(),
            "Certus SCC with external entry (crush_certus_ore) must be crafted via crusher, not gathered directly"
        );

        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            boundary,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault,
            ContextAttributeView.empty
        );
        DefaultPlanningService service = new DefaultPlanningService(graph);
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(graph, DefaultCostMetadataProvider.instance);

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(mockStar, 1L)),
            ctx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = service.planOnce(req);
        assertEquals(
            PlanningStatus.feasible,
            res.status(),
            () -> "SCC-exit priority + closed source-SCC hub regression failed: " + res.diagnostics().unmetResources()
        );
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(verifier.verify(res.paretoPlans().get(0), req).valid());
    }

    @Test
    void atm10LiteRegression_hornSatResidualScc_withSharedCraftableBowl() {
        // Reproduces the exact Occultism merged-SCC trap from ATM 10 Lite:
        // - golden_bowl IS craftable from gold + stone
        // - ritual(bound_djinni + golden_bowl) -> calling_djinni + golden_bowl (returns bowl!)
        // - craft(calling_djinni) -> bound_djinni
        // In raw Tarjan SCC, golden_bowl + bound_djinni + calling_djinni are MERGED into one SCC
        // that has an external entry (gold + stone -> golden_bowl)!
        // Global Horn-SAT eliminates golden_bowl as reachable first, isolating {bound_djinni, calling_djinni}
        // as a true residual source SCC whose hub (bound_djinni) is admitted while calling_djinni and
        // downstream soul_gem remain craftable!
        ComponentStackKey gold = item("atm3:gold");
        ComponentStackKey stone = item("atm3:stone");
        ComponentStackKey goldenBowl = item("atm3:golden_bowl");
        ComponentStackKey boundDjinni = item("atm3:book_of_binding_bound_djinni");
        ComponentStackKey callingDjinni = item("atm3:book_of_calling_djinni");
        ComponentStackKey soulGem = item("atm3:soul_gem");
        ComponentStackKey dragonSoul = item("atm3:dragon_soul");
        ComponentStackKey dragonSoulBlock = item("atm3:dragon_soul_block");

        List<RawRecipeRecord> recs = List.of(
            // External entry to golden_bowl
            synthRec("atm3:craft", "atm3:make_bowl", List.of(), List.of(slot(gold, 4), slot(stone, 5)), List.of(out(goldenBowl, 1))),
            // Occultism-style ritual that takes boundDjinni + goldenBowl and returns callingDjinni + goldenBowl
            synthRec("atm3:ritual", "atm3:summon_djinni", List.of(), List.of(slot(boundDjinni, 1), slot(goldenBowl, 1)), List.of(out(callingDjinni, 1), out(goldenBowl, 2))),
            synthRec("atm3:craft", "atm3:craft_calling", List.of(), List.of(slot(boundDjinni, 1), slot(gold, 1)), List.of(out(callingDjinni, 1))),
            synthRec("atm3:craft", "atm3:bound_from_calling", List.of(), List.of(slot(callingDjinni, 1)), List.of(out(boundDjinni, 1))),
            // Downstream ritual & target with its own packing SCC
            synthRec("atm3:ritual", "atm3:craft_soul_gem", List.of(), List.of(slot(boundDjinni, 1), slot(goldenBowl, 1), slot(gold, 2)), List.of(out(soulGem, 1), out(goldenBowl, 1))),
            synthRec("atm3:craft", "atm3:make_dragon_soul", List.of(), List.of(slot(soulGem, 2)), List.of(out(dragonSoul, 1))),
            synthRec("atm3:craft", "atm3:pack_dragon_soul", List.of(), List.of(slot(dragonSoul, 9)), List.of(out(dragonSoulBlock, 1))),
            synthRec("atm3:craft", "atm3:unpack_dragon_soul", List.of(), List.of(slot(dragonSoulBlock, 1)), List.of(out(dragonSoul, 9)))
        );

        CompiledRecipeGraph graph = compile(recs);
        // Confirm that raw Tarjan SCC indeed merged goldenBowl and boundDjinni into the same SCC!
        assertEquals(
            graph.sccTopology().sccIdOf(goldenBowl),
            graph.sccTopology().sccIdOf(boundDjinni),
            "Sanity check: raw Tarjan merges goldenBowl & boundDjinni via ritual multi-output"
        );

        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(gold, stone),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, DefaultHumanGuidanceView.empty(), true);

        assertTrue(
            oracle.assess(boundDjinni, 1L, ProgressionState.overworldDefault).isPresent(),
            "Residual source-SCC hub (bound_djinni) must be acquirable despite raw-SCC merge with craftable golden_bowl"
        );
        assertFalse(
            oracle.assess(callingDjinni, 1L, ProgressionState.overworldDefault).isPresent(),
            "calling_djinni must be crafted from bound_djinni"
        );
        assertFalse(
            oracle.assess(goldenBowl, 1L, ProgressionState.overworldDefault).isPresent(),
            "golden_bowl is globally craftable from gold + stone"
        );
        assertFalse(
            oracle.assess(dragonSoul, 1L, ProgressionState.overworldDefault).isPresent(),
            "Downstream target SCC (dragon_soul) must NEVER be admitted as a source-SCC leaf"
        );

        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            boundary,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault,
            ContextAttributeView.empty
        );
        DefaultPlanningService service = new DefaultPlanningService(graph);
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(graph, DefaultCostMetadataProvider.instance);

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(dragonSoul, 1L)),
            ctx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = service.planOnce(req);
        assertEquals(
            PlanningStatus.feasible,
            res.status(),
            () -> "Horn-SAT residual SCC regression failed: " + res.diagnostics().unmetResources()
        );
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(verifier.verify(res.paretoPlans().get(0), req).valid());
    }

    @Test
    void atm10LiteRegression_noCatalystMachineRecipe_fluxDust_passesSolverAndVerifier() {
        // Reproduces JEI in-world/machine-less categories (e.g. fluxnetworks:creating_flux for flux_dust,
        // croptopia:salt) where handCraftable=false AND compatibleMachines is empty.
        // ConeExtractor admitted them (targetsReachable=true) while Potentials, Netting, and Verifier
        // previously rejected them with NO_SOURCE / ERR_MACHINE_NOT_AVAILABLE.
        ComponentStackKey redstone = item("atm4:redstone");
        ComponentStackKey fluxDust = item("atm4:flux_dust");
        ComponentStackKey fluxCore = item("atm4:flux_core");

        RawRecipeRecord inWorldFlux = new RawRecipeRecord(
            Namespace.parse("atm4:creating_flux"),
            "custom",
            Optional.of(ResourceLocation.parse("atm4:flux_dust")),
            List.of(),
            List.of(slot(redstone, 1)),
            List.of(out(fluxDust, 1)),
            Map.of(),
            0L,
            Set.of(),
            Set.of(),
            RecipeEvidenceTier.tierA,
            1.0,
            Optional.empty(),
            false
        );
        List<RawRecipeRecord> recs = List.of(
            inWorldFlux,
            synthRec("atm4:craft", "atm4:make_flux_core", List.of(), List.of(slot(fluxDust, 4)), List.of(out(fluxCore, 1)))
        );

        CompiledRecipeGraph graph = compile(recs);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(redstone),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, DefaultHumanGuidanceView.empty(), true);
        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            boundary,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault,
            ContextAttributeView.empty
        );
        DefaultPlanningService service = new DefaultPlanningService(graph);
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(graph, DefaultCostMetadataProvider.instance);

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(fluxCore, 2L)),
            ctx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = service.planOnce(req);
        assertEquals(
            PlanningStatus.feasible,
            res.status(),
            () -> "No-catalyst-machine recipe (flux_dust) failed: " + res.diagnostics().unmetResources()
        );
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(verifier.verify(res.paretoPlans().get(0), req).valid());
    }

    @Test
    void atm10LiteRegression_multiOutputLowTierByproductInScc_keepsPrimaryOutputActive() {
        // Reproduces multi-output recipes that return a low-tier container/byproduct (e.g. glass_bottle at tier 0)
        // alongside a higher-tier product (e.g. salt / pink_slime at tier 2) whose output is in an SCC.
        // Previously, ConeExtractor computed psi = MIN(tier[outputs]) = 0, deactivating the recipe while
        // leaving tier[salt] = 2 < INF, causing Netting to fail with NO_SOURCE despite targetsReachable=true.
        ComponentStackKey glass = item("atm5:glass");
        ComponentStackKey bottle = item("atm5:bottle");
        ComponentStackKey waterBottle = item("atm5:water_bottle");
        ComponentStackKey salt = item("atm5:salt");
        ComponentStackKey saltBlock = item("atm5:salt_block");
        ComponentStackKey meal = item("atm5:meal");

        List<RawRecipeRecord> recs = List.of(
            synthRec("atm5:craft", "atm5:make_bottle", List.of(), List.of(slot(glass, 3)), List.of(out(bottle, 3))),
            synthRec("atm5:craft", "atm5:fill_water_bottle", List.of(), List.of(slot(bottle, 1)), List.of(out(waterBottle, 1))),
            // Multi-output recipe: water_bottle (tier 2) -> salt (tier 3, in SCC) + bottle (tier 1, low-tier return!)
            synthRec("atm5:smelting", "atm5:salt_from_water_bottle", List.of(), List.of(slot(waterBottle, 1)), List.of(out(salt, 1), out(bottle, 1))),
            synthRec("atm5:craft", "atm5:pack_salt", List.of(), List.of(slot(salt, 9)), List.of(out(saltBlock, 1))),
            synthRec("atm5:craft", "atm5:unpack_salt", List.of(), List.of(slot(saltBlock, 1)), List.of(out(salt, 9))),
            synthRec("atm5:craft", "atm5:make_meal", List.of(), List.of(slot(salt, 2)), List.of(out(meal, 1)))
        );

        CompiledRecipeGraph graph = compile(recs);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(glass),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, DefaultHumanGuidanceView.empty(), true);
        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            boundary,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault,
            ContextAttributeView.empty
        );
        DefaultPlanningService service = new DefaultPlanningService(graph);
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(graph, DefaultCostMetadataProvider.instance);

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(meal, 1L)),
            ctx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = service.planOnce(req);
        assertEquals(
            PlanningStatus.feasible,
            res.status(),
            () -> "Multi-output low-tier byproduct in SCC failed: " + res.diagnostics().unmetResources()
        );
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(verifier.verify(res.paretoPlans().get(0), req).valid());
    }

    @Test
    void atm10LiteRegression_highCompressionChainExceedingOneMillionBatches() {
        // Reproduces ATM-style 7x compressed blocks (9^7 = 4,782,969 base items + packing batches > 5.3M batches),
        // which previously tripped Netting.maxTotalBatches = 1_000_000L and misreported NO_SOURCE on the
        // lowest-tier item popped at the 1,000,000th batch.
        ComponentStackKey rawOre = item("atm6:raw_ore");
        ComponentStackKey ingot = item("atm6:ingot");
        List<RawRecipeRecord> recs = new ArrayList<>();
        recs.add(synthRec("atm6:smelt", "atm6:smelt_ore", List.of(), List.of(slot(rawOre, 1)), List.of(out(ingot, 1))));
        ComponentStackKey prev = ingot;
        for (int tier = 1; tier <= 7; tier++) {
            ComponentStackKey cur = item("atm6:compressed_" + tier + "x");
            recs.add(synthRec("atm6:craft", "atm6:pack_" + tier, List.of(), List.of(slot(prev, 9)), List.of(out(cur, 1))));
            recs.add(synthRec("atm6:craft", "atm6:unpack_" + tier, List.of(), List.of(slot(cur, 1)), List.of(out(prev, 9))));
            prev = cur;
        }
        ComponentStackKey target7x = prev;

        CompiledRecipeGraph graph = compile(recs);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(rawOre),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, DefaultHumanGuidanceView.empty(), true);
        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            boundary,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault,
            ContextAttributeView.empty
        );
        DefaultPlanningService service = new DefaultPlanningService(graph);
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(graph, DefaultCostMetadataProvider.instance);

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target7x, 1L)),
            ctx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = service.planOnce(req);
        assertEquals(
            PlanningStatus.feasible,
            res.status(),
            () -> "7x compressed block (>5M batches) failed: " + res.diagnostics().unmetResources()
        );
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(verifier.verify(res.paretoPlans().get(0), req).valid());
    }

    @Test
    void atm10LiteRegression_selfOutputJeiCatalystMachine_fluxDust() {
        // Reproduces Flux Networks JEI quirk: creating_flux registers flux_dust ITSELF as the recipe
        // catalyst machine for (redstone -> flux_dust). Previously Netting.provisionMachine incremented
        // vec.need[flux_dust] += 1 during the very recipe producing flux_dust, leaving a 1-item deficit
        // and failing with NO_SOURCE.
        ComponentStackKey redstone = item("atm7:redstone");
        ComponentStackKey fluxDust = item("atm7:flux_dust");
        ComponentStackKey fluxCore = item("atm7:flux_core");

        List<RawRecipeRecord> recs = List.of(
            synthRec("atm7:creating_flux", "atm7:make_flux_dust", List.of("atm7:flux_dust"), List.of(slot(redstone, 1)), List.of(out(fluxDust, 1))),
            synthRec("atm7:craft", "atm7:make_flux_core", List.of(), List.of(slot(fluxDust, 4)), List.of(out(fluxCore, 1)))
        );

        CompiledRecipeGraph graph = compile(recs);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(redstone),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, DefaultHumanGuidanceView.empty(), true);
        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            boundary,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault,
            ContextAttributeView.empty
        );
        DefaultPlanningService service = new DefaultPlanningService(graph);
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(graph, DefaultCostMetadataProvider.instance);

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(fluxCore, 3L)),
            ctx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = service.planOnce(req);
        assertEquals(
            PlanningStatus.feasible,
            res.status(),
            () -> "Self-output JEI catalyst machine (flux_dust) failed: " + res.diagnostics().unmetResources()
        );
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(verifier.verify(res.paretoPlans().get(0), req).valid());
    }

    @Test
    void atm10LiteRegression_sixCyclicModdedMachinesDetachCleanlyBeyondOldAttemptCap() {
        // Reproduces 6 independent modded machines whose recipes require their own intermediate outputs
        // (exceeding the old SchedulerAndFinalizer attempt < 4 cap).
        ComponentStackKey iron = item("atm8:iron");
        List<RawRecipeRecord> recs = new ArrayList<>();
        List<RawIngredientSlot> finalSlots = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String machId = "atm8:machine_" + i;
            ComponentStackKey machItem = item(machId);
            ComponentStackKey part = item("atm8:part_" + i);
            recs.add(synthRec("atm8:sys_" + i, "atm8:make_part_" + i, List.of(machId), List.of(slot(iron, 2)), List.of(out(part, 1))));
            recs.add(synthRec("atm8:craft", "atm8:make_mach_" + i, List.of(), List.of(slot(part, 1), slot(iron, 4)), List.of(out(machItem, 1))));
            finalSlots.add(slot(part, 1));
        }
        ComponentStackKey megaTarget = item("atm8:mega_star");
        recs.add(synthRec("atm8:craft", "atm8:make_mega_star", List.of(), finalSlots, List.of(out(megaTarget, 1))));

        CompiledRecipeGraph graph = compile(recs);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            Set.of(iron),
            List.of()
        );
        DefaultAcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, DefaultHumanGuidanceView.empty(), true);
        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            boundary,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault,
            ContextAttributeView.empty
        );
        DefaultPlanningService service = new DefaultPlanningService(graph);
        DefaultPlanVerifier verifier = new DefaultPlanVerifier(graph, DefaultCostMetadataProvider.instance);

        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(megaTarget, 1L)),
            ctx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = service.planOnce(req);
        assertEquals(
            PlanningStatus.feasible,
            res.status(),
            () -> "6 cyclic modded machines failed: " + res.diagnostics().unmetResources()
        );
        assertFalse(res.paretoPlans().isEmpty());
        assertTrue(verifier.verify(res.paretoPlans().get(0), req).valid());
    }

    private void checkPartialStockFeasibility(
        ComponentStackKey target,
        long qty,
        Map<ComponentStackKey, Long> stock,
        PreferenceModifiers.StockReferenceMode mode,
        List<String> violations
    ) {
        var ctx = vanillaFactory.createContext(
            null,
            null,
            null,
            StockLedger.empty,
            ProgressionState.overworldDefault,
            List.of(),
            List.of()
        ).withInventory(new InventorySnapshot(new StockLedger(stock), StockLedger.empty));
        PlanningProfile profile = PlanningProfile.defaultAutoSmart()
                .withModifiers(PreferenceModifiers.defaults.withStockMode(mode));
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, qty)),
            ctx,
            profile,
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = vanillaService.planOnce(req);
        if (res.status() != PlanningStatus.feasible) {
            violations.add(
                "PARTIAL_STOCK_INFEASIBLE target=" + target + " qty=" + qty + " mode=" + mode
                        + " stock=" + stock + " status=" + res.status()
                        + " unmet=" + res.diagnostics().unmetResources()
            );
        } else {
            for (ProductionPlan p : res.paretoPlans()) {
                var cert = vanillaVerifier.verify(p, req);
                if (!cert.valid()) {
                    violations.add(
                        "PARTIAL_STOCK_VERIFIER target=" + target + " qty=" + qty + " mode=" + mode
                                + " stock=" + stock + " violations=" + cert.violations()
                    );
                }
            }
        }
    }

    private void checkGuidanceFeasibility(
        String label,
        ComponentStackKey target,
        List<GuidanceRule> rules,
        List<String> failures
    ) {
        var ctx = vanillaFactory.createContext(
            null,
            null,
            null,
            StockLedger.empty,
            ProgressionState.overworldDefault,
            rules,
            List.of()
        );
        PlanningRequest req = new PlanningRequest(
            List.of(new TargetDemand(target, 1L)),
            ctx,
            PlanningProfile.defaultAutoSmart(),
            PlanningBudget.defaultInteractive()
        );
        PlanningResult res = vanillaService.planOnce(req);
        if (res.status() != PlanningStatus.feasible) {
            failures.add(
                label + " target=" + target + " status=" + res.status()
                        + " unmet=" + res.diagnostics().unmetResources()
            );
        } else {
            for (ProductionPlan p : res.paretoPlans()) {
                var cert = vanillaVerifier.verify(p, req);
                if (!cert.valid()) {
                    failures.add(label + "_VERIFIER target=" + target + " violations=" + cert.violations());
                }
            }
        }
    }

    private static List<ComponentStackKey> pickDiverseVanillaSample(int count, Random rng) {
        LinkedHashSet<ComponentStackKey> picks = new LinkedHashSet<>();
        for (String id : List.of(
            "minecraft:campfire",
            "minecraft:anvil",
            "minecraft:piston",
            "minecraft:observer",
            "minecraft:hopper_minecart",
            "minecraft:blast_furnace",
            "minecraft:enchanting_table",
            "minecraft:brewing_stand",
            "minecraft:cake",
            "minecraft:lectern",
            "minecraft:scaffolding",
            "minecraft:crossbow",
            "minecraft:lantern",
            "minecraft:compass",
            "minecraft:clock",
            "minecraft:bookshelf",
            "minecraft:redstone_lamp",
            "minecraft:repeater",
            "minecraft:comparator",
            "minecraft:dispenser",
            "minecraft:daylight_detector",
            "minecraft:powered_rail",
            "minecraft:shield",
            "minecraft:grindstone",
            "minecraft:tnt"
        )) {
            ComponentStackKey k = realItem(id);
            if (cleanVanillaPlans.containsKey(k)) {
                picks.add(k);
            }
        }
        List<ComponentStackKey> pool = new ArrayList<>(feasibleVanillaItems);
        Collections.shuffle(pool, rng);
        for (ComponentStackKey k : pool) {
            if (picks.size() >= count) break;
            picks.add(k);
        }
        return List.copyOf(picks);
    }

    private record SyntheticScenario(
        CompiledRecipeGraph graph,
        PlanningContext baseContext,
        ComponentStackKey target,
        long amount,
        List<ComponentStackKey> sccNodes,
        List<ComponentStackKey> intermediates
    ) {}

    private static SyntheticScenario buildAdversarialGraph(int seed, Random rng) {
        List<RawRecipeRecord> recs = new ArrayList<>();
        Set<ComponentStackKey> naturals = new LinkedHashSet<>();
        List<ComponentStackKey> sccNodes = new ArrayList<>();
        List<ComponentStackKey> intermediates = new ArrayList<>();

        // Base natural leaves
        int leafCount = 3 + rng.nextInt(4);
        List<ComponentStackKey> leaves = new ArrayList<>();
        for (int i = 0; i < leafCount; i++) {
            ComponentStackKey lf = item("fuzz:leaf_" + i);
            leaves.add(lf);
            naturals.add(lf);
        }

        // Build a 3-node SCC (a <-> b <-> c -> a) with packing/unpacking & an acyclic entry from leaf_0
        ComponentStackKey sccA = item("fuzz:scc_a");
        ComponentStackKey sccB = item("fuzz:scc_b");
        ComponentStackKey sccC = item("fuzz:scc_c");
        sccNodes.addAll(List.of(sccA, sccB, sccC));
        int packFactor = 4 + rng.nextInt(6); // 4..9
        recs.add(synthRec("fuzz:craft", "fuzz:leaf_to_scca", List.of(), List.of(slot(leaves.get(0), 1)), List.of(out(sccA, 2))));
        recs.add(synthRec("fuzz:craft", "fuzz:scca_to_sccb", List.of(), List.of(slot(sccA, packFactor)), List.of(out(sccB, 1))));
        recs.add(synthRec("fuzz:craft", "fuzz:sccb_to_scca", List.of(), List.of(slot(sccB, 1)), List.of(out(sccA, packFactor))));
        recs.add(synthRec("fuzz:craft", "fuzz:sccb_to_sccc", List.of(), List.of(slot(sccB, 1)), List.of(out(sccC, 2))));
        recs.add(synthRec("fuzz:craft", "fuzz:sccc_to_scca", List.of(), List.of(slot(sccC, 2)), List.of(out(sccA, packFactor))));

        // Optional machine chain (depth 1..2)
        ComponentStackKey mach1 = item("fuzz:press");
        intermediates.add(mach1);
        recs.add(
            synthRec(
                "fuzz:craft",
                "fuzz:build_press",
                List.of(),
                List.of(slot(sccA, 3), slot(leaves.get(1), 2)),
                List.of(out(mach1, 1))
            )
        );

        // Multi-output coproduction recipe on press
        ComponentStackKey inter1 = item("fuzz:plate");
        ComponentStackKey byprod = item("fuzz:scrap");
        intermediates.add(inter1);
        recs.add(
            synthRec(
                "fuzz:pressing",
                "fuzz:press_plate",
                List.of("fuzz:press"),
                List.of(slot(sccA, 2)),
                List.of(out(inter1, 2), out(byprod, 1))
            )
        );

        // High-fanout tag (18 members: 2 valid craftable/natural, 16 dead/unproducible or natural)
        List<ComponentStackKey> tagMembers = new ArrayList<>();
        tagMembers.add(leaves.get(leaves.size() - 1));
        ComponentStackKey tagCrafted = item("fuzz:tag_good");
        intermediates.add(tagCrafted);
        recs.add(
            synthRec(
                "fuzz:craft",
                "fuzz:make_tag_good",
                List.of(),
                List.of(slot(leaves.get(1), 1)),
                List.of(out(tagCrafted, 2))
            )
        );
        tagMembers.add(tagCrafted);
        for (int i = 0; i < 16; i++) {
            tagMembers.add(item("fuzz:tag_extra_" + i));
        }
        Collections.shuffle(tagMembers, rng);

        // Optional durability catalyst
        List<RawIngredientSlot> finalInputs = new ArrayList<>();
        finalInputs.add(slot(sccA, 3 + rng.nextInt(4))); // always > partial stock of 1..3
        finalInputs.add(slot(inter1, 2));
        finalInputs.add(tagSlot(itemTag("fuzz:any_filler_" + seed), tagMembers, 1));
        if (rng.nextBoolean()) {
            ComponentStackKey hammer = item("fuzz:hammer");
            intermediates.add(hammer);
            recs.add(
                synthRec(
                    "fuzz:craft",
                    "fuzz:make_hammer",
                    List.of(),
                    List.of(slot(sccA, 2), slot(leaves.get(0), 1)),
                    List.of(out(hammer, 1))
                )
            );
            finalInputs.add(durabilityCatalyst(hammer, 1, 8));
        }

        ComponentStackKey target = item("fuzz:target_" + seed);
        recs.add(synthRec("fuzz:craft", "fuzz:final_target", List.of(), finalInputs, List.of(out(target, 1))));

        CompiledRecipeGraph graph = compile(recs);
        BaseBoundarySnapshot boundary = new BaseBoundarySnapshot(
            Map.of(),
            Set.of(),
            Set.of(),
            naturals,
            List.of()
        );
        AcquisitionOracle oracle = new DefaultAcquisitionOracle(graph, boundary, DefaultHumanGuidanceView.empty(), false);
        PlanningContext ctx = new PlanningContext(
            InventorySnapshot.empty,
            FacilitySnapshot.empty,
            boundary,
            oracle,
            DefaultHumanGuidanceView.empty(),
            ProgressionState.overworldDefault,
            ContextAttributeView.empty
        );
        return new SyntheticScenario(graph, ctx, target, 1L + rng.nextInt(4), sccNodes, intermediates);
    }

    private static RawRecipeRecord synthRec(
        String systemId,
        String id,
        List<String> machines,
        List<RawIngredientSlot> ins,
        List<RawOutputSlot> outs
    ) {
        List<MachineEntry> mEntries = machines.stream().map(OfflineContentTypes::machine).toList();
        Set<Namespace> sysTags = machines.isEmpty()
                ? Set.of(Namespace.parse("cirrus:hand_craftable"))
                : Set.of();
        return new RawRecipeRecord(
            Namespace.parse(systemId),
            "custom",
            Optional.of(ResourceLocation.parse(id)),
            mEntries,
            ins,
            outs,
            Map.of(),
            0L,
            sysTags,
            Set.of(),
            RecipeEvidenceTier.tierA,
            1.0,
            Optional.empty(),
            false
        );
    }

    // -------------------------------------------------------------------------
    // Real Minecraft 1.21.1 vanilla recipe & item-tag loader from test classpath
    // -------------------------------------------------------------------------

    private static List<RawRecipeRecord> loadVanilla1211RecipesFromClasspath() throws IOException {
        Path mcJar = locateMinecraftJar();
        Map<String, List<String>> rawTags = new HashMap<>();
        Map<String, JsonObject> rawRecipes = new TreeMap<>();

        try (JarFile jar = new JarFile(mcJar.toFile())) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.startsWith("data/minecraft/tags/item/") && name.endsWith(".json")) {
                    String tagPath = name.substring("data/minecraft/tags/item/".length(), name.length() - ".json".length());
                    try (var reader = new InputStreamReader(jar.getInputStream(entry), StandardCharsets.UTF_8)) {
                        JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
                        List<String> vals = new ArrayList<>();
                        JsonArray arr = obj.getAsJsonArray("values");
                        if (arr != null) {
                            for (JsonElement el : arr) {
                                if (el.isJsonPrimitive()) {
                                    vals.add(el.getAsString());
                                } else if (el.isJsonObject() && el.getAsJsonObject().has("id")) {
                                    vals.add(el.getAsJsonObject().get("id").getAsString());
                                }
                            }
                        }
                        rawTags.put("minecraft:" + tagPath, vals);
                    }
                } else if (name.startsWith("data/minecraft/recipe/") && name.endsWith(".json")) {
                    String recPath = name.substring("data/minecraft/recipe/".length(), name.length() - ".json".length());
                    try (var reader = new InputStreamReader(jar.getInputStream(entry), StandardCharsets.UTF_8)) {
                        rawRecipes.put("minecraft:" + recPath, JsonParser.parseReader(reader).getAsJsonObject());
                    }
                }
            }
        }

        // Resolve nested item tags recursively.
        Map<String, List<ComponentStackKey>> resolvedTags = new HashMap<>();
        for (String tagId : rawTags.keySet()) {
            resolveTag(tagId, rawTags, resolvedTags, new HashSet<>());
        }

        List<RawRecipeRecord> out = new ArrayList<>(rawRecipes.size());
        Set<Namespace> handTags = Set.of(Namespace.parse("cirrus:hand_craftable"));
        Set<Namespace> emptyTags = Set.of();

        for (var entry : rawRecipes.entrySet()) {
            String recId = entry.getKey();
            JsonObject obj = entry.getValue();
            if (!obj.has("type")) continue;
            String type = obj.get("type").getAsString();

            switch (type) {
                case "minecraft:crafting_shaped" -> {
                    RawOutputSlot result = parseResult(obj.getAsJsonObject("result"));
                    if (result == null) continue;
                    JsonArray pattern = obj.getAsJsonArray("pattern");
                    JsonObject keyObj = obj.getAsJsonObject("key");
                    if (pattern == null || keyObj == null) continue;
                    int rows = pattern.size();
                    int cols = 0;
                    Map<Character, Long> counts = new LinkedHashMap<>();
                    for (JsonElement rowEl : pattern) {
                        String row = rowEl.getAsString();
                        cols = Math.max(cols, row.length());
                        for (int i = 0; i < row.length(); i++) {
                            char ch = row.charAt(i);
                            if (ch != ' ') {
                                counts.merge(ch, 1L, Long::sum);
                            }
                        }
                    }
                    List<RawIngredientSlot> ins = new ArrayList<>();
                    boolean valid = true;
                    for (var ce : counts.entrySet()) {
                        JsonElement ingEl = keyObj.get(String.valueOf(ce.getKey()));
                        RawIngredientSlot slot = parseIngredient(ingEl, ce.getValue(), resolvedTags);
                        if (slot == null) {
                            valid = false;
                            break;
                        }
                        ins.add(slot);
                    }
                    if (!valid || ins.isEmpty()) continue;
                    boolean hand = rows <= 2 && cols <= 2;
                    List<MachineEntry> machines = hand
                            ? List.of()
                            : List.of(realMachine("minecraft:crafting_table"));
                    out.add(vanillaRecord("minecraft:crafting", recId, machines, ins, List.of(result), hand ? handTags : emptyTags));
                }
                case "minecraft:crafting_shapeless" -> {
                    RawOutputSlot result = parseResult(obj.getAsJsonObject("result"));
                    JsonArray ings = obj.getAsJsonArray("ingredients");
                    if (result == null || ings == null || ings.isEmpty()) continue;
                    Map<String, RawIngredientSlot> merged = new LinkedHashMap<>();
                    boolean valid = true;
                    for (JsonElement ingEl : ings) {
                        RawIngredientSlot slot = parseIngredient(ingEl, 1L, resolvedTags);
                        if (slot == null) {
                            valid = false;
                            break;
                        }
                        String sig = slot.tagKey().map(Object::toString).orElse("") + "|" + slot.candidates();
                        merged.merge(
                            sig,
                            slot,
                            (a, b) -> new RawIngredientSlot(
                                a.tagKey(),
                                a.candidates(),
                                a.amount() + b.amount(),
                                a.matchMode()
                            )
                        );
                    }
                    if (!valid || merged.isEmpty()) continue;
                    boolean hand = ings.size() <= 4;
                    List<MachineEntry> machines = hand
                            ? List.of()
                            : List.of(realMachine("minecraft:crafting_table"));
                    out.add(
                        vanillaRecord(
                            "minecraft:crafting",
                            recId,
                            machines,
                            List.copyOf(merged.values()),
                            List.of(result),
                            hand ? handTags : emptyTags
                        )
                    );
                }
                case "minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking" -> {
                    RawOutputSlot result = parseResult(obj.getAsJsonObject("result"));
                    RawIngredientSlot inSlot = parseIngredient(obj.get("ingredient"), 1L, resolvedTags);
                    if (result == null || inSlot == null) continue;
                    String machineId = switch (type) {
                        case "minecraft:blasting" -> "minecraft:blast_furnace";
                        case "minecraft:smoking" -> "minecraft:smoker";
                        case "minecraft:campfire_cooking" -> "minecraft:campfire";
                        default -> "minecraft:furnace";
                    };
                    out.add(
                        vanillaRecord(
                            type,
                            recId,
                            List.of(realMachine(machineId)),
                            List.of(inSlot),
                            List.of(result),
                            emptyTags
                        )
                    );
                }
                case "minecraft:stonecutting" -> {
                    RawOutputSlot result = parseResult(obj.getAsJsonObject("result"));
                    RawIngredientSlot inSlot = parseIngredient(obj.get("ingredient"), 1L, resolvedTags);
                    if (result == null || inSlot == null) continue;
                    out.add(
                        vanillaRecord(
                            "minecraft:stonecutting",
                            recId,
                            List.of(realMachine("minecraft:stonecutter")),
                            List.of(inSlot),
                            List.of(result),
                            emptyTags
                        )
                    );
                }
                case "minecraft:smithing_transform" -> {
                    RawOutputSlot result = parseResult(obj.getAsJsonObject("result"));
                    RawIngredientSlot tpl = parseIngredient(obj.get("template"), 1L, resolvedTags);
                    RawIngredientSlot base = parseIngredient(obj.get("base"), 1L, resolvedTags);
                    RawIngredientSlot add = parseIngredient(obj.get("addition"), 1L, resolvedTags);
                    if (result == null || tpl == null || base == null || add == null) continue;
                    out.add(
                        vanillaRecord(
                            "minecraft:smithing",
                            recId,
                            List.of(realMachine("minecraft:smithing_table")),
                            List.of(tpl, base, add),
                            List.of(result),
                            emptyTags
                        )
                    );
                }
                default -> {
                    // Skip special dynamic crafting recipes (firework, armor dye, tipped arrow, etc.)
                }
            }
        }
        return out;
    }

    private static ComponentStackKey realItem(String id) {
        ResourceLocation rl = ResourceLocation.parse(id);
        if (BuiltInRegistries.ITEM.containsKey(rl)) {
            Item it = BuiltInRegistries.ITEM.get(rl);
            if (it != Items.AIR) {
                return ComponentStackKey.ofItem(it);
            }
        }
        return item(id);
    }

    private static MachineEntry realMachine(String id) {
        ResourceLocation rl = ResourceLocation.parse(id);
        if (BuiltInRegistries.ITEM.containsKey(rl)) {
            Item it = BuiltInRegistries.ITEM.get(rl);
            if (it != Items.AIR) {
                return MachineEntry.fromKey(ComponentStackKey.ofItem(it));
            }
        }
        return OfflineContentTypes.machine(id);
    }

    private static RawRecipeRecord vanillaRecord(
        String systemId,
        String recId,
        List<MachineEntry> machines,
        List<RawIngredientSlot> ins,
        List<RawOutputSlot> outs,
        Set<Namespace> sysTags
    ) {
        return new RawRecipeRecord(
            Namespace.parse(systemId),
            "vanilla",
            Optional.of(ResourceLocation.parse(recId)),
            machines,
            ins,
            outs,
            Map.of(),
            0L,
            sysTags,
            Set.of(),
            RecipeEvidenceTier.tierA,
            1.0,
            Optional.empty(),
            false
        );
    }

    private static @Nullable RawOutputSlot parseResult(@Nullable JsonObject resObj) {
        if (resObj == null || !resObj.has("id")) return null;
        String id = resObj.get("id").getAsString();
        long count = resObj.has("count") ? resObj.get("count").getAsLong() : 1L;
        return out(realItem(id), Math.max(1L, count));
    }

    private static @Nullable RawIngredientSlot parseIngredient(
        @Nullable JsonElement el,
        long amount,
        Map<String, List<ComponentStackKey>> resolvedTags
    ) {
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("item")) {
                return slot(realItem(obj.get("item").getAsString()), amount);
            }
            if (obj.has("tag")) {
                String tagId = obj.get("tag").getAsString();
                if (!tagId.contains(":")) tagId = "minecraft:" + tagId;
                List<ComponentStackKey> members = resolvedTags.get(tagId);
                if (members == null || members.isEmpty()) return null;
                return tagSlot(itemTag(tagId), members, amount);
            }
            return null;
        }
        if (el.isJsonArray()) {
            LinkedHashSet<ComponentStackKey> cands = new LinkedHashSet<>();
            for (JsonElement sub : el.getAsJsonArray()) {
                RawIngredientSlot subSlot = parseIngredient(sub, amount, resolvedTags);
                if (subSlot != null) {
                    cands.addAll(subSlot.candidates());
                }
            }
            if (cands.isEmpty()) return null;
            return new RawIngredientSlot(Optional.empty(), List.copyOf(cands), amount, SlotMatchMode.identity);
        }
        return null;
    }

    private static List<ComponentStackKey> resolveTag(
        String tagId,
        Map<String, List<String>> rawTags,
        Map<String, List<ComponentStackKey>> resolved,
        Set<String> visiting
    ) {
        List<ComponentStackKey> existing = resolved.get(tagId);
        if (existing != null) return existing;
        if (!visiting.add(tagId)) return List.of();
        LinkedHashSet<ComponentStackKey> out = new LinkedHashSet<>();
        for (String val : rawTags.getOrDefault(tagId, List.of())) {
            if (val.startsWith("#")) {
                String ref = val.substring(1);
                if (!ref.contains(":")) ref = "minecraft:" + ref;
                out.addAll(resolveTag(ref, rawTags, resolved, visiting));
            } else {
                String id = val.contains(":") ? val : "minecraft:" + val;
                out.add(realItem(id));
            }
        }
        visiting.remove(tagId);
        List<ComponentStackKey> list = List.copyOf(out);
        resolved.put(tagId, list);
        return list;
    }

    private static Path locateMinecraftJar() throws IOException {
        String cp = System.getProperty("java.class.path", "");
        for (String part : cp.split(System.getProperty("path.separator", ":"))) {
            if (part.isEmpty()) continue;
            Path p = Path.of(part);
            if (Files.isRegularFile(p) && p.getFileName().toString().endsWith(".jar") && hasFullVanillaData(p)) {
                return p;
            }
        }
        // Check NeoFormRuntime artifact cache in Gradle home as fallback.
        String gradleHome = System.getenv("GRADLE_USER_HOME");
        Path cacheRoot = gradleHome != null && !gradleHome.isEmpty()
                ? Path.of(gradleHome, "caches", "neoformruntime", "artifacts")
                : Path.of(System.getProperty("user.home"), ".gradle", "caches", "neoformruntime", "artifacts");
        if (Files.isDirectory(cacheRoot)) {
            try (var stream = Files.list(cacheRoot)) {
                Optional<Path> found = stream
                        .filter(f -> f.getFileName().toString().endsWith(".jar") && hasFullVanillaData(f))
                        .findFirst();
                if (found.isPresent()) {
                    return found.get();
                }
            }
        }
        throw new IOException("Could not locate Minecraft 1.21.1 jar containing full vanilla recipes & item tags");
    }

    private static boolean hasFullVanillaData(Path jarPath) {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            return jar.getEntry("data/minecraft/recipe/campfire.json") != null
                    && jar.getEntry("data/minecraft/tags/item/planks.json") != null;
        } catch (IOException e) {
            return false;
        }
    }
}
