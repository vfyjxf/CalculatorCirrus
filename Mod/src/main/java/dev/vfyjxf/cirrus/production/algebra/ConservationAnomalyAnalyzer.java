package dev.vfyjxf.cirrus.production.algebra;

import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.core.lang.WorkBudget;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.SolveResult;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.SparseLpProblem;
import dev.vfyjxf.cirrus.planning.core.lp.RevisedSimplexSolver.Status;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientInputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientOutputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.ints.Int2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Per-SCC exact Farkas conservation anomaly analyzer (Theorem A of {@code algebra}).
 *
 * <p>Operates strictly on the non-salvage core graph after {@link QuotientCompressor} and
 * {@link CreationValueAnalyzer}:
 * <ol>
 *     <li>Computes iterative Tarjan SCCs on the bipartite resource-hub-recipe graph. All DAG edges
 *         between SCCs require zero LP solves (always conservation-feasible).</li>
 *     <li>Inside each non-trivial SCC {@code C}, restricts to strictly closed recipes (all consumed
 *         input slots have at least one member in {@code C}), peels dead nodes, and solves the
 *         exact Lagrangian dual bounded-flow LP:
 *         {@code max_{0 <= x_r <= w_r} sum_{i in C} y_i} subject to {@code S x - y = 0, y >= 0}.</li>
 *     <li>By LP strong duality &amp; complementary slackness, {@code OPT == 0} certifies zero
 *         perpetual-motion / zero-external-input amplification cycles of ANY hop length;
 *         when {@code OPT > 0}, saturated minimum-tier non-sole-producer edges form the exact
 *         minimum-weight feedback cut tagged {@link RecipeRegime#thermodynamicAnomaly}.</li>
 *     <li>Cyclic SCCs where every saturated edge is the sole producer of its output are NOT cut;
 *         they are classified cleanly as {@link MandatoryBreederScc} for Phase 2's Cycle-Seed
 *         Bootstrap.</li>
 *     <li>Additionally detects multi-candidate pool self-amplification overlays (e.g.
 *         {@code 8 #glass_viewer + reagent -> 16 glass_viewer_phantom}) non-destructively so
 *         downstreams can strip only the self-amplifying member from that hub.</li>
 * </ol>
 */
public final class ConservationAnomalyAnalyzer {

    private static final double tierCWeight = 1.0;
    private static final double tierBWeight = 10.0;
    private static final double tierAWeight = 100.0;
    private static final double soleProducerWeight = 10_000.0;
    private static final double surplusTol = 1e-5;
    private static final double satTol = 1e-3;
    private static final int maxCutRoundsPerScc = 16;
    private static final int maxLpRowsDirect = 1_600;
    private static final long perSccBudgetNanos = 250_000_000L;

    public record AnomalyFinding(
        int quotientRecipeId,
        int sccId,
        int sccClassCount,
        double dualSurplusBeforeCut,
        double internalNetGain,
        String reason
    ) {}

    public record MandatoryBreederScc(
        int sccId,
        int[] classIds,
        int[] recipeIds,
        double residualSurplus
    ) {
        public MandatoryBreederScc {
            classIds = classIds.clone();
            recipeIds = recipeIds.clone();
        }
    }

    public record StrippedSelfOverlap(
        int quotientRecipeId,
        int slotIndex,
        int selfClassId,
        long inputLatticeAmount,
        long outputLatticeAmount
    ) {}

    public record Result(
        boolean[] anomalyRecipeFlags,
        List<AnomalyFinding> findings,
        List<MandatoryBreederScc> mandatoryBreederSccs,
        List<StrippedSelfOverlap> multiCandSelfOverlaps,
        int totalNonTrivialSccs,
        int closedSccsAnalyzed,
        int lpSolvesExecuted,
        int lpBudgetOrSizeFallbacks,
        long elapsedMicros
    ) {
        public boolean isAnomaly(int quotientRecipeId) {
            return anomalyRecipeFlags[quotientRecipeId];
        }
    }

    public Result analyze(QuotientGraph graph, CreationValueAnalyzer.Result valueResult) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(valueResult, "valueResult");
        long t0 = System.nanoTime();

        int classCount = graph.classCount();
        int recipeCount = graph.recipeCount();
        List<QuotientRecipe> recipes = graph.recipes();

        boolean[] anomalyFlags = new boolean[recipeCount];
        List<AnomalyFinding> findings = new ArrayList<>();
        List<MandatoryBreederScc> breederSccs = new ArrayList<>();
        List<StrippedSelfOverlap> selfOverlaps = new ArrayList<>();

        // Count active non-salvage standard producers per class for sole-producer protection.
        int[] activeProducerCount = new int[classCount];
        boolean[] activeCoreRecipe = new boolean[recipeCount];
        for (int rid = 0; rid < recipeCount; rid++) {
            QuotientRecipe qr = recipes.get(rid);
            if (qr.originKind() != RecipeOriginKind.standard || valueResult.isSalvageRecipe(rid)) {
                continue;
            }
            activeCoreRecipe[rid] = true;
            for (QuotientOutputSlot out : qr.outputs()) {
                activeProducerCount[out.classId()]++;
            }
        }

        // Pass 1: O(E) single-recipe self-amplification & multi-candidate pool self-overlap detection.
        // Reuse primitive maps across all recipes (eliminating ~35k-200k boxed LinkedHashMap allocations!).
        Int2DoubleOpenHashMap outByClass = new Int2DoubleOpenHashMap(8);
        outByClass.defaultReturnValue(-1.0);
        Int2DoubleOpenHashMap singleInByClass = new Int2DoubleOpenHashMap(8);
        for (int rid = 0; rid < recipeCount; rid++) {
            if (!activeCoreRecipe[rid]) {
                continue;
            }
            QuotientRecipe qr = recipes.get(rid);
            List<QuotientOutputSlot> qOuts = qr.outputs();
            List<QuotientInputSlot> qIns = qr.inputs();
            boolean singleOut = qOuts.size() == 1;
            int singleOutCid = singleOut ? qOuts.get(0).classId() : -1;
            double singleOutLat = singleOut ? qOuts.get(0).expectedLatticeAmount() : -1.0;
            if (!singleOut) {
                outByClass.clear();
                for (int oi = 0; oi < qOuts.size(); oi++) {
                    QuotientOutputSlot out = qOuts.get(oi);
                    double prev = outByClass.get(out.classId());
                    outByClass.put(out.classId(), prev < 0.0 ? out.expectedLatticeAmount() : prev + out.expectedLatticeAmount());
                }
            }

            // Detect multi-candidate pool self-amplifying overlap (non-destructive overlay annotation)
            // and pure single-recipe self-amplification in one zero-allocation pass.
            boolean allSingletonSelf = !qIns.isEmpty();
            if (allSingletonSelf) {
                singleInByClass.clear();
            }
            for (int si = 0; si < qIns.size(); si++) {
                QuotientInputSlot slot = qIns.get(si);
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                if (hub.size() > 1) {
                    allSingletonSelf = false;
                    int[] memClasses = hub.memberClassIdsUnsafe();
                    long[] memUnits = hub.memberUnitAmountsUnsafe();
                    for (int k = 0; k < memClasses.length; k++) {
                        int cid = memClasses[k];
                        double outLat = singleOut ? (cid == singleOutCid ? singleOutLat : -1.0) : outByClass.get(cid);
                        if (outLat >= 0.0) {
                            long inLat = slot.amount() * memUnits[k];
                            if (outLat > (double) inLat + 1e-6) {
                                selfOverlaps.add(
                                    new StrippedSelfOverlap(rid, si, cid, inLat, Math.round(outLat))
                                );
                            }
                        }
                    }
                } else if (allSingletonSelf) {
                    if (!hub.isSingleton()) {
                        allSingletonSelf = false;
                    } else {
                        int cid = hub.memberClassIdsUnsafe()[0];
                        double inLat = (double) slot.amount() * (double) hub.memberUnitAmountsUnsafe()[0];
                        singleInByClass.addTo(cid, inLat);
                    }
                }
            }
            if (allSingletonSelf && !singleInByClass.isEmpty()) {
                boolean anyAmplifies = false;
                double netGain = 0.0;
                var inIt = singleInByClass.int2DoubleEntrySet().fastIterator();
                while (inIt.hasNext()) {
                    var e = inIt.next();
                    int cid = e.getIntKey();
                    double inLat = e.getDoubleValue();
                    double outLat = singleOut ? (cid == singleOutCid ? singleOutLat : -1.0) : outByClass.get(cid);
                    if (outLat < 0.0 || outLat < inLat - 1e-6) {
                        allSingletonSelf = false;
                        break;
                    }
                    if (outLat > inLat + 1e-6) {
                        anyAmplifies = true;
                        netGain += (outLat - inLat) / graph.classOf(cid).unitDivisor();
                    }
                }
                if (allSingletonSelf && anyAmplifies) {
                    anomalyFlags[rid] = true;
                    activeCoreRecipe[rid] = false;
                    for (int oi = 0; oi < qOuts.size(); oi++) {
                        activeProducerCount[qOuts.get(oi).classId()]--;
                    }
                    findings.add(new AnomalyFinding(rid, -1, 1, netGain, netGain, "single_recipe_self_amplification"));
                }
            }
        }

        // Pass 2: Build active bipartite resource+hub adjacency and compute iterative Tarjan SCCs.
        // Vertices 0..classCount-1 = QuotientClasses; vertices classCount..classCount+activeHubs-1 = multi-candidate hubs.
        IntArrayList activeHubIds = new IntArrayList(256);
        int[] hubToVertex = new int[graph.poolHubCount()];
        Arrays.fill(hubToVertex, -1);
        for (int rid = 0; rid < recipeCount; rid++) {
            if (!activeCoreRecipe[rid]) {
                continue;
            }
            for (QuotientInputSlot slot : recipes.get(rid).inputs()) {
                int hid = slot.hubId();
                if (graph.poolHubOf(hid).size() > 1 && hubToVertex[hid] < 0) {
                    hubToVertex[hid] = classCount + activeHubIds.size();
                    activeHubIds.add(hid);
                }
            }
        }
        int vCount = classCount + activeHubIds.size();
        // Build flat 2-pass CSR adjacency (zero IntArrayList[vCount] object explosion!).
        int[] outDeg = new int[vCount];
        for (int i = 0; i < activeHubIds.size(); i++) {
            int hid = activeHubIds.getInt(i);
            for (int cid : graph.poolHubOf(hid).memberClassIdsUnsafe()) {
                outDeg[cid]++;
            }
        }
        for (int rid = 0; rid < recipeCount; rid++) {
            if (!activeCoreRecipe[rid]) {
                continue;
            }
            QuotientRecipe qr = recipes.get(rid);
            int outSize = qr.outputs().size();
            if (outSize == 0) {
                continue;
            }
            List<QuotientInputSlot> qIns = qr.inputs();
            for (int ii = 0; ii < qIns.size(); ii++) {
                QuotientPoolHub hub = graph.poolHubOf(qIns.get(ii).hubId());
                int srcV = hub.isSingleton() ? hub.memberClassIdsUnsafe()[0] : hubToVertex[qIns.get(ii).hubId()];
                if (srcV >= 0) {
                    outDeg[srcV] += outSize;
                }
            }
        }
        int[] adjStart = new int[vCount + 1];
        for (int v = 0; v < vCount; v++) {
            adjStart[v + 1] = adjStart[v] + outDeg[v];
        }
        int[] adjTo = new int[adjStart[vCount]];
        int[] adjPos = Arrays.copyOf(adjStart, vCount);
        for (int i = 0; i < activeHubIds.size(); i++) {
            int hid = activeHubIds.getInt(i);
            int hv = classCount + i;
            for (int cid : graph.poolHubOf(hid).memberClassIdsUnsafe()) {
                adjTo[adjPos[cid]++] = hv;
            }
        }
        for (int rid = 0; rid < recipeCount; rid++) {
            if (!activeCoreRecipe[rid]) {
                continue;
            }
            QuotientRecipe qr = recipes.get(rid);
            List<QuotientOutputSlot> qOuts = qr.outputs();
            if (qOuts.isEmpty()) {
                continue;
            }
            List<QuotientInputSlot> qIns = qr.inputs();
            for (int ii = 0; ii < qIns.size(); ii++) {
                QuotientPoolHub hub = graph.poolHubOf(qIns.get(ii).hubId());
                int srcV = hub.isSingleton() ? hub.memberClassIdsUnsafe()[0] : hubToVertex[qIns.get(ii).hubId()];
                if (srcV < 0) {
                    continue;
                }
                int pos = adjPos[srcV];
                for (int oi = 0; oi < qOuts.size(); oi++) {
                    adjTo[pos++] = qOuts.get(oi).classId();
                }
                adjPos[srcV] = pos;
            }
        }

        TarjanResult tarjan = computeTarjanSccs(vCount, adjStart, adjTo);
        int[] sccClassCount = new int[tarjan.sccCount];
        for (int cid = 0; cid < classCount; cid++) {
            sccClassCount[tarjan.sccOf[cid]]++;
        }
        @SuppressWarnings("unchecked")
        IntArrayList[] sccClassMembers = new IntArrayList[tarjan.sccCount];
        for (int cid = 0; cid < classCount; cid++) {
            int s = tarjan.sccOf[cid];
            if (sccClassCount[s] < 2) {
                continue;
            }
            if (sccClassMembers[s] == null) {
                sccClassMembers[s] = new IntArrayList(sccClassCount[s]);
            }
            sccClassMembers[s].add(cid);
        }

        // Index active core recipes by SCC: a recipe is CLOSED in SCC s iff EVERY consumed input slot
        // has at least one candidate class inside SCC s AND produces at least one class inside SCC s.
        @SuppressWarnings("unchecked")
        IntArrayList[] closedRecipesByScc = new IntArrayList[tarjan.sccCount];
        IntOpenHashSet outSccsScratch = new IntOpenHashSet(4);
        for (int rid = 0; rid < recipeCount; rid++) {
            if (!activeCoreRecipe[rid]) {
                continue;
            }
            QuotientRecipe qr = recipes.get(rid);
            List<QuotientOutputSlot> qOuts = qr.outputs();
            if (qOuts.size() == 1) {
                int s = tarjan.sccOf[qOuts.get(0).classId()];
                if (sccClassMembers[s] == null || sccClassMembers[s].size() < 2) {
                    continue;
                }
                boolean allInputsHaveMemberInScc = true;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    boolean anyInScc = false;
                    for (int mc : hub.memberClassIdsUnsafe()) {
                        if (tarjan.sccOf[mc] == s) {
                            anyInScc = true;
                            break;
                        }
                    }
                    if (!anyInScc) {
                        allInputsHaveMemberInScc = false;
                        break;
                    }
                }
                if (allInputsHaveMemberInScc) {
                    if (closedRecipesByScc[s] == null) {
                        closedRecipesByScc[s] = new IntArrayList(4);
                    }
                    closedRecipesByScc[s].add(rid);
                }
                continue;
            }
            outSccsScratch.clear();
            for (QuotientOutputSlot out : qOuts) {
                int s = tarjan.sccOf[out.classId()];
                if (sccClassMembers[s] != null && sccClassMembers[s].size() >= 2) {
                    outSccsScratch.add(s);
                }
            }
            if (outSccsScratch.isEmpty()) {
                continue;
            }
            var sIt = outSccsScratch.iterator();
            while (sIt.hasNext()) {
                int s = sIt.nextInt();
                boolean allInputsHaveMemberInScc = true;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    boolean anyInScc = false;
                    for (int mc : hub.memberClassIdsUnsafe()) {
                        if (tarjan.sccOf[mc] == s) {
                            anyInScc = true;
                            break;
                        }
                    }
                    if (!anyInScc) {
                        allInputsHaveMemberInScc = false;
                        break;
                    }
                }
                if (allInputsHaveMemberInScc) {
                    if (closedRecipesByScc[s] == null) {
                        closedRecipesByScc[s] = new IntArrayList(4);
                    }
                    closedRecipesByScc[s].add(rid);
                }
            }
        }

        // Pass 3: Analyze each non-trivial closed SCC with exact Dual Bounded-Flow LP.
        int totalNonTrivialSccs = 0;
        int closedSccsAnalyzed = 0;
        int lpSolvesExecuted = 0;
        int lpBudgetOrSizeFallbacks = 0;

        for (int s = 0; s < tarjan.sccCount; s++) {
            IntArrayList mems = sccClassMembers[s];
            if (mems == null || mems.size() < 2) {
                continue;
            }
            totalNonTrivialSccs++;
            IntArrayList closedRecs = closedRecipesByScc[s];
            if (closedRecs == null || closedRecs.isEmpty()) {
                continue;
            }

            // Refine into peeled closed sub-SCCs so external-only hubs don't inflate LP size.
            List<ClosedSubScc> subSccs = extractPeeledClosedSubSccs(graph, mems, closedRecs, anomalyFlags);
            for (ClosedSubScc sub : subSccs) {
                closedSccsAnalyzed++;
                // Fast pre-pass for huge SCCs (> maxLpRowsDirect): peel pure SISO amplifying cycles first.
                if (sub.classIds.length + sub.hubIds.length > maxLpRowsDirect) {
                    int preCut = peelFastSisoAmplifyingCycles(
                        graph, sub, s, anomalyFlags, activeProducerCount, findings
                    );
                    if (preCut > 0) {
                        // Re-peel remaining closed sub-SCCs after SISO anomaly cuts!
                        IntArrayList remRecs = new IntArrayList(sub.recipeIds.length);
                        for (int rid : sub.recipeIds) {
                            if (!anomalyFlags[rid]) {
                                remRecs.add(rid);
                            }
                        }
                        IntArrayList subClasses = new IntArrayList(sub.classIds);
                        List<ClosedSubScc> shrunk = extractPeeledClosedSubSccs(graph, subClasses, remRecs, anomalyFlags);
                        for (ClosedSubScc small : shrunk) {
                            SccSolveStats st = solveClosedSccDualFlow(
                                graph,
                                small,
                                s,
                                anomalyFlags,
                                activeProducerCount,
                                findings,
                                breederSccs
                            );
                            lpSolvesExecuted += st.solves;
                            lpBudgetOrSizeFallbacks += st.fallbacks;
                        }
                        continue;
                    }
                }
                SccSolveStats st = solveClosedSccDualFlow(
                    graph,
                    sub,
                    s,
                    anomalyFlags,
                    activeProducerCount,
                    findings,
                    breederSccs
                );
                lpSolvesExecuted += st.solves;
                lpBudgetOrSizeFallbacks += st.fallbacks;
            }
        }

        long elapsedMicros = (System.nanoTime() - t0) / 1_000L;
        return new Result(
            anomalyFlags,
            Collections.unmodifiableList(findings),
            Collections.unmodifiableList(breederSccs),
            Collections.unmodifiableList(selfOverlaps),
            totalNonTrivialSccs,
            closedSccsAnalyzed,
            lpSolvesExecuted,
            lpBudgetOrSizeFallbacks,
            elapsedMicros
        );
    }

    private record ClosedSubScc(int[] classIds, int[] hubIds, int[] recipeIds) {}

    private record SccSolveStats(int solves, int fallbacks) {}

    private static List<ClosedSubScc> extractPeeledClosedSubSccs(
        QuotientGraph graph,
        IntArrayList sccClasses,
        IntArrayList closedRecs,
        boolean[] anomalyFlags
    ) {
        IntOpenHashSet aliveClasses = new IntOpenHashSet(sccClasses.size() * 2);
        for (int i = 0; i < sccClasses.size(); i++) {
            aliveClasses.add(sccClasses.getInt(i));
        }
        IntOpenHashSet aliveRecipes = new IntOpenHashSet(closedRecs.size() * 2);
        for (int i = 0; i < closedRecs.size(); i++) {
            int rid = closedRecs.getInt(i);
            if (!anomalyFlags[rid]) {
                aliveRecipes.add(rid);
            }
        }
        if (aliveRecipes.isEmpty()) {
            return List.of();
        }

        // Iteratively peel classes with zero alive producers and recipes losing any input slot.
        boolean changed = true;
        while (changed && !aliveRecipes.isEmpty()) {
            changed = false;
            IntOpenHashSet produced = new IntOpenHashSet(aliveClasses.size() * 2);
            var rIt = aliveRecipes.iterator();
            while (rIt.hasNext()) {
                for (QuotientOutputSlot out : graph.recipeOf(rIt.nextInt()).outputs()) {
                    if (aliveClasses.contains(out.classId())) {
                        produced.add(out.classId());
                    }
                }
            }
            if (produced.size() < aliveClasses.size()) {
                aliveClasses = produced;
                changed = true;
            }
            IntArrayList deadRecs = new IntArrayList();
            var rIt2 = aliveRecipes.iterator();
            while (rIt2.hasNext()) {
                int rid = rIt2.nextInt();
                QuotientRecipe qr = graph.recipeOf(rid);
                boolean ok = false;
                for (QuotientOutputSlot out : qr.outputs()) {
                    if (aliveClasses.contains(out.classId())) {
                        ok = true;
                        break;
                    }
                }
                if (ok) {
                    for (QuotientInputSlot slot : qr.inputs()) {
                        boolean anyAlive = false;
                        for (int mc : graph.poolHubOf(slot.hubId()).memberClassIdsUnsafe()) {
                            if (aliveClasses.contains(mc)) {
                                anyAlive = true;
                                break;
                            }
                        }
                        if (!anyAlive) {
                            ok = false;
                            break;
                        }
                    }
                }
                if (!ok) {
                    deadRecs.add(rid);
                }
            }
            if (!deadRecs.isEmpty()) {
                for (int i = 0; i < deadRecs.size(); i++) {
                    aliveRecipes.remove(deadRecs.getInt(i));
                }
                changed = true;
            }
        }

        if (aliveClasses.size() < 2 || aliveRecipes.isEmpty()) {
            return List.of();
        }

        // Re-run Tarjan SCC strictly on the peeled closed subgraph to shatter unrelated islands.
        int[] localClasses = aliveClasses.toIntArray();
        Arrays.sort(localClasses);
        Int2IntOpenHashMap classToLocal = new Int2IntOpenHashMap(localClasses.length * 2);
        classToLocal.defaultReturnValue(-1);
        for (int i = 0; i < localClasses.length; i++) {
            classToLocal.put(localClasses[i], i);
        }

        IntArrayList localHubList = new IntArrayList(32);
        Int2IntOpenHashMap hubToLocalV = new Int2IntOpenHashMap(64);
        hubToLocalV.defaultReturnValue(-1);
        var hrIt = aliveRecipes.iterator();
        while (hrIt.hasNext()) {
            for (QuotientInputSlot slot : graph.recipeOf(hrIt.nextInt()).inputs()) {
                int hid = slot.hubId();
                if (graph.poolHubOf(hid).size() > 1 && !hubToLocalV.containsKey(hid)) {
                    hubToLocalV.put(hid, localClasses.length + localHubList.size());
                    localHubList.add(hid);
                }
            }
        }

        int vCount = localClasses.length + localHubList.size();
        int[] outDeg = new int[vCount];
        for (int i = 0; i < localHubList.size(); i++) {
            int hid = localHubList.getInt(i);
            for (int mc : graph.poolHubOf(hid).memberClassIdsUnsafe()) {
                int lc = classToLocal.get(mc);
                if (lc >= 0) {
                    outDeg[lc]++;
                }
            }
        }
        var erDegIt = aliveRecipes.iterator();
        while (erDegIt.hasNext()) {
            QuotientRecipe qr = graph.recipeOf(erDegIt.nextInt());
            int localOuts = 0;
            for (QuotientOutputSlot out : qr.outputs()) {
                if (classToLocal.get(out.classId()) >= 0) {
                    localOuts++;
                }
            }
            if (localOuts == 0) {
                continue;
            }
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                int srcV = hub.isSingleton()
                        ? classToLocal.get(hub.memberClassIdsUnsafe()[0])
                        : hubToLocalV.get(slot.hubId());
                if (srcV >= 0) {
                    outDeg[srcV] += localOuts;
                }
            }
        }
        int[] subAdjStart = new int[vCount + 1];
        for (int v = 0; v < vCount; v++) {
            subAdjStart[v + 1] = subAdjStart[v] + outDeg[v];
        }
        int[] subAdjTo = new int[subAdjStart[vCount]];
        int[] subAdjPos = Arrays.copyOf(subAdjStart, vCount);
        for (int i = 0; i < localHubList.size(); i++) {
            int hid = localHubList.getInt(i);
            int hv = localClasses.length + i;
            for (int mc : graph.poolHubOf(hid).memberClassIdsUnsafe()) {
                int lc = classToLocal.get(mc);
                if (lc >= 0) {
                    subAdjTo[subAdjPos[lc]++] = hv;
                }
            }
        }
        var erIt = aliveRecipes.iterator();
        while (erIt.hasNext()) {
            QuotientRecipe qr = graph.recipeOf(erIt.nextInt());
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                int srcV = hub.isSingleton()
                        ? classToLocal.get(hub.memberClassIdsUnsafe()[0])
                        : hubToLocalV.get(slot.hubId());
                if (srcV < 0) {
                    continue;
                }
                for (QuotientOutputSlot out : qr.outputs()) {
                    int dstC = classToLocal.get(out.classId());
                    if (dstC >= 0) {
                        subAdjTo[subAdjPos[srcV]++] = dstC;
                    }
                }
            }
        }

        TarjanResult subT = computeTarjanSccs(vCount, subAdjStart, subAdjTo);
        int[] subCount = new int[subT.sccCount];
        for (int i = 0; i < localClasses.length; i++) {
            subCount[subT.sccOf[i]]++;
        }
        @SuppressWarnings("unchecked")
        IntArrayList[] subClassBuckets = new IntArrayList[subT.sccCount];
        for (int i = 0; i < localClasses.length; i++) {
            int sc = subT.sccOf[i];
            if (subCount[sc] < 2) {
                continue;
            }
            if (subClassBuckets[sc] == null) {
                subClassBuckets[sc] = new IntArrayList(subCount[sc]);
            }
            subClassBuckets[sc].add(localClasses[i]);
        }

        // Single O(R) pass over aliveRecipes to partition closed recipes & hubs by sub-SCC
        // (eliminating the O(#subSccs * #aliveRecipes) quadratic loop & ~10 MB/analyze iterator churn!).
        int subSccCount = subT.sccCount;
        @SuppressWarnings("unchecked")
        IntArrayList[] subRecBuckets = new IntArrayList[subSccCount];
        @SuppressWarnings("unchecked")
        IntOpenHashSet[] subHubBuckets = new IntOpenHashSet[subSccCount];
        IntOpenHashSet candSccsScratch = new IntOpenHashSet(4);
        var rIt = aliveRecipes.iterator();
        while (rIt.hasNext()) {
            int rid = rIt.nextInt();
            QuotientRecipe qr = graph.recipeOf(rid);
            List<QuotientOutputSlot> qOuts = qr.outputs();
            if (qOuts.size() == 1) {
                int lc = classToLocal.get(qOuts.get(0).classId());
                if (lc < 0) {
                    continue;
                }
                int sc = subT.sccOf[lc];
                if (subCount[sc] < 2) {
                    continue;
                }
                if (allInputsHaveMemberInSubScc(graph, qr, classToLocal, subT.sccOf, sc)) {
                    recordClosedSubSccRecipe(graph, qr, rid, sc, subRecBuckets, subHubBuckets);
                }
                continue;
            }
            candSccsScratch.clear();
            for (int oi = 0; oi < qOuts.size(); oi++) {
                int lc = classToLocal.get(qOuts.get(oi).classId());
                if (lc >= 0) {
                    int sc = subT.sccOf[lc];
                    if (subCount[sc] >= 2) {
                        candSccsScratch.add(sc);
                    }
                }
            }
            if (candSccsScratch.isEmpty()) {
                continue;
            }
            var scIt = candSccsScratch.iterator();
            while (scIt.hasNext()) {
                int sc = scIt.nextInt();
                if (allInputsHaveMemberInSubScc(graph, qr, classToLocal, subT.sccOf, sc)) {
                    recordClosedSubSccRecipe(graph, qr, rid, sc, subRecBuckets, subHubBuckets);
                }
            }
        }

        List<ClosedSubScc> result = new ArrayList<>();
        for (int sc = 0; sc < subSccCount; sc++) {
            IntArrayList scClasses = subClassBuckets[sc];
            IntArrayList scRecipes = subRecBuckets[sc];
            if (scClasses == null || scClasses.size() < 2 || scRecipes == null || scRecipes.isEmpty()) {
                continue;
            }
            int[] cArr = scClasses.toIntArray();
            Arrays.sort(cArr);
            IntOpenHashSet scHubSet = subHubBuckets[sc];
            int[] hArr = scHubSet != null ? scHubSet.toIntArray() : new int[0];
            if (hArr.length > 1) {
                Arrays.sort(hArr);
            }
            int[] rArr = scRecipes.toIntArray();
            if (rArr.length > 1) {
                Arrays.sort(rArr);
            }
            result.add(new ClosedSubScc(cArr, hArr, rArr));
        }
        return result;
    }

    private static boolean allInputsHaveMemberInSubScc(
        QuotientGraph graph,
        QuotientRecipe qr,
        Int2IntOpenHashMap classToLocal,
        int[] sccOf,
        int targetSc
    ) {
        List<QuotientInputSlot> qIns = qr.inputs();
        for (int ii = 0; ii < qIns.size(); ii++) {
            int[] mems = graph.poolHubOf(qIns.get(ii).hubId()).memberClassIdsUnsafe();
            boolean any = false;
            for (int k = 0; k < mems.length; k++) {
                int lc = classToLocal.get(mems[k]);
                if (lc >= 0 && sccOf[lc] == targetSc) {
                    any = true;
                    break;
                }
            }
            if (!any) {
                return false;
            }
        }
        return true;
    }

    private static void recordClosedSubSccRecipe(
        QuotientGraph graph,
        QuotientRecipe qr,
        int rid,
        int sc,
        IntArrayList[] subRecBuckets,
        IntOpenHashSet[] subHubBuckets
    ) {
        if (subRecBuckets[sc] == null) {
            subRecBuckets[sc] = new IntArrayList(8);
        }
        subRecBuckets[sc].add(rid);
        List<QuotientInputSlot> qIns = qr.inputs();
        for (int ii = 0; ii < qIns.size(); ii++) {
            int hid = qIns.get(ii).hubId();
            if (graph.poolHubOf(hid).size() > 1) {
                if (subHubBuckets[sc] == null) {
                    subHubBuckets[sc] = new IntOpenHashSet(8);
                }
                subHubBuckets[sc].add(hid);
            }
        }
    }

    /**
     * Exact Lagrangian dual bounded-flow LP per closed SCC:
     * <pre>
     *   min   -sum_{i in C} y_i
     *   s.t.  sum_{r in C} (out_{r,i} - in_{r,i}) x_r - sum_{P ni i} normIn(i,P) t_{i,P} - y_i = 0   (i in C)
     *         sum_{i in P cap C} t_{i,P} - sum_{r in C} in_{r,P} x_r = 0                              (P in Hubs(C))
     *         0 <= x_r <= w_r,  y_i >= 0,  t_{i,P} >= 0
     * </pre>
     */
    private static SccSolveStats solveClosedSccDualFlow(
        QuotientGraph graph,
        ClosedSubScc sub,
        int parentSccId,
        boolean[] anomalyFlags,
        int[] activeProducerCount,
        List<AnomalyFinding> findings,
        List<MandatoryBreederScc> breederSccs
    ) {
        int nClasses = sub.classIds.length;
        int nHubs = sub.hubIds.length;
        int numRows = nClasses + nHubs;
        if (numRows > maxLpRowsDirect) {
            return new SccSolveStats(0, 1);
        }

        Int2IntOpenHashMap classToRow = new Int2IntOpenHashMap(nClasses * 2);
        classToRow.defaultReturnValue(-1);
        double[] classUnitScale = new double[nClasses];
        for (int i = 0; i < nClasses; i++) {
            int cid = sub.classIds[i];
            classToRow.put(cid, i);
            long canonMult = graph.latticeMultiplierOfResource(graph.classOf(cid).canonicalResourceId());
            classUnitScale[i] = (double) canonMult * graph.classOf(cid).unitDivisor();
        }
        Int2IntOpenHashMap hubToRow = new Int2IntOpenHashMap(Math.max(4, nHubs * 2));
        hubToRow.defaultReturnValue(-1);
        for (int i = 0; i < nHubs; i++) {
            hubToRow.put(sub.hubIds[i], nClasses + i);
        }

        int solves = 0;
        int fallbacks = 0;

        for (int round = 0; round < maxCutRoundsPerScc; round++) {
            IntArrayList activeRecs = new IntArrayList(sub.recipeIds.length);
            for (int rid : sub.recipeIds) {
                if (!anomalyFlags[rid]) {
                    activeRecs.add(rid);
                }
            }
            if (activeRecs.isEmpty()) {
                break;
            }

            // Build CSC matrix for the bounded-flow dual LP.
            IntArrayList colStarts = new IntArrayList(activeRecs.size() + nClasses * 2 + 16);
            IntArrayList rowIndices = new IntArrayList(activeRecs.size() * 4 + nClasses * 4);
            DoubleArrayList values = new DoubleArrayList(activeRecs.size() * 4 + nClasses * 4);
            DoubleArrayList costs = new DoubleArrayList(activeRecs.size() + nClasses * 2 + 16);
            DoubleArrayList upperBounds = new DoubleArrayList(activeRecs.size() + nClasses * 2 + 16);

            int[] recipeColIds = new int[activeRecs.size()];
            double[] recipeUpper = new double[activeRecs.size()];
            double[] recipeNetGain = new double[activeRecs.size()];
            boolean[] recipeSoleProtected = new boolean[activeRecs.size()];
            int recipeColCount = 0;

            int[] rowBuf = new int[16];
            double[] valBuf = new double[16];

            for (int ri = 0; ri < activeRecs.size(); ri++) {
                int rid = activeRecs.getInt(ri);
                QuotientRecipe qr = graph.recipeOf(rid);
                int cnt = 0;
                double sumInNorm = 0.0;
                double sumOutNorm = 0.0;

                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.isSingleton()) {
                        int cRow = classToRow.get(hub.memberClassIdsUnsafe()[0]);
                        if (cRow < 0) {
                            continue;
                        }
                        double normIn = ((double) slot.amount() * (double) hub.memberUnitAmountsUnsafe()[0]) / classUnitScale[cRow];
                        sumInNorm += normIn;
                        cnt = accumulateEntry(rowBuf, valBuf, cnt, cRow, -normIn);
                        if (cnt == rowBuf.length) {
                            rowBuf = Arrays.copyOf(rowBuf, rowBuf.length * 2);
                            valBuf = Arrays.copyOf(valBuf, valBuf.length * 2);
                        }
                    } else {
                        int hRow = hubToRow.get(slot.hubId());
                        if (hRow < 0) {
                            continue;
                        }
                        double amt = (double) slot.amount();
                        // Approximate normalized input via minimum member unit scale inside SCC for netGain diagnostic.
                        double minMemberNorm = Double.POSITIVE_INFINITY;
                        int[] mClasses = hub.memberClassIdsUnsafe();
                        long[] mUnits = hub.memberUnitAmountsUnsafe();
                        for (int k = 0; k < mClasses.length; k++) {
                            int mr = classToRow.get(mClasses[k]);
                            if (mr >= 0) {
                                double mn = (double) mUnits[k] / classUnitScale[mr];
                                if (mn < minMemberNorm) {
                                    minMemberNorm = mn;
                                }
                            }
                        }
                        if (Double.isFinite(minMemberNorm)) {
                            sumInNorm += amt * minMemberNorm;
                        }
                        cnt = accumulateEntry(rowBuf, valBuf, cnt, hRow, -amt);
                        if (cnt == rowBuf.length) {
                            rowBuf = Arrays.copyOf(rowBuf, rowBuf.length * 2);
                            valBuf = Arrays.copyOf(valBuf, valBuf.length * 2);
                        }
                    }
                }

                boolean soleProt = false;
                for (QuotientOutputSlot out : qr.outputs()) {
                    int cRow = classToRow.get(out.classId());
                    if (cRow >= 0) {
                        double normOut = out.expectedLatticeAmount() / classUnitScale[cRow];
                        sumOutNorm += normOut;
                        cnt = accumulateEntry(rowBuf, valBuf, cnt, cRow, normOut);
                        if (cnt == rowBuf.length) {
                            rowBuf = Arrays.copyOf(rowBuf, rowBuf.length * 2);
                            valBuf = Arrays.copyOf(valBuf, valBuf.length * 2);
                        }
                    }
                    if (activeProducerCount[out.classId()] <= 1) {
                        soleProt = true;
                    }
                }

                // Compact and sort row indices ascending for CSC invariant.
                int nz = 0;
                for (int k = 0; k < cnt; k++) {
                    if (Math.abs(valBuf[k]) > 1e-12) {
                        rowBuf[nz] = rowBuf[k];
                        valBuf[nz] = valBuf[k];
                        nz++;
                    }
                }
                if (nz == 0) {
                    continue;
                }
                sortByRow(rowBuf, valBuf, nz);

                double w = soleProt ? soleProducerWeight : weightForTier(qr.bestEvidenceTier());
                colStarts.add(rowIndices.size());
                for (int k = 0; k < nz; k++) {
                    rowIndices.add(rowBuf[k]);
                    values.add(valBuf[k]);
                }
                costs.add(0.0);
                upperBounds.add(w);
                recipeColIds[recipeColCount] = rid;
                recipeUpper[recipeColCount] = w;
                recipeNetGain[recipeColCount] = sumOutNorm - sumInNorm;
                recipeSoleProtected[recipeColCount] = soleProt;
                recipeColCount++;
            }

            if (recipeColCount == 0) {
                break;
            }

            // Hub routing columns: t_{c, P} consumes normMemberAmt from class row c and supplies +1 to hub row P.
            for (int hi = 0; hi < nHubs; hi++) {
                QuotientPoolHub hub = graph.poolHubOf(sub.hubIds[hi]);
                int hRow = nClasses + hi;
                int[] mClasses = hub.memberClassIdsUnsafe();
                long[] mUnits = hub.memberUnitAmountsUnsafe();
                for (int k = 0; k < mClasses.length; k++) {
                    int cRow = classToRow.get(mClasses[k]);
                    if (cRow < 0) {
                        continue;
                    }
                    double normConsume = (double) mUnits[k] / classUnitScale[cRow];
                    colStarts.add(rowIndices.size());
                    rowIndices.add(cRow);
                    values.add(-normConsume);
                    rowIndices.add(hRow);
                    values.add(1.0);
                    costs.add(0.0);
                    upperBounds.add(Double.POSITIVE_INFINITY);
                }
            }

            // Surplus extraction columns: y_i >= 0, -1 in row i, cost = -1.0 (maximize sum y_i).
            for (int i = 0; i < nClasses; i++) {
                colStarts.add(rowIndices.size());
                rowIndices.add(i);
                values.add(-1.0);
                costs.add(-1.0);
                upperBounds.add(Double.POSITIVE_INFINITY);
            }
            colStarts.add(rowIndices.size());

            SparseLpProblem lp = new SparseLpProblem(
                numRows,
                costs.size(),
                colStarts.toIntArray(),
                rowIndices.toIntArray(),
                values.toDoubleArray(),
                new double[numRows],
                costs.toDoubleArray(),
                upperBounds.toDoubleArray()
            );

            long now = System.nanoTime();
            WorkBudget budget = new WorkBudget(now, perSccBudgetNanos, perSccBudgetNanos * 2L, 25_000L);
            SolveResult res = RevisedSimplexSolver.solve(lp, null, budget);
            solves++;

            if (res.status() != Status.optimal) {
                fallbacks++;
                break;
            }
            double maxSurplus = -res.objective();
            if (maxSurplus <= surplusTol) {
                // Certified conservation-feasible: ZERO perpetual-motion amplification loops in this SCC!
                break;
            }

            // Identify saturated recipe columns (x_r >= w_r - satTol): exact minimum-weight feedback cut.
            double[] primal = res.primal();
            int bestVictimCol = -1;
            double minWeight = Double.POSITIVE_INFINITY;
            boolean bestExpanding = false;
            double bestGain = Double.NEGATIVE_INFINITY;
            IntArrayList minTierExpandingCols = new IntArrayList(4);

            for (int ci = 0; ci < recipeColCount; ci++) {
                if (recipeSoleProtected[ci]) {
                    continue;
                }
                double x = primal[ci];
                double w = recipeUpper[ci];
                if (x < w - satTol) {
                    continue;
                }
                boolean expanding = recipeNetGain[ci] > 1e-6;
                if (w < minWeight - 1e-6) {
                    minWeight = w;
                    minTierExpandingCols.clear();
                    if (expanding) {
                        minTierExpandingCols.add(ci);
                    }
                    bestVictimCol = ci;
                    bestExpanding = expanding;
                    bestGain = recipeNetGain[ci];
                } else if (Math.abs(w - minWeight) <= 1e-6) {
                    if (expanding) {
                        minTierExpandingCols.add(ci);
                    }
                    if ((expanding && !bestExpanding)
                            || (expanding == bestExpanding && recipeNetGain[ci] > bestGain + 1e-9)) {
                        bestVictimCol = ci;
                        bestExpanding = expanding;
                        bestGain = recipeNetGain[ci];
                    }
                }
            }

            if (bestVictimCol < 0) {
                // Every saturated edge is sole-producer-protected -> legitimate mandatory working-capital breeder SCC!
                breederSccs.add(new MandatoryBreederScc(parentSccId, sub.classIds, activeRecs.toIntArray(), maxSurplus));
                break;
            }

            // Cut minimum-weight expanding saturated edges (or single best minimum-weight edge if none expands).
            if (!minTierExpandingCols.isEmpty()) {
                for (int i = 0; i < minTierExpandingCols.size(); i++) {
                    int ci = minTierExpandingCols.getInt(i);
                    int rid = recipeColIds[ci];
                    if (!anomalyFlags[rid] && !isSoleProtectedNow(graph.recipeOf(rid), activeProducerCount)) {
                        markAnomaly(graph, rid, parentSccId, nClasses, maxSurplus, recipeNetGain[ci], anomalyFlags, activeProducerCount, findings);
                    }
                }
            } else {
                int rid = recipeColIds[bestVictimCol];
                markAnomaly(graph, rid, parentSccId, nClasses, maxSurplus, recipeNetGain[bestVictimCol], anomalyFlags, activeProducerCount, findings);
            }
        }
        return new SccSolveStats(solves, fallbacks);
    }

    private record SisoEdge(int rid, int from, int to, double ratio, int tierRank) {}

    /**
     * Fast O(E) SISO log-gain cycle peeler invoked only when a single closed SCC exceeds {@link #maxLpRowsDirect}
     * rows, shrinking massive stonecutting/chiseling cliques before exact LP certification.
     */
    private static int peelFastSisoAmplifyingCycles(
        QuotientGraph graph,
        ClosedSubScc sub,
        int parentSccId,
        boolean[] anomalyFlags,
        int[] activeProducerCount,
        List<AnomalyFinding> findings
    ) {
        IntOpenHashSet subSet = new IntOpenHashSet(sub.classIds.length * 2);
        for (int cid : sub.classIds) {
            subSet.add(cid);
        }
        Map<Integer, List<SisoEdge>> bySrc = new LinkedHashMap<>();
        List<SisoEdge> allEdges = new ArrayList<>();
        for (int rid : sub.recipeIds) {
            if (anomalyFlags[rid]) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            if (qr.inputs().size() != 1 || qr.outputs().size() != 1) {
                continue;
            }
            QuotientInputSlot in = qr.inputs().get(0);
            QuotientOutputSlot out = qr.outputs().get(0);
            QuotientPoolHub hub = graph.poolHubOf(in.hubId());
            if (!hub.isSingleton() || !out.isDeterministic()) {
                continue;
            }
            int from = hub.memberClassIdsUnsafe()[0];
            int to = out.classId();
            if (from == to || !subSet.contains(from) || !subSet.contains(to)) {
                continue;
            }
            double inScale = (double) graph.latticeMultiplierOfResource(graph.classOf(from).canonicalResourceId())
                    * graph.classOf(from).unitDivisor();
            double outScale = (double) graph.latticeMultiplierOfResource(graph.classOf(to).canonicalResourceId())
                    * graph.classOf(to).unitDivisor();
            double inNorm = ((double) in.amount() * (double) hub.memberUnitAmountsUnsafe()[0]) / inScale;
            double outNorm = out.expectedLatticeAmount() / outScale;
            if (inNorm <= 0.0 || outNorm <= 0.0) {
                continue;
            }
            int tRank = qr.bestEvidenceTier() == RecipeEvidenceTier.tierA
                    ? 3
                    : (qr.bestEvidenceTier() == RecipeEvidenceTier.tierB ? 2 : 1);
            SisoEdge e = new SisoEdge(rid, from, to, outNorm / inNorm, tRank);
            allEdges.add(e);
            bySrc.computeIfAbsent(from, k -> new ArrayList<>(2)).add(e);
        }

        int cutCount = 0;
        for (SisoEdge fwd : allEdges) {
            if (anomalyFlags[fwd.rid]) {
                continue;
            }
            List<SisoEdge> revList = bySrc.get(fwd.to);
            if (revList == null) {
                continue;
            }
            for (SisoEdge rev : revList) {
                if (rev.to != fwd.from || anomalyFlags[rev.rid]) {
                    continue;
                }
                double gain = fwd.ratio * rev.ratio;
                if (gain > 1.0 + 1e-6) {
                    SisoEdge victim = chooseSisoVictim(fwd, rev, graph, activeProducerCount);
                    if (victim != null && !anomalyFlags[victim.rid]) {
                        markAnomaly(
                            graph,
                            victim.rid,
                            parentSccId,
                            sub.classIds.length,
                            gain - 1.0,
                            victim.ratio - 1.0,
                            anomalyFlags,
                            activeProducerCount,
                            findings
                        );
                        cutCount++;
                    }
                }
            }
        }
        return cutCount;
    }

    private static @Nullable SisoEdge chooseSisoVictim(
        SisoEdge a,
        SisoEdge b,
        QuotientGraph graph,
        int[] activeProducerCount
    ) {
        boolean aProt = isSoleProtectedNow(graph.recipeOf(a.rid), activeProducerCount);
        boolean bProt = isSoleProtectedNow(graph.recipeOf(b.rid), activeProducerCount);
        if (aProt && bProt) {
            return null;
        }
        if (aProt) {
            return b;
        }
        if (bProt) {
            return a;
        }
        if (a.tierRank != b.tierRank) {
            return a.tierRank < b.tierRank ? a : b;
        }
        return a.ratio >= b.ratio ? a : b;
    }

    private static boolean isSoleProtectedNow(QuotientRecipe qr, int[] activeProducerCount) {
        for (QuotientOutputSlot out : qr.outputs()) {
            if (activeProducerCount[out.classId()] <= 1) {
                return true;
            }
        }
        return false;
    }

    private static void markAnomaly(
        QuotientGraph graph,
        int rid,
        int sccId,
        int sccClassCount,
        double surplus,
        double netGain,
        boolean[] anomalyFlags,
        int[] activeProducerCount,
        List<AnomalyFinding> findings
    ) {
        anomalyFlags[rid] = true;
        for (QuotientOutputSlot out : graph.recipeOf(rid).outputs()) {
            activeProducerCount[out.classId()] = Math.max(0, activeProducerCount[out.classId()] - 1);
        }
        findings.add(new AnomalyFinding(rid, sccId, sccClassCount, surplus, netGain, "farkas_dual_feedback_cut"));
    }

    private static double weightForTier(RecipeEvidenceTier tier) {
        return switch (tier) {
            case tierA -> tierAWeight;
            case tierB -> tierBWeight;
            case tierC -> tierCWeight;
        };
    }

    private static int accumulateEntry(int[] rows, double[] vals, int count, int targetRow, double delta) {
        for (int i = 0; i < count; i++) {
            if (rows[i] == targetRow) {
                vals[i] += delta;
                return count;
            }
        }
        rows[count] = targetRow;
        vals[count] = delta;
        return count + 1;
    }

    private static void sortByRow(int[] rows, double[] vals, int nz) {
        for (int i = 1; i < nz; i++) {
            int rk = rows[i];
            double vk = vals[i];
            int j = i - 1;
            while (j >= 0 && rows[j] > rk) {
                rows[j + 1] = rows[j];
                vals[j + 1] = vals[j];
                j--;
            }
            rows[j + 1] = rk;
            vals[j + 1] = vk;
        }
    }

    private record TarjanResult(int sccCount, int[] sccOf) {}

    /** Iterative zero-recursion Tarjan SCC algorithm on flat CSR {@code 0..vCount-1}. */
    private static TarjanResult computeTarjanSccs(int vCount, int[] adjStart, int[] adjTo) {
        int[] index = new int[vCount];
        Arrays.fill(index, -1);
        int[] low = new int[vCount];
        boolean[] onStack = new boolean[vCount];
        int[] stack = new int[vCount];
        int sTop = 0;
        int nextIdx = 0;

        int[] sccOf = new int[vCount];
        Arrays.fill(sccOf, -1);
        int sccCount = 0;

        int[] dfsNode = new int[vCount];
        int[] dfsEdge = new int[vCount];

        for (int start = 0; start < vCount; start++) {
            if (index[start] >= 0) {
                continue;
            }
            int dTop = 0;
            dfsNode[0] = start;
            dfsEdge[0] = adjStart[start];
            index[start] = nextIdx;
            low[start] = nextIdx;
            nextIdx++;
            stack[sTop++] = start;
            onStack[start] = true;

            while (dTop >= 0) {
                int u = dfsNode[dTop];
                int ei = dfsEdge[dTop];
                int end = adjStart[u + 1];
                if (ei < end) {
                    dfsEdge[dTop] = ei + 1;
                    int w = adjTo[ei];
                    if (index[w] < 0) {
                        index[w] = nextIdx;
                        low[w] = nextIdx;
                        nextIdx++;
                        stack[sTop++] = w;
                        onStack[w] = true;
                        dTop++;
                        dfsNode[dTop] = w;
                        dfsEdge[dTop] = adjStart[w];
                    } else if (onStack[w] && index[w] < low[u]) {
                        low[u] = index[w];
                    }
                } else {
                    if (low[u] == index[u]) {
                        int sid = sccCount++;
                        while (true) {
                            int w = stack[--sTop];
                            onStack[w] = false;
                            sccOf[w] = sid;
                            if (w == u) {
                                break;
                            }
                        }
                    }
                    dTop--;
                    if (dTop >= 0) {
                        int p = dfsNode[dTop];
                        if (low[u] < low[p]) {
                            low[p] = low[u];
                        }
                    }
                }
            }
        }
        return new TarjanResult(sccCount, sccOf);
    }
}
