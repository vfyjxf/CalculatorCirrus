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
import dev.vfyjxf.cirrus.planning.graph.purify.QuarantineBucket;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Layer 1 Pass P3 (Upgraded R7): Pure-topological identification of exotic universal transmutation,
 * currency shop / wandering trader conversions, and pseudo-JEI display catalogs.
 *
 * <p>Empirically calibrated across multi-modpack traces with zero hardcoded mod or item names:
 * distinguishes currency/shop/UU/trader/display fans from legitimate sieves, stonecutters,
 * sawmills, botany pots, and bottling systems using top-group share, catalyst absence,
 * cross-system alternative-source coverage, namespace dispersion, and path-token lexical overlap.
 */
public final class ExoticAndPseudoDisplayPass implements GraphPurificationPass {

    public static final Namespace passId = CirrusNamespaces.ofMod("purify/exotic_and_pseudo_display");

    public static final Namespace reasonPseudoDisplay = CirrusNamespaces.ofMod("purify/pseudo_display_catalog");
    public static final Namespace reasonExoticTransmutation = CirrusNamespaces.ofMod("purify/exotic_universal_transmutation");
    public static final Namespace reasonComponentVariantFanout = CirrusNamespaces.ofMod("purify/component_variant_fanout");

    @Override
    public Namespace id() {
        return passId;
    }

    @Override
    public PurificationPhase phase() {
        return PurificationPhase.quarantine;
    }

    @Override
    public int defaultOrder() {
        return 30;
    }

    @Override
    public PassAuditEntry run(MutableRecipeGraph graph, PurificationConfig config) {
        int displayMoved = 0;
        int exoticMoved = 0;
        int componentFanoutMoved = 0;
        int systemsFlagged = 0;

        List<CompiledRecipeKey> samples = new ArrayList<>();
        Set<Namespace> sampleSystems = MutableRecipeGraph.newBoundedSystemSet();
        int sampleLimit = config.sampleLimitPerPass();

        Map<Namespace, List<WorkingRecipe>> bySystem = MutableRecipeGraph.groupMainRecipesBySystem(graph);
        int minOuts = config.exoticMinOutputs();

        for (Map.Entry<Namespace, List<WorkingRecipe>> sysEntry : bySystem.entrySet()) {
            Namespace sysId = sysEntry.getKey();
            List<WorkingRecipe> sysRecipes = sysEntry.getValue();
            if (sysRecipes.size() < minOuts) {
                continue;
            }

            // Restrict to tierC systems (native tierA integrations like stonecutting/botanypots/sieve are excluded).
            int tierCCount = 0;
            Map<String, List<WorkingRecipe>> groups = new HashMap<>();
            Map<ComponentStackKey, List<WorkingRecipe>> bareComponentGroups = new HashMap<>();
            for (WorkingRecipe r : sysRecipes) {
                if (r.evidenceTier() == RecipeEvidenceTier.tierC) {
                    tierCCount++;
                } else {
                    continue;
                }
                int inCount = r.consumedInputs().size();
                if (inCount < 1 || inCount > 2 || !r.channelSlots().isEmpty()) {
                    continue;
                }
                boolean smallPools = true;
                for (ConsumedInputSlot in : r.consumedInputs()) {
                    if (in.candidateResourceIds().length == 0 || in.candidateResourceIds().length > 4) {
                        smallPools = false;
                        break;
                    }
                }
                if (!smallPools) {
                    continue;
                }
                String poolSig = buildInputPoolSignature(r.consumedInputs());
                groups.computeIfAbsent(poolSig, k -> new ArrayList<>()).add(r);

                if (inCount == 1) {
                    ConsumedInputSlot singleIn = r.consumedInputs().get(0);
                    if (singleIn.isSingleCandidate()) {
                        ComponentStackKey inKey = graph.resourceOf(singleIn.singleCandidate());
                        if (inKey.hasComponents()) {
                            bareComponentGroups
                                    .computeIfAbsent(inKey.withoutComponents(), k -> new ArrayList<>())
                                    .add(r);
                        }
                    }
                }
            }
            if (tierCCount == 0) {
                continue;
            }

            // Pick the largest exact input-pool group in this system.
            List<WorkingRecipe> topGroup = List.of();
            for (List<WorkingRecipe> candidate : groups.values()) {
                if (candidate.size() > topGroup.size()) {
                    topGroup = candidate;
                }
            }
            boolean flaggedByPoolFanout = false;
            if (topGroup.size() >= minOuts) {
                IntOpenHashSet topOuts = new IntOpenHashSet(topGroup.size() * 2);
                Set<String> outNamespaces = new HashSet<>();
                boolean allNoMachineItems = true;
                boolean uniformUnitShowcase = true;
                for (WorkingRecipe r : topGroup) {
                    if (!r.compatibleMachines().isEmpty()) {
                        allNoMachineItems = false;
                    }
                    if (r.consumedInputs().size() != 1
                            || r.consumedInputs().get(0).amount() != 1L
                            || r.outputs().size() != 1
                            || r.outputs().get(0).amount() != 1L) {
                        uniformUnitShowcase = false;
                    }
                    for (OutputSlot out : r.outputs()) {
                        int rid = out.resourceId();
                        if (topOuts.add(rid)) {
                            ComponentStackKey key = graph.resourceOf(rid);
                            String ns = key.namespace();
                            if (ns != null && !ns.isEmpty()) {
                                outNamespaces.add(ns);
                            }
                        }
                    }
                }
                if (topOuts.size() >= minOuts) {
                    double share = (double) topGroup.size() / (double) sysRecipes.size();
                    int altCount = 0;
                    Set<String> inputTokens = extractInputPathTokens(graph, topGroup.get(0));
                    int lexOverlapCount = 0;

                    var outIt = topOuts.iterator();
                    while (outIt.hasNext()) {
                        int rid = outIt.nextInt();
                        if (graph.hasAlternativeSystemProducer(rid, sysId)) {
                            altCount++;
                        }
                        if (!inputTokens.isEmpty() && sharesPathToken(graph.resourceOf(rid), inputTokens)) {
                            lexOverlapCount++;
                        }
                    }

                    double altRatio = (double) altCount / (double) topOuts.size();
                    double lexOverlap = (double) lexOverlapCount / (double) topOuts.size();
                    int outNsCount = outNamespaces.size();

                    boolean isPseudoDisplay = allNoMachineItems
                            && uniformUnitShowcase
                            && share >= config.exoticHighShareThreshold()
                            && outNsCount >= config.exoticMachinelessMinNamespaces()
                            && altRatio >= config.exoticMachinelessMinAltRatio();
                    boolean isExotic = !isPseudoDisplay
                            && ((share >= config.exoticShareThreshold()
                                    && lexOverlap < config.exoticMaxLexicalOverlap()
                                    && altRatio >= config.exoticMinAltSourceRatio())
                                    || (share >= config.exoticHighShareThreshold()
                                            && outNsCount >= config.exoticHighShareMinNamespaces()
                                            && altRatio >= config.exoticHighShareMinAltRatio()));

                    if (isPseudoDisplay || isExotic) {
                        QuarantineBucket bucket = isPseudoDisplay ? QuarantineBucket.display : QuarantineBucket.exoticOptIn;
                        Namespace reason = isPseudoDisplay ? reasonPseudoDisplay : reasonExoticTransmutation;
                        List<WorkingRecipe> targets = share >= config.exoticHighShareThreshold() ? sysRecipes : topGroup;

                        systemsFlagged++;
                        flaggedByPoolFanout = true;
                        MutableRecipeGraph.addBoundedSystemSample(sampleSystems, sysId, sampleLimit);
                        for (WorkingRecipe r : targets) {
                            if (r.isInMain()) {
                                graph.quarantine(r, bucket, reason);
                                if (isPseudoDisplay) {
                                    displayMoved++;
                                } else {
                                    exoticMoved++;
                                }
                                MutableRecipeGraph.addBoundedSample(samples, r.key(), sampleLimit);
                            }
                        }
                    }
                }
            }

            if (flaggedByPoolFanout || bareComponentGroups.isEmpty()) {
                continue;
            }

            // Secondary pure-topological detector: bare-ID component-variant fanout
            // (e.g. a single base item carrying >=20 distinct data-component variants producing
            // >=20 distinct items across >=4 namespaces whose outputs already have >=60% alternative producers).
            int minVariants = config.exoticComponentFanoutMinVariants();
            List<WorkingRecipe> topBareGroup = List.of();
            for (List<WorkingRecipe> candidate : bareComponentGroups.values()) {
                if (candidate.size() > topBareGroup.size()) {
                    topBareGroup = candidate;
                }
            }
            if (topBareGroup.size() < minVariants) {
                continue;
            }
            IntOpenHashSet distinctInVariants = new IntOpenHashSet(topBareGroup.size() * 2);
            IntOpenHashSet bareOuts = new IntOpenHashSet(topBareGroup.size() * 2);
            Set<String> bareOutNamespaces = new HashSet<>();
            for (WorkingRecipe r : topBareGroup) {
                distinctInVariants.add(r.consumedInputs().get(0).singleCandidate());
                for (OutputSlot out : r.outputs()) {
                    int rid = out.resourceId();
                    if (bareOuts.add(rid)) {
                        String ns = graph.resourceOf(rid).namespace();
                        if (ns != null && !ns.isEmpty()) {
                            bareOutNamespaces.add(ns);
                        }
                    }
                }
            }
            if (distinctInVariants.size() < minVariants
                    || bareOuts.size() < minVariants
                    || bareOutNamespaces.size() < config.exoticComponentFanoutMinNamespaces()) {
                continue;
            }
            double bareShare = (double) topBareGroup.size() / (double) sysRecipes.size();
            if (bareShare < config.exoticShareThreshold()) {
                continue;
            }
            int bareAltCount = 0;
            var bareOutIt = bareOuts.iterator();
            while (bareOutIt.hasNext()) {
                if (graph.hasAlternativeSystemProducer(bareOutIt.nextInt(), sysId)) {
                    bareAltCount++;
                }
            }
            double bareAltRatio = (double) bareAltCount / (double) bareOuts.size();
            if (bareAltRatio < config.exoticComponentFanoutMinAltRatio()) {
                continue;
            }
            systemsFlagged++;
            MutableRecipeGraph.addBoundedSystemSample(sampleSystems, sysId, sampleLimit);
            for (WorkingRecipe r : topBareGroup) {
                if (r.isInMain()) {
                    graph.quarantine(r, QuarantineBucket.exoticOptIn, reasonComponentVariantFanout);
                    componentFanoutMoved++;
                    MutableRecipeGraph.addBoundedSample(samples, r.key(), sampleLimit);
                }
            }
        }

        int totalMoved = displayMoved + exoticMoved + componentFanoutMoved;
        Map<String, Integer> counters = new LinkedHashMap<>();
        counters.put("systemsFlagged", systemsFlagged);
        counters.put("pseudoDisplayRecipes", displayMoved);
        counters.put("exoticTransmutationRecipes", exoticMoved);
        counters.put("componentVariantFanoutRecipes", componentFanoutMoved);

        return new PassAuditEntry(
            passId,
            phase(),
            true,
            totalMoved,
            0,
            totalMoved,
            systemsFlagged,
            0L,
            samples,
            List.copyOf(sampleSystems),
            counters
        );
    }

    private static String buildInputPoolSignature(List<ConsumedInputSlot> inputs) {
        if (inputs.size() == 1) {
            return Arrays.toString(inputs.get(0).candidateResourceIds());
        }
        String a = Arrays.toString(inputs.get(0).candidateResourceIds());
        String b = Arrays.toString(inputs.get(1).candidateResourceIds());
        return a.compareTo(b) <= 0 ? a + "+" + b : b + "+" + a;
    }

    private static Set<String> extractInputPathTokens(MutableRecipeGraph graph, WorkingRecipe r) {
        Set<String> tokens = new HashSet<>();
        for (ConsumedInputSlot in : r.consumedInputs()) {
            for (int cid : in.candidateResourceIds()) {
                addPathTokens(graph.resourceOf(cid), tokens);
            }
        }
        return tokens;
    }

    private static void addPathTokens(ComponentStackKey key, Set<String> sink) {
        ResourceLocation loc = key.location();
        if (loc == null) {
            return;
        }
        String path = loc.getPath().toLowerCase(Locale.ROOT);
        int start = 0;
        int len = path.length();
        for (int i = 0; i <= len; i++) {
            if (i == len || isTokenSep(path.charAt(i))) {
                if (i - start >= 3) {
                    sink.add(path.substring(start, i));
                }
                start = i + 1;
            }
        }
    }

    private static boolean sharesPathToken(ComponentStackKey key, Set<String> inputTokens) {
        ResourceLocation loc = key.location();
        if (loc == null) {
            return false;
        }
        String path = loc.getPath().toLowerCase(Locale.ROOT);
        int start = 0;
        int len = path.length();
        for (int i = 0; i <= len; i++) {
            if (i == len || isTokenSep(path.charAt(i))) {
                if (i - start >= 3 && inputTokens.contains(path.substring(start, i))) {
                    return true;
                }
                start = i + 1;
            }
        }
        return false;
    }

    private static boolean isTokenSep(char c) {
        return c == '_' || c == '/' || c == '-' || c == '.';
    }
}
