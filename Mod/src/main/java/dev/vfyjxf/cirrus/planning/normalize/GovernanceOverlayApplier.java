package dev.vfyjxf.cirrus.planning.normalize;

import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.spi.RecipeMetadataEnricher;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure deterministic Layer 0 metadata applier for explicit modpack governance patches
 * ({@link JeiNormalizationPatch}) and {@link RecipeMetadataEnricher} SPI plugins.
 *
 * <p>Replaces the legacy heuristic {@code JeiRecipeNormalizer} and {@code DualTagClassifier};
 * all structural recipe purification now lives exclusively in the extensible Layer 1 Pass pipeline.
 */
public final class GovernanceOverlayApplier {

    private GovernanceOverlayApplier() {}

    public static List<RawRecipeRecord> apply(
        List<RawRecipeRecord> rawRecords,
        List<JeiNormalizationPatch> patches,
        List<RecipeMetadataEnricher> enrichers
    ) {
        if (rawRecords == null || rawRecords.isEmpty()) {
            return List.of();
        }
        List<JeiNormalizationPatch> activePatches = patches == null ? List.of() : patches;
        List<RecipeMetadataEnricher> activeEnrichers = enrichers == null ? List.of() : enrichers;
        if (activePatches.isEmpty() && activeEnrichers.isEmpty()) {
            return List.copyOf(rawRecords);
        }

        List<RawRecipeRecord> out = new ArrayList<>(rawRecords.size());
        for (RawRecipeRecord cur : rawRecords) {
            RawRecipeRecord updated = cur;
            for (JeiNormalizationPatch patch : activePatches) {
                if (patch.matches(updated)) {
                    updated = applyPatch(updated, patch);
                }
            }
            for (RecipeMetadataEnricher enricher : activeEnrichers) {
                RecipeMetadataEnricher.EnrichmentDelta delta = enricher.enrich(updated);
                if (delta != null && delta != RecipeMetadataEnricher.EnrichmentDelta.none) {
                    updated = applyEnrichment(updated, delta);
                }
            }
            out.add(updated);
        }
        return List.copyOf(out);
    }

    private static RawRecipeRecord applyPatch(RawRecipeRecord cur, JeiNormalizationPatch patch) {
        Set<Namespace> sysTags = new LinkedHashSet<>(cur.systemTags());
        sysTags.addAll(patch.systemTagsToAdd());

        List<MachineEntry> machines = new ArrayList<>(cur.machines());
        for (MachineEntry m : patch.requiredMachinesToAdd()) {
            if (!machines.contains(m)) {
                machines.add(m);
            }
        }

        List<RawIngredientSlot> inputs = new ArrayList<>(cur.inputs().size());
        for (int i = 0; i < cur.inputs().size(); i++) {
            RawIngredientSlot s = cur.inputs().get(i);
            if (patch.catalystSlotIndices().contains(i) && !s.catalyst()) {
                inputs.add(new RawIngredientSlot(s.tagKey(), s.candidates(), 0L, s.matchMode(), 0, 1));
            } else {
                inputs.add(s);
            }
        }

        EnumSet<CanonicalRecipeTag> cTags = cur.canonicalTags().isEmpty()
                ? EnumSet.noneOf(CanonicalRecipeTag.class)
                : EnumSet.copyOf(cur.canonicalTags());
        cTags.removeAll(patch.canonicalTagsToRemove());
        cTags.addAll(patch.canonicalTagsToAdd());

        RecipeEvidenceTier tier = patch.evidenceTierOverride() != null ? patch.evidenceTierOverride() : cur.evidenceTier();
        double phi = patch.fidelityOverride() != null ? patch.fidelityOverride() : cur.structuralFidelity();

        return new RawRecipeRecord(
            cur.systemId(),
            cur.sourceKind(),
            cur.explicitId(),
            machines,
            inputs,
            cur.outputs(),
            cur.recipeValues(),
            cur.sourceRef(),
            sysTags,
            cTags,
            tier,
            phi,
            cur.semanticKey(),
            cur.hasOpaqueConstraint()
        );
    }

    private static RawRecipeRecord applyEnrichment(RawRecipeRecord cur, RecipeMetadataEnricher.EnrichmentDelta delta) {
        Set<Namespace> sysTags = new LinkedHashSet<>(cur.systemTags());
        sysTags.addAll(delta.systemTagsToAdd());
        EnumSet<CanonicalRecipeTag> cTags = cur.canonicalTags().isEmpty()
                ? EnumSet.noneOf(CanonicalRecipeTag.class)
                : EnumSet.copyOf(cur.canonicalTags());
        cTags.removeAll(delta.canonicalTagsToRemove());
        cTags.addAll(delta.canonicalTagsToAdd());
        RecipeEvidenceTier tier = delta.evidenceTierOverride() != null ? delta.evidenceTierOverride() : cur.evidenceTier();
        double phi = delta.fidelityOverride() != null ? delta.fidelityOverride() : cur.structuralFidelity();
        return new RawRecipeRecord(
            cur.systemId(),
            cur.sourceKind(),
            cur.explicitId(),
            cur.machines(),
            cur.inputs(),
            cur.outputs(),
            cur.recipeValues(),
            cur.sourceRef(),
            sysTags,
            cTags,
            tier,
            phi,
            cur.semanticKey(),
            cur.hasOpaqueConstraint()
        );
    }
}
