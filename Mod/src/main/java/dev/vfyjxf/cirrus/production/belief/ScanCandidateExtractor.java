package dev.vfyjxf.cirrus.production.belief;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientBranch;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientInputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientOutputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.algebra.RecipeRegime;
import dev.vfyjxf.cirrus.production.algebra.WormholeSystemDetector.CandidateKind;
import dev.vfyjxf.cirrus.production.algebra.WormholeSystemDetector.CandidateMetrics;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore.EntryKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Pure, zero-hardcode scan-to-candidate extractor for the "Scan + Ask &amp; One-Click Add" workflow.
 *
 * <p>Never writes silently to beliefs. Instead, converts raw {@link ScanObservation}s (player inventory,
 * connected storage networks, nearby placed blocks) into a structured checkbox {@link ScanCandidateBatch}:
 * <ul>
 *     <li><b>Owned facilities:</b> observed blocks/items whose quotient class is a compatible machine or
 *         reusable catalyst in {@link AnalyzedProductionModel} (prechecked when newly discovered or count increased).</li>
 *     <li><b>Owned stock:</b> inventory/storage resources whose on-hand amount differs from the current belief
 *         snapshot (prechecked so players can one-click sync live stock).</li>
 *     <li><b>Opt-in wormhole ecosystems:</b> detected wormhole systems for which the player holds either a
 *         matching wormhole machine or {@code >= 2} distinct wormhole-produced items (unchecked by default
 *         so wormhole infrastructure is NEVER silently enabled).</li>
 * </ul>
 */
public final class ScanCandidateExtractor {

    private static final int minWormholeOutputEvidenceCount = 2;

    public ScanCandidateBatch extract(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot currentBelief,
        List<ScanObservation> observations
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(currentBelief, "currentBelief");
        Objects.requireNonNull(observations, "observations");

        QuotientGraph graph = model.quotientGraph();
        RecipeUniverse universe = graph.universe();

        // 1. Index all machine & reusable-catalyst quotient classes purely from the algebraic model.
        Int2IntOpenHashMap facilityRecipeCounts = collectFacilityRecipeCounts(graph, universe);

        // 2. Aggregate observations by resource key, keeping nearby-block facility counts separate from stock.
        Map<ComponentStackKey, Long> stockTotals = new LinkedHashMap<>();
        Map<ComponentStackKey, ScanSourceKind> stockPrimarySource = new LinkedHashMap<>();
        Map<ComponentStackKey, String> stockSourceLabel = new LinkedHashMap<>();

        Map<ComponentStackKey, Long> nearbyFacilityTotals = new LinkedHashMap<>();
        Map<ComponentStackKey, String> nearbySourceLabel = new LinkedHashMap<>();

        Map<ComponentStackKey, Long> carriedFacilityTotals = new LinkedHashMap<>();
        Map<ComponentStackKey, ScanSourceKind> carriedFacilitySource = new LinkedHashMap<>();
        Map<ComponentStackKey, String> carriedFacilityLabel = new LinkedHashMap<>();

        IntOpenHashSet observedClasses = new IntOpenHashSet(observations.size() + 8);
        int validObservations = 0;

        for (ScanObservation obs : observations) {
            if (obs.quantity() <= 0L) {
                continue;
            }
            validObservations++;
            ComponentStackKey key = obs.resource();
            int resId = universe.resourceIdOf(key);
            int cid = resId >= 0 ? graph.classIdOfResource(resId) : -1;
            if (cid >= 0) {
                observedClasses.add(cid);
            }

            if (obs.sourceKind() == ScanSourceKind.nearbyBlocks) {
                nearbyFacilityTotals.merge(key, obs.quantity(), ScanCandidateExtractor::addSaturating);
                nearbySourceLabel.putIfAbsent(key, obs.sourceLabel());
            } else {
                stockTotals.merge(key, obs.quantity(), ScanCandidateExtractor::addSaturating);
                stockPrimarySource.merge(
                    key,
                    obs.sourceKind(),
                    (a, b) -> a == ScanSourceKind.playerInventory ? a : b
                );
                stockSourceLabel.putIfAbsent(key, obs.sourceLabel());

                if (cid >= 0 && facilityRecipeCounts.containsKey(cid)) {
                    carriedFacilityTotals.merge(key, obs.quantity(), ScanCandidateExtractor::addSaturating);
                    carriedFacilitySource.putIfAbsent(key, obs.sourceKind());
                    carriedFacilityLabel.putIfAbsent(key, obs.sourceLabel());
                }
            }
        }

        List<ScanCandidate> facilityCandidates = new ArrayList<>();
        List<ScanCandidate> stockCandidates = new ArrayList<>();
        List<ScanCandidate> wormholeCandidates = new ArrayList<>();
        int skippedAlreadyConfirmed = 0;

        // 3. Emit facility candidates (placed nearby blocks first, then carried/stored machines).
        Set<ComponentStackKey> seenFacilityKeys = new LinkedHashSet<>();
        for (Map.Entry<ComponentStackKey, Long> e : nearbyFacilityTotals.entrySet()) {
            ComponentStackKey key = e.getKey();
            int resId = universe.resourceIdOf(key);
            if (resId < 0) {
                continue;
            }
            int cid = graph.classIdOfResource(resId);
            int recCount = facilityRecipeCounts.getOrDefault(cid, 0);
            if (recCount <= 0) {
                continue;
            }
            seenFacilityKeys.add(key);
            int observedCount = clampToInt(e.getValue());
            int existing = currentBelief.ownedFacilityCount(key);
            if (existing >= observedCount) {
                skippedAlreadyConfirmed++;
                continue;
            }
            String src = nearbySourceLabel.getOrDefault(key, "Nearby World");
            facilityCandidates.add(
                new ScanCandidate(
                    "facility:" + key.displayId(),
                    EntryKind.ownedFacility,
                    key,
                    null,
                    observedCount,
                    ScanSourceKind.nearbyBlocks,
                    key.displayId() + " x" + observedCount,
                    "Placed in " + src + " (unlocks " + recCount + " recipes)",
                    true
                )
            );
        }

        for (Map.Entry<ComponentStackKey, Long> e : carriedFacilityTotals.entrySet()) {
            ComponentStackKey key = e.getKey();
            if (seenFacilityKeys.contains(key)) {
                continue;
            }
            int resId = universe.resourceIdOf(key);
            if (resId < 0) {
                continue;
            }
            int cid = graph.classIdOfResource(resId);
            int recCount = facilityRecipeCounts.getOrDefault(cid, 0);
            if (recCount <= 0) {
                continue;
            }
            int observedCount = clampToInt(e.getValue());
            int existing = currentBelief.ownedFacilityCount(key);
            if (existing >= observedCount) {
                skippedAlreadyConfirmed++;
                continue;
            }
            ScanSourceKind srcKind = carriedFacilitySource.getOrDefault(key, ScanSourceKind.playerInventory);
            String srcLabel = carriedFacilityLabel.getOrDefault(key, srcKind.name());
            facilityCandidates.add(
                new ScanCandidate(
                    "facility:" + key.displayId(),
                    EntryKind.ownedFacility,
                    key,
                    null,
                    observedCount,
                    srcKind,
                    key.displayId() + " x" + observedCount,
                    "Found in " + srcLabel + " (machine/catalyst for " + recCount + " recipes)",
                    true
                )
            );
        }

        // 4. Emit owned stock candidates for inventory/storage items known to the universe.
        for (Map.Entry<ComponentStackKey, Long> e : stockTotals.entrySet()) {
            ComponentStackKey key = e.getKey();
            if (universe.resourceIdOf(key) < 0) {
                continue;
            }
            long observedQty = e.getValue();
            long existingQty = currentBelief.ownedStockAmount(key);
            if (existingQty == observedQty) {
                skippedAlreadyConfirmed++;
                continue;
            }
            ScanSourceKind srcKind = stockPrimarySource.getOrDefault(key, ScanSourceKind.playerInventory);
            String srcLabel = stockSourceLabel.getOrDefault(key, srcKind.name());
            String deltaNote = existingQty > 0L
                    ? "Update stock from " + existingQty + " to " + observedQty + " (" + srcLabel + ")"
                    : "In " + srcLabel + " (x" + observedQty + ")";
            stockCandidates.add(
                new ScanCandidate(
                    "stock:" + key.displayId(),
                    EntryKind.ownedStock,
                    key,
                    null,
                    observedQty,
                    srcKind,
                    key.displayId() + " x" + observedQty,
                    deltaNote,
                    true
                )
            );
        }

        // 5. Emit opt-in (prechecked = false) wormhole ecosystem candidates when scanned observations
        // show concrete evidence of an unenabled detected wormhole infrastructure.
        if (!observedClasses.isEmpty() && !model.wormholeAnalysis().detectedWormholes().isEmpty()) {
            extractWormholeCandidates(model, currentBelief, observedClasses, wormholeCandidates);
        }

        facilityCandidates.sort(Comparator.comparing(ScanCandidate::displayTitle));
        stockCandidates.sort(
            Comparator.comparingLong(ScanCandidate::quantity).reversed()
                    .thenComparing(ScanCandidate::displayTitle)
        );
        wormholeCandidates.sort(Comparator.comparing(ScanCandidate::displayTitle));

        List<ScanCandidate> merged = new ArrayList<>(
            facilityCandidates.size() + wormholeCandidates.size() + stockCandidates.size()
        );
        merged.addAll(facilityCandidates);
        merged.addAll(wormholeCandidates);
        merged.addAll(stockCandidates);

        return new ScanCandidateBatch(
            merged,
            validObservations,
            skippedAlreadyConfirmed,
            facilityCandidates.size(),
            stockCandidates.size(),
            wormholeCandidates.size()
        );
    }

    /**
     * Applies ONLY the explicitly checked candidates from {@code batch} to {@code store}.
     *
     * @return number of belief entries applied
     */
    public int applySelectedCandidates(
        ProductionBeliefStore store,
        ScanCandidateBatch batch,
        Set<String> selectedCandidateIds
    ) {
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(batch, "batch");
        Objects.requireNonNull(selectedCandidateIds, "selectedCandidateIds");

        int applied = 0;
        for (ScanCandidate candidate : batch.candidates()) {
            if (!selectedCandidateIds.contains(candidate.candidateId())) {
                continue;
            }
            switch (candidate.suggestedKind()) {
                case ownedFacility -> {
                    ComponentStackKey key = Objects.requireNonNull(candidate.resource());
                    store.confirmOwnedFacility(
                        key,
                        clampToInt(candidate.quantity()),
                        BeliefProvenance.scannedCandidate,
                        candidate.reason()
                    );
                    applied++;
                }
                case ownedStock -> {
                    ComponentStackKey key = Objects.requireNonNull(candidate.resource());
                    store.setOwnedStock(
                        key,
                        candidate.quantity(),
                        BeliefProvenance.scannedCandidate,
                        candidate.reason()
                    );
                    applied++;
                }
                case confirmedWorldSource -> {
                    ComponentStackKey key = Objects.requireNonNull(candidate.resource());
                    store.confirmWorldSource(key, BeliefProvenance.scannedCandidate, candidate.reason());
                    applied++;
                }
                case enabledWormhole -> {
                    String whId = Objects.requireNonNull(candidate.wormholeId());
                    store.enableWormhole(whId, BeliefProvenance.playerConfirmed, candidate.reason());
                    applied++;
                }
                default -> {
                    // Other entry kinds are not emitted by scan extraction.
                }
            }
        }
        return applied;
    }

    private static Int2IntOpenHashMap collectFacilityRecipeCounts(QuotientGraph graph, RecipeUniverse universe) {
        Int2IntOpenHashMap counts = new Int2IntOpenHashMap(256);
        int recCount = graph.recipeCount();
        for (int rid = 0; rid < recCount; rid++) {
            QuotientRecipe qr = graph.recipeOf(rid);
            IntOpenHashSet countedForRecipe = new IntOpenHashSet(4);
            for (QuotientBranch br : qr.branches()) {
                for (MachineEntry machine : br.compatibleMachines()) {
                    Optional<ComponentStackKey> optKey = machine.contentKey();
                    if (optKey.isEmpty()) {
                        continue;
                    }
                    int mRes = universe.resourceIdOf(optKey.get());
                    if (mRes >= 0) {
                        int mCid = graph.classIdOfResource(mRes);
                        if (countedForRecipe.add(mCid)) {
                            counts.addTo(mCid, 1);
                        }
                    }
                }
                for (ChannelRequirement req : br.channelRequirements()) {
                    if (req.durabilityCostPerBatch() == 0) {
                        CandidatePool pool = universe.poolOf(req.poolId());
                        for (int rId : pool.memberIdsUnsafe()) {
                            int cCid = graph.classIdOfResource(rId);
                            if (countedForRecipe.add(cCid)) {
                                counts.addTo(cCid, 1);
                            }
                        }
                    }
                }
            }
        }
        return counts;
    }

    private static void extractWormholeCandidates(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot currentBelief,
        IntOpenHashSet observedClasses,
        List<ScanCandidate> out
    ) {
        QuotientGraph graph = model.quotientGraph();
        RecipeUniverse universe = graph.universe();
        Map<String, CandidateMetrics> unenabled = new LinkedHashMap<>();
        for (CandidateMetrics wm : model.wormholeAnalysis().detectedWormholes()) {
            if (!currentBelief.enabledWormholeIds().contains(wm.identifier())) {
                unenabled.put(wm.identifier(), wm);
            }
        }
        if (unenabled.isEmpty()) {
            return;
        }

        Map<String, IntOpenHashSet> matchedMachinesByWh = new LinkedHashMap<>();
        Map<String, IntOpenHashSet> matchedOutputsByWh = new LinkedHashMap<>();

        int recCount = graph.recipeCount();
        for (int rid = 0; rid < recCount; rid++) {
            if (model.regimeOf(rid) != RecipeRegime.wormholeInfrastructure) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(rid);
            List<String> matchingWhIds = matchingUnenabledWormholes(qr, graph, universe, unenabled);
            if (matchingWhIds.isEmpty()) {
                continue;
            }
            for (String whId : matchingWhIds) {
                for (QuotientBranch br : qr.branches()) {
                    for (MachineEntry machine : br.compatibleMachines()) {
                        Optional<ComponentStackKey> optKey = machine.contentKey();
                        if (optKey.isEmpty()) {
                            continue;
                        }
                        int mRes = universe.resourceIdOf(optKey.get());
                        if (mRes >= 0) {
                            int mCid = graph.classIdOfResource(mRes);
                            if (observedClasses.contains(mCid)) {
                                matchedMachinesByWh.computeIfAbsent(whId, k -> new IntOpenHashSet(4)).add(mCid);
                            }
                        }
                    }
                }
                for (QuotientOutputSlot o : qr.outputs()) {
                    if (observedClasses.contains(o.classId())) {
                        matchedOutputsByWh.computeIfAbsent(whId, k -> new IntOpenHashSet(4)).add(o.classId());
                    }
                }
            }
        }

        for (Map.Entry<String, CandidateMetrics> e : unenabled.entrySet()) {
            String whId = e.getKey();
            CandidateMetrics wm = e.getValue();
            int machHits = matchedMachinesByWh.getOrDefault(whId, new IntOpenHashSet()).size();
            int outHits = matchedOutputsByWh.getOrDefault(whId, new IntOpenHashSet()).size();
            if (machHits <= 0 && outHits < minWormholeOutputEvidenceCount) {
                continue;
            }
            String evidence = machHits > 0
                    ? "Observed " + machHits + " matching machine(s) for wormhole '" + whId + "' ("
                            + wm.externalOutputClassCount() + " outputs across "
                            + wm.externalOutputNamespaceCount() + " mods)"
                    : "Observed " + outHits + " distinct outputs of wormhole '" + whId + "' ("
                            + wm.externalOutputClassCount() + " outputs across "
                            + wm.externalOutputNamespaceCount() + " mods)";
            out.add(
                new ScanCandidate(
                    "wormhole:" + whId,
                    EntryKind.enabledWormhole,
                    null,
                    whId,
                    1L,
                    machHits > 0 ? ScanSourceKind.nearbyBlocks : ScanSourceKind.storageNetwork,
                    "Enable wormhole: " + whId,
                    evidence,
                    false
                )
            );
        }
    }

    private static List<String> matchingUnenabledWormholes(
        QuotientRecipe qr,
        QuotientGraph graph,
        RecipeUniverse universe,
        Map<String, CandidateMetrics> unenabled
    ) {
        Set<String> matched = new LinkedHashSet<>(2);
        for (QuotientBranch br : qr.branches()) {
            String sysId = br.systemId().toString();
            CandidateMetrics sysWm = unenabled.get(sysId);
            if (sysWm != null && sysWm.kind() == CandidateKind.recipeSystem) {
                matched.add(sysId);
            }
            if (br.key().explicitRecipeId().isPresent()) {
                String recNs = "ns:" + br.key().explicitRecipeId().get().getNamespace();
                CandidateMetrics nsWm = unenabled.get(recNs);
                if (nsWm != null && nsWm.kind() == CandidateKind.modNamespaceCut) {
                    matched.add(recNs);
                }
            }
        }
        // Check input hub namespaces for crafting-table mod-namespace cuts (e.g., essence -> vanilla ore).
        for (QuotientInputSlot in : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(in.hubId());
            for (int mc : hub.memberClassIdsUnsafe()) {
                int canonicalRes = graph.classOf(mc).canonicalResourceId();
                ComponentStackKey key = universe.resourceOf(canonicalRes);
                if (key.location() == null) {
                    continue;
                }
                String inNs = "ns:" + key.location().getNamespace();
                CandidateMetrics nsWm = unenabled.get(inNs);
                if (nsWm != null && nsWm.kind() == CandidateKind.modNamespaceCut) {
                    matched.add(inNs);
                }
            }
        }
        return matched.isEmpty() ? List.of() : List.copyOf(matched);
    }

    private static long addSaturating(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0L) {
            return Long.MAX_VALUE;
        }
        return r;
    }

    private static int clampToInt(long value) {
        return value >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(1L, value);
    }
}
