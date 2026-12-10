package dev.vfyjxf.cirrus.ui.workbench.state;

import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.human.ApplyRulesFeedback;
import dev.vfyjxf.cirrus.api.planning.human.DecisionPrompt;
import dev.vfyjxf.cirrus.api.planning.human.DeclareOwnedMachineFeedback;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceScope;
import dev.vfyjxf.cirrus.api.planning.human.ResourceRule;
import dev.vfyjxf.cirrus.api.planning.human.RuleStrength;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.LinePullStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.planning.service.PlanningResult;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.bridge.CirrusContentBridge;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cloudlib.data.lang.LangEntry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IllegalFormatException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public final class CommandPaletteEngine {

    public static final String categoryStep = "cirrus.ui.workbench.palette.category.current_node";
    public static final String categoryResource = "cirrus.ui.workbench.palette.category.set_target";
    public static final String categoryCommand = "cirrus.ui.workbench.palette.category.command";
    public static final String categoryPrompt = "cirrus.ui.workbench.palette.category.prompt";
    public static final String categoryRecent = "cirrus.ui.workbench.palette.category.recent_target";

    public static final String modPreferPrefix = "mod.prefer:";
    public static final String modPenalizePrefix = "mod.penalize:";
    public static final String modBanPrefix = "mod.ban:";
    public static final String promptFocusPrefix = "copilot.focus:";

    public static final String stepItemPrefix = "step:";
    public static final String resourceItemPrefix = "res:";
    public static final String byproductItemPrefix = "byproduct:";
    public static final String commandItemPrefix = "cmd:";
    public static final String feedbackItemPrefix = "fb:";

    private static final int stepBase = 3000;
    private static final int byproductBase = 2500;
    private static final int resourceBase = 2000;
    private static final int commandBase = 1000;
    private static final int modRuleBase = 3000;
    private static final int recentBase = 3000;
    private static final int promptBase = 2000;
    private static final int frequentBase = 1000;

    private static final int scoreExact = 1000;
    private static final int scorePrefix = 800;
    private static final int scoreSubstring = 600;
    private static final int scoreSubstringDecayCap = 60;

    private static final int limitRecentTargets = 4;
    private static final int limitPrompts = 3;

    private static final List<String> frequentCommandIds = List
            .of("view.dag", "action.deepen", "theme.toggle", "zen.toggle");

    private static final Comparator<PaletteItem> resultOrder = Comparator.comparingInt(PaletteItem::score).reversed()
            .thenComparing(PaletteItem::id);

    private static final Pattern keywordSplitter = Pattern.compile("[,\\uFF0C\\u3001;\\s]+");

    private static final List<CommandSpec> commands = List.of(
        command(
            "view.dag",
            CirrusLangs.Workbench.Palette.Cmd.viewDag,
            CirrusLangs.Workbench.Palette.Cmd.viewDagKeywords,
            "Spatial DAG View",
            "view",
            "dag",
            "spatial",
            "flowchart"
        ),
        command(
            "view.ledger",
            CirrusLangs.Workbench.Palette.Cmd.viewLedger,
            CirrusLangs.Workbench.Palette.Cmd.viewLedgerKeywords,
            "Preparation Ledger",
            "view",
            "ledger",
            "preparation",
            "materials"
        ),
        command(
            "view.checklist",
            CirrusLangs.Workbench.Palette.Cmd.viewChecklist,
            CirrusLangs.Workbench.Palette.Cmd.viewChecklistKeywords,
            "Execution Checklist",
            "view",
            "checklist",
            "execution"
        ),
        command(
            "layout.lr",
            CirrusLangs.Workbench.Palette.Cmd.layoutLr,
            CirrusLangs.Workbench.Palette.Cmd.layoutLrKeywords,
            "Horizontal Layout",
            "layout",
            "horizontal",
            "lr"
        ),
        command(
            "layout.tb",
            CirrusLangs.Workbench.Palette.Cmd.layoutTb,
            CirrusLangs.Workbench.Palette.Cmd.layoutTbKeywords,
            "Vertical Layout",
            "layout",
            "vertical",
            "tb"
        ),
        command(
            "layout.swimlane",
            CirrusLangs.Workbench.Palette.Cmd.layoutSwimlane,
            CirrusLangs.Workbench.Palette.Cmd.layoutSwimlaneKeywords,
            "Swimlane Layout",
            "layout",
            "swimlane",
            "lane"
        ),
        command(
            "preset.balanced",
            CirrusLangs.Workbench.Palette.Cmd.presetBalanced,
            CirrusLangs.Workbench.Palette.Cmd.presetBalancedKeywords,
            "Mode: Balanced",
            "mode",
            "preset",
            "strategy",
            "balanced"
        ),
        command(
            "preset.one_off",
            CirrusLangs.Workbench.Palette.Cmd.presetOneOff,
            CirrusLangs.Workbench.Palette.Cmd.presetOneOffKeywords,
            "Mode: One-Off",
            "mode",
            "preset",
            "strategy",
            "handcraft",
            "one-off"
        ),
        command(
            "preset.few_machines",
            CirrusLangs.Workbench.Palette.Cmd.presetFewMachines,
            CirrusLangs.Workbench.Palette.Cmd.presetFewMachinesKeywords,
            "Mode: Few Machines",
            "mode",
            "preset",
            "strategy",
            "machines",
            "minimal"
        ),
        command(
            "preset.save_materials",
            CirrusLangs.Workbench.Palette.Cmd.presetSaveMaterials,
            CirrusLangs.Workbench.Palette.Cmd.presetSaveMaterialsKeywords,
            "Mode: Save Materials",
            "mode",
            "preset",
            "strategy",
            "materials",
            "conserve",
            "frugal"
        ),
        command(
            "preset.stay_at_base",
            CirrusLangs.Workbench.Palette.Cmd.presetStayAtBase,
            CirrusLangs.Workbench.Palette.Cmd.presetStayAtBaseKeywords,
            "Mode: Stay at Base",
            "mode",
            "preset",
            "strategy",
            "homebound",
            "base",
            "stay"
        ),
        command(
            "preset.few_steps",
            CirrusLangs.Workbench.Palette.Cmd.presetFewSteps,
            CirrusLangs.Workbench.Palette.Cmd.presetFewStepsKeywords,
            "Mode: Few Steps",
            "mode",
            "preset",
            "strategy",
            "steps",
            "fast",
            "short"
        ),
        command(
            "theme.toggle",
            CirrusLangs.Workbench.Palette.Cmd.themeToggle,
            CirrusLangs.Workbench.Palette.Cmd.themeToggleKeywords,
            "Toggle Theme",
            "theme",
            "dark",
            "light"
        ),
        command(
            "zen.toggle",
            CirrusLangs.Workbench.Palette.Cmd.zenToggle,
            CirrusLangs.Workbench.Palette.Cmd.zenToggleKeywords,
            "Toggle Zen Mode",
            "zen",
            "focus"
        ),
        command(
            "action.deepen",
            CirrusLangs.Workbench.Palette.Cmd.actionDeepen,
            CirrusLangs.Workbench.Palette.Cmd.actionDeepenKeywords,
            "Deepen Plan",
            "deepen",
            "refine",
            "budget"
        ),
        command(
            "action.export_json",
            CirrusLangs.Workbench.Palette.Cmd.actionExportJson,
            CirrusLangs.Workbench.Palette.Cmd.actionExportJsonKeywords,
            "Export Plan JSON",
            "export",
            "json"
        ),
        command(
            "action.recompile",
            CirrusLangs.Workbench.Palette.Cmd.actionRecompile,
            CirrusLangs.Workbench.Palette.Cmd.actionRecompileKeywords,
            "Recompile Recipe Graph",
            "recompile",
            "compile",
            "reload"
        ),
        command(
            "history.undo",
            CirrusLangs.Workbench.Palette.Cmd.historyUndo,
            CirrusLangs.Workbench.Palette.Cmd.historyUndoKeywords,
            "Undo Last Decision",
            "undo",
            "revert"
        ),
        command(
            "history.redo",
            CirrusLangs.Workbench.Palette.Cmd.historyRedo,
            CirrusLangs.Workbench.Palette.Cmd.historyRedoKeywords,
            "Redo Decision",
            "redo"
        ),
        command(
            "workspace.planner",
            CirrusLangs.Workbench.Palette.Cmd.workspacePlanner,
            CirrusLangs.Workbench.Palette.Cmd.workspacePlannerKeywords,
            "Workspace: Planner",
            "workspace",
            "planner"
        ),
        command(
            "workspace.facilities",
            CirrusLangs.Workbench.Palette.Cmd.workspaceFacilities,
            CirrusLangs.Workbench.Palette.Cmd.workspaceFacilitiesKeywords,
            "Workspace: Facilities",
            "workspace",
            "facilities"
        ),
        command(
            "workspace.database",
            CirrusLangs.Workbench.Palette.Cmd.workspaceDatabase,
            CirrusLangs.Workbench.Palette.Cmd.workspaceDatabaseKeywords,
            "Workspace: Database",
            "workspace",
            "database"
        ),
        command(
            "workspace.settings",
            CirrusLangs.Workbench.Palette.Cmd.workspaceSettings,
            CirrusLangs.Workbench.Palette.Cmd.workspaceSettingsKeywords,
            "Workspace: Settings",
            "workspace",
            "settings"
        )
    );

    private static final Map<String, CommandSpec> commandsById = indexCommands();

    private CommandPaletteEngine() {}

    public static List<PaletteItem> query(
        String rawInput,
        WorkbenchUiSnapshot snapshot,
        @Nullable CompiledRecipeGraph graph,
        int limit
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (limit <= 0) {
            return List.of();
        }
        String raw = rawInput == null ? "" : rawInput.trim();
        List<PaletteItem> items = raw.isEmpty() ? recommend(snapshot) : dispatch(raw, snapshot, graph);
        return finalizeItems(items, limit);
    }

    public static final class CatalogEntry {
        private final StackKey resource;
        private final boolean inGraph;
        private final int producerCount;
        private final String idLower;
        private final String namespaceLower;
        private final String pathLower;
        private final String spacedLower;
        private final Component badgeText;
        private volatile @Nullable Language cachedDisplayLang;
        private volatile @Nullable Component cachedDisplayName;
        private volatile @Nullable String cachedDisplayNameLower;
        private volatile boolean stackResolved;
        private volatile @Nullable ContentStack<?, ?> cachedStack;

        private CatalogEntry(StackKey resource, boolean inGraph, int producerCount) {
            this.resource = resource;
            this.inGraph = inGraph;
            this.producerCount = producerCount;
            String id = resource.displayId();
            this.idLower = lower(id);
            int colon = this.idLower.indexOf(':');
            this.namespaceLower = colon > 0 ? this.idLower.substring(0, colon) : "minecraft";
            this.pathLower = colon >= 0 ? this.idLower.substring(colon + 1) : this.idLower;
            this.spacedLower = this.pathLower.replace('_', ' ').replace('/', ' ');
            this.badgeText = Component.literal(producerCount > 0 ? producerCount + "r" : "Raw");
        }

        public StackKey resource() {
            return resource;
        }

        public boolean inGraph() {
            return inGraph;
        }

        public int producerCount() {
            return producerCount;
        }

        public Component badgeText() {
            return badgeText;
        }

        public @Nullable ContentStack<?, ?> previewStack() {
            if (!stackResolved) {
                cachedStack = CoPilotPaint.stackOf(resource, 1L);
                stackResolved = true;
            }
            return cachedStack;
        }

        public Component displayName() {
            ensureDisplayName();
            Component name = cachedDisplayName;
            return name != null ? name : Component.literal(resource.displayId());
        }

        private String displayNameLower() {
            ensureDisplayName();
            String lowered = cachedDisplayNameLower;
            return lowered != null ? lowered : "";
        }

        private void ensureDisplayName() {
            Language lang = currentLanguage();
            if (cachedDisplayName != null && cachedDisplayLang == lang) {
                return;
            }
            Component resolved;
            try {
                ContentStack<?, ?> stack = previewStack();
                if (stack != null && !stack.isEmpty()) {
                    resolved = CoPilotPaint.stackName(stack, Component.literal(CoPilotPaint.humanizeId(resource.displayId())));
                } else {
                    resolved = Component.literal(CoPilotPaint.humanizeId(resource.displayId()));
                }
            } catch (RuntimeException | LinkageError unavailable) {
                resolved = Component.literal(CoPilotPaint.humanizeId(resource.displayId()));
            }
            cachedDisplayName = resolved;
            cachedDisplayNameLower = lower(resolved.getString());
            cachedDisplayLang = lang;
        }
    }

    private record CatalogIndex(
        @Nullable CompiledRecipeGraph graph,
        long catalogVersion,
        int graphResourceCount,
        int graphRecipeCount,
        List<StackKey> registeredResources,
        List<CatalogEntry> entries,
        List<StackKey> orderedResources
    ) {}

    private static volatile @Nullable CatalogIndex cachedCatalogIndex;

    private static @Nullable Language currentLanguage() {
        try {
            return Language.getInstance();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static CatalogIndex catalogIndex(@Nullable CompiledRecipeGraph graph) {
        List<StackKey> registered = CirrusContentBridge.enumerateRegisteredResources();
        long version = graph == null ? -1L : graph.catalogVersion();
        int graphCount = graph == null ? 0 : graph.allProducibleResources().size();
        int recipeCount = (graph == null || graph.stats() == null) ? 0 : graph.stats().compiledRecipes();
        CatalogIndex cached = cachedCatalogIndex;
        if (cached != null
                && cached.graph() == graph
                && cached.catalogVersion() == version
                && cached.graphResourceCount() == graphCount
                && cached.graphRecipeCount() == recipeCount
                && cached.registeredResources() == registered) {
            return cached;
        }
        Set<StackKey> producible = graph == null ? Set.of() : graph.allProducibleResources();
        LinkedHashSet<StackKey> merged = new LinkedHashSet<>(producible.size() + registered.size());
        merged.addAll(producible);
        merged.addAll(registered);
        List<CatalogEntry> built = new ArrayList<>(merged.size());
        for (StackKey key : merged) {
            boolean inGraph = producible.contains(key);
            int producers = graph == null ? 0 : graph.producersOf(key).size();
            built.add(new CatalogEntry(key, inGraph, producers));
        }
        built.sort((left, right) -> {
            if (left.inGraph != right.inGraph) {
                return left.inGraph ? -1 : 1;
            }
            boolean leftHasProd = left.producerCount > 0;
            boolean rightHasProd = right.producerCount > 0;
            if (leftHasProd != rightHasProd) {
                return leftHasProd ? -1 : 1;
            }
            boolean leftVanilla = "minecraft".equals(left.namespaceLower);
            boolean rightVanilla = "minecraft".equals(right.namespaceLower);
            if (leftVanilla != rightVanilla) {
                return leftVanilla ? -1 : 1;
            }
            return left.resource.compareTo(right.resource);
        });
        List<CatalogEntry> immutableEntries = List.copyOf(built);
        List<StackKey> orderedKeys = new ArrayList<>(immutableEntries.size());
        for (CatalogEntry entry : immutableEntries) {
            orderedKeys.add(entry.resource);
        }
        CatalogIndex next = new CatalogIndex(
            graph,
            version,
            graphCount,
            recipeCount,
            registered,
            immutableEntries,
            List.copyOf(orderedKeys)
        );
        cachedCatalogIndex = next;
        return next;
    }

    public static List<StackKey> fullCatalog(@Nullable CompiledRecipeGraph graph) {
        return catalogIndex(graph).orderedResources();
    }

    public static List<CatalogEntry> queryCatalogEntries(
        @Nullable String rawInput,
        @Nullable CompiledRecipeGraph graph,
        int limit
    ) {
        if (limit <= 0) {
            return List.of();
        }
        CatalogIndex index = catalogIndex(graph);
        List<CatalogEntry> entries = index.entries();
        if (entries.isEmpty()) {
            return List.of();
        }
        String raw = rawInput == null ? "" : rawInput.trim();
        if (raw.isEmpty()) {
            return limit >= entries.size() ? entries : entries.subList(0, limit);
        }
        String query = lower(raw);
        boolean modOnly = query.startsWith("@");
        String modNeedle = modOnly ? query.substring(1).trim() : "";
        String[] tokens = (!modOnly && query.indexOf(' ') >= 0) ? query.split("\\s+") : null;

        record ScoredEntry(CatalogEntry entry, int score) {}
        List<ScoredEntry> matches = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            CatalogEntry entry = entries.get(i);
            int score;
            if (modOnly) {
                String ns = entry.namespaceLower;
                if (modNeedle.isEmpty()) {
                    score = scoreSubstring;
                } else if (ns.equals(modNeedle)) {
                    score = scoreExact;
                } else if (ns.startsWith(modNeedle)) {
                    score = scorePrefix;
                } else if (ns.contains(modNeedle)) {
                    score = scoreSubstring;
                } else {
                    score = -1;
                }
            } else {
                score = matchCatalogEntry(query, tokens, entry);
            }
            if (score < 0) {
                continue;
            }
            int graphBonus = entry.inGraph ? 300 : 0;
            int producerBonus = entry.producerCount > 0 ? 120 : 0;
            matches.add(new ScoredEntry(entry, score + graphBonus + producerBonus));
        }
        if (matches.isEmpty()) {
            return List.of();
        }
        matches.sort(
            Comparator.comparingInt(ScoredEntry::score).reversed()
                    .thenComparing(m -> m.entry().resource().canonicalKey())
        );
        int cap = Math.min(limit, matches.size());
        List<CatalogEntry> out = new ArrayList<>(cap);
        for (int i = 0; i < cap; i++) {
            out.add(matches.get(i).entry());
        }
        return List.copyOf(out);
    }

    private static int matchCatalogEntry(String query, String @Nullable [] tokens, CatalogEntry entry) {
        int best = matchPreLowered(query, entry.idLower);
        best = Math.max(best, matchPreLowered(query, entry.pathLower));
        if (!entry.spacedLower.equals(entry.pathLower)) {
            best = Math.max(best, matchPreLowered(query, entry.spacedLower));
        }
        String displayLower = entry.displayNameLower();
        if (!displayLower.isEmpty()) {
            best = Math.max(best, matchPreLowered(query, displayLower));
        }
        if (best >= 0) {
            return best;
        }
        if (tokens != null) {
            int tokenScore = scoreSubstring;
            for (String token : tokens) {
                if (token.isEmpty()) {
                    continue;
                }
                if (!entry.idLower.contains(token)
                        && !entry.spacedLower.contains(token)
                        && (displayLower.isEmpty() || !displayLower.contains(token))) {
                    return -1;
                }
                tokenScore -= 8;
            }
            return Math.max(100, tokenScore);
        }
        return -1;
    }

    private static int matchPreLowered(String query, String loweredHaystack) {
        if (query.isEmpty()) {
            return 0;
        }
        if (loweredHaystack.equals(query)) {
            return scoreExact;
        }
        if (loweredHaystack.startsWith(query)) {
            return scorePrefix;
        }
        int index = loweredHaystack.indexOf(query);
        if (index < 0) {
            return -1;
        }
        return scoreSubstring - Math.min(index, scoreSubstringDecayCap);
    }

    public static List<PaletteItem> queryResources(
        @Nullable String rawInput,
        @Nullable CompiledRecipeGraph graph,
        int limit
    ) {
        List<CatalogEntry> entries = queryCatalogEntries(rawInput, graph, limit);
        if (entries.isEmpty()) {
            return List.of();
        }
        int cap = entries.size();
        List<PaletteItem> items = new ArrayList<>(cap);
        for (int i = 0; i < cap; i++) {
            items.add(targetItem(entries.get(i).resource(), resourceBase + (cap - i), categoryResource));
        }
        return List.copyOf(items);
    }

    public static List<String> builtinCommandIds() {
        List<String> ids = new ArrayList<>(commands.size());
        for (CommandSpec spec : commands) {
            ids.add(spec.id());
        }
        return List.copyOf(ids);
    }

    private static List<PaletteItem> dispatch(
        String raw,
        WorkbenchUiSnapshot snapshot,
        @Nullable CompiledRecipeGraph graph
    ) {
        char marker = raw.charAt(0);
        String body = raw.substring(1).trim();
        return switch (marker) {
            case '#' -> planStepItems(snapshot, body);
            case '@' -> modItems(body, graph);
            case '>' -> commandItems(body);
            case '!' -> feedbackItems(body, graph);
            default -> {
                String query = lower(raw);
                List<PaletteItem> items = new ArrayList<>();
                items.addAll(planStepItems(snapshot, query));
                if (graph != null) {
                    items.addAll(resourceItems(graph, query));
                }
                items.addAll(frequentCommandItems(query));
                yield items;
            }
        };
    }

    private static List<PaletteItem> recommend(WorkbenchUiSnapshot snapshot) {
        List<PaletteItem> items = new ArrayList<>();
        items.addAll(recentTargetItems(snapshot));
        items.addAll(pendingPromptItems(snapshot));
        for (int i = 0; i < frequentCommandIds.size(); i++) {
            CommandSpec spec = commandsById.get(frequentCommandIds.get(i));
            if (spec != null) {
                items.add(commandItem(spec, frequentBase - i));
            }
        }
        return items;
    }

    private static List<PaletteItem> recentTargetItems(WorkbenchUiSnapshot snapshot) {
        List<TargetDemand> targets = new ArrayList<>(snapshot.targets());
        targets.sort(
            Comparator.comparingLong(TargetDemand::amount).reversed()
                    .thenComparing(TargetDemand::resource)
        );
        int count = Math.min(limitRecentTargets, targets.size());
        List<PaletteItem> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            items.add(targetItem(targets.get(i).resource(), recentBase - i, categoryRecent));
        }
        return items;
    }

    private static List<PaletteItem> pendingPromptItems(WorkbenchUiSnapshot snapshot) {
        PlanningResult result = snapshot.result();
        if (result == null || result.decisionPrompts().isEmpty()) {
            return List.of();
        }
        List<DecisionPrompt> prompts = new ArrayList<>(result.decisionPrompts());
        prompts.sort(
            Comparator.comparingDouble(DecisionPrompt::leverageScore).reversed().thenComparing(DecisionPrompt::promptId)
        );
        int count = Math.min(limitPrompts, prompts.size());
        List<PaletteItem> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            DecisionPrompt prompt = prompts.get(i);
            String commandId = promptFocusPrefix + prompt.promptId();
            items.add(
                new PaletteItem(
                    commandItemPrefix + commandId,
                    categoryPrompt,
                    prompt.titleKey(),
                    null,
                    null,
                    promptBase - i,
                    new PaletteAction.RunCommand(commandId),
                    null
                )
            );
        }
        return items;
    }

    private static List<PaletteItem> planStepItems(WorkbenchUiSnapshot snapshot, String rawQuery) {
        ProductionPlan plan = snapshot.selectedPlan().orElse(null);
        if (plan == null) {
            return List.of();
        }
        String query = lower(rawQuery);
        List<PaletteItem> items = new ArrayList<>();
        for (PlanStep step : plan.steps()) {
            int score = match(query, stepSearchText(step));
            if (score < 0) {
                continue;
            }
            items.add(
                new PaletteItem(
                    stepItemPrefix + step.stepId(),
                    categoryStep,
                    step.stepId(),
                    null,
                    stepIconResource(step),
                    stepBase + score,
                    new PaletteAction.FocusStep(step.stepId()),
                    null
                )
            );
        }
        for (var byproduct : plan.surplusByproducts()) {
            int score = match(query, byproduct.resource().displayId());
            if (score < 0) {
                continue;
            }
            items.add(
                new PaletteItem(
                    byproductItemPrefix + byproduct.resource().canonicalKey(),
                    categoryStep,
                    byproduct.resource().displayId(),
                    null,
                    byproduct.resource(),
                    byproductBase + score,
                    new PaletteAction.FocusStep(byproduct.producedByStepId()),
                    null
                )
            );
        }
        return items;
    }

    private static List<PaletteItem> resourceItems(CompiledRecipeGraph graph, String query) {
        List<PaletteItem> items = new ArrayList<>();
        for (StackKey resource : graph.allProducibleResources()) {
            int score = matchResource(query, resource);
            if (score < 0) {
                continue;
            }
            items.add(targetItem(resource, resourceBase + score, categoryResource));
        }
        return items;
    }

    private static int matchResource(String query, StackKey resource) {
        String id = resource.displayId();
        int best = match(query, id);
        int colon = id.indexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        best = Math.max(best, match(query, path));
        String spaced = path.replace('_', ' ').replace('/', ' ');
        if (!spaced.equals(path)) {
            best = Math.max(best, match(query, spaced));
        }
        String displayName = localizedResourceName(resource);
        if (!displayName.isEmpty()) {
            best = Math.max(best, match(query, displayName));
        }
        if (best >= 0) {
            return best;
        }
        if (query.indexOf(' ') >= 0) {
            String[] tokens = query.split("\\s+");
            String combined = lower(id) + " " + lower(spaced) + (displayName.isEmpty() ? "" : " " + lower(displayName));
            int tokenScore = scoreSubstring;
            for (String token : tokens) {
                if (token.isEmpty()) {
                    continue;
                }
                if (!combined.contains(token)) {
                    return -1;
                }
                tokenScore -= 8;
            }
            return Math.max(100, tokenScore);
        }
        return -1;
    }

    private static String localizedResourceName(StackKey resource) {
        try {
            ContentStack<?, ?> stack = CoPilotPaint.stackOf(resource, 1L);
            if (stack == null || stack.isEmpty()) {
                return "";
            }
            Component name = CoPilotPaint.stackName(stack, Component.empty());
            return name == null ? "" : name.getString();
        } catch (RuntimeException | LinkageError unavailable) {
            return "";
        }
    }

    private static List<PaletteItem> modItems(String rawQuery, @Nullable CompiledRecipeGraph graph) {
        if (rawQuery.isEmpty()) {
            return List.of();
        }
        String namespace = lower(rawQuery);
        List<PaletteItem> items = new ArrayList<>();
        items.add(
            modRuleItem(
                namespace,
                resolveFormatted(CirrusLangs.Workbench.Palette.modPrefer, "Prefer @%s", namespace),
                modPreferPrefix,
                30
            )
        );
        items.add(
            modRuleItem(
                namespace,
                resolveFormatted(CirrusLangs.Workbench.Palette.modPenalize, "Penalize @%s", namespace),
                modPenalizePrefix,
                20
            )
        );
        items.add(
            modRuleItem(
                namespace,
                resolveFormatted(CirrusLangs.Workbench.Palette.modBan, "Ban @%s", namespace),
                modBanPrefix,
                10
            )
        );
        if (graph == null) {
            return items;
        }
        List<StackKey> exact = new ArrayList<>();
        List<StackKey> prefixed = new ArrayList<>();
        for (StackKey resource : graph.allProducibleResources()) {
            String candidate = namespaceOf(resource);
            if (candidate.equals(namespace)) {
                exact.add(resource);
            } else if (candidate.startsWith(namespace)) {
                prefixed.add(resource);
            }
        }
        for (StackKey resource : exact.isEmpty() ? prefixed : exact) {
            items.add(targetItem(resource, resourceBase, categoryResource));
        }
        return items;
    }

    private static PaletteItem modRuleItem(String namespace, String displayText, String commandPrefix, int rankBonus) {
        String commandId = commandPrefix + namespace;
        return new PaletteItem(
            commandItemPrefix + commandId,
            categoryCommand,
            displayText,
            null,
            null,
            modRuleBase + rankBonus,
            new PaletteAction.RunCommand(commandId),
            null
        );
    }

    private static List<PaletteItem> commandItems(String rawQuery) {
        String query = lower(rawQuery);
        List<PaletteItem> items = new ArrayList<>(commands.size());
        for (int i = 0; i < commands.size(); i++) {
            CommandSpec spec = commands.get(i);
            if (query.isEmpty()) {
                items.add(commandItem(spec, commandBase + commands.size() - i));
                continue;
            }
            int score = commandScore(query, spec);
            if (score >= 0) {
                items.add(commandItem(spec, commandBase + score));
            }
        }
        return items;
    }

    private static List<PaletteItem> frequentCommandItems(String query) {
        List<PaletteItem> items = new ArrayList<>(frequentCommandIds.size());
        for (String id : frequentCommandIds) {
            CommandSpec spec = commandsById.get(id);
            if (spec == null) {
                continue;
            }
            int score = commandScore(query, spec);
            if (score >= 0) {
                items.add(commandItem(spec, commandBase + score));
            }
        }
        return items;
    }

    private static List<PaletteItem> feedbackItems(String rawBody, @Nullable CompiledRecipeGraph graph) {
        if (rawBody.isEmpty()) {
            return List.of();
        }
        String[] tokens = rawBody.split("\\s+", 2);
        String verb = lower(tokens[0]);
        String argument = tokens.length > 1 ? tokens[1].trim() : "";
        if (verb.isEmpty() || argument.isEmpty()) {
            return List.of();
        }
        if (matchesVerb(verb, CirrusLangs.Workbench.Palette.verbOwn, "own")) {
            PaletteItem item = ownMachineItem(argument, graph);
            return item == null ? List.of() : List.of(item);
        }
        if (matchesVerb(verb, CirrusLangs.Workbench.Palette.verbFree, "free")) {
            PaletteItem item = freeResourceItem(argument, graph);
            return item == null ? List.of() : List.of(item);
        }
        return List.of();
    }

    private static @Nullable PaletteItem ownMachineItem(String argument, @Nullable CompiledRecipeGraph graph) {
        StackKey key = resolveResource(argument, graph);
        if (key == null) {
            return null;
        }
        MachineEntry machine = MachineEntry.fromKey(key);
        DeclareOwnedMachineFeedback feedback = new DeclareOwnedMachineFeedback(machine, 1, false);
        return new PaletteItem(
            feedbackItemPrefix + "own:" + machine.canonicalKey(),
            categoryCommand,
            resolveFormatted(CirrusLangs.Workbench.Palette.feedbackOwn, "own 1\u00d7 %s", key.displayId()),
            null,
            key,
            commandBase + scoreExact,
            new PaletteAction.ApplyFeedback(feedback),
            null
        );
    }

    private static @Nullable PaletteItem freeResourceItem(String argument, @Nullable CompiledRecipeGraph graph) {
        StackKey resource = resolveResource(argument, graph);
        if (resource == null) {
            return null;
        }
        GuidanceRule rule = new ResourceRule(
            "session.free:" + resource.canonicalKey(),
            GuidanceScope.session,
            RuleStrength.hardPin,
            resource,
            true
        );
        return new PaletteItem(
            feedbackItemPrefix + "free:" + resource.canonicalKey(),
            categoryCommand,
            resolveFormatted(CirrusLangs.Workbench.Palette.feedbackFree, "free %s", resource.displayId()),
            null,
            resource,
            commandBase + scoreExact,
            new PaletteAction.ApplyFeedback(new ApplyRulesFeedback(List.of(rule), false)),
            null
        );
    }

    private static PaletteItem targetItem(StackKey resource, int score, String categoryKey) {
        return new PaletteItem(
            resourceItemPrefix + resource.canonicalKey(),
            categoryKey,
            resource.displayId(),
            null,
            resource,
            score,
            new PaletteAction.SetTarget(resource),
            new PaletteAction.AddToBasket(resource)
        );
    }

    private static PaletteItem commandItem(CommandSpec spec, int score) {
        return new PaletteItem(
            commandItemPrefix + spec.id(),
            categoryCommand,
            resolveTranslation(spec.label(), spec.englishLabel()),
            null,
            null,
            score,
            new PaletteAction.RunCommand(spec.id()),
            null
        );
    }

    private static int commandScore(String query, CommandSpec spec) {
        if (query.isEmpty()) {
            return 0;
        }
        String translatedLabel = resolveTranslation(spec.label(), spec.englishLabel());
        String translatedKeywords = resolveTranslation(spec.keywords(), "");
        int best = match(query, spec.id());
        best = Math.max(best, match(query, translatedLabel));
        if (!translatedLabel.equalsIgnoreCase(spec.englishLabel())) {
            best = Math.max(best, match(query, spec.englishLabel()));
        }
        if (!translatedKeywords.isEmpty()) {
            for (String keyword : splitKeywords(translatedKeywords)) {
                best = Math.max(best, match(query, keyword));
            }
        }
        for (String keyword : spec.englishKeywords()) {
            best = Math.max(best, match(query, keyword));
        }
        if (best >= 0) {
            return best;
        }
        if (query.indexOf(' ') >= 0) {
            String[] tokens = query.split("\\s+");
            StringBuilder combined = new StringBuilder();
            combined.append(lower(spec.id())).append(' ').append(lower(translatedLabel)).append(' ')
                    .append(lower(spec.englishLabel()));
            if (!translatedKeywords.isEmpty()) {
                combined.append(' ').append(lower(translatedKeywords));
            }
            for (String keyword : spec.englishKeywords()) {
                combined.append(' ').append(lower(keyword));
            }
            String haystack = combined.toString();
            int tokenScore = scoreSubstring;
            for (String token : tokens) {
                if (token.isEmpty()) {
                    continue;
                }
                if (!haystack.contains(token)) {
                    return -1;
                }
                tokenScore -= 8;
            }
            return Math.max(100, tokenScore);
        }
        return -1;
    }

    private static boolean matchesVerb(String loweredVerb, LangEntry verbEntry, String englishFallback) {
        if (loweredVerb.equals(englishFallback)) {
            return true;
        }
        String translated = resolveTranslation(verbEntry, "");
        if (translated.isEmpty()) {
            return false;
        }
        for (String alias : splitKeywords(translated)) {
            if (lower(alias).equals(loweredVerb)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> splitKeywords(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String[] parts = keywordSplitter.split(raw.trim());
        List<String> out = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (!part.isEmpty()) {
                out.add(part);
            }
        }
        return out;
    }

    private static String resolveTranslation(LangEntry entry, String fallback) {
        try {
            Language lang = Language.getInstance();
            String key = entry.key();
            if (lang != null && lang.has(key)) {
                return lang.getOrDefault(key, fallback);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit test without Minecraft Language initialized.
        }
        return fallback;
    }

    private static String resolveFormatted(LangEntry entry, String englishFormat, Object... args) {
        String pattern = resolveTranslation(entry, englishFormat);
        try {
            return String.format(Locale.ROOT, pattern, args);
        } catch (IllegalFormatException ignored) {
            return String.format(Locale.ROOT, englishFormat, args);
        }
    }

    private static int match(String query, String haystack) {
        if (query.isEmpty()) {
            return 0;
        }
        String lowered = lower(haystack);
        if (lowered.equals(query)) {
            return scoreExact;
        }
        if (lowered.startsWith(query)) {
            return scorePrefix;
        }
        int index = lowered.indexOf(query);
        if (index < 0) {
            return -1;
        }
        return scoreSubstring - Math.min(index, scoreSubstringDecayCap);
    }

    private static String stepSearchText(PlanStep step) {
        StringBuilder text = new StringBuilder(step.stepId());
        switch (step) {
            case AcquireStep acquire -> text.append(' ').append(acquire.resource().displayId());
            case ProvisionMachineStep provision -> text.append(' ').append(provision.machine().canonicalKey());
            case SetupLineStep setup -> text.append(' ').append(setup.systemId()).append(' ')
                    .append(setup.primaryMachine().canonicalKey()).append(' ').append(setup.targetOutput().displayId());
            case CraftStep craft -> {
                text.append(' ').append(craft.recipeKey().shortString());
                craft.recipeKey().explicitRecipeId().ifPresent(id -> text.append(' ').append(id));
                craft.chosenMachine().ifPresent(machine -> text.append(' ').append(machine.canonicalKey()));
            }
            case ConvertStep convert -> text.append(' ').append(convert.conversionRecipeKey().shortString());
            case LinePullStep pull ->
                text.append(' ').append(pull.resource().displayId()).append(' ').append(pull.lineId());
            case CycleLoopStep loop -> {
                text.append(' ').append(loop.macroKey().macroId());
                for (CraftStep inner : loop.singleIterationTemplate()) {
                    text.append(' ').append(inner.recipeKey().shortString());
                    inner.chosenMachine().ifPresent(machine -> text.append(' ').append(machine.canonicalKey()));
                }
            }
        }
        return text.toString();
    }

    private static @Nullable StackKey stepIconResource(PlanStep step) {
        return switch (step) {
            case AcquireStep acquire -> acquire.resource();
            case LinePullStep pull -> pull.resource();
            case SetupLineStep setup -> setup.targetOutput();
            case ProvisionMachineStep provision -> provision.machine().contentKey().orElse(null);
            case CraftStep craft -> null;
            case ConvertStep convert -> null;
            case CycleLoopStep loop -> null;
        };
    }

    private static @Nullable StackKey resolveResource(String token, @Nullable CompiledRecipeGraph graph) {
        String raw = token.trim();
        if (raw.isEmpty()) {
            return null;
        }
        if (graph != null) {
            String lowerRaw = lower(raw);
            String suffix = raw.indexOf(':') >= 0 ? null : (":" + lowerRaw);
            StackKey best = null;
            for (StackKey resource : graph.allProducibleResources()) {
                String disp = lower(resource.displayId());
                if (disp.equals(lowerRaw) || (suffix != null && disp.endsWith(suffix))) {
                    if (best == null || resource.compareTo(best) < 0) {
                        best = resource;
                    }
                }
            }
            if (best != null) {
                return best;
            }
        }
        ResourceLocation loc = ResourceLocation.tryParse(raw.indexOf(':') >= 0 ? raw : "minecraft:" + raw);
        if (loc == null) {
            return null;
        }
        var item = BuiltInRegistries.ITEM.getOptional(loc);
        if (item.isPresent()) {
            return StackKey.ofItem(item.get());
        }
        return BuiltInRegistries.FLUID.getOptional(loc).map(StackKey::ofFluid).orElse(null);
    }

    private static String namespaceOf(StackKey resource) {
        ResourceLocation loc = resource.location();
        if (loc != null) {
            return lower(loc.getNamespace());
        }
        String id = resource.displayId();
        int separator = id.indexOf(':');
        return separator <= 0 ? "" : lower(id.substring(0, separator));
    }

    private static List<PaletteItem> finalizeItems(List<PaletteItem> items, int limit) {
        Map<String, PaletteItem> unique = new LinkedHashMap<>();
        for (PaletteItem item : items) {
            unique.putIfAbsent(item.id(), item);
        }
        List<PaletteItem> ordered = new ArrayList<>(unique.values());
        ordered.sort(resultOrder);
        if (ordered.size() > limit) {
            ordered = ordered.subList(0, limit);
        }
        return List.copyOf(ordered);
    }

    private static String lower(@Nullable String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static Map<String, CommandSpec> indexCommands() {
        Map<String, CommandSpec> index = new LinkedHashMap<>();
        for (CommandSpec spec : commands) {
            index.put(spec.id(), spec);
        }
        return Map.copyOf(index);
    }

    private static CommandSpec command(
        String id,
        LangEntry label,
        LangEntry keywords,
        String englishLabel,
        String... englishKeywords
    ) {
        return new CommandSpec(id, label, keywords, englishLabel, List.of(englishKeywords));
    }

    private record CommandSpec(
        String id,
        LangEntry label,
        LangEntry keywords,
        String englishLabel,
        List<String> englishKeywords
    ) {}
}
