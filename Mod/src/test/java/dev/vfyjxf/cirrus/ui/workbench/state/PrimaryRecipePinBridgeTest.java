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
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultRecipeGraphCompiler;
import dev.vfyjxf.cirrus.planning.core.graph.DefaultSystemAdmissionPolicy;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.resources.ResourceLocation;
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
            Map.of()
        );
        RawRecipeRecord r2 = new RawRecipeRecord(
            Namespace.parse("minecraft:crafting"),
            "vanilla",
            Optional.of(ResourceLocation.parse("test:shard_star")),
            List.of(OfflineContentTypes.machine("minecraft:crafting_table")),
            List.of(new RawIngredientSlot(Optional.empty(), List.of(ingB), 1L, SlotMatchMode.identity)),
            List.of(new RawOutputSlot(target, 1L)),
            Map.of()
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
    void respectsCompetingHardPinOnSameOutput() {
        ComponentStackKey target = OfflineContentTypes.item("allthetweaks:atm_star");
        CompiledRecipeGraph graph = buildTwoRecipeGraph(
            target,
            OfflineContentTypes.item("test:core_a"),
            OfflineContentTypes.item("test:shard_b")
        );
        CompiledRecipeKey mainKey = recipeById(graph, target, "test:main_star");
        CompiledRecipeKey shardKey = recipeById(graph, target, "test:shard_star");
        RecipeRule userPinOther = new RecipeRule("pin-shard", GuidanceScope.session, RuleStrength.hardPin, shardKey);

        List<GuidanceRule> rules = PlanningRuntimeBridge.withPrimaryRecipePin(
            graph,
            mainKey,
            List.of(new TargetDemand(target, 1L)),
            List.of(userPinOther),
            List.of()
        );

        assertEquals(1, rules.size(), "User's explicit hardPin on a competing recipe for the same output wins");
        assertEquals(shardKey, ((RecipeRule) rules.get(0)).recipeKey());
    }
}
