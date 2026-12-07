package dev.vfyjxf.cirrus.planning.graph.purify.pass;

import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.GraphPurificationPass;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph.LogicalMergeGroup;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph.WorkingRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PassAuditEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationConfig;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationPhase;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Layer 1 Pass P10 (R1): Lossless isomorphic channel merging.
 *
 * <p>Merges all surviving {@code MAIN} recipes whose consumed input pools, outputs, amounts, and
 * probabilities are identical (whether cross-system or intra-system) into a single
 * {@link LogicalMergeGroup} retaining every distinct branch's machine capability group, compatible
 * machines, reusable channels/catalysts, duration, energy, and evidence tier.
 */
public final class IsomorphicChannelMergePass implements GraphPurificationPass {

    public static final Namespace passId = CirrusNamespaces.ofMod("purify/isomorphic_channel_merge");

    @Override
    public Namespace id() {
        return passId;
    }

    @Override
    public PurificationPhase phase() {
        return PurificationPhase.classify;
    }

    @Override
    public int defaultOrder() {
        return 100;
    }

    @Override
    public PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config) {
        Map<String, List<WorkingRecipe>> buckets = new LinkedHashMap<>();
        int totalMainBefore = 0;

        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain()) {
                continue;
            }
            totalMainBefore++;
            String sig = buildStoichiometrySignature(r);
            buckets.computeIfAbsent(sig, k -> new ArrayList<>(2)).add(r);
        }

        List<LogicalMergeGroup> groups = new ArrayList<>(buckets.size());
        int multiBranchGroups = 0;
        int mergedAwayCount = 0;
        int duplicateBranchesDeduped = 0;
        List<CompiledRecipeKey> samples = new ArrayList<>();
        Set<Namespace> sampleSystems = MutableRecipeGraph.newBoundedSystemSet();
        int sampleLimit = config.sampleLimitPerPass();

        for (List<WorkingRecipe> bucket : buckets.values()) {
            bucket.sort(branchPreferenceComparator);
            List<WorkingRecipe> distinctBranches = new ArrayList<>(bucket.size());
            Map<String, WorkingRecipe> seenBranches = new LinkedHashMap<>(bucket.size() * 2);
            boolean anyCandidateBaseGen = false;

            for (WorkingRecipe br : bucket) {
                if (br.isCandidateBaseGenerator()) {
                    anyCandidateBaseGen = true;
                }
                String brSig = buildBranchSignature(br);
                if (!seenBranches.containsKey(brSig)) {
                    seenBranches.put(brSig, br);
                    distinctBranches.add(br);
                } else {
                    duplicateBranchesDeduped++;
                }
            }

            WorkingRecipe representative = distinctBranches.get(0);
            if (bucket.size() > 1) {
                multiBranchGroups++;
                mergedAwayCount += bucket.size() - 1;
                MutableRecipeGraph.addBoundedSample(samples, representative.key(), sampleLimit);
                MutableRecipeGraph.addBoundedSystemSample(sampleSystems, representative.systemId(), sampleLimit);
            }
            groups.add(
                new LogicalMergeGroup(
                    representative.consumedInputs(),
                    representative.outputs(),
                    distinctBranches,
                    anyCandidateBaseGen
                )
            );
        }

        graph.setMergedGroups(groups);

        Map<String, Integer> counters = new LinkedHashMap<>();
        counters.put("mainRecipesBeforeMerge", totalMainBefore);
        counters.put("logicalRecipesAfterMerge", groups.size());
        counters.put("multiBranchGroups", multiBranchGroups);
        counters.put("mergedBranchesReduced", mergedAwayCount);
        counters.put("duplicateBranchesDeduped", duplicateBranchesDeduped);

        return new PassAuditEntry(
            passId,
            phase(),
            true,
            totalMainBefore,
            mergedAwayCount,
            0,
            multiBranchGroups,
            0L,
            samples,
            List.copyOf(sampleSystems),
            counters
        );
    }

    private static final Comparator<WorkingRecipe> branchPreferenceComparator = Comparator
            .<WorkingRecipe>comparingInt(r -> tierSortRank(r.evidenceTier()))
            .thenComparingDouble(r -> -r.structuralFidelity())
            .thenComparing(WorkingRecipe::key);

    private static int tierSortRank(RecipeEvidenceTier tier) {
        return switch (tier) {
            case tierA -> 0;
            case tierB -> 1;
            case tierC -> 2;
        };
    }

    private static String buildStoichiometrySignature(WorkingRecipe r) {
        // Preserve exact per-slot structure (slot order, candidate pool, tag, amount, matchMode, predicate)
        // so isomorphic merging never discards slot split shapes or tag metadata.
        List<ConsumedInputSlot> inputs = r.consumedInputs();
        String[] inParts = new String[inputs.size()];
        for (int i = 0; i < inputs.size(); i++) {
            ConsumedInputSlot in = inputs.get(i);
            String tagSig = in.tag().map(t -> t.location().toString()).orElse("");
            String predSig = in.predicate().map(p -> p.semanticSignature()).orElse("");
            inParts[i] = tagSig + "|" + Arrays.toString(in.candidateResourceIds()) + "|"
                    + in.amount() + "|" + in.matchMode().ordinal() + "|" + predSig;
        }

        List<OutputSlot> outputs = r.outputs();
        String[] outParts = new String[outputs.size()];
        for (int i = 0; i < outputs.size(); i++) {
            OutputSlot out = outputs.get(i);
            int chanceBps = Math.round(out.chance() * 10_000f);
            outParts[i] = out.resourceId() + "*" + out.amount() + "@" + chanceBps + (out.carrierReturnByproduct() ? "C" : "");
        }
        Arrays.sort(outParts);

        StringBuilder sb = new StringBuilder(128);
        sb.append("I:");
        for (int i = 0; i < inParts.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(inParts[i]);
        }
        sb.append("|O:");
        for (int i = 0; i < outParts.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(outParts[i]);
        }
        return sb.toString();
    }

    private static String buildBranchSignature(WorkingRecipe r) {
        StringBuilder sb = new StringBuilder(96);
        sb.append(r.systemId()).append('|').append(r.machineCapability()).append('|')
                .append(r.handCraftable() ? 'H' : 'M').append('|')
                .append(r.durationTicks()).append('|').append(r.energyFe()).append("|M:");
        for (MachineEntry m : r.compatibleMachines()) {
            sb.append(m.canonicalKey()).append(',');
        }
        sb.append("|C:");
        List<ChannelSlot> channels = r.channelSlots();
        if (!channels.isEmpty()) {
            String[] chParts = new String[channels.size()];
            for (int i = 0; i < channels.size(); i++) {
                ChannelSlot ch = channels.get(i);
                String tagSig = ch.tag().map(t -> t.location().toString()).orElse("");
                String predSig = ch.predicate().map(p -> p.semanticSignature()).orElse("");
                chParts[i] = ch.kind().ordinal() + ":" + tagSig + ":" + Arrays.toString(ch.candidateResourceIds()) + "*"
                        + ch.requiredCount() + ":" + ch.durabilityCostPerBatch() + "/" + ch.maxDurability()
                        + ":" + ch.matchMode().ordinal() + ":" + predSig;
            }
            Arrays.sort(chParts);
            for (String p : chParts) {
                sb.append(p).append(';');
            }
        }
        return sb.toString();
    }
}
