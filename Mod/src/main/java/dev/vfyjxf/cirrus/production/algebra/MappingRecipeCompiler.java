package dev.vfyjxf.cirrus.production.algebra;

import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.CompiledMappingRecipe;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.MappingEntry;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ContainerReturnSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure graph-topology compiler that extracts {@link CompiledMappingCatalog} from a
 * {@link RecipeUniverse} and {@link QuotientGraph} with zero mod/item hardcoding.
 *
 * <p>Algorithm:
 * <ol>
 *     <li><b>Round 0 codomain seeds ({@code S_0}):</b> every distinct multi-member consumer pool
 *         ({@link QuotientPoolHub} with {@code |members| >= 2}, with or without a {@link TagKey}).</li>
 *     <li><b>Template bucketing:</b> for each seed {@code S}, group eligible deterministic recipes
 *         producing {@code y in S} (with {@code y} absent from the varying axis input pool) by
 *         exact structural template signature (crafting system, capability, machines, catalysts,
 *         output stoichiometry, fixed auxiliary input slots, and axis input amount).</li>
 *     <li><b>Exact domain/codomain proof:</b> any bucket covering {@code >= 2} distinct outputs and
 *         {@code >= 2} distinct axis input pools becomes a {@link CompiledMappingRecipe} whose
 *         codomain {@code Y} is the exact set of produced outputs and whose domain {@code X} is
 *         the exact union of axis input pools.</li>
 *     <li><b>Pullback closure:</b> newly discovered domains {@code X} become seeds for the next
 *         round (up to {@value #maxPullbackRounds} rounds), capturing multi-hop polymorphic chains
 *         even when intermediate sets have no tag or direct consumer hub.</li>
 * </ol>
 */
public final class MappingRecipeCompiler {

    private static final int maxDistinctInputGroups = 4;
    private static final int maxPullbackRounds = 3;
    private static final int[] emptyInts = new int[0];

    private record GroupedInput(int poolId, long amount, SlotMatchMode matchMode) implements Comparable<GroupedInput> {
        @Override
        public int compareTo(GroupedInput o) {
            int c = Integer.compare(poolId, o.poolId);
            if (c != 0) {
                return c;
            }
            c = Long.compare(amount, o.amount);
            return c != 0 ? c : Integer.compare(matchMode.ordinal(), o.matchMode.ordinal());
        }
    }

    private record ChannelSig(
        ChannelKind kind,
        int poolId,
        long requiredCount,
        int durabilityCostPerBatch
    ) implements Comparable<ChannelSig> {
        @Override
        public int compareTo(ChannelSig o) {
            int c = Integer.compare(kind.ordinal(), o.kind.ordinal());
            if (c != 0) {
                return c;
            }
            c = Integer.compare(poolId, o.poolId);
            if (c != 0) {
                return c;
            }
            c = Long.compare(requiredCount, o.requiredCount);
            return c != 0 ? c : Integer.compare(durabilityCostPerBatch, o.durabilityCostPerBatch);
        }
    }

    private record ExtraOutputSig(int resourceId, long amount, int chanceBits) implements Comparable<ExtraOutputSig> {
        @Override
        public int compareTo(ExtraOutputSig o) {
            int c = Integer.compare(resourceId, o.resourceId);
            if (c != 0) {
                return c;
            }
            c = Long.compare(amount, o.amount);
            return c != 0 ? c : Integer.compare(chanceBits, o.chanceBits);
        }
    }

    private record ReturnSig(int resourceId, long amount) implements Comparable<ReturnSig> {
        @Override
        public int compareTo(ReturnSig o) {
            int c = Integer.compare(resourceId, o.resourceId);
            return c != 0 ? c : Long.compare(amount, o.amount);
        }
    }

    /**
     * Exact structural isomorphism signature for a parameterized recipe family.
     */
    private record TemplateSignature(
        Namespace systemId,
        MachineCapabilityId capability,
        boolean handCraftable,
        List<String> machineKeys,
        List<ChannelSig> channels,
        long axisInputAmount,
        SlotMatchMode axisMatchMode,
        List<GroupedInput> auxSlots,
        long primaryOutputAmount,
        List<ExtraOutputSig> extraOutputs,
        List<ReturnSig> containerReturns
    ) {}

    private record PreparedRecipe(
        int recipeId,
        Namespace systemId,
        MachineCapabilityId capability,
        boolean handCraftable,
        List<String> machineKeys,
        List<ChannelSig> channels,
        List<GroupedInput> inputGroups,
        List<ProducedOutputSlot> outputs,
        List<ReturnSig> containerReturns
    ) {}

    private record IntArrayKey(int[] values, int hash) {
        static IntArrayKey ofSorted(int[] sorted) {
            return new IntArrayKey(sorted, Arrays.hashCode(sorted));
        }

        @Override
        public boolean equals(Object obj) {
            return this == obj
                    || (obj instanceof IntArrayKey o && hash == o.hash && Arrays.equals(values, o.values));
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    public CompiledMappingCatalog compile(RecipeUniverse universe, QuotientGraph quotientGraph) {
        Objects.requireNonNull(universe, "universe");
        Objects.requireNonNull(quotientGraph, "quotientGraph");
        long tStart = System.nanoTime();

        int resCount = universe.resourceCount();
        int recCount = universe.recipeCount();
        if (resCount == 0 || recCount == 0) {
            return CompiledMappingCatalog.empty(recCount, resCount);
        }

        // 1. Pre-index all eligible recipes by their deterministic output resourceIds.
        PreparedRecipe[] prepared = new PreparedRecipe[recCount];
        @SuppressWarnings("unchecked")
        IntArrayList[] producersByRes = new IntArrayList[resCount];
        for (int rid = 0; rid < recCount; rid++) {
            UniverseRecipe ur = universe.recipeOf(rid);
            PreparedRecipe pr = prepareRecipe(ur);
            if (pr == null) {
                continue;
            }
            prepared[rid] = pr;
            for (ProducedOutputSlot out : pr.outputs()) {
                if (!out.isDeterministic()) {
                    continue;
                }
                int outRes = out.resourceId();
                if (outRes >= 0 && outRes < resCount) {
                    if (producersByRes[outRes] == null) {
                        producersByRes[outRes] = new IntArrayList(4);
                    }
                    producersByRes[outRes].add(rid);
                }
            }
        }

        // 2. Collect Round-0 codomain seeds from all multi-member QuotientPoolHubs (tag or non-tag).
        Set<IntArrayKey> seenSeeds = new HashSet<>();
        List<int[]> currentSeeds = new ArrayList<>();
        collectInitialSeeds(universe, quotientGraph, seenSeeds, currentSeeds);

        // 3. Iterative pullback closure: discover mappings and feed newly discovered domains X as seeds.
        Set<IntArrayKey> seenRecipeSets = new HashSet<>();
        List<CompiledMappingRecipe> mappings = new ArrayList<>();

        for (int round = 0; round < maxPullbackRounds && !currentSeeds.isEmpty(); round++) {
            List<int[]> nextSeeds = new ArrayList<>();
            for (int[] seed : currentSeeds) {
                extractMappingsForSeed(
                    universe,
                    prepared,
                    producersByRes,
                    seed,
                    round,
                    seenRecipeSets,
                    mappings,
                    seenSeeds,
                    nextSeeds
                );
            }
            currentSeeds = nextSeeds;
        }

        // 4. Build O(1) reverse index: universeRecipeId -> mappingIds[].
        @SuppressWarnings("unchecked")
        IntArrayList[] byRecList = new IntArrayList[recCount];
        for (CompiledMappingRecipe mr : mappings) {
            int mid = mr.mappingId();
            for (MappingEntry e : mr.entries()) {
                int rid = e.recipeId();
                if (byRecList[rid] == null) {
                    byRecList[rid] = new IntArrayList(2);
                }
                byRecList[rid].add(mid);
            }
        }
        int[][] mappingIdsByRecipe = new int[recCount][];
        for (int rid = 0; rid < recCount; rid++) {
            mappingIdsByRecipe[rid] = byRecList[rid] == null ? emptyInts : byRecList[rid].toIntArray();
        }

        // 5. Precompute O(1) universeRecipeId -> quotientRecipeId table for zero-scan refinement checks.
        int[] qRecByURec = new int[recCount];
        Arrays.fill(qRecByURec, -1);
        for (int qrid = 0, qCount = quotientGraph.recipeCount(); qrid < qCount; qrid++) {
            for (var br : quotientGraph.recipeOf(qrid).branches()) {
                int urid = br.universeRecipeId();
                if (urid >= 0 && urid < recCount) {
                    qRecByURec[urid] = qrid;
                }
            }
        }

        // 6. Index all TagKeys from CandidatePools purely for post-hoc display/naming summaries.
        Map<TagKey<?>, int[]> tagMembersByTag = collectTagMembers(universe);

        long compileMicros = (System.nanoTime() - tStart) / 1_000L;
        return new CompiledMappingCatalog(
            mappings,
            mappingIdsByRecipe,
            qRecByURec,
            tagMembersByTag,
            resCount,
            compileMicros
        );
    }

    private static @Nullable PreparedRecipe prepareRecipe(UniverseRecipe ur) {
        RecipeOriginKind ok = ur.originKind();
        if (ok == RecipeOriginKind.displayOnly
                || ok == RecipeOriginKind.emptyOutput
                || ok == RecipeOriginKind.unsatisfiedPredicate
                || ok == RecipeOriginKind.zeroInputGenerator
                || ok == RecipeOriginKind.catalystOnlyGenerator) {
            return null;
        }
        List<ConsumedInputSlot> rawInputs = ur.consumedInputs();
        List<ProducedOutputSlot> rawOutputs = ur.outputs();
        if (rawInputs.isEmpty() || rawOutputs.isEmpty()) {
            return null;
        }
        boolean anyDetOutput = false;
        for (ProducedOutputSlot out : rawOutputs) {
            if (out.isDeterministic()) {
                anyDetOutput = true;
                break;
            }
        }
        if (!anyDetOutput) {
            return null;
        }

        // Reject recipes with custom slot predicates (conservative soundness) and consolidate duplicate (pool, mode) slots.
        Map<Long, Long> amtByPoolMode = new LinkedHashMap<>(rawInputs.size() * 2);
        for (ConsumedInputSlot slot : rawInputs) {
            if (slot.predicate().isPresent()) {
                return null;
            }
            long pmKey = ((long) slot.poolId() << 4) | (slot.matchMode().ordinal() & 0xFL);
            amtByPoolMode.merge(pmKey, slot.amount(), Long::sum);
        }
        if (amtByPoolMode.isEmpty() || amtByPoolMode.size() > maxDistinctInputGroups) {
            return null;
        }
        List<GroupedInput> groups = new ArrayList<>(amtByPoolMode.size());
        for (Map.Entry<Long, Long> e : amtByPoolMode.entrySet()) {
            long pmKey = e.getKey();
            int poolId = (int) (pmKey >>> 4);
            SlotMatchMode mode = SlotMatchMode.values()[(int) (pmKey & 0xFL)];
            groups.add(new GroupedInput(poolId, e.getValue(), mode));
        }
        groups.sort(Comparator.naturalOrder());

        List<String> machineKeys;
        if (ur.handCraftable() || ur.compatibleMachines().isEmpty()) {
            machineKeys = List.of();
        } else {
            List<String> mk = new ArrayList<>(ur.compatibleMachines().size());
            for (MachineEntry me : ur.compatibleMachines()) {
                if (!me.isEmpty()) {
                    mk.add(me.canonicalKey());
                }
            }
            mk.sort(Comparator.naturalOrder());
            machineKeys = List.copyOf(mk);
        }

        List<ChannelSig> channels;
        if (ur.channelRequirements().isEmpty()) {
            channels = List.of();
        } else {
            List<ChannelSig> cs = new ArrayList<>(ur.channelRequirements().size());
            for (ChannelRequirement ch : ur.channelRequirements()) {
                cs.add(new ChannelSig(ch.kind(), ch.poolId(), ch.requiredCount(), ch.durabilityCostPerBatch()));
            }
            cs.sort(Comparator.naturalOrder());
            channels = List.copyOf(cs);
        }

        List<ReturnSig> returns;
        if (ur.containerReturns().isEmpty()) {
            returns = List.of();
        } else {
            List<ReturnSig> rs = new ArrayList<>(ur.containerReturns().size());
            for (ContainerReturnSlot ret : ur.containerReturns()) {
                rs.add(new ReturnSig(ret.resourceId(), ret.amount()));
            }
            rs.sort(Comparator.naturalOrder());
            returns = List.copyOf(rs);
        }

        return new PreparedRecipe(
            ur.recipeId(),
            ur.systemId(),
            ur.capability(),
            ur.handCraftable(),
            machineKeys,
            channels,
            List.copyOf(groups),
            rawOutputs,
            returns
        );
    }

    private static void collectInitialSeeds(
        RecipeUniverse universe,
        QuotientGraph quotientGraph,
        Set<IntArrayKey> seenSeeds,
        List<int[]> outSeeds
    ) {
        // Gather every raw CandidatePool with >= 2 members and every QuotientPoolHub with >= 2 classes.
        // Using raw CandidatePools preserves exact slot equivalence even when multiple members share a QuotientClass.
        for (int pid = 0, pCount = universe.poolCount(); pid < pCount; pid++) {
            CandidatePool pool = universe.poolOf(pid);
            int[] mems = pool.memberIdsUnsafe();
            if (mems.length < 2) {
                continue;
            }
            int[] sorted = dedupSorted(mems);
            if (sorted.length < 2) {
                continue;
            }
            IntArrayKey key = IntArrayKey.ofSorted(sorted);
            if (seenSeeds.add(key)) {
                outSeeds.add(sorted);
            }
        }
        // Also ensure every multi-member QuotientPoolHub expanded to concrete resourceIds is included.
        for (int hid = 0, hCount = quotientGraph.poolHubCount(); hid < hCount; hid++) {
            QuotientPoolHub hub = quotientGraph.poolHubOf(hid);
            if (hub.size() < 2) {
                continue;
            }
            IntOpenHashSet expanded = new IntOpenHashSet(hub.size() * 2);
            for (int cid : hub.memberClassIdsUnsafe()) {
                for (int rid : quotientGraph.classOf(cid).memberResourceIdsUnsafe()) {
                    expanded.add(rid);
                }
            }
            if (expanded.size() < 2) {
                continue;
            }
            int[] sorted = expanded.toIntArray();
            Arrays.sort(sorted);
            IntArrayKey key = IntArrayKey.ofSorted(sorted);
            if (seenSeeds.add(key)) {
                outSeeds.add(sorted);
            }
        }
    }

    private static void extractMappingsForSeed(
        RecipeUniverse universe,
        PreparedRecipe[] prepared,
        @Nullable IntArrayList[] producersByRes,
        int[] seedMembers,
        int round,
        Set<IntArrayKey> seenRecipeSets,
        List<CompiledMappingRecipe> mappings,
        Set<IntArrayKey> seenSeeds,
        List<int[]> nextSeeds
    ) {
        Map<TemplateSignature, List<MappingEntry>> buckets = new LinkedHashMap<>();

        for (int outRes : seedMembers) {
            IntArrayList prodIds = producersByRes[outRes];
            if (prodIds == null) {
                continue;
            }
            for (int pi = 0, pSz = prodIds.size(); pi < pSz; pi++) {
                PreparedRecipe pr = prepared[prodIds.getInt(pi)];
                if (pr == null) {
                    continue;
                }
                addRecipeBucketsForOutput(universe, pr, outRes, buckets);
            }
        }

        for (Map.Entry<TemplateSignature, List<MappingEntry>> be : buckets.entrySet()) {
            List<MappingEntry> rawEntries = be.getValue();
            if (rawEntries.size() < 2) {
                continue;
            }
            // Verify non-triviality: >= 2 distinct outputs AND >= 2 distinct axis input pools.
            IntOpenHashSet distinctOutputs = new IntOpenHashSet(rawEntries.size() * 2);
            IntOpenHashSet distinctPools = new IntOpenHashSet(rawEntries.size() * 2);
            for (MappingEntry e : rawEntries) {
                distinctOutputs.add(e.outputResourceId());
                distinctPools.add(e.axisPoolId());
            }
            if (distinctOutputs.size() < 2 || distinctPools.size() < 2) {
                continue;
            }

            // Deduplicate identical (recipeId, axisPoolId, outputResourceId) entries & sort deterministically.
            List<MappingEntry> entries = new ArrayList<>(rawEntries);
            entries.sort(
                Comparator.comparingInt(MappingEntry::recipeId)
                        .thenComparingInt(MappingEntry::outputResourceId)
                        .thenComparingInt(MappingEntry::axisPoolId)
            );
            int[] recIds = new int[entries.size()];
            for (int i = 0; i < entries.size(); i++) {
                recIds[i] = entries.get(i).recipeId();
            }
            IntArrayKey recSetKey = IntArrayKey.ofSorted(recIds);
            if (!seenRecipeSets.add(recSetKey)) {
                continue;
            }

            // Compute exact domain X = union of axis pools, and exact codomain Y = set of produced outputs.
            IntOpenHashSet domainSet = new IntOpenHashSet(entries.size() * 2);
            for (MappingEntry e : entries) {
                for (int inRid : universe.poolOf(e.axisPoolId()).memberIdsUnsafe()) {
                    domainSet.add(inRid);
                }
            }
            if (domainSet.size() < 2) {
                continue;
            }
            int[] domainSorted = domainSet.toIntArray();
            Arrays.sort(domainSorted);
            int[] codomainSorted = distinctOutputs.toIntArray();
            Arrays.sort(codomainSorted);

            TemplateSignature sig = be.getKey();
            int mappingId = mappings.size();
            mappings.add(
                new CompiledMappingRecipe(
                    mappingId,
                    sig.systemId(),
                    sig.axisInputAmount(),
                    sig.primaryOutputAmount(),
                    sig.handCraftable(),
                    round,
                    entries,
                    domainSorted,
                    codomainSorted
                )
            );

            // Feed newly discovered domain X into the next pullback round!
            if (round + 1 < maxPullbackRounds) {
                IntArrayKey domKey = IntArrayKey.ofSorted(domainSorted);
                if (seenSeeds.add(domKey)) {
                    nextSeeds.add(domainSorted);
                }
            }
        }
    }

    private static void addRecipeBucketsForOutput(
        RecipeUniverse universe,
        PreparedRecipe pr,
        int targetOutRes,
        Map<TemplateSignature, List<MappingEntry>> buckets
    ) {
        List<ProducedOutputSlot> outs = pr.outputs();
        int matchIdx = -1;
        for (int oi = 0; oi < outs.size(); oi++) {
            ProducedOutputSlot o = outs.get(oi);
            if (o.isDeterministic() && o.resourceId() == targetOutRes) {
                matchIdx = oi;
                break;
            }
        }
        if (matchIdx < 0) {
            return;
        }
        long primaryOutAmt = outs.get(matchIdx).amount();
        List<ExtraOutputSig> extraOuts;
        if (outs.size() == 1) {
            extraOuts = List.of();
        } else {
            List<ExtraOutputSig> eo = new ArrayList<>(outs.size() - 1);
            for (int oi = 0; oi < outs.size(); oi++) {
                if (oi == matchIdx) {
                    continue;
                }
                ProducedOutputSlot o = outs.get(oi);
                eo.add(new ExtraOutputSig(o.resourceId(), o.amount(), Float.floatToIntBits(o.chance())));
            }
            eo.sort(Comparator.naturalOrder());
            extraOuts = List.copyOf(eo);
        }

        List<GroupedInput> groups = pr.inputGroups();
        int gCount = groups.size();
        for (int ax = 0; ax < gCount; ax++) {
            GroupedInput axis = groups.get(ax);
            CandidatePool axisPool = universe.poolOf(axis.poolId());
            if (axisPool.isEmpty() || poolContains(axisPool.memberIdsUnsafe(), targetOutRes)) {
                // Exclude empty pools and self-mapping identity upgrades (x -> x).
                continue;
            }
            List<GroupedInput> auxSlots;
            if (gCount == 1) {
                auxSlots = List.of();
            } else {
                List<GroupedInput> aux = new ArrayList<>(gCount - 1);
                for (int gi = 0; gi < gCount; gi++) {
                    if (gi != ax) {
                        aux.add(groups.get(gi));
                    }
                }
                auxSlots = List.copyOf(aux);
            }
            TemplateSignature sig = new TemplateSignature(
                pr.systemId(),
                pr.capability(),
                pr.handCraftable(),
                pr.machineKeys(),
                pr.channels(),
                axis.amount(),
                axis.matchMode(),
                auxSlots,
                primaryOutAmt,
                extraOuts,
                pr.containerReturns()
            );
            buckets.computeIfAbsent(sig, k -> new ArrayList<>(4))
                    .add(new MappingEntry(pr.recipeId(), axis.poolId(), targetOutRes));
        }
    }

    private static Map<TagKey<?>, int[]> collectTagMembers(RecipeUniverse universe) {
        Map<TagKey<?>, IntOpenHashSet> acc = new LinkedHashMap<>();
        for (int pid = 0, pCount = universe.poolCount(); pid < pCount; pid++) {
            CandidatePool pool = universe.poolOf(pid);
            if (pool.tag().isEmpty() || pool.memberIdsUnsafe().length < 2) {
                continue;
            }
            TagKey<?> tag = pool.tag().get();
            IntOpenHashSet set = acc.computeIfAbsent(tag, k -> new IntOpenHashSet(pool.memberIdsUnsafe().length * 2));
            for (int rid : pool.memberIdsUnsafe()) {
                set.add(rid);
            }
        }
        Map<TagKey<?>, int[]> out = new LinkedHashMap<>(acc.size() * 2);
        for (Map.Entry<TagKey<?>, IntOpenHashSet> e : acc.entrySet()) {
            int[] arr = e.getValue().toIntArray();
            Arrays.sort(arr);
            out.put(e.getKey(), arr);
        }
        return out;
    }

    private static boolean poolContains(int[] members, int target) {
        for (int rid : members) {
            if (rid == target) {
                return true;
            }
        }
        return false;
    }

    private static int[] dedupSorted(int[] src) {
        int[] copy = src.clone();
        Arrays.sort(copy);
        int write = 0;
        for (int i = 0; i < copy.length; i++) {
            if (write == 0 || copy[i] != copy[write - 1]) {
                copy[write++] = copy[i];
            }
        }
        return write == copy.length ? copy : Arrays.copyOf(copy, write);
    }
}
