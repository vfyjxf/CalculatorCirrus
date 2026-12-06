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
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.tags.TagKey;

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

    private record OrderedPair(int from, int to) {}

    private record DirectedSiso(int recipeId, int from, long fromAmt, int to, long toAmt, boolean handOnlyFree) {}

    private record ConservedPair(int u, int v, long num, long den) {}

    public QuotientGraph compress(RecipeUniverse universe) {
        Objects.requireNonNull(universe, "universe");
        int resCount = universe.resourceCount();
        List<UniverseRecipe> rawRecipes = universe.recipes();

        // 1. Collect all deterministic SISO same-content-type edges to identify conserved pairs
        //    and explicitly count machine-gated pairs skipped for analytics transparency.
        Map<OrderedPair, List<DirectedSiso>> sisoByPair = new HashMap<>(4096);
        int[] externalProducerCount = new int[resCount];
        for (UniverseRecipe r : rawRecipes) {
            if (r.originKind() != RecipeOriginKind.standard) {
                continue;
            }
            for (ProducedOutputSlot out : r.outputs()) {
                externalProducerCount[out.resourceId()]++;
            }
            if (r.consumedInputs().size() != 1 || r.outputs().size() != 1) {
                continue;
            }
            ConsumedInputSlot in = r.consumedInputs().get(0);
            ProducedOutputSlot out = r.outputs().get(0);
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
            sisoByPair.computeIfAbsent(new OrderedPair(from, to), k -> new ArrayList<>(2))
                    .add(new DirectedSiso(r.recipeId(), from, in.amount(), to, out.amount(), handOnlyFree));
        }

        List<ConservedPair> handConservedPairs = new ArrayList<>();
        int machineGatedPairsSkipped = 0;

        for (Map.Entry<OrderedPair, List<DirectedSiso>> entry : sisoByPair.entrySet()) {
            OrderedPair p = entry.getKey();
            if (p.from >= p.to) {
                continue;
            }
            List<DirectedSiso> revList = sisoByPair.get(new OrderedPair(p.to, p.from));
            if (revList == null || revList.isEmpty()) {
                continue;
            }
            List<DirectedSiso> fwdList = entry.getValue();
            boolean anyConserved = false;
            boolean handConserved = false;
            long bestNum = 0L;
            long bestDen = 0L;
            for (DirectedSiso f : fwdList) {
                for (DirectedSiso rev : revList) {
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
                        && universe.worldTruth().worldSources().containsKey(universe.resourceOf(p.from))
                        && universe.worldTruth().worldSources().containsKey(universe.resourceOf(p.to));
                if (!distinctWorldSources) {
                    handConservedPairs.add(new ConservedPair(p.from, p.to, bestNum, bestDen));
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

        // 2. Bounded-span exact rational union-find over hand-craftable conserved pairs.
        //    Maintains value(x) = wNum[x] / wDen[x] relative to its component root.
        int[] parent = new int[resCount];
        BigInteger[] wNum = new BigInteger[resCount];
        BigInteger[] wDen = new BigInteger[resCount];
        @SuppressWarnings("unchecked")
        IntArrayList[] compMembers = new IntArrayList[resCount];
        for (int i = 0; i < resCount; i++) {
            parent[i] = i;
            wNum[i] = BigInteger.ONE;
            wDen[i] = BigInteger.ONE;
        }

        int ratioSpanPairsSkipped = 0;
        int inconsistentRatioPairsSkipped = 0;

        for (ConservedPair cp : handConservedPairs) {
            int ru = findRoot(parent, cp.u);
            int rv = findRoot(parent, cp.v);
            BigInteger edgeNum = BigInteger.valueOf(cp.num);
            BigInteger edgeDen = BigInteger.valueOf(cp.den);
            // Relation: value(v) / value(u) == edgeNum / edgeDen.
            if (ru == rv) {
                // Verify exact rational consistency: w(v)/w(u) == edgeNum/edgeDen.
                BigInteger lhs = wNum[cp.v].multiply(wDen[cp.u]).multiply(edgeDen);
                BigInteger rhs = wDen[cp.v].multiply(wNum[cp.u]).multiply(edgeNum);
                if (!lhs.equals(rhs)) {
                    inconsistentRatioPairsSkipped++;
                }
                continue;
            }

            IntArrayList listU = ensureMembers(compMembers, ru);
            IntArrayList listV = ensureMembers(compMembers, rv);
            // Scale factor k = kNum/kDen applied to comp(rv) so value_new(v) = value(u) * (edgeNum / edgeDen):
            //   w_new(x in rv) = w(x) * k, where k = (w(u) / w(v)) * (edgeNum / edgeDen).
            BigInteger kNum = wNum[cp.u].multiply(wDen[cp.v]).multiply(edgeNum);
            BigInteger kDen = wDen[cp.u].multiply(wNum[cp.v]).multiply(edgeDen);
            BigInteger kg = kNum.gcd(kDen);
            kNum = kNum.divide(kg);
            kDen = kDen.divide(kg);

            int mergedSize = listU.size() + listV.size();
            BigInteger[] trialNums = new BigInteger[mergedSize];
            BigInteger[] trialDens = new BigInteger[mergedSize];
            BigInteger lcmDen = BigInteger.ONE;
            for (int i = 0; i < listU.size(); i++) {
                int m = listU.getInt(i);
                trialNums[i] = wNum[m];
                trialDens[i] = wDen[m];
                lcmDen = lcm(lcmDen, trialDens[i]);
            }
            for (int i = 0; i < listV.size(); i++) {
                int m = listV.getInt(i);
                BigInteger tn = wNum[m].multiply(kNum);
                BigInteger td = wDen[m].multiply(kDen);
                BigInteger g = tn.gcd(td);
                tn = tn.divide(g);
                td = td.divide(g);
                trialNums[listU.size() + i] = tn;
                trialDens[listU.size() + i] = td;
                lcmDen = lcm(lcmDen, td);
            }

            // Compute finest integer lattice multipliers and check max span <= maxClassRatioSpan.
            BigInteger[] ints = new BigInteger[mergedSize];
            BigInteger gcdAll = BigInteger.ZERO;
            for (int i = 0; i < mergedSize; i++) {
                ints[i] = trialNums[i].multiply(lcmDen.divide(trialDens[i]));
                gcdAll = gcdAll.equals(BigInteger.ZERO) ? ints[i] : gcdAll.gcd(ints[i]);
            }
            BigInteger maxMult = BigInteger.ZERO;
            for (int i = 0; i < mergedSize; i++) {
                ints[i] = ints[i].divide(gcdAll);
                if (ints[i].compareTo(maxMult) > 0) {
                    maxMult = ints[i];
                }
            }
            if (maxMult.compareTo(BigInteger.valueOf(maxClassRatioSpan)) > 0) {
                ratioSpanPairsSkipped++;
                continue;
            }

            // Commit merge into ru with normalized finest-lattice integer weights (den = 1)!
            int uSize = listU.size();
            for (int i = 0; i < uSize; i++) {
                int m = listU.getInt(i);
                wNum[m] = ints[i];
                wDen[m] = BigInteger.ONE;
            }
            for (int i = 0; i < listV.size(); i++) {
                int m = listV.getInt(i);
                parent[m] = ru;
                wNum[m] = ints[uSize + i];
                wDen[m] = BigInteger.ONE;
                listU.add(m);
            }
            compMembers[rv] = null;
        }

        // 3. Assign dense QuotientClass IDs 0..Q-1 and finest-lattice long multipliers.
        int[] resourceToClass = new int[resCount];
        long[] resourceMult = new long[resCount];
        Arrays.fill(resourceToClass, -1);

        List<int[]> classMemberArrs = new ArrayList<>(resCount);
        List<long[]> classMultArrs = new ArrayList<>(resCount);
        List<Integer> classCanonicalRes = new ArrayList<>(resCount);
        List<Long> classMaxSpan = new ArrayList<>(resCount);
        List<Double> classUnitDivisor = new ArrayList<>(resCount);
        List<List<InternalConversion>> classInternalConvs = new ArrayList<>(resCount);

        for (int r = 0; r < resCount; r++) {
            if (resourceToClass[r] >= 0) {
                continue;
            }
            int root = findRoot(parent, r);
            IntArrayList mems = compMembers[root];
            int cid = classMemberArrs.size();
            if (mems == null || mems.size() <= 1) {
                resourceToClass[r] = cid;
                resourceMult[r] = 1L;
                classMemberArrs.add(new int[]{r});
                classMultArrs.add(new long[]{1L});
                classCanonicalRes.add(r);
                classMaxSpan.add(1L);
                classUnitDivisor.add(universe.unitDivisorOf(r));
                classInternalConvs.add(new ArrayList<>(0));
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
                    long mult = wNum[m].longValueExact();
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
                classMemberArrs.add(mArr);
                classMultArrs.add(multArr);
                classCanonicalRes.add(canonical);
                classMaxSpan.add(maxSpan);
                classUnitDivisor.add(universe.unitDivisorOf(canonical));
                classInternalConvs.add(new ArrayList<>(sz));
            }
        }
        int classCount = classMemberArrs.size();

        // 4. Lift all recipes into quotient space, extract exact conserved internal conversions,
        //    build exact Bipartite Pool Hubs, and merge isomorphic quotient recipes.
        List<QuotientPoolHub> poolHubs = new ArrayList<>(Math.max(16, universe.poolCount()));
        Map<HubDedupKey, Integer> hubToId = new HashMap<>(Math.max(32, universe.poolCount() * 2));

        Map<QuotientRecipeSig, RecipeAccumulator> mergedRecipes = new LinkedHashMap<>(rawRecipes.size());
        int internalConversionRecipeCount = 0;

        for (UniverseRecipe r : rawRecipes) {
            // Check if this is an exact conserved internal conversion inside a merged QuotientClass.
            if (isConservedInternalConversion(r, universe, resourceToClass, resourceMult)) {
                ConsumedInputSlot in = r.consumedInputs().get(0);
                ProducedOutputSlot out = r.outputs().get(0);
                int fromRes = universe.poolOf(in.poolId()).singletonResourceId();
                int toRes = out.resourceId();
                int cid = resourceToClass[fromRes];
                classInternalConvs.get(cid).add(
                    new InternalConversion(r.recipeId(), r.key(), fromRes, in.amount(), toRes, out.amount())
                );
                internalConversionRecipeCount++;
                continue;
            }

            List<QuotientInputSlot> qInputs = new ArrayList<>(r.consumedInputs().size());
            boolean inputOverflow = false;
            for (ConsumedInputSlot in : r.consumedInputs()) {
                CandidatePool rawPool = universe.poolOf(in.poolId());
                int[] rawMembers = rawPool.memberIdsUnsafe();
                if (rawMembers.length == 0) {
                    int emptyHub = internHub(poolHubs, hubToId, rawPool.tag(), new int[0], new long[0]);
                    qInputs.add(new QuotientInputSlot(emptyHub, in.amount(), in.matchMode(), in.predicate().isPresent()));
                    continue;
                }
                // Map each raw candidate into (classId -> minimum lattice amount needed per 1 abstract slot unit).
                Int2LongLinkedOpenHashMap minMultByClass = new Int2LongLinkedOpenHashMap(rawMembers.length * 2);
                for (int rid : rawMembers) {
                    int cid = resourceToClass[rid];
                    long mult = resourceMult[rid];
                    long prev = minMultByClass.getOrDefault(cid, Long.MAX_VALUE);
                    if (mult < prev) {
                        minMultByClass.put(cid, mult);
                    }
                }
                int hubLen = minMultByClass.size();
                int[] hubClasses = new int[hubLen];
                int idx = 0;
                var kIt = minMultByClass.keySet().iterator();
                while (kIt.hasNext()) {
                    hubClasses[idx++] = kIt.nextInt();
                }
                Arrays.sort(hubClasses);
                long[] hubUnits = new long[hubLen];
                long gUnits = 0L;
                for (int i = 0; i < hubLen; i++) {
                    long u = minMultByClass.get(hubClasses[i]);
                    hubUnits[i] = u;
                    gUnits = gUnits == 0L ? u : gcd(gUnits, u);
                }
                // Factor common multiplier gUnits into slot.amount so identical pools share ONE hub!
                long scaledSlotAmt = safeMul(in.amount(), gUnits);
                if (scaledSlotAmt <= 0L) {
                    inputOverflow = true;
                    break;
                }
                if (gUnits > 1L) {
                    for (int i = 0; i < hubLen; i++) {
                        hubUnits[i] /= gUnits;
                    }
                }
                int hubId = internHub(poolHubs, hubToId, rawPool.tag(), hubClasses, hubUnits);
                qInputs.add(new QuotientInputSlot(hubId, scaledSlotAmt, in.matchMode(), in.predicate().isPresent()));
            }
            if (inputOverflow) {
                continue;
            }

            // Aggregate outputs in quotient class lattice units (exact deterministic outputs merged per class).
            List<QuotientOutputSlot> qOutputs = new ArrayList<>(r.outputs().size());
            boolean outputOverflow = false;
            Int2LongLinkedOpenHashMap detOutByClass = new Int2LongLinkedOpenHashMap(r.outputs().size() * 2);
            List<QuotientOutputSlot> probOuts = null;
            for (ProducedOutputSlot out : r.outputs()) {
                int cid = resourceToClass[out.resourceId()];
                long latticeAmt = safeMul(out.amount(), resourceMult[out.resourceId()]);
                if (latticeAmt <= 0L) {
                    outputOverflow = true;
                    break;
                }
                if (out.isDeterministic()) {
                    long prev = detOutByClass.getOrDefault(cid, 0L);
                    long sum = safeAdd(prev, latticeAmt);
                    if (sum <= 0L) {
                        outputOverflow = true;
                        break;
                    }
                    detOutByClass.put(cid, sum);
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
            if (!detOutByClass.isEmpty()) {
                int[] outClasses = detOutByClass.keySet().toIntArray();
                Arrays.sort(outClasses);
                for (int oc : outClasses) {
                    qOutputs.add(new QuotientOutputSlot(oc, detOutByClass.get(oc), 1.0f));
                }
            }
            if (probOuts != null) {
                probOuts.sort(
                    Comparator.comparingInt(QuotientOutputSlot::classId)
                            .thenComparingLong(QuotientOutputSlot::latticeAmount)
                );
                qOutputs.addAll(probOuts);
            }

            qInputs.sort(
                Comparator.comparingInt(QuotientInputSlot::hubId)
                        .thenComparingLong(QuotientInputSlot::amount)
                        .thenComparing(QuotientInputSlot::matchMode)
            );

            QuotientBranch branch = new QuotientBranch(
                r.recipeId(),
                r.key(),
                r.systemId(),
                r.capability(),
                r.compatibleMachines(),
                r.handCraftable(),
                r.evidenceTier(),
                r.structuralFidelity(),
                r.systemTags(),
                r.categoryTags(),
                r.channelRequirements(),
                r.durationTicks(),
                r.energyFe()
            );

            QuotientRecipeSig sig = new QuotientRecipeSig(r.originKind(), qInputs, qOutputs, r.containerReturns());
            RecipeAccumulator acc = mergedRecipes.computeIfAbsent(
                sig,
                k -> new RecipeAccumulator(r.originKind(), qInputs, qOutputs, r.containerReturns())
            );
            acc.branches.add(branch);
        }

        // 5. Finalize QuotientClasses, QuotientRecipes, and adjacency indices.
        List<QuotientClass> finalClasses = new ArrayList<>(classCount);
        for (int cid = 0; cid < classCount; cid++) {
            finalClasses.add(
                new QuotientClass(
                    cid,
                    classCanonicalRes.get(cid),
                    classMemberArrs.get(cid),
                    classMultArrs.get(cid),
                    classMaxSpan.get(cid),
                    classUnitDivisor.get(cid),
                    classInternalConvs.get(cid)
                )
            );
        }

        List<QuotientRecipe> finalRecipes = new ArrayList<>(mergedRecipes.size());
        @SuppressWarnings("unchecked")
        IntArrayList[] prodLists = new IntArrayList[classCount];
        @SuppressWarnings("unchecked")
        IntArrayList[] directConsLists = new IntArrayList[classCount];
        @SuppressWarnings("unchecked")
        IntArrayList[] hubConsLists = new IntArrayList[poolHubs.size()];

        int nextQRecId = 0;
        for (RecipeAccumulator acc : mergedRecipes.values()) {
            int qrid = nextQRecId++;
            QuotientRecipe qr = new QuotientRecipe(
                qrid,
                acc.originKind,
                acc.inputs,
                acc.outputs,
                acc.containerReturns,
                acc.branches
            );
            finalRecipes.add(qr);

            IntOpenHashSet seenOut = new IntOpenHashSet(qr.outputs().size() * 2);
            for (QuotientOutputSlot out : qr.outputs()) {
                if (seenOut.add(out.classId())) {
                    if (prodLists[out.classId()] == null) {
                        prodLists[out.classId()] = new IntArrayList(4);
                    }
                    prodLists[out.classId()].add(qrid);
                }
            }
            IntOpenHashSet seenHub = new IntOpenHashSet(qr.inputs().size() * 2);
            IntOpenHashSet seenDirect = new IntOpenHashSet(qr.inputs().size() * 2);
            for (QuotientInputSlot in : qr.inputs()) {
                int hid = in.hubId();
                QuotientPoolHub hub = poolHubs.get(hid);
                if (hub.isSingleton()) {
                    int cid = hub.memberClassIdsUnsafe()[0];
                    if (seenDirect.add(cid)) {
                        if (directConsLists[cid] == null) {
                            directConsLists[cid] = new IntArrayList(4);
                        }
                        directConsLists[cid].add(qrid);
                    }
                } else if (hub.size() > 1 && seenHub.add(hid)) {
                    if (hubConsLists[hid] == null) {
                        hubConsLists[hid] = new IntArrayList(4);
                    }
                    hubConsLists[hid].add(qrid);
                }
            }
        }

        @SuppressWarnings("unchecked")
        IntArrayList[] classHubLists = new IntArrayList[classCount];
        for (QuotientPoolHub hub : poolHubs) {
            if (hub.size() <= 1) {
                continue;
            }
            for (int cid : hub.memberClassIdsUnsafe()) {
                if (classHubLists[cid] == null) {
                    classHubLists[cid] = new IntArrayList(4);
                }
                classHubLists[cid].add(hub.hubId());
            }
        }

        return new QuotientGraph(
            universe,
            finalClasses,
            resourceToClass,
            resourceMult,
            poolHubs,
            finalRecipes,
            toPrimitiveAdj(prodLists),
            toPrimitiveAdj(directConsLists),
            toPrimitiveAdj(classHubLists),
            toPrimitiveAdj(hubConsLists),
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
        BigInteger inLat = BigInteger.valueOf(in.amount()).multiply(BigInteger.valueOf(resourceMult[from]));
        BigInteger outLat = BigInteger.valueOf(out.amount()).multiply(BigInteger.valueOf(resourceMult[to]));
        return inLat.equals(outLat);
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
        final List<QuotientBranch> branches = new ArrayList<>(2);

        RecipeAccumulator(
            RecipeOriginKind originKind,
            List<QuotientInputSlot> inputs,
            List<QuotientOutputSlot> outputs,
            List<ContainerReturnSlot> containerReturns
        ) {
            this.originKind = originKind;
            this.inputs = inputs;
            this.outputs = outputs;
            this.containerReturns = containerReturns;
        }
    }

    private static int[][] toPrimitiveAdj(IntArrayList[] lists) {
        int[][] out = new int[lists.length][];
        int[] empty = new int[0];
        for (int i = 0; i < lists.length; i++) {
            out[i] = lists[i] != null ? lists[i].toIntArray() : empty;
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
