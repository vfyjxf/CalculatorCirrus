package dev.vfyjxf.cirrus.internal.integration.jei;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ByproductEntry;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SlotBinding;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.bridge.CirrusPlanningRuntime;
import dev.vfyjxf.cirrus.planning.bridge.WorldFacilityRegistry;
import dev.vfyjxf.cirrus.ui.workbench.flow.StepNodeCardRenderer;
import dev.vfyjxf.cirrus.ui.workbench.layout.PreparationLedgerModel;
import dev.vfyjxf.cloudlib.api.util.Games;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.fml.loading.FMLPaths;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Persists bookmarked Cirrus production flows and checklist progress across workbench closes and game restarts.
 */
public final class CirrusPlanBookmarkStore {

    public record MaterialLine(StackKey resource, long needed) {}

    public record MachineLine(MachineEntry machine, int countToBuild) {}

    public record StepLine(
        String stepId,
        String kind,
        @Nullable StackKey output,
        long amount,
        long batches,
        @Nullable MachineEntry machine,
        boolean auto,
        double workSeconds,
        double waitSeconds,
        List<String> dependsOn,
        List<StackKey> inputs,
        List<MaterialLine> inputAmounts,
        List<MaterialLine> outputs,
        long iterations
    ) {
        public StepLine {
            amount = Math.max(1L, amount);
            batches = Math.max(1L, batches);
            iterations = Math.max(0L, iterations);
            workSeconds = Double.isFinite(workSeconds) ? Math.max(0.0, workSeconds) : 0.0;
            waitSeconds = Double.isFinite(waitSeconds) ? Math.max(0.0, waitSeconds) : 0.0;
            if (machine != null && (machine.isEmpty() || machine.contentKey().isEmpty())) {
                machine = null;
            }
            dependsOn = List.copyOf(dependsOn);
            inputAmounts = List.copyOf(inputAmounts);
            outputs = List.copyOf(outputs);
            if (output == null && !outputs.isEmpty()) {
                output = outputs.get(0).resource();
            } else if (outputs.isEmpty() && output != null) {
                outputs = List.of(new MaterialLine(output, amount));
            }
            if (inputs.isEmpty() && !inputAmounts.isEmpty()) {
                List<StackKey> derived = new ArrayList<>(inputAmounts.size());
                for (MaterialLine line : inputAmounts) {
                    derived.add(line.resource());
                }
                inputs = List.copyOf(derived);
            } else {
                inputs = List.copyOf(inputs);
            }
        }

        public StepLine(
            String stepId,
            String kind,
            @Nullable StackKey output,
            long amount,
            long batches,
            @Nullable MachineEntry machine,
            boolean auto,
            double workSeconds,
            double waitSeconds,
            List<String> dependsOn,
            List<StackKey> inputs,
            List<MaterialLine> inputAmounts
        ) {
            this(
                stepId,
                kind,
                output,
                amount,
                batches,
                machine,
                auto,
                workSeconds,
                waitSeconds,
                dependsOn,
                inputs,
                inputAmounts,
                List.of(),
                0L
            );
        }

        public StepLine(
            String stepId,
            String kind,
            @Nullable StackKey output,
            long amount,
            List<String> dependsOn,
            List<StackKey> inputs
        ) {
            this(stepId, kind, output, amount, amount, null, false, 0.0, 0.0, dependsOn, inputs, List.of(), List.of(), 0L);
        }
    }

    public record PlanBookmarkEntry(
        String id,
        StackKey primaryResource,
        long primaryAmount,
        String title,
        int totalSteps,
        int craftSteps,
        double workSeconds,
        double waitSeconds,
        List<MaterialLine> rawMaterials,
        List<StepLine> steps,
        Set<String> checkedStepIds,
        List<MachineLine> machinesToProvision,
        List<StackKey> catalysts,
        List<MaterialLine> surplusByproducts,
        List<String> automatedLines,
        List<MaterialLine> targets,
        @Nullable ProductionPlan livePlan
    ) {
        public PlanBookmarkEntry {
            rawMaterials = List.copyOf(rawMaterials);
            steps = List.copyOf(steps);
            checkedStepIds = Set.copyOf(checkedStepIds);
            machinesToProvision = machinesToProvision.stream()
                    .filter(ml -> ml.countToBuild() > 0 && !ml.machine().isEmpty() && ml.machine().contentKey().isPresent())
                    .toList();
            catalysts = List.copyOf(catalysts);
            surplusByproducts = List.copyOf(surplusByproducts);
            automatedLines = List.copyOf(automatedLines);
            targets = targets.isEmpty() ? List.of(new MaterialLine(primaryResource, Math.max(1L, primaryAmount))) : List.copyOf(targets);
        }

        public PlanBookmarkEntry(
            String id,
            StackKey primaryResource,
            long primaryAmount,
            String title,
            int totalSteps,
            int craftSteps,
            double workSeconds,
            double waitSeconds,
            List<MaterialLine> rawMaterials,
            List<StepLine> steps,
            Set<String> checkedStepIds,
            List<MachineLine> machinesToProvision,
            List<StackKey> catalysts,
            List<MaterialLine> surplusByproducts,
            List<String> automatedLines,
            @Nullable ProductionPlan livePlan
        ) {
            this(
                id,
                primaryResource,
                primaryAmount,
                title,
                totalSteps,
                craftSteps,
                workSeconds,
                waitSeconds,
                rawMaterials,
                steps,
                checkedStepIds,
                machinesToProvision,
                catalysts,
                surplusByproducts,
                automatedLines,
                List.of(),
                livePlan
            );
        }

        public PlanBookmarkEntry(
            String id,
            StackKey primaryResource,
            long primaryAmount,
            String title,
            int totalSteps,
            int craftSteps,
            double workSeconds,
            double waitSeconds,
            List<MaterialLine> rawMaterials,
            List<StepLine> steps,
            Set<String> checkedStepIds,
            @Nullable ProductionPlan livePlan
        ) {
            this(
                id,
                primaryResource,
                primaryAmount,
                title,
                totalSteps,
                craftSteps,
                workSeconds,
                waitSeconds,
                rawMaterials,
                steps,
                checkedStepIds,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                livePlan
            );
        }

        public PlanBookmarkEntry withCheckedSteps(Set<String> nextChecked) {
            return new PlanBookmarkEntry(
                id,
                primaryResource,
                primaryAmount,
                title,
                totalSteps,
                craftSteps,
                workSeconds,
                waitSeconds,
                rawMaterials,
                steps,
                nextChecked,
                machinesToProvision,
                catalysts,
                surplusByproducts,
                automatedLines,
                targets,
                livePlan
            );
        }
    }

    private static final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<String, PlanBookmarkEntry> entries = new LinkedHashMap<>();
    private static final Map<String, Set<String>> checklistProgress = new LinkedHashMap<>();
    private static volatile boolean loaded;

    private CirrusPlanBookmarkStore() {}

    public static synchronized void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        Path path = storagePath();
        if (path == null || !Files.exists(path)) {
            return;
        }
        try {
            String raw = Files.readString(path, StandardCharsets.UTF_8);
            loadFromJson(raw);
        } catch (IOException | RuntimeException ignored) {
            // Corrupt or unavailable file starts clean without crashing client startup.
        }
    }

    public static synchronized List<PlanBookmarkEntry> entries() {
        ensureLoaded();
        return List.copyOf(entries.values());
    }

    public static synchronized @Nullable PlanBookmarkEntry find(String id) {
        ensureLoaded();
        return entries.get(id);
    }

    public static synchronized boolean contains(String id) {
        ensureLoaded();
        return entries.containsKey(id);
    }

    public static synchronized PlanBookmarkEntry put(PlanBookmarkEntry entry) {
        ensureLoaded();
        entries.put(entry.id(), entry);
        if (!entry.checkedStepIds().isEmpty()) {
            checklistProgress.put(entry.id(), new TreeSet<>(entry.checkedStepIds()));
        }
        saveToDisk();
        return entry;
    }

    public static synchronized boolean remove(String id) {
        ensureLoaded();
        PlanBookmarkEntry removed = entries.remove(id);
        if (removed != null) {
            saveToDisk();
            return true;
        }
        return false;
    }

    public static synchronized Set<String> checkedSteps(String planKey) {
        ensureLoaded();
        Set<String> stored = checklistProgress.get(planKey);
        if (stored != null) {
            return Set.copyOf(stored);
        }
        PlanBookmarkEntry entry = entries.get(planKey);
        return entry == null ? Set.of() : entry.checkedStepIds();
    }

    public static synchronized void saveCheckedSteps(String planKey, Set<String> checked) {
        ensureLoaded();
        Set<String> copy = new TreeSet<>(checked);
        checklistProgress.put(planKey, copy);
        PlanBookmarkEntry existing = entries.get(planKey);
        if (existing != null) {
            entries.put(planKey, existing.withCheckedSteps(copy));
            saveToDisk();
        }
    }

    public static String planKeyOf(ProductionPlan plan) {
        return planKeyOf(plan, List.of());
    }

    /**
     * Computes a deterministic, collision-resistant flow key that distinguishes flows by targets,
     * target amounts, strategy, and exact step/recipe/machine graph structure.
     */
    public static String planKeyOf(ProductionPlan plan, List<TargetDemand> targets) {
        Objects.requireNonNull(plan, "plan");
        List<TargetDemand> safeTargets = targets == null ? List.of() : targets;
        long fingerprint = computeFlowFingerprint(plan, safeTargets);
        String prefix;
        if (!safeTargets.isEmpty()) {
            TargetDemand first = safeTargets.get(0);
            prefix = sanitizeSlug(first.resource().displayId(), 28) + "_x" + Math.max(1L, first.amount());
        } else {
            String fallback = plan.planId();
            for (int i = plan.steps().size() - 1; i >= 0; i--) {
                PlanStep step = plan.steps().get(i);
                if (step instanceof AcquireStep a) {
                    fallback = a.resource().displayId() + "_x" + Math.max(1L, a.amount());
                    break;
                }
                if (step instanceof LinePullStep lp) {
                    fallback = lp.resource().displayId() + "_x" + Math.max(1L, lp.amount());
                    break;
                }
            }
            prefix = sanitizeSlug(fallback, 32);
        }
        String hex = String.format(Locale.ROOT, "%016x", fingerprint);
        return prefix.isEmpty() ? ("flow_" + hex) : (prefix + "_" + hex);
    }

    private static long computeFlowFingerprint(ProductionPlan plan, List<TargetDemand> targets) {
        long h = 0xcbf29ce484222325L;
        h = fnvMix(h, plan.strategyLabelKey());
        h = fnvMix(h, plan.conditionalDraft() ? "draft" : "final");
        for (TargetDemand td : targets) {
            h = fnvMix(h, "T");
            h = fnvMix(h, td.resource().canonicalKey());
            h = fnvMix(h, Long.toString(Math.max(1L, td.amount())));
        }
        for (PlanStep step : plan.steps()) {
            h = fnvMix(h, "S");
            h = fnvMix(h, step.getClass().getSimpleName());
            h = fnvMix(h, step.stepId());
            for (String dep : step.dependsOnStepIds()) {
                h = fnvMix(h, dep);
            }
            if (step instanceof AcquireStep a) {
                h = fnvMix(h, a.resource().canonicalKey());
                h = fnvMix(h, Long.toString(a.amount()));
                h = fnvMix(h, a.acquisitionKind().name());
            } else if (step instanceof LinePullStep lp) {
                h = fnvMix(h, lp.lineId());
                h = fnvMix(h, lp.resource().canonicalKey());
                h = fnvMix(h, Long.toString(lp.amount()));
            } else if (step instanceof CraftStep c) {
                h = fnvMix(h, c.recipeKey().toString());
                h = fnvMix(h, Long.toString(c.batches()));
                h = fnvMix(h, c.executedByAutomation() ? "auto" : "manual");
                if (c.chosenMachine().isPresent()) {
                    h = fnvMix(h, c.chosenMachine().get().canonicalKey());
                }
                for (Map.Entry<Integer, SlotBinding> sb : c.slotBindings().entrySet()) {
                    h = fnvMix(h, Integer.toString(sb.getKey()));
                    h = fnvMix(h, sb.getValue().chosenResource().canonicalKey());
                }
            } else if (step instanceof ConvertStep cv) {
                h = fnvMix(h, cv.conversionRecipeKey().toString());
                h = fnvMix(h, Long.toString(cv.batches()));
                for (Map.Entry<Integer, SlotBinding> sb : cv.slotBindings().entrySet()) {
                    h = fnvMix(h, Integer.toString(sb.getKey()));
                    h = fnvMix(h, sb.getValue().chosenResource().canonicalKey());
                }
            } else if (step instanceof ProvisionMachineStep pm) {
                h = fnvMix(h, pm.machine().canonicalKey());
                h = fnvMix(h, Integer.toString(pm.countToBuild()));
            } else if (step instanceof SetupLineStep sl) {
                h = fnvMix(h, sl.systemId().toString());
                h = fnvMix(h, sl.primaryMachine().canonicalKey());
                h = fnvMix(h, sl.targetOutput().canonicalKey());
            } else if (step instanceof CycleLoopStep loop) {
                h = fnvMix(h, loop.macroKey().toString());
                h = fnvMix(h, Long.toString(loop.iterations()));
                for (CraftStep ts : loop.singleIterationTemplate()) {
                    h = fnvMix(h, ts.recipeKey().toString());
                    h = fnvMix(h, Long.toString(ts.batches()));
                }
            }
        }
        for (Map.Entry<StackKey, Long> acq : plan.preparation().toAcquireFromWorld().entries().entrySet()) {
            h = fnvMix(h, "A");
            h = fnvMix(h, acq.getKey().canonicalKey());
            h = fnvMix(h, Long.toString(acq.getValue()));
        }
        for (Map.Entry<MachineEntry, Integer> pm : plan.preparation().machinesToProvision().entrySet()) {
            h = fnvMix(h, "M");
            h = fnvMix(h, pm.getKey().canonicalKey());
            h = fnvMix(h, Integer.toString(pm.getValue()));
        }
        for (ByproductEntry bp : plan.surplusByproducts()) {
            h = fnvMix(h, "B");
            h = fnvMix(h, bp.resource().canonicalKey());
            h = fnvMix(h, Long.toString(bp.amount()));
        }
        return h;
    }

    private static long fnvMix(long hash, String value) {
        long h = hash;
        for (int i = 0; i < value.length(); i++) {
            h ^= value.charAt(i);
            h *= 0x100000001b3L;
        }
        h ^= 0x1fL;
        h *= 0x100000001b3L;
        return h;
    }

    private static String sanitizeSlug(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        int colon = raw.lastIndexOf(':');
        String base = colon >= 0 && colon + 1 < raw.length() ? raw.substring(colon + 1) : raw;
        String lower = base.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(Math.min(maxLen, lower.length()));
        for (int i = 0; i < lower.length() && sb.length() < maxLen; i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            } else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '_') {
                sb.append('_');
            }
        }
        while (!sb.isEmpty() && sb.charAt(sb.length() - 1) == '_') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    public static PlanBookmarkEntry fromPlan(
        ProductionPlan plan,
        @Nullable PreparationLedgerModel ledger,
        Set<String> checkedStepIds,
        String displayTitle
    ) {
        return fromPlan(plan, List.of(), null, ledger, checkedStepIds, displayTitle);
    }

    public static PlanBookmarkEntry fromPlan(
        ProductionPlan plan,
        List<TargetDemand> targets,
        @Nullable PreparationLedgerModel ledger,
        Set<String> checkedStepIds,
        String displayTitle
    ) {
        return fromPlan(plan, targets, null, ledger, checkedStepIds, displayTitle);
    }

    public static PlanBookmarkEntry fromPlan(
        ProductionPlan plan,
        List<TargetDemand> targets,
        @Nullable CompiledRecipeGraph explicitGraph,
        @Nullable PreparationLedgerModel ledger,
        Set<String> checkedStepIds,
        String displayTitle
    ) {
        Objects.requireNonNull(plan, "plan");
        List<TargetDemand> safeTargets = targets == null ? List.of() : targets;
        String id = planKeyOf(plan, safeTargets);
        CompiledRecipeGraph graph = explicitGraph;
        if (graph == null) {
            CirrusPlanningRuntime runtime = CirrusPlanningRuntime.sharedIfCreated();
            graph = runtime == null ? null : runtime.currentGraph().orElse(null);
        }

        StackKey primaryResource = null;
        long primaryAmount = 1L;
        if (!safeTargets.isEmpty()) {
            primaryResource = safeTargets.get(0).resource();
            primaryAmount = Math.max(1L, safeTargets.get(0).amount());
        } else {
            for (int i = plan.steps().size() - 1; i >= 0; i--) {
                StackKey candidate = outputResourceOf(plan.steps().get(i), graph);
                if (candidate != null) {
                    primaryResource = candidate;
                    primaryAmount = outputAmountOf(plan.steps().get(i), graph);
                    break;
                }
            }
        }
        if (primaryResource == null) {
            primaryResource = defaultPrimaryResource();
        }

        List<MaterialLine> targetLines = new ArrayList<>();
        if (!safeTargets.isEmpty()) {
            for (TargetDemand td : safeTargets) {
                targetLines.add(new MaterialLine(td.resource(), Math.max(1L, td.amount())));
            }
        } else {
            targetLines.add(new MaterialLine(primaryResource, primaryAmount));
        }

        List<MaterialLine> materials = new ArrayList<>();
        if (ledger != null && !ledger.acquireRows().isEmpty()) {
            for (PreparationLedgerModel.AcquireRow row : ledger.acquireRows()) {
                materials.add(new MaterialLine(row.resource(), Math.max(1L, row.neededAmount())));
            }
        } else {
            Map<StackKey, Long> rawTotals = new LinkedHashMap<>();
            for (Map.Entry<StackKey, Long> e : plan.preparation().toAcquireFromWorld().entries().entrySet()) {
                if (e.getValue() > 0L) {
                    rawTotals.merge(e.getKey(), e.getValue(), Long::sum);
                }
            }
            for (Map.Entry<StackKey, Long> e : plan.preparation().consumedFromInventory().entries().entrySet()) {
                if (e.getValue() > 0L) {
                    rawTotals.merge(e.getKey(), e.getValue(), Long::sum);
                }
            }
            if (rawTotals.isEmpty()) {
                for (PlanStep step : plan.steps()) {
                    if (step instanceof AcquireStep acquire) {
                        rawTotals.merge(acquire.resource(), Math.max(1L, acquire.amount()), Long::sum);
                    }
                }
            }
            for (Map.Entry<StackKey, Long> e : rawTotals.entrySet()) {
                materials.add(new MaterialLine(e.getKey(), e.getValue()));
            }
        }

        Map<String, StackKey> preferredTargets = inferPreferredTargets(plan, safeTargets, graph);
        List<StepLine> stepLines = new ArrayList<>(plan.steps().size());
        int craftSteps = 0;
        double summedWorkSec = 0.0;
        double summedWaitSec = 0.0;
        for (PlanStep step : plan.steps()) {
            if (step instanceof CraftStep || step instanceof ConvertStep || step instanceof CycleLoopStep) {
                craftSteps++;
            }
            StackKey prefTarget = preferredTargets.get(step.stepId());
            StepNodeCardRenderer.StepVisuals visuals = StepNodeCardRenderer.resolve(step, graph, prefTarget, false);
            StackKey out = step instanceof AcquireStep acquire ? acquire.resource() : visuals.primaryOutput();
            long outAmount = resolvedOutputAmount(step, visuals);
            long batches = resolvedBatches(step, visuals);
            MachineEntry machine = resolvedMachine(step, visuals);
            List<MaterialLine> inputAmounts = resolvedInputAmounts(step, visuals);
            List<StackKey> inputKeys = new ArrayList<>(inputAmounts.size());
            for (MaterialLine inLine : inputAmounts) {
                inputKeys.add(inLine.resource());
            }
            List<MaterialLine> outputAmounts = resolvedOutputAmounts(step, visuals, out, outAmount);
            long iterations = step instanceof CycleLoopStep loop ? Math.max(1L, loop.iterations()) : 0L;
            double sw = step.stepCost().humanActiveSeconds();
            double st = step.stepCost().passiveWaitSeconds();
            if (Double.isFinite(sw) && sw > 0.0) {
                summedWorkSec += sw;
            }
            if (Double.isFinite(st) && st > 0.0) {
                summedWaitSec += st;
            }
            stepLines.add(
                new StepLine(
                    step.stepId(),
                    step.getClass().getSimpleName(),
                    out,
                    outAmount,
                    batches,
                    machine,
                    visuals.auto(),
                    sw,
                    st,
                    step.dependsOnStepIds(),
                    inputKeys,
                    inputAmounts,
                    outputAmounts,
                    iterations
                )
            );
        }

        List<MachineLine> machinesToProvision = new ArrayList<>();
        for (Map.Entry<MachineEntry, Integer> e : plan.preparation().machinesToProvision().entrySet()) {
            if (e.getValue() > 0 && !e.getKey().isEmpty() && e.getKey().contentKey().isPresent()) {
                machinesToProvision.add(new MachineLine(e.getKey(), e.getValue()));
            }
        }
        List<StackKey> catalysts = new ArrayList<>(plan.preparation().catalystsRequired());
        Map<StackKey, Long> mergedByproducts = new LinkedHashMap<>();
        for (ByproductEntry byp : plan.surplusByproducts()) {
            if (byp.amount() > 0L) {
                mergedByproducts.merge(byp.resource(), byp.amount(), Long::sum);
            }
        }
        List<MaterialLine> surplusByproducts = new ArrayList<>(mergedByproducts.size());
        for (Map.Entry<StackKey, Long> e : mergedByproducts.entrySet()) {
            surplusByproducts.add(new MaterialLine(e.getKey(), e.getValue()));
        }
        List<String> automatedLines = List.copyOf(plan.preparation().existingLinesUsed());

        Set<String> mergedChecked = new LinkedHashSet<>(checkedSteps(id));
        mergedChecked.addAll(checkedStepIds);
        String resolvedTitle = displayTitle == null || displayTitle.isBlank()
                ? primaryResource.displayId()
                : displayTitle;
        double planWork = plan.totalCost().humanActiveSeconds();
        double planWait = plan.totalCost().passiveWaitSeconds();
        double resolvedWork = planWork > 0.0 ? planWork : summedWorkSec;
        double resolvedWait = planWait > 0.0 ? planWait : summedWaitSec;
        return new PlanBookmarkEntry(
            id,
            primaryResource,
            primaryAmount,
            resolvedTitle,
            plan.steps().size(),
            craftSteps,
            resolvedWork,
            resolvedWait,
            materials,
            stepLines,
            mergedChecked,
            machinesToProvision,
            catalysts,
            surplusByproducts,
            automatedLines,
            targetLines,
            plan
        );
    }

    static String serializeToJson() {
        JsonObject root = new JsonObject();
        root.addProperty("version", 2);
        JsonArray arr = new JsonArray();
        for (PlanBookmarkEntry entry : entries.values()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", entry.id());
            JsonElement primaryJson = encodeKey(entry.primaryResource());
            if (primaryJson != null) {
                obj.add("primaryResource", primaryJson);
            }
            obj.addProperty("amount", entry.primaryAmount());
            obj.addProperty("title", entry.title());
            obj.addProperty("totalSteps", entry.totalSteps());
            obj.addProperty("craftSteps", entry.craftSteps());
            obj.addProperty("workSeconds", entry.workSeconds());
            obj.addProperty("waitSeconds", entry.waitSeconds());

            JsonArray mats = new JsonArray();
            for (MaterialLine m : entry.rawMaterials()) {
                JsonElement encoded = encodeMaterialLine(m);
                if (encoded != null) {
                    mats.add(encoded);
                }
            }
            obj.add("rawMaterials", mats);

            JsonArray stepsArr = new JsonArray();
            for (StepLine s : entry.steps()) {
                JsonObject so = new JsonObject();
                so.addProperty("stepId", s.stepId());
                so.addProperty("kind", s.kind());
                if (s.output() != null) {
                    JsonElement outJson = encodeKey(s.output());
                    if (outJson != null) {
                        so.add("output", outJson);
                    }
                }
                so.addProperty("amount", s.amount());
                so.addProperty("batches", s.batches());
                if (s.machine() != null && !s.machine().isEmpty()) {
                    JsonElement mJson = encodeMachine(s.machine());
                    if (mJson != null) {
                        so.add("machine", mJson);
                    }
                }
                if (s.auto()) {
                    so.addProperty("auto", true);
                }
                if (s.workSeconds() > 0.0) {
                    so.addProperty("workSeconds", s.workSeconds());
                }
                if (s.waitSeconds() > 0.0) {
                    so.addProperty("waitSeconds", s.waitSeconds());
                }
                JsonArray depsArr = new JsonArray();
                for (String dep : s.dependsOn()) {
                    depsArr.add(dep);
                }
                so.add("dependsOn", depsArr);
                JsonArray insArr = new JsonArray();
                for (StackKey in : s.inputs()) {
                    JsonElement inJson = encodeKey(in);
                    if (inJson != null) {
                        insArr.add(inJson);
                    }
                }
                so.add("inputs", insArr);
                if (!s.inputAmounts().isEmpty()) {
                    JsonArray inAmtArr = new JsonArray();
                    for (MaterialLine inLine : s.inputAmounts()) {
                        JsonElement lineJson = encodeMaterialLine(inLine);
                        if (lineJson != null) {
                            inAmtArr.add(lineJson);
                        }
                    }
                    so.add("inputAmounts", inAmtArr);
                }
                if (!s.outputs().isEmpty()) {
                    JsonArray outAmtArr = new JsonArray();
                    for (MaterialLine outLine : s.outputs()) {
                        JsonElement lineJson = encodeMaterialLine(outLine);
                        if (lineJson != null) {
                            outAmtArr.add(lineJson);
                        }
                    }
                    so.add("outputs", outAmtArr);
                }
                if (s.iterations() > 0L) {
                    so.addProperty("iterations", s.iterations());
                }
                stepsArr.add(so);
            }
            obj.add("steps", stepsArr);

            if (!entry.machinesToProvision().isEmpty()) {
                JsonArray machArr = new JsonArray();
                for (MachineLine ml : entry.machinesToProvision()) {
                    JsonElement mJson = encodeMachine(ml.machine());
                    if (mJson != null) {
                        JsonObject mo = new JsonObject();
                        mo.add("machine", mJson);
                        mo.addProperty("countToBuild", ml.countToBuild());
                        machArr.add(mo);
                    }
                }
                obj.add("machinesToProvision", machArr);
            }
            if (!entry.catalysts().isEmpty()) {
                JsonArray catArr = new JsonArray();
                for (StackKey cat : entry.catalysts()) {
                    JsonElement cJson = encodeKey(cat);
                    if (cJson != null) {
                        catArr.add(cJson);
                    }
                }
                obj.add("catalysts", catArr);
            }
            if (!entry.surplusByproducts().isEmpty()) {
                JsonArray surpArr = new JsonArray();
                for (MaterialLine surp : entry.surplusByproducts()) {
                    JsonElement sJson = encodeMaterialLine(surp);
                    if (sJson != null) {
                        surpArr.add(sJson);
                    }
                }
                obj.add("surplusByproducts", surpArr);
            }
            if (!entry.automatedLines().isEmpty()) {
                JsonArray linesArr = new JsonArray();
                for (String line : entry.automatedLines()) {
                    linesArr.add(line);
                }
                obj.add("automatedLines", linesArr);
            }
            if (!entry.targets().isEmpty()) {
                JsonArray targetsArr = new JsonArray();
                for (MaterialLine tgt : entry.targets()) {
                    JsonElement tJson = encodeMaterialLine(tgt);
                    if (tJson != null) {
                        targetsArr.add(tJson);
                    }
                }
                obj.add("targets", targetsArr);
            }

            JsonArray checked = new JsonArray();
            for (String stepId : entry.checkedStepIds()) {
                checked.add(stepId);
            }
            obj.add("checkedStepIds", checked);
            arr.add(obj);
        }
        root.add("bookmarks", arr);
        return gson.toJson(root);
    }

    static void loadFromJson(String raw) {
        JsonElement parsed = JsonParser.parseString(raw);
        if (!parsed.isJsonObject()) {
            return;
        }
        JsonObject root = parsed.getAsJsonObject();
        JsonArray arr = root.getAsJsonArray("bookmarks");
        if (arr == null) {
            return;
        }
        entries.clear();
        for (JsonElement elem : arr) {
            if (!elem.isJsonObject()) {
                continue;
            }
            JsonObject obj = elem.getAsJsonObject();
            String id = getString(obj, "id", "");
            StackKey primary = decodeKey(obj.get("primaryResource"));
            if (primary == null) {
                primary = decodeLegacyKey(getString(obj, "typeId", "minecraft:item"), getString(obj, "resourceId", ""));
            }
            if (id.isBlank() || primary == null) {
                continue;
            }
            long amount = Math.max(1L, getLong(obj, "amount", 1L));
            String title = getString(obj, "title", primary.displayId());
            int totalSteps = Math.max(0, getInt(obj, "totalSteps", 0));
            int craftSteps = Math.max(0, getInt(obj, "craftSteps", 0));
            double work = getDouble(obj, "workSeconds", 0.0);
            double wait = getDouble(obj, "waitSeconds", 0.0);

            List<MaterialLine> mats = parseMaterialLines(obj.getAsJsonArray("rawMaterials"));
            List<StepLine> parsedSteps = new ArrayList<>();
            JsonArray stepsArr = obj.getAsJsonArray("steps");
            if (stepsArr != null) {
                for (JsonElement se : stepsArr) {
                    if (!se.isJsonObject()) {
                        continue;
                    }
                    JsonObject so = se.getAsJsonObject();
                    String sid = getString(so, "stepId", "");
                    String kind = getString(so, "kind", "CraftStep");
                    StackKey outRes = decodeKey(so.get("output"));
                    if (outRes == null) {
                        outRes = decodeLegacyKey(getString(so, "outType", "minecraft:item"), getString(so, "outId", ""));
                    }
                    if (!sid.isBlank()) {
                        List<String> deps = new ArrayList<>();
                        JsonArray depsArr = so.getAsJsonArray("dependsOn");
                        if (depsArr != null) {
                            for (JsonElement de : depsArr) {
                                if (de.isJsonPrimitive()) {
                                    deps.add(de.getAsString());
                                }
                            }
                        }
                        List<StackKey> ins = new ArrayList<>();
                        JsonArray insArr = so.getAsJsonArray("inputs");
                        if (insArr != null) {
                            for (JsonElement ie : insArr) {
                                StackKey ik = decodeKey(ie);
                                if (ik == null && ie.isJsonObject()) {
                                    JsonObject io = ie.getAsJsonObject();
                                    ik = decodeLegacyKey(
                                        getString(io, "typeId", "minecraft:item"),
                                        getString(io, "resourceId", "")
                                    );
                                }
                                if (ik != null) {
                                    ins.add(ik);
                                }
                            }
                        }
                        List<MaterialLine> inAmts = parseMaterialLines(so.getAsJsonArray("inputAmounts"));
                        List<MaterialLine> outAmts = parseMaterialLines(so.getAsJsonArray("outputs"));
                        long iters = Math.max(0L, getLong(so, "iterations", 0L));
                        long amt = Math.max(1L, getLong(so, "amount", 1L));
                        long batches = Math.max(1L, getLong(so, "batches", amt));
                        MachineEntry machine = decodeMachine(so.get("machine"));
                        if (machine == null) {
                            machine = decodeLegacyMachine(getString(so, "machineId", ""));
                        }
                        boolean auto = getBoolean(so, "auto", false);
                        double stepWork = getDouble(so, "workSeconds", 0.0);
                        double stepWait = getDouble(so, "waitSeconds", 0.0);
                        parsedSteps.add(
                            new StepLine(
                                sid,
                                kind,
                                outRes,
                                amt,
                                batches,
                                machine,
                                auto,
                                stepWork,
                                stepWait,
                                deps,
                                ins,
                                inAmts,
                                outAmts,
                                iters
                            )
                        );
                    }
                }
            }
            List<MachineLine> parsedMachines = new ArrayList<>();
            JsonArray machArr = obj.getAsJsonArray("machinesToProvision");
            if (machArr != null) {
                for (JsonElement me : machArr) {
                    if (!me.isJsonObject()) {
                        continue;
                    }
                    JsonObject mo = me.getAsJsonObject();
                    MachineEntry m = decodeMachine(mo.get("machine"));
                    if (m == null) {
                        m = decodeLegacyMachine(getString(mo, "machineId", ""));
                    }
                    int cnt = getInt(mo, "countToBuild", 0);
                    if (m != null && !m.isEmpty() && cnt > 0) {
                        parsedMachines.add(new MachineLine(m, cnt));
                    }
                }
            }
            List<StackKey> parsedCatalysts = new ArrayList<>();
            JsonArray catArr = obj.getAsJsonArray("catalysts");
            if (catArr != null) {
                for (JsonElement ce : catArr) {
                    StackKey ck = decodeKey(ce);
                    if (ck == null && ce.isJsonObject()) {
                        JsonObject co = ce.getAsJsonObject();
                        ck = decodeLegacyKey(
                            getString(co, "typeId", "minecraft:item"),
                            getString(co, "resourceId", "")
                        );
                    }
                    if (ck != null) {
                        parsedCatalysts.add(ck);
                    }
                }
            }
            List<MaterialLine> parsedSurplus = parseMaterialLines(obj.getAsJsonArray("surplusByproducts"));
            List<String> parsedLines = new ArrayList<>();
            JsonArray linesArr = obj.getAsJsonArray("automatedLines");
            if (linesArr != null) {
                for (JsonElement le : linesArr) {
                    if (le.isJsonPrimitive()) {
                        parsedLines.add(le.getAsString());
                    }
                }
            }
            Set<String> checked = new TreeSet<>();
            JsonArray checkedArr = obj.getAsJsonArray("checkedStepIds");
            if (checkedArr != null) {
                for (JsonElement ce : checkedArr) {
                    if (ce.isJsonPrimitive()) {
                        checked.add(ce.getAsString());
                    }
                }
            }
            List<MaterialLine> parsedTargets = parseMaterialLines(obj.getAsJsonArray("targets"));
            PlanBookmarkEntry entry = new PlanBookmarkEntry(
                id,
                primary,
                amount,
                title,
                totalSteps,
                craftSteps,
                work,
                wait,
                mats,
                parsedSteps,
                checked,
                parsedMachines,
                parsedCatalysts,
                parsedSurplus,
                parsedLines,
                parsedTargets,
                null
            );
            entries.put(id, entry);
            if (!checked.isEmpty()) {
                checklistProgress.put(id, new TreeSet<>(checked));
            }
        }
    }

    static synchronized void resetForTests() {
        entries.clear();
        checklistProgress.clear();
        loaded = true;
    }

    private static void saveToDisk() {
        Path path = storagePath();
        if (path == null) {
            return;
        }
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, serializeToJson(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ignored) {
            // Best-effort persistence.
        }
    }

    private static @Nullable Path storagePath() {
        try {
            Path configDir = FMLPaths.CONFIGDIR.get();
            return configDir == null ? null : configDir.resolve("calculator_cirrus").resolve("jei_plan_bookmarks.json");
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static StackKey defaultPrimaryResource() {
        return StackKey.ofItem(Items.CRAFTING_TABLE);
    }

    private static DynamicOps<JsonElement> jsonOps() {
        try {
            RegistryAccess access = Games.registryAccess();
            if (access != null) {
                return RegistryOps.create(JsonOps.INSTANCE, access);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit tests have no active registry access.
        }
        return JsonOps.INSTANCE;
    }

    private static @Nullable JsonElement encodeKey(StackKey key) {
        return WorldFacilityRegistry.resourceKeyCodec.encodeStart(jsonOps(), key).result().orElse(null);
    }

    private static @Nullable StackKey decodeKey(@Nullable JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return null;
        }
        return WorldFacilityRegistry.resourceKeyCodec.parse(jsonOps(), el).result().orElse(null);
    }

    private static @Nullable StackKey decodeLegacyKey(String typeId, String resourceId) {
        if (resourceId == null || resourceId.isBlank()) {
            return null;
        }
        ResourceLocation loc = ResourceLocation.tryParse(resourceId);
        if (loc == null) {
            return null;
        }
        if ("minecraft:fluid".equals(typeId)) {
            Optional<Fluid> fluid = BuiltInRegistries.FLUID.getOptional(loc);
            return fluid.map(StackKey::ofFluid).orElse(null);
        }
        Optional<Item> item = BuiltInRegistries.ITEM.getOptional(loc);
        return item.map(StackKey::ofItem).orElse(null);
    }

    private static @Nullable JsonElement encodeMachine(MachineEntry machine) {
        if (machine.isEmpty() || machine.contentKey().isEmpty()) {
            return null;
        }
        return WorldFacilityRegistry.machineEntryCodec.encodeStart(jsonOps(), machine).result().orElse(null);
    }

    private static @Nullable MachineEntry decodeMachine(@Nullable JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return null;
        }
        return WorldFacilityRegistry.machineEntryCodec.parse(jsonOps(), el).result().orElse(null);
    }

    private static @Nullable MachineEntry decodeLegacyMachine(String machineId) {
        StackKey key = decodeLegacyKey("minecraft:item", machineId);
        return key == null ? null : MachineEntry.fromKey(key);
    }

    private static @Nullable JsonElement encodeMaterialLine(MaterialLine line) {
        JsonElement keyJson = encodeKey(line.resource());
        if (keyJson == null) {
            return null;
        }
        JsonObject mo = new JsonObject();
        mo.add("resource", keyJson);
        mo.addProperty("needed", line.needed());
        return mo;
    }

    private static List<MaterialLine> parseMaterialLines(@Nullable JsonArray array) {
        if (array == null) {
            return List.of();
        }
        List<MaterialLine> list = new ArrayList<>();
        for (JsonElement el : array) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mo = el.getAsJsonObject();
            StackKey res = decodeKey(mo.get("resource"));
            if (res == null) {
                res = decodeLegacyKey(getString(mo, "typeId", "minecraft:item"), getString(mo, "resourceId", ""));
            }
            if (res != null) {
                list.add(new MaterialLine(res, Math.max(1L, getLong(mo, "needed", 1L))));
            }
        }
        return list;
    }

    private static @Nullable StackKey outputResourceOf(PlanStep step, @Nullable CompiledRecipeGraph graph) {
        if (step instanceof AcquireStep acquire) {
            return acquire.resource();
        }
        StepNodeCardRenderer.StepVisuals visuals = StepNodeCardRenderer.resolve(step, graph, null, false);
        return visuals.primaryOutput();
    }

    private static long outputAmountOf(PlanStep step, @Nullable CompiledRecipeGraph graph) {
        StepNodeCardRenderer.StepVisuals visuals = StepNodeCardRenderer.resolve(step, graph, null, false);
        return resolvedOutputAmount(step, visuals);
    }

    private static long resolvedOutputAmount(PlanStep step, StepNodeCardRenderer.StepVisuals visuals) {
        if (step instanceof AcquireStep acquire) {
            return Math.max(1L, acquire.amount());
        }
        if (visuals.outputAmount() > 0L) {
            return visuals.outputAmount();
        }
        if (visuals.count() > 0L) {
            return visuals.count();
        }
        return resolvedBatches(step, visuals);
    }

    private static long resolvedBatches(PlanStep step, StepNodeCardRenderer.StepVisuals visuals) {
        if (visuals.batchCount() > 0L) {
            return visuals.batchCount();
        }
        if (step instanceof CraftStep craft) {
            return Math.max(1L, craft.batches());
        }
        if (step instanceof ConvertStep convert) {
            return Math.max(1L, convert.batches());
        }
        if (step instanceof ProvisionMachineStep provision) {
            return Math.max(1L, provision.countToBuild());
        }
        return 1L;
    }

    private static Map<String, StackKey> inferPreferredTargets(
        ProductionPlan plan,
        List<TargetDemand> targets,
        @Nullable CompiledRecipeGraph graph
    ) {
        Map<String, StackKey> preferred = new LinkedHashMap<>();
        if (graph == null || plan.steps().isEmpty()) {
            return preferred;
        }
        Set<StackKey> targetKeys = new LinkedHashSet<>();
        for (TargetDemand td : targets) {
            targetKeys.add(td.resource());
        }
        Map<String, Set<StackKey>> stepOutputs = new LinkedHashMap<>();
        Map<String, Set<StackKey>> stepInputs = new LinkedHashMap<>();
        for (PlanStep step : plan.steps()) {
            StepNodeCardRenderer.StepVisuals v = StepNodeCardRenderer.resolve(step, graph, null, false);
            Set<StackKey> outs = new LinkedHashSet<>(v.outputs());
            if (v.primaryOutput() != null) {
                outs.add(v.primaryOutput());
            }
            stepOutputs.put(step.stepId(), outs);
            stepInputs.put(step.stepId(), new LinkedHashSet<>(v.inputs()));
        }
        for (PlanStep step : plan.steps()) {
            Set<StackKey> outs = stepOutputs.getOrDefault(step.stepId(), Set.of());
            for (StackKey tk : targetKeys) {
                if (outs.contains(tk)) {
                    preferred.put(step.stepId(), tk);
                    break;
                }
            }
        }
        for (PlanStep consumer : plan.steps()) {
            Set<StackKey> needed = stepInputs.getOrDefault(consumer.stepId(), Set.of());
            if (needed.isEmpty()) {
                continue;
            }
            for (String depId : consumer.dependsOnStepIds()) {
                if (preferred.containsKey(depId)) {
                    continue;
                }
                Set<StackKey> outs = stepOutputs.getOrDefault(depId, Set.of());
                for (StackKey k : outs) {
                    if (needed.contains(k)) {
                        preferred.put(depId, k);
                        break;
                    }
                }
            }
        }
        return preferred;
    }

    private static List<MaterialLine> resolvedOutputAmounts(
        PlanStep step,
        StepNodeCardRenderer.StepVisuals visuals,
        @Nullable StackKey primaryOut,
        long primaryOutAmount
    ) {
        List<StepNodeCardRenderer.InputAmount> raw = visuals.outputAmounts();
        if (!raw.isEmpty()) {
            int limit = Math.min(8, raw.size());
            List<MaterialLine> out = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                StepNodeCardRenderer.InputAmount item = raw.get(i);
                out.add(new MaterialLine(item.resource(), Math.max(1L, item.amount())));
            }
            return out;
        }
        if (primaryOut != null) {
            return List.of(new MaterialLine(primaryOut, Math.max(1L, primaryOutAmount)));
        }
        return List.of();
    }

    private static @Nullable MachineEntry resolvedMachine(PlanStep step, StepNodeCardRenderer.StepVisuals visuals) {
        MachineEntry candidate = null;
        if (visuals.machine() != null && !visuals.machine().isEmpty()) {
            candidate = visuals.machine();
        } else if (step instanceof SetupLineStep setup && !setup.primaryMachine().isEmpty()) {
            candidate = setup.primaryMachine();
        } else if (step instanceof ProvisionMachineStep provision && !provision.machine().isEmpty()) {
            candidate = provision.machine();
        }
        if (candidate == null || candidate.isEmpty() || candidate.contentKey().isEmpty()) {
            return null;
        }
        return candidate;
    }

    private static List<MaterialLine> resolvedInputAmounts(PlanStep step, StepNodeCardRenderer.StepVisuals visuals) {
        if (step instanceof AcquireStep) {
            return List.of();
        }
        List<StepNodeCardRenderer.InputAmount> raw = visuals.inputAmounts();
        if (!raw.isEmpty()) {
            int limit = Math.min(8, raw.size());
            List<MaterialLine> out = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                StepNodeCardRenderer.InputAmount item = raw.get(i);
                out.add(new MaterialLine(item.resource(), Math.max(1L, item.amount())));
            }
            return out;
        }
        List<StackKey> keys = visuals.inputs();
        if (keys.isEmpty()) {
            return List.of();
        }
        int limit = Math.min(8, keys.size());
        List<MaterialLine> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            out.add(new MaterialLine(keys.get(i), 1L));
        }
        return out;
    }

    private static String getString(JsonObject obj, String key, String fallback) {
        JsonElement e = obj.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : fallback;
    }

    private static boolean getBoolean(JsonObject obj, String key, boolean fallback) {
        JsonElement e = obj.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsBoolean() : fallback;
    }

    private static long getLong(JsonObject obj, String key, long fallback) {
        JsonElement e = obj.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsLong() : fallback;
    }

    private static int getInt(JsonObject obj, String key, int fallback) {
        JsonElement e = obj.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsInt() : fallback;
    }

    private static double getDouble(JsonObject obj, String key, double fallback) {
        JsonElement e = obj.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsDouble() : fallback;
    }
}
