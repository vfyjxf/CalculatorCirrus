package dev.vfyjxf.cirrus.planning.normalize;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.spi.RecipeMetadataEnricher;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.planning.core.trust.FidelityScorer;
import dev.vfyjxf.cirrus.planning.core.trust.RecipeSemanticKeyBuilder;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.IntStream;

/**
 * 4-stage universal JEI recipe normalization & fidelity pipeline:
 * slot cleanup & SHA-256 semantic identity ->
 * cross-system I/O fingerprint mirror deduplication ->
 * contamination-proof sibling fidelity scoring ->
 * declarative patch & RecipeMetadataEnricher SPI overlay.
 */
public final class JeiRecipeNormalizer {

    public record NormalizationStats(
        int inputRecords,
        int outputRecords,
        int mirrorDuplicatesMarked,
        int suspiciousJeiMarked,
        int uniqueProducersProtected,
        int patchesApplied
    ) {}

    public record NormalizationResult(
        List<RawRecipeRecord> normalizedRecords,
        NormalizationStats stats
    ) {}

    private static final int massSinkMinGroupSize = 64;
    private static final int bitNormalProduction = 1 << CanonicalRecipeTag.normalProduction.ordinal();
    private static final int bitRecycling = 1 << CanonicalRecipeTag.recycling.ordinal();
    private static final int bitJunkOrDuplicate = 1 << CanonicalRecipeTag.junkOrDuplicate.ordinal();
    private static final int bitVariantSwap = 1 << CanonicalRecipeTag.variantSwap.ordinal();
    private static final int bitSuspiciousJei = 1 << CanonicalRecipeTag.suspiciousJei.ordinal();

    private record PackingPair(ComponentStackKey in, long inAmt, ComponentStackKey out, long outAmt) {}

    private record SingleOutIoSig(ComponentStackKey outRes, long outAmt, int inCount) {}

    private JeiRecipeNormalizer() {}

    public static NormalizationResult normalize(
        List<RawRecipeRecord> rawRecords,
        List<JeiNormalizationPatch> patches,
        List<RecipeMetadataEnricher> enrichers
    ) {
        if (rawRecords == null || rawRecords.isEmpty()) {
            return new NormalizationResult(List.of(), new NormalizationStats(0, 0, 0, 0, 0, 0));
        }
        List<JeiNormalizationPatch> activePatches = patches == null ? List.of() : patches;
        List<RecipeMetadataEnricher> activeEnrichers = enrichers == null ? List.of() : enrichers;

        int total = rawRecords.size();
        RawRecipeRecord[] working = new RawRecipeRecord[total];
        String[] nativeFps = new String[total];
        double[] apparentCosts = new double[total];
        boolean[] isJeiFlags = new boolean[total];
        boolean[] isColonyFlags = new boolean[total];
        boolean[] hasExplicitFidelityOverride = new boolean[total];

        boolean hasPatches = !activePatches.isEmpty();
        boolean hasEnrichers = !activeEnrichers.isEmpty();
        int patchesApplied = 0;
        ObjectOpenHashSet<SingleOutIoSig> jeiSingleIoSigs = new ObjectOpenHashSet<>(Math.max(256, total / 4));
        ObjectOpenHashSet<SingleOutIoSig> nativeSingleIoSigs = new ObjectOpenHashSet<>(Math.max(256, total / 4));
        ObjectOpenHashSet<ComponentStackKey> jeiMultiOutKeys = new ObjectOpenHashSet<>(256);
        ObjectOpenHashSet<ComponentStackKey> nativeMultiOutKeys = new ObjectOpenHashSet<>(256);
        boolean anyJeiEmptyOut = false;
        boolean anyNativeEmptyOut = false;

        for (int idx = 0; idx < total; idx++) {
            RawRecipeRecord cur = rawRecords.get(idx);
            if (hasPatches) {
                for (int pi = 0, psz = activePatches.size(); pi < psz; pi++) {
                    JeiNormalizationPatch patch = activePatches.get(pi);
                    if (patch.matches(cur)) {
                        if (patch.fidelityOverride() != null) {
                            hasExplicitFidelityOverride[idx] = true;
                        }
                        cur = applyPatch(cur, patch);
                        patchesApplied++;
                    }
                }
            }
            if (hasEnrichers) {
                for (int ei = 0, esz = activeEnrichers.size(); ei < esz; ei++) {
                    RecipeMetadataEnricher enricher = activeEnrichers.get(ei);
                    RecipeMetadataEnricher.EnrichmentDelta delta = enricher.enrich(cur);
                    if (delta != null && delta != RecipeMetadataEnricher.EnrichmentDelta.none) {
                        if (delta.fidelityOverride() != null) {
                            hasExplicitFidelityOverride[idx] = true;
                        }
                        cur = applyEnrichment(cur, delta);
                    }
                }
            }
            working[idx] = cur;
            boolean isJei = isJeiFallback(cur);
            isJeiFlags[idx] = isJei;
            isColonyFlags[idx] = isColonyViewSystem(cur.systemId());
            apparentCosts[idx] = estimateApparentUnitCost(cur);
            List<RawOutputSlot> outs = cur.outputs();
            int outSz = outs.size();
            if (isJei) {
                if (outSz == 1) {
                    RawOutputSlot o = outs.get(0);
                    jeiSingleIoSigs.add(new SingleOutIoSig(o.resource(), o.amount(), cur.inputs().size()));
                } else if (outSz == 0) {
                    anyJeiEmptyOut = true;
                } else {
                    for (int oi = 0; oi < outSz; oi++) {
                        jeiMultiOutKeys.add(outs.get(oi).resource());
                    }
                }
            } else if (!cur.canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate)) {
                if (outSz == 1) {
                    RawOutputSlot o = outs.get(0);
                    nativeSingleIoSigs.add(new SingleOutIoSig(o.resource(), o.amount(), cur.inputs().size()));
                } else if (outSz == 0) {
                    anyNativeEmptyOut = true;
                } else {
                    for (int oi = 0; oi < outSz; oi++) {
                        nativeMultiOutKeys.add(outs.get(oi).resource());
                    }
                }
            }
        }

        // Parallel chunked native I/O fingerprint computation (stateless per recipe, deterministic).
        // Only compute native ioFingerprint when a JEI record has matching output/input-count signature;
        // non-matching records can never produce an identical ioFingerprint.
        // Full SHA-256 RecipeSemanticKey is deferred to on-demand IndexedRecipeGraph.semanticKeyOf(r).
        final boolean jeiHasEmptyOut = anyJeiEmptyOut;
        final boolean nativeHasEmptyOut = anyNativeEmptyOut;
        final boolean anyJeiCandidate = !jeiSingleIoSigs.isEmpty() || !jeiMultiOutKeys.isEmpty() || jeiHasEmptyOut;
        final int parallelThreshold = 4096;
        final int chunkSize = 2048;
        boolean useParallel = total >= parallelThreshold && Runtime.getRuntime().availableProcessors() > 1;
        RecipeSemanticKeyBuilder.SharedCache sharedKeyCache = useParallel ? new RecipeSemanticKeyBuilder.SharedCache() : null;
        ConcurrentLinkedQueue<RecipeSemanticKeyBuilder.BatchCache> keyCachePool = new ConcurrentLinkedQueue<>();
        RecipeSemanticKeyBuilder.BatchCache singleKeyCache = useParallel ? null : new RecipeSemanticKeyBuilder.BatchCache();
        if (anyJeiCandidate) {
            if (useParallel) {
                int chunkCount = (total + chunkSize - 1) / chunkSize;
                IntStream.range(0, chunkCount).parallel().forEach(chunkIdx -> {
                    int start = chunkIdx * chunkSize;
                    int end = Math.min(total, start + chunkSize);
                    RecipeSemanticKeyBuilder.BatchCache localKeyCache = keyCachePool.poll();
                    if (localKeyCache == null) {
                        localKeyCache = new RecipeSemanticKeyBuilder.BatchCache(sharedKeyCache);
                    }
                    try {
                        for (int idx = start; idx < end; idx++) {
                            RawRecipeRecord cur = working[idx];
                            if (!isJeiFlags[idx]
                                    && !cur.canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate)
                                    && mayMatchIoFingerprint(cur, jeiSingleIoSigs, jeiMultiOutKeys, jeiHasEmptyOut)) {
                                nativeFps[idx] = RecipeSemanticKeyBuilder.ioFingerprint(cur, localKeyCache);
                            }
                        }
                    } finally {
                        keyCachePool.offer(localKeyCache);
                    }
                });
            } else {
                for (int idx = 0; idx < total; idx++) {
                    RawRecipeRecord cur = working[idx];
                    if (!isJeiFlags[idx]
                            && !cur.canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate)
                            && mayMatchIoFingerprint(cur, jeiSingleIoSigs, jeiMultiOutKeys, jeiHasEmptyOut)) {
                        nativeFps[idx] = RecipeSemanticKeyBuilder.ioFingerprint(cur, singleKeyCache);
                    }
                }
            }
        }
        jeiSingleIoSigs.clear();
        jeiMultiOutKeys.clear();

        Set<String> nativeIoFingerprints = new ObjectOpenHashSet<>(Math.max(64, total / 8));
        Object2IntOpenHashMap<Namespace> systemRecipeCount = new Object2IntOpenHashMap<>(512);
        Object2IntOpenHashMap<Namespace> systemMissingIdCount = new Object2IntOpenHashMap<>(512);
        Object2ObjectOpenHashMap<ComponentStackKey, Object> siblingSamplesByOut = new Object2ObjectOpenHashMap<>(Math.max(256, total / 4));
        Object2IntOpenHashMap<ComponentStackKey> producerCountByOut = new Object2IntOpenHashMap<>(Math.max(256, total / 4));
        Object2IntOpenHashMap<ComponentStackKey> nonColonyProducerCountByOut = new Object2IntOpenHashMap<>(Math.max(256, total / 4));
        Object2IntOpenHashMap<Namespace> massSinkSysIds = new Object2IntOpenHashMap<>(256);
        massSinkSysIds.defaultReturnValue(-1);
        int nextMassSinkSysId = 0;
        Object2IntOpenHashMap<ComponentStackKey> massSinkOutIds = new Object2IntOpenHashMap<>(Math.max(256, total / 4));
        massSinkOutIds.defaultReturnValue(-1);
        int nextMassSinkOutId = 0;
        Long2IntOpenHashMap massSinkCounts = new Long2IntOpenHashMap(Math.max(256, total / 2));
        boolean anyMassSinkCandidate = false;
        ObjectOpenHashSet<PackingPair> singlePairs = new ObjectOpenHashSet<>(Math.max(256, total / 8));
        RecipeSemanticKeyBuilder.BatchCache lineageCache = singleKeyCache != null
                ? singleKeyCache
                : new RecipeSemanticKeyBuilder.BatchCache(sharedKeyCache);

        for (int idx = 0; idx < total; idx++) {
            RawRecipeRecord cur = working[idx];
            if (nativeFps[idx] != null) {
                nativeIoFingerprints.add(nativeFps[idx]);
                nativeFps[idx] = null;
            }
            if (cur.inputs().size() == 1 && cur.outputs().size() == 1) {
                RawIngredientSlot in = cur.inputs().get(0);
                RawOutputSlot o = cur.outputs().get(0);
                if (!in.catalyst() && in.candidates().size() == 1 && !in.candidates().get(0).equals(o.resource())) {
                    singlePairs.add(new PackingPair(in.candidates().get(0), in.amount(), o.resource(), o.amount()));
                }
            }

            systemRecipeCount.addTo(cur.systemId(), 1);
            if (cur.explicitId().isEmpty()) {
                systemMissingIdCount.addTo(cur.systemId(), 1);
            }

            double apparentUnitCost = apparentCosts[idx];
            RecipeEvidenceTier tier = cur.evidenceTier();
            boolean isAnchorTier = tier != RecipeEvidenceTier.tierC;
            boolean feasibleAnchor = isAnchorTier
                    && !cur.hasOpaqueConstraint()
                    && !cur.canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate)
                    && !cur.systemTags().contains(RecipeSystemTags.displayOnly);
            boolean isColonyView = isColonyFlags[idx];
            List<RawOutputSlot> curOutputs = cur.outputs();
            int curOutSz = curOutputs.size();
            if (curOutSz > 0 && !cur.inputs().isEmpty()) {
                Namespace sys = cur.systemId();
                int sysId = massSinkSysIds.getInt(sys);
                if (sysId < 0) {
                    sysId = nextMassSinkSysId++;
                    massSinkSysIds.put(sys, sysId);
                }
                ComponentStackKey outKey = curOutputs.get(0).resource();
                int outId = massSinkOutIds.getInt(outKey);
                if (outId < 0) {
                    outId = nextMassSinkOutId++;
                    massSinkOutIds.put(outKey, outId);
                }
                long packed = ((long) sysId << 32) | (outId & 0xFFFFFFFFL);
                if (massSinkCounts.addTo(packed, 1) + 1 == massSinkMinGroupSize) {
                    anyMassSinkCandidate = true;
                }
            }
            String lineageGroup = (isAnchorTier && curOutSz > 0)
                    ? RecipeSemanticKeyBuilder.lineageGroup(cur, lineageCache)
                    : "";
            for (int oi = 0; oi < curOutSz; oi++) {
                RawOutputSlot out = curOutputs.get(oi);
                ComponentStackKey outRes = out.resource();
                producerCountByOut.addTo(outRes, 1);
                if (!isColonyView) {
                    nonColonyProducerCountByOut.addTo(outRes, 1);
                }
                if (isAnchorTier) {
                    double normalizedOut = normalizedQuantity(outRes, out.amount());
                    FidelityScorer.SiblingSample sample = new FidelityScorer.SiblingSample(
                        lineageGroup,
                        tier,
                        apparentUnitCost / Math.max(1e-6, normalizedOut),
                        feasibleAnchor
                    );
                    Object existing = siblingSamplesByOut.get(outRes);
                    if (existing == null) {
                        siblingSamplesByOut.put(outRes, sample);
                    } else if (existing instanceof FidelityScorer.SiblingSample first) {
                        List<FidelityScorer.SiblingSample> list = new ArrayList<>(4);
                        list.add(first);
                        list.add(sample);
                        siblingSamplesByOut.put(outRes, list);
                    } else {
                        @SuppressWarnings("unchecked")
                        List<FidelityScorer.SiblingSample> list = (List<FidelityScorer.SiblingSample>) existing;
                        list.add(sample);
                    }
                }
            }
        }

        // Precompute global mass-sink recipe indices only when at least one group reached threshold.
        boolean[] massSinkFlags;
        if (anyMassSinkCandidate) {
            Long2ObjectOpenHashMap<List<Integer>> massSinkGroups = new Long2ObjectOpenHashMap<>(16);
            for (int idx = 0; idx < total; idx++) {
                RawRecipeRecord cur = working[idx];
                if (!cur.outputs().isEmpty() && !cur.inputs().isEmpty()) {
                    int sysId = massSinkSysIds.getInt(cur.systemId());
                    int outId = massSinkOutIds.getInt(cur.outputs().get(0).resource());
                    long packed = ((long) sysId << 32) | (outId & 0xFFFFFFFFL);
                    int cnt = massSinkCounts.get(packed);
                    if (cnt >= massSinkMinGroupSize) {
                        List<Integer> list = massSinkGroups.get(packed);
                        if (list == null) {
                            list = new ArrayList<>(cnt);
                            massSinkGroups.put(packed, list);
                        }
                        list.add(idx);
                    }
                }
            }
            massSinkFlags = detectMassSinks(working, massSinkGroups);
        } else {
            massSinkFlags = new boolean[total];
        }
        massSinkCounts.clear();
        massSinkSysIds.clear();
        massSinkOutIds.clear();

        // Precompute contamination-proof sibling anchors per output.
        Object2ObjectOpenHashMap<ComponentStackKey, FidelityScorer.SiblingAnchor> anchorByOut = new Object2ObjectOpenHashMap<>(Math.max(16, siblingSamplesByOut.size()));
        var sibIt = siblingSamplesByOut.object2ObjectEntrySet().fastIterator();
        while (sibIt.hasNext()) {
            var entry = sibIt.next();
            Object val = entry.getValue();
            FidelityScorer.SiblingAnchor anchor;
            if (val instanceof FidelityScorer.SiblingSample single) {
                anchor = FidelityScorer.computeSingleSiblingAnchor(single);
            } else {
                @SuppressWarnings("unchecked")
                List<FidelityScorer.SiblingSample> list = (List<FidelityScorer.SiblingSample>) val;
                anchor = FidelityScorer.computeSiblingAnchor(list);
            }
            if (anchor != FidelityScorer.SiblingAnchor.none) {
                anchorByOut.put(entry.getKey(), anchor);
            }
        }
        siblingSamplesByOut.clear();

        // Mirror dedup, structural fidelity scoring, dual-layer tagging, unique-producer safety net.
        // Parallelized in deterministic index chunks for large catalogs.
        RawRecipeRecord[] outArr = new RawRecipeRecord[total];
        boolean hasNativeFingerprints = !nativeIoFingerprints.isEmpty();
        int mirrorCount;
        int suspectCount;
        int uniqueProtected;

        if (useParallel) {
            int chunkCount = (total + chunkSize - 1) / chunkSize;
            int[][] chunkCounts = new int[chunkCount][3];
            DualTagClassifier.SharedLexicalCache sharedLexCache = new DualTagClassifier.SharedLexicalCache();
            ConcurrentLinkedQueue<DualTagClassifier.LexicalCache> lexCachePool = new ConcurrentLinkedQueue<>();
            IntStream.range(0, chunkCount).parallel().forEach(chunkIdx -> {
                int start = chunkIdx * chunkSize;
                int end = Math.min(total, start + chunkSize);
                RecipeSemanticKeyBuilder.BatchCache localKeyCache = keyCachePool.poll();
                if (localKeyCache == null) {
                    localKeyCache = new RecipeSemanticKeyBuilder.BatchCache(sharedKeyCache);
                }
                DualTagClassifier.LexicalCache localLexCache = lexCachePool.poll();
                if (localLexCache == null) {
                    localLexCache = new DualTagClassifier.LexicalCache(sharedLexCache);
                }
                try {
                    normalizePass2Range(
                        start,
                        end,
                        working,
                        apparentCosts,
                        isJeiFlags,
                        isColonyFlags,
                        hasExplicitFidelityOverride,
                        massSinkFlags,
                        hasNativeFingerprints,
                        nativeIoFingerprints,
                        nativeSingleIoSigs,
                        nativeMultiOutKeys,
                        nativeHasEmptyOut,
                        systemRecipeCount,
                        systemMissingIdCount,
                        producerCountByOut,
                        nonColonyProducerCountByOut,
                        anchorByOut,
                        singlePairs,
                        localKeyCache,
                        localLexCache,
                        outArr,
                        chunkCounts[chunkIdx]
                    );
                } finally {
                    keyCachePool.offer(localKeyCache);
                    lexCachePool.offer(localLexCache);
                }
            });
            int m = 0, s = 0, u = 0;
            for (int[] c : chunkCounts) {
                m += c[0];
                s += c[1];
                u += c[2];
            }
            mirrorCount = m;
            suspectCount = s;
            uniqueProtected = u;
        } else {
            int[] counts = new int[3];
            normalizePass2Range(
                0,
                total,
                working,
                apparentCosts,
                isJeiFlags,
                isColonyFlags,
                hasExplicitFidelityOverride,
                massSinkFlags,
                hasNativeFingerprints,
                nativeIoFingerprints,
                nativeSingleIoSigs,
                nativeMultiOutKeys,
                nativeHasEmptyOut,
                systemRecipeCount,
                systemMissingIdCount,
                producerCountByOut,
                nonColonyProducerCountByOut,
                anchorByOut,
                singlePairs,
                singleKeyCache != null ? singleKeyCache : new RecipeSemanticKeyBuilder.BatchCache(),
                new DualTagClassifier.LexicalCache(),
                outArr,
                counts
            );
            mirrorCount = counts[0];
            suspectCount = counts[1];
            uniqueProtected = counts[2];
        }

        return new NormalizationResult(
            Collections.unmodifiableList(Arrays.asList(outArr)),
            new NormalizationStats(rawRecords.size(), outArr.length, mirrorCount, suspectCount, uniqueProtected, patchesApplied)
        );
    }

    private static boolean mayMatchIoFingerprint(
        RawRecipeRecord rec,
        ObjectOpenHashSet<SingleOutIoSig> singleSigs,
        ObjectOpenHashSet<ComponentStackKey> multiOutKeys,
        boolean allowEmpty
    ) {
        List<RawOutputSlot> outs = rec.outputs();
        int sz = outs.size();
        if (sz == 1) {
            RawOutputSlot o = outs.get(0);
            return singleSigs.contains(new SingleOutIoSig(o.resource(), o.amount(), rec.inputs().size()));
        }
        if (sz == 0) {
            return allowEmpty;
        }
        for (int i = 0; i < sz; i++) {
            if (!multiOutKeys.contains(outs.get(i).resource())) {
                return false;
            }
        }
        return true;
    }

    private static void normalizePass2Range(
        int start,
        int end,
        RawRecipeRecord[] working,
        double[] apparentCosts,
        boolean[] isJeiFlags,
        boolean[] isColonyFlags,
        boolean[] hasExplicitFidelityOverride,
        boolean[] massSinkFlags,
        boolean hasNativeFingerprints,
        Set<String> nativeIoFingerprints,
        ObjectOpenHashSet<SingleOutIoSig> nativeSingleIoSigs,
        ObjectOpenHashSet<ComponentStackKey> nativeMultiOutKeys,
        boolean nativeHasEmptyOut,
        Object2IntOpenHashMap<Namespace> systemRecipeCount,
        Object2IntOpenHashMap<Namespace> systemMissingIdCount,
        Object2IntOpenHashMap<ComponentStackKey> producerCountByOut,
        Object2IntOpenHashMap<ComponentStackKey> nonColonyProducerCountByOut,
        Object2ObjectOpenHashMap<ComponentStackKey, FidelityScorer.SiblingAnchor> anchorByOut,
        ObjectOpenHashSet<PackingPair> singlePairs,
        RecipeSemanticKeyBuilder.BatchCache keyCache,
        DualTagClassifier.LexicalCache lexicalCache,
        RawRecipeRecord[] outArr,
        int[] statsOut
    ) {
        int mirrorCount = 0;
        int suspectCount = 0;
        int uniqueProtected = 0;

        for (int idx = start; idx < end; idx++) {
            RawRecipeRecord cur = working[idx];
            boolean isJei = isJeiFlags[idx];
            boolean mirrorDup = isJei
                    && hasNativeFingerprints
                    && mayMatchIoFingerprint(cur, nativeSingleIoSigs, nativeMultiOutKeys, nativeHasEmptyOut)
                    && nativeIoFingerprints.contains(RecipeSemanticKeyBuilder.ioFingerprint(cur, keyCache));

            int sysTotal = systemRecipeCount.getInt(cur.systemId());
            if (sysTotal <= 0) {
                sysTotal = 1;
            }
            int sysMissing = systemMissingIdCount.getInt(cur.systemId());
            double missingIdRatio = (double) sysMissing / sysTotal;

            RecipeEvidenceTier tier = cur.evidenceTier();
            double srcQuality = switch (tier) {
                case tierA -> 1.0;
                case tierB -> 0.85;
                case tierC -> missingIdRatio > 0.90 && sysTotal > 20 ? 0.45 : 0.68;
            };
            List<RawIngredientSlot> curInputs = cur.inputs();
            List<RawOutputSlot> curOutputs = cur.outputs();
            int inSz = curInputs.size();
            int outSz = curOutputs.size();
            double inComplete = inSz == 0 ? 0.10 : 1.0;
            double outComplete = outSz == 0 ? 0.0 : (outSz >= 4 && isJei ? 0.35 : 1.0);
            boolean hasOpaque = cur.hasOpaqueConstraint();
            double gateDesc = hasOpaque
                    ? 0.25
                    : (isJei && cur.machines().isEmpty() && !cur.systemTags().contains(RecipeSystemTags.handOperable) ? 0.55 : 0.95);
            double repro = tier == RecipeEvidenceTier.tierA ? 1.0 : 0.60;
            double sStruct = FidelityScorer.weightedStructScore(srcQuality, inComplete, outComplete, gateDesc, repro);
            boolean missingOutOrGate = hasOpaque || outSz == 0;

            // A structurally complete, explicit-ID, machine-gated JEI recipe that consumes producible
            // intermediates (e.g. molten fluids, processed pellets) has a 1-hop raw slot count that
            // strictly understates its true upstream crafting cost. Do not let 1-hop z-score outlier
            // penalties alone downgrade such backed recipes below the suspiciousJei threshold.
            boolean hasProcessedIntermediateInput = false;
            if (isJei
                    && cur.explicitId().isPresent()
                    && !missingOutOrGate
                    && inSz > 0
                    && outSz <= 3
                    && (!cur.machines().isEmpty() || cur.systemTags().contains(RecipeSystemTags.handOperable))) {
                for (int ii = 0; ii < inSz && !hasProcessedIntermediateInput; ii++) {
                    RawIngredientSlot inSlot = curInputs.get(ii);
                    if (inSlot.catalyst()) {
                        continue;
                    }
                    List<ComponentStackKey> cands = inSlot.candidates();
                    for (int ci = 0, cSz = cands.size(); ci < cSz; ci++) {
                        if (producerCountByOut.getInt(cands.get(ci)) > 0) {
                            hasProcessedIntermediateInput = true;
                            break;
                        }
                    }
                }
            }

            double apparentTotal = apparentCosts[idx];
            double minPhi = 1.0;
            boolean anySuspect = false;
            boolean isUniqueProducer = false;
            for (int oi = 0; oi < outSz; oi++) {
                RawOutputSlot out = curOutputs.get(oi);
                ComponentStackKey outRes = out.resource();
                if (producerCountByOut.getInt(outRes) == 1) {
                    isUniqueProducer = true;
                }
                FidelityScorer.SiblingAnchor anchor = anchorByOut.getOrDefault(outRes, FidelityScorer.SiblingAnchor.none);
                double normalizedOut = normalizedQuantity(outRes, out.amount());
                double phi = FidelityScorer.assessPhi(
                    sStruct,
                    tier,
                    apparentTotal / Math.max(1e-6, normalizedOut),
                    missingOutOrGate,
                    anchor
                );
                if (hasProcessedIntermediateInput && sStruct >= FidelityScorer.defaultSuspectThreshold) {
                    phi = Math.max(phi, Math.min(sStruct, 0.65));
                }
                if (phi < minPhi) {
                    minPhi = phi;
                }
                if (phi < FidelityScorer.defaultSuspectThreshold || missingOutOrGate) {
                    anySuspect = true;
                }
            }

            // Respect explicit patch/enricher fidelity overrides, as well as verified tierB overrides.
            double finalPhi;
            if (hasExplicitFidelityOverride[idx]) {
                finalPhi = cur.structuralFidelity();
            } else if (tier == RecipeEvidenceTier.tierB && cur.structuralFidelity() >= 0.85) {
                finalPhi = cur.structuralFidelity();
            } else {
                finalPhi = minPhi;
            }
            boolean suspectJei = isJei
                    && (hasExplicitFidelityOverride[idx]
                            ? finalPhi < FidelityScorer.defaultSuspectThreshold
                            : (anySuspect || finalPhi < FidelityScorer.defaultSuspectThreshold));

            boolean hasReversePacking = false;
            if (inSz == 1 && outSz == 1) {
                RawIngredientSlot in = curInputs.get(0);
                RawOutputSlot o = curOutputs.get(0);
                if (!in.catalyst() && in.candidates().size() == 1 && !in.candidates().get(0).equals(o.resource())) {
                    hasReversePacking = singlePairs.contains(
                        new PackingPair(o.resource(), o.amount(), in.candidates().get(0), in.amount())
                    );
                }
            }

            int tagMask = DualTagClassifier
                    .classifyTagsMask(cur, mirrorDup, suspectJei, hasReversePacking, lexicalCache);

            if (massSinkFlags[idx]) {
                tagMask = (tagMask & ~bitNormalProduction) | bitRecycling;
            }

            // JEI display categories that embed operator placeholders (e.g. minecraft:barrier or
            // structure_void as mode-skip icons in Industrial Foregoing stonework factory) are not
            // valid survival stoichiometries; mark as junkOrDuplicate when alternatives exist.
            if (isJei && hasOperatorPlaceholderSlot(cur)) {
                tagMask = (tagMask & ~bitNormalProduction) | bitJunkOrDuplicate;
            }

            boolean colonyMirror = false;
            if (isColonyFlags[idx] && outSz > 0) {
                ComponentStackKey primaryOut = curOutputs.get(0).resource();
                if (nonColonyProducerCountByOut.getInt(primaryOut) > 0) {
                    colonyMirror = true;
                    tagMask = (tagMask & ~bitNormalProduction) | bitJunkOrDuplicate;
                } else {
                    tagMask = (tagMask & ~bitNormalProduction) | bitVariantSwap;
                }
            }

            // Unique producer safety net: never silently drop the sole producer as junk;
            // keep it inspectable as suspiciousJei so planner produces conditional verification.
            if (isUniqueProducer && (tagMask & bitJunkOrDuplicate) != 0 && !mirrorDup && !colonyMirror) {
                tagMask = (tagMask & ~bitJunkOrDuplicate) | bitSuspiciousJei;
                uniqueProtected++;
            }

            if (mirrorDup) {
                mirrorCount++;
            }
            if ((tagMask & bitSuspiciousJei) != 0) {
                suspectCount++;
            }

            outArr[idx] = new RawRecipeRecord(
                cur.systemId(),
                cur.sourceKind(),
                cur.explicitId(),
                cur.machines(),
                curInputs,
                curOutputs,
                cur.recipeValues(),
                cur.sourceRef(),
                cur.systemTags(),
                DualTagClassifier.maskToTagSet(tagMask),
                tier,
                finalPhi,
                cur.semanticKey(),
                hasOpaque
            );
        }
        statsOut[0] = mirrorCount;
        statsOut[1] = suspectCount;
        statsOut[2] = uniqueProtected;
    }

    private static boolean[] detectMassSinks(
        RawRecipeRecord[] staged,
        Long2ObjectOpenHashMap<List<Integer>> groups
    ) {
        boolean[] flags = new boolean[staged.length];
        for (List<Integer> group : groups.values()) {
            if (group.size() < massSinkMinGroupSize) {
                continue;
            }
            int tagInputRecipes = 0;
            for (int idx : group) {
                for (RawIngredientSlot in : staged[idx].inputs()) {
                    if (in.tagKey().isPresent()) {
                        tagInputRecipes++;
                        break;
                    }
                }
            }
            if (tagInputRecipes * 2 >= group.size()) {
                continue;
            }
            Set<ComponentStackKey> distinctInputs = new HashSet<>(group.size() * 2);
            for (int idx : group) {
                for (RawIngredientSlot in : staged[idx].inputs()) {
                    if (!in.catalyst()) {
                        distinctInputs.addAll(in.candidates());
                    }
                }
            }
            if (distinctInputs.size() < group.size()) {
                continue;
            }
            for (int idx : group) {
                flags[idx] = true;
            }
        }
        return flags;
    }

    private static boolean hasOperatorPlaceholderSlot(RawRecipeRecord rec) {
        List<RawIngredientSlot> inputs = rec.inputs();
        for (int i = 0, inSz = inputs.size(); i < inSz; i++) {
            List<ComponentStackKey> cands = inputs.get(i).candidates();
            int csz = cands.size();
            if (csz == 0) {
                continue;
            }
            boolean allPlaceholders = true;
            for (int j = 0; j < csz; j++) {
                var loc = cands.get(j).location();
                boolean isPlaceholder = loc != null
                        && "minecraft".equals(loc.getNamespace())
                        && ("barrier".equals(loc.getPath()) || "structure_void".equals(loc.getPath()));
                if (!isPlaceholder) {
                    allPlaceholders = false;
                    break;
                }
            }
            if (allPlaceholders) {
                return true;
            }
        }
        return false;
    }

    private static boolean isColonyViewSystem(Namespace systemId) {
        String s = systemId.toString();
        return s.startsWith("jei:category/minecolonies/");
    }

    private static boolean isJeiFallback(RawRecipeRecord rec) {
        return "jei_fallback".equals(rec.sourceKind())
                || "jei".equalsIgnoreCase(rec.sourceKind())
                || rec.systemTags().contains(RecipeSystemTags.jeiFallback)
                || "jei".equals(rec.systemId().root());
    }

    /** Scale-invariant structural input proxy using each Cirrus StackType's standard unit quantity. */
    private static double estimateApparentUnitCost(RawRecipeRecord rec) {
        double cost = 1.0;
        List<RawIngredientSlot> inputs = rec.inputs();
        for (int i = 0, inSz = inputs.size(); i < inSz; i++) {
            RawIngredientSlot in = inputs.get(i);
            if (!in.catalyst()) {
                List<ComponentStackKey> cands = in.candidates();
                double qty = cands.isEmpty()
                        ? (double) in.amount()
                        : normalizedQuantity(cands.get(0), in.amount());
                cost += Math.min(1000.0, Math.max(1.0, qty));
            } else {
                cost += 0.25;
            }
        }
        return cost;
    }

    private static double normalizedQuantity(ComponentStackKey key, long rawAmount) {
        long unit = Math.max(1L, key.stackType().quantity());
        return (double) rawAmount / unit;
    }

    private static RawRecipeRecord applyPatch(RawRecipeRecord cur, JeiNormalizationPatch patch) {
        Set<Namespace> sysTags = new LinkedHashSet<>(cur.systemTags());
        sysTags.addAll(patch.systemTagsToAdd());

        List<MachineEntry> machines = new ArrayList<>(cur.machines());
        for (MachineEntry m : patch.requiredMachinesToAdd()) {
            if (!machines.contains(m)) {
                machines.add(m);
            }
        }

        List<RawIngredientSlot> inputs = new ArrayList<>(cur.inputs().size());
        for (int i = 0; i < cur.inputs().size(); i++) {
            RawIngredientSlot s = cur.inputs().get(i);
            if (patch.catalystSlotIndices().contains(i) && !s.catalyst()) {
                inputs.add(new RawIngredientSlot(s.tagKey(), s.candidates(), 0L, s.matchMode(), 0, 1));
            } else {
                inputs.add(s);
            }
        }

        EnumSet<CanonicalRecipeTag> cTags = cur.canonicalTags().isEmpty()
                ? EnumSet.noneOf(CanonicalRecipeTag.class)
                : EnumSet.copyOf(cur.canonicalTags());
        cTags.removeAll(patch.canonicalTagsToRemove());
        cTags.addAll(patch.canonicalTagsToAdd());

        RecipeEvidenceTier tier = patch.evidenceTierOverride() != null ? patch.evidenceTierOverride() : cur.evidenceTier();
        double phi = patch.fidelityOverride() != null ? patch.fidelityOverride() : cur.structuralFidelity();

        return new RawRecipeRecord(
            cur.systemId(),
            cur.sourceKind(),
            cur.explicitId(),
            machines,
            inputs,
            cur.outputs(),
            cur.recipeValues(),
            cur.sourceRef(),
            sysTags,
            cTags,
            tier,
            phi,
            cur.semanticKey(),
            cur.hasOpaqueConstraint()
        );
    }

    private static RawRecipeRecord applyEnrichment(RawRecipeRecord cur, RecipeMetadataEnricher.EnrichmentDelta delta) {
        Set<Namespace> sysTags = new LinkedHashSet<>(cur.systemTags());
        sysTags.addAll(delta.systemTagsToAdd());
        EnumSet<CanonicalRecipeTag> cTags = cur.canonicalTags().isEmpty()
                ? EnumSet.noneOf(CanonicalRecipeTag.class)
                : EnumSet.copyOf(cur.canonicalTags());
        cTags.removeAll(delta.canonicalTagsToRemove());
        cTags.addAll(delta.canonicalTagsToAdd());
        RecipeEvidenceTier tier = delta.evidenceTierOverride() != null ? delta.evidenceTierOverride() : cur.evidenceTier();
        double phi = delta.fidelityOverride() != null ? delta.fidelityOverride() : cur.structuralFidelity();
        return new RawRecipeRecord(
            cur.systemId(),
            cur.sourceKind(),
            cur.explicitId(),
            cur.machines(),
            cur.inputs(),
            cur.outputs(),
            cur.recipeValues(),
            cur.sourceRef(),
            sysTags,
            cTags,
            tier,
            phi,
            cur.semanticKey(),
            cur.hasOpaqueConstraint()
        );
    }
}
