package dev.vfyjxf.cirrus.production.algebra;

import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.InternalConversion;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientBranch;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientClass;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientInputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientOutputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ContainerReturnSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import it.unimi.dsi.fastutil.ints.Int2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Lossless algebraic quotient compressor.
 *
 * <p>Hardened design invariants:
 * <ol>
 *     <li><b>Zero hidden machines:</b> Only strictly {@code handCraftable && channels.isEmpty()}
 *         deterministic 1-in-1-out same-content-type conserved reversible pairs ({@code a*c == b*d})
 *         are eligible for weighted union-find merging.</li>
 *     <li><b>Exact finest-lattice integers with bounded span:</b> Every quotient class uses exact
 *         {@link BigInteger} rational reduction into positive {@code long} lattice multipliers with
 *         {@code maxMultiplierSpan <= maxClassRatioSpan} (default {@code 10_000}), preventing
 *         {@code long} overflow and ill-conditioned LP/MIP scaling on deep compression chains.</li>
 *     <li><b>Exact bipartite pool hubs:</b> Multi-candidate pools become first-class virtual hubs
 *         preserving all stock, modifiers, durability, and machines without destructive star rewriting.</li>
 * </ol>
 */
public final class QuotientCompressor {

    public static final long defaultMaxClassRatioSpan = 10_000L;

    private final long maxClassRatioSpan;

    public QuotientCompressor() {
        this(defaultMaxClassRatioSpan);
    }

    public QuotientCompressor(long maxClassRatioSpan) {
        if (maxClassRatioSpan < 1L) {
            throw new IllegalArgumentException("maxClassRatioSpan must be >= 1: " + maxClassRatioSpan);
        }
        this.maxClassRatioSpan = maxClassRatioSpan;
    }

    private static final long[] unitMult = new long[]{1L};
    private static final int[] emptyIntArray = new int[0];

    private record DirectedSiso(int recipeId, int from, long fromAmt, int to, long toAmt, boolean handOnlyFree) {}

    private record ConservedPair(int u, int v, long num, long den) {}

    private static long packIntPair(int hi, int lo) {
        return (((long) hi) << 32) | (lo & 0xFFFFFFFFL);
    }

    public QuotientGraph compress(RecipeUniverse universe) {
        Objects.requireNonNull(universe, "universe");
        int resCount = universe.resourceCount();
        List<UniverseRecipe> rawRecipes = universe.recipes();

        // 1. Collect all deterministic SISO same-content-type edges to identify conserved pairs
        //    and explicitly count machine-gated pairs skipped for analytics transparency.
        Long2ObjectOpenHashMap<List<DirectedSiso>> sisoByPair = new Long2ObjectOpenHashMap<>(4096);
        int[] externalProducerCount = new int[resCount];
        for (UniverseRecipe r : rawRecipes) {
            if (r.originKind() != RecipeOriginKind.standard) {
                continue;
            }
            List<ProducedOutputSlot> rOuts = r.outputs();
            for (int oi = 0; oi < rOuts.size(); oi++) {
                externalProducerCount[rOuts.get(oi).resourceId()]++;
            }
            List<ConsumedInputSlot> rIns = r.consumedInputs();
            if (rIns.size() != 1 || rOuts.size() != 1) {
                continue;
            }
            ConsumedInputSlot in = rIns.get(0);
            ProducedOutputSlot out = rOuts.get(0);
            if (!out.isDeterministic() || in.predicate().isPresent()) {
                continue;
            }
            CandidatePool pool = universe.poolOf(in.poolId());
            if (!pool.isSingleton()) {
                continue;
            }
            int from = pool.singletonResourceId();
            int to = out.resourceId();
            if (from == to) {
                continue;
            }
            if (!universe.resourceOf(from).contentTypeId().equals(universe.resourceOf(to).contentTypeId())) {
                continue;
            }
            boolean handOnlyFree = r.handCraftable()
                    && r.channelRequirements().isEmpty()
                    && r.containerReturns().isEmpty();
            long pairKey = packIntPair(from, to);
            List<DirectedSiso> list = sisoByPair.get(pairKey);
            if (list == null) {
                list = new ArrayList<>(2);
                sisoByPair.put(pairKey, list);
            }
            list.add(new DirectedSiso(r.recipeId(), from, in.amount(), to, out.amount(), handOnlyFree));
        }

        List<ConservedPair> handConservedPairs = new ArrayList<>();
        int machineGatedPairsSkipped = 0;

        var sisoIt = sisoByPair.long2ObjectEntrySet().fastIterator();
        while (sisoIt.hasNext()) {
            var entry = sisoIt.next();
            long pk = entry.getLongKey();
            int from = (int) (pk >>> 32);
            int to = (int) pk;
            if (from >= to) {
                continue;
            }
            List<DirectedSiso> revList = sisoByPair.get(packIntPair(to, from));
            if (revList == null || revList.isEmpty()) {
                continue;
            }
            List<DirectedSiso> fwdList = entry.getValue();
            boolean anyConserved = false;
            boolean handConserved = false;
            long bestNum = 0L;
            long bestDen = 0L;
            for (int fi = 0; fi < fwdList.size(); fi++) {
                DirectedSiso f = fwdList.get(fi);
                for (int ri = 0; ri < revList.size(); ri++) {
                    DirectedSiso rev = revList.get(ri);
                    if (isExactConserved(f.fromAmt, f.toAmt, rev.fromAmt, rev.toAmt)) {
                        anyConserved = true;
                        if (f.handOnlyFree && rev.handOnlyFree) {
                            long g = gcd(f.fromAmt, f.toAmt);
                            long num = f.fromAmt / g;
                            long den = f.toAmt / g;
                            if (!handConserved || Math.max(num, den) < Math.max(bestNum, bestDen)) {
                                handConserved = true;
                                bestNum = num;
                                bestDen = den;
                            }
                        }
                    }
                }
            }
            if (handConserved) {
                // Do not collapse 1:1 conversions between two distinct, independently world-obtainable
                // resources (e.g. a mod adding hand-craftable dirt <-> grass_block), so direct world
                // acquisition of each resource is preserved without unnecessary conversion steps.
                boolean distinctWorldSources = bestNum == 1L
                        && bestDen == 1L
                        && universe.worldTruth().worldSources().containsKey(universe.resourceOf(from))
                        && universe.worldTruth().worldSources().containsKey(universe.resourceOf(to));
                if (!distinctWorldSources) {
                    handConservedPairs.add(new ConservedPair(from, to, bestNum, bestDen));
                }
            } else if (anyConserved) {
                machineGatedPairsSkipped++;
            }
        }

        // Sort pairs by smallest ratio first so 1:1 / 1:4 / 1:9 pack together before higher tiers.
        handConservedPairs.sort(
            Comparator.<ConservedPair>comparingLong(cp -> Math.max(cp.num, cp.den))
                    .thenComparingLong(cp -> Math.min(cp.num, cp.den))
                    .thenComparingInt(ConservedPair::u)
                    .thenComparingInt(ConservedPair::v)
        );

        // 2. Bounded-span exact integer-lattice union-find over hand-craftable conserved pairs.
        //    Maintains finest-lattice positive integer weight wNum[x] (denominator is ALWAYS 1 after
        //    every committed merge, bounded by maxClassRatioSpan <= 10_000 — zero BigInteger garbage!).
        int[] parent = new int[resCount];
        long[] wNum = new long[resCount];
        @SuppressWarnings("unchecked")
        IntArrayList[] compMembers = new IntArrayList[resCount];
        for (int i = 0; i < resCount; i++) {
            parent[i] = i;
            wNum[i] = 1L;
        }

        int ratioSpanPairsSkipped = 0;
        int inconsistentRatioPairsSkipped = 0;
        long[] trialInts = new long[32];

        for (ConservedPair cp : handConservedPairs) {
            int ru = findRoot(parent, cp.u);
            int rv = findRoot(parent, cp.v);
            long edgeNum = cp.num;
            long edgeDen = cp.den;
            // Relation: value(v) / value(u) == edgeNum / edgeDen.
            if (ru == rv) {
                // Verify exact rational consistency: wNum[v] * edgeDen == wNum[u] * edgeNum.
                if (!isExactConserved(wNum[cp.v], edgeNum, edgeDen, wNum[cp.u])) {
                    inconsistentRatioPairsSkipped++;
                }
                continue;
            }

            IntArrayList listU = ensureMembers(compMembers, ru);
            IntArrayList listV = ensureMembers(compMembers, rv);
            int uSize = listU.size();
            int vSize = listV.size();
            int mergedSize = uSize + vSize;

            // Scale factor k = kNum/kDen applied to comp(rv) so value_new(v) = value(u) * (edgeNum / edgeDen):
            //   w_new(x in ru) = wNum[x] * kDen,  w_new(y in rv) = wNum[y] * kNum,  divided by global gcd.
            long kNum = safeMul(wNum[cp.u], edgeNum);
            long kDen = safeMul(wNum[cp.v], edgeDen);
            if (kNum <= 0L || kDen <= 0L) {
                BigInteger bkNum = BigInteger.valueOf(wNum[cp.u]).multiply(BigInteger.valueOf(edgeNum));
                BigInteger bkDen = BigInteger.valueOf(wNum[cp.v]).multiply(BigInteger.valueOf(edgeDen));
                BigInteger bkg = bkNum.gcd(bkDen);
                bkNum = bkNum.divide(bkg);
                bkDen = bkDen.divide(bkg);
                if (bkNum.bitLength() > 62 || bkDen.bitLength() > 62) {
                    ratioSpanPairsSkipped++;
                    continue;
                }
                kNum = bkNum.longValue();
                kDen = bkDen.longValue();
            } else {
                long kg = gcd(kNum, kDen);
                kNum /= kg;
                kDen /= kg;
            }

            if (trialInts.length < mergedSize) {
                trialInts = new long[Math.max(mergedSize, trialInts.length * 2)];
            }
            long gcdAll = 0L;
            boolean overflow = false;
            for (int i = 0; i < uSize; i++) {
                long val = safeMul(wNum[listU.getInt(i)], kDen);
                if (val <= 0L) {
                    overflow = true;
                    break;
                }
                trialInts[i] = val;
                gcdAll = gcdAll == 0L ? val : gcd(gcdAll, val);
            }
            if (!overflow) {
                for (int i = 0; i < vSize; i++) {
                    long val = safeMul(wNum[listV.getInt(i)], kNum);
                    if (val <= 0L) {
                        overflow = true;
                        break;
                    }
                    trialInts[uSize + i] = val;
                    gcdAll = gcdAll == 0L ? val : gcd(gcdAll, val);
                }
            }
            if (overflow) {
                ratioSpanPairsSkipped++;
                continue;
            }
            long maxMult = 0L;
            for (int i = 0; i < mergedSize; i++) {
                long norm = trialInts[i] / gcdAll;
                trialInts[i] = norm;
                if (norm > maxMult) {
                    maxMult = norm;
                }
            }
            if (maxMult > maxClassRatioSpan) {
                ratioSpanPairsSkipped++;
                continue;
            }

            // Commit merge into ru with normalized finest-lattice integer weights!
            for (int i = 0; i < uSize; i++) {
                wNum[listU.getInt(i)] = trialInts[i];
            }
            for (int i = 0; i < vSize; i++) {
                int m = listV.getInt(i);
                parent[m] = ru;
                wNum[m] = trialInts[uSize + i];
                listU.add(m);
            }
            compMembers[rv] = null;
        }

        // 3. Assign dense QuotientClass IDs 0..Q-1 and finest-lattice long multipliers.
        int[] resourceToClass = new int[resCount];
        long[] resourceMult = new long[resCount];
        Arrays.fill(resourceToClass, -1);

        int[][] classMemberArrs = new int[resCount][];
        long[][] classMultArrs = new long[resCount][];
        int[] classCanonicalRes = new int[resCount];
        long[] classMaxSpan = new long[resCount];
        double[] classUnitDivisor = new double[resCount];
        @SuppressWarnings("unchecked")
        List<InternalConversion>[] classInternalConvs = new List[resCount];
        int classCount = 0;

        for (int r = 0; r < resCount; r++) {
            if (resourceToClass[r] >= 0) {
                continue;
            }
            int root = findRoot(parent, r);
            IntArrayList mems = compMembers[root];
            int cid = classCount++;
            if (mems == null || mems.size() <= 1) {
                resourceToClass[r] = cid;
                resourceMult[r] = 1L;
                classMemberArrs[cid] = new int[]{r};
                classMultArrs[cid] = unitMult;
                classCanonicalRes[cid] = r;
                classMaxSpan[cid] = 1L;
                classUnitDivisor[cid] = universe.unitDivisorOf(r);
            } else {
                int sz = mems.size();
                int[] mArr = mems.toIntArray();
                Arrays.sort(mArr);
                long[] multArr = new long[sz];
                long maxSpan = 1L;
                int canonical = mArr[0];
                int bestExt = -1;
                long bestCanonMult = Long.MAX_VALUE;
                for (int i = 0; i < sz; i++) {
                    int m = mArr[i];
                    long mult = wNum[m];
                    resourceToClass[m] = cid;
                    resourceMult[m] = mult;
                    multArr[i] = mult;
                    if (mult > maxSpan) {
                        maxSpan = mult;
                    }
                    int ext = externalProducerCount[m];
                    if (ext > bestExt || (ext == bestExt && mult < bestCanonMult)) {
                        bestExt = ext;
                        bestCanonMult = mult;
                        canonical = m;
                    }
                }
                classMemberArrs[cid] = mArr;
                classMultArrs[cid] = multArr;
                classCanonicalRes[cid] = canonical;
                classMaxSpan[cid] = maxSpan;
                classUnitDivisor[cid] = universe.unitDivisorOf(canonical);
            }
        }

        // 4. Lift all recipes into quotient space, extract exact conserved internal conversions,
        //    build exact Bipartite Pool Hubs, and merge isomorphic quotient recipes.
        List<QuotientPoolHub> poolHubs = new ArrayList<>(Math.max(16, universe.poolCount()));
        Map<HubDedupKey, Integer> hubToId = new HashMap<>(Math.max(32, universe.poolCount() * 2));

        Map<QuotientRecipeSig, RecipeAccumulator> mergedRecipes = new LinkedHashMap<>(rawRecipes.size());
        int internalConversionRecipeCount = 0;

        // Memoize (rawPoolId -> quotient hubId & factored lattice scale) so shared pools are mapped
        // once across all 20k-100k recipes instead of allocating a hash map on every input slot!
        int rawPoolCount = universe.poolCount();
        int[] rawPoolToHubId = new int[rawPoolCount];
        long[] rawPoolScale = new long[rawPoolCount];
        Arrays.fill(rawPoolToHubId, -1);
        Int2LongLinkedOpenHashMap minMultScratch = new Int2LongLinkedOpenHashMap(16);
        Int2LongLinkedOpenHashMap detOutScratch = new Int2LongLinkedOpenHashMap(8);

        for (UniverseRecipe r : rawRecipes) {
            // Check if this is an exact conserved internal conversion inside a merged QuotientClass.
            if (isConservedInternalConversion(r, universe, resourceToClass, resourceMult)) {
                ConsumedInputSlot in = r.consumedInputs().get(0);
                ProducedOutputSlot out = r.outputs().get(0);
                int fromRes = universe.poolOf(in.poolId()).singletonResourceId();
                int toRes = out.resourceId();
                int cid = resourceToClass[fromRes];
                List<InternalConversion> convs = classInternalConvs[cid];
                if (convs == null) {
                    convs = new ArrayList<>(4);
                    classInternalConvs[cid] = convs;
                }
                convs.add(
                    new InternalConversion(r.recipeId(), r.key(), fromRes, in.amount(), toRes, out.amount())
                );
                internalConversionRecipeCount++;
                continue;
            }

            List<ConsumedInputSlot> rawInputs = r.consumedInputs();
            int rawInSize = rawInputs.size();
            List<QuotientInputSlot> qInputs = rawInSize == 0
                    ? List.of()
                    : (rawInSize == 1 ? null : new ArrayList<>(rawInSize));
            boolean inputOverflow = false;
            for (int ii = 0; ii < rawInSize; ii++) {
                ConsumedInputSlot in = rawInputs.get(ii);
                int rawPid = in.poolId();
                int hubId = rawPoolToHubId[rawPid];
                long gUnits;
                if (hubId >= 0) {
                    gUnits = rawPoolScale[rawPid];
                } else {
                    CandidatePool rawPool = universe.poolOf(rawPid);
                    int[] rawMembers = rawPool.memberIdsUnsafe();
                    if (rawMembers.length == 0) {
                        hubId = internHub(poolHubs, hubToId, rawPool.tag(), emptyIntArray, new long[0]);
                        gUnits = 1L;
                    } else if (rawMembers.length == 1) {
                        int rid = rawMembers[0];
                        int cid = resourceToClass[rid];
                        gUnits = resourceMult[rid];
                        hubId = internHub(poolHubs, hubToId, rawPool.tag(), new int[]{cid}, unitMult);
                    } else {
                        minMultScratch.clear();
                        for (int rid : rawMembers) {
                            int cid = resourceToClass[rid];
                            long mult = resourceMult[rid];
                            long prev = minMultScratch.getOrDefault(cid, Long.MAX_VALUE);
                            if (mult < prev) {
                                minMultScratch.put(cid, mult);
                            }
                        }
                        int hubLen = minMultScratch.size();
                        int[] hubClasses = new int[hubLen];
                        int idx = 0;
                        var kIt = minMultScratch.keySet().iterator();
                        while (kIt.hasNext()) {
                            hubClasses[idx++] = kIt.nextInt();
                        }
                        if (hubLen > 1) {
                            Arrays.sort(hubClasses);
                        }
                        long[] hubUnits = new long[hubLen];
                        gUnits = 0L;
                        for (int i = 0; i < hubLen; i++) {
                            long u = minMultScratch.get(hubClasses[i]);
                            hubUnits[i] = u;
                            gUnits = gUnits == 0L ? u : gcd(gUnits, u);
                        }
                        if (gUnits > 1L) {
                            for (int i = 0; i < hubLen; i++) {
                                hubUnits[i] /= gUnits;
                            }
                        }
                        hubId = internHub(poolHubs, hubToId, rawPool.tag(), hubClasses, hubUnits);
                    }
                    rawPoolToHubId[rawPid] = hubId;
                    rawPoolScale[rawPid] = gUnits;
                }
                long scaledSlotAmt = safeMul(in.amount(), gUnits);
                if (scaledSlotAmt <= 0L) {
                    inputOverflow = true;
                    break;
                }
                QuotientInputSlot qSlot = new QuotientInputSlot(hubId, scaledSlotAmt, in.matchMode(), in.predicate().isPresent());
                if (rawInSize == 1 || qInputs == null) {
                    qInputs = List.of(qSlot);
                } else {
                    qInputs.add(qSlot);
                }
            }
            if (inputOverflow || qInputs == null) {
                continue;
            }

            // Aggregate outputs in quotient class lattice units (exact deterministic outputs merged per class).
            List<ProducedOutputSlot> rawOuts = r.outputs();
            List<QuotientOutputSlot> qOutputs;
            if (rawOuts.isEmpty()) {
                qOutputs = List.of();
            } else if (rawOuts.size() == 1) {
                ProducedOutputSlot out = rawOuts.get(0);
                long latticeAmt = safeMul(out.amount(), resourceMult[out.resourceId()]);
                if (latticeAmt <= 0L) {
                    continue;
                }
                qOutputs = List.of(
                    new QuotientOutputSlot(
                        resourceToClass[out.resourceId()],
                        latticeAmt,
                        out.isDeterministic() ? 1.0f : out.chance()
                    )
                );
            } else {
                qOutputs = new ArrayList<>(rawOuts.size());
                boolean outputOverflow = false;
                detOutScratch.clear();
                List<QuotientOutputSlot> probOuts = null;
                for (int oi = 0; oi < rawOuts.size(); oi++) {
                    ProducedOutputSlot out = rawOuts.get(oi);
                    int cid = resourceToClass[out.resourceId()];
                    long latticeAmt = safeMul(out.amount(), resourceMult[out.resourceId()]);
                    if (latticeAmt <= 0L) {
                        outputOverflow = true;
                        break;
                    }
                    if (out.isDeterministic()) {
                        long prev = detOutScratch.getOrDefault(cid, 0L);
                        long sum = safeAdd(prev, latticeAmt);
                        if (sum <= 0L) {
                            outputOverflow = true;
                            break;
                        }
                        detOutScratch.put(cid, sum);
                    } else {
                        if (probOuts == null) {
                            probOuts = new ArrayList<>(2);
                        }
                        probOuts.add(new QuotientOutputSlot(cid, latticeAmt, out.chance()));
                    }
                }
                if (outputOverflow) {
                    continue;
                }
                if (!detOutScratch.isEmpty()) {
                    int[] outClasses = detOutScratch.keySet().toIntArray();
                    if (outClasses.length > 1) {
                        Arrays.sort(outClasses);
                    }
                    for (int oc : outClasses) {
                        qOutputs.add(new QuotientOutputSlot(oc, detOutScratch.get(oc), 1.0f));
                    }
                }
                if (probOuts != null) {
                    probOuts.sort(
                        Comparator.comparingInt(QuotientOutputSlot::classId)
                                .thenComparingLong(QuotientOutputSlot::latticeAmount)
                    );
                    qOutputs.addAll(probOuts);
                }
            }

            if (qInputs.size() > 1) {
                qInputs.sort(
                    Comparator.comparingInt(QuotientInputSlot::hubId)
                            .thenComparingLong(QuotientInputSlot::amount)
                            .thenComparing(QuotientInputSlot::matchMode)
                );
            }

            QuotientBranch branch = new QuotientBranch(r);

            QuotientRecipeSig sig = new QuotientRecipeSig(r.originKind(), qInputs, qOutputs, r.containerReturns());
            RecipeAccumulator acc = mergedRecipes.get(sig);
            if (acc == null) {
                mergedRecipes.put(
                    sig,
                    new RecipeAccumulator(r.originKind(), qInputs, qOutputs, r.containerReturns(), branch)
                );
            } else {
                acc.addBranch(branch);
            }
        }

        // 5. Finalize QuotientClasses, QuotientRecipes, and exact 2-pass primitive adjacency indices
        //    (eliminating ~45k temporary IntArrayList objects and redundant copies!).
        List<QuotientClass> finalClasses = new ArrayList<>(classCount);
        for (int cid = 0; cid < classCount; cid++) {
            finalClasses.add(
                new QuotientClass(
                    cid,
                    classCanonicalRes[cid],
                    classMemberArrs[cid],
                    classMultArrs[cid],
                    classMaxSpan[cid],
                    classUnitDivisor[cid],
                    classInternalConvs[cid] != null ? classInternalConvs[cid] : List.of()
                )
            );
        }

        int finalRecCount = mergedRecipes.size();
        int hubCount = poolHubs.size();
        List<QuotientRecipe> finalRecipes = new ArrayList<>(finalRecCount);
        int[] prodCount = new int[classCount];
        int[] directConsCount = new int[classCount];
        int[] hubConsCount = new int[hubCount];
        int[] seenOutEpoch = new int[classCount];
        int[] seenDirectEpoch = new int[classCount];
        int[] seenHubEpoch = new int[hubCount];

        int nextQRecId = 0;
        for (RecipeAccumulator acc : mergedRecipes.values()) {
            int qrid = nextQRecId++;
            int epoch = qrid + 1;
            QuotientRecipe qr = new QuotientRecipe(
                qrid,
                acc.originKind,
                acc.inputs,
                acc.outputs,
                acc.containerReturns,
                acc.toBranchList()
            );
            finalRecipes.add(qr);

            List<QuotientOutputSlot> qOuts = qr.outputs();
            for (int oi = 0; oi < qOuts.size(); oi++) {
                int oc = qOuts.get(oi).classId();
                if (seenOutEpoch[oc] != epoch) {
                    seenOutEpoch[oc] = epoch;
                    prodCount[oc]++;
                }
            }
            List<QuotientInputSlot> qIns = qr.inputs();
            for (int ii = 0; ii < qIns.size(); ii++) {
                int hid = qIns.get(ii).hubId();
                QuotientPoolHub hub = poolHubs.get(hid);
                if (hub.isSingleton()) {
                    int cid = hub.memberClassIdsUnsafe()[0];
                    if (seenDirectEpoch[cid] != epoch) {
                        seenDirectEpoch[cid] = epoch;
                        directConsCount[cid]++;
                    }
                } else if (hub.size() > 1 && seenHubEpoch[hid] != epoch) {
                    seenHubEpoch[hid] = epoch;
                    hubConsCount[hid]++;
                }
            }
        }

        int[][] prodAdj = allocateAdj(prodCount);
        int[][] directConsAdj = allocateAdj(directConsCount);
        int[][] hubConsAdj = allocateAdj(hubConsCount);
        Arrays.fill(prodCount, 0);
        Arrays.fill(directConsCount, 0);
        Arrays.fill(hubConsCount, 0);
        Arrays.fill(seenOutEpoch, 0);
        Arrays.fill(seenDirectEpoch, 0);
        Arrays.fill(seenHubEpoch, 0);

        for (int qrid = 0; qrid < finalRecCount; qrid++) {
            int epoch = qrid + 1;
            QuotientRecipe qr = finalRecipes.get(qrid);
            List<QuotientOutputSlot> qOuts = qr.outputs();
            for (int oi = 0; oi < qOuts.size(); oi++) {
                int oc = qOuts.get(oi).classId();
                if (seenOutEpoch[oc] != epoch) {
                    seenOutEpoch[oc] = epoch;
                    prodAdj[oc][prodCount[oc]++] = qrid;
                }
            }
            List<QuotientInputSlot> qIns = qr.inputs();
            for (int ii = 0; ii < qIns.size(); ii++) {
                int hid = qIns.get(ii).hubId();
                QuotientPoolHub hub = poolHubs.get(hid);
                if (hub.isSingleton()) {
                    int cid = hub.memberClassIdsUnsafe()[0];
                    if (seenDirectEpoch[cid] != epoch) {
                        seenDirectEpoch[cid] = epoch;
                        directConsAdj[cid][directConsCount[cid]++] = qrid;
                    }
                } else if (hub.size() > 1 && seenHubEpoch[hid] != epoch) {
                    seenHubEpoch[hid] = epoch;
                    hubConsAdj[hid][hubConsCount[hid]++] = qrid;
                }
            }
        }

        int[] classHubCount = new int[classCount];
        for (int hi = 0; hi < hubCount; hi++) {
            QuotientPoolHub hub = poolHubs.get(hi);
            if (hub.size() <= 1) {
                continue;
            }
            for (int cid : hub.memberClassIdsUnsafe()) {
                classHubCount[cid]++;
            }
        }
        int[][] classHubAdj = allocateAdj(classHubCount);
        Arrays.fill(classHubCount, 0);
        for (int hi = 0; hi < hubCount; hi++) {
            QuotientPoolHub hub = poolHubs.get(hi);
            if (hub.size() <= 1) {
                continue;
            }
            int hubId = hub.hubId();
            for (int cid : hub.memberClassIdsUnsafe()) {
                classHubAdj[cid][classHubCount[cid]++] = hubId;
            }
        }

        return new QuotientGraph(
            universe,
            finalClasses,
            resourceToClass,
            resourceMult,
            poolHubs,
            finalRecipes,
            prodAdj,
            directConsAdj,
            classHubAdj,
            hubConsAdj,
            internalConversionRecipeCount,
            machineGatedPairsSkipped,
            ratioSpanPairsSkipped,
            inconsistentRatioPairsSkipped
        );
    }

    private static boolean isConservedInternalConversion(
        UniverseRecipe r,
        RecipeUniverse universe,
        int[] resourceToClass,
        long[] resourceMult
    ) {
        if (r.originKind() != RecipeOriginKind.standard
                || !r.handCraftable()
                || !r.channelRequirements().isEmpty()
                || !r.containerReturns().isEmpty()
                || r.consumedInputs().size() != 1
                || r.outputs().size() != 1) {
            return false;
        }
        ConsumedInputSlot in = r.consumedInputs().get(0);
        ProducedOutputSlot out = r.outputs().get(0);
        if (!out.isDeterministic() || in.predicate().isPresent()) {
            return false;
        }
        CandidatePool pool = universe.poolOf(in.poolId());
        if (!pool.isSingleton()) {
            return false;
        }
        int from = pool.singletonResourceId();
        int to = out.resourceId();
        if (resourceToClass[from] != resourceToClass[to]) {
            return false;
        }
        long inLat = safeMul(in.amount(), resourceMult[from]);
        long outLat = safeMul(out.amount(), resourceMult[to]);
        if (inLat > 0L && outLat > 0L) {
            return inLat == outLat;
        }
        BigInteger inBig = BigInteger.valueOf(in.amount()).multiply(BigInteger.valueOf(resourceMult[from]));
        BigInteger outBig = BigInteger.valueOf(out.amount()).multiply(BigInteger.valueOf(resourceMult[to]));
        return inBig.equals(outBig);
    }

    private record HubDedupKey(Optional<TagKey<?>> tag, int hash, int[] classes, long[] units) {
        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof HubDedupKey o)) return false;
            return hash == o.hash
                    && tag.equals(o.tag)
                    && Arrays.equals(classes, o.classes)
                    && Arrays.equals(units, o.units);
        }

        @Override
        public int hashCode() {
            return 31 * tag.hashCode() + hash;
        }
    }

    private static int internHub(
        List<QuotientPoolHub> hubs,
        Map<HubDedupKey, Integer> hubToId,
        Optional<TagKey<?>> tag,
        int[] classes,
        long[] units
    ) {
        int h = 31 * Arrays.hashCode(classes) + Arrays.hashCode(units);
        HubDedupKey key = new HubDedupKey(tag, h, classes, units);
        Integer existing = hubToId.get(key);
        if (existing != null) {
            return existing;
        }
        int id = hubs.size();
        hubs.add(new QuotientPoolHub(id, tag, classes, units));
        hubToId.put(key, id);
        return id;
    }

    private record QuotientRecipeSig(
        RecipeOriginKind originKind,
        List<QuotientInputSlot> inputs,
        List<QuotientOutputSlot> outputs,
        List<ContainerReturnSlot> containerReturns
    ) {}

    private static final class RecipeAccumulator {
        final RecipeOriginKind originKind;
        final List<QuotientInputSlot> inputs;
        final List<QuotientOutputSlot> outputs;
        final List<ContainerReturnSlot> containerReturns;
        final QuotientBranch firstBranch;
        @Nullable
        List<QuotientBranch> multiBranches;

        RecipeAccumulator(
            RecipeOriginKind originKind,
            List<QuotientInputSlot> inputs,
            List<QuotientOutputSlot> outputs,
            List<ContainerReturnSlot> containerReturns,
            QuotientBranch firstBranch
        ) {
            this.originKind = originKind;
            this.inputs = inputs;
            this.outputs = outputs;
            this.containerReturns = containerReturns;
            this.firstBranch = firstBranch;
        }

        void addBranch(QuotientBranch branch) {
            if (multiBranches == null) {
                multiBranches = new ArrayList<>(4);
                multiBranches.add(firstBranch);
            }
            multiBranches.add(branch);
        }

        List<QuotientBranch> toBranchList() {
            return multiBranches == null ? List.of(firstBranch) : multiBranches;
        }
    }

    private static int[][] allocateAdj(int[] counts) {
        int[][] out = new int[counts.length][];
        for (int i = 0; i < counts.length; i++) {
            int c = counts[i];
            out[i] = c == 0 ? emptyIntArray : new int[c];
        }
        return out;
    }

    private static int findRoot(int[] parent, int x) {
        int r = x;
        while (parent[r] != r) {
            r = parent[r];
        }
        int cur = x;
        while (cur != r) {
            int next = parent[cur];
            parent[cur] = r;
            cur = next;
        }
        return r;
    }

    private static IntArrayList ensureMembers(IntArrayList[] compMembers, int root) {
        IntArrayList list = compMembers[root];
        if (list == null) {
            list = new IntArrayList(4);
            list.add(root);
            compMembers[root] = list;
        }
        return list;
    }

    private static boolean isExactConserved(long a, long b, long c, long d) {
        if (a <= 3_000_000_000L && b <= 3_000_000_000L && c <= 3_000_000_000L && d <= 3_000_000_000L) {
            return a * c == b * d;
        }
        return BigInteger.valueOf(a)
                .multiply(BigInteger.valueOf(c))
                .equals(BigInteger.valueOf(b).multiply(BigInteger.valueOf(d)));
    }

    private static long gcd(long a, long b) {
        long x = Math.abs(a);
        long y = Math.abs(b);
        while (y != 0L) {
            long t = x % y;
            x = y;
            y = t;
        }
        return Math.max(1L, x);
    }

    private static BigInteger lcm(BigInteger a, BigInteger b) {
        if (a.equals(BigInteger.ZERO) || b.equals(BigInteger.ZERO)) {
            return BigInteger.ONE;
        }
        return a.divide(a.gcd(b)).multiply(b);
    }

    private static long safeMul(long a, long b) {
        if (a <= 0L || b <= 0L) return -1L;
        if (a > Long.MAX_VALUE / b) return -1L;
        return a * b;
    }

    private static long safeAdd(long a, long b) {
        if (a < 0L || b < 0L) return -1L;
        if (a > Long.MAX_VALUE - b) return -1L;
        return a + b;
    }
}
