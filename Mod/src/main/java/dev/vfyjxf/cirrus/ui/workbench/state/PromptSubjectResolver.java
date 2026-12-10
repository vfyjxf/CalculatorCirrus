package dev.vfyjxf.cirrus.ui.workbench.state;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledCycleMacro;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.InputSlot;
import dev.vfyjxf.cirrus.api.planning.human.DecisionOption;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPrompt;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.MachineRule;
import dev.vfyjxf.cirrus.api.planning.human.ModNamespaceRule;
import dev.vfyjxf.cirrus.api.planning.human.RecipeRule;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RouteForkDescriptor;
import dev.vfyjxf.cirrus.api.planning.human.RouteForkDescriptor.RouteOptionSummary;
import dev.vfyjxf.cirrus.api.planning.human.SystemRule;
import dev.vfyjxf.cirrus.api.planning.human.TagDefaultRule;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.PlanningTagKeys;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

public final class PromptSubjectResolver {

    public static final String promptMachinePrefix = "prompt:machine:";
    public static final String promptSupplyPrefix = "prompt:supply:";
    public static final String promptCatalystPrefix = "prompt:catalyst:";
    public static final String promptTagPrefix = "prompt:tag:";
    public static final String promptUnverifiedPrefix = "prompt:unverified:";
    public static final String promptTripPrefix = "prompt:trip:";

    private PromptSubjectResolver() {}

    public static List<ResolvedPrompt> resolveAll(
        List<DecisionPrompt> prompts,
        @Nullable ProductionPlan plan,
        CompiledRecipeGraph graph
    ) {
        Objects.requireNonNull(prompts, "prompts");
        Objects.requireNonNull(graph, "graph");
        List<ResolvedPrompt> resolved = new ArrayList<>(prompts.size());
        Set<String> seenSubjects = new LinkedHashSet<>();
        for (DecisionPrompt prompt : prompts) {
            if (prompt == null) {
                continue;
            }
            ResolvedPrompt item = resolve(prompt, plan, graph);
            String subjectKey = canonicalDisplaySubjectKey(item, graph);
            if (!subjectKey.isEmpty() && !seenSubjects.add(subjectKey)) {
                continue;
            }
            resolved.add(item);
        }
        return List.copyOf(resolved);
    }

    private static String canonicalDisplaySubjectKey(ResolvedPrompt item, CompiledRecipeGraph graph) {
        String pid = item.raw().promptId();
        if (pid.startsWith("cluster_") || pid.startsWith("domain:") || pid.startsWith("fork:")) {
            return pid;
        }
        if (item.primaryResource() != null) {
            return "res:" + item.primaryResource().toIdentity().canonicalKey();
        }
        if (item.primaryMachine() != null) {
            return "res:" + item.primaryMachine().contentKey()
                    .map(k -> k.toIdentity().canonicalKey())
                    .orElseGet(item.primaryMachine()::canonicalKey);
        }
        if (item.tag() != null) {
            return "tag:" + PlanningTagKeys.canonicalString(item.tag());
        }
        if (item.recipeKey() != null) {
            Optional<CompiledRecipe> rec = graph.recipeByKey(item.recipeKey());
            if (rec.isPresent() && !rec.get().outputs().isEmpty()) {
                return "res:" + rec.get().outputs().get(0).resource().toIdentity().canonicalKey();
            }
            return "rec:" + item.recipeKey().shortString();
        }
        return item.raw().promptId();
    }

    private static ResolvedPrompt resolve(
        DecisionPrompt prompt,
        @Nullable ProductionPlan plan,
        CompiledRecipeGraph graph
    ) {
        if (prompt.routeFork().isPresent()) {
            return resolveRouteFork(prompt, prompt.routeFork().get(), plan, graph);
        }
        return switch (prompt.kind()) {
            case machineAvailability -> resolveMachineFork(prompt, plan);
            case materialFamilyAnchor -> resolveTagChoice(prompt, plan, graph);
            case baseOrSupplyBoundary, reusableCatalystCheck, fieldTripConfirm -> resolveResourcePrompt(prompt, plan);
            case suspiciousJeiVerify, ruleConflictResolution -> resolveRecipePrompt(prompt, plan, graph);
            case routeComparison, sourceBoundaryChoice, facilityReadiness -> resolveRouteForkFallback(prompt, plan, graph);
        };
    }

    private static ResolvedPrompt resolveRouteFork(
        DecisionPrompt prompt,
        RouteForkDescriptor fork,
        @Nullable ProductionPlan plan,
        CompiledRecipeGraph graph
    ) {
        StackKey primaryRes = fork.divergenceResource();
        CompiledRecipeKey primaryRecipe = fork.options().isEmpty() ? null : fork.options().get(0).divergenceRecipe();
        Namespace primarySystem = fork.options().isEmpty() ? null : fork.options().get(0).systemId();
        MachineEntry singleMachine = null;
        if (!fork.options().isEmpty() && fork.options().get(0).unownedFacilityItems().size() == 1) {
            singleMachine = MachineEntry.fromKey(fork.options().get(0).unownedFacilityItems().get(0));
        }
        Set<String> anchors = plan == null ? Set.of() : anchoredByRouteFork(plan, graph, fork);
        return new ResolvedPrompt(
            prompt,
            primaryRes,
            singleMachine,
            null,
            primaryRecipe,
            primarySystem,
            anchors,
            resolveOptions(prompt, false)
        );
    }

    private static ResolvedPrompt resolveRouteForkFallback(
        DecisionPrompt prompt,
        @Nullable ProductionPlan plan,
        CompiledRecipeGraph graph
    ) {
        CompiledRecipeKey recipeKey = recipeFromRules(prompt);
        StackKey resource = resourceFromRules(prompt);
        if (resource == null && recipeKey != null) {
            Optional<CompiledRecipe> rec = graph.recipeByKey(recipeKey);
            if (rec.isPresent() && !rec.get().outputs().isEmpty()) {
                resource = rec.get().outputs().get(0).resource();
            }
        }
        Namespace sysId = recipeKey != null ? recipeKey.systemId() : systemFromRules(prompt);
        Set<String> anchors = new LinkedHashSet<>();
        if (plan != null) {
            if (recipeKey != null) {
                anchors.addAll(anchoredByRecipe(plan, graph, recipeKey));
            }
            if (resource != null) {
                anchors.addAll(anchoredByResource(plan, resource));
            }
            anchors.addAll(anchoredByAllOptionRules(prompt, plan));
        }
        return new ResolvedPrompt(prompt, resource, null, null, recipeKey, sysId, Set.copyOf(anchors), resolveOptions(prompt, false));
    }

    private static Set<String> anchoredByRouteFork(
        ProductionPlan plan,
        CompiledRecipeGraph graph,
        RouteForkDescriptor fork
    ) {
        Set<String> anchors = new LinkedHashSet<>();
        StackKey divRes = fork.divergenceResource();
        Set<CompiledRecipeKey> forkRecipes = new LinkedHashSet<>();
        Set<StackKey> facilityItems = new LinkedHashSet<>();
        for (RouteOptionSummary opt : fork.options()) {
            forkRecipes.add(opt.divergenceRecipe());
            facilityItems.addAll(opt.unownedFacilityItems());
        }
        for (PlanStep step : plan.steps()) {
            if (step instanceof CraftStep craft) {
                if (forkRecipes.contains(craft.recipeKey()) || recipeProduces(graph, craft.recipeKey(), divRes)) {
                    anchors.add(step.stepId());
                }
            } else if (step instanceof ConvertStep convert) {
                if (forkRecipes.contains(convert.conversionRecipeKey())
                        || recipeProduces(graph, convert.conversionRecipeKey(), divRes)) {
                    anchors.add(step.stepId());
                }
            } else if (step instanceof AcquireStep acquire && acquire.resource().sameIdentity(divRes)) {
                anchors.add(step.stepId());
            } else if (step instanceof LinePullStep pull && pull.resource().sameIdentity(divRes)) {
                anchors.add(step.stepId());
            } else if (step instanceof ProvisionMachineStep prov) {
                Optional<StackKey> mKey = prov.machine().contentKey();
                if (mKey.isPresent() && facilityItems.contains(mKey.get())) {
                    anchors.add(step.stepId());
                }
            }
        }
        return anchors;
    }

    private static boolean recipeProduces(
        CompiledRecipeGraph graph,
        CompiledRecipeKey recipeKey,
        StackKey resource
    ) {
        Optional<CompiledRecipe> rec = graph.recipeByKey(recipeKey);
        if (rec.isEmpty()) {
            return false;
        }
        for (var out : rec.get().outputs()) {
            if (out.resource().sameIdentity(resource)) {
                return true;
            }
        }
        return false;
    }

    private static ResolvedPrompt resolveMachineFork(DecisionPrompt prompt, @Nullable ProductionPlan plan) {
        MachineEntry machine = machineFromRules(prompt);
        if (machine == null) {
            String raw = suffix(prompt.promptId(), promptMachinePrefix);
            machine = parseMachineFallback(raw);
        }
        Set<String> anchors = new LinkedHashSet<>();
        if (plan != null) {
            if (machine != null) {
                anchors.addAll(anchoredByMachine(plan, machine));
            }
            anchors.addAll(anchoredByAllOptionRules(prompt, plan));
        }
        return new ResolvedPrompt(prompt, null, machine, null, null, null, Set.copyOf(anchors), resolveOptions(prompt, false));
    }

    private static ResolvedPrompt resolveTagChoice(
        DecisionPrompt prompt,
        @Nullable ProductionPlan plan,
        CompiledRecipeGraph graph
    ) {
        TagKey<?> tag = tagFromRules(prompt);
        if (tag == null) {
            String raw = suffix(prompt.promptId(), promptTagPrefix);
            if (raw != null && !raw.isEmpty()) {
                tag = PlanningTagKeys.parseCanonical(raw).orElse(null);
            }
        }
        Set<String> anchors = tag == null || plan == null ? Set.of() : anchoredByTag(plan, graph, tag);
        return new ResolvedPrompt(prompt, null, null, tag, null, null, anchors, resolveOptions(prompt, true));
    }

    private static ResolvedPrompt resolveResourcePrompt(DecisionPrompt prompt, @Nullable ProductionPlan plan) {
        StackKey resource = resourceFromRules(prompt);
        if (resource == null) {
            String raw = suffix(prompt.promptId(), promptSupplyPrefix);
            if (raw == null || raw.isEmpty()) raw = suffix(prompt.promptId(), promptCatalystPrefix);
            if (raw == null || raw.isEmpty()) raw = suffix(prompt.promptId(), promptTripPrefix);
            resource = parseResourceFallback(raw);
        }
        Set<String> anchors = new LinkedHashSet<>();
        if (plan != null) {
            if (resource != null) {
                anchors.addAll(anchoredByResource(plan, resource));
            }
            anchors.addAll(anchoredByAllOptionRules(prompt, plan));
        }
        return new ResolvedPrompt(prompt, resource, null, null, null, null, Set.copyOf(anchors), resolveOptions(prompt, false));
    }

    private static ResolvedPrompt resolveRecipePrompt(
        DecisionPrompt prompt,
        @Nullable ProductionPlan plan,
        CompiledRecipeGraph graph
    ) {
        CompiledRecipeKey recipeKey = recipeFromRules(prompt);
        if (recipeKey == null) {
            recipeKey = parseRecipeSuffix(suffix(prompt.promptId(), promptUnverifiedPrefix));
        }
        Namespace systemId = recipeKey != null ? recipeKey.systemId() : systemFromRules(prompt);
        Set<String> anchors = recipeKey == null || plan == null ? Set.of() : anchoredByRecipe(plan, graph, recipeKey);
        return new ResolvedPrompt(
            prompt,
            null,
            null,
            null,
            recipeKey,
            systemId,
            anchors,
            resolveOptions(prompt, false)
        );
    }

    private static List<ResolvedPromptOption> resolveOptions(DecisionPrompt prompt, boolean tagChoice) {
        List<ResolvedPromptOption> options = new ArrayList<>(prompt.options().size());
        for (DecisionOption option : prompt.options()) {
            StackKey variant = null;
            MachineEntry machine = null;
            for (GuidanceRule rule : option.compiledRules()) {
                if (tagChoice && rule instanceof TagDefaultRule tagDefault) {
                    variant = tagDefault.preferredMember();
                }
                if (rule instanceof MachineRule machineRule) {
                    machine = machineRule.machine();
                }
            }
            if (machine == null
                    && option.followUp().isPresent()
                    && option.followUp().get() instanceof DeclareOwnedMachineFeedback declare) {
                machine = declare.machine();
            }
            options.add(
                new ResolvedPromptOption(
                    option,
                    variant,
                    machine,
                    option.estimatedDelta(),
                    option.followUp().isPresent()
                )
            );
        }
        return List.copyOf(options);
    }

    private static Set<String> anchoredByMachine(ProductionPlan plan, MachineEntry machine) {
        Set<String> anchors = new LinkedHashSet<>();
        for (PlanStep step : plan.steps()) {
            if (step instanceof ProvisionMachineStep provision && provision.machine().equals(machine)) {
                anchors.add(step.stepId());
            } else if (step instanceof CraftStep craft && craft.chosenMachine().map(machine::equals).orElse(false)) {
                anchors.add(step.stepId());
            } else if (step instanceof SetupLineStep setup && setup.primaryMachine().equals(machine)) {
                anchors.add(step.stepId());
            }
        }
        return anchors;
    }

    private static Set<String> anchoredByTag(ProductionPlan plan, CompiledRecipeGraph graph, TagKey<?> tag) {
        Set<String> anchors = new LinkedHashSet<>();
        for (PlanStep step : plan.steps()) {
            if (!(step instanceof CraftStep craft)) {
                continue;
            }
            if (recipeUsesTag(graph, craft.recipeKey(), tag)) {
                anchors.add(step.stepId());
                break;
            }
        }
        if (anchors.isEmpty()) {
            for (PlanStep step : plan.steps()) {
                if (step instanceof CycleLoopStep loop) {
                    for (CraftStep craft : loop.singleIterationTemplate()) {
                        if (recipeUsesTag(graph, craft.recipeKey(), tag)) {
                            anchors.add(step.stepId());
                            break;
                        }
                    }
                    if (!anchors.isEmpty()) {
                        break;
                    }
                }
            }
        }
        return anchors;
    }

    private static Set<String> anchoredByAllOptionRules(DecisionPrompt prompt, ProductionPlan plan) {
        Set<String> anchors = new LinkedHashSet<>();
        Set<String> modNamespaces = new LinkedHashSet<>();
        for (DecisionOption option : prompt.options()) {
            for (GuidanceRule rule : option.compiledRules()) {
                if (rule instanceof ResourceRule rr) {
                    anchors.addAll(anchoredByResource(plan, rr.resource()));
                } else if (rule instanceof MachineRule mr) {
                    anchors.addAll(anchoredByMachine(plan, mr.machine()));
                } else if (rule instanceof ModNamespaceRule mnr) {
                    modNamespaces.add(mnr.modNamespace());
                }
            }
        }
        if (!modNamespaces.isEmpty()) {
            for (PlanStep step : plan.steps()) {
                if (step instanceof ProvisionMachineStep prov) {
                    prov.machine().contentKey().ifPresent(k -> {
                        String id = k.displayId();
                        int colon = id.indexOf(':');
                        String ns = colon > 0 ? id.substring(0, colon) : "minecraft";
                        if (modNamespaces.contains(ns)) {
                            anchors.add(step.stepId());
                        }
                    });
                } else if (step instanceof CraftStep craft) {
                    craft.chosenMachine().flatMap(MachineEntry::contentKey).ifPresent(k -> {
                        String id = k.displayId();
                        int colon = id.indexOf(':');
                        String ns = colon > 0 ? id.substring(0, colon) : "minecraft";
                        if (modNamespaces.contains(ns)) {
                            anchors.add(step.stepId());
                        }
                    });
                }
            }
        }
        return anchors;
    }

    private static Set<String> anchoredByResource(ProductionPlan plan, StackKey resource) {
        Set<String> anchors = new LinkedHashSet<>();
        for (PlanStep step : plan.steps()) {
            if (step instanceof AcquireStep acquire && acquire.resource().equals(resource)) {
                anchors.add(step.stepId());
            } else if (step instanceof LinePullStep pull && pull.resource().equals(resource)) {
                anchors.add(step.stepId());
            }
        }
        return anchors;
    }

    private static Set<String> anchoredByRecipe(
        ProductionPlan plan,
        CompiledRecipeGraph graph,
        CompiledRecipeKey recipeKey
    ) {
        Set<String> anchors = new LinkedHashSet<>();
        for (PlanStep step : plan.steps()) {
            if (step instanceof CraftStep craft && craft.recipeKey().equals(recipeKey)) {
                anchors.add(step.stepId());
            } else if (step instanceof ConvertStep convert && convert.conversionRecipeKey().equals(recipeKey)) {
                anchors.add(step.stepId());
            } else if (step instanceof CycleLoopStep loop && loopContains(graph, loop, recipeKey)) {
                anchors.add(step.stepId());
            }
        }
        return anchors;
    }

    private static boolean loopContains(CompiledRecipeGraph graph, CycleLoopStep loop, CompiledRecipeKey recipeKey) {
        for (CraftStep craft : loop.singleIterationTemplate()) {
            if (craft.recipeKey().equals(recipeKey)) {
                return true;
            }
        }
        Optional<CompiledCycleMacro> macro = graph.cycleMacroByKey(loop.macroKey());
        if (macro.isPresent()) {
            for (CompiledRecipe recipe : macro.get().innerRecipes()) {
                if (recipe.key().equals(recipeKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean recipeUsesTag(CompiledRecipeGraph graph, CompiledRecipeKey recipeKey, TagKey<?> tag) {
        Optional<CompiledRecipe> recipe = graph.recipeByKey(recipeKey);
        if (recipe.isEmpty()) {
            return false;
        }
        for (InputSlot slot : recipe.get().inputs()) {
            if (slot.tagKey().map(tag::equals).orElse(false)) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable MachineEntry machineFromRules(DecisionPrompt prompt) {
        for (DecisionOption option : prompt.options()) {
            for (GuidanceRule rule : option.compiledRules()) {
                if (rule instanceof MachineRule machineRule) {
                    return machineRule.machine();
                }
            }
            if (option.followUp().isPresent()
                    && option.followUp().get() instanceof DeclareOwnedMachineFeedback declare) {
                return declare.machine();
            }
        }
        return null;
    }

    private static @Nullable TagKey<?> tagFromRules(DecisionPrompt prompt) {
        for (DecisionOption option : prompt.options()) {
            for (GuidanceRule rule : option.compiledRules()) {
                if (rule instanceof TagDefaultRule tagDefault) {
                    return tagDefault.tag();
                }
            }
        }
        return null;
    }

    private static @Nullable StackKey resourceFromRules(DecisionPrompt prompt) {
        for (DecisionOption option : prompt.options()) {
            for (GuidanceRule rule : option.compiledRules()) {
                if (rule instanceof ResourceRule resourceRule) {
                    return resourceRule.resource();
                }
            }
        }
        return null;
    }

    private static @Nullable CompiledRecipeKey recipeFromRules(DecisionPrompt prompt) {
        for (DecisionOption option : prompt.options()) {
            for (GuidanceRule rule : option.compiledRules()) {
                if (rule instanceof RecipeRule recipeRule) {
                    return recipeRule.recipeKey();
                }
            }
        }
        return null;
    }

    private static @Nullable Namespace systemFromRules(DecisionPrompt prompt) {
        for (DecisionOption option : prompt.options()) {
            for (GuidanceRule rule : option.compiledRules()) {
                if (rule instanceof SystemRule systemRule) {
                    return systemRule.systemId();
                }
            }
        }
        return null;
    }

    private static @Nullable String suffix(String promptId, String prefix) {
        return promptId.startsWith(prefix) ? promptId.substring(prefix.length()) : null;
    }

    private static @Nullable MachineEntry parseMachineFallback(@Nullable String raw) {
        StackKey key = parseResourceFallback(raw);
        return key == null ? null : MachineEntry.fromKey(key);
    }

    private static @Nullable StackKey parseResourceFallback(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String contentTypeId = "minecraft:item";
        String rest = raw;
        if (raw.charAt(0) == '[') {
            int close = raw.indexOf(']');
            if (close <= 1) {
                return null;
            }
            contentTypeId = raw.substring(1, close);
            rest = raw.substring(close + 1);
        }
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            rest = rest.substring(0, hash);
        }
        ResourceLocation loc = ResourceLocation.tryParse(rest);
        if (loc == null) {
            return null;
        }
        if ("minecraft:fluid".equals(contentTypeId)) {
            return BuiltInRegistries.FLUID.getOptional(loc).map(StackKey::ofFluid).orElse(null);
        }
        return BuiltInRegistries.ITEM.getOptional(loc).map(StackKey::ofItem).orElse(null);
    }

    static @Nullable CompiledRecipeKey parseRecipeSuffix(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        int separator = raw.indexOf("::");
        if (separator <= 0) {
            return null;
        }
        Namespace systemId;
        try {
            systemId = Namespace.parse(raw.substring(0, separator));
        } catch (RuntimeException malformed) {
            return null;
        }
        String tail = raw.substring(separator + 2);
        if (tail.startsWith("#")) {
            try {
                long hash = Long.parseUnsignedLong(tail.substring(1), 16);
                return new CompiledRecipeKey(systemId, Optional.empty(), hash);
            } catch (NumberFormatException malformed) {
                return null;
            }
        }
        ResourceLocation explicitId = ResourceLocation.tryParse(tail);
        if (explicitId == null) {
            return null;
        }
        return new CompiledRecipeKey(systemId, Optional.of(explicitId), 0L);
    }
}
