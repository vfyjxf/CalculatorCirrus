package dev.vfyjxf.cirrus.planning.core.graph;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.GraphCompilationStats;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeGraphCompiler;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmission;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmissionPolicy;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.PlanningTagKeys;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.SlotResourcePredicate;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeSemanticKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.planning.core.lang.Fnv1a64;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;

public final class DefaultRecipeGraphCompiler implements RecipeGraphCompiler {

    public static final long maxSensibleAmount = 1_000_000_000L;
    private static final int jeiMultiOutputSplitThreshold = 4;
    private static final int massSinkThreshold = 64;

    public DefaultRecipeGraphCompiler() {}

    @Override
    public IndexedRecipeGraph compile(RawRecipeCatalogSnapshot rawCatalog, SystemAdmissionPolicy policy) {
        Objects.requireNonNull(rawCatalog, "rawCatalog");
        Objects.requireNonNull(policy, "policy");

        int totalRaw = rawCatalog.recipes().size();
        int excludedInvalid = 0;
        int excludedDisplay = 0;
        int excludedByPolicy = 0;
        int excludedInsane = 0;
        int excludedNoInputs = 0;
        int[] normalizedIds = new int[1];

        Map<Namespace, SystemAdmission> admissionCache = new HashMap<>(512);
        Map<Namespace, MachineCapabilityId> capabilityCache = new HashMap<>(512);
        Map<Namespace, Map<List<MachineEntry>, List<MachineEntry>>> orderedMachineCache = new HashMap<>(256);
        Map<Namespace, String> nsStringCache = new HashMap<>(512);
        Map<TagKey<?>, String> tagStringCache = new HashMap<>(512);
        ResourceDictionary.Builder dictBuilder = new ResourceDictionary.Builder();
        IdentityHashMap<List<ComponentStackKey>, int[]> rawCandListCache = new IdentityHashMap<>(2048);
        Object2ObjectOpenHashMap<RawCandListKey, int[]> rawCandByContent = new Object2ObjectOpenHashMap<>(2048);
        List<StageRecord> staged = new ArrayList<>(totalRaw);

        for (RawRecipeRecord raw : rawCatalog.recipes()) {
            if (raw == null) {
                excludedInvalid++;
                continue;
            }
            SystemAdmission sysAdm = admissionCache
                    .computeIfAbsent(raw.systemId(), s -> policy.classify(s, raw.sourceKind()));
            if (sysAdm == SystemAdmission.excludedDisplay) {
                excludedDisplay++;
                continue;
            }
            SystemAdmission recAdm = policy.classifyRecipe(raw);
            if (recAdm == SystemAdmission.excludedDisplay) {
                excludedByPolicy++;
                continue;
            }
            if (raw.systemTags().contains(RecipeSystemTags.optIn) && sysAdm == SystemAdmission.enabled) {
                admissionCache.put(raw.systemId(), SystemAdmission.optInOnly);
            }
            List<RawOutputSlot> rawOutputs = raw.outputs();
            int rawOutSize = rawOutputs.size();
            if (rawOutSize == 0) {
                excludedInvalid++;
                continue;
            }

            // Merge outputs by normalized ResourceKey (zero-map fast path for common single-output recipes).
            boolean invalid = false;
            boolean insane = false;
            int[] outTempIds;
            long[] outAmounts;
            if (rawOutSize == 1) {
                RawOutputSlot out = rawOutputs.get(0);
                if (out == null || out.amount() <= 0L) {
                    excludedInvalid++;
                    continue;
                }
                if (out.amount() > maxSensibleAmount) {
                    excludedInsane++;
                    continue;
                }
                int resTempId = dictBuilder.internRaw(out.resource(), normalizedIds);
                if (resTempId < 0) {
                    excludedInvalid++;
                    continue;
                }
                outTempIds = new int[]{resTempId};
                outAmounts = new long[]{out.amount()};
            } else {
                Int2LongLinkedOpenHashMap mergedOuts = new Int2LongLinkedOpenHashMap(rawOutSize * 2);
                for (int oi = 0; oi < rawOutSize; oi++) {
                    RawOutputSlot out = rawOutputs.get(oi);
                    if (out == null || out.amount() <= 0L) {
                        invalid = true;
                        break;
                    }
                    if (out.amount() > maxSensibleAmount) {
                        insane = true;
                        break;
                    }
                    int resTempId = dictBuilder.internRaw(out.resource(), normalizedIds);
                    if (resTempId < 0) {
                        invalid = true;
                        break;
                    }
                    long sum = SafeMath.addSaturating(mergedOuts.get(resTempId), out.amount());
                    if (sum > maxSensibleAmount) {
                        insane = true;
                        break;
                    }
                    mergedOuts.put(resTempId, sum);
                }
                if (insane) {
                    excludedInsane++;
                    continue;
                }
                if (invalid || mergedOuts.isEmpty()) {
                    excludedInvalid++;
                    continue;
                }
                int mSz = mergedOuts.size();
                outTempIds = new int[mSz];
                outAmounts = new long[mSz];
                int mi = 0;
                var it = mergedOuts.int2LongEntrySet().fastIterator();
                while (it.hasNext()) {
                    var oe = it.next();
                    outTempIds[mi] = oe.getIntKey();
                    outAmounts[mi] = oe.getLongValue();
                    mi++;
                }
            }

            // Parse input slots.
            List<RawIngredientSlot> rawInputs = raw.inputs();
            int rawInSize = rawInputs.size();
            List<TempInput> parsedInputs = new ArrayList<>(rawInSize);
            List<TempCat> parsedCats = null;
            for (int ii = 0; ii < rawInSize; ii++) {
                RawIngredientSlot in = rawInputs.get(ii);
                if (in == null || (in.candidates().isEmpty() && in.predicate().isEmpty())) {
                    invalid = true;
                    break;
                }
                if (in.amount() < 0L) {
                    invalid = true;
                    break;
                }
                if (in.amount() > maxSensibleAmount) {
                    insane = true;
                    break;
                }
                SlotResourcePredicate slotPred = in.predicate().orElse(null);
                List<ComponentStackKey> rawCands = in.candidates();
                int[] candTempIds;
                int cSz = rawCands.size();
                if (cSz == 0) {
                    candTempIds = emptyIntArray;
                } else if (cSz == 1) {
                    int tid = dictBuilder.internRaw(rawCands.get(0), normalizedIds);
                    if (tid < 0) {
                        candTempIds = emptyIntArray;
                    } else {
                        candTempIds = new int[]{tid};
                    }
                    if (candTempIds.length == 0 && slotPred == null) {
                        invalid = true;
                        break;
                    }
                } else {
                    candTempIds = rawCandListCache.get(rawCands);
                    if (candTempIds == null) {
                        RawCandListKey contentKey = new RawCandListKey(rawCands);
                        candTempIds = rawCandByContent.get(contentKey);
                        if (candTempIds == null) {
                            int[] buf = new int[cSz];
                            int validCount = 0;
                            for (int ci = 0; ci < cSz; ci++) {
                                int tid = dictBuilder.internRaw(rawCands.get(ci), normalizedIds);
                                if (tid >= 0) {
                                    buf[validCount++] = tid;
                                }
                            }
                            candTempIds = validCount == buf.length ? buf : Arrays.copyOf(buf, validCount);
                            rawCandByContent.put(contentKey, candTempIds);
                        }
                        rawCandListCache.put(rawCands, candTempIds);
                    }
                    if (candTempIds.length == 0 && slotPred == null) {
                        invalid = true;
                        break;
                    }
                }
                if (in.amount() == 0L) {
                    // Explicit non-consumed catalyst slot from runtime notConsumed() or durability clause.
                    if (in.durabilityCostPerBatch() > 0 || in.maxDurability() > 0) {
                        if (parsedCats == null) {
                            parsedCats = new ArrayList<>(2);
                        }
                        parsedCats.add(new TempCat(candTempIds, in.durabilityCostPerBatch(), in.maxDurability(), slotPred));
                    } else {
                        invalid = true;
                        break;
                    }
                    continue;
                }
                if (in.durabilityCostPerBatch() > 0 && in.maxDurability() > 0) {
                    if (parsedCats == null) {
                        parsedCats = new ArrayList<>(2);
                    }
                    parsedCats.add(new TempCat(candTempIds, in.durabilityCostPerBatch(), in.maxDurability(), slotPred));
                    continue;
                }
                parsedInputs.add(new TempInput(in.tagKey().orElse(null), candTempIds, in.amount(), in.matchMode(), slotPred));
            }
            if (insane) {
                excludedInsane++;
                continue;
            }
            if (invalid) {
                excludedInvalid++;
                continue;
            }

            RecipeAdvisory baseAdvisory = policy.advisoryOf(raw);
            MachineCapabilityId cap = capabilityCache.computeIfAbsent(raw.systemId(), policy::capabilityOf);
            List<MachineEntry> orderedMachines = orderedMachineCache
                    .computeIfAbsent(raw.systemId(), ignored -> new HashMap<>(4))
                    .computeIfAbsent(raw.machines(), m -> policy.orderMachinesForCapability(raw.systemId(), m));
            boolean hand = MachineCapabilityGroups
                    .isHandCraftable(raw.systemId(), raw.systemTags(), orderedMachines, parsedInputs.size());
            @Nullable
            ResourceLocation explicitId = raw.explicitId().orElse(null);
            List<TempCat> effectiveCats = parsedCats == null ? List.of() : parsedCats;

            // JEI cycling-output display slots (>= 4 distinct outputs) represent alternatives, not co-production.
            boolean isJeiSource = raw.systemTags().contains(RecipeSystemTags.jeiFallback)
                    || "jei".equalsIgnoreCase(raw.sourceKind())
                    || "jei_fallback".equalsIgnoreCase(raw.sourceKind())
                    || "jei".equals(raw.systemId().root());
            if (isJeiSource && outTempIds.length >= jeiMultiOutputSplitThreshold) {
                RecipeAdvisory splitAdv = RecipeAdvisory.max(baseAdvisory, RecipeAdvisory.discouraged);
                for (int oi = 0; oi < outTempIds.length; oi++) {
                    StageRecord sr = buildStageRecord(
                        raw.systemId(),
                        explicitId,
                        raw.sourceRef(),
                        splitAdv,
                        cap,
                        orderedMachines,
                        hand,
                        raw.recipeValues(),
                        raw.systemTags(),
                        raw.canonicalTags(),
                        raw.evidenceTier(),
                        raw.structuralFidelity(),
                        raw.semanticKey().orElse(null),
                        parsedInputs,
                        effectiveCats,
                        new int[]{outTempIds[oi]},
                        new long[]{outAmounts[oi]}
                    );
                    if (sr == null) {
                        excludedNoInputs++;
                    } else {
                        staged.add(sr);
                    }
                }
            } else {
                StageRecord sr = buildStageRecord(
                    raw.systemId(),
                    explicitId,
                    raw.sourceRef(),
                    baseAdvisory,
                    cap,
                    orderedMachines,
                    hand,
                    raw.recipeValues(),
                    raw.systemTags(),
                    raw.canonicalTags(),
                    raw.evidenceTier(),
                    raw.structuralFidelity(),
                    raw.semanticKey().orElse(null),
                    parsedInputs,
                    effectiveCats,
                    outTempIds,
                    outAmounts
                );
                if (sr == null) {
                    excludedNoInputs++;
                } else {
                    staged.add(sr);
                }
            }
        }
        rawCandListCache.clear();
        rawCandByContent.clear();
        orderedMachineCache.clear();

        Set<ComponentStackKey> normalizedUnresolved = new TreeSet<>(rawCatalog.unresolvedOutputs());

        // Freeze ResourceDictionary -> canonical dense int IDs 0..R-1.
        ResourceDictionary.Built builtDict = dictBuilder.freeze();
        ResourceDictionary dict = builtDict.dictionary();
        int[] perm = builtDict.oldToCanonical();

        // Pre-intern candidate lists and string caches sequentially so canonicalize() can run read-only in parallel.
        int stagedCount = staged.size();
        CandidateTable.Builder candBuilder = new CandidateTable.Builder(dict.size());
        Reference2IntOpenHashMap<int[]> tempCandToListId = new Reference2IntOpenHashMap<>(2048);
        tempCandToListId.defaultReturnValue(-1);
        for (int i = 0; i < stagedCount; i++) {
            StageRecord sr = staged.get(i);
            nsStringCache.computeIfAbsent(sr.systemId, Namespace::toString);
            if (sr.capability != null) {
                nsStringCache.computeIfAbsent(sr.capability.id(), Namespace::toString);
            }
            List<TempInput> ins = sr.inputs;
            for (int j = 0, sz = ins.size(); j < sz; j++) {
                TempInput ti = ins.get(j);
                if (ti.tag != null) {
                    tagStringCache.computeIfAbsent(ti.tag, PlanningTagKeys::canonicalString);
                }
                internTempCand(ti.cands, perm, dict, candBuilder, tempCandToListId);
            }
            List<TempCat> cats = sr.cats;
            for (int j = 0, sz = cats.size(); j < sz; j++) {
                internTempCand(cats.get(j).cands, perm, dict, candBuilder, tempCandToListId);
            }
        }

        // Remap staged records to canonical resource IDs and compute FNV-1a keys.
        CanonicalRecord[] rawCanonical = new CanonicalRecord[stagedCount];
        if (stagedCount >= 4096) {
            int chunkSize = 2048;
            int chunks = (stagedCount + chunkSize - 1) / chunkSize;
            IntStream.range(0, chunks).parallel().forEach(chunk -> {
                int start = chunk * chunkSize;
                int end = Math.min(start + chunkSize, stagedCount);
                for (int i = start; i < end; i++) {
                    rawCanonical[i] = canonicalize(
                        staged.get(i),
                        perm,
                        dict,
                        candBuilder,
                        tempCandToListId,
                        nsStringCache,
                        tagStringCache
                    );
                }
            });
        } else {
            for (int i = 0; i < stagedCount; i++) {
                rawCanonical[i] = canonicalize(
                    staged.get(i),
                    perm,
                    dict,
                    candBuilder,
                    tempCandToListId,
                    nsStringCache,
                    tagStringCache
                );
            }
        }
        staged.clear();
        tempCandToListId.clear();
        nsStringCache.clear();
        tagStringCache.clear();

        // Deterministic sort and deduplication (pure function of the input record set).
        // Partition by sorted systemId first so each system bucket sorts independently without systemId comparisons.
        CanonicalRecord[] sortedRecords;
        if (rawCanonical.length >= 8192) {
            Namespace[] distinctSys = admissionCache.keySet().toArray(new Namespace[0]);
            Arrays.sort(distinctSys);
            Object2IntOpenHashMap<Namespace> sysOrder = new Object2IntOpenHashMap<>(distinctSys.length * 2);
            sysOrder.defaultReturnValue(-1);
            for (int si = 0; si < distinctSys.length; si++) {
                sysOrder.put(distinctSys[si], si);
            }
            int sysCount = distinctSys.length;
            int[] bucketCounts = new int[sysCount];
            int[] recSysIdx = new int[rawCanonical.length];
            for (int i = 0; i < rawCanonical.length; i++) {
                int sIdx = sysOrder.getInt(rawCanonical[i].systemId);
                recSysIdx[i] = sIdx;
                bucketCounts[sIdx]++;
            }
            int[] bucketStart = new int[sysCount + 1];
            for (int si = 0; si < sysCount; si++) {
                bucketStart[si + 1] = bucketStart[si] + bucketCounts[si];
            }
            CanonicalRecord[] bucketed = new CanonicalRecord[rawCanonical.length];
            int[] bucketCur = Arrays.copyOf(bucketStart, sysCount);
            for (int i = 0; i < rawCanonical.length; i++) {
                bucketed[bucketCur[recSysIdx[i]]++] = rawCanonical[i];
            }
            sortedRecords = bucketed;
            final CanonicalRecord[] toSort = sortedRecords;
            IntStream.range(0, sysCount).parallel().forEach(si -> {
                int s = bucketStart[si];
                int e = bucketStart[si + 1];
                int len = e - s;
                if (len >= 8192) {
                    Arrays.parallelSort(toSort, s, e, CanonicalRecord::compareWithinSystem);
                } else if (len > 1) {
                    Arrays.sort(toSort, s, e, CanonicalRecord::compareWithinSystem);
                }
            });
        } else {
            sortedRecords = rawCanonical;
            Arrays.sort(sortedRecords, CanonicalRecord::compareCanonical);
        }

        List<CanonicalRecord> deduped = new ArrayList<>(sortedRecords.length);
        int deduplicated = 0;
        boolean anyHashSalted = false;
        Map<Namespace, Long2ObjectOpenHashMap<Object>> hashBucketsBySystem = new HashMap<>(Math.max(16, admissionCache.size() * 2));

        for (int i = 0; i < sortedRecords.length; i++) {
            CanonicalRecord cr = sortedRecords[i];
            Long2ObjectOpenHashMap<Object> byHash = hashBucketsBySystem
                    .computeIfAbsent(cr.systemId, ignored -> new Long2ObjectOpenHashMap<>(64));
            Object bucket = byHash.get(cr.structuralHash64);
            if (bucket == null) {
                byHash.put(cr.structuralHash64, cr);
                deduped.add(cr);
                continue;
            }
            boolean duplicate = false;
            if (bucket instanceof CanonicalRecord existing) {
                duplicate = cr.sameStructure(existing) && Objects.equals(cr.explicitId, existing.explicitId);
            } else {
                @SuppressWarnings("unchecked")
                List<CanonicalRecord> list = (List<CanonicalRecord>) bucket;
                for (int bi = 0; bi < list.size(); bi++) {
                    CanonicalRecord existing = list.get(bi);
                    if (cr.sameStructure(existing) && Objects.equals(cr.explicitId, existing.explicitId)) {
                        duplicate = true;
                        break;
                    }
                }
            }
            if (duplicate) {
                deduplicated++;
                continue;
            }
            // Guarantee INV-02 even on theoretical 64-bit FNV collision with different structure.
            long finalHash = cr.structuralHash64;
            int salt = 1;
            while (hasKeyCollision(byHash, cr.explicitId, finalHash)) {
                finalHash = Fnv1a64.mixString(cr.structuralHash64, "|#" + salt++);
            }
            if (finalHash != cr.structuralHash64) {
                cr = cr.withFinalHash(finalHash);
                anyHashSalted = true;
            }
            addToHashBucket(byHash, finalHash, cr);
            deduped.add(cr);
        }
        hashBucketsBySystem.clear();

        // Final sort by CompiledRecipeKey for deterministic compactId assignment.
        // Skip redundant O(N log N) TimSort when no 64-bit hash collision was salted (deduped is already key-ordered).
        if (anyHashSalted) {
            deduped.sort(Comparator.comparing(cr -> cr.key));
        }

        // Generic tag-driven mirror/duplicate exclusion (zero hardcoded mod names):
        // recipes marked as junkOrDuplicate are excluded when a clean producer exists for their primary output;
        // if no clean producer exists, keep them as discouraged so unique items remain reachable.
        boolean[] hasNonMirrorProducer = new boolean[dict.size()];
        for (CanonicalRecord cr : deduped) {
            if (!cr.canonicalTags.contains(CanonicalRecipeTag.junkOrDuplicate)) {
                for (int outRes : cr.outRes) {
                    hasNonMirrorProducer[outRes] = true;
                }
            }
        }
        List<CanonicalRecord> finalRecords = new ArrayList<>(deduped.size());
        for (CanonicalRecord cr : deduped) {
            if (cr.canonicalTags.contains(CanonicalRecipeTag.junkOrDuplicate)) {
                if (cr.outRes.length > 0 && hasNonMirrorProducer[cr.outRes[0]]) {
                    excludedByPolicy++;
                    continue;
                }
                cr = cr.withAdvisory(RecipeAdvisory.max(cr.advisory, RecipeAdvisory.discouraged));
            }
            finalRecords.add(cr);
        }

        CandidateTable candTable = candBuilder.freeze(dict);
        int n = finalRecords.size();
        int rCount = dict.size();

        CompiledRecipeKey[] recipeKeys = new CompiledRecipeKey[n];
        byte[] roles = new byte[n];
        byte[] advisories = new byte[n];
        long[] sourceRefs = new long[n];
        boolean[] handCraftable = new boolean[n];
        MachineCapabilityId[] capabilities = new MachineCapabilityId[n];
        @SuppressWarnings("unchecked")
        List<MachineEntry>[] compatMachines = (List<MachineEntry>[]) new List<?>[n];
        @SuppressWarnings("unchecked")
        Map<Namespace, Double>[] recipeValues = (Map<Namespace, Double>[]) new Map<?, ?>[n];
        @SuppressWarnings("unchecked")
        Set<Namespace>[] systemTags = (Set<Namespace>[]) new Set<?>[n];
        @SuppressWarnings("unchecked")
        Set<CanonicalRecipeTag>[] canonicalTags = (Set<CanonicalRecipeTag>[]) new Set<?>[n];
        RecipeEvidenceTier[] evidenceTiers = new RecipeEvidenceTier[n];
        double[] structuralFidelities = new double[n];
        @Nullable
        RecipeSemanticKey[] semanticKeys = new RecipeSemanticKey[n];

        int totalIn = 0, totalCat = 0, totalOut = 0;
        for (CanonicalRecord cr : finalRecords) {
            totalIn += cr.inCandList.length;
            totalCat += cr.catCandList.length;
            totalOut += cr.outRes.length;
        }

        int[] inStart = new int[n + 1];
        int[] inSlotIndex = new int[totalIn];
        int[] inCandList = new int[totalIn];
        long[] inAmount = new long[totalIn];
        byte[] inMatchMode = new byte[totalIn];
        @Nullable
        TagKey<?>[] inTag = new TagKey<?>[totalIn];
        @Nullable
        SlotResourcePredicate[] inPredicate = new SlotResourcePredicate[totalIn];

        int[] catStart = new int[n + 1];
        int[] catSlotIndex = new int[totalCat];
        int[] catCandList = new int[totalCat];
        int[] catDurCost = new int[totalCat];
        int[] catMaxDur = new int[totalCat];
        @Nullable
        SlotResourcePredicate[] catPredicate = new SlotResourcePredicate[totalCat];

        int[] outStart = new int[n + 1];
        int[] outRes = new int[totalOut];
        long[] outAmount = new long[totalOut];

        Map<Integer, Map<Integer, Long>> selfAmpSeedsByRecipe = new HashMap<>();

        int inCur = 0, catCur = 0, outCur = 0;
        for (int r = 0; r < n; r++) {
            CanonicalRecord cr = finalRecords.get(r);
            recipeKeys[r] = cr.key;
            roles[r] = (byte) RecipeRole.standardProduction.ordinal();
            advisories[r] = (byte) cr.advisory.ordinal();
            sourceRefs[r] = cr.sourceRef;
            handCraftable[r] = cr.handCraftable;
            capabilities[r] = cr.capability;
            compatMachines[r] = cr.orderedMachines;
            recipeValues[r] = cr.recipeValues;
            systemTags[r] = cr.systemTags;
            canonicalTags[r] = cr.canonicalTags;
            evidenceTiers[r] = cr.evidenceTier;
            structuralFidelities[r] = cr.structuralFidelity;
            semanticKeys[r] = cr.semanticKey;

            inStart[r] = inCur;
            for (int i = 0; i < cr.inCandList.length; i++) {
                inSlotIndex[inCur] = i;
                inCandList[inCur] = cr.inCandList[i];
                inAmount[inCur] = cr.inAmount[i];
                inMatchMode[inCur] = cr.inMatchMode[i];
                inTag[inCur] = cr.inTag[i];
                inPredicate[inCur] = cr.inPredicate[i];
                inCur++;
            }

            catStart[r] = catCur;
            for (int i = 0; i < cr.catCandList.length; i++) {
                catSlotIndex[catCur] = i;
                catCandList[catCur] = cr.catCandList[i];
                catDurCost[catCur] = cr.catDurCost[i];
                catMaxDur[catCur] = cr.catMaxDur[i];
                catPredicate[catCur] = cr.catPredicate[i];
                catCur++;
            }

            outStart[r] = outCur;
            for (int i = 0; i < cr.outRes.length; i++) {
                outRes[outCur] = cr.outRes[i];
                outAmount[outCur] = cr.outAmount[i];
                outCur++;
            }

            if (cr.selfAmpSeeds != null && !cr.selfAmpSeeds.isEmpty()) {
                selfAmpSeedsByRecipe.put(r, cr.selfAmpSeeds);
            }
        }
        inStart[n] = inCur;
        catStart[n] = catCur;
        outStart[n] = outCur;
        deduped.clear();
        finalRecords.clear();

        // Build Producer CSR.
        int[] prodCounts = new int[rCount];
        for (int r = 0; r < n; r++) {
            for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                prodCounts[outRes[oi]]++;
            }
        }
        int[] prodStart = new int[rCount + 1];
        for (int u = 0; u < rCount; u++) {
            prodStart[u + 1] = prodStart[u] + prodCounts[u];
        }
        int[] prodRecipe = new int[prodStart[rCount]];
        int[] prodCursor = Arrays.copyOf(prodStart, rCount);
        for (int r = 0; r < n; r++) {
            for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                prodRecipe[prodCursor[outRes[oi]]++] = r;
            }
        }

        // Build compact bipartite Consumer CSR (Resource -> CandidateList -> Recipe) + exactConsumerCount.
        int lCount = candTable.count();
        int[] exactConsumerCount = new int[rCount];
        int[] candListRecCounts = new int[lCount];
        int[] lastRecForList = new int[lCount];
        Arrays.fill(lastRecForList, -1);
        for (int r = 0; r < n; r++) {
            for (int si = inStart[r]; si < inStart[r + 1]; si++) {
                int lid = inCandList[si];
                if (candTable.sizeOf(lid) == 1) {
                    exactConsumerCount[candTable.membersOf(lid)[0]]++;
                }
                if (lastRecForList[lid] != r) {
                    lastRecForList[lid] = r;
                    candListRecCounts[lid]++;
                }
            }
            for (int ci = catStart[r]; ci < catStart[r + 1]; ci++) {
                int lid = catCandList[ci];
                if (lastRecForList[lid] != r) {
                    lastRecForList[lid] = r;
                    candListRecCounts[lid]++;
                }
            }
        }
        int[] candListToRecStart = new int[lCount + 1];
        for (int lid = 0; lid < lCount; lid++) {
            candListToRecStart[lid + 1] = candListToRecStart[lid] + candListRecCounts[lid];
        }
        int[] candListToRec = new int[candListToRecStart[lCount]];
        int[] candListRecCursor = Arrays.copyOf(candListToRecStart, lCount);
        Arrays.fill(lastRecForList, -1);
        for (int r = 0; r < n; r++) {
            for (int si = inStart[r]; si < inStart[r + 1]; si++) {
                int lid = inCandList[si];
                if (lastRecForList[lid] != r) {
                    lastRecForList[lid] = r;
                    candListToRec[candListRecCursor[lid]++] = r;
                }
            }
            for (int ci = catStart[r]; ci < catStart[r + 1]; ci++) {
                int lid = catCandList[ci];
                if (lastRecForList[lid] != r) {
                    lastRecForList[lid] = r;
                    candListToRec[candListRecCursor[lid]++] = r;
                }
            }
        }
        int[] resListCounts = new int[rCount];
        for (int lid = 0; lid < lCount; lid++) {
            if (candListRecCounts[lid] == 0) {
                continue;
            }
            for (int u : candTable.membersOf(lid)) {
                resListCounts[u]++;
            }
        }
        int[] resToCandListStart = new int[rCount + 1];
        for (int u = 0; u < rCount; u++) {
            resToCandListStart[u + 1] = resToCandListStart[u] + resListCounts[u];
        }
        int[] resToCandList = new int[resToCandListStart[rCount]];
        int[] resListCursor = Arrays.copyOf(resToCandListStart, rCount);
        for (int lid = 0; lid < lCount; lid++) {
            if (candListRecCounts[lid] == 0) {
                continue;
            }
            for (int u : candTable.membersOf(lid)) {
                resToCandList[resListCursor[u]++] = lid;
            }
        }

        // Build bipartite (CandidateList -> OutputResource) CSR for fast Tarjan SCC.
        int[] listOutDeg = new int[lCount];
        for (int r = 0; r < n; r++) {
            int outCnt = outStart[r + 1] - outStart[r];
            for (int si = inStart[r]; si < inStart[r + 1]; si++) {
                listOutDeg[inCandList[si]] += outCnt;
            }
            for (int ci = catStart[r]; ci < catStart[r + 1]; ci++) {
                listOutDeg[catCandList[ci]] += outCnt;
            }
        }
        int[] rawListOutStart = new int[lCount + 1];
        for (int lid = 0; lid < lCount; lid++) {
            rawListOutStart[lid + 1] = rawListOutStart[lid] + listOutDeg[lid];
        }
        int[] rawListOutRes = new int[rawListOutStart[lCount]];
        int[] listOutCur = Arrays.copyOf(rawListOutStart, lCount);
        for (int r = 0; r < n; r++) {
            for (int si = inStart[r]; si < inStart[r + 1]; si++) {
                int lid = inCandList[si];
                for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                    rawListOutRes[listOutCur[lid]++] = outRes[oi];
                }
            }
            for (int ci = catStart[r]; ci < catStart[r + 1]; ci++) {
                int lid = catCandList[ci];
                for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                    rawListOutRes[listOutCur[lid]++] = outRes[oi];
                }
            }
        }
        // Sort and deduplicate each list's outgoing resources in place.
        int[] listOutStart = new int[lCount + 1];
        int writePos = 0;
        for (int lid = 0; lid < lCount; lid++) {
            listOutStart[lid] = writePos;
            int s = rawListOutStart[lid];
            int e = rawListOutStart[lid + 1];
            if (e > s) {
                Arrays.sort(rawListOutRes, s, e);
                int prev = -1;
                for (int i = s; i < e; i++) {
                    int v = rawListOutRes[i];
                    if (v != prev) {
                        rawListOutRes[writePos++] = v;
                        prev = v;
                    }
                }
            }
        }
        listOutStart[lCount] = writePos;

        IterativeTarjanScc sccIndex = IterativeTarjanScc.computeBipartite(dict, candTable, listOutStart, rawListOutRes);

        // Structural role and advisory detection directly on CSR.
        int reversibleCount = detectRolesAndAdvisories(
            dict,
            candTable,
            sccIndex,
            n,
            recipeKeys,
            roles,
            advisories,
            inStart,
            inCandList,
            inAmount,
            inTag,
            outStart,
            outRes,
            outAmount
        );

        int discouragedCount = 0;
        int lastResortCount = 0;
        for (int r = 0; r < n; r++) {
            if (advisories[r] == RecipeAdvisory.discouraged.ordinal()) {
                discouragedCount++;
            } else if (advisories[r] == RecipeAdvisory.lastResort.ordinal()) {
                lastResortCount++;
            }
        }

        GraphCompilationStats initialStats = new GraphCompilationStats(
            totalRaw,
            n,
            excludedInvalid,
            excludedDisplay,
            deduplicated,
            reversibleCount,
            0,
            sccIndex.largestSccSize(),
            excludedByPolicy,
            excludedInsane,
            excludedNoInputs,
            normalizedIds[0],
            discouragedCount,
            lastResortCount
        );

        IndexedRecipeGraph graph = new IndexedRecipeGraph(
            rawCatalog.version(),
            policy,
            Map.copyOf(admissionCache),
            dict,
            candTable,
            sccIndex,
            initialStats,
            Collections.unmodifiableSet(normalizedUnresolved),
            recipeKeys,
            roles,
            advisories,
            sourceRefs,
            handCraftable,
            capabilities,
            compatMachines,
            recipeValues,
            systemTags,
            canonicalTags,
            evidenceTiers,
            structuralFidelities,
            semanticKeys,
            inStart,
            inSlotIndex,
            inCandList,
            inAmount,
            inMatchMode,
            inTag,
            inPredicate,
            catStart,
            catSlotIndex,
            catCandList,
            catDurCost,
            catMaxDur,
            catPredicate,
            outStart,
            outRes,
            outAmount,
            prodStart,
            prodRecipe,
            resToCandListStart,
            resToCandList,
            candListToRecStart,
            candListToRec,
            exactConsumerCount
        );

        graph.attachSelfAmplifyingSeeds(selfAmpSeedsByRecipe);
        return graph;
    }

    private static final int[] emptyIntArray = new int[0];
    private static final long[] emptyLongArray = new long[0];
    private static final byte[] emptyByteArray = new byte[0];
    private static final @Nullable TagKey<?>[] emptyTagArray = new TagKey<?>[0];
    private static final @Nullable SlotResourcePredicate[] emptyPredicateArray = new SlotResourcePredicate[0];

    private static @Nullable StageRecord buildStageRecord(
        Namespace systemId,
        @Nullable ResourceLocation explicitId,
        long sourceRef,
        RecipeAdvisory advisory,
        MachineCapabilityId cap,
        List<MachineEntry> orderedMachines,
        boolean handCraftable,
        Map<Namespace, Double> recipeValues,
        Set<Namespace> systemTags,
        Set<CanonicalRecipeTag> canonicalTags,
        RecipeEvidenceTier evidenceTier,
        double structuralFidelity,
        @Nullable RecipeSemanticKey semanticKey,
        List<TempInput> rawInputs,
        List<TempCat> existingCats,
        int[] outTempIds,
        long[] outAmounts
    ) {
        // Fast path: ~99% of recipes have no single-candidate input overlapping any output resource.
        boolean hasOverlap = false;
        int rawInCount = rawInputs.size();
        int outLen = outTempIds.length;
        for (int i = 0; i < rawInCount && !hasOverlap; i++) {
            TempInput ti = rawInputs.get(i);
            if (ti.cands.length == 1 && ti.tag == null) {
                int c = ti.cands[0];
                for (int oi = 0; oi < outLen; oi++) {
                    if (outTempIds[oi] == c) {
                        hasOverlap = true;
                        break;
                    }
                }
            }
        }
        if (!hasOverlap) {
            if (outLen == 0) {
                return null;
            }
            if (rawInputs.isEmpty() && existingCats.isEmpty()) {
                return null;
            }
            return new StageRecord(
                systemId,
                explicitId,
                sourceRef,
                advisory,
                cap,
                orderedMachines,
                handCraftable,
                recipeValues,
                systemTags,
                canonicalTags,
                evidenceTier,
                structuralFidelity,
                semanticKey,
                rawInputs,
                existingCats,
                outTempIds,
                outAmounts,
                null
            );
        }

        // Overlap slow path: coalesce identical single-candidate inputs before catalyst promotion.
        Int2LongLinkedOpenHashMap singleInAmounts = new Int2LongLinkedOpenHashMap(rawInCount * 2);
        for (int i = 0; i < rawInCount; i++) {
            TempInput ti = rawInputs.get(i);
            if (ti.cands.length == 1 && ti.tag == null) {
                int key = ti.cands[0];
                singleInAmounts.put(key, SafeMath.addSaturating(singleInAmounts.get(key), ti.amount));
            }
        }

        List<TempCat> promotedCats = new ArrayList<>(existingCats.size() + 2);
        promotedCats.addAll(existingCats);
        Map<Integer, Long> selfAmpSeeds = null;
        Int2LongLinkedOpenHashMap outsAfter = new Int2LongLinkedOpenHashMap(outLen * 2);
        for (int oi = 0; oi < outLen; oi++) {
            outsAfter.put(outTempIds[oi], outAmounts[oi]);
        }
        IntOpenHashSet handledSingles = new IntOpenHashSet(4);
        List<TempInput> finalInputs = new ArrayList<>(rawInCount);

        for (int i = 0; i < rawInCount; i++) {
            TempInput ti = rawInputs.get(i);
            if (ti.cands.length == 1 && ti.tag == null && outsAfter.containsKey(ti.cands[0])) {
                int resTempId = ti.cands[0];
                if (!handledSingles.add(resTempId)) {
                    continue;
                }
                long inAmt = singleInAmounts.get(resTempId);
                long outAmt = outsAfter.get(resTempId);
                if (inAmt == outAmt) {
                    outsAfter.remove(resTempId);
                    promotedCats.add(new TempCat(new int[]{resTempId}, 0, 0, ti.predicate));
                } else if (inAmt < outAmt) {
                    outsAfter.put(resTempId, outAmt - inAmt);
                    promotedCats.add(new TempCat(new int[]{resTempId}, 0, 0, ti.predicate));
                    if (selfAmpSeeds == null) {
                        selfAmpSeeds = new HashMap<>(2);
                    }
                    selfAmpSeeds.put(resTempId, inAmt);
                } else {
                    outsAfter.remove(resTempId);
                    finalInputs.add(new TempInput(null, new int[]{resTempId}, inAmt - outAmt, ti.matchMode, ti.predicate));
                    promotedCats.add(new TempCat(new int[]{resTempId}, 0, 0, ti.predicate));
                }
            } else {
                finalInputs.add(ti);
            }
        }

        if (outsAfter.isEmpty()) {
            return null;
        }
        if (finalInputs.isEmpty() && promotedCats.isEmpty()) {
            return null;
        }
        int finalOutLen = outsAfter.size();
        int[] finalOutIds = new int[finalOutLen];
        long[] finalOutAmts = new long[finalOutLen];
        int fi = 0;
        var outIt = outsAfter.int2LongEntrySet().fastIterator();
        while (outIt.hasNext()) {
            var e = outIt.next();
            finalOutIds[fi] = e.getIntKey();
            finalOutAmts[fi] = e.getLongValue();
            fi++;
        }

        return new StageRecord(
            systemId,
            explicitId,
            sourceRef,
            advisory,
            cap,
            orderedMachines,
            handCraftable,
            recipeValues,
            systemTags,
            canonicalTags,
            evidenceTier,
            structuralFidelity,
            semanticKey,
            finalInputs,
            promotedCats,
            finalOutIds,
            finalOutAmts,
            selfAmpSeeds
        );
    }

    private static int internTempCand(
        int[] tempCands,
        int[] perm,
        ResourceDictionary dict,
        CandidateTable.Builder candBuilder,
        Reference2IntOpenHashMap<int[]> tempCandToListId
    ) {
        int len = tempCands.length;
        if (len == 1) {
            return candBuilder.internSingle(perm[tempCands[0]], dict);
        }
        if (len == 0) {
            return candBuilder.internSortedUnique(emptyIntArray, dict);
        }
        int cached = tempCandToListId.getInt(tempCands);
        if (cached >= 0) {
            return cached;
        }
        int[] mapped = remapSortDedupe(tempCands, perm);
        int listId = candBuilder.internSortedUnique(mapped, dict);
        tempCandToListId.put(tempCands, listId);
        return listId;
    }

    private static int lookupTempCand(
        int[] tempCands,
        int[] perm,
        CandidateTable.Builder candBuilder,
        Reference2IntOpenHashMap<int[]> tempCandToListId
    ) {
        int len = tempCands.length;
        if (len == 1) {
            return candBuilder.singleListIdOf(perm[tempCands[0]]);
        }
        if (len == 0) {
            return candBuilder.emptyListId();
        }
        return tempCandToListId.getInt(tempCands);
    }

    private static CanonicalRecord canonicalize(
        StageRecord sr,
        int[] perm,
        ResourceDictionary dict,
        CandidateTable.Builder candBuilder,
        Reference2IntOpenHashMap<int[]> tempCandToListId,
        Map<Namespace, String> nsStringCache,
        Map<TagKey<?>, String> tagStringCache
    ) {
        int rawInCount = sr.inputs.size();
        int[] inCandList;
        long[] inAmount;
        byte[] inMatchMode;
        @Nullable
        TagKey<?>[] inTag;
        @Nullable
        SlotResourcePredicate[] inPredicate;
        int inCount;
        if (rawInCount == 0) {
            inCount = 0;
            inCandList = emptyIntArray;
            inAmount = emptyLongArray;
            inMatchMode = emptyByteArray;
            inTag = emptyTagArray;
            inPredicate = emptyPredicateArray;
        } else if (rawInCount == 1) {
            TempInput ti = sr.inputs.get(0);
            inCount = 1;
            inCandList = new int[]{lookupTempCand(ti.cands, perm, candBuilder, tempCandToListId)};
            inAmount = new long[]{ti.amount};
            inMatchMode = new byte[]{(byte) ti.matchMode.ordinal()};
            inTag = new TagKey<?>[]{ti.tag};
            inPredicate = new SlotResourcePredicate[]{ti.predicate};
        } else if (rawInCount == 2) {
            TempInput t0 = sr.inputs.get(0);
            TempInput t1 = sr.inputs.get(1);
            int l0 = lookupTempCand(t0.cands, perm, candBuilder, tempCandToListId);
            int l1 = lookupTempCand(t1.cands, perm, candBuilder, tempCandToListId);
            int cmp = compareInputKey(
                t0.tag,
                l0,
                t0.matchMode,
                candBuilder.membersOf(l0),
                t0.predicate,
                t1.tag,
                l1,
                t1.matchMode,
                candBuilder.membersOf(l1),
                t1.predicate
            );
            if (cmp == 0) {
                inCount = 1;
                inCandList = new int[]{l0};
                inAmount = new long[]{SafeMath.addSaturating(t0.amount, t1.amount)};
                inMatchMode = new byte[]{(byte) t0.matchMode.ordinal()};
                inTag = new TagKey<?>[]{t0.tag};
                inPredicate = new SlotResourcePredicate[]{t0.predicate};
            } else if (cmp < 0) {
                inCount = 2;
                inCandList = new int[]{l0, l1};
                inAmount = new long[]{t0.amount, t1.amount};
                inMatchMode = new byte[]{(byte) t0.matchMode.ordinal(), (byte) t1.matchMode.ordinal()};
                inTag = new TagKey<?>[]{t0.tag, t1.tag};
                inPredicate = new SlotResourcePredicate[]{t0.predicate, t1.predicate};
            } else {
                inCount = 2;
                inCandList = new int[]{l1, l0};
                inAmount = new long[]{t1.amount, t0.amount};
                inMatchMode = new byte[]{(byte) t1.matchMode.ordinal(), (byte) t0.matchMode.ordinal()};
                inTag = new TagKey<?>[]{t1.tag, t0.tag};
                inPredicate = new SlotResourcePredicate[]{t1.predicate, t0.predicate};
            }
        } else {
            // Remap, sort, dedupe, and coalesce inputs without TreeMap node overhead.
            InputCoalesceEntry[] entries = new InputCoalesceEntry[rawInCount];
            for (int i = 0; i < rawInCount; i++) {
                TempInput ti = sr.inputs.get(i);
                int listId = lookupTempCand(ti.cands, perm, candBuilder, tempCandToListId);
                entries[i] = new InputCoalesceEntry(
                    ti.tag,
                    listId,
                    ti.matchMode,
                    candBuilder.membersOf(listId),
                    ti.predicate,
                    ti.amount
                );
            }
            Arrays.sort(entries, InputCoalesceEntry::compareKey);
            int write = 0;
            for (int i = 1; i < rawInCount; i++) {
                if (InputCoalesceEntry.compareKey(entries[write], entries[i]) == 0) {
                    entries[write].amount = SafeMath.addSaturating(entries[write].amount, entries[i].amount);
                } else {
                    entries[++write] = entries[i];
                }
            }
            inCount = write + 1;
            inCandList = new int[inCount];
            inAmount = new long[inCount];
            inMatchMode = new byte[inCount];
            inTag = new TagKey<?>[inCount];
            inPredicate = new SlotResourcePredicate[inCount];
            for (int idx = 0; idx < inCount; idx++) {
                InputCoalesceEntry e = entries[idx];
                inCandList[idx] = e.listId;
                inAmount[idx] = e.amount;
                inMatchMode[idx] = (byte) e.matchMode.ordinal();
                inTag[idx] = e.tag;
                inPredicate[idx] = e.predicate;
            }
        }

        // Remap and sort catalysts.
        int catCount = sr.cats.size();
        int[] catCandList;
        int[] catDurCost;
        int[] catMaxDur;
        @Nullable
        SlotResourcePredicate[] catPredicate;
        if (catCount == 0) {
            catCandList = emptyIntArray;
            catDurCost = emptyIntArray;
            catMaxDur = emptyIntArray;
            catPredicate = emptyPredicateArray;
        } else if (catCount == 1) {
            TempCat tc = sr.cats.get(0);
            catCandList = new int[]{lookupTempCand(tc.cands, perm, candBuilder, tempCandToListId)};
            catDurCost = new int[]{tc.durCost};
            catMaxDur = new int[]{tc.maxDur};
            catPredicate = new SlotResourcePredicate[]{tc.predicate};
        } else {
            CanonCat[] canonCats = new CanonCat[catCount];
            for (int i = 0; i < catCount; i++) {
                TempCat tc = sr.cats.get(i);
                int listId = lookupTempCand(tc.cands, perm, candBuilder, tempCandToListId);
                canonCats[i] = new CanonCat(listId, candBuilder.membersOf(listId), tc.durCost, tc.maxDur, tc.predicate);
            }
            Arrays.sort(canonCats);
            catCandList = new int[catCount];
            catDurCost = new int[catCount];
            catMaxDur = new int[catCount];
            catPredicate = new SlotResourcePredicate[catCount];
            for (int i = 0; i < catCount; i++) {
                CanonCat cc = canonCats[i];
                catCandList[i] = cc.listId;
                catDurCost[i] = cc.durCost;
                catMaxDur[i] = cc.maxDur;
                catPredicate[i] = cc.predicate;
            }
        }

        // Remap and sort outputs by canonical resource id (zero TreeMap allocation).
        int outCount = sr.outTempIds.length;
        int[] outRes = new int[outCount];
        long[] outAmount = new long[outCount];
        if (outCount == 1) {
            outRes[0] = perm[sr.outTempIds[0]];
            outAmount[0] = sr.outAmounts[0];
        } else {
            for (int i = 0; i < outCount; i++) {
                outRes[i] = perm[sr.outTempIds[i]];
                outAmount[i] = sr.outAmounts[i];
            }
            // Insertion sort tiny output arrays in-place by canonical resource ID.
            for (int i = 1; i < outCount; i++) {
                int rKey = outRes[i];
                long aKey = outAmount[i];
                int j = i - 1;
                while (j >= 0 && outRes[j] > rKey) {
                    outRes[j + 1] = outRes[j];
                    outAmount[j + 1] = outAmount[j];
                    j--;
                }
                outRes[j + 1] = rKey;
                outAmount[j + 1] = aKey;
            }
        }

        Map<Integer, Long> canonSelfSeeds = null;
        if (sr.selfAmpSeeds != null) {
            canonSelfSeeds = new HashMap<>(sr.selfAmpSeeds.size() * 2);
            for (var e : sr.selfAmpSeeds.entrySet()) {
                canonSelfSeeds.put(perm[e.getKey()], e.getValue());
            }
        }

        // Streaming FNV-1a 64-bit structural fingerprint using cached per-list hashes.
        long h = Fnv1a64.initial();
        h = Fnv1a64.mixString(h, "SYS:");
        h = Fnv1a64.mixString(h, Objects.requireNonNull(nsStringCache.get(sr.systemId)));
        h = Fnv1a64.mixString(h, "|IN:");
        for (int i = 0; i < inCount; i++) {
            if (i > 0) h = Fnv1a64.mixByte(h, ';');
            if (inTag[i] != null) {
                h = Fnv1a64.mixString(h, Objects.requireNonNull(tagStringCache.get(inTag[i])));
            }
            h = Fnv1a64.mixByte(h, ':');
            h = Fnv1a64.mixLong(h, candBuilder.hash64Of(inCandList[i]));
            if (inPredicate[i] != null) {
                h = Fnv1a64.mixByte(h, '?');
                h = Fnv1a64.mixString(h, inPredicate[i].semanticSignature());
            }
            h = Fnv1a64.mixByte(h, '*');
            h = Fnv1a64.mixLong(h, inAmount[i]);
        }
        h = Fnv1a64.mixString(h, "|CAT:");
        for (int i = 0; i < catCount; i++) {
            if (i > 0) h = Fnv1a64.mixByte(h, ';');
            h = Fnv1a64.mixLong(h, candBuilder.hash64Of(catCandList[i]));
            if (catPredicate[i] != null) {
                h = Fnv1a64.mixByte(h, '?');
                h = Fnv1a64.mixString(h, catPredicate[i].semanticSignature());
            }
            h = Fnv1a64.mixByte(h, ':');
            h = Fnv1a64.mixLong(h, catDurCost[i]);
        }
        h = Fnv1a64.mixString(h, "|OUT:");
        for (int i = 0; i < outCount; i++) {
            if (i > 0) h = Fnv1a64.mixByte(h, ';');
            h = Fnv1a64.mixString(h, dict.shortStringOf(outRes[i]));
            h = Fnv1a64.mixByte(h, '*');
            h = Fnv1a64.mixLong(h, outAmount[i]);
        }
        h = Fnv1a64.mixString(h, "|MACH:");
        if (sr.capability != null) {
            h = Fnv1a64.mixString(h, Objects.requireNonNull(nsStringCache.get(sr.capability.id())));
        } else {
            for (int i = 0; i < sr.orderedMachines.size(); i++) {
                if (i > 0) h = Fnv1a64.mixByte(h, ',');
                h = Fnv1a64.mixString(h, sr.orderedMachines.get(i).canonicalKey());
            }
        }

        CompiledRecipeKey key = new CompiledRecipeKey(sr.systemId, Optional.ofNullable(sr.explicitId), h);
        return new CanonicalRecord(
            sr.systemId,
            sr.explicitId,
            h,
            key,
            sr.sourceRef,
            sr.advisory,
            sr.capability,
            sr.orderedMachines,
            sr.handCraftable,
            sr.recipeValues,
            sr.systemTags,
            sr.canonicalTags,
            sr.evidenceTier,
            sr.structuralFidelity,
            sr.semanticKey,
            inCandList,
            inAmount,
            inMatchMode,
            inTag,
            inPredicate,
            catCandList,
            catDurCost,
            catMaxDur,
            catPredicate,
            outRes,
            outAmount,
            canonSelfSeeds
        );
    }

    private static int[] remapSortDedupe(int[] tempIds, int[] perm) {
        int len = tempIds.length;
        int[] out = new int[len];
        for (int i = 0; i < len; i++) {
            out[i] = perm[tempIds[i]];
        }
        if (len <= 1) {
            return out;
        }
        Arrays.sort(out);
        int w = 1;
        for (int i = 1; i < len; i++) {
            if (out[i] != out[w - 1]) {
                out[w++] = out[i];
            }
        }
        return w == len ? out : Arrays.copyOf(out, w);
    }

    private static boolean hasKeyCollision(
        Long2ObjectOpenHashMap<Object> byHash,
        @Nullable ResourceLocation explicitId,
        long hash
    ) {
        Object bucket = byHash.get(hash);
        if (bucket == null) {
            return false;
        }
        if (bucket instanceof CanonicalRecord existing) {
            return Objects.equals(existing.explicitId, explicitId);
        }
        @SuppressWarnings("unchecked")
        List<CanonicalRecord> list = (List<CanonicalRecord>) bucket;
        for (int i = 0; i < list.size(); i++) {
            if (Objects.equals(list.get(i).explicitId, explicitId)) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static void addToHashBucket(
        Long2ObjectOpenHashMap<Object> byHash,
        long hash,
        CanonicalRecord cr
    ) {
        Object existing = byHash.get(hash);
        if (existing == null) {
            byHash.put(hash, cr);
        } else if (existing instanceof CanonicalRecord single) {
            List<CanonicalRecord> list = new ArrayList<>(2);
            list.add(single);
            list.add(cr);
            byHash.put(hash, list);
        } else {
            ((List<CanonicalRecord>) existing).add(cr);
        }
    }

    private static int detectRolesAndAdvisories(
        ResourceDictionary dict,
        CandidateTable cands,
        IterativeTarjanScc scc,
        int n,
        CompiledRecipeKey[] keys,
        byte[] roles,
        byte[] advisories,
        int[] inStart,
        int[] inCandList,
        long[] inAmount,
        @Nullable TagKey<?>[] inTag,
        int[] outStart,
        int[] outRes,
        long[] outAmount
    ) {
        // 1. Index single-input single-output recipes for REVERSIBLE_PACKING & CONTAINER_CONVERSION.
        Object2ObjectOpenHashMap<SinglePairKey, IntArrayList> singlePairs = new Object2ObjectOpenHashMap<>(Math.max(256, n / 4));
        for (int r = 0; r < n; r++) {
            if (inStart[r + 1] - inStart[r] == 1 && outStart[r + 1] - outStart[r] == 1) {
                int[] members = cands.membersOf(inCandList[inStart[r]]);
                if (members.length == 1) {
                    int x = members[0];
                    int y = outRes[outStart[r]];
                    if (x != y) {
                        SinglePairKey key = new SinglePairKey(x, inAmount[inStart[r]], y, outAmount[outStart[r]]);
                        IntArrayList list = singlePairs.get(key);
                        if (list == null) {
                            list = new IntArrayList(1);
                            singlePairs.put(key, list);
                        }
                        list.add(r);
                    }
                }
            }
        }

        int reversibleCount = 0;
        var pairIt = singlePairs.object2ObjectEntrySet().fastIterator();
        while (pairIt.hasNext()) {
            var e = pairIt.next();
            SinglePairKey fwd = e.getKey();
            SinglePairKey rev = new SinglePairKey(fwd.outRes, fwd.outAmt, fwd.inRes, fwd.inAmt);
            IntArrayList revRecipes = singlePairs.get(rev);
            if (revRecipes != null
                    && scc.sccIdOf(fwd.inRes) >= 0
                    && scc.sccIdOf(fwd.inRes) == scc.sccIdOf(fwd.outRes)) {
                IntArrayList fwdRecipes = e.getValue();
                boolean isPackingRatio = fwd.inAmt != fwd.outAmt;
                if (!isPackingRatio) {
                    if (!hasSharedSystem(fwdRecipes, revRecipes, keys)) {
                        continue;
                    }
                }
                for (int i = 0, sz = fwdRecipes.size(); i < sz; i++) {
                    roles[fwdRecipes.getInt(i)] = (byte) RecipeRole.reversiblePacking.ordinal();
                    reversibleCount++;
                }
            }
        }

        // 2. Per-recipe structural role & advisory pass + two-step mass-sink detection
        //    (uses packed primitive long keys to avoid 70k+ SysOutKey/int[]/HashMap$Node allocations).
        Object2IntOpenHashMap<Namespace> sysIds = new Object2IntOpenHashMap<>(256);
        sysIds.defaultReturnValue(-1);
        int nextSysIdx = 0;
        Long2IntOpenHashMap sysOutCounters = new Long2IntOpenHashMap(Math.max(256, n / 2));
        boolean anyMassSinkCandidate = false;
        for (int r = 0; r < n; r++) {
            int inS = inStart[r], inE = inStart[r + 1];
            int outS = outStart[r], outE = outStart[r + 1];
            int outCnt = outE - outS;

            if (outCnt >= 1) {
                Namespace sys = keys[r].systemId();
                int sysIdx = sysIds.getInt(sys);
                if (sysIdx < 0) {
                    sysIdx = nextSysIdx++;
                    sysIds.put(sys, sysIdx);
                }
                long packed = ((long) sysIdx << 32) | (outRes[outS] & 0xFFFFFFFFL);
                int prev = sysOutCounters.addTo(packed, 1);
                if (prev + 1 == massSinkThreshold) {
                    anyMassSinkCandidate = true;
                }
            }

            if (roles[r] != RecipeRole.standardProduction.ordinal()) {
                continue;
            }

            // REVERSIBLE_RECOLORING / EXCHANGE: purely structural self-inclusion in multi-candidate input slot.
            if (outCnt == 1) {
                int y = outRes[outS];
                boolean selfInMultiSlot = false;
                for (int si = inS; si < inE; si++) {
                    int[] members = cands.membersOf(inCandList[si]);
                    if (members.length >= 2 && Arrays.binarySearch(members, y) >= 0) {
                        selfInMultiSlot = true;
                        break;
                    }
                }
                if (selfInMultiSlot) {
                    roles[r] = (byte) RecipeRole.reversibleRecoloring.ordinal();
                    reversibleCount++;
                    continue;
                }
            }

            // EXCHANGE advisory: any output appears inside any input slot candidates.
            boolean exchange = false;
            for (int oi = outS; oi < outE && !exchange; oi++) {
                int y = outRes[oi];
                for (int si = inS; si < inE; si++) {
                    int[] members = cands.membersOf(inCandList[si]);
                    if (Arrays.binarySearch(members, y) >= 0) {
                        exchange = true;
                        break;
                    }
                }
            }
            if (exchange) {
                advisories[r] = (byte) Math.max(advisories[r], RecipeAdvisory.discouraged.ordinal());
            }
        }

        // 3. MASS_SINK structural advisory: >= 64 recipes in same system -> same primary output, mostly non-tag inputs.
        if (anyMassSinkCandidate) {
            Long2ObjectOpenHashMap<List<Integer>> massSinkGroups = new Long2ObjectOpenHashMap<>(16);
            for (int r = 0; r < n; r++) {
                if (outStart[r + 1] - outStart[r] >= 1) {
                    int sysIdx = sysIds.getInt(keys[r].systemId());
                    long packed = ((long) sysIdx << 32) | (outRes[outStart[r]] & 0xFFFFFFFFL);
                    int cnt = sysOutCounters.get(packed);
                    if (cnt >= massSinkThreshold) {
                        List<Integer> list = massSinkGroups.get(packed);
                        if (list == null) {
                            list = new ArrayList<>(cnt);
                            massSinkGroups.put(packed, list);
                        }
                        list.add(r);
                    }
                }
            }
            for (List<Integer> group : massSinkGroups.values()) {
                int tagRecipes = 0;
                for (int r : group) {
                    boolean hasTag = false;
                    for (int si = inStart[r]; si < inStart[r + 1]; si++) {
                        if (inTag[si] != null) {
                            hasTag = true;
                            break;
                        }
                    }
                    if (hasTag) {
                        tagRecipes++;
                    }
                }
                if (tagRecipes * 2 < group.size()) {
                    for (int r : group) {
                        advisories[r] = (byte) RecipeAdvisory.lastResort.ordinal();
                    }
                }
            }
        }

        return reversibleCount;
    }

    private static boolean hasSharedSystem(IntArrayList fwd, IntArrayList rev, CompiledRecipeKey[] keys) {
        for (int i = 0, fSz = fwd.size(); i < fSz; i++) {
            Namespace sysA = keys[fwd.getInt(i)].systemId();
            for (int j = 0, rSz = rev.size(); j < rSz; j++) {
                if (sysA.equals(keys[rev.getInt(j)].systemId())) {
                    return true;
                }
            }
        }
        return false;
    }

    private record SinglePairKey(int inRes, long inAmt, int outRes, long outAmt) {}

    private record TempInput(
        @Nullable TagKey<?> tag,
        int[] cands,
        long amount,
        SlotMatchMode matchMode,
        @Nullable SlotResourcePredicate predicate
    ) {}

    private record TempCat(int[] cands, int durCost, int maxDur, @Nullable SlotResourcePredicate predicate) {}

    private static final class RawCandListKey {
        private final List<ComponentStackKey> list;
        private final int hash;

        RawCandListKey(List<ComponentStackKey> list) {
            this.list = list;
            int sz = list.size();
            int h = sz;
            for (int i = 0; i < sz; i++) {
                h = 31 * h + list.get(i).hashCode();
            }
            this.hash = h;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof RawCandListKey other) || this.hash != other.hash) {
                return false;
            }
            List<ComponentStackKey> a = this.list;
            List<ComponentStackKey> b = other.list;
            int sz = a.size();
            if (sz != b.size()) {
                return false;
            }
            for (int i = 0; i < sz; i++) {
                if (!a.get(i).equals(b.get(i))) {
                    return false;
                }
            }
            return true;
        }
    }

    private record StageRecord(
        Namespace systemId,
        @Nullable ResourceLocation explicitId,
        long sourceRef,
        RecipeAdvisory advisory,
        MachineCapabilityId capability,
        List<MachineEntry> orderedMachines,
        boolean handCraftable,
        Map<Namespace, Double> recipeValues,
        Set<Namespace> systemTags,
        Set<CanonicalRecipeTag> canonicalTags,
        RecipeEvidenceTier evidenceTier,
        double structuralFidelity,
        @Nullable RecipeSemanticKey semanticKey,
        List<TempInput> inputs,
        List<TempCat> cats,
        int[] outTempIds,
        long[] outAmounts,
        @Nullable Map<Integer, Long> selfAmpSeeds
    ) {}

    private static final class InputCoalesceEntry {
        final @Nullable TagKey<?> tag;
        final int listId;
        final SlotMatchMode matchMode;
        final int[] members;
        final @Nullable SlotResourcePredicate predicate;
        long amount;

        @SuppressWarnings("PMD.ArrayIsStoredDirectly") // shares interned candidate list from CandidateTable.Builder
        InputCoalesceEntry(
            @Nullable TagKey<?> tag,
            int listId,
            SlotMatchMode matchMode,
            int[] members,
            @Nullable SlotResourcePredicate predicate,
            long amount
        ) {
            this.tag = tag;
            this.listId = listId;
            this.matchMode = matchMode;
            this.members = members;
            this.predicate = predicate;
            this.amount = amount;
        }

        static int compareKey(InputCoalesceEntry a, InputCoalesceEntry b) {
            return compareInputKey(
                a.tag,
                a.listId,
                a.matchMode,
                a.members,
                a.predicate,
                b.tag,
                b.listId,
                b.matchMode,
                b.members,
                b.predicate
            );
        }
    }

    private static int compareInputKey(
        @Nullable TagKey<?> tagA,
        int listIdA,
        SlotMatchMode modeA,
        int[] membersA,
        @Nullable SlotResourcePredicate predA,
        @Nullable TagKey<?> tagB,
        int listIdB,
        SlotMatchMode modeB,
        int[] membersB,
        @Nullable SlotResourcePredicate predB
    ) {
        int c;
        if (tagA == tagB) {
            c = 0;
        } else if (tagA == null) {
            c = -1;
        } else if (tagB == null) {
            c = 1;
        } else {
            c = PlanningTagKeys.comparator.compare(tagA, tagB);
        }
        if (c != 0) return c;
        if (listIdA != listIdB) {
            c = Arrays.compare(membersA, membersB);
            if (c != 0) return c;
        }
        c = Integer.compare(modeA.ordinal(), modeB.ordinal());
        if (c != 0) return c;
        if (predA == predB) return 0;
        String pA = predA == null ? "" : predA.semanticSignature();
        String pB = predB == null ? "" : predB.semanticSignature();
        return pA.compareTo(pB);
    }

    private record CanonCat(
        int listId,
        int[] members,
        int durCost,
        int maxDur,
        @Nullable SlotResourcePredicate predicate
    ) implements Comparable<CanonCat> {

        @Override
        public int compareTo(CanonCat o) {
            int c;
            if (listId != o.listId) {
                c = Arrays.compare(members, o.members);
                if (c != 0) return c;
            }
            c = Integer.compare(durCost, o.durCost);
            if (c != 0) return c;
            c = Integer.compare(maxDur, o.maxDur);
            if (c != 0) return c;
            String pA = predicate == null ? "" : predicate.semanticSignature();
            String pB = o.predicate == null ? "" : o.predicate.semanticSignature();
            return pA.compareTo(pB);
        }
    }

    private record CanonicalRecord(
        Namespace systemId,
        @Nullable ResourceLocation explicitId,
        long structuralHash64,
        CompiledRecipeKey key,
        long sourceRef,
        RecipeAdvisory advisory,
        MachineCapabilityId capability,
        List<MachineEntry> orderedMachines,
        boolean handCraftable,
        Map<Namespace, Double> recipeValues,
        Set<Namespace> systemTags,
        Set<CanonicalRecipeTag> canonicalTags,
        RecipeEvidenceTier evidenceTier,
        double structuralFidelity,
        @Nullable RecipeSemanticKey semanticKey,
        int[] inCandList,
        long[] inAmount,
        byte[] inMatchMode,
        @Nullable TagKey<?>[] inTag,
        @Nullable SlotResourcePredicate[] inPredicate,
        int[] catCandList,
        int[] catDurCost,
        int[] catMaxDur,
        @Nullable SlotResourcePredicate[] catPredicate,
        int[] outRes,
        long[] outAmount,
        @Nullable Map<Integer, Long> selfAmpSeeds
    ) {

        int compareWithinSystem(CanonicalRecord o) {
            if (this == o) return 0;
            ResourceLocation aId = this.explicitId;
            ResourceLocation bId = o.explicitId;
            if (aId != null && bId != null) {
                if (aId != bId) {
                    int c = aId.compareTo(bId);
                    if (c != 0) return c;
                }
            } else if (aId != null) {
                return 1;
            } else if (bId != null) {
                return -1;
            }
            int c = Long.compare(this.structuralHash64, o.structuralHash64);
            if (c != 0) return c;
            c = Arrays.compare(outRes, o.outRes);
            if (c != 0) return c;
            c = Arrays.compare(outAmount, o.outAmount);
            if (c != 0) return c;
            c = Arrays.compare(inCandList, o.inCandList);
            if (c != 0) return c;
            c = Arrays.compare(inAmount, o.inAmount);
            if (c != 0) return c;
            return Long.compare(sourceRef, o.sourceRef);
        }

        int compareCanonical(CanonicalRecord o) {
            int c = key.compareTo(o.key);
            if (c != 0) return c;
            c = Arrays.compare(outRes, o.outRes);
            if (c != 0) return c;
            c = Arrays.compare(outAmount, o.outAmount);
            if (c != 0) return c;
            c = Arrays.compare(inCandList, o.inCandList);
            if (c != 0) return c;
            c = Arrays.compare(inAmount, o.inAmount);
            if (c != 0) return c;
            return Long.compare(sourceRef, o.sourceRef);
        }

        boolean sameStructure(CanonicalRecord o) {
            return systemId.equals(o.systemId)
                    && Arrays.equals(inCandList, o.inCandList)
                    && Arrays.equals(inAmount, o.inAmount)
                    && Arrays.equals(inMatchMode, o.inMatchMode)
                    && Arrays.equals(inTag, o.inTag)
                    && samePredicates(inPredicate, o.inPredicate)
                    && Arrays.equals(catCandList, o.catCandList)
                    && Arrays.equals(catDurCost, o.catDurCost)
                    && Arrays.equals(catMaxDur, o.catMaxDur)
                    && samePredicates(catPredicate, o.catPredicate)
                    && Arrays.equals(outRes, o.outRes)
                    && Arrays.equals(outAmount, o.outAmount);
        }

        private static boolean samePredicates(
            @Nullable SlotResourcePredicate[] a,
            @Nullable SlotResourcePredicate[] b
        ) {
            if (a.length != b.length) return false;
            for (int i = 0; i < a.length; i++) {
                String sa = a[i] == null ? null : a[i].semanticSignature();
                String sb = b[i] == null ? null : b[i].semanticSignature();
                if (!Objects.equals(sa, sb)) return false;
            }
            return true;
        }

        CanonicalRecord withFinalHash(long newHash) {
            return new CanonicalRecord(
                systemId,
                explicitId,
                newHash,
                new CompiledRecipeKey(systemId, Optional.ofNullable(explicitId), newHash),
                sourceRef,
                advisory,
                capability,
                orderedMachines,
                handCraftable,
                recipeValues,
                systemTags,
                canonicalTags,
                evidenceTier,
                structuralFidelity,
                semanticKey,
                inCandList,
                inAmount,
                inMatchMode,
                inTag,
                inPredicate,
                catCandList,
                catDurCost,
                catMaxDur,
                catPredicate,
                outRes,
                outAmount,
                selfAmpSeeds
            );
        }

        CanonicalRecord withAdvisory(RecipeAdvisory newAdvisory) {
            return new CanonicalRecord(
                systemId,
                explicitId,
                structuralHash64,
                key,
                sourceRef,
                newAdvisory,
                capability,
                orderedMachines,
                handCraftable,
                recipeValues,
                systemTags,
                canonicalTags,
                evidenceTier,
                structuralFidelity,
                semanticKey,
                inCandList,
                inAmount,
                inMatchMode,
                inTag,
                inPredicate,
                catCandList,
                catDurCost,
                catMaxDur,
                catPredicate,
                outRes,
                outAmount,
                selfAmpSeeds
            );
        }
    }
}
