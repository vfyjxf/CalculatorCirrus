package dev.vfyjxf.cirrus.integration.common;

import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.spi.RecipeMetadataEnricher;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.register.RecipeSystemTagRegister;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Declarative JEI category rule set shared by mod integration plugins.
 * Serves both as a {@link RecipeMetadataEnricher} for planning normalization and as a
 * single source of truth for registering {@link dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags}.
 */
public final class JeiCategoryRuleSet implements RecipeMetadataEnricher {

    public record CategoryRule(
        Set<Namespace> systemTags,
        Set<CanonicalRecipeTag> addCanonicalTags,
        Set<CanonicalRecipeTag> removeCanonicalTags,
        @Nullable RecipeEvidenceTier evidenceTier,
        @Nullable Double fidelity
    ) {
        public CategoryRule {
            systemTags = systemTags == null ? Set.of() : Set.copyOf(systemTags);
            addCanonicalTags = addCanonicalTags == null ? Set.of() : Set.copyOf(addCanonicalTags);
            removeCanonicalTags = removeCanonicalTags == null ? Set.of() : Set.copyOf(removeCanonicalTags);
        }

        public static CategoryRule audited(double fidelity, Namespace... systemTags) {
            return new CategoryRule(
                Set.of(systemTags),
                Set.of(),
                Set.of(),
                RecipeEvidenceTier.tierB,
                fidelity
            );
        }

        public static CategoryRule of(
            Set<Namespace> systemTags,
            Set<CanonicalRecipeTag> addCanonicalTags,
            Set<CanonicalRecipeTag> removeCanonicalTags,
            @Nullable RecipeEvidenceTier tier,
            @Nullable Double fidelity
        ) {
            return new CategoryRule(systemTags, addCanonicalTags, removeCanonicalTags, tier, fidelity);
        }

        public EnrichmentDelta toDelta() {
            return new EnrichmentDelta(
                systemTags,
                addCanonicalTags,
                removeCanonicalTags,
                evidenceTier,
                fidelity
            );
        }
    }

    private record ConditionalRule(
        Predicate<RawRecipeRecord> predicate,
        EnrichmentDelta delta
    ) {}

    private final String enricherId;
    private final Map<Namespace, CategoryRule> exactRules;
    private final Map<String, CategoryRule> modDefaultRules;
    private final List<ConditionalRule> conditionalRules;

    private JeiCategoryRuleSet(
        String enricherId,
        Map<Namespace, CategoryRule> exactRules,
        Map<String, CategoryRule> modDefaultRules,
        List<ConditionalRule> conditionalRules
    ) {
        this.enricherId = enricherId;
        this.exactRules = Map.copyOf(exactRules);
        this.modDefaultRules = Map.copyOf(modDefaultRules);
        this.conditionalRules = List.copyOf(conditionalRules);
    }

    public static Builder builder(String enricherId) {
        return new Builder(enricherId);
    }

    @Override
    public String enricherId() {
        return enricherId;
    }

    public void registerSystemTags(RecipeSystemTagRegister register) {
        for (var entry : exactRules.entrySet()) {
            Namespace systemId = entry.getKey();
            for (Namespace tag : entry.getValue().systemTags()) {
                register.registerSystemTagEntry(tag, systemId);
            }
        }
    }

    @Override
    public EnrichmentDelta enrich(RawRecipeRecord record) {
        CategoryRule matched = exactRules.get(record.systemId());
        if (matched == null && !modDefaultRules.isEmpty()) {
            for (var entry : modDefaultRules.entrySet()) {
                if (JeiCategoryNamespaces.isModJeiCategory(record.systemId(), entry.getKey())) {
                    matched = entry.getValue();
                    break;
                }
            }
        }

        EnrichmentDelta base = matched != null ? matched.toDelta() : EnrichmentDelta.none;
        if (conditionalRules.isEmpty()) {
            return base;
        }

        EnrichmentDelta merged = base;
        for (ConditionalRule rule : conditionalRules) {
            if (rule.predicate().test(record)) {
                merged = merge(merged, rule.delta());
            }
        }
        return merged;
    }

    private static EnrichmentDelta merge(EnrichmentDelta a, EnrichmentDelta b) {
        if (a == EnrichmentDelta.none) return b;
        if (b == EnrichmentDelta.none) return a;

        Set<Namespace> sysTags = new LinkedHashSet<>(a.systemTagsToAdd());
        sysTags.addAll(b.systemTagsToAdd());

        Set<CanonicalRecipeTag> addTags = new LinkedHashSet<>(a.canonicalTagsToAdd());
        addTags.removeAll(b.canonicalTagsToRemove());
        addTags.addAll(b.canonicalTagsToAdd());

        Set<CanonicalRecipeTag> removeTags = new LinkedHashSet<>(a.canonicalTagsToRemove());
        removeTags.removeAll(b.canonicalTagsToAdd());
        removeTags.addAll(b.canonicalTagsToRemove());

        RecipeEvidenceTier tier = b.evidenceTierOverride() != null ? b.evidenceTierOverride() : a.evidenceTierOverride();
        Double fidelity = b.fidelityOverride() != null ? b.fidelityOverride() : a.fidelityOverride();
        return new EnrichmentDelta(sysTags, addTags, removeTags, tier, fidelity);
    }

    public static final class Builder {
        private final String enricherId;
        private final Map<Namespace, CategoryRule> exactRules = new LinkedHashMap<>();
        private final Map<String, CategoryRule> modDefaultRules = new LinkedHashMap<>();
        private final List<ConditionalRule> conditionalRules = new ArrayList<>();

        private Builder(String enricherId) {
            this.enricherId = Objects.requireNonNull(enricherId, "enricherId");
        }

        public Builder category(String modId, String categoryPath, CategoryRule rule) {
            exactRules.put(JeiCategoryNamespaces.jeiCategory(modId, categoryPath), rule);
            return this;
        }

        public Builder categories(String modId, List<String> categoryPaths, CategoryRule rule) {
            for (String path : categoryPaths) {
                category(modId, path, rule);
            }
            return this;
        }

        public Builder modDefault(String modId, CategoryRule rule) {
            modDefaultRules.put(modId, rule);
            return this;
        }

        public Builder when(Predicate<RawRecipeRecord> predicate, EnrichmentDelta delta) {
            conditionalRules.add(new ConditionalRule(predicate, delta));
            return this;
        }

        public JeiCategoryRuleSet build() {
            return new JeiCategoryRuleSet(enricherId, exactRules, modDefaultRules, conditionalRules);
        }
    }
}
