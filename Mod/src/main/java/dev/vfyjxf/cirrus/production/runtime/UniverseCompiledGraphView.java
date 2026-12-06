package dev.vfyjxf.cirrus.production.runtime;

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
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Lossless {@link CompiledRecipeGraph} view backed directly by Production v2's
 * {@link AnalyzedProductionModel} / {@link RecipeUniverse}.
 *
 * <p>Guarantees a 100% exact {@link CompiledRecipeKey} and {@code sourceRef} match between
 * {@code CraftStep}s emitted by {@link dev.vfyjxf.cirrus.production.session.ProductionPlanningService}
 * and all workbench UI renderers (DAG cards, LOD icons, tooltips, step inspector, recipe replacement,
 * and JEI recipe entry resolution).
 */
public final class UniverseCompiledGraphView implements CompiledRecipeGraph {

    private static final SccTopology trivialSccTopology = new SccTopology() {
        @Override
        public int sccIdOf(ComponentStackKey resource) {
            return -1;
        }

        @Override
        public int sccSize(int sccId) {
            return 1;
        }

        @Override
        public boolean isInNonTrivialScc(ComponentStackKey resource) {
            return false;
        }

        @Override
        public Set<ComponentStackKey> membersOfScc(int sccId) {
            return Set.of();
        }

        @Override
        public int largestSccSize() {
            return 1;
        }
    };

    private final long catalogVersion;
    private final SystemAdmissionPolicy admissionPolicy;
    private final List<CompiledRecipe> recipesByCompactId;
    private final long[] sourceRefsByCompactId;
    private final Map<CompiledRecipeKey, CompiledRecipe> byKey;
    private final Map<ComponentStackKey, List<CompiledRecipe>> producersByRes;
    private volatile @Nullable Map<ComponentStackKey, List<CompiledRecipe>> consumersByRes;
    private final Set<ComponentStackKey> producibleResources;
    private final GraphCompilationStats stats;

    private UniverseCompiledGraphView(
        long catalogVersion,
        SystemAdmissionPolicy admissionPolicy,
        List<CompiledRecipe> recipesByCompactId,
        long[] sourceRefsByCompactId,
        Map<CompiledRecipeKey, CompiledRecipe> byKey,
        Map<ComponentStackKey, List<CompiledRecipe>> producersByRes,
        GraphCompilationStats stats
    ) {
        this.catalogVersion = catalogVersion;
        this.admissionPolicy = admissionPolicy;
        this.recipesByCompactId = Collections.unmodifiableList(recipesByCompactId);
        this.sourceRefsByCompactId = sourceRefsByCompactId;
        this.byKey = Collections.unmodifiableMap(byKey);
        this.producersByRes = Collections.unmodifiableMap(producersByRes);
        this.producibleResources = Collections.unmodifiableSet(producersByRes.keySet());
        this.stats = stats;
    }

    public static UniverseCompiledGraphView of(AnalyzedProductionModel model) {
        return of(model, DefaultSystemAdmissionPolicy.defaults());
    }

    public static UniverseCompiledGraphView of(
        AnalyzedProductionModel model,
        SystemAdmissionPolicy admissionPolicy
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(admissionPolicy, "admissionPolicy");

        RecipeUniverse universe = model.universe();
        int rawCount = universe.recipeCount();
        int poolCount = universe.poolCount();
        // Pre-materialize each CandidatePool's ComponentStackKey list ONCE and share immutable views
        // across all 100k+ compiled recipes (eliminates ~300k redundant ArrayList copies).
        @SuppressWarnings("unchecked")
        List<ComponentStackKey>[] poolKeys = new List[poolCount];
        for (int pid = 0; pid < poolCount; pid++) {
            poolKeys[pid] = toKeys(universe.poolOf(pid).memberIdsUnsafe(), universe);
        }

        List<CompiledRecipe> recipes = new ArrayList<>(Math.max(16, rawCount));
        long[] refArr = new long[rawCount];
        Map<CompiledRecipeKey, CompiledRecipe> byKey = new LinkedHashMap<>(Math.max(16, rawCount * 2));
        Map<ComponentStackKey, List<CompiledRecipe>> producers = new LinkedHashMap<>(
            Math.max(16, universe.resourceCount() * 2)
        );

        int displayExcluded = 0;
        for (UniverseRecipe ur : universe.recipes()) {
            if (byKey.containsKey(ur.key())) {
                continue;
            }
            if (ur.originKind() == RecipeOriginKind.displayOnly) {
                displayExcluded++;
            }
            int compactId = recipes.size();
            CompiledRecipe cr = buildCompiledRecipe(compactId, ur, universe, poolKeys);
            recipes.add(cr);
            refArr[compactId] = ur.sourceRef();
            byKey.put(cr.key(), cr);
            if (ur.originKind() != RecipeOriginKind.displayOnly) {
                for (OutputSlot out : cr.outputs()) {
                    producers.computeIfAbsent(out.resource(), k -> new ArrayList<>(2)).add(cr);
                }
            }
        }

        long[] trimmedRefs = recipes.size() == rawCount ? refArr : Arrays.copyOf(refArr, recipes.size());

        Map<ComponentStackKey, List<CompiledRecipe>> frozenProducers = new LinkedHashMap<>(producers.size() * 2);
        for (Map.Entry<ComponentStackKey, List<CompiledRecipe>> e : producers.entrySet()) {
            frozenProducers.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }

        GraphCompilationStats stats = new GraphCompilationStats(
            rawCount,
            recipes.size(),
            0,
            displayExcluded,
            Math.max(0, rawCount - recipes.size()),
            model.quotientGraph().classCount(),
            0,
            0
        );

        return new UniverseCompiledGraphView(
            universe.catalogVersion(),
            admissionPolicy,
            recipes,
            trimmedRefs,
            byKey,
            frozenProducers,
            stats
        );
    }

    @Override
    public long catalogVersion() {
        return catalogVersion;
    }

    @Override
    public SystemAdmission admissionOf(Namespace systemId) {
        return admissionPolicy.classify(systemId, "");
    }

    @Override
    public List<CompiledRecipe> producersOf(ComponentStackKey output) {
        List<CompiledRecipe> list = producersByRes.get(output);
        return list != null ? list : List.of();
    }

    @Override
    public List<CompiledRecipe> consumersOf(ComponentStackKey input) {
        Map<ComponentStackKey, List<CompiledRecipe>> map = consumersByRes;
        if (map == null) {
            map = buildConsumersLazy();
        }
        List<CompiledRecipe> list = map.get(input);
        return list != null ? list : List.of();
    }

    private Map<ComponentStackKey, List<CompiledRecipe>> buildConsumersLazy() {
        synchronized (this) {
            Map<ComponentStackKey, List<CompiledRecipe>> existing = consumersByRes;
            if (existing != null) {
                return existing;
            }
            Map<ComponentStackKey, List<CompiledRecipe>> consumers = new LinkedHashMap<>(
                Math.max(16, producersByRes.size() * 2)
            );
            for (CompiledRecipe cr : recipesByCompactId) {
                for (InputSlot in : cr.inputs()) {
                    for (ComponentStackKey cand : in.candidates()) {
                        consumers.computeIfAbsent(cand, k -> new ArrayList<>(2)).add(cr);
                    }
                }
            }
            Map<ComponentStackKey, List<CompiledRecipe>> frozen = new LinkedHashMap<>(consumers.size() * 2);
            for (Map.Entry<ComponentStackKey, List<CompiledRecipe>> e : consumers.entrySet()) {
                frozen.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
            }
            Map<ComponentStackKey, List<CompiledRecipe>> unmod = Collections.unmodifiableMap(frozen);
            consumersByRes = unmod;
            return unmod;
        }
    }

    @Override
    public List<CompiledCycleMacro> cycleMacrosProducing(ComponentStackKey output) {
        return List.of();
    }

    @Override
    public Optional<CompiledRecipe> recipeByCompactId(int compactId) {
        if (compactId < 0 || compactId >= recipesByCompactId.size()) {
            return Optional.empty();
        }
        return Optional.of(recipesByCompactId.get(compactId));
    }

    @Override
    public Optional<CompiledRecipe> recipeByKey(CompiledRecipeKey key) {
        return Optional.ofNullable(byKey.get(key));
    }

    @Override
    public Set<ComponentStackKey> allProducibleResources() {
        return producibleResources;
    }

    @Override
    public SccTopology sccTopology() {
        return trivialSccTopology;
    }

    @Override
    public GraphCompilationStats stats() {
        return stats;
    }

    @Override
    public long sourceRefOf(int compactId) {
        if (compactId < 0 || compactId >= sourceRefsByCompactId.length) {
            return 0L;
        }
        return sourceRefsByCompactId[compactId];
    }

    private static CompiledRecipe buildCompiledRecipe(
        int compactId,
        UniverseRecipe ur,
        RecipeUniverse universe,
        List<ComponentStackKey>[] poolKeys
    ) {
        List<InputSlot> inputs = new ArrayList<>(ur.consumedInputs().size());
        for (int i = 0; i < ur.consumedInputs().size(); i++) {
            ConsumedInputSlot in = ur.consumedInputs().get(i);
            CandidatePool pool = universe.poolOf(in.poolId());
            List<ComponentStackKey> cands = poolKeys[in.poolId()];
            if (cands.isEmpty() && in.predicate().isEmpty()) {
                continue;
            }
            inputs.add(new InputSlot(i, in.amount(), pool.tag(), cands, in.matchMode(), in.predicate()));
        }

        List<CatalystSlot> catalysts = new ArrayList<>(ur.channelRequirements().size());
        for (int i = 0; i < ur.channelRequirements().size(); i++) {
            ChannelRequirement ch = ur.channelRequirements().get(i);
            List<ComponentStackKey> cands = poolKeys[ch.poolId()];
            if (cands.isEmpty()) {
                continue;
            }
            catalysts.add(
                new CatalystSlot(i, cands, ch.durabilityCostPerBatch(), ch.maxDurability(), Optional.empty())
            );
        }

        List<OutputSlot> outputs = new ArrayList<>(ur.outputs().size());
        for (ProducedOutputSlot o : ur.outputs()) {
            outputs.add(new OutputSlot(universe.resourceOf(o.resourceId()), o.amount()));
        }

        Map<Namespace, Double> values = new LinkedHashMap<>(2);
        if (ur.durationTicks() > 0L) {
            values.put(RawRecipeGraph.timeValueTypeId, (double) ur.durationTicks());
        }
        if (ur.energyFe() > 0L) {
            values.put(RawRecipeGraph.energyValueTypeId, (double) ur.energyFe());
        }

        MachineRequirement req = new MachineRequirement(
            ur.handCraftable() && ur.compatibleMachines().isEmpty() ? Optional.empty() : Optional.of(ur.capability()),
            ur.compatibleMachines(),
            ur.handCraftable()
        );

        return new CompiledRecipe(
            compactId,
            ur.key(),
            RecipeRole.standardProduction,
            inputs,
            catalysts,
            outputs,
            req,
            values,
            RecipeAdvisory.none,
            ur.systemTags(),
            Set.of(CanonicalRecipeTag.normalProduction),
            ur.evidenceTier(),
            ur.structuralFidelity(),
            Optional.empty()
        );
    }

    private static List<ComponentStackKey> toKeys(int[] ids, RecipeUniverse universe) {
        if (ids.length == 0) {
            return List.of();
        }
        if (ids.length == 1) {
            int id = ids[0];
            return (id >= 0 && id < universe.resourceCount()) ? List.of(universe.resourceOf(id)) : List.of();
        }
        List<ComponentStackKey> out = new ArrayList<>(ids.length);
        for (int id : ids) {
            if (id >= 0 && id < universe.resourceCount()) {
                out.add(universe.resourceOf(id));
            }
        }
        return Collections.unmodifiableList(out);
    }
}
