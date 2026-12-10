package dev.vfyjxf.cirrus.internal.debug;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceStore;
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
import java.util.Optional;

public final class CirrusDiagnosticsCommands {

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
        StackKey key = StackKey.ofItem(item);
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
        StackKey key = StackKey.ofItem(item);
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
