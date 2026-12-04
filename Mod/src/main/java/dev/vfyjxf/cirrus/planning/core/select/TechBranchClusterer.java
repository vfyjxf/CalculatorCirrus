package dev.vfyjxf.cirrus.planning.core.select;

import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.planning.core.graph.IndexedRecipeGraph;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Deterministic IDF-weighted sparse tech-branch clusterer (zero mod hardcoding).
 *
 * <p>Clusters recipes into parallel technology paradigms in O(k_p * L_c) by comparing against at most
 * k_p = 8 prototypes per primary inverted bucket using weighted Jaccard similarity >= 0.60.
 */
public final class TechBranchClusterer {

    public static final double defaultSimilarityThreshold = 0.60;
    public static final int defaultMaxPrototypesPerBucket = 8;
    public static final String sharedCommonCluster = "cluster:shared_common";

    public record ClusterAssignment(
        Map<Integer, String> clusterByRecipeCompactId,
        Map<String, Set<String>> prototypeTokensByCluster
    ) {
        public static final ClusterAssignment empty = new ClusterAssignment(Map.of(), Map.of());

        public String clusterOf(int compactId) {
            if (clusterByRecipeCompactId instanceof Int2ObjectMap<String> fast) {
                String v = fast.get(compactId);
                return v != null ? v : sharedCommonCluster;
            }
            return clusterByRecipeCompactId.getOrDefault(compactId, sharedCommonCluster);
        }
    }

    private record Prototype(String clusterId, Map<String, Double> weightedTokens) {}

    private record FeatureSignature(
        Namespace systemId,
        @Nullable MachineCapabilityId capability,
        Set<Namespace> systemTags,
        int catalystCount
    ) {}

    private TechBranchClusterer() {}

    public static ClusterAssignment cluster(CompiledRecipeGraph graph) {
        Objects.requireNonNull(graph, "graph");
        int n = graph.stats().compiledRecipes();
        if (n == 0) {
            return ClusterAssignment.empty;
        }
        if (graph instanceof IndexedRecipeGraph ig) {
            return clusterIndexed(ig, n);
        }
        return clusterGeneric(graph, n);
    }

    /**
     * Zero-materialization fast path for {@link IndexedRecipeGraph}: reads CSR arrays directly
     * without populating {@code materializedCache} and deduplicates identical feature signatures
     * before computing IDF vectors and prototype similarities.
     */
    private static ClusterAssignment clusterIndexed(IndexedRecipeGraph ig, int n) {
        int[] recipeSig = new int[n];
        Map<FeatureSignature, Integer> sigToId = new HashMap<>(256);
        List<FeatureSignature> uniqueSigs = new ArrayList<>(256);
        int[] sigCounts = new int[256];
        int nonHandCount = 0;

        for (int cid = 0; cid < n; cid++) {
            if (ig.isHandCraftable(cid)) {
                recipeSig[cid] = -1;
                continue;
            }
            nonHandCount++;
            FeatureSignature sig = new FeatureSignature(
                ig.recipeKeyOf(cid).systemId(),
                ig.capabilityOf(cid),
                ig.systemTagsOf(cid),
                ig.catEnd(cid) - ig.catStart(cid)
            );
            Integer existing = sigToId.get(sig);
            int sid;
            if (existing == null) {
                sid = uniqueSigs.size();
                sigToId.put(sig, sid);
                uniqueSigs.add(sig);
                if (sid == sigCounts.length) {
                    sigCounts = Arrays.copyOf(sigCounts, sigCounts.length * 2);
                }
            } else {
                sid = existing;
            }
            recipeSig[cid] = sid;
            sigCounts[sid]++;
        }

        int sigTotal = uniqueSigs.size();
        if (sigTotal == 0) {
            return ClusterAssignment.empty;
        }

        int totalDocs = Math.max(1, n);
        @SuppressWarnings("unchecked")
        List<String>[] sigTokens = (List<String>[]) new List<?>[sigTotal];
        Map<String, Integer> docFreq = new HashMap<>(sigTotal * 4);
        for (int sid = 0; sid < sigTotal; sid++) {
            List<String> toks = extractTokensFromSignature(uniqueSigs.get(sid));
            sigTokens[sid] = toks;
            int freq = sigCounts[sid];
            for (int ti = 0; ti < toks.size(); ti++) {
                docFreq.merge(toks.get(ti), freq, Integer::sum);
            }
        }

        @SuppressWarnings("unchecked")
        Map<String, Double>[] sigVecs = (Map<String, Double>[]) new Map<?, ?>[sigTotal];
        String[] sigRarestKey = new String[sigTotal];
        for (int sid = 0; sid < sigTotal; sid++) {
            List<String> toks = sigTokens[sid];
            Map<String, Double> vec = new TreeMap<>();
            String rarestCoreKey = toks.get(0);
            double maxIdf = -1.0;
            for (int ti = 0; ti < toks.size(); ti++) {
                String tok = toks.get(ti);
                int df = docFreq.getOrDefault(tok, 1);
                double idf = 1.0 + StrictMath.log((totalDocs + 1.0) / (df + 1.0));
                vec.put(tok, idf);
                if (idf > maxIdf || (Math.abs(idf - maxIdf) <= 1e-12 && tok.compareTo(rarestCoreKey) < 0)) {
                    maxIdf = idf;
                    rarestCoreKey = tok;
                }
            }
            sigVecs[sid] = vec;
            sigRarestKey[sid] = rarestCoreKey;
        }

        Map<String, List<Prototype>> buckets = new HashMap<>(sigTotal * 2);
        Int2ObjectOpenHashMap<String> assignments = new Int2ObjectOpenHashMap<>(nonHandCount + 16);
        Map<String, Set<String>> protoTokenView = new LinkedHashMap<>();
        int[] sigLastBucketSize = new int[sigTotal];
        Arrays.fill(sigLastBucketSize, -1);
        String[] sigLastCluster = new String[sigTotal];
        int nextClusterNum = 0;

        for (int cid = 0; cid < n; cid++) {
            int sid = recipeSig[cid];
            if (sid < 0) {
                continue; // Hand-craftable recipes default to sharedCommonCluster in clusterOf().
            }
            String rarestCoreKey = sigRarestKey[sid];
            List<Prototype> bucket = buckets.computeIfAbsent(rarestCoreKey, k -> new ArrayList<>());
            int bucketSize = bucket.size();
            String bestCluster;
            if (sigLastBucketSize[sid] == bucketSize && sigLastCluster[sid] != null) {
                bestCluster = sigLastCluster[sid];
            } else {
                Map<String, Double> vec = sigVecs[sid];
                bestCluster = null;
                double bestSim = defaultSimilarityThreshold;
                String fallbackCluster = null;
                double fallbackSim = -1.0;
                int limit = Math.min(defaultMaxPrototypesPerBucket, bucketSize);
                for (int i = 0; i < limit; i++) {
                    Prototype p = bucket.get(i);
                    double sim = weightedJaccardSimilarity(vec, p.weightedTokens());
                    if (sim >= bestSim) {
                        bestSim = sim;
                        bestCluster = p.clusterId();
                    }
                    if (sim > fallbackSim) {
                        fallbackSim = sim;
                        fallbackCluster = p.clusterId();
                    }
                }
                if (bestCluster == null) {
                    if (bucketSize < defaultMaxPrototypesPerBucket) {
                        bestCluster = "cluster:" + (nextClusterNum++) + ":" + rarestCoreKey;
                        bucket.add(new Prototype(bestCluster, vec));
                        protoTokenView.put(bestCluster, Collections.unmodifiableSet(new TreeSet<>(vec.keySet())));
                        bucketSize = bucket.size();
                    } else {
                        bestCluster = fallbackCluster != null ? fallbackCluster : sharedCommonCluster;
                    }
                }
                sigLastBucketSize[sid] = bucketSize;
                sigLastCluster[sid] = bestCluster;
            }
            if (!sharedCommonCluster.equals(bestCluster)) {
                assignments.put(cid, bestCluster);
            }
        }

        return new ClusterAssignment(
            Int2ObjectMaps.unmodifiable(assignments),
            Collections.unmodifiableMap(protoTokenView)
        );
    }

    private static List<String> extractTokensFromSignature(FeatureSignature sig) {
        TreeSet<String> tokens = new TreeSet<>();
        tokens.add("sys:" + sig.systemId());
        if (sig.capability() != null) {
            tokens.add("cap:" + sig.capability().id());
        }
        for (Namespace tag : sig.systemTags()) {
            tokens.add("stag:" + tag);
        }
        if (sig.catalystCount() > 0) {
            tokens.add("has_cat:" + sig.catalystCount());
        }
        return List.copyOf(tokens);
    }

    private static ClusterAssignment clusterGeneric(CompiledRecipeGraph graph, int n) {
        // 1. Extract sparse feature tokens per recipe & compute document frequency for frozen IDF.
        List<List<String>> rawTokens = new ArrayList<>(n);
        Map<String, Integer> docFreq = new HashMap<>();
        int activeDocs = 0;

        for (int cid = 0; cid < n; cid++) {
            CompiledRecipe r = graph.recipeByCompactId(cid).orElse(null);
            if (r == null) {
                rawTokens.add(List.of());
                continue;
            }
            activeDocs++;
            List<String> toks = extractTokens(r);
            rawTokens.add(toks);
            for (String tok : toks) {
                docFreq.merge(tok, 1, Integer::sum);
            }
        }
        int totalDocs = Math.max(1, activeDocs);

        // 2. Build IDF-weighted sparse vectors & sort recipes canonically for order-independence.
        Map<String, List<Prototype>> buckets = new HashMap<>();
        Int2ObjectOpenHashMap<String> assignments = new Int2ObjectOpenHashMap<>(n);
        Map<String, Set<String>> protoTokenView = new LinkedHashMap<>();
        int nextClusterNum = 0;

        for (int cid = 0; cid < n; cid++) {
            List<String> toks = rawTokens.get(cid);
            if (toks.isEmpty()) {
                continue;
            }
            Map<String, Double> vec = new TreeMap<>();
            String rarestCoreKey = toks.get(0);
            double maxIdf = -1.0;
            for (String tok : toks) {
                int df = docFreq.getOrDefault(tok, 1);
                double idf = 1.0 + StrictMath.log((totalDocs + 1.0) / (df + 1.0));
                vec.put(tok, idf);
                if (idf > maxIdf || (Math.abs(idf - maxIdf) <= 1e-12 && tok.compareTo(rarestCoreKey) < 0)) {
                    maxIdf = idf;
                    rarestCoreKey = tok;
                }
            }

            List<Prototype> bucket = buckets.computeIfAbsent(rarestCoreKey, k -> new ArrayList<>());
            String bestCluster = null;
            double bestSim = defaultSimilarityThreshold;
            String fallbackCluster = null;
            double fallbackSim = -1.0;
            int limit = Math.min(defaultMaxPrototypesPerBucket, bucket.size());
            for (int i = 0; i < limit; i++) {
                Prototype p = bucket.get(i);
                double sim = weightedJaccardSimilarity(vec, p.weightedTokens());
                if (sim >= bestSim) {
                    bestSim = sim;
                    bestCluster = p.clusterId();
                }
                if (sim > fallbackSim) {
                    fallbackSim = sim;
                    fallbackCluster = p.clusterId();
                }
            }

            if (bestCluster == null) {
                if (bucket.size() < defaultMaxPrototypesPerBucket) {
                    bestCluster = "cluster:" + (nextClusterNum++) + ":" + rarestCoreKey;
                    bucket.add(new Prototype(bestCluster, vec));
                    protoTokenView.put(bestCluster, Collections.unmodifiableSet(new TreeSet<>(vec.keySet())));
                } else {
                    bestCluster = fallbackCluster != null ? fallbackCluster : sharedCommonCluster;
                }
            }
            if (!sharedCommonCluster.equals(bestCluster)) {
                assignments.put(cid, bestCluster);
            }
        }

        return new ClusterAssignment(
            Int2ObjectMaps.unmodifiable(assignments),
            Collections.unmodifiableMap(protoTokenView)
        );
    }

    private static List<String> extractTokens(CompiledRecipe r) {
        TreeSet<String> tokens = new TreeSet<>();
        if (r.machineRequirement().handCraftable()) {
            return List.of(); // Hand-craftable / universal recipes stay in sharedCommonCluster.
        }
        tokens.add("sys:" + r.key().systemId());
        r.machineRequirement().capabilityId().ifPresent(cap -> tokens.add("cap:" + cap.id()));
        for (Namespace tag : r.systemTags()) {
            tokens.add("stag:" + tag);
        }
        if (!r.catalysts().isEmpty()) {
            tokens.add("has_cat:" + r.catalysts().size());
        }
        return List.copyOf(tokens);
    }

    public static double weightedJaccardSimilarity(Map<String, Double> a, Map<String, Double> b) {
        if (a.isEmpty() && b.isEmpty()) {
            return 1.0;
        }
        double num = 0.0;
        double den = 0.0;
        for (var e : a.entrySet()) {
            double va = e.getValue();
            double vb = b.getOrDefault(e.getKey(), 0.0);
            num += Math.min(va, vb);
            den += Math.max(va, vb);
        }
        for (var e : b.entrySet()) {
            if (!a.containsKey(e.getKey())) {
                den += e.getValue();
            }
        }
        return den <= 0.0 ? 1.0 : num / den;
    }
}
