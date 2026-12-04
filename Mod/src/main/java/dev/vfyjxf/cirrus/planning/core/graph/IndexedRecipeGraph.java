package dev.vfyjxf.cirrus.planning.core.graph;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CatalystSlot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledCycleMacro;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.GraphCompilationStats;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.MachineRequirement;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.graph.SccTopology;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmission;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmissionPolicy;
import dev.vfyjxf.cirrus.api.planning.model.CompiledCycleMacroKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.SlotResourcePredicate;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeSemanticKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.trust.RecipeSemanticKeyBuilder;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class IndexedRecipeGraph implements CompiledRecipeGraph {

    private static final RecipeRole[] roleTable = RecipeRole.values();
    private static final RecipeAdvisory[] advisoryTable = RecipeAdvisory.values();
    private static final SlotMatchMode[] matchModes = SlotMatchMode.values();

    private final long catalogVersion;
    private final SystemAdmissionPolicy policy;
    private final Map<Namespace, SystemAdmission> admissionCache;
    private final ResourceDictionary dict;
    private final CandidateTable candidates;
    private final IterativeTarjanScc sccIndex;
    private volatile GraphCompilationStats stats;
    private final Set<ComponentStackKey> unresolvedOutputs;

    private final int recipeCount;
    private final CompiledRecipeKey[] recipeKeys;
    private final byte[] roles;
    private final byte[] advisories;
    private final long[] sourceRefs;
    private final boolean[] handCraftable;
    private final MachineCapabilityId[] capabilities;
    private final List<MachineEntry>[] compatMachines;
    private final Map<Namespace, Double>[] recipeValues;
    private final Set<Namespace>[] systemTags;
    private final Set<CanonicalRecipeTag>[] canonicalTags;
    private final RecipeEvidenceTier[] evidenceTiers;
    private final double[] structuralFidelities;
    private final @Nullable RecipeSemanticKey[] semanticKeys;

    private final int[] inStart;
    private final int[] inSlotIndex;
    private final int[] inCandList;
    private final long[] inAmount;
    private final byte[] inMatchMode;
    private final @Nullable TagKey<?>[] inTag;
    private final @Nullable SlotResourcePredicate[] inPredicate;

    private final int[] catStart;
    private final int[] catSlotIndex;
    private final int[] catCandList;
    private final int[] catDurCost;
    private final int[] catMaxDur;
    private final @Nullable SlotResourcePredicate[] catPredicate;

    private final int[] outStart;
    private final int[] outRes;
    private final long[] outAmount;

    private final int[] prodStart;
    private final int[] prodRecipe;
    private final int[] resToCandListStart;
    private final int[] resToCandList;
    private final int[] candListToRecStart;
    private final int[] candListToRec;
    private final int[] exactConsumerCount;

    private final Object2IntOpenHashMap<CompiledRecipeKey> compactIdByKey;
    private final CompiledRecipe[] materializedCache;
    private final Set<ComponentStackKey> producibleResources;
    private final int[] dynamicPredicateRecipes;

    private List<CompiledCycleMacro> allMacros = List.of();
    private Map<CompiledCycleMacroKey, CompiledCycleMacro> macroByKey = Map.of();
    private Map<Integer, List<CompiledCycleMacro>> macrosByOutputRes = Map.of();
    private Int2ObjectOpenHashMap<Map<ComponentStackKey, Long>> selfAmpSeedsByRecipe = new Int2ObjectOpenHashMap<>(0);

    @SuppressWarnings("PMD.ArrayIsStoredDirectly") // package-private ownership transfer from DefaultRecipeGraphCompiler
    IndexedRecipeGraph(
        long catalogVersion,
        SystemAdmissionPolicy policy,
        Map<Namespace, SystemAdmission> admissionCache,
        ResourceDictionary dict,
        CandidateTable candidates,
        IterativeTarjanScc sccIndex,
        GraphCompilationStats stats,
        Set<ComponentStackKey> unresolvedOutputs,
        CompiledRecipeKey[] recipeKeys,
        byte[] roles,
        byte[] advisories,
        long[] sourceRefs,
        boolean[] handCraftable,
        MachineCapabilityId[] capabilities,
        List<MachineEntry>[] compatMachines,
        Map<Namespace, Double>[] recipeValues,
        Set<Namespace>[] systemTags,
        Set<CanonicalRecipeTag>[] canonicalTags,
        RecipeEvidenceTier[] evidenceTiers,
        double[] structuralFidelities,
        @Nullable RecipeSemanticKey[] semanticKeys,
        int[] inStart,
        int[] inSlotIndex,
        int[] inCandList,
        long[] inAmount,
        byte[] inMatchMode,
        @Nullable TagKey<?>[] inTag,
        @Nullable SlotResourcePredicate[] inPredicate,
        int[] catStart,
        int[] catSlotIndex,
        int[] catCandList,
        int[] catDurCost,
        int[] catMaxDur,
        @Nullable SlotResourcePredicate[] catPredicate,
        int[] outStart,
        int[] outRes,
        long[] outAmount,
        int[] prodStart,
        int[] prodRecipe,
        int[] resToCandListStart,
        int[] resToCandList,
        int[] candListToRecStart,
        int[] candListToRec,
        int[] exactConsumerCount
    ) {
        this.catalogVersion = catalogVersion;
        this.policy = policy;
        this.admissionCache = admissionCache;
        this.dict = dict;
        this.candidates = candidates;
        this.sccIndex = sccIndex;
        this.stats = stats;
        this.unresolvedOutputs = unresolvedOutputs;
        this.recipeCount = recipeKeys.length;
        this.recipeKeys = recipeKeys;
        this.roles = roles;
        this.advisories = advisories;
        this.sourceRefs = sourceRefs;
        this.handCraftable = handCraftable;
        this.capabilities = capabilities;
        this.compatMachines = compatMachines;
        this.recipeValues = recipeValues;
        this.systemTags = systemTags;
        this.canonicalTags = canonicalTags;
        this.evidenceTiers = evidenceTiers;
        this.structuralFidelities = structuralFidelities;
        this.semanticKeys = semanticKeys;
        this.inStart = inStart;
        this.inSlotIndex = inSlotIndex;
        this.inCandList = inCandList;
        this.inAmount = inAmount;
        this.inMatchMode = inMatchMode;
        this.inTag = inTag;
        this.inPredicate = inPredicate;
        this.catStart = catStart;
        this.catSlotIndex = catSlotIndex;
        this.catCandList = catCandList;
        this.catDurCost = catDurCost;
        this.catMaxDur = catMaxDur;
        this.catPredicate = catPredicate;
        this.outStart = outStart;
        this.outRes = outRes;
        this.outAmount = outAmount;
        this.prodStart = prodStart;
        this.prodRecipe = prodRecipe;
        this.resToCandListStart = resToCandListStart;
        this.resToCandList = resToCandList;
        this.candListToRecStart = candListToRecStart;
        this.candListToRec = candListToRec;
        this.exactConsumerCount = exactConsumerCount;
        this.materializedCache = new CompiledRecipe[recipeCount];
        int dynCount = 0;
        for (int r = 0; r < recipeCount; r++) {
            if (hasZeroCandidatePredicateSlot(r)) {
                dynCount++;
            }
        }
        int[] dyn = dynCount == 0 ? new int[0] : new int[dynCount];
        if (dynCount > 0) {
            int pos = 0;
            for (int r = 0; r < recipeCount; r++) {
                if (hasZeroCandidatePredicateSlot(r)) {
                    dyn[pos++] = r;
                }
            }
        }
        this.dynamicPredicateRecipes = dyn;

        Object2IntOpenHashMap<CompiledRecipeKey> keyMap = new Object2IntOpenHashMap<>(recipeCount + 16);
        keyMap.defaultReturnValue(-1);
        for (int i = 0; i < recipeCount; i++) {
            keyMap.put(recipeKeys[i], i);
        }
        this.compactIdByKey = keyMap;

        int prodResCount = 0;
        for (int u = 0; u < dict.size(); u++) {
            if (prodStart[u + 1] > prodStart[u]) {
                prodResCount++;
            }
        }
        // ResourceDictionary is already sorted in canonical ComponentStackKey order.
        LinkedHashSet<ComponentStackKey> producible = new LinkedHashSet<>((int) (prodResCount / 0.75f) + 16);
        for (int u = 0; u < dict.size(); u++) {
            if (prodStart[u + 1] > prodStart[u]) {
                producible.add(dict.keyOf(u));
            }
        }
        this.producibleResources = Collections.unmodifiableSet(producible);
    }

    void attachMacros(List<CompiledCycleMacro> macros) {
        this.allMacros = List.copyOf(macros);
        if (macros.isEmpty()) {
            this.macroByKey = Map.of();
            this.macrosByOutputRes = Map.of();
            return;
        }
        Map<CompiledCycleMacroKey, CompiledCycleMacro> byKey = new HashMap<>(macros.size() * 2);
        Map<Integer, List<CompiledCycleMacro>> byOut = new HashMap<>();
        for (CompiledCycleMacro m : macros) {
            byKey.put(m.macroKey(), m);
            for (var e : m.netDeltaPerIter().entrySet()) {
                if (e.getValue() > 0L) {
                    int resId = dict.idOf(e.getKey());
                    if (resId >= 0) {
                        byOut.computeIfAbsent(resId, ignored -> new ArrayList<>(2)).add(m);
                    }
                }
            }
        }
        Map<Integer, List<CompiledCycleMacro>> frozenByOut = new HashMap<>(byOut.size() * 2);
        for (var e : byOut.entrySet()) {
            frozenByOut.put(e.getKey(), List.copyOf(e.getValue()));
        }
        this.macroByKey = Map.copyOf(byKey);
        this.macrosByOutputRes = frozenByOut;
    }

    void attachSelfAmplifyingSeeds(Map<Integer, Map<Integer, Long>> rawSeedsByRecipe) {
        if (rawSeedsByRecipe == null || rawSeedsByRecipe.isEmpty()) {
            this.selfAmpSeedsByRecipe = new Int2ObjectOpenHashMap<>(0);
            return;
        }
        Int2ObjectOpenHashMap<Map<ComponentStackKey, Long>> mapped = new Int2ObjectOpenHashMap<>(rawSeedsByRecipe.size() * 2);
        for (var entry : rawSeedsByRecipe.entrySet()) {
            Map<Integer, Long> raw = entry.getValue();
            if (raw == null || raw.isEmpty()) continue;
            Map<ComponentStackKey, Long> perRec = new HashMap<>(raw.size() * 2);
            for (var se : raw.entrySet()) {
                if (se.getValue() > 0L) {
                    perRec.put(dict.keyOf(se.getKey()), se.getValue());
                }
            }
            if (!perRec.isEmpty()) {
                mapped.put(entry.getKey().intValue(), Collections.unmodifiableMap(perRec));
            }
        }
        this.selfAmpSeedsByRecipe = mapped;
    }

    public Map<ComponentStackKey, Long> selfAmplifyingSeedsOf(int compactId) {
        if (selfAmpSeedsByRecipe.isEmpty()) {
            return Map.of();
        }
        Map<ComponentStackKey, Long> res = selfAmpSeedsByRecipe.get(compactId);
        return res != null ? res : Map.of();
    }

    IndexedRecipeGraph withUpdatedStats(GraphCompilationStats updatedStats) {
        this.stats = updatedStats;
        return this;
    }

    public ResourceDictionary resourceDict() {
        return dict;
    }

    public CandidateTable candidateTable() {
        return candidates;
    }

    public IterativeTarjanScc sccIndex() {
        return sccIndex;
    }

    public int recipeCount() {
        return recipeCount;
    }

    public int resourceCount() {
        return dict.size();
    }

    public CompiledRecipeKey recipeKeyOf(int r) {
        return recipeKeys[r];
    }

    public RecipeRole roleOf(int r) {
        return roleTable[roles[r]];
    }

    public RecipeAdvisory advisoryOf(int r) {
        return advisoryTable[advisories[r]];
    }

    public boolean isHandCraftable(int r) {
        return handCraftable[r];
    }

    public MachineCapabilityId capabilityOf(int r) {
        return capabilities[r];
    }

    public List<MachineEntry> compatMachinesOf(int r) {
        return compatMachines[r];
    }

    public Map<Namespace, Double> recipeValuesOf(int r) {
        return recipeValues[r];
    }

    public Set<Namespace> systemTagsOf(int r) {
        return systemTags[r];
    }

    public Set<CanonicalRecipeTag> canonicalTagsOf(int r) {
        return canonicalTags[r];
    }

    public RecipeEvidenceTier evidenceTierOf(int r) {
        return evidenceTiers[r];
    }

    public double structuralFidelityOf(int r) {
        return structuralFidelities[r];
    }

    public Optional<RecipeSemanticKey> semanticKeyOf(int r) {
        RecipeSemanticKey cached = semanticKeys[r];
        if (cached == null) {
            cached = RecipeSemanticKeyBuilder.buildFromCompiled(this, r);
            semanticKeys[r] = cached;
        }
        return Optional.of(cached);
    }

    public int inStart(int r) {
        return inStart[r];
    }

    public int inEnd(int r) {
        return inStart[r + 1];
    }

    public int inSlotIndex(int idx) {
        return inSlotIndex[idx];
    }

    public int inCandList(int idx) {
        return inCandList[idx];
    }

    public long inAmount(int idx) {
        return inAmount[idx];
    }

    public SlotMatchMode inMatchMode(int idx) {
        return matchModes[inMatchMode[idx]];
    }

    public @Nullable TagKey<?> inTag(int idx) {
        return inTag[idx];
    }

    public @Nullable SlotResourcePredicate inPredicate(int idx) {
        return inPredicate[idx];
    }

    public int catStart(int r) {
        return catStart[r];
    }

    public int catEnd(int r) {
        return catStart[r + 1];
    }

    public int catSlotIndex(int idx) {
        return catSlotIndex[idx];
    }

    public int catCandList(int idx) {
        return catCandList[idx];
    }

    public int catDurCost(int idx) {
        return catDurCost[idx];
    }

    public int catMaxDur(int idx) {
        return catMaxDur[idx];
    }

    public @Nullable SlotResourcePredicate catPredicate(int idx) {
        return catPredicate[idx];
    }

    public int outStart(int r) {
        return outStart[r];
    }

    public int outEnd(int r) {
        return outStart[r + 1];
    }

    public int outRes(int idx) {
        return outRes[idx];
    }

    public long outAmount(int idx) {
        return outAmount[idx];
    }

    public int prodStart(int resId) {
        return prodStart[resId];
    }

    public int prodEnd(int resId) {
        return prodStart[resId + 1];
    }

    public int prodRecipe(int idx) {
        return prodRecipe[idx];
    }

    public int producerCount(int resId) {
        return prodStart[resId + 1] - prodStart[resId];
    }

    public void markOneHopOutputs(int resId, boolean[] oneHop) {
        int ls = resToCandListStart[resId], le = resToCandListStart[resId + 1];
        for (int li = ls; li < le; li++) {
            int lid = resToCandList[li];
            int rs = candListToRecStart[lid], re = candListToRecStart[lid + 1];
            for (int ri = rs; ri < re; ri++) {
                int r = candListToRec[ri];
                for (int oi = outStart[r]; oi < outStart[r + 1]; oi++) {
                    oneHop[outRes[oi]] = true;
                }
            }
        }
    }

    public int exactConsumerCount(int resId) {
        return exactConsumerCount[resId];
    }

    public List<CompiledCycleMacro> macrosProducingRes(int resId) {
        return macrosByOutputRes.getOrDefault(resId, List.of());
    }

    private boolean hasZeroCandidatePredicateSlot(int r) {
        for (int i = inStart[r]; i < inStart[r + 1]; i++) {
            if (inPredicate[i] != null && candidates.sizeOf(inCandList[i]) == 0) {
                return true;
            }
        }
        for (int i = catStart[r]; i < catStart[r + 1]; i++) {
            if (catPredicate[i] != null && candidates.sizeOf(catCandList[i]) == 0) {
                return true;
            }
        }
        return false;
    }

    public int dynamicPredicateRecipeCount() {
        return dynamicPredicateRecipes.length;
    }

    public int dynamicPredicateRecipe(int index) {
        return dynamicPredicateRecipes[index];
    }

    public CompiledRecipe materializeRecipe(int r) {
        CompiledRecipe cached = materializedCache[r];
        if (cached != null) {
            return cached;
        }
        int is = inStart[r], ie = inStart[r + 1];
        List<InputSlot> inputs = new ArrayList<>(ie - is);
        for (int i = is; i < ie; i++) {
            inputs.add(
                new InputSlot(
                    inSlotIndex[i],
                    inAmount[i],
                    Optional.ofNullable(inTag[i]),
                    candidates.viewOf(inCandList[i]),
                    matchModes[inMatchMode[i]],
                    Optional.ofNullable(inPredicate[i])
                )
            );
        }
        int cs = catStart[r], ce = catStart[r + 1];
        List<CatalystSlot> cats = new ArrayList<>(ce - cs);
        for (int i = cs; i < ce; i++) {
            cats.add(
                new CatalystSlot(
                    catSlotIndex[i],
                    candidates.viewOf(catCandList[i]),
                    catDurCost[i],
                    catMaxDur[i],
                    Optional.ofNullable(catPredicate[i])
                )
            );
        }
        int os = outStart[r], oe = outStart[r + 1];
        List<OutputSlot> outs = new ArrayList<>(oe - os);
        for (int i = os; i < oe; i++) {
            outs.add(new OutputSlot(dict.keyOf(outRes[i]), outAmount[i]));
        }
        MachineRequirement req = new MachineRequirement(
            Optional.ofNullable(capabilities[r]),
            compatMachines[r],
            handCraftable[r]
        );
        CompiledRecipe built = new CompiledRecipe(
            r,
            recipeKeys[r],
            roleTable[roles[r]],
            inputs,
            cats,
            outs,
            req,
            recipeValues[r],
            advisoryTable[advisories[r]],
            systemTags[r],
            canonicalTags[r],
            evidenceTiers[r],
            structuralFidelities[r],
            Optional.ofNullable(semanticKeys[r])
        );
        materializedCache[r] = built;
        return built;
    }

    @Override
    public long catalogVersion() {
        return catalogVersion;
    }

    @Override
    public SystemAdmission admissionOf(Namespace systemId) {
        SystemAdmission cached = admissionCache.get(systemId);
        if (cached != null) {
            return cached;
        }
        return policy.classify(systemId, "");
    }

    @Override
    public List<CompiledRecipe> producersOf(ComponentStackKey output) {
        int resId = dict.idOf(output);
        if (resId < 0) {
            return List.of();
        }
        int s = prodStart[resId], e = prodStart[resId + 1];
        if (s == e) {
            return List.of();
        }
        List<CompiledRecipe> out = new ArrayList<>(e - s);
        for (int i = s; i < e; i++) {
            out.add(materializeRecipe(prodRecipe[i]));
        }
        return List.copyOf(out);
    }

    @Override
    public List<CompiledRecipe> consumersOf(ComponentStackKey input) {
        int resId = dict.idOf(input);
        if (resId < 0) {
            return List.of();
        }
        int ls = resToCandListStart[resId], le = resToCandListStart[resId + 1];
        if (ls == le) {
            return List.of();
        }
        if (le - ls == 1) {
            int lid = resToCandList[ls];
            int rs = candListToRecStart[lid], re = candListToRecStart[lid + 1];
            if (rs == re) {
                return List.of();
            }
            List<CompiledRecipe> out = new ArrayList<>(re - rs);
            for (int i = rs; i < re; i++) {
                out.add(materializeRecipe(candListToRec[i]));
            }
            return List.copyOf(out);
        }
        int totalEst = 0;
        for (int li = ls; li < le; li++) {
            int lid = resToCandList[li];
            totalEst += candListToRecStart[lid + 1] - candListToRecStart[lid];
        }
        if (totalEst == 0) {
            return List.of();
        }
        int[] buf = new int[totalEst];
        int w = 0;
        for (int li = ls; li < le; li++) {
            int lid = resToCandList[li];
            int rs = candListToRecStart[lid], re = candListToRecStart[lid + 1];
            int len = re - rs;
            if (len > 0) {
                System.arraycopy(candListToRec, rs, buf, w, len);
                w += len;
            }
        }
        Arrays.sort(buf, 0, w);
        List<CompiledRecipe> out = new ArrayList<>(w);
        int prev = -1;
        for (int i = 0; i < w; i++) {
            int r = buf[i];
            if (r != prev) {
                out.add(materializeRecipe(r));
                prev = r;
            }
        }
        return List.copyOf(out);
    }

    @Override
    public List<CompiledCycleMacro> cycleMacrosProducing(ComponentStackKey output) {
        int resId = dict.idOf(output);
        if (resId < 0) {
            return List.of();
        }
        return macrosByOutputRes.getOrDefault(resId, List.of());
    }

    @Override
    public Optional<CompiledRecipe> recipeByCompactId(int compactId) {
        if (compactId < 0 || compactId >= recipeCount) {
            return Optional.empty();
        }
        return Optional.of(materializeRecipe(compactId));
    }

    @Override
    public Optional<CompiledRecipe> recipeByKey(CompiledRecipeKey key) {
        int id = compactIdByKey.getInt(key);
        return id < 0 ? Optional.empty() : Optional.of(materializeRecipe(id));
    }

    @Override
    public Set<ComponentStackKey> allProducibleResources() {
        return producibleResources;
    }

    @Override
    public SccTopology sccTopology() {
        return sccIndex;
    }

    @Override
    public GraphCompilationStats stats() {
        return stats;
    }

    @Override
    public long sourceRefOf(int compactId) {
        return (compactId >= 0 && compactId < recipeCount) ? sourceRefs[compactId] : 0L;
    }

    @Override
    public Optional<CompiledCycleMacro> cycleMacroByKey(CompiledCycleMacroKey key) {
        return Optional.ofNullable(macroByKey.get(key));
    }

    @Override
    public List<CompiledCycleMacro> allCycleMacros() {
        return allMacros;
    }

    @Override
    public Set<ComponentStackKey> unresolvedOutputs() {
        return unresolvedOutputs;
    }
}
