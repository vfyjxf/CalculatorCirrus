package dev.vfyjxf.cirrus.planning.governance;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.ModNamespaceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.human.SystemRule;
import dev.vfyjxf.cirrus.api.planning.tag.CanonicalRecipeTag;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystemTags;
import dev.vfyjxf.cirrus.planning.core.human.LayeredHumanGuidanceStore;
import dev.vfyjxf.cirrus.planning.normalize.JeiNormalizationPatch;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModpackGovernanceTest {

    @Test
    void codecRoundTripsPatchesAndRules() {
        JeiNormalizationPatch patch = new JeiNormalizationPatch(
            "pack:display_quests",
            Set.of(Namespace.of("jei", "category/ftbquests/quest")),
            "",
            Set.of(RecipeSystemTags.displayOnly),
            List.of(),
            Set.of(0),
            Set.of(CanonicalRecipeTag.junkOrDuplicate),
            Set.of(CanonicalRecipeTag.suspiciousJei),
            null,
            0.95
        );
        GuidanceRule sysRule = new SystemRule(
            "pack:ban_villagers",
            GuidanceScope.modpackDefault,
            RuleStrength.hardBan,
            Namespace.of("jei", "category/easy_villagers/trading"),
            false
        );
        GuidanceRule modRule = new ModNamespaceRule(
            "pack:avoid_chipped",
            GuidanceScope.modpackDefault,
            RuleStrength.softPenalize,
            "chipped"
        );
        ModpackGovernanceDocument doc = new ModpackGovernanceDocument(
            1,
            "atm_test",
            "Test export",
            List.of(patch),
            List.of(sysRule, modRule)
        );

        JsonElement encoded = ModpackGovernanceDocument.codec.encodeStart(JsonOps.INSTANCE, doc).getOrThrow();
        ModpackGovernanceDocument decoded = ModpackGovernanceDocument.codec.parse(JsonOps.INSTANCE, encoded).getOrThrow();

        assertEquals(doc.schemaVersion(), decoded.schemaVersion());
        assertEquals("atm_test", decoded.packId());
        assertEquals(1, decoded.patches().size());
        assertEquals("pack:display_quests", decoded.patches().getFirst().patchId());
        assertTrue(decoded.patches().getFirst().systemTagsToAdd().contains(RecipeSystemTags.displayOnly));
        assertTrue(decoded.patches().getFirst().canonicalTagsToAdd().contains(CanonicalRecipeTag.junkOrDuplicate));
        assertTrue(decoded.patches().getFirst().catalystSlotIndices().contains(0));
        assertEquals(2, decoded.rules().size());
    }

    @Test
    void registryLoadsBuiltinExportsConfigAndDatapackAndReloads(@TempDir Path tempDir) throws Exception {
        Path configPath = tempDir.resolve("modpack_governance.json");
        Path exportsDir = tempDir.resolve("exports");
        ModpackGovernanceRegistry registry = new ModpackGovernanceRegistry(configPath, exportsDir, true);

        // Builtin minimal display patches load automatically
        assertFalse(registry.activePatches().isEmpty());
        assertTrue(
            registry.activePatches().stream().anyMatch(p -> "cirrus:display/ftbquests".equals(p.patchId()))
        );

        // Author adds a draft patch and a modpackDefault rule
        LayeredHumanGuidanceStore store = new LayeredHumanGuidanceStore();
        store.putRule(
            new SystemRule(
                "pack:ban_custom_display",
                GuidanceScope.modpackDefault,
                RuleStrength.hardBan,
                Namespace.of("jei", "category/custom/display"),
                false
            )
        );
        registry.putDraftPatch(
            new JeiNormalizationPatch(
                "pack:custom_display",
                Set.of(Namespace.of("jei", "category/custom/display")),
                "",
                Set.of(RecipeSystemTags.displayOnly),
                List.of(),
                Set.of(),
                Set.of(CanonicalRecipeTag.junkOrDuplicate),
                Set.of(),
                null,
                null
            )
        );

        var exported = registry.exportToConfig(store, "My Pack!", false);
        assertTrue(Files.isRegularFile(exported.path()));
        assertEquals(1, exported.patchCount());
        assertEquals(1, exported.ruleCount());

        var datapackExport = registry.exportAsDatapack(store, "My Pack!", false);
        assertTrue(Files.isRegularFile(datapackExport.path().resolve("pack.mcmeta")));
        assertTrue(
            Files.isRegularFile(
                datapackExport.path().resolve("data/my_pack_/cirrus/governance/default.json")
            )
        );

        // Fresh registry reading the exported config restores both patch and modpackDefault rule
        ModpackGovernanceRegistry fresh = new ModpackGovernanceRegistry(configPath, exportsDir, true);
        LayeredHumanGuidanceStore freshStore = new LayeredHumanGuidanceStore();
        var reloaded = fresh.reload(freshStore);
        assertTrue(reloaded.patchCount() >= 2);
        assertEquals(1, reloaded.ruleCount());
        assertEquals(1, freshStore.rulesInScope(GuidanceScope.modpackDefault).size());
        assertTrue(fresh.activePatches().stream().anyMatch(p -> "pack:custom_display".equals(p.patchId())));
    }
}
