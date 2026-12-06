package dev.vfyjxf.cirrus.production.algebra;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientInputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientOutputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Zero-hardcode information-theoretic wormhole / hidden-infrastructure detector.
 *
 * <p>Evaluates BOTH every recipe system {@code S} and every non-ubiquitous mod-namespace cut
 * {@code E_N} (catching essence/prediction/transmutation cuts embedded inside crafting tables),
 * tracing internal edges backward to the external root boundary {@code partial_in(W)} and
 * flagging {@link RecipeRegime#wormholeInfrastructure} iff all four objective criteria hold:
 * <ol>
 *     <li><b>Root-adjusted entropy gain:</b> {@code H(ns(out_ext)) - H(ns(partial_in)) >= 1.2 bits}</li>
 *     <li><b>Namespace decoupling:</b> {@code NMI(ns(partial_in); ns(out_ext)) < 0.25}</li>
 *     <li><b>Root collapse or fan-out:</b> {@code collapsedRootRatio >= 0.50} OR
 *         {@code |out_ext| / max(1, |partial_in|) >= 4.0}</li>
 *     <li><b>Bypass redundancy:</b> {@code >= 60%} of external output classes have an independent
 *         root or non-{@code W} non-salvage producer across {@code >= 4} distinct external namespaces.</li>
 * </ol>
 */
public final class WormholeSystemDetector {

    public static final int minExternalOutputs = 12;
    public static final int minExternalOutputNamespaces = 4;
    public static final double minRootEntropyGainBits = 1.2;
    public static final double maxRootBoundaryEntropyBits = 0.50;
    public static final double maxNamespaceNmi = 0.25;
    public static final double minCollapsedRootRatio = 0.50;
    public static final double minOutputToBoundaryFanOut = 4.0;
    public static final double minBypassRedundancyRatio = 0.60;
    private static final double ubiquitousNamespaceShareThreshold = 0.20;
    private static final int maxBackwardRootTraceDepth = 4;

    public enum CandidateKind {
        recipeSystem,
        modNamespaceCut
    }

    public record CandidateMetrics(
        CandidateKind kind,
        String identifier,
        int recipeCount,
        int externalOutputClassCount,
        int externalOutputNamespaceCount,
        int boundaryInputClassCount,
        double outputNamespaceEntropy,
        double rootBoundaryEntropy,
        double rootEntropyGain,
        double namespaceNmi,
        double collapsedRootRatio,
        double fanOutRatio,
        double bypassRedundancyRatio,
        boolean detectedWormhole,
        List<ComponentStackKey> sampleExternalOutputs
    ) {}

    public record Result(
        boolean[] wormholeRecipeFlags,
        List<CandidateMetrics> detectedWormholes,
        List<CandidateMetrics> allEvaluatedCandidates,
        long elapsedMicros
    ) {
        public boolean isWormholeRecipe(int quotientRecipeId) {
            return wormholeRecipeFlags[quotientRecipeId];
        }
    }

    public Result detect(
        QuotientGraph graph,
        CreationValueAnalyzer.Result valueResult,
        ConservationAnomalyAnalyzer.Result anomalyResult
    ) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(valueResult, "valueResult");
        Objects.requireNonNull(anomalyResult, "anomalyResult");
        long t0 = System.nanoTime();

        RecipeUniverse universe = graph.universe();
        int classCount = graph.classCount();
        int recipeCount = graph.recipeCount();
        List<QuotientRecipe> recipes = graph.recipes();

        // Precompute canonical mod namespace per quotient class.
        String[] classNamespace = new String[classCount];
        for (int cid = 0; cid < classCount; cid++) {
            ComponentStackKey key = universe.resourceOf(graph.classOf(cid).canonicalResourceId());
            classNamespace[cid] = key.location() != null ? key.location().getNamespace() : "unknown";
        }

        // Collect active non-salvage, non-anomaly recipes (including generators).
        boolean[] eligible = new boolean[recipeCount];
        int totalEligibleRecipes = 0;
        Map<Namespace, IntArrayList> recipesBySystem = new LinkedHashMap<>();
        Object2IntOpenHashMap<String> externalConsumerRecipeCountByNs = new Object2IntOpenHashMap<>();

        Set<Namespace> branchSystemsScratch = new LinkedHashSet<>(4);
        Set<String> consumedNsScratch = new LinkedHashSet<>(8);
        Set<String> producedNsScratch = new LinkedHashSet<>(4);
        for (int rid = 0; rid < recipeCount; rid++) {
            QuotientRecipe qr = recipes.get(rid);
            RecipeOriginKind ok = qr.originKind();
            if (ok != RecipeOriginKind.standard
                    && ok != RecipeOriginKind.zeroInputGenerator
                    && ok != RecipeOriginKind.catalystOnlyGenerator) {
                continue;
            }
            // Exclude thermodynamic anomalies from wormhole detection, but KEEP provisional salvage
            // recipes visible: essence/prediction wormholes (e.g. seed -> essence -> ingot) can look
            // artificially expensive in Knuth creation cost when reusable seeds are modeled as consumed.
            if (anomalyResult.isAnomaly(rid)) {
                continue;
            }
            eligible[rid] = true;
            totalEligibleRecipes++;

            // Register under each distinct branch system.
            var branches = qr.branches();
            if (branches.size() == 1) {
                Namespace sys = branches.get(0).systemId();
                recipesBySystem.computeIfAbsent(sys, k -> new IntArrayList(8)).add(rid);
            } else {
                branchSystemsScratch.clear();
                for (int bi = 0; bi < branches.size(); bi++) {
                    branchSystemsScratch.add(branches.get(bi).systemId());
                }
                for (Namespace sys : branchSystemsScratch) {
                    recipesBySystem.computeIfAbsent(sys, k -> new IntArrayList(8)).add(rid);
                }
            }

            // Measure namespace ubiquity (fraction of recipes outside ns that consume items from ns).
            consumedNsScratch.clear();
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                if (hub.size() <= 4) {
                    for (int mc : hub.memberClassIdsUnsafe()) {
                        consumedNsScratch.add(classNamespace[mc]);
                    }
                }
            }
            if (!consumedNsScratch.isEmpty()) {
                var qOuts = qr.outputs();
                if (qOuts.size() == 1) {
                    String prodNs = classNamespace[qOuts.get(0).classId()];
                    for (String ns : consumedNsScratch) {
                        if (!prodNs.equals(ns)) {
                            externalConsumerRecipeCountByNs.addTo(ns, 1);
                        }
                    }
                } else {
                    producedNsScratch.clear();
                    for (int oi = 0; oi < qOuts.size(); oi++) {
                        producedNsScratch.add(classNamespace[qOuts.get(oi).classId()]);
                    }
                    for (String ns : consumedNsScratch) {
                        if (!producedNsScratch.contains(ns)) {
                            externalConsumerRecipeCountByNs.addTo(ns, 1);
                        }
                    }
                }
            }
        }

        // Precompute exact conserved reversible SISO pairs (e.g. span-capped 5x <-> 6x compressed blocks)
        // so pure reversible compression/decompression is never mistaken for a mod-namespace wormhole.
        boolean[] reversibleCompressionRecipe = detectConservedReversibleSisoRecipes(graph, eligible);

        // Build non-ubiquitous mod-namespace cuts E_N:
        // standard/generator recipes where all consumed input slots have a singleton/same-namespace input in N
        // and at least one output belongs to an external namespace != N.
        Map<String, IntArrayList> recipesByNamespaceCut = new LinkedHashMap<>();
        int ubiquityCutoff = Math.max(100, (int) Math.round(totalEligibleRecipes * ubiquitousNamespaceShareThreshold));

        for (int rid = 0; rid < recipeCount; rid++) {
            if (!eligible[rid] || reversibleCompressionRecipe[rid]) {
                continue;
            }
            QuotientRecipe qr = recipes.get(rid);
            if (qr.inputs().isEmpty()) {
                continue;
            }
            String commonInNs = null;
            boolean uniformSingleNs = true;
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                if (hub.size() == 0) {
                    uniformSingleNs = false;
                    break;
                }
                String slotNs = classNamespace[hub.memberClassIdsUnsafe()[0]];
                for (int k = 1; k < hub.size(); k++) {
                    if (!slotNs.equals(classNamespace[hub.memberClassIdsUnsafe()[k]])) {
                        slotNs = null;
                        break;
                    }
                }
                if (slotNs == null) {
                    uniformSingleNs = false;
                    break;
                }
                if (commonInNs == null) {
                    commonInNs = slotNs;
                } else if (!commonInNs.equals(slotNs)) {
                    uniformSingleNs = false;
                    break;
                }
            }
            if (!uniformSingleNs || commonInNs == null) {
                continue;
            }
            if (externalConsumerRecipeCountByNs.getInt(commonInNs) >= ubiquityCutoff) {
                continue;
            }
            boolean hasExternalOut = false;
            for (QuotientOutputSlot out : qr.outputs()) {
                if (!commonInNs.equals(classNamespace[out.classId()])) {
                    hasExternalOut = true;
                    break;
                }
            }
            if (hasExternalOut) {
                recipesByNamespaceCut.computeIfAbsent(commonInNs, k -> new IntArrayList(8)).add(rid);
            }
        }

        boolean[] wormholeFlags = new boolean[recipeCount];
        List<CandidateMetrics> allEvaluated = new ArrayList<>();
        List<CandidateMetrics> detected = new ArrayList<>();

        // 1. Evaluate every recipe system S.
        for (Map.Entry<Namespace, IntArrayList> entry : recipesBySystem.entrySet()) {
            Namespace sys = entry.getKey();
            IntArrayList recIds = entry.getValue();
            if (recIds.size() < minExternalOutputs) {
                continue;
            }
            CandidateMetrics m = evaluateCandidate(
                CandidateKind.recipeSystem,
                sys.toString(),
                effectiveOwnerNamespace(sys),
                recIds,
                graph,
                classNamespace,
                eligible,
                valueResult
            );
            if (m != null) {
                allEvaluated.add(m);
                if (m.detectedWormhole()) {
                    detected.add(m);
                    for (int i = 0; i < recIds.size(); i++) {
                        wormholeFlags[recIds.getInt(i)] = true;
                    }
                }
            }
        }

        // 2. Evaluate every non-ubiquitous mod-namespace cut E_N.
        for (Map.Entry<String, IntArrayList> entry : recipesByNamespaceCut.entrySet()) {
            String ns = entry.getKey();
            IntArrayList recIds = entry.getValue();
            if (recIds.size() < minExternalOutputs) {
                continue;
            }
            CandidateMetrics m = evaluateCandidate(
                CandidateKind.modNamespaceCut,
                "ns:" + ns,
                ns,
                recIds,
                graph,
                classNamespace,
                eligible,
                valueResult
            );
            if (m != null) {
                allEvaluated.add(m);
                if (m.detectedWormhole()) {
                    detected.add(m);
                    for (int i = 0; i < recIds.size(); i++) {
                        wormholeFlags[recIds.getInt(i)] = true;
                    }
                }
            }
        }

        Comparator<CandidateMetrics> rankOrder = Comparator
                .<CandidateMetrics, Boolean>comparing(CandidateMetrics::detectedWormhole).reversed()
                .thenComparing(Comparator.comparingDouble(CandidateMetrics::rootEntropyGain).reversed())
                .thenComparing(Comparator.comparingInt(CandidateMetrics::externalOutputClassCount).reversed())
                .thenComparing(CandidateMetrics::identifier);
        allEvaluated.sort(rankOrder);
        detected.sort(rankOrder);

        long elapsedMicros = (System.nanoTime() - t0) / 1_000L;
        return new Result(
            wormholeFlags,
            Collections.unmodifiableList(detected),
            Collections.unmodifiableList(allEvaluated),
            elapsedMicros
        );
    }

    private static @Nullable CandidateMetrics evaluateCandidate(
        CandidateKind kind,
        String id,
        String ownerNamespace,
        IntArrayList candidateRecipes,
        QuotientGraph graph,
        String[] classNamespace,
        boolean[] eligible,
        CreationValueAnalyzer.Result valueResult
    ) {
        IntOpenHashSet candidateRecipeSet = new IntOpenHashSet(candidateRecipes.size() * 2);
        for (int i = 0; i < candidateRecipes.size(); i++) {
            candidateRecipeSet.add(candidateRecipes.getInt(i));
        }

        // Collect external output classes and their namespace distribution.
        IntOpenHashSet externalOutClasses = new IntOpenHashSet(candidateRecipes.size() * 2);
        Object2IntOpenHashMap<String> outNsCounts = new Object2IntOpenHashMap<>();
        int totalOutSamples = 0;

        // Track root-traced boundary inputs per recipe for entropy, NMI, collapse, and fan-out.
        // Each evaluated recipe contributes total probability mass 1.0 split uniformly across its
        // boundary namespaces so a recipe with 8 external producers never outweighs 8 collapsed recipes.
        IntOpenHashSet distinctBoundaryInputClasses = new IntOpenHashSet(64);
        Object2DoubleOpenHashMap<String> boundaryNsMass = new Object2DoubleOpenHashMap<>();
        double totalBoundaryMass = 0.0;
        int collapsedRecipes = 0;
        int evaluatedRecipes = 0;

        Map<String, Object2DoubleOpenHashMap<String>> jointNsMass = new HashMap<>();
        double totalJointMass = 0.0;

        // Memoized backward root trace for classes owned by ownerNamespace (avoids repeated BFS!).
        Int2ObjectOpenHashMap<RootTraceOutcome> rootTraceCache = new Int2ObjectOpenHashMap<>(64);
        IntOpenHashSet traceVisited = new IntOpenHashSet(32);
        IntOpenHashSet traceExtRoots = new IntOpenHashSet(16);
        IntArrayList traceQNodes = new IntArrayList(32);
        IntArrayList traceQDepths = new IntArrayList(32);

        IntArrayList recExtOuts = new IntArrayList(4);
        IntOpenHashSet recipeBoundaryClasses = new IntOpenHashSet(8);
        Set<String> recipeBoundaryNs = new LinkedHashSet<>(8);
        IntOpenHashSet recExtOutSet = new IntOpenHashSet(8);
        IntArrayList nonSelfRoots = new IntArrayList(8);

        for (int i = 0; i < candidateRecipes.size(); i++) {
            int rid = candidateRecipes.getInt(i);
            QuotientRecipe qr = graph.recipeOf(rid);

            recExtOuts.clear();
            for (QuotientOutputSlot out : qr.outputs()) {
                int oc = out.classId();
                boolean isExt = kind == CandidateKind.recipeSystem || !ownerNamespace.equals(classNamespace[oc]);
                if (isExt) {
                    recExtOuts.add(oc);
                    // Count each distinct external output class once so 150 composting recipes yielding
                    // a single compost item never distort namespace entropy.
                    if (externalOutClasses.add(oc)) {
                        outNsCounts.addTo(classNamespace[oc], 1);
                        totalOutSamples++;
                    }
                }
            }
            if (recExtOuts.isEmpty()) {
                continue;
            }
            evaluatedRecipes++;

            if (qr.inputs().isEmpty()) {
                collapsedRecipes++;
                boundaryNsMass.addTo("<zero_input>", 1.0);
                totalBoundaryMass += 1.0;
                double outWeight = 1.0 / (double) recExtOuts.size();
                for (int oi = 0; oi < recExtOuts.size(); oi++) {
                    String oNs = classNamespace[recExtOuts.getInt(oi)];
                    jointNsMass.computeIfAbsent("<zero_input>", k -> new Object2DoubleOpenHashMap<>())
                            .addTo(oNs, outWeight);
                    totalJointMass += outWeight;
                }
                continue;
            }

            boolean recipeCollapsed = true;
            recipeBoundaryClasses.clear();
            recipeBoundaryNs.clear();
            recExtOutSet.clear();
            for (int oi = 0; oi < recExtOuts.size(); oi++) {
                recExtOutSet.add(recExtOuts.getInt(oi));
            }

            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                if (hub.size() == 0) {
                    continue;
                }
                // Pick representative member (first member in ownerNamespace if present, else index 0).
                int repClass = hub.memberClassIdsUnsafe()[0];
                for (int mc : hub.memberClassIdsUnsafe()) {
                    if (ownerNamespace.equals(classNamespace[mc])) {
                        repClass = mc;
                        break;
                    }
                }
                // Zero-allocation fast path when repClass is already outside ownerNamespace!
                if (!ownerNamespace.equals(classNamespace[repClass])) {
                    if (!recExtOutSet.contains(repClass)) {
                        recipeCollapsed = false;
                    }
                    recipeBoundaryClasses.add(repClass);
                    recipeBoundaryNs.add(classNamespace[repClass]);
                    continue;
                }
                RootTraceOutcome traced = traceToExternalRootBoundary(
                    repClass,
                    ownerNamespace,
                    graph,
                    classNamespace,
                    eligible,
                    rootTraceCache,
                    traceVisited,
                    traceExtRoots,
                    traceQNodes,
                    traceQDepths
                );
                // Any backward trace that loops back to this recipe's OWN output class (e.g.
                // ingot -> seed -> essence -> ingot) is a cyclic seed-replicator, NOT an external feedstock.
                nonSelfRoots.clear();
                for (int rootClass : traced.externalRoots) {
                    if (!recExtOutSet.contains(rootClass)) {
                        nonSelfRoots.add(rootClass);
                    }
                }
                if (!traced.collapsed && !nonSelfRoots.isEmpty()) {
                    recipeCollapsed = false;
                    for (int ri = 0; ri < nonSelfRoots.size(); ri++) {
                        int rootClass = nonSelfRoots.getInt(ri);
                        recipeBoundaryClasses.add(rootClass);
                        recipeBoundaryNs.add(classNamespace[rootClass]);
                    }
                } else {
                    recipeBoundaryClasses.add(repClass);
                    recipeBoundaryNs.add(classNamespace[repClass]);
                }
            }

            if (recipeCollapsed) {
                collapsedRecipes++;
            }
            var bcIt = recipeBoundaryClasses.iterator();
            while (bcIt.hasNext()) {
                distinctBoundaryInputClasses.add(bcIt.nextInt());
            }
            if (!recipeBoundaryNs.isEmpty()) {
                double inWeight = 1.0 / (double) recipeBoundaryNs.size();
                double pairWeight = inWeight / (double) recExtOuts.size();
                for (String bNs : recipeBoundaryNs) {
                    boundaryNsMass.addTo(bNs, inWeight);
                    totalBoundaryMass += inWeight;
                    Object2DoubleOpenHashMap<String> row = jointNsMass.computeIfAbsent(
                        bNs, k -> new Object2DoubleOpenHashMap<>()
                    );
                    for (int oi = 0; oi < recExtOuts.size(); oi++) {
                        String oNs = classNamespace[recExtOuts.getInt(oi)];
                        row.addTo(oNs, pairWeight);
                        totalJointMass += pairWeight;
                    }
                }
            }
        }

        int extOutCount = externalOutClasses.size();
        int extOutNsCount = outNsCounts.size();
        if (extOutCount < minExternalOutputs || extOutNsCount < minExternalOutputNamespaces || evaluatedRecipes == 0) {
            return null;
        }

        double hOut = shannonEntropy(outNsCounts, totalOutSamples);
        double hIn = shannonEntropyDouble(boundaryNsMass, totalBoundaryMass);
        double deltaH = hOut - hIn;
        double nmi = normalizedMutualInformation(jointNsMass, totalJointMass);
        double collapsedRatio = (double) collapsedRecipes / (double) evaluatedRecipes;
        double fanOut = (double) extOutCount / (double) Math.max(1, distinctBoundaryInputClasses.size());

        // Criterion 4: Bypass redundancy — fraction of external output classes that ALREADY have an
        // independent non-W eligible producer OR are a natural/world root.
        int bypassedCount = 0;
        List<ComponentStackKey> sampleOuts = new ArrayList<>(6);
        var outIt = externalOutClasses.iterator();
        while (outIt.hasNext()) {
            int oc = outIt.nextInt();
            if (sampleOuts.size() < 6) {
                sampleOuts.add(graph.universe().resourceOf(graph.classOf(oc).canonicalResourceId()));
            }
            if (valueResult.isRootClass(oc)) {
                bypassedCount++;
                continue;
            }
            boolean hasAlt = false;
            for (int prodRid : graph.producersOfClass(oc)) {
                if (eligible[prodRid] && !candidateRecipeSet.contains(prodRid)) {
                    // For namespace cuts, also ensure the alternative doesn't belong to the same ownerNamespace system.
                    if (kind == CandidateKind.modNamespaceCut
                            && ownerNamespace.equals(graph.recipeOf(prodRid).primarySystemId().root())) {
                        continue;
                    }
                    hasAlt = true;
                    break;
                }
            }
            if (hasAlt) {
                bypassedCount++;
            }
        }
        double bypassRatio = (double) bypassedCount / (double) extOutCount;

        boolean detected = deltaH >= minRootEntropyGainBits
                && hIn <= maxRootBoundaryEntropyBits
                && nmi < maxNamespaceNmi
                && (collapsedRatio >= minCollapsedRootRatio || fanOut >= minOutputToBoundaryFanOut)
                && bypassRatio >= minBypassRedundancyRatio;

        return new CandidateMetrics(
            kind,
            id,
            candidateRecipes.size(),
            extOutCount,
            extOutNsCount,
            distinctBoundaryInputClasses.size(),
            hOut,
            hIn,
            deltaH,
            nmi,
            collapsedRatio,
            fanOut,
            bypassRatio,
            detected,
            List.copyOf(sampleOuts)
        );
    }

    private static final int[] emptyIntArray = new int[0];
    private static final RootTraceOutcome collapsedOutcome = new RootTraceOutcome(true, emptyIntArray);

    private record RootTraceOutcome(boolean collapsed, int[] externalRoots) {}

    /**
     * Traces an internal intermediate owned by {@code ownerNamespace} backward up to
     * {@link #maxBackwardRootTraceDepth} hops to find its true external input boundary.
     *
     * <p>Prevents false positives on multi-stage ore processing chains (e.g. washer -> fermenter -> sieve)
     * whose intermediate items live in one mod namespace while their true upstream inputs span dozens of ores.
     */
    private static RootTraceOutcome traceToExternalRootBoundary(
        int startClass,
        String ownerNamespace,
        QuotientGraph graph,
        String[] classNamespace,
        boolean[] eligible,
        Int2ObjectOpenHashMap<RootTraceOutcome> cache,
        IntOpenHashSet visited,
        IntOpenHashSet externalRoots,
        IntArrayList qNodes,
        IntArrayList qDepths
    ) {
        RootTraceOutcome cached = cache.get(startClass);
        if (cached != null) {
            return cached;
        }

        visited.clear();
        externalRoots.clear();
        qNodes.clear();
        qDepths.clear();
        visited.add(startClass);
        qNodes.add(startClass);
        qDepths.add(0);
        int qHead = 0;

        while (qHead < qNodes.size() && externalRoots.size() < 8) {
            int cid = qNodes.getInt(qHead);
            int depth = qDepths.getInt(qHead);
            qHead++;
            if (depth >= maxBackwardRootTraceDepth) {
                continue;
            }
            int[] prods = graph.producersOfClass(cid);
            // If cid already has a linear (<=2 input) producer owned by ownerNamespace whose inputs
            // all stay inside ownerNamespace (e.g. an ecosystem's own seed->essence reprocessor),
            // follow only those pure-internal producers so unrelated cross-mod compat machines
            // (e.g. cloche/botanypots adding water/farmland) do not pollute the ecosystem's boundary.
            boolean hasPureInternalOwnerProd = false;
            for (int rid : prods) {
                if (!eligible[rid]) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                if (qr.inputs().size() > 2 || !ownerNamespace.equals(effectiveOwnerNamespace(qr.primarySystemId()))) {
                    continue;
                }
                if (allInputsInNamespace(qr, ownerNamespace, graph, classNamespace)) {
                    hasPureInternalOwnerProd = true;
                    break;
                }
            }
            // Inspect up to 6 producers to stay O(1) per node.
            int checked = 0;
            for (int rid : prods) {
                if (!eligible[rid]) {
                    continue;
                }
                QuotientRecipe qr = graph.recipeOf(rid);
                // Multi-input (>=3) assembly recipes (e.g. seed crafting / machine assembly) are
                // structural build boundaries, not linear intermediate processing stages.
                if (qr.inputs().size() > 2) {
                    continue;
                }
                if (hasPureInternalOwnerProd
                        && (!ownerNamespace.equals(effectiveOwnerNamespace(qr.primarySystemId()))
                                || !allInputsInNamespace(qr, ownerNamespace, graph, classNamespace))) {
                    continue;
                }
                checked++;
                for (QuotientInputSlot slot : qr.inputs()) {
                    QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                    if (hub.size() == 0 || hub.size() > 16) {
                        continue;
                    }
                    for (int mc : hub.memberClassIdsUnsafe()) {
                        if (!ownerNamespace.equals(classNamespace[mc])) {
                            externalRoots.add(mc);
                        } else if (visited.add(mc)) {
                            qNodes.add(mc);
                            qDepths.add(depth + 1);
                        }
                    }
                }
                if (checked >= 6) {
                    break;
                }
            }
        }

        RootTraceOutcome outcome = externalRoots.isEmpty()
                ? collapsedOutcome
                : new RootTraceOutcome(false, externalRoots.toIntArray());
        cache.put(startClass, outcome);
        return outcome;
    }

    private static boolean allInputsInNamespace(
        QuotientRecipe qr,
        String ownerNamespace,
        QuotientGraph graph,
        String[] classNamespace
    ) {
        if (qr.inputs().isEmpty()) {
            return true;
        }
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.size() == 0 || hub.size() > 16) {
                return false;
            }
            for (int mc : hub.memberClassIdsUnsafe()) {
                if (!ownerNamespace.equals(classNamespace[mc])) {
                    return false;
                }
            }
        }
        return true;
    }

    private static double shannonEntropy(Object2IntOpenHashMap<String> counts, int total) {
        if (total <= 0 || counts.size() <= 1) {
            return 0.0;
        }
        double invTotal = 1.0 / (double) total;
        double log2Inv = 1.0 / Math.log(2.0);
        double h = 0.0;
        var it = counts.object2IntEntrySet().fastIterator();
        while (it.hasNext()) {
            int c = it.next().getIntValue();
            if (c > 0) {
                double p = c * invTotal;
                h -= p * Math.log(p) * log2Inv;
            }
        }
        return h;
    }

    private static double shannonEntropyDouble(Object2DoubleOpenHashMap<String> weights, double total) {
        if (total <= 1e-12 || weights.size() <= 1) {
            return 0.0;
        }
        double invTotal = 1.0 / total;
        double log2Inv = 1.0 / Math.log(2.0);
        double h = 0.0;
        var it = weights.object2DoubleEntrySet().fastIterator();
        while (it.hasNext()) {
            double w = it.next().getDoubleValue();
            if (w > 1e-15) {
                double p = w * invTotal;
                h -= p * Math.log(p) * log2Inv;
            }
        }
        return h;
    }

    private static double normalizedMutualInformation(
        Map<String, Object2DoubleOpenHashMap<String>> joint,
        double total
    ) {
        if (total <= 1e-12 || joint.isEmpty()) {
            return 0.0;
        }
        Object2DoubleOpenHashMap<String> xMass = new Object2DoubleOpenHashMap<>(joint.size() * 2);
        Object2DoubleOpenHashMap<String> yMass = new Object2DoubleOpenHashMap<>(32);
        for (Map.Entry<String, Object2DoubleOpenHashMap<String>> e : joint.entrySet()) {
            String x = e.getKey();
            var yIt = e.getValue().object2DoubleEntrySet().fastIterator();
            while (yIt.hasNext()) {
                var ye = yIt.next();
                double w = ye.getDoubleValue();
                xMass.addTo(x, w);
                yMass.addTo(ye.getKey(), w);
            }
        }
        double hx = shannonEntropyDouble(xMass, total);
        double hy = shannonEntropyDouble(yMass, total);
        if (hx + hy < 1e-9) {
            return 0.0;
        }
        double invTotal = 1.0 / total;
        double log2Inv = 1.0 / Math.log(2.0);
        double mi = 0.0;
        for (Map.Entry<String, Object2DoubleOpenHashMap<String>> e : joint.entrySet()) {
            double px = xMass.getDouble(e.getKey()) * invTotal;
            var yIt = e.getValue().object2DoubleEntrySet().fastIterator();
            while (yIt.hasNext()) {
                var ye = yIt.next();
                double w = ye.getDoubleValue();
                if (w > 1e-15) {
                    double pxy = w * invTotal;
                    double py = yMass.getDouble(ye.getKey()) * invTotal;
                    mi += pxy * Math.log(pxy / (px * py)) * log2Inv;
                }
            }
        }
        return Math.max(0.0, Math.min(1.0, (2.0 * mi) / (hx + hy)));
    }

    /**
     * Unwraps JEI category namespaces ({@code jei:category/<owner>/<cat>} -&gt; {@code <owner>})
     * using structural path syntax without hardcoding any mod name.
     */
    private static String effectiveOwnerNamespace(Namespace sys) {
        if ("jei".equals(sys.root())) {
            String path = sys.path();
            if (path.startsWith("category/")) {
                int slash = path.indexOf('/', "category/".length());
                if (slash > "category/".length()) {
                    return path.substring("category/".length(), slash);
                }
            }
        }
        return sys.root();
    }

    private record SisoRatioRec(int rid, long inAmt, long outAmt) {}

    private static long packIntPair(int hi, int lo) {
        return (((long) hi) << 32) | (lo & 0xFFFFFFFFL);
    }

    private static boolean isExactProductEqual(long a, long b, long c, long d) {
        if (a <= 3_000_000_000L && b <= 3_000_000_000L && c <= 3_000_000_000L && d <= 3_000_000_000L) {
            return a * b == c * d;
        }
        return BigInteger.valueOf(a).multiply(BigInteger.valueOf(b))
                .equals(BigInteger.valueOf(c).multiply(BigInteger.valueOf(d)));
    }

    private static boolean[] detectConservedReversibleSisoRecipes(QuotientGraph graph, boolean[] eligible) {
        int recipeCount = graph.recipeCount();
        boolean[] flags = new boolean[recipeCount];
        Long2ObjectOpenHashMap<List<SisoRatioRec>> byPair = new Long2ObjectOpenHashMap<>(2048);
        for (int rid = 0; rid < recipeCount; rid++) {
            if (!eligible[rid]) {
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
            if (from == to) {
                continue;
            }
            long inAmt = in.amount() * hub.memberUnitAmountsUnsafe()[0];
            long outAmt = out.latticeAmount();
            long pk = packIntPair(from, to);
            List<SisoRatioRec> list = byPair.get(pk);
            if (list == null) {
                list = new ArrayList<>(2);
                byPair.put(pk, list);
            }
            list.add(new SisoRatioRec(rid, inAmt, outAmt));
        }
        var it = byPair.long2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            var e = it.next();
            long pk = e.getLongKey();
            int from = (int) (pk >>> 32);
            int to = (int) pk;
            if (from >= to) {
                continue;
            }
            List<SisoRatioRec> rev = byPair.get(packIntPair(to, from));
            if (rev == null) {
                continue;
            }
            List<SisoRatioRec> fwd = e.getValue();
            for (int fi = 0; fi < fwd.size(); fi++) {
                SisoRatioRec f = fwd.get(fi);
                for (int ri = 0; ri < rev.size(); ri++) {
                    SisoRatioRec r = rev.get(ri);
                    if (isExactProductEqual(f.inAmt, r.inAmt, f.outAmt, r.outAmt)) {
                        flags[f.rid] = true;
                        flags[r.rid] = true;
                    }
                }
            }
        }
        return flags;
    }
}
