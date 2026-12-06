package dev.vfyjxf.cirrus.planning.graph.purify;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CatalystSlot;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledCycleMacro;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.GraphCompilationStats;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.MachineRequirement;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeRole;
import dev.vfyjxf.cirrus.api.planning.graph.SccTopology;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmission;
import dev.vfyjxf.cirrus.api.planning.graph.SystemAdmissionPolicy;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.LogicalRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.PackingEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.PackingFamily;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.QuarantinedEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.RecipeBranch;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.VariantFamily;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.VariantStarEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.RawRecipe;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Clean read-only {@link CompiledRecipeGraph} adapter backed exclusively by a Layer 1
 * {@link PurifiedRecipeGraph}.
 *
 * <p>Serves UI recipe lookups, alternative-producer drawers, JEI PlanFlow previews, and
 * {@code ExecutionPlanBridge} source-entry resolution without running any legacy compiler or SCC/macro
 * pipeline.
 */
public final class PurifiedCompiledGraphView implements CompiledRecipeGraph {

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

    private final PurifiedRecipeGraph purified;
    private final SystemAdmissionPolicy admissionPolicy;
    private final List<CompiledRecipe> recipesByCompactId;
    private final long[] sourceRefsByCompactId;
    private final Map<CompiledRecipeKey, CompiledRecipe> byKey;
    private final Map<ComponentStackKey, List<CompiledRecipe>> producersByRes;
    private final Map<ComponentStackKey, List<CompiledRecipe>> consumersByRes;
    private final Set<ComponentStackKey> producibleResources;
    private final GraphCompilationStats stats;

    private PurifiedCompiledGraphView(
        PurifiedRecipeGraph purified,
        SystemAdmissionPolicy admissionPolicy,
        List<CompiledRecipe> recipesByCompactId,
        long[] sourceRefsByCompactId,
        Map<CompiledRecipeKey, CompiledRecipe> byKey,
        Map<ComponentStackKey, List<CompiledRecipe>> producersByRes,
        Map<ComponentStackKey, List<CompiledRecipe>> consumersByRes,
        GraphCompilationStats stats
    ) {
        this.purified = purified;
        this.admissionPolicy = admissionPolicy;
        this.recipesByCompactId = Collections.unmodifiableList(recipesByCompactId);
        this.sourceRefsByCompactId = sourceRefsByCompactId;
        this.byKey = Collections.unmodifiableMap(byKey);
        this.producersByRes = Collections.unmodifiableMap(producersByRes);
        this.consumersByRes = Collections.unmodifiableMap(consumersByRes);
        this.producibleResources = Collections.unmodifiableSet(producersByRes.keySet());
        this.stats = stats;
    }

    public static PurifiedCompiledGraphView of(PurifiedRecipeGraph purified) {
        return of(purified, DefaultSystemAdmissionPolicy.defaults());
    }

    public static PurifiedCompiledGraphView of(PurifiedRecipeGraph purified, SystemAdmissionPolicy admissionPolicy) {
        Objects.requireNonNull(purified, "purified");
        Objects.requireNonNull(admissionPolicy, "admissionPolicy");

        RawRecipeGraph layer0 = purified.rawGraph();
        List<CompiledRecipe> recipes = new ArrayList<>(Math.max(16, purified.mainRecipes().size()));
        List<Long> sourceRefs = new ArrayList<>(Math.max(16, purified.mainRecipes().size()));
        Map<CompiledRecipeKey, CompiledRecipe> byKey = new LinkedHashMap<>();
        Map<ComponentStackKey, List<CompiledRecipe>> producers = new LinkedHashMap<>();
        Map<ComponentStackKey, List<CompiledRecipe>> consumers = new LinkedHashMap<>();

        // 1. Main logical recipes (all merged branches).
        for (LogicalRecipe logical : purified.mainRecipes()) {
            for (RecipeBranch br : logical.branches()) {
                CompiledRecipe cr = buildCompiledRecipe(
                    recipes.size(),
                    br.recipeKey(),
                    RecipeRole.standardProduction,
                    logical.consumedInputs(),
                    br.channelSlots(),
                    logical.outputs(),
                    br.machineCapability(),
                    br.compatibleMachines(),
                    br.handCraftable(),
                    br.durationTicks(),
                    br.energyFe(),
                    RecipeAdvisory.none,
                    br.systemTags(),
                    Set.of(CanonicalRecipeTag.normalProduction),
                    br.evidenceTier(),
                    br.structuralFidelity(),
                    layer0
                );
                addIndexed(cr, br.sourceRef(), recipes, sourceRefs, byKey, producers, consumers);
            }
        }

        // 2. R4 reversible packing stock-unpack overlays.
        for (PackingFamily family : purified.packingFamilies()) {
            for (PackingEdge edge : family.inwardStockEdges()) {
                RawRecipe rec = edge.recipe();
                CompiledRecipe cr = buildFromLayer0(
                    recipes.size(),
                    rec,
                    RecipeRole.reversiblePacking,
                    RecipeAdvisory.none,
                    Set.of(CanonicalRecipeTag.packingUnpacking),
                    layer0
                );
                addIndexed(cr, rec.sourceRef(), recipes, sourceRefs, byKey, producers, consumers);
            }
        }

        // 3. R4 reversible variant star edges.
        for (VariantFamily vf : purified.variantFamilies()) {
            for (VariantStarEdge edge : vf.starEdgesByTarget().values()) {
                List<ConsumedInputSlot> inputs = new ArrayList<>(1 + edge.modifierInputs().size());
                inputs.add(
                    new ConsumedInputSlot(
                        Optional.empty(),
                        new int[]{edge.canonicalBaseResourceId()},
                        edge.baseAmount(),
                        SlotMatchMode.identity,
                        Optional.empty()
                    )
                );
                inputs.addAll(edge.modifierInputs());
                List<RawRecipeGraph.OutputSlot> outs = List.of(
                    new RawRecipeGraph.OutputSlot(edge.targetResourceId(), edge.outputAmount(), 1.0f)
                );
                for (RecipeBranch br : edge.branches()) {
                    CompiledRecipe cr = buildCompiledRecipe(
                        recipes.size(),
                        br.recipeKey(),
                        RecipeRole.reversibleRecoloring,
                        inputs,
                        br.channelSlots(),
                        outs,
                        br.machineCapability(),
                        br.compatibleMachines(),
                        br.handCraftable(),
                        br.durationTicks(),
                        br.energyFe(),
                        RecipeAdvisory.none,
                        br.systemTags(),
                        Set.of(CanonicalRecipeTag.recolor),
                        br.evidenceTier(),
                        br.structuralFidelity(),
                        layer0
                    );
                    addIndexed(cr, br.sourceRef(), recipes, sourceRefs, byKey, producers, consumers);
                }
            }
        }

        // 4. R5/P7 stock-wakeup overlays.
        for (RawRecipe rec : purified.stockWakeupRecipes()) {
            CompiledRecipe cr = buildFromLayer0(
                recipes.size(),
                rec,
                RecipeRole.recycling,
                RecipeAdvisory.discouraged,
                Set.of(CanonicalRecipeTag.normalProduction),
                layer0
            );
            addIndexed(cr, rec.sourceRef(), recipes, sourceRefs, byKey, producers, consumers);
        }

        // 5. P8 terminal component upgrades.
        for (RawRecipe rec : purified.terminalUpgradeRecipes()) {
            CompiledRecipe cr = buildFromLayer0(
                recipes.size(),
                rec,
                RecipeRole.standardProduction,
                RecipeAdvisory.none,
                Set.of(CanonicalRecipeTag.normalProduction),
                layer0
            );
            addIndexed(cr, rec.sourceRef(), recipes, sourceRefs, byKey, producers, consumers);
        }

        // 6. R7 opt-in exotic recipes (exposed as discouraged so UI inspectors can browse them).
        for (QuarantinedEntry qe : purified.quarantined(QuarantineBucket.exoticOptIn)) {
            RawRecipe rec = qe.recipe();
            CompiledRecipe cr = buildFromLayer0(
                recipes.size(),
                rec,
                RecipeRole.standardProduction,
                RecipeAdvisory.lastResort,
                Set.of(CanonicalRecipeTag.normalProduction),
                layer0
            );
            addIndexed(cr, rec.sourceRef(), recipes, sourceRefs, byKey, producers, consumers);
        }

        long[] refArr = new long[sourceRefs.size()];
        for (int i = 0; i < sourceRefs.size(); i++) {
            refArr[i] = sourceRefs.get(i);
        }

        Map<ComponentStackKey, List<CompiledRecipe>> immutableProducers = new LinkedHashMap<>(producers.size() * 2);
        for (Map.Entry<ComponentStackKey, List<CompiledRecipe>> e : producers.entrySet()) {
            immutableProducers.put(e.getKey(), List.copyOf(e.getValue()));
        }
        Map<ComponentStackKey, List<CompiledRecipe>> immutableConsumers = new LinkedHashMap<>(consumers.size() * 2);
        for (Map.Entry<ComponentStackKey, List<CompiledRecipe>> e : consumers.entrySet()) {
            immutableConsumers.put(e.getKey(), List.copyOf(e.getValue()));
        }

        PurificationReport report = purified.auditReport();
        int mergedDeduplicated = Math.max(0, report.mainBranchCount() - report.mainLogicalRecipeCount());
        GraphCompilationStats stats = new GraphCompilationStats(
            report.inputRecipeCount(),
            recipes.size(),
            report.quarantinedCount(QuarantineBucket.suspicious),
            report.quarantinedCount(QuarantineBucket.display),
            mergedDeduplicated,
            report.packingStockOverlayCount() + report.variantMemberRecipeCount(),
            0,
            1,
            report.quarantinedCount(QuarantineBucket.exploit),
            0,
            0,
            purified.resourceCount(),
            report.stockWakeupOverlayCount(),
            report.quarantinedCount(QuarantineBucket.exoticOptIn)
        );

        return new PurifiedCompiledGraphView(
            purified,
            admissionPolicy,
            recipes,
            refArr,
            byKey,
            immutableProducers,
            immutableConsumers,
            stats
        );
    }

    public static PurifiedCompiledGraphView fromCatalog(
        RawRecipeCatalogSnapshot snapshot,
        SystemAdmissionPolicy policy
    ) {
        RawRecipeGraph layer0 = RawRecipeGraph.fromCatalog(snapshot, policy);
        PurifiedRecipeGraph purified = RecipeGraphPurifier.defaults().run(layer0);
        return of(purified, policy);
    }

    public PurifiedRecipeGraph purifiedGraph() {
        return purified;
    }

    @Override
    public long catalogVersion() {
        return purified.catalogVersion();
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
        List<CompiledRecipe> list = consumersByRes.get(input);
        return list != null ? list : List.of();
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

    @Override
    public Set<ComponentStackKey> unresolvedOutputs() {
        return purified.unresolvedOutputs();
    }

    private static CompiledRecipe buildFromLayer0(
        int compactId,
        RawRecipe rec,
        RecipeRole role,
        RecipeAdvisory advisory,
        Set<CanonicalRecipeTag> tags,
        RawRecipeGraph layer0
    ) {
        return buildCompiledRecipe(
            compactId,
            rec.key(),
            role,
            rec.consumedInputs(),
            rec.channelSlots(),
            rec.outputs(),
            rec.machineCapability(),
            rec.compatibleMachines(),
            rec.handCraftable(),
            rec.durationTicks(),
            rec.energyFe(),
            advisory,
            rec.systemTags(),
            tags,
            rec.evidenceTier(),
            rec.structuralFidelity(),
            layer0
        );
    }

    private static CompiledRecipe buildCompiledRecipe(
        int compactId,
        CompiledRecipeKey key,
        RecipeRole role,
        List<ConsumedInputSlot> consumedInputs,
        List<ChannelSlot> channelSlots,
        List<RawRecipeGraph.OutputSlot> rawOutputs,
        MachineCapabilityId capability,
        List<MachineEntry> machines,
        boolean handCraftable,
        long durationTicks,
        long energyFe,
        RecipeAdvisory advisory,
        Set<Namespace> systemTags,
        Set<CanonicalRecipeTag> canonicalTags,
        RecipeEvidenceTier evidenceTier,
        double structuralFidelity,
        RawRecipeGraph layer0
    ) {
        List<InputSlot> inputs = new ArrayList<>(consumedInputs.size());
        for (int i = 0; i < consumedInputs.size(); i++) {
            ConsumedInputSlot in = consumedInputs.get(i);
            List<ComponentStackKey> cands = toKeys(in.candidateResourceIds(), layer0);
            if (cands.isEmpty() && in.predicate().isEmpty()) {
                continue;
            }
            inputs.add(new InputSlot(i, in.amount(), in.tag(), cands, in.matchMode(), in.predicate()));
        }

        List<CatalystSlot> catalysts = new ArrayList<>(channelSlots.size());
        for (int i = 0; i < channelSlots.size(); i++) {
            ChannelSlot cs = channelSlots.get(i);
            List<ComponentStackKey> cands = toKeys(cs.candidateResourceIds(), layer0);
            if (cands.isEmpty() && cs.predicate().isEmpty()) {
                continue;
            }
            catalysts.add(
                new CatalystSlot(i, cands, cs.durabilityCostPerBatch(), cs.maxDurability(), cs.predicate())
            );
        }

        List<OutputSlot> outputs = new ArrayList<>(rawOutputs.size());
        for (RawRecipeGraph.OutputSlot o : rawOutputs) {
            outputs.add(new OutputSlot(layer0.resourceOf(o.resourceId()), o.amount()));
        }

        Map<Namespace, Double> values = new LinkedHashMap<>(2);
        if (durationTicks > 0L) {
            values.put(RawRecipeGraph.timeValueTypeId, (double) durationTicks);
        }
        if (energyFe > 0L) {
            values.put(RawRecipeGraph.energyValueTypeId, (double) energyFe);
        }

        MachineRequirement req = new MachineRequirement(
            handCraftable && machines.isEmpty() ? Optional.empty() : Optional.of(capability),
            machines,
            handCraftable
        );

        return new CompiledRecipe(
            compactId,
            key,
            role,
            inputs,
            catalysts,
            outputs,
            req,
            values,
            advisory,
            systemTags,
            canonicalTags,
            evidenceTier,
            structuralFidelity,
            Optional.empty()
        );
    }

    private static List<ComponentStackKey> toKeys(int[] ids, RawRecipeGraph layer0) {
        List<ComponentStackKey> out = new ArrayList<>(ids.length);
        for (int id : ids) {
            if (id >= 0 && id < layer0.resourceCount()) {
                out.add(layer0.resourceOf(id));
            }
        }
        return out;
    }

    private static void addIndexed(
        CompiledRecipe cr,
        long sourceRef,
        List<CompiledRecipe> recipes,
        List<Long> sourceRefs,
        Map<CompiledRecipeKey, CompiledRecipe> byKey,
        Map<ComponentStackKey, List<CompiledRecipe>> producers,
        Map<ComponentStackKey, List<CompiledRecipe>> consumers
    ) {
        if (byKey.containsKey(cr.key())) {
            return;
        }
        recipes.add(cr);
        sourceRefs.add(sourceRef);
        byKey.put(cr.key(), cr);
        for (OutputSlot out : cr.outputs()) {
            producers.computeIfAbsent(out.resource(), k -> new ArrayList<>(2)).add(cr);
        }
        for (InputSlot in : cr.inputs()) {
            for (ComponentStackKey cand : in.candidates()) {
                consumers.computeIfAbsent(cand, k -> new ArrayList<>(2)).add(cr);
            }
        }
    }
}
