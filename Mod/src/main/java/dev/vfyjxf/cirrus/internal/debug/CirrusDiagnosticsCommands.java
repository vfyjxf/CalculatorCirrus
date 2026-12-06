package dev.vfyjxf.cirrus.internal.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.GraphCompilationStats;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceStore;
import dev.vfyjxf.cirrus.planning.adapter.DropReason;
import dev.vfyjxf.cirrus.planning.bridge.CirrusCatalogAdapter;
import dev.vfyjxf.cirrus.planning.bridge.CirrusPlanningRuntime;
import dev.vfyjxf.cirrus.planning.engine.PlanningTraceRecorder;
import dev.vfyjxf.cirrus.planning.governance.ModpackGovernanceRegistry;
import dev.vfyjxf.cirrus.production.analytics.PlanTelemetryAnalytics;
import dev.vfyjxf.cirrus.production.session.ProductionAnalyticsHub;
import dev.vfyjxf.cirrus.production.session.ProductionRuntimeHost;
import dev.vfyjxf.cirrus.production.session.ProductionSession;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

public final class CirrusDiagnosticsCommands {

    private static final Gson prettyGson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private CirrusDiagnosticsCommands() {}

    public static void register(RegisterCommandsEvent event) {
        PlanningTraceRecorder.setTraceDirectorySupplier(() -> {
            Path gameDir = FMLPaths.GAMEDIR.get();
            return gameDir == null ? null : gameDir.resolve("logs").resolve("cirrus_traces");
        });
        PlanningTraceRecorder.setPlanLayoutEnricher(DagLayoutTraceEnricher::enrich);
        event.getDispatcher()
                .register(
                    Commands.literal("cirrus").requires(source -> source.hasPermission(2))
                            .then(
                                Commands.literal("routingStats")
                                        .then(
                                            Commands.literal("export")
                                                    .executes(context -> exportStats(context.getSource()))
                                        ).executes(context -> printStats(context.getSource()))
                            )
                            .then(
                                Commands.literal("governance")
                                        .then(
                                            Commands.literal("export")
                                                    .executes(context -> exportGovernance(context.getSource(), "modpack", false))
                                                    .then(
                                                        Commands.argument("packId", StringArgumentType.word())
                                                                .executes(
                                                                    context -> exportGovernance(
                                                                        context.getSource(),
                                                                        StringArgumentType.getString(context, "packId"),
                                                                        false
                                                                    )
                                                                )
                                                    )
                                        )
                                        .then(
                                            Commands.literal("export_datapack")
                                                    .executes(context -> exportGovernance(context.getSource(), "modpack", true))
                                                    .then(
                                                        Commands.argument("packId", StringArgumentType.word())
                                                                .executes(
                                                                    context -> exportGovernance(
                                                                        context.getSource(),
                                                                        StringArgumentType.getString(context, "packId"),
                                                                        true
                                                                    )
                                                                )
                                                    )
                                        )
                                        .then(
                                            Commands.literal("reload")
                                                    .executes(context -> reloadGovernance(context.getSource()))
                                        )
                            )
                            .then(
                                Commands.literal("trace")
                                        .then(
                                            Commands.literal("on")
                                                    .executes(context -> setTraceMode(context.getSource(), PlanningTraceRecorder.Mode.always))
                                        )
                                        .then(
                                            Commands.literal("off")
                                                    .executes(context -> setTraceMode(context.getSource(), PlanningTraceRecorder.Mode.off))
                                        )
                                        .then(
                                            Commands.literal("auto")
                                                    .executes(context -> setTraceMode(context.getSource(), PlanningTraceRecorder.Mode.autoOnFailure))
                                        )
                                        .then(
                                            Commands.literal("dump")
                                                    .executes(context -> dumpLastTrace(context.getSource()))
                                        )
                                        .then(
                                            Commands.literal("item")
                                                    .then(
                                                        Commands.argument("itemId", StringArgumentType.greedyString())
                                                                .executes(
                                                                    context -> traceItem(
                                                                        context.getSource(),
                                                                        StringArgumentType.getString(context, "itemId")
                                                                    )
                                                                )
                                                    )
                                        )
                                        .executes(context -> printTraceStatus(context.getSource()))
                            )
                            .then(
                                Commands.literal("production")
                                        .then(
                                            Commands.literal("audit")
                                                    .executes(context -> printProductionAudit(context.getSource()))
                                        )
                                        .then(
                                            Commands.literal("export")
                                                    .executes(context -> exportProductionAnalytics(context.getSource()))
                                        )
                                        .then(
                                            Commands.literal("solve")
                                                    .then(
                                                        Commands.argument("itemId", StringArgumentType.greedyString())
                                                                .executes(
                                                                    context -> solveProductionItem(
                                                                        context.getSource(),
                                                                        StringArgumentType.getString(context, "itemId")
                                                                    )
                                                                )
                                                    )
                                        )
                                        .executes(context -> printProductionAudit(context.getSource()))
                            )
                );
    }

    private static int exportGovernance(CommandSourceStack source, String packId, boolean asDatapack) {
        HumanGuidanceStore store = CirrusPlanningRuntime.shared().map(CirrusPlanningRuntime::guidanceStore).orElse(null);
        try {
            ModpackGovernanceRegistry.ExportResult result = asDatapack
                    ? ModpackGovernanceRegistry.instance().exportAsDatapack(store, packId, false)
                    : ModpackGovernanceRegistry.instance().exportToConfig(store, packId, false);
            source.sendSuccess(
                () -> Component.literal(
                    String.format(
                        "Exported Cirrus modpack governance (%d patches, %d rules) to %s",
                        result.patchCount(),
                        result.ruleCount(),
                        result.path().toAbsolutePath()
                    )
                ),
                false
            );
            return Command.SINGLE_SUCCESS;
        } catch (IOException e) {
            source.sendFailure(Component.literal("Failed to export Cirrus governance: " + e.getMessage()));
            return 0;
        }
    }

    private static int reloadGovernance(CommandSourceStack source) {
        HumanGuidanceStore store = CirrusPlanningRuntime.shared().map(CirrusPlanningRuntime::guidanceStore).orElse(null);
        ModpackGovernanceRegistry.ReloadResult result = ModpackGovernanceRegistry.instance().reload(store);
        CirrusPlanningRuntime.shared().ifPresent(CirrusPlanningRuntime::reloadFromRuntimeAsync);
        source.sendSuccess(
            () -> Component.literal(
                String.format(
                    "Reloaded Cirrus modpack governance (%d active patches, %d modpack rules) and scheduled graph rebuild.",
                    result.patchCount(),
                    result.ruleCount()
                )
            ),
            false
        );
        return Command.SINGLE_SUCCESS;
    }

    private static int printStats(CommandSourceStack source) {
        Optional<CirrusPlanningRuntime.PublishedSnapshot> snapOpt = CirrusPlanningRuntime.shared()
                .flatMap(CirrusPlanningRuntime::currentSnapshot);
        if (snapOpt.isEmpty()) {
            source.sendSuccess(() -> Component.literal("Cirrus planner snapshot not ready yet."), false);
            return Command.SINGLE_SUCCESS;
        }
        CirrusPlanningRuntime.PublishedSnapshot snap = snapOpt.get();
        GraphCompilationStats gs = snap.graph().stats();
        CirrusCatalogAdapter.CaptureStats cs = snap.captureStats();
        int producible = snap.graph().allProducibleResources().size();
        String msg = String.format(
            "Cirrus Planner v%d (epoch=%d): compiled=%d raw=%d producible=%d macros=%d largestScc=%d "
                    + "reversible=%d discouraged=%d lastResort=%d excludedDisplay=%d | capture visited=%d kept=%d resolveFail=%d exFail=%d",
            snap.version(),
            snap.attachEpoch(),
            gs.compiledRecipes(),
            gs.totalRawRecipes(),
            producible,
            gs.cycleMacrosMined(),
            gs.largestSccSize(),
            gs.reversibleEdgesDetected(),
            gs.discouragedRecipes(),
            gs.lastResortRecipes(),
            gs.excludedDisplaySystems(),
            cs.recipesVisited(),
            cs.recipesKept(),
            cs.recipesResolveFailed(),
            cs.recipesExceptionFailed()
        );
        source.sendSuccess(() -> Component.literal(msg), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int exportStats(CommandSourceStack source) {
        Optional<CirrusPlanningRuntime.PublishedSnapshot> snapOpt = CirrusPlanningRuntime.shared()
                .flatMap(CirrusPlanningRuntime::currentSnapshot);
        if (snapOpt.isEmpty()) {
            source.sendFailure(Component.literal("Cirrus planner snapshot not ready yet."));
            return 0;
        }
        CirrusPlanningRuntime.PublishedSnapshot snap = snapOpt.get();
        JsonObject root = buildStatsJson(snap);
        Path outFile = FMLPaths.GAMEDIR.get().resolve("logs").resolve("cirrus_planning_stats.json");
        try {
            Path parent = outFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(outFile, prettyGson.toJson(root), StandardCharsets.UTF_8);
            source.sendSuccess(
                () -> Component.literal("Exported Cirrus planner stats to " + outFile.toAbsolutePath()),
                false
            );
            return Command.SINGLE_SUCCESS;
        } catch (IOException e) {
            source.sendFailure(Component.literal("Failed to export Cirrus planner stats: " + e.getMessage()));
            return 0;
        }
    }

    private static JsonObject buildStatsJson(CirrusPlanningRuntime.PublishedSnapshot snap) {
        GraphCompilationStats gs = snap.graph().stats();
        CirrusCatalogAdapter.CaptureStats cs = snap.captureStats();

        JsonObject graphJson = new JsonObject();
        graphJson.addProperty("totalRawRecipes", gs.totalRawRecipes());
        graphJson.addProperty("compiledRecipes", gs.compiledRecipes());
        graphJson.addProperty("producibleResources", snap.graph().allProducibleResources().size());
        graphJson.addProperty("unresolvedOutputs", snap.graph().unresolvedOutputs().size());
        graphJson.addProperty("cycleMacrosMined", gs.cycleMacrosMined());
        graphJson.addProperty("largestSccSize", gs.largestSccSize());
        graphJson.addProperty("reversibleEdgesDetected", gs.reversibleEdgesDetected());
        graphJson.addProperty("deduplicatedRecipes", gs.deduplicatedRecipes());
        graphJson.addProperty("discouragedRecipes", gs.discouragedRecipes());
        graphJson.addProperty("lastResortRecipes", gs.lastResortRecipes());
        graphJson.addProperty("excludedInvalidOrComplex", gs.excludedInvalidOrComplex());
        graphJson.addProperty("excludedDisplaySystems", gs.excludedDisplaySystems());
        graphJson.addProperty("excludedByPolicy", gs.excludedByPolicy());
        graphJson.addProperty("excludedInsaneAmount", gs.excludedInsaneAmount());
        graphJson.addProperty("excludedNoInputs", gs.excludedNoInputs());
        graphJson.addProperty("normalizedResourceIds", gs.normalizedResourceIds());

        JsonObject dropsJson = new JsonObject();
        for (Map.Entry<DropReason, Integer> entry : cs.droppedByReason().entrySet()) {
            dropsJson.addProperty(entry.getKey().name(), entry.getValue());
        }

        JsonObject captureJson = new JsonObject();
        captureJson.addProperty("systemsVisited", cs.systemsVisited());
        captureJson.addProperty("systemsFailed", cs.systemsFailed());
        captureJson.addProperty("recipesVisited", cs.recipesVisited());
        captureJson.addProperty("recipesKept", cs.recipesKept());
        captureJson.addProperty("recipesResolveFailed", cs.recipesResolveFailed());
        captureJson.addProperty("recipesExceptionFailed", cs.recipesExceptionFailed());
        captureJson.addProperty("unresolvedOutputsRecorded", cs.unresolvedOutputsRecorded());
        captureJson.add("droppedByReason", dropsJson);

        JsonObject root = new JsonObject();
        root.addProperty("version", snap.version());
        root.addProperty("attachEpoch", snap.attachEpoch());
        root.add("graphStats", graphJson);
        root.add("captureStats", captureJson);
        return root;
    }

    private static int setTraceMode(CommandSourceStack source, PlanningTraceRecorder.Mode mode) {
        PlanningTraceRecorder.setMode(mode);
        source.sendSuccess(
            () -> Component.literal(
                "[Cirrus] Planning trace mode set to: " + mode.name()
                        + " (output dir: logs/cirrus_traces/)"
            ),
            false
        );
        return Command.SINGLE_SUCCESS;
    }

    private static int printTraceStatus(CommandSourceStack source) {
        var last = PlanningTraceRecorder.lastTrace();
        String lastInfo = last == null
                ? "none"
                : last.targetSummary() + " (" + last.status() + ", file=" + last.dumpedPath() + ")";
        source.sendSuccess(
            () -> Component.literal("[Cirrus] Trace mode=" + PlanningTraceRecorder.mode().name() + ", last=" + lastInfo),
            false
        );
        return Command.SINGLE_SUCCESS;
    }

    private static int dumpLastTrace(CommandSourceStack source) {
        try {
            Path path = PlanningTraceRecorder.dumpLastTrace();
            if (path == null) {
                source.sendFailure(Component.literal("[Cirrus] No planning trace captured yet."));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("[Cirrus] Trace exported: " + path), false);
            return Command.SINGLE_SUCCESS;
        } catch (IOException e) {
            source.sendFailure(Component.literal("[Cirrus] Failed exporting trace: " + e.getMessage()));
            return 0;
        }
    }

    private static int traceItem(CommandSourceStack source, String rawId) {
        ResourceLocation rl = ResourceLocation.tryParse(rawId.trim());
        if (rl == null || !BuiltInRegistries.ITEM.containsKey(rl)) {
            source.sendFailure(Component.literal("[Cirrus] Unknown item id: " + rawId));
            return 0;
        }
        Item item = BuiltInRegistries.ITEM.get(rl);
        if (item == Items.AIR) {
            source.sendFailure(Component.literal("[Cirrus] Cannot trace minecraft:air"));
            return 0;
        }
        Optional<CirrusPlanningRuntime.PublishedSnapshot> snapOpt = CirrusPlanningRuntime.shared()
                .flatMap(CirrusPlanningRuntime::currentSnapshot);
        if (snapOpt.isEmpty()) {
            source.sendFailure(Component.literal("[Cirrus] Planner graph is not published yet."));
            return 0;
        }
        var snap = snapOpt.get();
        ComponentStackKey key = ComponentStackKey.ofItem(item);
        PlanningTraceRecorder.Mode prevMode = PlanningTraceRecorder.mode();
        PlanningTraceRecorder.setMode(PlanningTraceRecorder.Mode.always);
        try {
            var req = snap.contextFactory().createRequest(key, 1L, null, null, null);
            var res = snap.service().planOnce(req);
            var last = PlanningTraceRecorder.lastTrace();
            String pathStr = last != null && last.dumpedPath() != null ? last.dumpedPath().toString() : "(memory only)";
            source.sendSuccess(
                () -> Component.literal(
                    "[Cirrus] Trace " + rl + ": status=" + res.status()
                            + ", plans=" + res.paretoPlans().size()
                            + ", graphProds=" + snap.graph().producersOf(key).size()
                            + ", unmet=" + res.diagnostics().unmetResources()
                            + ", file=" + pathStr
                ),
                false
            );
            return Command.SINGLE_SUCCESS;
        } finally {
            PlanningTraceRecorder.setMode(prevMode);
        }
    }

    private static int printProductionAudit(CommandSourceStack source) {
        ProductionRuntimeHost host = ProductionRuntimeHost.shared();
        ProductionAnalyticsHub hub = host.currentAnalyticsHub();
        if (hub == null) {
            source.sendFailure(Component.literal("[Cirrus] Production v2 model is not published yet."));
            return 0;
        }
        var audit = hub.packAudit();
        var q = audit.quotient();
        var t = audit.thermodynamics();
        var w = audit.wormholes();
        int worldTruthCount = hub.model().universe().worldTruth().worldSources().size();
        source.sendSuccess(
            () -> Component.literal(
                String.format(
                    "[Cirrus Production] phase1=%.1fms | res=%d->%d classes | rec=%d->%d | worldTruth=%d (complete=%s) | anomalies=%d | salvage=%d | breeders=%d | wormholes=%d | beliefs=%d",
                    audit.totalAnalysisMicros() / 1_000.0,
                    q.rawResourceCount(),
                    q.quotientClassCount(),
                    q.rawRecipeCount(),
                    q.quotientRecipeCount(),
                    worldTruthCount,
                    audit.metadataAvailability().hasWorldTruth(),
                    t.anomalyRecipeCount(),
                    t.salvageRecipeCount(),
                    t.mandatoryBreederSccCount(),
                    w.detectedWormholes().size(),
                    host.sharedBeliefStore().allEntries().size()
                )
            ),
            false
        );
        return Command.SINGLE_SUCCESS;
    }

    private static int exportProductionAnalytics(CommandSourceStack source) {
        ProductionRuntimeHost host = ProductionRuntimeHost.shared();
        ProductionAnalyticsHub hub = host.currentAnalyticsHub();
        if (hub == null) {
            source.sendFailure(Component.literal("[Cirrus] Production v2 model is not published yet."));
            return 0;
        }
        Path gameDir = FMLPaths.GAMEDIR.get();
        Path outDir = gameDir == null ? Path.of("logs", "cirrus_traces") : gameDir.resolve("logs").resolve("cirrus_traces");
        Path outPath = outDir.resolve("production_analytics.json");
        try {
            Files.createDirectories(outDir);
            Files.writeString(
                outPath,
                hub.exportPrettyJson(host.sharedBeliefStore(), host.latestPlan()),
                StandardCharsets.UTF_8
            );
            source.sendSuccess(
                () -> Component.literal("[Cirrus Production] Exported analytics to " + outPath.toAbsolutePath()),
                false
            );
            return Command.SINGLE_SUCCESS;
        } catch (IOException e) {
            source.sendFailure(Component.literal("[Cirrus Production] Export failed: " + e.getMessage()));
            return 0;
        }
    }

    private static int solveProductionItem(CommandSourceStack source, String rawId) {
        ResourceLocation rl = ResourceLocation.tryParse(rawId.trim());
        if (rl == null || !BuiltInRegistries.ITEM.containsKey(rl)) {
            source.sendFailure(Component.literal("[Cirrus Production] Unknown item id: " + rawId));
            return 0;
        }
        Item item = BuiltInRegistries.ITEM.get(rl);
        if (item == Items.AIR) {
            source.sendFailure(Component.literal("[Cirrus Production] Cannot solve minecraft:air"));
            return 0;
        }
        ProductionRuntimeHost host = ProductionRuntimeHost.shared();
        ProductionSession session = host.openSession();
        if (session == null) {
            source.sendFailure(Component.literal("[Cirrus Production] Model is not published yet."));
            return 0;
        }
        ComponentStackKey key = ComponentStackKey.ofItem(item);
        MaterializedProductionPlan plan = session.solve(ProductionQuery.transientCraft(key, 1L));
        host.recordLatestPlan(plan);
        PlanTelemetryAnalytics tel = PlanTelemetryAnalytics.build(plan);
        source.sendSuccess(
            () -> Component.literal(
                String.format(
                    "[Cirrus Production] %s | %s | %.1fms | steps=%d | newFac=%d | blockers=%d | consErr=%d",
                    rl,
                    tel.status(),
                    tel.totalMicros() / 1_000.0,
                    tel.transientStepCount(),
                    tel.newFacilitiesToBuildCount(),
                    tel.blockerDecisionCount(),
                    tel.maxTransientError()
                )
            ),
            false
        );
        return Command.SINGLE_SUCCESS;
    }
}
