package dev.vfyjxf.cirrus.planning.normalize;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.spi.RecipeMetadataEnricher;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeSemanticKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.planning.core.trust.FidelityScorer;
import dev.vfyjxf.cirrus.planning.core.trust.RecipeSemanticKeyBuilder;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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

    private record PackingPair(ComponentStackKey in, long inAmt, ComponentStackKey out, long outAmt) {}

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
        RecipeSemanticKey[] semKeys = new RecipeSemanticKey[total];
        String[] nativeFps = new String[total];
        double[] apparentCosts = new double[total];
        boolean[] isJeiFlags = new boolean[total];
        boolean[] isColonyFlags = new boolean[total];
        boolean[] hasExplicitFidelityOverride = new boolean[total];

        boolean hasPatches = !activePatches.isEmpty();
        boolean hasEnrichers = !activeEnrichers.isEmpty();
        int patchesApplied = 0;
        Set<String> jeiOutputKeys = new HashSet<>(Math.max(256, total / 4));
        Set<String> nativeOutputKeys = new HashSet<>(Math.max(256, total / 4));
        boolean anyJeiEmptyOut = false;
        boolean anyNativeEmptyOut = false;

        for (int idx = 0; idx < total; idx++) {
            RawRecipeRecord cur = rawRecords.get(idx);
            if (hasPatches) {
                for (JeiNormalizationPatch patch : activePatches) {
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
                for (RecipeMetadataEnricher enricher : activeEnrichers) {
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
            if (isJei) {
                if (outs.isEmpty()) {
                    anyJeiEmptyOut = true;
                } else {
                    for (int oi = 0; oi < outs.size(); oi++) {
                        jeiOutputKeys.add(outs.get(oi).resource().canonicalKey());
                    }
                }
            } else if (!cur.canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate)) {
                if (outs.isEmpty()) {
                    anyNativeEmptyOut = true;
                } else {
                    for (int oi = 0; oi < outs.size(); oi++) {
                        nativeOutputKeys.add(outs.get(oi).resource().canonicalKey());
                    }
                }
            }
        }

        // Parallel chunked SHA-256 semantic key + native I/O fingerprint computation (stateless per recipe, deterministic).
        // Only compute native ioFingerprint when every output also appears in at least one JEI record;
        // non-overlapping outputs can never produce an identical ioFingerprint.
        final boolean jeiHasEmptyOut = anyJeiEmptyOut;
        final boolean nativeHasEmptyOut = anyNativeEmptyOut;
        final int parallelThreshold = 4096;
        final int chunkSize = 2048;
        boolean useParallel = total >= parallelThreshold && Runtime.getRuntime().availableProcessors() > 1;
        RecipeSemanticKeyBuilder.SharedCache sharedKeyCache = useParallel ? new RecipeSemanticKeyBuilder.SharedCache() : null;
        RecipeSemanticKeyBuilder.BatchCache singleKeyCache = useParallel ? null : new RecipeSemanticKeyBuilder.BatchCache();
        if (useParallel) {
            int chunkCount = (total + chunkSize - 1) / chunkSize;
            IntStream.range(0, chunkCount).parallel().forEach(chunkIdx -> {
                int start = chunkIdx * chunkSize;
                int end = Math.min(total, start + chunkSize);
                RecipeSemanticKeyBuilder.BatchCache localKeyCache = new RecipeSemanticKeyBuilder.BatchCache(sharedKeyCache);
                for (int idx = start; idx < end; idx++) {
                    RawRecipeRecord cur = working[idx];
                    semKeys[idx] = cur.semanticKey().isPresent()
                            ? cur.semanticKey().get()
                            : RecipeSemanticKeyBuilder.build(cur, true, localKeyCache);
                    if (!isJeiFlags[idx]
                            && !cur.canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate)
                            && allOutputsInSet(cur, jeiOutputKeys, jeiHasEmptyOut)) {
                        nativeFps[idx] = RecipeSemanticKeyBuilder.ioFingerprint(cur, localKeyCache);
                    }
                }
            });
        } else {
            for (int idx = 0; idx < total; idx++) {
                RawRecipeRecord cur = working[idx];
                semKeys[idx] = cur.semanticKey().isPresent()
                        ? cur.semanticKey().get()
                        : RecipeSemanticKeyBuilder.build(cur, true, singleKeyCache);
                if (!isJeiFlags[idx]
                        && !cur.canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate)
                        && allOutputsInSet(cur, jeiOutputKeys, jeiHasEmptyOut)) {
                    nativeFps[idx] = RecipeSemanticKeyBuilder.ioFingerprint(cur, singleKeyCache);
                }
            }
        }
        jeiOutputKeys.clear();

        Set<String> nativeIoFingerprints = new HashSet<>(Math.max(64, total / 8));
        Map<Namespace, Integer> systemRecipeCount = new HashMap<>(512);
        Map<Namespace, Integer> systemMissingIdCount = new HashMap<>(512);
        Map<ComponentStackKey, List<FidelityScorer.SiblingSample>> siblingSamplesByOut = new HashMap<>(Math.max(256, total / 4));
        Map<ComponentStackKey, Integer> producerCountByOut = new HashMap<>(Math.max(256, total / 4));
        Map<ComponentStackKey, Integer> nonColonyProducerCountByOut = new HashMap<>(Math.max(256, total / 4));
        Object2IntOpenHashMap<Namespace> massSinkSysIds = new Object2IntOpenHashMap<>(256);
        massSinkSysIds.defaultReturnValue(-1);
        int nextMassSinkSysId = 0;
        Object2IntOpenHashMap<ComponentStackKey> massSinkOutIds = new Object2IntOpenHashMap<>(Math.max(256, total / 4));
        massSinkOutIds.defaultReturnValue(-1);
        int nextMassSinkOutId = 0;
        Long2IntOpenHashMap massSinkCounts = new Long2IntOpenHashMap(Math.max(256, total / 2));
        boolean anyMassSinkCandidate = false;
        Set<PackingPair> singlePairs = new HashSet<>(Math.max(256, total / 8));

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

            systemRecipeCount.merge(cur.systemId(), 1, Integer::sum);
            if (cur.explicitId().isEmpty()) {
                systemMissingIdCount.merge(cur.systemId(), 1, Integer::sum);
            }

            double apparentUnitCost = apparentCosts[idx];
            boolean feasibleAnchor = !cur.hasOpaqueConstraint()
                    && !cur.canonicalTags().contains(CanonicalRecipeTag.junkOrDuplicate)
                    && !cur.systemTags().contains(RecipeSystemTags.displayOnly);
            boolean isColonyView = isColonyFlags[idx];
            if (!cur.outputs().isEmpty() && !cur.inputs().isEmpty()) {
                Namespace sys = cur.systemId();
                int sysId = massSinkSysIds.getInt(sys);
                if (sysId < 0) {
                    sysId = nextMassSinkSysId++;
                    massSinkSysIds.put(sys, sysId);
                }
                ComponentStackKey outKey = cur.outputs().get(0).resource();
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
            RecipeSemanticKey semKey = semKeys[idx];
            for (RawOutputSlot out : cur.outputs()) {
                producerCountByOut.merge(out.resource(), 1, Integer::sum);
                if (!isColonyView) {
                    nonColonyProducerCountByOut.merge(out.resource(), 1, Integer::sum);
                }
                double normalizedOut = normalizedQuantity(out.resource(), out.amount());
                siblingSamplesByOut.computeIfAbsent(out.resource(), k -> new ArrayList<>(2))
                        .add(
                            new FidelityScorer.SiblingSample(
                                semKey.lineageGroup(),
                                cur.evidenceTier(),
                                apparentUnitCost / Math.max(1e-6, normalizedOut),
                                feasibleAnchor
                            )
                        );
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
        Map<ComponentStackKey, FidelityScorer.SiblingAnchor> anchorByOut = new HashMap<>(siblingSamplesByOut.size() * 2);
        for (var entry : siblingSamplesByOut.entrySet()) {
            anchorByOut.put(entry.getKey(), FidelityScorer.computeSiblingAnchor(entry.getValue()));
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
            IntStream.range(0, chunkCount).parallel().forEach(chunkIdx -> {
                int start = chunkIdx * chunkSize;
                int end = Math.min(total, start + chunkSize);
                RecipeSemanticKeyBuilder.BatchCache localKeyCache = new RecipeSemanticKeyBuilder.BatchCache(sharedKeyCache);
                DualTagClassifier.LexicalCache localLexCache = new DualTagClassifier.LexicalCache(sharedLexCache);
                normalizePass2Range(
                    start,
                    end,
                    working,
                    semKeys,
                    apparentCosts,
                    isJeiFlags,
                    isColonyFlags,
                    hasExplicitFidelityOverride,
                    massSinkFlags,
                    hasNativeFingerprints,
                    nativeIoFingerprints,
                    nativeOutputKeys,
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
                semKeys,
                apparentCosts,
                isJeiFlags,
                isColonyFlags,
                hasExplicitFidelityOverride,
                massSinkFlags,
                hasNativeFingerprints,
                nativeIoFingerprints,
                nativeOutputKeys,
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

    private static boolean allOutputsInSet(RawRecipeRecord rec, Set<String> keys, boolean allowEmpty) {
        List<RawOutputSlot> outs = rec.outputs();
        int sz = outs.size();
        if (sz == 0) {
            return allowEmpty;
        }
        for (int i = 0; i < sz; i++) {
            if (!keys.contains(outs.get(i).resource().canonicalKey())) {
                return false;
            }
        }
        return true;
    }

    private static void normalizePass2Range(
        int start,
        int end,
        RawRecipeRecord[] working,
        RecipeSemanticKey[] semKeys,
        double[] apparentCosts,
        boolean[] isJeiFlags,
        boolean[] isColonyFlags,
        boolean[] hasExplicitFidelityOverride,
        boolean[] massSinkFlags,
        boolean hasNativeFingerprints,
        Set<String> nativeIoFingerprints,
        Set<String> nativeOutputKeys,
        boolean nativeHasEmptyOut,
        Map<Namespace, Integer> systemRecipeCount,
        Map<Namespace, Integer> systemMissingIdCount,
        Map<ComponentStackKey, Integer> producerCountByOut,
        Map<ComponentStackKey, Integer> nonColonyProducerCountByOut,
        Map<ComponentStackKey, FidelityScorer.SiblingAnchor> anchorByOut,
        Set<PackingPair> singlePairs,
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
                    && allOutputsInSet(cur, nativeOutputKeys, nativeHasEmptyOut)
                    && nativeIoFingerprints.contains(RecipeSemanticKeyBuilder.ioFingerprint(cur, keyCache));

            int sysTotal = systemRecipeCount.getOrDefault(cur.systemId(), 1);
            int sysMissing = systemMissingIdCount.getOrDefault(cur.systemId(), 0);
            double missingIdRatio = (double) sysMissing / Math.max(1, sysTotal);

            double srcQuality = switch (cur.evidenceTier()) {
                case tierA -> 1.0;
                case tierB -> 0.85;
                case tierC -> missingIdRatio > 0.90 && sysTotal > 20 ? 0.45 : 0.68;
            };
            double inComplete = cur.inputs().isEmpty() ? 0.10 : 1.0;
            double outComplete = cur.outputs().isEmpty() ? 0.0 : (cur.outputs().size() >= 4 && isJei ? 0.35 : 1.0);
            double gateDesc = cur.hasOpaqueConstraint()
                    ? 0.25
                    : (isJei && cur.machines().isEmpty() && !cur.systemTags().contains(RecipeSystemTags.handOperable) ? 0.55 : 0.95);
            double repro = cur.evidenceTier() == RecipeEvidenceTier.tierA ? 1.0 : 0.60;

            FidelityScorer.StructuralFeatures feats = new FidelityScorer.StructuralFeatures(
                srcQuality,
                inComplete,
                outComplete,
                gateDesc,
                repro
            );

            double apparentTotal = apparentCosts[idx];
            double minPhi = 1.0;
            boolean anySuspect = false;
            boolean isUniqueProducer = false;
            for (RawOutputSlot out : cur.outputs()) {
                if (producerCountByOut.getOrDefault(out.resource(), 0) == 1) {
                    isUniqueProducer = true;
                }
                FidelityScorer.SiblingAnchor anchor = anchorByOut.getOrDefault(out.resource(), FidelityScorer.SiblingAnchor.none);
                double normalizedOut = normalizedQuantity(out.resource(), out.amount());
                FidelityScorer.FidelityAssessment assessment = FidelityScorer.assess(
                    feats,
                    cur.evidenceTier(),
                    apparentTotal / Math.max(1e-6, normalizedOut),
                    cur.hasOpaqueConstraint() || cur.outputs().isEmpty(),
                    anchor
                );
                if (assessment.phiStruct() < minPhi) {
                    minPhi = assessment.phiStruct();
                }
                if (assessment.suspect()) {
                    anySuspect = true;
                }
            }

            // Respect explicit patch/enricher fidelity overrides, as well as verified tierB overrides.
            double finalPhi;
            if (hasExplicitFidelityOverride[idx]) {
                finalPhi = cur.structuralFidelity();
            } else if (cur.evidenceTier() == RecipeEvidenceTier.tierB && cur.structuralFidelity() >= 0.85) {
                finalPhi = cur.structuralFidelity();
            } else {
                finalPhi = minPhi;
            }
            boolean suspectJei = isJei
                    && (hasExplicitFidelityOverride[idx]
                            ? finalPhi < FidelityScorer.defaultSuspectThreshold
                            : (anySuspect || finalPhi < FidelityScorer.defaultSuspectThreshold));

            boolean hasReversePacking = false;
            if (cur.inputs().size() == 1 && cur.outputs().size() == 1) {
                RawIngredientSlot in = cur.inputs().get(0);
                RawOutputSlot o = cur.outputs().get(0);
                if (!in.catalyst() && in.candidates().size() == 1 && !in.candidates().get(0).equals(o.resource())) {
                    hasReversePacking = singlePairs.contains(
                        new PackingPair(o.resource(), o.amount(), in.candidates().get(0), in.amount())
                    );
                }
            }

            EnumSet<CanonicalRecipeTag> finalTags = DualTagClassifier
                    .classifyTags(cur, mirrorDup, suspectJei, hasReversePacking, lexicalCache);

            if (massSinkFlags[idx]) {
                finalTags.remove(CanonicalRecipeTag.normalProduction);
                finalTags.add(CanonicalRecipeTag.recycling);
            }

            // JEI display categories that embed operator placeholders (e.g. minecraft:barrier or
            // structure_void as mode-skip icons in Industrial Foregoing stonework factory) are not
            // valid survival stoichiometries; mark as junkOrDuplicate when alternatives exist.
            if (isJei && hasOperatorPlaceholderSlot(cur)) {
                finalTags.remove(CanonicalRecipeTag.normalProduction);
                finalTags.add(CanonicalRecipeTag.junkOrDuplicate);
            }

            boolean colonyMirror = false;
            if (isColonyFlags[idx] && !cur.outputs().isEmpty()) {
                ComponentStackKey primaryOut = cur.outputs().get(0).resource();
                if (nonColonyProducerCountByOut.getOrDefault(primaryOut, 0) > 0) {
                    colonyMirror = true;
                    finalTags.remove(CanonicalRecipeTag.normalProduction);
                    finalTags.add(CanonicalRecipeTag.junkOrDuplicate);
                } else {
                    finalTags.remove(CanonicalRecipeTag.normalProduction);
                    finalTags.add(CanonicalRecipeTag.variantSwap);
                }
            }

            // Unique producer safety net: never silently drop the sole producer as junk;
            // keep it inspectable as suspiciousJei so planner produces conditional verification.
            if (isUniqueProducer && finalTags.contains(CanonicalRecipeTag.junkOrDuplicate) && !mirrorDup && !colonyMirror) {
                finalTags.remove(CanonicalRecipeTag.junkOrDuplicate);
                finalTags.add(CanonicalRecipeTag.suspiciousJei);
                uniqueProtected++;
            }

            if (mirrorDup) {
                mirrorCount++;
            }
            if (finalTags.contains(CanonicalRecipeTag.suspiciousJei)) {
                suspectCount++;
            }

            outArr[idx] = new RawRecipeRecord(
                cur.systemId(),
                cur.sourceKind(),
                cur.explicitId(),
                cur.machines(),
                cur.inputs(),
                cur.outputs(),
                cur.recipeValues(),
                cur.sourceRef(),
                cur.systemTags(),
                finalTags,
                cur.evidenceTier(),
                finalPhi,
                Optional.of(semKeys[idx]),
                cur.hasOpaqueConstraint()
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
        for (RawIngredientSlot in : rec.inputs()) {
            if (in.candidates().isEmpty()) {
                continue;
            }
            boolean allPlaceholders = true;
            for (ComponentStackKey cand : in.candidates()) {
                var loc = cand.location();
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
        for (RawIngredientSlot in : rec.inputs()) {
            if (!in.catalyst()) {
                double qty = in.candidates().isEmpty()
                        ? (double) in.amount()
                        : normalizedQuantity(in.candidates().get(0), in.amount());
                cost += Math.min(1000.0, qty);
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
