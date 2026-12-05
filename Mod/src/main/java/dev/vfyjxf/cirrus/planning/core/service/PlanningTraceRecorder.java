package dev.vfyjxf.cirrus.planning.core.service;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.graph.CatalystSlot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ByproductEntry;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.PreparationSummary;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.planning.core.cone.ConeModel;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.lp.UnifiedConePlanner;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Pure-core flight-recorder diagnostic tracer for {@link DefaultPlanningService}.
 * Captures planning context, compiled-graph producers, cone reachability, oracle diagnosis,
 * unmet leaf chains, and verifier rejections as pretty-printed JSON with zero external dependencies.
 */
public final class PlanningTraceRecorder {

    public enum Mode {
        off,
        autoOnFailure,
        always
    }

    public record TraceSnapshot(
        String timestamp,
        String targetSummary,
        PlanningStatus status,
        String jsonPayload,
        @Nullable Path dumpedPath
    ) {}

    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus Trace");
    private static final DateTimeFormatter fileTimeFmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
    private static final int maxUnreachableNodes = 64;

    @FunctionalInterface
    public interface PlanLayoutEnricher {
        @Nullable
        Map<String, Object> enrich(CompiledRecipeGraph graph, PlanningResult result);
    }

    private static volatile Mode mode = Mode.autoOnFailure;
    private static volatile boolean fileOutputEnabled = true;
    private static volatile @Nullable Supplier<@Nullable Path> traceDirSupplier;
    private static volatile @Nullable PlanLayoutEnricher planLayoutEnricher;
    private static final AtomicReference<@Nullable TraceSnapshot> lastTrace = new AtomicReference<>();

    private PlanningTraceRecorder() {}

    public static Mode mode() {
        return mode;
    }

    public static void setMode(Mode newMode) {
        mode = newMode == null ? Mode.autoOnFailure : newMode;
    }

    public static void setFileOutputEnabled(boolean enabled) {
        fileOutputEnabled = enabled;
    }

    public static void setTraceDirectorySupplier(@Nullable Supplier<@Nullable Path> supplier) {
        traceDirSupplier = supplier;
    }

    public static void setPlanLayoutEnricher(@Nullable PlanLayoutEnricher enricher) {
        planLayoutEnricher = enricher;
    }

    public static @Nullable TraceSnapshot lastTrace() {
        return lastTrace.get();
    }

    public static boolean shouldRecord(PlanningStatus status) {
        Mode m = mode;
        if (m == Mode.off) return false;
        if (m == Mode.always) return true;
        return status != PlanningStatus.feasible;
    }

    public static @Nullable TraceSnapshot record(
        CompiledRecipeGraph graph,
        PlanningRequest request,
        ConeModel cone,
        boolean targetsReachable,
        int rawCandidatesCount,
        List<String> verifierRejections,
        PlanningResult result,
        boolean forceWriteFile
    ) {
        return record(
            graph,
            request,
            cone,
            targetsReachable,
            rawCandidatesCount,
            verifierRejections,
            result,
            forceWriteFile,
            List.of()
        );
    }

    public static @Nullable TraceSnapshot record(
        CompiledRecipeGraph graph,
        PlanningRequest request,
        ConeModel cone,
        boolean targetsReachable,
        int rawCandidatesCount,
        List<String> verifierRejections,
        PlanningResult result,
        boolean forceWriteFile,
        List<UnifiedConePlanner.LpAttemptDiagnostic> lpDiagnostics
    ) {
        if (!forceWriteFile && !shouldRecord(result.status())) {
            return null;
        }
        String ts = LocalDateTime.now().format(fileTimeFmt);
        String targetTag = buildTargetTag(request.targets());
        Map<String, Object> root = buildTraceTree(
            ts,
            graph,
            request,
            cone,
            targetsReachable,
            rawCandidatesCount,
            verifierRejections,
            result,
            lpDiagnostics == null ? List.of() : lpDiagnostics
        );
        String json = toPrettyJson(root);
        Path written = null;
        if (forceWriteFile || (fileOutputEnabled && shouldRecord(result.status()))) {
            written = tryWriteTraceFile(ts, targetTag, json);
        }
        TraceSnapshot snap = new TraceSnapshot(ts, targetTag, result.status(), json, written);
        lastTrace.set(snap);
        return snap;
    }

    public static @Nullable Path dumpLastTrace() throws IOException {
        TraceSnapshot snap = lastTrace.get();
        if (snap == null) {
            return null;
        }
        if (snap.dumpedPath() != null && Files.exists(snap.dumpedPath())) {
            return snap.dumpedPath();
        }
        Path dir = resolveTraceDir();
        if (dir == null) {
            return null;
        }
        Files.createDirectories(dir);
        Path out = dir.resolve("trace_" + snap.timestamp() + "_" + snap.targetSummary() + ".json");
        Files.writeString(out, snap.jsonPayload(), StandardCharsets.UTF_8);
        return out;
    }

    private static Map<String, Object> buildTraceTree(
        String timestamp,
        CompiledRecipeGraph graph,
        PlanningRequest request,
        ConeModel cone,
        boolean targetsReachable,
        int rawCandidatesCount,
        List<String> verifierRejections,
        PlanningResult result,
        List<UnifiedConePlanner.LpAttemptDiagnostic> lpDiagnostics
    ) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("timestamp", timestamp);
        root.put("status", result.status().name());
        root.put("elapsedMs", result.diagnostics().elapsedMillis());
        root.put("targetsReachable", targetsReachable);
        root.put("rawCandidates", rawCandidatesCount);
        root.put("paretoPlans", result.paretoPlans().size());
        root.put("conditionalPlans", result.conditionalPlans().size());

        // 1. Request & Modifiers
        Map<String, Object> reqObj = new LinkedHashMap<>();
        List<Map<String, Object>> targetsArr = new ArrayList<>();
        for (TargetDemand td : request.targets()) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("resource", td.resource().toString());
            t.put("amount", td.amount());
            targetsArr.add(t);
        }
        reqObj.put("targets", targetsArr);
        reqObj.put("preset", request.profile().preset().name());
        reqObj.put("stockMode", request.profile().modifiers().stockMode().name());
        reqObj.put("forbidFieldTrips", request.profile().modifiers().forbidFieldTrips());
        reqObj.put("maxSubgraphNodes", request.budget().maxSubgraphNodes());
        reqObj.put("maxSubgraphRecipes", request.budget().maxSubgraphRecipes());
        reqObj.put("usableStockEntries", request.context().inventory().allUsable().size());
        reqObj.put("ownedMachines", request.context().facilities().ownedMachines().size());
        reqObj.put("guidanceRules", request.context().guidance().allRules().size());
        root.put("request", reqObj);

        // 2. Compiled Graph Health & Target Producers
        Map<String, Object> graphObj = new LinkedHashMap<>();
        graphObj.put("compiledRecipes", graph.stats().compiledRecipes());
        graphObj.put("totalRawRecipes", graph.stats().totalRawRecipes());
        graphObj.put("producibleResources", graph.allProducibleResources().size());
        graphObj.put("cycleMacros", graph.allCycleMacros().size());
        Map<String, Object> targetProdsObj = new LinkedHashMap<>();
        for (TargetDemand td : request.targets()) {
            List<Map<String, Object>> parr = new ArrayList<>();
            for (CompiledRecipe rec : graph.producersOf(td.resource())) {
                parr.add(describeRecipe(rec));
            }
            targetProdsObj.put(td.resource().toString(), parr);
        }
        graphObj.put("targetGraphProducers", targetProdsObj);
        root.put("graph", graphObj);

        // 3. Cone Summary
        Map<String, Object> coneObj = new LinkedHashMap<>();
        coneObj.put("nodeCount", cone.nodeCount);
        coneObj.put("recipeCount", cone.recipeCount);
        coneObj.put("truncatedByBudget", cone.truncatedByBudget);
        coneObj.put("collapsedOrCandidates", cone.collapsedOrCandidates);
        coneObj.put("dormantResources", cone.dormantResources.size());
        root.put("cone", coneObj);

        // 4. Unmet & Verifier Rejections
        Map<String, Object> unmetObj = new LinkedHashMap<>();
        for (var e : result.diagnostics().unmetResources().entrySet()) {
            unmetObj.put(e.getKey().toString(), e.getValue());
        }
        root.put("unmetResources", unmetObj);

        if (!verifierRejections.isEmpty()) {
            root.put("verifierRejections", List.copyOf(verifierRejections));
        }

        if (!lpDiagnostics.isEmpty()) {
            List<Map<String, Object>> lpArr = new ArrayList<>(lpDiagnostics.size());
            for (UnifiedConePlanner.LpAttemptDiagnostic d : lpDiagnostics) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("preset", d.preset());
                item.put("allowLastResort", d.allowLastResort());
                item.put("allowConservedContainerLoops", d.allowConservedContainerLoops());
                item.put("cutRound", d.cutRound());
                item.put("maskedRecipeCount", d.maskedRecipeCount());
                item.put("lpRows", d.lpRows());
                item.put("lpCols", d.lpCols());
                item.put("lpNnz", d.lpNnz());
                item.put("lpStatus", d.lpStatus());
                item.put("lpPivots", d.lpPivots());
                item.put("lpMs", d.lpMs());
                item.put("schedMs", d.schedMs());
                item.put("phaseOneObjective", Double.isFinite(d.phaseOneObjective()) ? d.phaseOneObjective() : String.valueOf(d.phaseOneObjective()));
                item.put("maxAbsBasic", Double.isFinite(d.maxAbsBasic()) ? d.maxAbsBasic() : String.valueOf(d.maxAbsBasic()));
                item.put("schedOutcome", d.schedOutcome());
                if (d.cutVictimRecipe() != null) {
                    item.put("cutVictimRecipe", d.cutVictimRecipe());
                }
                if (!d.schedFailureReasons().isEmpty()) {
                    item.put("schedFailureReasons", d.schedFailureReasons());
                }
                if (!d.topFarkasRows().isEmpty()) {
                    item.put("topFarkasRows", d.topFarkasRows());
                }
                lpArr.add(item);
            }
            root.put("lpDiagnostics", lpArr);
        }

        // 5. Detailed Unreachable / Failed Node Diagnosis Chain
        DefaultAcquisitionOracle diagOracle = request.context().acquisitionOracle() instanceof DefaultAcquisitionOracle dao
                ? dao.withGuidance(request.context().guidance()).withDormantResources(cone.dormantResources)
                : null;
        if (!targetsReachable || !result.diagnostics().unmetResources().isEmpty()) {
            root.put(
                "unreachableChain",
                buildUnreachableChain(graph, request, cone, diagOracle, result.diagnostics().unmetResources().keySet())
            );
        }

        // 6. Full Production Plans (recipes, steps, costs, preparation, byproducts)
        if (!result.paretoPlans().isEmpty()) {
            List<Map<String, Object>> plansArr = new ArrayList<>(result.paretoPlans().size());
            for (ProductionPlan plan : result.paretoPlans()) {
                plansArr.add(describePlan(plan, graph));
            }
            root.put("plans", plansArr);
        }
        if (!result.conditionalPlans().isEmpty()) {
            List<Map<String, Object>> condArr = new ArrayList<>(result.conditionalPlans().size());
            for (ProductionPlan plan : result.conditionalPlans()) {
                condArr.add(describePlan(plan, graph));
            }
            root.put("conditionalPlanDetails", condArr);
        }

        // 7. DAG Layout & Edge Routing Geometry + Quality Metrics (via registered enricher)
        PlanLayoutEnricher enricher = planLayoutEnricher;
        if (enricher != null && !result.paretoPlans().isEmpty()) {
            try {
                Map<String, Object> dagLayoutObj = enricher.enrich(graph, result);
                if (dagLayoutObj != null && !dagLayoutObj.isEmpty()) {
                    root.put("dagLayout", dagLayoutObj);
                }
            } catch (RuntimeException e) {
                logger.warn("PlanLayoutEnricher failed during trace dump", e);
            }
        }
        return root;
    }

    private static Map<String, Object> describePlan(ProductionPlan plan, CompiledRecipeGraph graph) {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("planId", plan.planId());
        obj.put("strategyLabelKey", plan.strategyLabelKey());
        obj.put("stepCount", plan.steps().size());
        if (plan.conditionalDraft() && !plan.missingEvidenceKeys().isEmpty()) {
            obj.put("missingEvidence", plan.missingEvidenceKeys());
        }
        obj.put("costVector", describeCost(plan.totalCost()));

        PreparationSummary prep = plan.preparation();
        Map<String, Object> prepObj = new LinkedHashMap<>();
        List<Map<String, Object>> toAcquire = new ArrayList<>();
        for (var e : prep.toAcquireFromWorld().entries().entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("resource", e.getKey().displayId());
            row.put("amount", e.getValue());
            toAcquire.add(row);
        }
        prepObj.put("toAcquire", toAcquire);
        List<Map<String, Object>> machines = new ArrayList<>();
        for (var e : prep.machinesToProvision().entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("machine", e.getKey().canonicalKey());
            row.put("count", e.getValue());
            machines.add(row);
        }
        prepObj.put("machinesToProvision", machines);
        List<String> catalysts = new ArrayList<>();
        for (ComponentStackKey cat : prep.catalystsRequired()) {
            catalysts.add(cat.displayId());
        }
        prepObj.put("catalystsRequired", catalysts);
        List<Map<String, Object>> byproducts = new ArrayList<>();
        for (ByproductEntry byp : plan.surplusByproducts()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("resource", byp.resource().displayId());
            row.put("amount", byp.amount());
            row.put("producedByStepId", byp.producedByStepId());
            byproducts.add(row);
        }
        prepObj.put("surplusByproducts", byproducts);
        obj.put("preparation", prepObj);

        List<Map<String, Object>> stepsArr = new ArrayList<>(plan.steps().size());
        for (PlanStep step : plan.steps()) {
            stepsArr.add(describeStep(step, graph));
        }
        obj.put("steps", stepsArr);
        return obj;
    }

    private static Map<String, Object> describeCost(CostVector c) {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("humanActiveSeconds", round2(c.humanActiveSeconds()));
        obj.put("tripActiveSeconds", round2(c.tripActiveSeconds()));
        obj.put("passiveWaitSeconds", round2(c.passiveWaitSeconds()));
        obj.put("machineSetupCapital", round2(c.machineSetupCapital()));
        obj.put("materialScarcity", round2(c.materialScarcity()));
        obj.put("cognitiveFriction", round2(c.cognitiveFriction()));
        return obj;
    }

    private static Map<String, Object> describeStep(PlanStep step, CompiledRecipeGraph graph) {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("stepId", step.stepId());
        obj.put("kind", step.getClass().getSimpleName());
        obj.put("stepCost", describeCost(step.stepCost()));
        switch (step) {
            case CraftStep craft -> {
                obj.put("recipeKey", craft.recipeKey().toString());
                obj.put("system", craft.recipeKey().systemId().toString());
                obj.put("batches", craft.batches());
                craft.chosenMachine().filter(m -> !m.isEmpty()).ifPresent(m -> obj.put("chosenMachine", m.canonicalKey()));
                obj.put("executedByAutomation", craft.executedByAutomation());
                CompiledRecipe rec = graph.recipeByKey(craft.recipeKey()).orElse(null);
                List<Map<String, Object>> inputs = new ArrayList<>();
                if (rec != null) {
                    for (InputSlot slot : rec.inputs()) {
                        SlotBinding binding = craft.slotBindings().get(slot.slotIndex());
                        ComponentStackKey res = binding != null
                                ? binding.chosenResource()
                                : (slot.candidates().isEmpty() ? null : slot.candidates().get(0));
                        if (res != null) {
                            Map<String, Object> inObj = new LinkedHashMap<>();
                            inObj.put("slot", slot.slotIndex());
                            inObj.put("resource", res.displayId());
                            inObj.put("amount", slot.amountPerBatch() * Math.max(1L, craft.batches()));
                            inputs.add(inObj);
                        }
                    }
                    List<Map<String, Object>> outputs = new ArrayList<>();
                    for (OutputSlot out : rec.outputs()) {
                        Map<String, Object> outObj = new LinkedHashMap<>();
                        outObj.put("resource", out.resource().displayId());
                        outObj.put("amount", out.amountPerBatch() * Math.max(1L, craft.batches()));
                        outputs.add(outObj);
                    }
                    obj.put("outputs", outputs);
                    if (!rec.outputs().isEmpty()) {
                        obj.put("altGraphProducers", graph.producersOf(rec.outputs().get(0).resource()).size());
                    }
                }
                obj.put("inputs", inputs);
                if (!craft.catalystBindings().isEmpty()) {
                    List<String> cats = new ArrayList<>();
                    for (ComponentStackKey cat : craft.catalystBindings().values()) {
                        cats.add(cat.displayId());
                    }
                    obj.put("catalysts", cats);
                }
            }
            case AcquireStep acquire -> {
                obj.put("resource", acquire.resource().displayId());
                obj.put("amount", acquire.amount());
                obj.put("acquisitionKind", acquire.acquisitionKind().name());
                obj.put("graphProducers", graph.producersOf(acquire.resource()).size());
            }
            case ConvertStep convert -> {
                obj.put("conversionRecipeKey", convert.conversionRecipeKey().toString());
                obj.put("batches", convert.batches());
                CompiledRecipe rec = graph.recipeByKey(convert.conversionRecipeKey()).orElse(null);
                if (rec != null) {
                    List<Map<String, Object>> outputs = new ArrayList<>();
                    for (OutputSlot out : rec.outputs()) {
                        Map<String, Object> outObj = new LinkedHashMap<>();
                        outObj.put("resource", out.resource().displayId());
                        outObj.put("amount", out.amountPerBatch() * Math.max(1L, convert.batches()));
                        outputs.add(outObj);
                    }
                    obj.put("outputs", outputs);
                }
            }
            case ProvisionMachineStep prov -> {
                obj.put("machine", prov.machine().canonicalKey());
                obj.put("countToBuild", prov.countToBuild());
                obj.put("craftedByPredecessorSteps", prov.craftedByPredecessorSteps());
            }
            case CycleLoopStep loop -> {
                obj.put("iterations", loop.iterations());
                Map<String, Long> seed = new LinkedHashMap<>();
                for (var e : loop.workingSeedAmounts().entrySet()) {
                    seed.put(e.getKey().displayId(), e.getValue());
                }
                obj.put("workingSeed", seed);
                Map<String, Long> delta = new LinkedHashMap<>();
                for (var e : loop.netDeltaPerIteration().entrySet()) {
                    delta.put(e.getKey().displayId(), e.getValue());
                }
                obj.put("netDeltaPerIteration", delta);
            }
            case SetupLineStep setup -> {
                obj.put("systemId", setup.systemId().toString());
                obj.put("primaryMachine", setup.primaryMachine().canonicalKey());
                obj.put("targetOutput", setup.targetOutput().displayId());
            }
            case LinePullStep pull -> {
                obj.put("lineId", pull.lineId());
                obj.put("resource", pull.resource().displayId());
                obj.put("amount", pull.amount());
            }
        }
        return obj;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static List<Map<String, Object>> buildUnreachableChain(
        CompiledRecipeGraph graph,
        PlanningRequest request,
        ConeModel cone,
        @Nullable DefaultAcquisitionOracle diagOracle,
        Set<ComponentStackKey> unmetKeys
    ) {
        Map<Integer, List<Integer>> extractedProds = new HashMap<>();
        for (int r = 0; r < cone.recipeCount; r++) {
            for (int oi = cone.outStart[r]; oi < cone.outStart[r + 1]; oi++) {
                extractedProds.computeIfAbsent(cone.outRes[oi], ignored -> new ArrayList<>(2)).add(r);
            }
        }
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        boolean[] visited = new boolean[cone.nodeCount];
        for (TargetDemand td : request.targets()) {
            int lu = cone.localRes(td.resource());
            if (lu >= 0 && !visited[lu]) {
                visited[lu] = true;
                queue.add(lu);
            }
        }
        for (ComponentStackKey uk : unmetKeys) {
            int lu = cone.localRes(uk);
            if (lu >= 0 && !visited[lu]) {
                visited[lu] = true;
                queue.add(lu);
            }
        }
        List<Map<String, Object>> chain = new ArrayList<>();
        while (!queue.isEmpty() && chain.size() < maxUnreachableNodes) {
            int u = queue.poll();
            ComponentStackKey rk = cone.resKeys[u];
            Map<String, Object> nodeObj = new LinkedHashMap<>();
            nodeObj.put("resource", rk.toString());
            nodeObj.put("tier", cone.tier[u] >= ConeModel.infTier ? "INF" : Integer.toString(cone.tier[u]));
            nodeObj.put("usableStock", cone.usableStock[u]);
            nodeObj.put("inScc", graph.sccTopology().isInNonTrivialScc(rk));
            nodeObj.put("banned", cone.bannedRes[u]);
            nodeObj.put("freeBase", cone.freeBase[u]);
            nodeObj.put("hasLine", cone.bestLine[u] != null);
            nodeObj.put("hasAcq", cone.acquireOption[u] != null);
            if (diagOracle != null) {
                nodeObj.put("oracleDiagnosis", diagOracle.diagnose(rk, 1L, request.context().progression()));
            }
            nodeObj.put("graphProducers", graph.producersOf(rk).size());
            nodeObj.put("coneActiveProducers", cone.prodStart[u + 1] - cone.prodStart[u]);

            List<Integer> prods = extractedProds.getOrDefault(u, List.of());
            List<Map<String, Object>> prodArr = new ArrayList<>();
            for (int r : prods) {
                CompiledRecipe rec = cone.recObjects[r];
                Map<String, Object> rObj = describeRecipe(rec);
                rObj.put("activeBits", (int) cone.recActive[r]);
                rObj.put("compatMachines", cone.recCompatMachines[r].stream().map(Object::toString).toList());
                List<String> slotBindPreview = new ArrayList<>();
                for (int pos = cone.inStart[r]; pos < cone.inStart[r + 1]; pos++) {
                    int cs = cone.inClassStart[pos];
                    int ce = cone.inClassStart[pos + 1];
                    if (cs < ce) {
                        int rep = cone.classRep[cs];
                        slotBindPreview.add(cone.resKeys[rep] + "(tier=" + cone.tier[rep] + ",classes=" + (ce - cs) + ")");
                    } else {
                        slotBindPreview.add("EMPTY_CLASSES");
                    }
                }
                rObj.put("slotClasses", slotBindPreview);
                List<Map<String, Object>> blockedSlots = new ArrayList<>();
                for (InputSlot slot : rec.inputs()) {
                    boolean anyReachable = false;
                    List<String> missingCands = new ArrayList<>();
                    for (ComponentStackKey cand : slot.candidates()) {
                        int cu = cone.localRes(cand);
                        if (cu >= 0 && cone.tier[cu] < ConeModel.infTier) {
                            boolean hasReplen = cone.bestLine[cu] != null
                                    || cone.freeBase[cu]
                                    || cone.prodStart[cu] < cone.prodStart[cu + 1]
                                    || (cone.macrosByLocalOut.get(cu) != null && !cone.macrosByLocalOut.get(cu).isEmpty())
                                    || cone.acquireOption[cu] != null;
                            if (hasReplen) {
                                anyReachable = true;
                                break;
                            }
                            if (missingCands.size() < 4) {
                                missingCands.add(cand.toString() + "(tier=" + cone.tier[cu] + ",NO_REPLEN_SRC)");
                            }
                            if (!visited[cu]) {
                                visited[cu] = true;
                                queue.add(cu);
                            }
                            continue;
                        }
                        if (missingCands.size() < 4) {
                            missingCands.add(cand.toString() + (cu < 0 ? "(notInCone)" : "(tier=INF)"));
                        }
                        if (cu >= 0 && !visited[cu]) {
                            visited[cu] = true;
                            queue.add(cu);
                        }
                    }
                    if (!anyReachable) {
                        Map<String, Object> sObj = new LinkedHashMap<>();
                        sObj.put("slotIndex", slot.slotIndex());
                        sObj.put("amount", slot.amountPerBatch());
                        sObj.put("totalCandidates", slot.candidates().size());
                        sObj.put("sampleUnreachable", missingCands);
                        blockedSlots.add(sObj);
                    }
                }
                rObj.put("unreachableInputSlots", blockedSlots);
                if (!rec.catalysts().isEmpty()) {
                    List<Map<String, Object>> blockedCats = new ArrayList<>();
                    for (CatalystSlot cat : rec.catalysts()) {
                        boolean anyReachable = false;
                        List<String> missingCands = new ArrayList<>();
                        for (ComponentStackKey cand : cat.candidates()) {
                            int cu = cone.localRes(cand);
                            if (cu >= 0 && cone.tier[cu] < ConeModel.infTier) {
                                anyReachable = true;
                                break;
                            }
                            if (missingCands.size() < 4) {
                                missingCands.add(cand.toString() + (cu < 0 ? "(notInCone)" : "(tier=INF)"));
                            }
                            if (cu >= 0 && !visited[cu]) {
                                visited[cu] = true;
                                queue.add(cu);
                            }
                        }
                        if (!anyReachable) {
                            Map<String, Object> cObj = new LinkedHashMap<>();
                            cObj.put("slotIndex", cat.slotIndex());
                            cObj.put("totalCandidates", cat.candidates().size());
                            cObj.put("sampleUnreachable", missingCands);
                            blockedCats.add(cObj);
                        }
                    }
                    rObj.put("unreachableCatalystSlots", blockedCats);
                }
                prodArr.add(rObj);
            }
            nodeObj.put("coneExtractedProducers", prodArr);
            chain.add(nodeObj);
        }
        return chain;
    }

    private static Map<String, Object> describeRecipe(CompiledRecipe rec) {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("key", rec.key().shortString());
        obj.put("system", rec.key().systemId().toString());
        obj.put("role", rec.role().name());
        obj.put("advisory", rec.advisory().name());
        obj.put("handCraftable", rec.machineRequirement().handCraftable());
        obj.put("inputSlots", rec.inputs().size());
        obj.put("catalystSlots", rec.catalysts().size());
        obj.put("outputSlots", rec.outputs().size());
        return obj;
    }

    private static String buildTargetTag(List<TargetDemand> targets) {
        if (targets.isEmpty()) return "empty";
        var loc = targets.get(0).resource().location();
        String raw = loc != null ? loc.getPath() : targets.get(0).resource().toString();
        return raw.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static @Nullable Path tryWriteTraceFile(String ts, String targetTag, String json) {
        try {
            Path dir = resolveTraceDir();
            if (dir == null) {
                return null;
            }
            Files.createDirectories(dir);
            Path out = dir.resolve("trace_" + ts + "_" + targetTag + ".json");
            Files.writeString(out, json, StandardCharsets.UTF_8);
            logger.info("Wrote planning diagnostic trace to {}", out);
            return out;
        } catch (RuntimeException | LinkageError | IOException e) {
            return null;
        }
    }

    private static @Nullable Path resolveTraceDir() {
        Supplier<@Nullable Path> supplier = traceDirSupplier;
        if (supplier == null) {
            return null;
        }
        try {
            return supplier.get();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static String toPrettyJson(@Nullable Object value) {
        StringBuilder sb = new StringBuilder(2048);
        writeJsonValue(sb, value, 0);
        return sb.toString();
    }

    private static void writeJsonValue(StringBuilder sb, @Nullable Object value, int indent) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Boolean || value instanceof Number) {
            sb.append(value);
        } else if (value instanceof String s) {
            writeJsonString(sb, s);
        } else if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                sb.append("{}");
                return;
            }
            sb.append("{\n");
            int i = 0;
            int size = map.size();
            for (var e : map.entrySet()) {
                appendIndent(sb, indent + 2);
                writeJsonString(sb, String.valueOf(e.getKey()));
                sb.append(": ");
                writeJsonValue(sb, e.getValue(), indent + 2);
                if (++i < size) sb.append(',');
                sb.append('\n');
            }
            appendIndent(sb, indent);
            sb.append('}');
        } else if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                sb.append("[]");
                return;
            }
            sb.append("[\n");
            for (int i = 0; i < list.size(); i++) {
                appendIndent(sb, indent + 2);
                writeJsonValue(sb, list.get(i), indent + 2);
                if (i + 1 < list.size()) sb.append(',');
                sb.append('\n');
            }
            appendIndent(sb, indent);
            sb.append(']');
        } else {
            writeJsonString(sb, value.toString());
        }
    }

    private static void appendIndent(StringBuilder sb, int spaces) {
        for (int i = 0; i < spaces; i++) {
            sb.append(' ');
        }
    }

    private static void writeJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
