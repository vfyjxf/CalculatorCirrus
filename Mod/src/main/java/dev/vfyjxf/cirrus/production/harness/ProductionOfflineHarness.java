package dev.vfyjxf.cirrus.production.harness;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.analytics.PackProductionAuditReport;
import dev.vfyjxf.cirrus.production.analytics.PlanTelemetryAnalytics;
import dev.vfyjxf.cirrus.production.harness.ContextScenarioMatrix.ContextScenario;
import dev.vfyjxf.cirrus.production.harness.SimulatedPlayerOracle.Persona;
import dev.vfyjxf.cirrus.production.harness.SimulatedPlayerOracle.SimulationOutcome;
import dev.vfyjxf.cirrus.production.harness.SimulatedPlayerOracle.TurnRecord;
import dev.vfyjxf.cirrus.production.judge.PlanExecutionVerifier;
import dev.vfyjxf.cirrus.production.judge.PlanQualityJudge;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.OverallVerdict;
import dev.vfyjxf.cirrus.production.judge.PlanQualityVerdict.StopVerdict;
import dev.vfyjxf.cirrus.production.judge.PlanVerificationReport;
import dev.vfyjxf.cirrus.production.refinement.PlanRefinementPass.RefinementContext;
import dev.vfyjxf.cirrus.production.refinement.PlanRefinementPipeline;
import dev.vfyjxf.cirrus.production.solver.BeliefReachabilityIndex;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.PlanMaterializer;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.solver.PureJavaMipBackend;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult;
import dev.vfyjxf.cirrus.production.solver.UnifiedProductionSolver;
import dev.vfyjxf.cirrus.production.universe.OfflineUniverseLoader;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.WorldTruthJsonCodec;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot;
import org.jspecify.annotations.Nullable;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipFile;

/**
 * Pure-JVM offline evaluation, quality-judging, and performance-profiling harness for the
 * {@code production_v2} engine.
 *
 * <p>Runs directly against exported real-modpack {@code graph_full.json(.gz)} archives (in
 * seconds, without launching Minecraft), evaluates a multi-context scenario matrix, simulates
 * multi-turn handoff-and-resume loops, scores every plan with the 4-layer {@link PlanQualityJudge},
 * and exports structured JSONL/JSON artifacts consumed by {@code automation/analyze_runs.py}.
 */
public final class ProductionOfflineHarness {

    private static final PrintStream console = System.out;
    private static final PrintStream errorConsole = System.err;
    private static final Gson compactGson = new GsonBuilder().disableHtmlEscaping().create();
    private static final Gson prettyGson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static final List<String> crossPackAnchors = List.of(
        "minecraft:piston",
        "minecraft:hopper",
        "minecraft:anvil",
        "minecraft:blast_furnace",
        "minecraft:red_bed",
        "minecraft:beacon",
        "minecraft:observer",
        "ae2:calculation_processor",
        "ae2:controller",
        "ae2:cell_component_256k",
        "ae2:quantum_ring",
        "mekanism:metallurgic_infuser",
        "mekanism:enrichment_chamber",
        "mekanism:atomic_disassembler",
        "mekanism:digital_miner",
        "create:mechanical_press",
        "create:precision_mechanism",
        "create:steam_engine",
        "create:mechanical_arm",
        "powah:reactor_nitro",
        "extendedcrafting:ultimate_singularity",
        "allthetweaks:patrick_star",
        "allthetweaks:atm_star"
    );

    public record HarnessOptions(
        List<Path> traceSources,
        List<String> packFilter,
        List<String> targetFilter,
        Path outDir,
        @Nullable Path proofOutDir,
        int sampleCount,
        List<String> scenarios,
        boolean simulateHandoff,
        boolean synthesizeMonteCarloRef,
        @Nullable Path worldTruthOverride,
        long seed,
        int warmupCount,
        boolean help
    ) {}

    private record TargetSpec(
        StackKey key,
        String namespace,
        String complexityBucket,
        int producerCount,
        boolean anchor
    ) {}

    public static void main(String[] args) {
        try {
            HarnessOptions opts = parseArgs(args);
            if (opts.help()) {
                printUsage();
                return;
            }
            int code = run(opts);
            if (code != 0) {
                System.exit(code);
            }
        } catch (Exception e) {
            errorConsole.println("ProductionOfflineHarness error: " + e.getMessage());
            e.printStackTrace(errorConsole);
            System.exit(1);
        }
    }

    public static HarnessOptions parseArgs(String[] args) {
        List<Path> traceSources = new ArrayList<>();
        List<String> packFilter = new ArrayList<>();
        List<String> targetFilter = new ArrayList<>();
        Path outDir = Path.of("offline_harness_out");
        Path proofOutDir = null;
        int sampleCount = 60;
        List<String> scenarios = new ArrayList<>();
        boolean simulateHandoff = true;
        boolean synthMc = false;
        Path worldTruth = null;
        long seed = 42L;
        int warmup = 5;
        boolean help = false;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--help", "-h" -> help = true;
                case "--traces" -> traceSources.add(Path.of(requireArg(args, ++i, "--traces")));
                case "--packs" -> {
                    for (String p : requireArg(args, ++i, "--packs").split(",")) {
                        String t = p.trim();
                        if (!t.isEmpty()) {
                            packFilter.add(t);
                        }
                    }
                }
                case "--targets" -> {
                    for (String tg : requireArg(args, ++i, "--targets").split(",")) {
                        String t = tg.trim();
                        if (!t.isEmpty()) {
                            targetFilter.add(t);
                        }
                    }
                }
                case "--out" -> outDir = Path.of(requireArg(args, ++i, "--out"));
                case "--export-proofs" -> proofOutDir = Path.of(requireArg(args, ++i, "--export-proofs"));
                case "--sample-count" -> sampleCount = Integer.parseInt(requireArg(args, ++i, "--sample-count"));
                case "--scenarios" -> {
                    for (String s : requireArg(args, ++i, "--scenarios").split(",")) {
                        String t = s.trim();
                        if (!t.isEmpty()) {
                            scenarios.add(t);
                        }
                    }
                }
                case "--no-handoff-sim" -> simulateHandoff = false;
                case "--monte-carlo-ref" -> synthMc = true;
                case "--world-truth" -> worldTruth = Path.of(requireArg(args, ++i, "--world-truth"));
                case "--seed" -> seed = Long.parseLong(requireArg(args, ++i, "--seed"));
                case "--warmup" -> warmup = Math.max(0, Integer.parseInt(requireArg(args, ++i, "--warmup")));
                default -> throw new IllegalArgumentException("Unknown argument: " + arg);
            }
        }
        if (scenarios.isEmpty()) {
            scenarios.add("fresh_start");
            scenarios.add("stocked_base");
            scenarios.add("adversarial_constraints");
        }
        if (!help && traceSources.isEmpty()) {
            throw new IllegalArgumentException("Must supply at least one --traces <dir-or-zip-or-json.gz>");
        }
        return new HarnessOptions(
            List.copyOf(traceSources),
            List.copyOf(packFilter),
            List.copyOf(targetFilter),
            outDir,
            proofOutDir,
            sampleCount,
            List.copyOf(scenarios),
            simulateHandoff,
            synthMc,
            worldTruth,
            seed,
            warmup,
            help
        );
    }

    public static int run(HarnessOptions opts) throws IOException {
        Objects.requireNonNull(opts, "opts");
        List<Path> inputs = discoverInputs(opts.traceSources(), opts.packFilter());
        if (inputs.isEmpty()) {
            throw new IOException("No graph_full.json(.gz) or .zip trace files found");
        }
        WorldTruthSnapshot externalTruth = opts.worldTruthOverride() != null
                ? WorldTruthJsonCodec.readFromFile(opts.worldTruthOverride())
                : WorldTruthSnapshot.empty;

        Files.createDirectories(opts.outDir());
        console.printf(
            Locale.ROOT,
            "%-36s %6s %7s %7s %7s %6s %5s %5s %5s %8s %8s %8s%n",
            "pack",
            "cases",
            "feas%",
            "cond%",
            "score",
            "hFail",
            "tStop",
            "fStop",
            "mStop",
            "p50ms",
            "p95ms",
            "resP95"
        );

        boolean anyHardFail = false;
        for (Path input : inputs) {
            String packId = derivePackId(input);
            Path runDir = opts.outDir().resolve("offline_" + packId);
            Files.createDirectories(runDir);

            long tLoad0 = System.nanoTime();
            RecipeUniverse baseUniverse = OfflineUniverseLoader.load(input, externalTruth);
            RecipeUniverse universe = baseUniverse;
            if (opts.synthesizeMonteCarloRef() && !baseUniverse.worldTruth().hasMonteCarloEvidence()) {
                WorldTruthSnapshot mcTruth = OfflineMonteCarloWorldModel.synthesizeFromUniverse(
                    baseUniverse,
                    opts.seed(),
                    64
                );
                universe = OfflineUniverseLoader.load(input, externalTruth.mergeWith(mcTruth));
            }
            long loadMs = (System.nanoTime() - tLoad0) / 1_000_000L;

            long tAnalyze0 = System.nanoTime();
            AnalyzedProductionModel model = AnalyzedProductionModel.analyze(universe);
            BeliefReachabilityIndex.warmModelTables(model);
            long analyzeMs = (System.nanoTime() - tAnalyze0) / 1_000_000L;

            PackProductionAuditReport packAudit = PackProductionAuditReport.build(model, 25);
            Files.writeString(
                runDir.resolve("pack_audit.json"),
                prettyGson.toJson(packAudit.toJson()),
                StandardCharsets.UTF_8
            );

            List<TargetSpec> targets = opts.targetFilter().isEmpty()
                    ? sampleTargets(model, opts.sampleCount(), opts.seed())
                    : selectExplicitTargets(model, opts.targetFilter());
            List<ContextScenario> scenarios = ContextScenarioMatrix.buildScenarios(model, opts.scenarios());

            Path proofSingleDir = null;
            Path proofJsonlPath = null;
            if (opts.proofOutDir() != null) {
                Files.createDirectories(opts.proofOutDir());
                proofSingleDir = opts.proofOutDir().resolve("single");
                Files.createDirectories(proofSingleDir);
                proofJsonlPath = opts.proofOutDir().resolve(packId + "_proofs.jsonl.gz");
            }

            UnifiedProductionSolver solver = new UnifiedProductionSolver();
            PlanMaterializer materializer = new PlanMaterializer();
            PureJavaMipBackend backend = new PureJavaMipBackend();
            PlanQualityJudge judge = new PlanQualityJudge();
            PlanExecutionVerifier verifier = new PlanExecutionVerifier();

            // Warmup JIT
            if (!targets.isEmpty() && !scenarios.isEmpty() && opts.warmupCount() > 0) {
                BeliefReachabilityIndex warmIdx = new BeliefReachabilityIndex(model, scenarios.getFirst().belief(), true);
                int wLim = Math.min(opts.warmupCount(), targets.size());
                for (int w = 0; w < wLim; w++) {
                    ProductionQuery wq = ProductionQuery.transientCraft(targets.get(w).key(), 1L);
                    SolvedFlowResult wf = solver.solve(warmIdx, wq, backend);
                    materializer.materialize(model, scenarios.getFirst().belief(), wq, wf);
                }
            }

            int totalCases = 0;
            int feasibleCases = 0;
            int conditionalCases = 0;
            int hardFailCases = 0;
            int trueStopCases = 0;
            int falseStopCases = 0;
            int missedStopCases = 0;
            int trueContinueCases = 0;
            double scoreSum = 0.0;
            List<Double> allWallMs = new ArrayList<>();
            List<Double> allReachMs = new ArrayList<>();
            List<Double> allPhaseAMs = new ArrayList<>();
            List<Double> allPricingMs = new ArrayList<>();
            List<Double> allMipMs = new ArrayList<>();
            List<Double> allResumeMs = new ArrayList<>();
            Map<String, Integer> findingCounts = new TreeMap<>();
            Map<String, Integer> statusCounts = new TreeMap<>();
            int verifyPassedCases = 0;
            int verifyRecipeFailCases = 0;
            int verifyForwardFailCases = 0;
            int verifyReverseFailCases = 0;
            int verifyEquivalenceFailCases = 0;
            int verifySanityWarnCases = 0;
            Map<String, Integer> verifyIssueCounts = new TreeMap<>();

            try (BufferedWriter recWriter = Files.newBufferedWriter(
                runDir.resolve("records.jsonl"),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
            );
                    BufferedWriter decWriter = Files.newBufferedWriter(
                        runDir.resolve("decisions.jsonl"),
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE
                    );
                    BufferedWriter sampleWriter = new BufferedWriter(
                        new OutputStreamWriter(
                            new GZIPOutputStream(
                                new BufferedOutputStream(Files.newOutputStream(runDir.resolve("plans_sample.jsonl.gz")), 65536)
                            ),
                            StandardCharsets.UTF_8
                        )
                    );
                    BufferedWriter proofWriter = proofJsonlPath != null
                            ? new BufferedWriter(
                                new OutputStreamWriter(
                                    new GZIPOutputStream(
                                        new BufferedOutputStream(Files.newOutputStream(proofJsonlPath), 65536)
                                    ),
                                    StandardCharsets.UTF_8
                                )
                            )
                            : null) {
                int samplesWritten = 0;

                for (ContextScenario sc : scenarios) {
                    long tIdx0 = System.nanoTime();
                    BeliefReachabilityIndex index = new BeliefReachabilityIndex(model, sc.belief(), true);
                    double indexBuildMs = (System.nanoTime() - tIdx0) / 1_000_000.0;

                    for (int ti = 0; ti < targets.size(); ti++) {
                        TargetSpec ts = targets.get(ti);
                        ProductionQuery query = ProductionQuery.transientCraft(ts.key(), 1L);

                        long t0 = System.nanoTime();
                        SolvedFlowResult flow = solver.solve(index, query, backend);
                        MaterializedProductionPlan rawPlan = materializer.materialize(model, sc.belief(), query, flow);
                        MaterializedProductionPlan plan = PlanRefinementPipeline.defaultPipeline().refine(
                            new RefinementContext(model, index, query),
                            rawPlan
                        );
                        double wallMs = (System.nanoTime() - t0) / 1_000_000.0;

                        SimulationOutcome sim = null;
                        if (opts.simulateHandoff() && !plan.blockerDecisions().isEmpty()) {
                            sim = SimulatedPlayerOracle.simulate(
                                model,
                                sc.belief(),
                                query,
                                plan,
                                wallMs,
                                Persona.cooperativeBuilder,
                                5
                            );
                            for (TurnRecord tr : sim.turns()) {
                                allResumeMs.add(tr.resumeWallMs());
                                JsonObject decRow = new JsonObject();
                                decRow.addProperty("packId", packId);
                                decRow.addProperty("scenario", sc.id());
                                decRow.addProperty("targetId", ts.key().displayId());
                                decRow.addProperty("turn", tr.turnIndex());
                                decRow.addProperty("blockersBefore", tr.blockersBefore());
                                decRow.addProperty("actionKind", tr.chosenActionKind());
                                decRow.addProperty("actionLabel", tr.chosenActionLabel());
                                decRow.addProperty("resumeWallMs", round3(tr.resumeWallMs()));
                                decRow.addProperty("blockersAfter", tr.blockersAfter());
                                decRow.addProperty("feasibleAfter", tr.feasibleAfter());
                                decWriter.write(compactGson.toJson(decRow));
                                decWriter.newLine();
                            }
                        }

                        PlanQualityVerdict verdict = judge.judge(
                            model,
                            sc.belief(),
                            index,
                            query,
                            plan,
                            sim != null ? sim.continuityReport() : null
                        );
                        PlanVerificationReport verification = verifier.verify(
                            model,
                            sc.belief(),
                            index,
                            query,
                            flow,
                            plan
                        );
                        if (verification.passed()) {
                            verifyPassedCases++;
                        }
                        if (!verification.recipeMatchOk()) {
                            verifyRecipeFailCases++;
                        }
                        if (!verification.forwardReplayOk()) {
                            verifyForwardFailCases++;
                        }
                        if (!verification.reverseTraceOk()) {
                            verifyReverseFailCases++;
                        }
                        if (!verification.solverEquivalenceOk()) {
                            verifyEquivalenceFailCases++;
                        }
                        if (!verification.sanityOk()) {
                            verifySanityWarnCases++;
                        }
                        for (var vi : verification.issues()) {
                            verifyIssueCounts.merge(vi.code(), 1, Integer::sum);
                        }

                        totalCases++;
                        String logicalStatus = !plan.isFeasible()
                                ? plan.status().name()
                                : (plan.blockerDecisions().isEmpty() ? "feasible" : "conditional");
                        statusCounts.merge(logicalStatus, 1, Integer::sum);
                        if ("feasible".equals(logicalStatus)) {
                            feasibleCases++;
                        } else if ("conditional".equals(logicalStatus)) {
                            conditionalCases++;
                        }
                        if (verdict.overallVerdict() == OverallVerdict.hardFail) {
                            hardFailCases++;
                            anyHardFail = true;
                        }
                        switch (verdict.stopReport().verdict()) {
                            case trueStop -> trueStopCases++;
                            case falseStop -> falseStopCases++;
                            case missedStop -> missedStopCases++;
                            case trueContinue -> trueContinueCases++;
                        }
                        scoreSum += verdict.compositeScore();
                        for (var f : verdict.findings()) {
                            findingCounts.merge(f.code(), 1, Integer::sum);
                        }

                        PlanTelemetryAnalytics tel = PlanTelemetryAnalytics.build(plan);
                        allWallMs.add(wallMs);
                        allReachMs.add(indexBuildMs);
                        allPhaseAMs.add(tel.phaseAMicros() / 1_000.0);
                        allPricingMs.add(tel.pricingMicros() / 1_000.0);
                        allMipMs.add(tel.phaseBMipMicros() / 1_000.0);

                        JsonObject row = new JsonObject();
                        row.addProperty("engine", "production_v2");
                        row.addProperty("packId", packId);
                        row.addProperty("scenario", sc.id());
                        row.addProperty("targetIndex", ti);
                        row.addProperty("targetId", ts.key().displayId());
                        row.addProperty("namespace", ts.namespace());
                        row.addProperty("complexityBucket", ts.complexityBucket());
                        row.addProperty("graphProducers", ts.producerCount());
                        row.addProperty("pinned", ts.anchor());
                        row.addProperty("status", logicalStatus);
                        row.addProperty("plannerElapsedMs", round3(wallMs));
                        row.addProperty("primaryStepCount", plan.transientSteps().size());
                        row.addProperty("primaryMachineSteps", plan.newFacilitiesToBuild().size());
                        row.addProperty("toAcquireCount", plan.worldResourcesAcquired().size());
                        row.addProperty("assumedCount", plan.assumedResources().size());
                        row.addProperty("decisionPrompts", plan.blockerDecisions().size());
                        row.addProperty("primaryCertValid", verdict.hardCorrect());
                        row.addProperty("overallVerdict", verdict.overallVerdict().name());
                        row.addProperty("qualityScore", round2(verdict.compositeScore()));
                        row.addProperty("stopVerdict", verdict.stopReport().verdict().name());
                        row.addProperty("contextSatisfied", verdict.contextReport().allSatisfied());
                        JsonObject perfObj = new JsonObject();
                        perfObj.addProperty("wallMs", round3(wallMs));
                        perfObj.addProperty("indexBuildMs", round3(indexBuildMs));
                        row.add("perf", perfObj);
                        row.add("telemetry", tel.toJson());
                        row.add("judge", verdict.toJson());
                        row.add("verification", verification.toJson());
                        if (!plan.polymorphismOverlay().isEmpty()) {
                            JsonObject polyObj = new JsonObject();
                            polyObj.addProperty("terminalDomains", plan.polymorphismOverlay().terminalAcquireDomains().size());
                            polyObj.addProperty("liftedSteps", plan.polymorphismOverlay().liftedSteps().size());
                            JsonArray termArr = new JsonArray();
                            for (var te : plan.polymorphismOverlay().terminalAcquireDomains().entrySet()) {
                                JsonObject tItem = new JsonObject();
                                tItem.addProperty("witness", te.getKey().displayId());
                                tItem.addProperty("members", te.getValue().acceptedMembers().size());
                                tItem.addProperty("mixPolicy", te.getValue().mixPolicy().name());
                                var cov = te.getValue().tagCoverage();
                                if (cov != null) {
                                    tItem.addProperty("tag", "#" + cov.tag().location());
                                    tItem.addProperty("tagMatched", cov.matchedInTag());
                                    tItem.addProperty("tagTotal", cov.totalInTag());
                                    tItem.addProperty("exact", cov.exactCover());
                                }
                                termArr.add(tItem);
                            }
                            polyObj.add("terminals", termArr);
                            row.add("polymorphism", polyObj);
                        }

                        recWriter.write(compactGson.toJson(row));
                        recWriter.newLine();

                        boolean interestingSample = verdict.overallVerdict() != OverallVerdict.pass
                                || verdict.stopReport().verdict() == StopVerdict.falseStop
                                || verdict.stopReport().verdict() == StopVerdict.missedStop
                                || ts.anchor()
                                || samplesWritten < 25;
                        if (interestingSample && samplesWritten < 120) {
                            samplesWritten++;
                            JsonObject sampleRow = buildReadableSample(packId, sc.id(), ts, plan, verdict);
                            sampleWriter.write(compactGson.toJson(sampleRow));
                            sampleWriter.newLine();
                        }

                        if (proofWriter != null && plan.isFeasible()) {
                            JsonObject proof = PlanProofBundleExporter.buildProofBundle(
                                packId,
                                sc.id(),
                                ts.key().displayId(),
                                universe,
                                model,
                                query,
                                plan
                            );
                            proofWriter.write(compactGson.toJson(proof));
                            proofWriter.newLine();
                            if (proofSingleDir != null
                                    && (!opts.targetFilter().isEmpty()
                                            || (ts.anchor() && "fresh_start".equals(sc.id())))) {
                                String safeName = sanitizeFilename(packId + "_" + sc.id() + "_" + ts.key().displayId())
                                        + ".json";
                                Files.writeString(
                                    proofSingleDir.resolve(safeName),
                                    prettyGson.toJson(proof),
                                    StandardCharsets.UTF_8
                                );
                            }
                        }
                    }
                }
            }

            JsonObject perfBreakdown = new JsonObject();
            perfBreakdown.addProperty("packId", packId);
            perfBreakdown.addProperty("loadMs", loadMs);
            perfBreakdown.addProperty("analyzeMs", analyzeMs);
            perfBreakdown.add("wallMs", distStatsJson(allWallMs));
            perfBreakdown.add("phaseAMs", distStatsJson(allPhaseAMs));
            perfBreakdown.add("pricingMs", distStatsJson(allPricingMs));
            perfBreakdown.add("phaseBMipMs", distStatsJson(allMipMs));
            perfBreakdown.add("resumeMs", distStatsJson(allResumeMs));
            Files.writeString(
                runDir.resolve("perf_breakdown.json"),
                prettyGson.toJson(perfBreakdown),
                StandardCharsets.UTF_8
            );

            JsonObject manifest = new JsonObject();
            manifest.addProperty("engine", "production_v2_offline_harness");
            manifest.addProperty("packId", packId);
            manifest.addProperty("runId", runDir.getFileName().toString());
            manifest.addProperty("sourcePath", input.toAbsolutePath().toString());
            manifest.addProperty("generatedAt", Instant.now().toString());
            manifest.addProperty("loadMs", loadMs);
            manifest.addProperty("analyzeMs", analyzeMs);
            manifest.addProperty("hasWorldTruth", universe.metadataAvailability().hasWorldTruth());
            manifest.addProperty("hasMonteCarloEvidence", universe.metadataAvailability().hasMonteCarloEvidence());
            manifest.addProperty("rawResources", universe.resourceCount());
            manifest.addProperty("rawRecipes", universe.recipeCount());
            manifest.addProperty("quotientClasses", model.quotientGraph().classCount());
            manifest.addProperty("quotientRecipes", model.quotientGraph().recipeCount());
            manifest.addProperty("compiledMappings", model.mappingCatalog().mappingCount());
            manifest.addProperty("mappingCompileMicros", model.mappingCatalog().compileMicros());
            manifest.addProperty("totalCases", totalCases);
            manifest.addProperty("feasibleCases", feasibleCases);
            manifest.addProperty("conditionalCases", conditionalCases);
            manifest.addProperty("hardFailCases", hardFailCases);
            manifest.addProperty("meanQualityScore", totalCases > 0 ? round2(scoreSum / totalCases) : 0.0);
            JsonObject stopSummary = new JsonObject();
            stopSummary.addProperty("trueContinue", trueContinueCases);
            stopSummary.addProperty("trueStop", trueStopCases);
            stopSummary.addProperty("falseStop", falseStopCases);
            stopSummary.addProperty("missedStop", missedStopCases);
            manifest.add("stopConfusionMatrix", stopSummary);
            JsonObject statusObj = new JsonObject();
            statusCounts.forEach(statusObj::addProperty);
            manifest.add("statusCounts", statusObj);
            JsonObject findingsObj = new JsonObject();
            findingCounts.forEach(findingsObj::addProperty);
            manifest.add("findingCounts", findingsObj);
            JsonObject verifyObj = new JsonObject();
            verifyObj.addProperty("passedCases", verifyPassedCases);
            verifyObj.addProperty("failedCases", totalCases - verifyPassedCases);
            verifyObj.addProperty("recipeMatchFailCases", verifyRecipeFailCases);
            verifyObj.addProperty("forwardReplayFailCases", verifyForwardFailCases);
            verifyObj.addProperty("reverseTraceFailCases", verifyReverseFailCases);
            verifyObj.addProperty("solverEquivalenceFailCases", verifyEquivalenceFailCases);
            verifyObj.addProperty("sanityWarnCases", verifySanityWarnCases);
            JsonObject verifyIssuesObj = new JsonObject();
            verifyIssueCounts.forEach(verifyIssuesObj::addProperty);
            verifyObj.add("issueCounts", verifyIssuesObj);
            manifest.add("verificationSummary", verifyObj);
            manifest.add("perfBreakdown", perfBreakdown);
            Files.writeString(
                runDir.resolve("run_manifest.json"),
                prettyGson.toJson(manifest),
                StandardCharsets.UTF_8
            );
            Files.writeString(runDir.resolve("DONE.marker"), Instant.now().toString() + "\n", StandardCharsets.UTF_8);

            double feasPct = totalCases > 0 ? feasibleCases * 100.0 / totalCases : 0.0;
            double condPct = totalCases > 0 ? conditionalCases * 100.0 / totalCases : 0.0;
            double avgScore = totalCases > 0 ? scoreSum / totalCases : 0.0;
            double p50 = percentile(allWallMs, 0.50);
            double p95 = percentile(allWallMs, 0.95);
            double resP95 = percentile(allResumeMs, 0.95);
            console.printf(
                Locale.ROOT,
                "%-36s %6d %6.1f%% %6.1f%% %7.1f %6d %5d %5d %5d %8.2f %8.2f %8.2f%n",
                truncate(packId, 36),
                totalCases,
                feasPct,
                condPct,
                avgScore,
                hardFailCases,
                trueStopCases,
                falseStopCases,
                missedStopCases,
                p50,
                p95,
                resP95
            );
        }
        return anyHardFail ? 2 : 0;
    }

    private static List<TargetSpec> sampleTargets(AnalyzedProductionModel model, int limit, long seed) {
        RecipeUniverse uni = model.universe();
        QuotientGraph qg = model.quotientGraph();
        Map<String, StackKey> byDisplayId = new LinkedHashMap<>();
        List<TargetSpec> pool = new ArrayList<>();

        for (int rid = 0; rid < uni.resourceCount(); rid++) {
            StackKey key = uni.resourceOf(rid);
            if (!"minecraft:item".equals(key.contentTypeId().toString())) {
                continue;
            }
            int cid = qg.classIdOfResource(rid);
            int prodCnt = qg.producersOfClass(cid).length;
            if (prodCnt <= 0) {
                continue;
            }
            byDisplayId.putIfAbsent(key.displayId(), key);
            String ns = namespaceOf(key);
            String bucket = prodCnt == 1 ? "single_prod" : (prodCnt <= 4 ? "multi_prod" : "high_fanout");
            pool.add(new TargetSpec(key, ns, bucket, prodCnt, false));
        }

        List<TargetSpec> selected = new ArrayList<>();
        Set<StackKey> seen = new LinkedHashSet<>();
        for (String anchorId : crossPackAnchors) {
            StackKey ak = byDisplayId.get(anchorId);
            if (ak != null && seen.add(ak)) {
                int cid = qg.classIdOfResource(uni.resourceIdOf(ak));
                int prodCnt = qg.producersOfClass(cid).length;
                selected.add(new TargetSpec(ak, namespaceOf(ak), "anchor", prodCnt, true));
            }
        }

        if (limit <= 0) {
            for (TargetSpec ts : pool) {
                if (seen.add(ts.key())) {
                    selected.add(ts);
                }
            }
            return selected;
        }

        int remaining = Math.max(0, limit - selected.size());
        if (remaining == 0) {
            return selected;
        }

        // Stratified round-robin by mod namespace for broad mod coverage.
        Map<String, List<TargetSpec>> byNs = new TreeMap<>();
        for (TargetSpec ts : pool) {
            if (!seen.contains(ts.key())) {
                byNs.computeIfAbsent(ts.namespace(), k -> new ArrayList<>()).add(ts);
            }
        }
        SplittableRandom rng = new SplittableRandom(seed);
        for (List<TargetSpec> list : byNs.values()) {
            list.sort(Comparator.comparing(t -> t.key().displayId()));
            for (int i = list.size() - 1; i > 0; i--) {
                int j = rng.nextInt(i + 1);
                TargetSpec tmp = list.get(i);
                list.set(i, list.get(j));
                list.set(j, tmp);
            }
        }
        List<String> nsKeys = new ArrayList<>(byNs.keySet());
        int round = 0;
        while (selected.size() < limit) {
            boolean any = false;
            for (String ns : nsKeys) {
                List<TargetSpec> list = byNs.get(ns);
                if (list != null && round < list.size()) {
                    TargetSpec ts = list.get(round);
                    if (seen.add(ts.key())) {
                        selected.add(ts);
                        any = true;
                        if (selected.size() >= limit) {
                            break;
                        }
                    }
                }
            }
            if (!any) {
                break;
            }
            round++;
        }
        return selected;
    }

    private static JsonObject buildReadableSample(
        String packId,
        String scenarioId,
        TargetSpec ts,
        MaterializedProductionPlan plan,
        PlanQualityVerdict verdict
    ) {
        JsonObject o = new JsonObject();
        o.addProperty("packId", packId);
        o.addProperty("scenario", scenarioId);
        o.addProperty("target", ts.key().displayId());
        o.addProperty("status", plan.status().name());
        o.add("verdict", verdict.toJson());
        JsonArray stepsArr = new JsonArray();
        int lim = Math.min(plan.transientSteps().size(), 40);
        for (int i = 0; i < lim; i++) {
            TransientStep s = plan.transientSteps().get(i);
            JsonObject so = new JsonObject();
            so.addProperty("recipe", s.recipeKey().shortString());
            so.addProperty("batches", s.batches());
            if (s.requiredMachine() != null) {
                so.addProperty("machine", s.requiredMachine().displayId());
            }
            stepsArr.add(so);
        }
        o.add("stepsSample", stepsArr);
        return o;
    }

    private static List<Path> discoverInputs(List<Path> sources, List<String> packFilter) throws IOException {
        List<Path> discovered = new ArrayList<>();
        for (Path src : sources) {
            if (Files.isRegularFile(src)) {
                if (isGraphTraceFile(src)) {
                    discovered.add(src);
                }
            } else if (Files.isDirectory(src)) {
                try (var stream = Files.walk(src, 3)) {
                    List<Path> children = stream.filter(Files::isRegularFile).sorted().toList();
                    for (Path p : children) {
                        if (isGraphTraceFile(p)) {
                            discovered.add(p);
                        }
                    }
                }
            }
        }
        if (packFilter.isEmpty()) {
            return discovered;
        }
        List<Path> filtered = new ArrayList<>();
        for (Path p : discovered) {
            String id = derivePackId(p).toLowerCase(Locale.ROOT);
            for (String f : packFilter) {
                if (id.contains(f.toLowerCase(Locale.ROOT))) {
                    filtered.add(p);
                    break;
                }
            }
        }
        return filtered;
    }

    private static boolean isGraphTraceFile(Path p) {
        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith("graph_full.json.gz") || name.endsWith("graph_full.json")) {
            return true;
        }
        if (!name.endsWith(".zip")) {
            return false;
        }
        try (ZipFile zip = new ZipFile(p.toFile(), StandardCharsets.UTF_8)) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var e = entries.nextElement();
                String en = e.getName();
                if (!e.isDirectory()
                        && !en.startsWith("__MACOSX/")
                        && (en.endsWith("graph_full.json.gz") || en.endsWith("graph_full.json"))) {
                    return true;
                }
            }
        } catch (IOException ignored) {
            return false;
        }
        return false;
    }

    private static String derivePackId(Path input) {
        String name = input.getFileName().toString();
        if (name.endsWith(".zip")) {
            name = name.substring(0, name.length() - 4);
        } else if (name.endsWith(".json.gz")) {
            name = input.getParent() != null ? input.getParent().getFileName().toString() : name;
        }
        return name;
    }

    private static JsonObject distStatsJson(List<Double> values) {
        JsonObject o = new JsonObject();
        if (values.isEmpty()) {
            o.addProperty("count", 0);
            return o;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        double sum = 0.0;
        for (double v : sorted) {
            sum += v;
        }
        o.addProperty("count", sorted.size());
        o.addProperty("mean", round3(sum / sorted.size()));
        o.addProperty("min", round3(sorted.getFirst()));
        o.addProperty("p50", round3(percentileSorted(sorted, 0.50)));
        o.addProperty("p90", round3(percentileSorted(sorted, 0.90)));
        o.addProperty("p95", round3(percentileSorted(sorted, 0.95)));
        o.addProperty("p99", round3(percentileSorted(sorted, 0.99)));
        o.addProperty("max", round3(sorted.getLast()));
        return o;
    }

    private static double percentile(List<Double> values, double p) {
        if (values.isEmpty()) {
            return 0.0;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return percentileSorted(sorted, p);
    }

    private static double percentileSorted(List<Double> sorted, double p) {
        int idx = Math.min(sorted.size() - 1, Math.max(0, (int) Math.ceil(sorted.size() * p) - 1));
        return sorted.get(idx);
    }

    private static String namespaceOf(StackKey key) {
        String id = key.displayId();
        int colon = id.indexOf(':');
        return colon > 0 ? id.substring(0, colon) : "minecraft";
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "~";
    }

    private static double round2(double v) {
        return Double.isFinite(v) ? Math.round(v * 100.0) / 100.0 : 0.0;
    }

    private static double round3(double v) {
        return Double.isFinite(v) ? Math.round(v * 1000.0) / 1000.0 : 0.0;
    }

    private static List<TargetSpec> selectExplicitTargets(AnalyzedProductionModel model, List<String> wanted) {
        RecipeUniverse u = model.universe();
        QuotientGraph qg = model.quotientGraph();
        Map<String, StackKey> byExact = new LinkedHashMap<>();
        Map<String, StackKey> byCanonical = new LinkedHashMap<>();
        for (int rid = 0; rid < u.resourceCount(); rid++) {
            StackKey key = u.resourceOf(rid);
            byExact.putIfAbsent(key.displayId(), key);
            byCanonical.putIfAbsent(key.canonicalKey(), key);
        }
        List<TargetSpec> selected = new ArrayList<>();
        Set<StackKey> seen = new LinkedHashSet<>();
        for (String raw : wanted) {
            StackKey matched = byCanonical.get(raw);
            if (matched == null) {
                matched = byExact.get(raw);
            }
            if (matched != null && seen.add(matched)) {
                int rid = u.resourceIdOf(matched);
                int cid = rid >= 0 ? qg.classIdOfResource(rid) : -1;
                int prod = cid >= 0 ? qg.producersOfClass(cid).length : 0;
                selected.add(new TargetSpec(matched, namespaceOf(matched), "explicit", prod, true));
            }
        }
        return selected;
    }

    private static String sanitizeFilename(String raw) {
        return raw.replaceAll("[^A-Za-z0-9._-]+", "_");
    }

    private static String requireArg(String[] args, int idx, String flag) {
        if (idx >= args.length) {
            throw new IllegalArgumentException("Missing value after " + flag);
        }
        return args[idx];
    }

    private static void printUsage() {
        console.println(
            """
                    Usage: ProductionOfflineHarness --traces <dir-or-zip> [options]
                      --traces <path>        Directory of trace zips/json.gz or a single file (repeatable)
                      --packs <csv>          Substring filter for pack names
                      --targets <csv>        Explicit target displayId/canonicalKey list (skips random sampling)
                      --out <dir>            Output directory (default: offline_harness_out)
                      --export-proofs <dir>  Export self-contained cirrus_mass_proof_v1 JSON/JSONL.GZ bundles
                      --sample-count <N>     Sampled targets per pack including anchors (default: 60, <=0 = all)
                      --scenarios <csv>      Context scenarios (fresh_start,stocked_base,adversarial_constraints)
                      --no-handoff-sim       Disable multi-turn SimulatedPlayerOracle resume benchmark
                      --monte-carlo-ref      Synthesize offline Monte Carlo WorldTruth when trace lacks it
                      --world-truth <path>   Overlay sidecar world_truth.json(.gz)
                      --seed <long>          Deterministic RNG seed (default: 42)
                      --warmup <N>           Warmup solves per pack (default: 5)
                    """
        );
    }
}
