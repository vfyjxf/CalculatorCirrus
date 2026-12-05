package dev.vfyjxf.cirrus.ui.workbench.state;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RawIngredientSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawOutputSlot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeCatalogSnapshot;
import dev.vfyjxf.cirrus.api.planning.graph.RawRecipeRecord;
import dev.vfyjxf.cirrus.api.planning.human.CycleBreakRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.bridge.ExecutionPlanBridge;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultRecipeGraphCompiler;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for {@link PlanningRuntimeBridge#withPrimaryRecipePin} ensuring the user's
 * explicitly chosen recipe is hard-pinned into session guidance unless the user explicitly banned
 * it or pinned a competing recipe for the same output.
 */
class PrimaryRecipePinBridgeTest {

    private static CompiledRecipeGraph buildTwoRecipeGraph(
        ComponentStackKey target,
        ComponentStackKey ingA,
        ComponentStackKey ingB
    ) {
        RawRecipeRecord r1 = new RawRecipeRecord(
            Namespace.parse("minecraft:crafting"),
            "vanilla",
            Optional.of(ResourceLocation.parse("test:main_star")),
            List.of(OfflineContentTypes.machine("minecraft:crafting_table")),
            List.of(new RawIngredientSlot(Optional.empty(), List.of(ingA), 1L, SlotMatchMode.identity)),
            List.of(new RawOutputSlot(target, 1L)),
            Map.of(),
            1L
        );
        RawRecipeRecord r2 = new RawRecipeRecord(
            Namespace.parse("minecraft:crafting"),
            "vanilla",
            Optional.of(ResourceLocation.parse("test:shard_star")),
            List.of(OfflineContentTypes.machine("minecraft:crafting_table")),
            List.of(new RawIngredientSlot(Optional.empty(), List.of(ingB), 1L, SlotMatchMode.identity)),
            List.of(new RawOutputSlot(target, 1L)),
            Map.of(),
            2L
        );
        return new DefaultRecipeGraphCompiler().compile(
            new RawRecipeCatalogSnapshot(1L, List.of(r1, r2)),
            DefaultSystemAdmissionPolicy.defaults()
        );
    }

    private static CompiledRecipeKey recipeById(CompiledRecipeGraph graph, ComponentStackKey output, String id) {
        return graph.producersOf(output).stream()
                .map(CompiledRecipe::key)
                .filter(k -> k.explicitRecipeId().map(ResourceLocation::toString).map(id::equals).orElse(false))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void injectsHardPinForPrimaryRecipeWhenNoConflictExists() {
        ComponentStackKey target = OfflineContentTypes.item("allthetweaks:atm_star");
        CompiledRecipeGraph graph = buildTwoRecipeGraph(
            target,
            OfflineContentTypes.item("test:core_a"),
            OfflineContentTypes.item("test:shard_b")
        );
        CompiledRecipeKey mainKey = recipeById(graph, target, "test:main_star");

        List<GuidanceRule> rules = PlanningRuntimeBridge.withPrimaryRecipePin(
            graph,
            mainKey,
            List.of(new TargetDemand(target, 1L)),
            List.of(),
            List.of()
        );

        assertEquals(1, rules.size());
        assertTrue(rules.get(0) instanceof RecipeRule);
        RecipeRule pin = (RecipeRule) rules.get(0);
        assertEquals(RuleStrength.hardPin, pin.strength());
        assertEquals(GuidanceScope.session, pin.scope());
        assertEquals(mainKey, pin.recipeKey());
    }

    @Test
    void respectsExplicitHardBanInPersistedOrSessionRules() {
        ComponentStackKey target = OfflineContentTypes.item("allthetweaks:atm_star");
        CompiledRecipeGraph graph = buildTwoRecipeGraph(
            target,
            OfflineContentTypes.item("test:core_a"),
            OfflineContentTypes.item("test:shard_b")
        );
        CompiledRecipeKey mainKey = recipeById(graph, target, "test:main_star");
        RecipeRule persistedBan = new RecipeRule("ban-main", GuidanceScope.worldSave, RuleStrength.hardBan, mainKey);

        List<GuidanceRule> rules = PlanningRuntimeBridge.withPrimaryRecipePin(
            graph,
            mainKey,
            List.of(new TargetDemand(target, 1L)),
            List.of(),
            List.of(persistedBan)
        );
        assertTrue(rules.isEmpty(), "Persisted hardBan on primaryRecipe must prevent auto-pin");

        CycleBreakRule cycleBan = new CycleBreakRule(
            "ban-cycle",
            GuidanceScope.session,
            RuleStrength.hardBan,
            target,
            mainKey
        );
        List<GuidanceRule> cycleRules = PlanningRuntimeBridge.withPrimaryRecipePin(
            graph,
            mainKey,
            List.of(new TargetDemand(target, 1L)),
            List.of(cycleBan),
            List.of()
        );
        assertEquals(1, cycleRules.size());
        assertFalse(cycleRules.stream().anyMatch(r -> r instanceof RecipeRule));
    }

    @Test
    void overridesCompetingSessionHardPinOnSameOutput() {
        ComponentStackKey target = OfflineContentTypes.item("allthetweaks:atm_star");
        CompiledRecipeGraph graph = buildTwoRecipeGraph(
            target,
            OfflineContentTypes.item("test:core_a"),
            OfflineContentTypes.item("test:shard_b")
        );
        CompiledRecipeKey mainKey = recipeById(graph, target, "test:main_star");
        CompiledRecipeKey shardKey = recipeById(graph, target, "test:shard_star");
        RecipeRule oldSessionPinOther = new RecipeRule("pin-shard", GuidanceScope.session, RuleStrength.hardPin, shardKey);

        List<GuidanceRule> rules = PlanningRuntimeBridge.withPrimaryRecipePin(
            graph,
            mainKey,
            List.of(new TargetDemand(target, 1L)),
            List.of(oldSessionPinOther),
            List.of()
        );

        assertEquals(1, rules.size(), "Explicitly chosen primaryRecipe must replace competing session hardPin");
        assertEquals(mainKey, ((RecipeRule) rules.get(0)).recipeKey());
        assertEquals(RuleStrength.hardPin, ((RecipeRule) rules.get(0)).strength());
    }

    @Test
    void resolveRecipeKeySurvivesThrowingRecipeSystemAndResolvesByIdentity() {
        ComponentStackKey target = OfflineContentTypes.item("allthetweaks:atm_star");
        CompiledRecipeGraph graph = buildTwoRecipeGraph(
            target,
            OfflineContentTypes.item("test:core_a"),
            OfflineContentTypes.item("test:shard_b")
        );
        RecipeSystem<String> throwingSystem = new RecipeSystem<>() {
            @Override
            public Namespace systemId() {
                return Namespace.parse("jei:category/broken_mod/category");
            }

            @Override
            public Class<?> basicType() {
                return String.class;
            }

            @Override
            public @Nullable ResourceLocation getId(String recipe) {
                throw new IllegalStateException("broken JEI getRegistryName");
            }

            @Override
            public @Nullable String findRecipe(String uniqueId) {
                return null;
            }

            @Override
            public @Nullable String findRecipe(ResourceLocation registryName) {
                return null;
            }

            @Override
            public int hash(String recipe) {
                return System.identityHashCode(recipe);
            }

            @Override
            public boolean sameRecipe(String r1, String r2) {
                throw new IllegalStateException("broken JEI sameRecipe");
            }

            @Override
            public RichIterable<String> allRecipes() {
                return Lists.immutable.empty();
            }
        };

        RecipeEntry<String> entry1 = RecipeEntry.of(throwingSystem, "r1");
        RecipeEntry<String> entry2 = RecipeEntry.of(throwingSystem, "r2");
        RecipeEntry<String> missing = RecipeEntry.of(throwingSystem, "r3");

        Optional<CompiledRecipeKey> resolved = ExecutionPlanBridge.resolveRecipeKey(
            graph,
            entry2,
            List.of(entry1, entry2)
        );
        assertTrue(resolved.isPresent(), "Should resolve safely by identity even when getId/sameRecipe throw");
        assertEquals(Optional.empty(), ExecutionPlanBridge.resolveRecipeKey(graph, missing, List.of(entry1, entry2)));
    }
}
