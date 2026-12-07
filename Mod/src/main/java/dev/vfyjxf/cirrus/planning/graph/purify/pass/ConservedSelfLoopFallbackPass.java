package dev.vfyjxf.cirrus.planning.graph.purify.pass;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.graph.purify.GraphPurificationPass;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.MutableRecipeGraph.WorkingRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PassAuditEntry;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationConfig;
import dev.vfyjxf.cirrus.planning.graph.purify.PurificationPhase;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlotKind;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Layer 1 Pass P1 (R2):
 * <ul>
 *     <li>Fallback promotion of conserved self-loops ({@code in_amt == out_amt}, deterministic output,
 *         including single-candidate tag slots) that bypassed Projection into non-consumed
 *         {@link ChannelSlotKind#CATALYST} channels, subject to zero-input and component safety guards.</li>
 *     <li>Normalization of legitimate seeded replication recipes ({@code out_amt > in_amt > 0} WITH
 *         additional consumed reagent inputs) into a {@link ChannelSlotKind#SEED} channel plus
 *         net output {@code (out_amt - in_amt)}, preventing false exploit quarantine.</li>
 * </ul>
 */
public final class ConservedSelfLoopFallbackPass implements GraphPurificationPass {

    public static final Namespace passId = CirrusNamespaces.ofMod("purify/conserved_self_loop_fallback");

    @Override
    public Namespace id() {
        return passId;
    }

    @Override
    public PurificationPhase phase() {
        return PurificationPhase.normalize;
    }

    @Override
    public int defaultOrder() {
        return 10;
    }

    @Override
    public PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config) {
        int matched = 0;
        int mutated = 0;
        int conservedFolded = 0;
        int seededNormalized = 0;
        int multiCandSelfOverlapStripped = 0;
        int blockedZeroInputGuard = 0;
        List<CompiledRecipeKey> samples = new ArrayList<>();
        Set<Namespace> sampleSystems = MutableRecipeGraph.newBoundedSystemSet();
        int sampleLimit = config.sampleLimitPerPass();

        for (WorkingRecipe r : graph.allRecipes()) {
            if (!r.isInMain() || r.consumedInputs().isEmpty() || r.outputs().isEmpty()) {
                continue;
            }
            List<ConsumedInputSlot> inputs = r.consumedInputs();
            List<OutputSlot> outputs = r.outputs();

            // Aggregate deterministic output totals by resourceId.
            Int2LongLinkedOpenHashMap detOutTotals = new Int2LongLinkedOpenHashMap(outputs.size() * 2);
            for (OutputSlot out : outputs) {
                if (out.isDeterministic()) {
                    detOutTotals.addTo(out.resourceId(), out.amount());
                }
            }
            if (detOutTotals.isEmpty()) {
                continue;
            }

            // Strip deterministic output resources from multi-candidate input slots when they form
            // 1-hop self-multipliers (outAmt != inAmt, e.g. #dyes/yellow -> 3x yellow_dye or
            // 8x #glass_viewer -> 16x glass_viewer_phantom), multi-output self-overlaps, or
            // small non-variant pools (< variantCliqueMinMembers), while leaving R4 1:1 tag
            // variant pools (e.g. #minecraft:wool + dye -> 1x wool) untouched for star decomposition.
            int minVariantClique = config.variantCliqueMinMembers();
            boolean strippedMultiCand = false;
            List<ConsumedInputSlot> cleanedInputs = null;
            for (int si = 0; si < inputs.size(); si++) {
                ConsumedInputSlot in = inputs.get(si);
                int[] cands = in.candidateResourceIds();
                if (cands.length <= 1) {
                    continue;
                }
                int removed = 0;
                for (int cid : cands) {
                    if (detOutTotals.containsKey(cid)
                            && (detOutTotals.get(cid) != in.amount()
                                    || cands.length < minVariantClique
                                    || outputs.size() > 1)) {
                        removed++;
                    }
                }
                if (removed <= 0 || removed >= cands.length) {
                    continue;
                }
                int[] kept = new int[cands.length - removed];
                int wi = 0;
                for (int cid : cands) {
                    boolean strip = detOutTotals.containsKey(cid)
                            && (detOutTotals.get(cid) != in.amount()
                                    || cands.length < minVariantClique
                                    || outputs.size() > 1);
                    if (!strip) {
                        kept[wi++] = cid;
                    }
                }
                if (cleanedInputs == null) {
                    cleanedInputs = new ArrayList<>(inputs);
                }
                cleanedInputs.set(
                    si,
                    new ConsumedInputSlot(Optional.empty(), kept, in.amount(), in.matchMode(), in.predicate())
                );
                strippedMultiCand = true;
            }
            if (strippedMultiCand && cleanedInputs != null) {
                r.setConsumedInputs(cleanedInputs);
                inputs = cleanedInputs;
                multiCandSelfOverlapStripped++;
                matched++;
                mutated++;
                MutableRecipeGraph.addBoundedSample(samples, r.key(), sampleLimit);
                MutableRecipeGraph.addBoundedSystemSample(sampleSystems, r.systemId(), sampleLimit);
            }

            // Aggregate single-candidate consumed inputs (including single-member tags!) overlapping deterministic outputs.
            Int2LongLinkedOpenHashMap singleInTotals = new Int2LongLinkedOpenHashMap(inputs.size() * 2);
            int overlapInputSlots = 0;
            for (ConsumedInputSlot in : inputs) {
                if (in.isSingleCandidate()) {
                    int cid = in.singleCandidate();
                    if (detOutTotals.containsKey(cid)) {
                        singleInTotals.addTo(cid, in.amount());
                        overlapInputSlots++;
                    }
                }
            }
            if (singleInTotals.isEmpty()) {
                continue;
            }

            IntOpenHashSet conservedIds = new IntOpenHashSet();
            IntOpenHashSet seededIds = new IntOpenHashSet();
            int conservedInputSlotCount = 0;
            int conservedOutputSlotCount = 0;

            var it = singleInTotals.int2LongEntrySet().fastIterator();
            while (it.hasNext()) {
                var e = it.next();
                int rid = e.getIntKey();
                long inAmt = e.getLongValue();
                long outAmt = detOutTotals.get(rid);
                if (inAmt == outAmt) {
                    conservedIds.add(rid);
                } else if (outAmt > inAmt && inAmt > 0L) {
                    seededIds.add(rid);
                }
            }

            if (conservedIds.isEmpty() && seededIds.isEmpty()) {
                continue;
            }

            // Count how many non-overlapping consumed inputs remain.
            int otherConsumedInputs = inputs.size() - overlapInputSlots;
            for (ConsumedInputSlot in : inputs) {
                if (in.isSingleCandidate() && conservedIds.contains(in.singleCandidate())) {
                    conservedInputSlotCount++;
                }
            }
            for (OutputSlot out : outputs) {
                if (out.isDeterministic() && conservedIds.contains(out.resourceId())) {
                    conservedOutputSlotCount++;
                }
            }

            // Guard conserved self-loops: never leave 0 outputs, and guard against creating fake 0-input recipes.
            if (!conservedIds.isEmpty()) {
                if (outputs.size() - conservedOutputSlotCount <= 0) {
                    conservedIds.clear();
                } else if (inputs.size() - conservedInputSlotCount <= 0) {
                    boolean block = r.evidenceTier() == RecipeEvidenceTier.tierC
                            || "jei".equals(r.systemId().root())
                            || conservedIds.size() < 2;
                    if (!block) {
                        var cit = conservedIds.iterator();
                        while (cit.hasNext()) {
                            ComponentStackKey key = graph.resourceOf(cit.nextInt());
                            if (key.hasComponents()) {
                                block = true;
                                break;
                            }
                        }
                    }
                    if (block) {
                        conservedIds.clear();
                        blockedZeroInputGuard++;
                    }
                }
            }

            // Seeded replication requires at least one OTHER consumed reagent input (pure X -> 2X is an exploit for P2!).
            if (!seededIds.isEmpty() && otherConsumedInputs <= 0) {
                seededIds.clear();
            }

            if (conservedIds.isEmpty() && seededIds.isEmpty()) {
                continue;
            }

            matched++;
            List<ConsumedInputSlot> nextInputs = new ArrayList<>(inputs.size());
            List<ChannelSlot> nextChannels = new ArrayList<>(r.channelSlots());
            List<OutputSlot> nextOutputs = new ArrayList<>(outputs.size());
            IntOpenHashSet emittedChannels = new IntOpenHashSet();

            for (ConsumedInputSlot in : inputs) {
                if (in.isSingleCandidate()) {
                    int cid = in.singleCandidate();
                    if (conservedIds.contains(cid)) {
                        if (emittedChannels.add(cid)) {
                            nextChannels.add(
                                new ChannelSlot(
                                    ChannelSlotKind.catalyst,
                                    in.tag(),
                                    new int[]{cid},
                                    singleInTotals.get(cid),
                                    0,
                                    0,
                                    in.predicate(),
                                    in.matchMode()
                                )
                            );
                        }
                        continue;
                    }
                    if (seededIds.contains(cid)) {
                        if (emittedChannels.add(cid)) {
                            nextChannels.add(
                                new ChannelSlot(
                                    ChannelSlotKind.seed,
                                    in.tag(),
                                    new int[]{cid},
                                    singleInTotals.get(cid),
                                    0,
                                    0,
                                    in.predicate(),
                                    in.matchMode()
                                )
                            );
                        }
                        continue;
                    }
                }
                nextInputs.add(in);
            }

            IntOpenHashSet adjustedSeedOutputs = new IntOpenHashSet();
            for (OutputSlot out : outputs) {
                int rid = out.resourceId();
                if (out.isDeterministic() && conservedIds.contains(rid)) {
                    continue;
                }
                if (out.isDeterministic() && seededIds.contains(rid)) {
                    if (adjustedSeedOutputs.add(rid)) {
                        long netOut = detOutTotals.get(rid) - singleInTotals.get(rid);
                        if (netOut > 0L) {
                            nextOutputs.add(out.withAmount(netOut));
                        }
                    }
                    continue;
                }
                nextOutputs.add(out);
            }

            if (nextOutputs.isEmpty()) {
                continue;
            }

            r.setConsumedInputs(nextInputs);
            r.setChannelSlots(nextChannels);
            r.setOutputs(nextOutputs);
            mutated++;
            if (!conservedIds.isEmpty()) {
                conservedFolded++;
            }
            if (!seededIds.isEmpty()) {
                seededNormalized++;
            }
            MutableRecipeGraph.addBoundedSample(samples, r.key(), sampleLimit);
            MutableRecipeGraph.addBoundedSystemSample(sampleSystems, r.systemId(), sampleLimit);
        }

        if (mutated > 0) {
            graph.invalidateTopologyCache();
        }

        Map<String, Integer> counters = new LinkedHashMap<>();
        counters.put("conservedFolded", conservedFolded);
        counters.put("seededNormalized", seededNormalized);
        counters.put("multiCandSelfOverlapStripped", multiCandSelfOverlapStripped);
        counters.put("blockedZeroInputGuard", blockedZeroInputGuard);

        return new PassAuditEntry(
            passId,
            phase(),
            true,
            matched,
            mutated,
            0,
            0,
            0L,
            samples,
            List.copyOf(sampleSystems),
            counters
        );
    }
}
