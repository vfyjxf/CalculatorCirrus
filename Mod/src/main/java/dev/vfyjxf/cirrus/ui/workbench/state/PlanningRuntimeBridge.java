package dev.vfyjxf.cirrus.ui.workbench.state;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.OutputSlot;
import dev.vfyjxf.cirrus.api.planning.human.CycleBreakRule;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceStore;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.planning.bridge.CirrusPlanningRuntime;
import dev.vfyjxf.cirrus.planning.bridge.PlanningContextFactory;
import dev.vfyjxf.cirrus.planning.bridge.WorldFacilityRegistry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;

final class PlanningRuntimeBridge {

    static final String primaryTargetPinPrefix = "cirrus.primary_target_recipe.";

    private PlanningRuntimeBridge() {}

    static PlannerWorkbenchController create(
        SessionTabState state,
        CirrusPlanningRuntime runtime,
        @Nullable Player player,
        Executor executor
    ) {
        Objects.requireNonNull(runtime, "runtime");
        Objects.requireNonNull(executor, "executor");
        PlanningBackend backend = request -> runtime.currentService()
                .orElseThrow(() -> new IllegalStateException("Planner graph is not published")).openSession(request);
        PlanningRequestSource source = spec -> createRequest(runtime, spec, player);
        PlannerWorkbenchController controller = new PlannerWorkbenchController(state, backend, source, executor);
        controller.bindWorldRuleGate(new RuntimeWorldRuleGate(runtime));
        controller.bindRuntimeVersionSupplier(runtime::publishedVersion);
        controller.onGraphVersionChanged(runtime.publishedVersion());
        return controller;
    }

    static PlanningRequest createRequest(
        CirrusPlanningRuntime runtime,
        PlanningRequestSpec spec,
        @Nullable Player player
    ) {
        PlanningContextFactory factory = runtime.contextFactory()
                .orElseThrow(() -> new IllegalStateException("Planner graph is not published"));
        WorldFacilityRegistry registry = WorldFacilityRegistry.installed().orElse(null);
        CompiledRecipeGraph graph = runtime.currentGraph().orElse(null);
        CompiledRecipeKey primaryKey = resolvePrimaryRecipeKey(runtime, graph, spec.primaryRecipe());
        List<GuidanceRule> effectiveSessionRules = withPrimaryRecipePin(
            graph,
            primaryKey,
            spec.targets(),
            spec.sessionRules(),
            runtime.guidanceStore().snapshotMergedView(List.of(), List.of()).allRules()
        );
        PlanningContext context = factory.createContext(
            player,
            registry,
            runtime.guidanceStore(),
            spec.reserved(),
            spec.progression(),
            effectiveSessionRules,
            List.of()
        );
        if (!spec.useLiveStock()) {
            context = context.withInventory(InventorySnapshot.empty);
        } else {
            InventorySnapshot filteredInventory = PlanningContextFactory
                    .excludeTargetStock(context.inventory(), spec.targets());
            if (filteredInventory != context.inventory()) {
                context = context.withInventory(filteredInventory);
            }
        }
        return new PlanningRequest(spec.targets(), context, spec.profile(), spec.budget());
    }

    static @Nullable CompiledRecipeKey resolvePrimaryRecipeKey(
        CirrusPlanningRuntime runtime,
        @Nullable CompiledRecipeGraph graph,
        @Nullable RecipeEntry<?> primaryRecipe
    ) {
        if (primaryRecipe == null) {
            return null;
        }
        Optional<CompiledRecipeKey> direct = runtime.resolveRecipeKey(primaryRecipe);
        if (direct.isPresent()) {
            return direct.get();
        }
        if (graph == null) {
            return null;
        }
        ResourceLocation recipeId;
        try {
            recipeId = primaryRecipe.id();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
        if (recipeId == null) {
            return null;
        }
        for (ComponentStackKey res : graph.allProducibleResources()) {
            for (CompiledRecipe recipe : graph.producersOf(res)) {
                if (recipe.key().explicitRecipeId().filter(recipeId::equals).isPresent()) {
                    return recipe.key();
                }
            }
        }
        return null;
    }

    static List<GuidanceRule> withPrimaryRecipePin(
        @Nullable CompiledRecipeGraph graph,
        @Nullable CompiledRecipeKey primaryKey,
        List<TargetDemand> targets,
        List<GuidanceRule> sessionRules,
        List<GuidanceRule> persistedRules
    ) {
        if (primaryKey == null) {
            return sessionRules;
        }
        Set<ComponentStackKey> targetResources = new HashSet<>();
        for (TargetDemand td : targets) {
            targetResources.add(td.resource());
        }
        Set<ComponentStackKey> primaryOutputs = new HashSet<>();
        if (graph != null) {
            Optional<CompiledRecipe> primaryCompiled = graph.recipeByKey(primaryKey);
            if (primaryCompiled.isPresent()) {
                for (OutputSlot out : primaryCompiled.get().outputs()) {
                    primaryOutputs.add(out.resource());
                }
            }
        }
        List<GuidanceRule> allExisting = new ArrayList<>(sessionRules.size() + persistedRules.size());
        allExisting.addAll(persistedRules);
        allExisting.addAll(sessionRules);
        for (GuidanceRule rule : allExisting) {
            if (rule instanceof RecipeRule rr) {
                if (rr.recipeKey().equals(primaryKey)
                        && (rr.strength() == RuleStrength.hardBan || rr.strength() == RuleStrength.hardPin)) {
                    return sessionRules;
                }
            } else
                if (rule instanceof CycleBreakRule cbr
                        && cbr.strength() == RuleStrength.hardBan
                        && cbr.bannedSourceRecipe().equals(primaryKey)
                        && targetResources.contains(cbr.targetResource())) {
                            return sessionRules;
                        }
        }
        List<GuidanceRule> merged = new ArrayList<>(sessionRules.size() + 1);
        for (GuidanceRule rule : sessionRules) {
            if (isCompetingSessionHardPin(graph, primaryKey, primaryOutputs, rule)) {
                continue;
            }
            merged.add(rule);
        }
        merged.add(
            new RecipeRule(
                primaryTargetPinPrefix + primaryKey.shortString(),
                GuidanceScope.session,
                RuleStrength.hardPin,
                primaryKey
            )
        );
        return List.copyOf(merged);
    }

    private static boolean isCompetingSessionHardPin(
        @Nullable CompiledRecipeGraph graph,
        CompiledRecipeKey primaryKey,
        Set<ComponentStackKey> primaryOutputs,
        GuidanceRule rule
    ) {
        if (!(rule instanceof RecipeRule rr)
                || rr.scope() != GuidanceScope.session
                || rr.strength() != RuleStrength.hardPin
                || rr.recipeKey().equals(primaryKey)
                || graph == null
                || primaryOutputs.isEmpty()) {
            return false;
        }
        Optional<CompiledRecipe> other = graph.recipeByKey(rr.recipeKey());
        if (other.isEmpty()) {
            return false;
        }
        for (OutputSlot out : other.get().outputs()) {
            if (primaryOutputs.contains(out.resource())) {
                return true;
            }
        }
        return false;
    }

    static InventorySnapshot excludeTargetStock(InventorySnapshot inventory, List<TargetDemand> targets) {
        return PlanningContextFactory.excludeTargetStock(inventory, targets);
    }

    private static final class RuntimeWorldRuleGate implements WorldRuleGate {

        private final CirrusPlanningRuntime runtime;

        private RuntimeWorldRuleGate(CirrusPlanningRuntime runtime) {
            this.runtime = runtime;
        }

        @Override
        public boolean available() {
            return WorldFacilityRegistry.installed().isPresent();
        }

        @Override
        public void putRule(GuidanceRule rule) {
            GuidanceRule scoped = GuidanceRuleScopes.withScope(rule, GuidanceScope.worldSave);
            HumanGuidanceStore store = runtime.guidanceStore();
            store.putRule(scoped);
            WorldFacilityRegistry.installed().ifPresent(registry -> registry.putWorldSaveRule(scoped));
        }

        @Override
        public void removeRule(String ruleId) {
            runtime.guidanceStore().removeRule(ruleId);
            WorldFacilityRegistry.installed().ifPresent(registry -> registry.removeWorldSaveRule(ruleId));
        }

        @Override
        public void declareOwnedMachine(DeclareOwnedMachineFeedback feedback) {
            WorldFacilityRegistry.installed().ifPresent(registry -> registry.declareOwnedMachine(feedback));
        }
    }
}
