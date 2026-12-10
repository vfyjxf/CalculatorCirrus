package dev.vfyjxf.cirrus.planning.governance;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.planning.bridge.WorldFacilityRegistry;
import dev.vfyjxf.cirrus.planning.normalize.JeiNormalizationPatch;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

/**
 * Schema v1 document for modpack-level recipe governance: declarative
 * {@link JeiNormalizationPatch} entries + strongly typed {@link GuidanceRule}s,
 * authored in-game and exported to JSON for modpack distribution.
 */
public record ModpackGovernanceDocument(
    int schemaVersion,
    String packId,
    String description,
    List<JeiNormalizationPatch> patches,
    List<GuidanceRule> rules
) {
    public static final int currentSchemaVersion = 1;

    public static final Codec<CanonicalRecipeTag> canonicalTagCodec = Codec.STRING.comapFlatMap(raw -> {
        CanonicalRecipeTag byId = CanonicalRecipeTag.fromIdOrNull(raw);
        if (byId != null) {
            return DataResult.success(byId);
        }
        try {
            return DataResult.success(CanonicalRecipeTag.valueOf(raw));
        } catch (IllegalArgumentException e) {
            return DataResult.error(() -> "Unknown CanonicalRecipeTag: " + raw);
        }
    }, CanonicalRecipeTag::id);

    public static final Codec<RecipeEvidenceTier> evidenceTierCodec = Codec.STRING.comapFlatMap(raw -> {
        try {
            return DataResult.success(RecipeEvidenceTier.valueOf(raw));
        } catch (IllegalArgumentException e) {
            return DataResult.error(() -> "Unknown RecipeEvidenceTier: " + raw);
        }
    }, Enum::name);

    public static final Codec<JeiNormalizationPatch> patchCodec = RecordCodecBuilder.create(
        inst -> inst.group(
            Codec.STRING.fieldOf("patchId").forGetter(JeiNormalizationPatch::patchId),
            WorldFacilityRegistry.namespaceCodec.listOf()
                    .optionalFieldOf("matchSystemIds", List.of())
                    .forGetter(p -> List.copyOf(p.matchSystemIds())),
            Codec.STRING.optionalFieldOf("matchRecipeIdSubstring", "")
                    .forGetter(JeiNormalizationPatch::matchRecipeIdSubstring),
            WorldFacilityRegistry.namespaceCodec.listOf()
                    .optionalFieldOf("systemTagsToAdd", List.of())
                    .forGetter(p -> List.copyOf(p.systemTagsToAdd())),
            WorldFacilityRegistry.machineEntryCodec.listOf()
                    .optionalFieldOf("requiredMachinesToAdd", List.of())
                    .forGetter(JeiNormalizationPatch::requiredMachinesToAdd),
            Codec.INT.listOf()
                    .optionalFieldOf("catalystSlotIndices", List.of())
                    .forGetter(p -> List.copyOf(p.catalystSlotIndices())),
            canonicalTagCodec.listOf()
                    .optionalFieldOf("canonicalTagsToAdd", List.of())
                    .forGetter(p -> List.copyOf(p.canonicalTagsToAdd())),
            canonicalTagCodec.listOf()
                    .optionalFieldOf("canonicalTagsToRemove", List.of())
                    .forGetter(p -> List.copyOf(p.canonicalTagsToRemove())),
            evidenceTierCodec.optionalFieldOf("evidenceTierOverride")
                    .forGetter(p -> Optional.ofNullable(p.evidenceTierOverride())),
            Codec.DOUBLE.optionalFieldOf("fidelityOverride")
                    .forGetter(p -> Optional.ofNullable(p.fidelityOverride()))
        ).apply(
            inst,
            (
                patchId,
                matchSystemIds,
                matchRecipeIdSubstring,
                systemTagsToAdd,
                requiredMachinesToAdd,
                catalystSlotIndices,
                canonicalTagsToAdd,
                canonicalTagsToRemove,
                evidenceTierOverride,
                fidelityOverride) -> new JeiNormalizationPatch(
                    patchId,
                    new LinkedHashSet<>(matchSystemIds),
                    matchRecipeIdSubstring,
                    new LinkedHashSet<>(systemTagsToAdd),
                    requiredMachinesToAdd,
                    new LinkedHashSet<>(catalystSlotIndices),
                    new LinkedHashSet<>(canonicalTagsToAdd),
                    new LinkedHashSet<>(canonicalTagsToRemove),
                    evidenceTierOverride.orElse(null),
                    fidelityOverride.orElse(null)
                )
        )
    );

    public static final Codec<ModpackGovernanceDocument> codec = RecordCodecBuilder.create(
        inst -> inst.group(
            Codec.INT.optionalFieldOf("schemaVersion", currentSchemaVersion)
                    .forGetter(ModpackGovernanceDocument::schemaVersion),
            Codec.STRING.optionalFieldOf("packId", "default").forGetter(ModpackGovernanceDocument::packId),
            Codec.STRING.optionalFieldOf("description", "").forGetter(ModpackGovernanceDocument::description),
            patchCodec.listOf().optionalFieldOf("patches", List.of()).forGetter(ModpackGovernanceDocument::patches),
            WorldFacilityRegistry.guidanceRuleCodec.listOf()
                    .optionalFieldOf("rules", List.of())
                    .forGetter(ModpackGovernanceDocument::rules)
        ).apply(inst, ModpackGovernanceDocument::new)
    );

    public ModpackGovernanceDocument {
        if (schemaVersion <= 0) {
            schemaVersion = currentSchemaVersion;
        }
        packId = packId == null || packId.isBlank() ? "default" : packId.trim();
        description = description == null ? "" : description;
        patches = patches == null ? List.of() : List.copyOf(patches);
        rules = rules == null ? List.of() : List.copyOf(rules);
    }

    public static ModpackGovernanceDocument empty() {
        return new ModpackGovernanceDocument(currentSchemaVersion, "default", "", List.of(), List.of());
    }
}
