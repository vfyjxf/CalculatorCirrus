package dev.vfyjxf.cirrus.production.algebra;

import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntPredicate;

/**
 * Compile-time catalog of parameterized mapping recipes extracted from a {@link RecipeUniverse}
 * and its {@link QuotientGraph}.
 *
 * <p>Whereas an ordinary recipe acts as a constant morphism {@code P_1 x ... x P_k -> {y_0}},
 * a {@link CompiledMappingRecipe} captures a structurally isomorphic family of concrete recipes
 * {@code F: (x in X) x Z_const -> b_0 * f(x)} mapping every member {@code x} of an exact proven
 * domain {@code X} to a corresponding target {@code f(x)} in an exact codomain {@code Y} under
 * identical crafting system, machines, catalysts, auxiliary slots, and stoichiometry.
 *
 * <p>Domain {@code X} and codomain {@code Y} are constructed purely from graph topology (multi-member
 * consumer pools and pullback closure) without relying on tags. {@link TagCoverage} is computed
 * strictly as a post-hoc display/naming summary over proven resource sets.
 */
public final class CompiledMappingCatalog {

    private static final int[] emptyInts = new int[0];

    /**
     * Honest tag-coverage summary describing how closely a proven resource set aligns with an
     * existing {@link TagKey} in the recipe universe.
     */
    public record TagCoverage(
        TagKey<?> tag,
        int matchedInTag,
        int totalInTag,
        boolean exactCover
    ) {
        public TagCoverage {
            Objects.requireNonNull(tag, "tag");
            if (matchedInTag < 0 || totalInTag <= 0 || matchedInTag > totalInTag) {
                throw new IllegalArgumentException(
                    "Invalid tag coverage: " + matchedInTag + "/" + totalInTag + " for " + tag.location()
                );
            }
        }

        public double coverageRatio() {
            return (double) matchedInTag / (double) totalInTag;
        }
    }

    /**
     * One concrete recipe witness inside a {@link CompiledMappingRecipe}.
     */
    public record MappingEntry(
        int recipeId,
        int axisPoolId,
        int outputResourceId
    ) {}

    /**
     * Result of restricting a {@link CompiledMappingRecipe} by an allowed codomain or domain set.
     */
    public record RestrictionResult(
        List<MappingEntry> entries,
        IntOpenHashSet domainResourceIds,
        IntOpenHashSet codomainResourceIds
    ) {
        public boolean isNonTrivial() {
            return codomainResourceIds.size() >= 2 && domainResourceIds.size() >= 2 && entries.size() >= 2;
        }
    }

    /**
     * Immutable compiled mapping recipe {@code F: (x in X) x Z_const -> b_0 * f(x)}.
     */
    public static final class CompiledMappingRecipe {

        private final int mappingId;
        private final Namespace systemId;
        private final long axisInputAmount;
        private final long primaryOutputAmount;
        private final boolean handCraftable;
        private final int pullbackDepth;
        private final List<MappingEntry> entries;
        private final int[] domainResourceIds;
        private final int[] codomainResourceIds;

        CompiledMappingRecipe(
            int mappingId,
            Namespace systemId,
            long axisInputAmount,
            long primaryOutputAmount,
            boolean handCraftable,
            int pullbackDepth,
            List<MappingEntry> entries,
            int[] domainResourceIds,
            int[] codomainResourceIds
        ) {
            this.mappingId = mappingId;
            this.systemId = Objects.requireNonNull(systemId, "systemId");
            this.axisInputAmount = axisInputAmount;
            this.primaryOutputAmount = primaryOutputAmount;
            this.handCraftable = handCraftable;
            this.pullbackDepth = pullbackDepth;
            this.entries = List.copyOf(entries);
            this.domainResourceIds = domainResourceIds.clone();
            this.codomainResourceIds = codomainResourceIds.clone();
        }

        public int mappingId() {
            return mappingId;
        }

        public Namespace systemId() {
            return systemId;
        }

        public long axisInputAmount() {
            return axisInputAmount;
        }

        public long primaryOutputAmount() {
            return primaryOutputAmount;
        }

        public boolean handCraftable() {
            return handCraftable;
        }

        public int pullbackDepth() {
            return pullbackDepth;
        }

        public List<MappingEntry> entries() {
            return entries;
        }

        public int entryCount() {
            return entries.size();
        }

        public int domainSize() {
            return domainResourceIds.length;
        }

        public int codomainSize() {
            return codomainResourceIds.length;
        }

        @SuppressWarnings("PMD.MethodReturnsInternalArray")
        public int[] domainResourceIdsUnsafe() {
            return domainResourceIds;
        }

        @SuppressWarnings("PMD.MethodReturnsInternalArray")
        public int[] codomainResourceIdsUnsafe() {
            return codomainResourceIds;
        }

        public boolean containsCodomainResource(int resourceId) {
            return Arrays.binarySearch(codomainResourceIds, resourceId) >= 0;
        }

        public boolean containsDomainResource(int resourceId) {
            return Arrays.binarySearch(domainResourceIds, resourceId) >= 0;
        }

        /**
         * Restricts this mapping to entries whose output lies in {@code allowedY} and whose
         * recipe passes {@code recipeEligible}, returning the exact preimage {@code X' = f^-1(Y')}.
         */
        public RestrictionResult restrictByCodomain(
            RecipeUniverse universe,
            IntSet allowedY,
            @Nullable IntPredicate recipeEligible
        ) {
            List<MappingEntry> kept = new ArrayList<>();
            IntOpenHashSet dom = new IntOpenHashSet();
            IntOpenHashSet cod = new IntOpenHashSet();
            for (int i = 0, sz = entries.size(); i < sz; i++) {
                MappingEntry e = entries.get(i);
                if (!allowedY.contains(e.outputResourceId())) {
                    continue;
                }
                if (recipeEligible != null && !recipeEligible.test(e.recipeId())) {
                    continue;
                }
                CandidatePool pool = universe.poolOf(e.axisPoolId());
                int[] mems = pool.memberIdsUnsafe();
                if (mems.length == 0) {
                    continue;
                }
                kept.add(e);
                cod.add(e.outputResourceId());
                for (int rid : mems) {
                    dom.add(rid);
                }
            }
            return new RestrictionResult(kept, dom, cod);
        }

        /**
         * Restricts this mapping forward to entries whose axis input pool intersects
         * {@code allowedX} and whose output lies in {@code allowedY}, returning the pruned family.
         */
        public RestrictionResult restrictByDomainAndCodomain(
            RecipeUniverse universe,
            IntSet allowedX,
            IntSet allowedY,
            @Nullable IntPredicate recipeEligible
        ) {
            List<MappingEntry> kept = new ArrayList<>();
            IntOpenHashSet dom = new IntOpenHashSet();
            IntOpenHashSet cod = new IntOpenHashSet();
            for (int i = 0, sz = entries.size(); i < sz; i++) {
                MappingEntry e = entries.get(i);
                if (!allowedY.contains(e.outputResourceId())) {
                    continue;
                }
                if (recipeEligible != null && !recipeEligible.test(e.recipeId())) {
                    continue;
                }
                CandidatePool pool = universe.poolOf(e.axisPoolId());
                int[] mems = pool.memberIdsUnsafe();
                boolean hasValidInput = false;
                for (int rid : mems) {
                    if (allowedX.contains(rid)) {
                        hasValidInput = true;
                        break;
                    }
                }
                if (!hasValidInput) {
                    continue;
                }
                kept.add(e);
                cod.add(e.outputResourceId());
                for (int rid : mems) {
                    if (allowedX.contains(rid)) {
                        dom.add(rid);
                    }
                }
            }
            return new RestrictionResult(kept, dom, cod);
        }
    }

    private record IndexedTag(TagKey<?> tag, int[] memberIds) {}

    private final List<CompiledMappingRecipe> mappings;
    private final int[][] mappingIdsByRecipe;
    private final int[] quotientRecipeByUniverseRecipe;
    private final List<IndexedTag> indexedTags;
    private final int[][] tagIndicesByResource;
    private final long compileMicros;

    CompiledMappingCatalog(
        List<CompiledMappingRecipe> mappings,
        int[][] mappingIdsByRecipe,
        int[] quotientRecipeByUniverseRecipe,
        Map<TagKey<?>, int[]> tagMembersByTag,
        int resourceCount,
        long compileMicros
    ) {
        this.mappings = List.copyOf(mappings);
        this.mappingIdsByRecipe = mappingIdsByRecipe.clone();
        this.quotientRecipeByUniverseRecipe = quotientRecipeByUniverseRecipe.clone();
        this.compileMicros = compileMicros;

        List<IndexedTag> tags = new ArrayList<>(tagMembersByTag.size());
        @SuppressWarnings("unchecked")
        IntArrayList[] byRes = new IntArrayList[resourceCount];
        for (Map.Entry<TagKey<?>, int[]> e : tagMembersByTag.entrySet()) {
            int[] mems = e.getValue();
            if (mems.length < 2) {
                continue;
            }
            int tagIdx = tags.size();
            tags.add(new IndexedTag(e.getKey(), mems));
            for (int rid : mems) {
                if (rid >= 0 && rid < resourceCount) {
                    if (byRes[rid] == null) {
                        byRes[rid] = new IntArrayList(4);
                    }
                    byRes[rid].add(tagIdx);
                }
            }
        }
        this.indexedTags = List.copyOf(tags);
        this.tagIndicesByResource = new int[resourceCount][];
        for (int r = 0; r < resourceCount; r++) {
            this.tagIndicesByResource[r] = byRes[r] == null ? emptyInts : byRes[r].toIntArray();
        }
    }

    public static CompiledMappingCatalog empty(int recipeCount, int resourceCount) {
        int[][] byRec = new int[Math.max(0, recipeCount)][];
        Arrays.fill(byRec, emptyInts);
        int[] qByU = new int[Math.max(0, recipeCount)];
        Arrays.fill(qByU, -1);
        return new CompiledMappingCatalog(List.of(), byRec, qByU, Map.of(), Math.max(0, resourceCount), 0L);
    }

    /**
     * Returns the {@link QuotientGraph} recipeId containing {@code universeRecipeId}, or {@code -1}.
     */
    public int quotientRecipeIdOfUniverseRecipe(int universeRecipeId) {
        if (universeRecipeId < 0 || universeRecipeId >= quotientRecipeByUniverseRecipe.length) {
            return -1;
        }
        return quotientRecipeByUniverseRecipe[universeRecipeId];
    }

    public List<CompiledMappingRecipe> mappings() {
        return mappings;
    }

    public int mappingCount() {
        return mappings.size();
    }

    public CompiledMappingRecipe mappingOf(int mappingId) {
        return mappings.get(mappingId);
    }

    public long compileMicros() {
        return compileMicros;
    }

    /**
     * Returns all compiled mapping IDs that contain the given concrete {@code universeRecipeId}
     * in {@code O(1)}.
     */
    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] mappingIdsOfRecipeUnsafe(int universeRecipeId) {
        if (universeRecipeId < 0 || universeRecipeId >= mappingIdsByRecipe.length) {
            return emptyInts;
        }
        return mappingIdsByRecipe[universeRecipeId];
    }

    /**
     * Finds the best honest {@link TagCoverage} describing {@code provenDomain} containing
     * {@code witnessResourceId}.
     *
     * <p>Never fabricates a tag: returns {@code null} if no existing tag in the universe covers
     * {@code provenDomain} cleanly enough (at least 70% tag precision and 50% recall of the
     * proven domain, or an exact cover with >= 2 members).
     */
    public @Nullable TagCoverage findBestTagCoverage(int witnessResourceId, IntSet provenDomain) {
        if (provenDomain.size() < 2
                || witnessResourceId < 0
                || witnessResourceId >= tagIndicesByResource.length) {
            return null;
        }
        int[] candidateTagIndices = tagIndicesByResource[witnessResourceId];
        if (candidateTagIndices.length == 0) {
            return null;
        }

        TagCoverage best = null;
        double bestScore = -1.0;
        int domainSize = provenDomain.size();

        for (int tagIdx : candidateTagIndices) {
            IndexedTag it = indexedTags.get(tagIdx);
            int[] mems = it.memberIds();
            int total = mems.length;
            if (total < 2) {
                continue;
            }
            int matched = 0;
            for (int rid : mems) {
                if (provenDomain.contains(rid)) {
                    matched++;
                }
            }
            if (matched < 2) {
                continue;
            }
            boolean exact = matched == total;
            double precision = (double) matched / (double) total;
            double recall = (double) matched / (double) domainSize;

            // Require high precision & recall so we never slap an overly broad or narrow tag onto a set.
            if (!exact && (precision < 0.70 || recall < 0.50)) {
                continue;
            }
            if (exact && recall < 0.50) {
                continue;
            }

            // F1 harmonic score with a small preference for exact covers and canonical minecraft:/c: namespaces.
            double f1 = (2.0 * matched) / (double) (total + domainSize);
            double nsBonus = namespacePreferenceBonus(it.tag());
            double score = f1 + (exact ? 0.05 : 0.0) + nsBonus;

            if (best == null
                    || score > bestScore + 1e-9
                    || (Math.abs(score - bestScore) <= 1e-9
                            && it.tag().location().compareTo(best.tag().location()) < 0)) {
                bestScore = score;
                best = new TagCoverage(it.tag(), matched, total, exact);
            }
        }
        return best;
    }

    /**
     * Returns an unmodifiable view of all indexed tags and their member counts (for pack analytics).
     */
    public Map<TagKey<?>, Integer> indexedTagSizes() {
        Map<TagKey<?>, Integer> out = new LinkedHashMap<>(indexedTags.size() * 2);
        for (IndexedTag it : indexedTags) {
            out.put(it.tag(), it.memberIds().length);
        }
        return Collections.unmodifiableMap(out);
    }

    private static double namespacePreferenceBonus(TagKey<?> tag) {
        String ns = tag.location().getNamespace();
        if ("minecraft".equals(ns)) {
            return 0.015;
        }
        if ("c".equals(ns) || "forge".equals(ns)) {
            return 0.010;
        }
        return 0.0;
    }
}
