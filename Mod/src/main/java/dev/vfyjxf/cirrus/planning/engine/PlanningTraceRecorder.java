package dev.vfyjxf.cirrus.planning.engine;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.planning.service.PlanningStatus;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.ChannelCycleConflict;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Infeasible;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.NeedsDecision;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.PlanMetrics;
import dev.vfyjxf.cirrus.planning.engine.PlanOutcome.Solved;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationReport;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.LogicalRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.QuarantineBucket;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Owned;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Provisionable;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Unbootstrappable;
import dev.vfyjxf.cirrus.planning.world.PlanningInventoryView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResolvedBranch;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResourceCategory;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Lightweight diagnostic flight-recorder for {@link CirrusPlanningEngine}.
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

    @FunctionalInterface
    public interface PlanLayoutEnricher {
        @Nullable
        Map<String, Object> enrich(CompiledRecipeGraph graph, PlanningResult result);
    }

    private static final Logger logger = LoggerFactory.getLogger("CalculatorCirrus Trace");
    private static final DateTimeFormatter fileTimeFmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
    private static final Gson prettyGson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static volatile Mode mode = Mode.autoOnFailure;
    private static volatile @Nullable Supplier<@Nullable Path> traceDirSupplier;
    private static volatile @Nullable PlanLayoutEnricher planLayoutEnricher;
    private static final AtomicReference<@Nullable TraceSnapshot> lastTrace = new AtomicReference<>();

    private PlanningTraceRecorder() {}

    public static Mode mode() {
        return mode;
    }

    public static void setMode(Mode newMode) {
        if (newMode != null) {
            mode = newMode;
        }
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

    public static void record(
        CompiledRecipeGraph compiledView,
        PurifiedRecipeGraph purified,
        PlanningRequest request,
        PlanOutcome outcome,
        PlanningResult result
    ) {
        record(compiledView, purified, request, outcome, result, null, null);
    }

    public static void record(
        CompiledRecipeGraph compiledView,
        PurifiedRecipeGraph purified,
        PlanningRequest request,
        PlanOutcome outcome,
        PlanningResult result,
        @Nullable ResolvedWorldView world,
        @Nullable PlanningInventoryView inventory
    ) {
        Mode m = mode;
        if (m == Mode.off) {
            return;
        }
        boolean shouldDump = m == Mode.always || result.status() != PlanningStatus.feasible;
        if (!shouldDump) {
            return;
        }

        String ts = LocalDateTime.now().format(fileTimeFmt);
        String targetSummary = summarizeTargets(request);
        JsonObject root = new JsonObject();
        root.addProperty("timestamp", ts);
        root.addProperty("targets", targetSummary);
        root.addProperty("status", result.status().name());
        root.addProperty("outcomeKind", outcome.getClass().getSimpleName());

        root.add("request", buildRequestSection(request, world, inventory));

        PlanMetrics metrics = outcome.metrics();
        JsonObject metricsObj = new JsonObject();
        metricsObj.addProperty("flowSolveMicros", metrics.flowSolveMicros());
        metricsObj.addProperty("provisioningMicros", metrics.provisioningMicros());
        metricsObj.addProperty("schedulingMicros", metrics.schedulingMicros());
        metricsObj.addProperty("lpPivotsTotal", metrics.lpPivotsTotal());
        metricsObj.addProperty("cutRounds", metrics.cutRounds());
        metricsObj.addProperty("coneResources", metrics.coneResources());
        metricsObj.addProperty("coneBranches", metrics.coneBranches());
        if (Double.isFinite(metrics.honestTotalCost())) {
            metricsObj.addProperty("honestTotalCost", metrics.honestTotalCost());
        }
        root.add("metrics", metricsObj);

        PurificationReport audit = purified.auditReport();
        JsonObject layer1 = new JsonObject();
        layer1.addProperty("inputRecipes", audit.inputRecipeCount());
        layer1.addProperty("mainLogicalRecipes", audit.mainLogicalRecipeCount());
        layer1.addProperty("mainBranches", audit.mainBranchCount());
        layer1.addProperty("packingOverlays", audit.packingStockOverlayCount());
        layer1.addProperty("variantRecipes", audit.variantMemberRecipeCount());
        layer1.addProperty("stockWakeupOverlays", audit.stockWakeupOverlayCount());
        layer1.addProperty("terminalUpgrades", audit.terminalUpgradeCount());
        layer1.addProperty("totalQuarantined", audit.totalQuarantined());
        JsonObject qBuckets = new JsonObject();
        for (QuarantineBucket bucket : QuarantineBucket.values()) {
            qBuckets.addProperty(bucket.name(), audit.quarantinedCount(bucket));
        }
        layer1.add("quarantinedByBucket", qBuckets);
        root.add("layer1Audit", layer1);

        if (world != null) {
            root.add("worldSummary", buildWorldSummary(world));
        }

        if (outcome instanceof Infeasible inf) {
            root.add("infeasible", buildInfeasibleSection(inf, world));
        } else if (outcome instanceof NeedsDecision nd) {
            JsonObject dec = new JsonObject();
            dec.addProperty("pauseReason", nd.reason().name());
            dec.addProperty("hasPreview", nd.bestSoFarPreview().isPresent());
            dec.add("forks", serializeForks(nd.allForks()));
            root.add("decision", dec);
        } else if (outcome instanceof Solved solved && !solved.highlightedForks().isEmpty()) {
            JsonObject dec = new JsonObject();
            dec.add("highlightedForks", serializeForks(solved.highlightedForks()));
            root.add("decision", dec);
        }

        JsonArray plansArr = new JsonArray();
        result.paretoPlans().forEach(p -> {
            JsonObject po = new JsonObject();
            po.addProperty("planId", p.planId());
            po.addProperty("steps", p.steps().size());
            po.addProperty("machinesToProvision", p.preparation().machinesToProvision().size());
            po.addProperty("toAcquireCount", p.preparation().toAcquireFromWorld().entries().size());
            plansArr.add(po);
        });
        root.add("plans", plansArr);

        PlanLayoutEnricher enricher = planLayoutEnricher;
        if (enricher != null) {
            try {
                Map<String, Object> layout = enricher.enrich(compiledView, result);
                if (layout != null && !layout.isEmpty()) {
                    root.add("layout", prettyGson.toJsonTree(layout));
                }
            } catch (RuntimeException ignored) {
                // Layout diagnostics are best-effort.
            }
        }

        String json = prettyGson.toJson(root);
        Path dumped = tryWriteTraceFile(ts, json);
        lastTrace.set(new TraceSnapshot(ts, targetSummary, result.status(), json, dumped));
    }

    /**
     * Records a trace emitted by an external planning engine (e.g. Production v2).
     *
     * <p>In {@link Mode#autoOnFailure}, feasible plans are still retained in memory so
     * {@code /cirrus trace dump} can export them on demand without incurring disk I/O during
     * normal gameplay, while non-feasible / conditional solves are automatically written to disk.
     */
    public static void recordExternal(
        PlanningRequest request,
        PlanningResult result,
        JsonObject enginePayload,
        @Nullable CompiledRecipeGraph compiledView
    ) {
        Mode m = mode;
        if (m == Mode.off) {
            return;
        }
        String ts = LocalDateTime.now().format(fileTimeFmt);
        String targetSummary = summarizeTargets(request);
        JsonObject root = new JsonObject();
        root.addProperty("timestamp", ts);
        root.addProperty("targets", targetSummary);
        root.addProperty("status", result.status().name());
        root.add("request", buildRequestSection(request, null, null));
        root.add("productionV2", enginePayload);

        JsonArray plansArr = new JsonArray();
        result.paretoPlans().forEach(p -> {
            JsonObject po = new JsonObject();
            po.addProperty("planId", p.planId());
            po.addProperty("conditional", false);
            po.addProperty("steps", p.steps().size());
            po.addProperty("machinesToProvision", p.preparation().machinesToProvision().size());
            po.addProperty("toAcquireCount", p.preparation().toAcquireFromWorld().entries().size());
            plansArr.add(po);
        });
        result.conditionalPlans().forEach(p -> {
            JsonObject po = new JsonObject();
            po.addProperty("planId", p.planId());
            po.addProperty("conditional", true);
            po.addProperty("steps", p.steps().size());
            po.addProperty("machinesToProvision", p.preparation().machinesToProvision().size());
            po.addProperty("toAcquireCount", p.preparation().toAcquireFromWorld().entries().size());
            plansArr.add(po);
        });
        root.add("plans", plansArr);

        PlanLayoutEnricher enricher = planLayoutEnricher;
        if (enricher != null && compiledView != null) {
            try {
                Map<String, Object> layout = enricher.enrich(compiledView, result);
                if (layout != null && !layout.isEmpty()) {
                    root.add("layout", prettyGson.toJsonTree(layout));
                }
            } catch (RuntimeException ignored) {
                // Layout diagnostics are best-effort.
            }
        }

        String json = prettyGson.toJson(root);
        boolean shouldDump = m == Mode.always || result.status() != PlanningStatus.feasible;
        Path dumped = shouldDump ? tryWriteTraceFile(ts, json) : null;
        lastTrace.set(new TraceSnapshot(ts, targetSummary, result.status(), json, dumped));
    }

    private static JsonObject buildRequestSection(
        PlanningRequest request,
        @Nullable ResolvedWorldView world,
        @Nullable PlanningInventoryView inventory
    ) {
        JsonObject req = new JsonObject();
        req.addProperty("profileId", request.profile().profileId());
        req.addProperty("maxDecisionPrompts", request.budget().maxDecisionPrompts());
        req.addProperty("ownedMachinesInContext", request.context().facilities().ownedMachines().size());
        req.addProperty("guidanceRulesInContext", request.context().guidance().allRules().size());

        PlanningInventoryView inv = inventory != null
                ? inventory
                : (world != null ? world.inventory() : PlanningInventoryView.empty);
        req.addProperty("stockEntryCount", inv.exactEntries().size());
        if (!inv.isEmpty()) {
            JsonArray sample = new JsonArray();
            int count = 0;
            for (Map.Entry<ComponentStackKey, Long> e : inv.exactEntries().entrySet()) {
                if (count++ >= 16) {
                    break;
                }
                sample.add(e.getKey().displayId() + "=" + e.getValue());
            }
            req.add("stockSample", sample);
        }

        if (world != null) {
            WorldPlanningProfile prof = world.profile();
            req.addProperty("profileOwnedMachines", prof.ownedMachines().size());
            req.addProperty("profileOwnedCapabilities", prof.ownedMachineCapabilities().size());
            req.addProperty("profileOwnedCatalysts", prof.ownedCatalysts().size());
            req.addProperty("profilePromotedBaseSources", prof.promotedBaseSources().size());
            req.addProperty("profilePinnedRecipes", prof.pinnedRecipes().size());
            req.addProperty("profileBannedRecipes", prof.bannedRecipes().size());
            req.addProperty("worldKnowledgeResources", world.worldKnowledge().worldResources().size());
            req.addProperty("worldKnowledgeFacilities", world.worldKnowledge().inWorldFacilities().size());

            StrategyConfig s = world.strategy();
            JsonObject st = new JsonObject();
            st.addProperty("allowBuildNewChannels", s.allowBuildNewChannels());
            st.addProperty("allowExoticTransmutation", s.allowExoticTransmutation());
            st.addProperty("allowInWorldMultiblockFallbacks", s.allowInWorldMultiblockFallbacks());
            st.addProperty("allowWorldObtainableFallbacks", s.allowWorldObtainableFallbacks());
            st.addProperty("allowStockWakeupOverlays", s.allowStockWakeupOverlays());
            st.addProperty("closeCostRatioThreshold", s.closeCostRatioThreshold());
            st.addProperty("softTimeLimitMs", s.softTimeLimitMs());
            req.add("strategy", st);
        }
        return req;
    }

    private static JsonObject buildWorldSummary(ResolvedWorldView world) {
        int base = 0;
        int stock = 0;
        int craft = 0;
        int unreach = 0;
        int resCount = world.graph().resourceCount();
        for (int r = 0; r < resCount; r++) {
            switch (world.resourceStatus(r).category()) {
                case baseSource -> base++;
                case inStock -> stock++;
                case craftable -> craft++;
                case unreachable -> unreach++;
            }
        }
        int chOwned = 0;
        int chProv = 0;
        int chWorld = 0;
        int chUnboot = 0;
        for (ChannelStatus cs : world.channelStatuses().values()) {
            if (cs instanceof Owned) {
                chOwned++;
            } else if (cs instanceof Provisionable p) {
                chProv++;
                if (p.worldConstructible()) {
                    chWorld++;
                }
            } else if (cs instanceof Unbootstrappable) {
                chUnboot++;
            }
        }
        JsonObject ws = new JsonObject();
        ws.addProperty("baseSources", base);
        ws.addProperty("inStock", stock);
        ws.addProperty("craftable", craft);
        ws.addProperty("unreachable", unreach);
        ws.addProperty("channelsOwned", chOwned);
        ws.addProperty("channelsProvisionable", chProv);
        ws.addProperty("channelsWorldConstructible", chWorld);
        ws.addProperty("channelsUnbootstrappable", chUnboot);
        return ws;
    }

    private static JsonObject buildInfeasibleSection(Infeasible inf, @Nullable ResolvedWorldView world) {
        JsonObject obj = new JsonObject();
        obj.addProperty("reason", inf.reason().name());

        JsonArray unmet = new JsonArray();
        for (ComponentStackKey k : inf.unmetTargets()) {
            unmet.add(k.displayId());
        }
        obj.add("unmetTargets", unmet);

        JsonArray cycles = new JsonArray();
        for (ChannelCycleConflict cc : inf.cycleConflicts()) {
            JsonObject cObj = new JsonObject();
            cObj.addProperty("channel", cc.channel().toString());
            cObj.addProperty("channelItem", cc.channelItem().displayId());
            JsonArray conf = new JsonArray();
            for (ChannelKey ck : cc.conflictingChannels()) {
                conf.add(ck.toString());
            }
            cObj.add("conflictingChannels", conf);
            cycles.add(cObj);
        }
        obj.add("cycleConflicts", cycles);

        JsonArray missing = new JsonArray();
        int mCount = 0;
        for (ChannelKey mk : inf.missingUnbuildableChannels()) {
            if (mCount++ >= 24) {
                break;
            }
            missing.add(mk.toString());
        }
        obj.add("missingUnbuildableChannels", missing);

        if (world != null && !inf.unmetTargets().isEmpty()) {
            UnreachableBlockerAnalyzer.BlockerAnalysis analysis = UnreachableBlockerAnalyzer.analyze(
                world,
                inf.unmetTargets(),
                8
            );
            JsonArray minimalBlockers = new JsonArray();
            for (UnreachableBlockerAnalyzer.SourceSccBlocker sb : analysis.minimalSourceBlockers()) {
                JsonObject bo = new JsonObject();
                bo.addProperty("kind", sb.kind().name());
                bo.addProperty("canonicalItem", sb.canonicalItem().displayId());
                if (sb.canonicalChannel() != null) {
                    bo.addProperty("channel", sb.canonicalChannel().key().toString());
                }
                bo.addProperty("sccSize", sb.sccSize());
                bo.addProperty("mandatory", sb.mandatory());
                bo.addProperty("blockedTargets", sb.blockedTargetCount());
                bo.addProperty("downstreamVertices", sb.downstreamVertexCount());
                JsonArray mems = new JsonArray();
                for (ComponentStackKey mk : sb.sampleMembers()) {
                    mems.add(mk.displayId());
                }
                bo.add("sampleMembers", mems);
                minimalBlockers.add(bo);
            }
            obj.add("minimalSourceBlockers", minimalBlockers);

            JsonArray blockerTree = new JsonArray();
            Set<Integer> visited = new HashSet<>();
            int[] budget = {40};
            for (ComponentStackKey unmetKey : inf.unmetTargets()) {
                int rid = world.graph().resourceIdOf(unmetKey);
                if (rid >= 0) {
                    collectBlockerNodes(world, rid, 0, visited, budget, blockerTree);
                }
            }
            obj.add("blockerTree", blockerTree);
        }
        return obj;
    }

    private static void collectBlockerNodes(
        ResolvedWorldView world,
        int rid,
        int depth,
        Set<Integer> visited,
        int[] budget,
        JsonArray sink
    ) {
        if (depth > 5 || budget[0] <= 0 || !visited.add(rid)) {
            return;
        }
        PurifiedRecipeGraph g = world.graph();
        int[] prods = g.mainPrimaryProducersOf(rid);
        JsonObject node = new JsonObject();
        node.addProperty("depth", depth);
        node.addProperty("resource", g.resourceOf(rid).displayId());
        node.addProperty("category", world.resourceStatus(rid).category().name());
        node.addProperty("mainProducerCount", prods.length);

        JsonArray recArr = new JsonArray();
        int shown = 0;
        for (int lid : prods) {
            if (shown++ >= 3) {
                break;
            }
            LogicalRecipe lr = g.mainRecipe(lid);
            JsonObject ro = new JsonObject();
            ro.addProperty("recipe", lr.branches().get(0).recipeKey().shortString());
            JsonArray badIns = new JsonArray();
            for (ConsumedInputSlot in : lr.consumedInputs()) {
                boolean anyReach = false;
                for (int c : in.candidateResourceIds()) {
                    if (world.resourceStatus(c).category() != ResourceCategory.unreachable) {
                        anyReach = true;
                        break;
                    }
                }
                if (!anyReach && in.candidateResourceIds().length > 0) {
                    int c0 = in.candidateResourceIds()[0];
                    badIns.add(g.resourceOf(c0).displayId() + "(cands=" + in.candidateResourceIds().length + ")");
                }
            }
            ro.add("unreachableInputs", badIns);
            JsonArray badCh = new JsonArray();
            for (ResolvedBranch rb : world.resolvedBranchesOf(lid)) {
                if (!rb.allChannelsUsable()) {
                    for (ReusableChannel ch : rb.requiredChannels()) {
                        ChannelStatus cs = world.channelStatus(ch.key()).orElse(null);
                        if (cs instanceof Unbootstrappable u) {
                            badCh.add(ch.key() + ":" + u.reason().name());
                        }
                    }
                    break;
                }
            }
            ro.add("unusableChannels", badCh);
            recArr.add(ro);
        }
        node.add("producers", recArr);
        sink.add(node);
        budget[0]--;

        shown = 0;
        for (int lid : prods) {
            if (shown++ >= 3 || budget[0] <= 0) {
                break;
            }
            LogicalRecipe lr = g.mainRecipe(lid);
            for (ConsumedInputSlot in : lr.consumedInputs()) {
                boolean anyReach = false;
                for (int c : in.candidateResourceIds()) {
                    if (world.resourceStatus(c).category() != ResourceCategory.unreachable) {
                        anyReach = true;
                        break;
                    }
                }
                if (!anyReach && in.candidateResourceIds().length > 0) {
                    collectBlockerNodes(world, in.candidateResourceIds()[0], depth + 1, visited, budget, sink);
                }
            }
        }
    }

    private static JsonArray serializeForks(List<DecisionFork> forks) {
        JsonArray arr = new JsonArray();
        for (DecisionFork fork : forks) {
            JsonObject f = new JsonObject();
            f.addProperty("kind", fork.kind().name());
            f.addProperty("forkResource", fork.forkResource().displayId());
            f.addProperty("primaryTarget", fork.primaryTarget().displayId());
            JsonArray opts = new JsonArray();
            for (DecisionFork.DecisionOption o : fork.options()) {
                JsonObject oo = new JsonObject();
                oo.addProperty("system", o.systemId().toString());
                oo.addProperty("recipe", o.representativeRecipe().shortString());
                oo.addProperty("totalHonestCost", Math.round(o.totalHonestCost() * 100.0) / 100.0);
                oo.addProperty("setupCost", Math.round(o.newChannelSetupCost() * 100.0) / 100.0);
                oo.addProperty("usesHiddenTimeOrExotic", o.usesHiddenTimeOrExotic());
                JsonArray u = new JsonArray();
                for (ReusableChannel ch : o.unownedChannelsToBuild()) {
                    u.add(ch.candidateItems().isEmpty() ? ch.key().toString() : ch.candidateItems().get(0).displayId());
                }
                oo.add("unownedToBuild", u);
                opts.add(oo);
            }
            f.add("options", opts);
            arr.add(f);
        }
        return arr;
    }

    public static @Nullable Path dumpLastTrace() throws IOException {
        TraceSnapshot snap = lastTrace.get();
        if (snap == null) {
            return null;
        }
        if (snap.dumpedPath() != null && Files.isRegularFile(snap.dumpedPath())) {
            return snap.dumpedPath();
        }
        Supplier<@Nullable Path> sup = traceDirSupplier;
        Path dir = sup != null ? sup.get() : null;
        if (dir == null) {
            return null;
        }
        Files.createDirectories(dir);
        Path out = dir.resolve("trace_" + snap.timestamp() + ".json");
        Files.writeString(out, snap.jsonPayload(), StandardCharsets.UTF_8);
        lastTrace.set(new TraceSnapshot(snap.timestamp(), snap.targetSummary(), snap.status(), snap.jsonPayload(), out));
        return out;
    }

    private static @Nullable Path tryWriteTraceFile(String ts, String json) {
        Supplier<@Nullable Path> sup = traceDirSupplier;
        Path dir = sup != null ? sup.get() : null;
        if (dir == null) {
            return null;
        }
        try {
            Files.createDirectories(dir);
            Path out = dir.resolve("trace_" + ts + ".json");
            Files.writeString(out, json, StandardCharsets.UTF_8);
            return out;
        } catch (IOException e) {
            logger.warn("Failed writing planning trace: {}", e.getMessage());
            return null;
        }
    }

    private static String summarizeTargets(PlanningRequest request) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < request.targets().size(); i++) {
            TargetDemand td = request.targets().get(i);
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(td.amount()).append('x').append(td.resource().displayId());
        }
        return sb.toString();
    }
}
