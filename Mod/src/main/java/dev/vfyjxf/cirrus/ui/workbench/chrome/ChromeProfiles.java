package dev.vfyjxf.cirrus.ui.workbench.chrome;

import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.planning.bridge.CirrusPlanningRuntime;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig;
import dev.vfyjxf.cirrus.planning.world.StrategyConfig.StrategyPreset;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfileStore;
import dev.vfyjxf.cirrus.ui.CirrusLangs;
import dev.vfyjxf.cirrus.util.CirrusNamespaces;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure composable strategy preset, weight, and budget conversions shared by workbench chrome widgets.
 */
public final class ChromeProfiles {

    public static final int weightAxes = 5;
    public static final double weightMin = 0.0;
    public static final double weightMax = 8.0;
    private static final double budgetScale = 2.0;
    private static final int planLimitStep = 2;

    public static final ResourceLocation balancedPresetId = ResourceLocation
            .fromNamespaceAndPath(CirrusNamespaces.internal, "balanced");
    public static final ResourceLocation oneOffPresetId = ResourceLocation
            .fromNamespaceAndPath(CirrusNamespaces.internal, "one_off_handcraft");
    public static final ResourceLocation fewMachinesPresetId = ResourceLocation
            .fromNamespaceAndPath(CirrusNamespaces.internal, "minimal_new_machines");
    public static final ResourceLocation saveMaterialsPresetId = ResourceLocation
            .fromNamespaceAndPath(CirrusNamespaces.internal, "minimal_raw_resources");
    public static final ResourceLocation stayAtBasePresetId = ResourceLocation
            .fromNamespaceAndPath(CirrusNamespaces.internal, "homebound");
    public static final ResourceLocation fewStepsPresetId = ResourceLocation
            .fromNamespaceAndPath(CirrusNamespaces.internal, "minimal_steps");

    public static final StrategyPreset balancedPreset = new StrategyPreset(
        balancedPresetId,
        PlanningProfile.defaultPresetName,
        StrategyConfig.balanced
    );
    public static final StrategyPreset oneOffPreset = new StrategyPreset(
        oneOffPresetId,
        "One-Off",
        StrategyConfig.builder()
                .allowBuildNewChannels(true)
                .newChannelSetupWeight(4.0)
                .materialWeight(0.85)
                .stepWeight(1.4)
                .build()
    );
    public static final StrategyPreset fewMachinesPreset = new StrategyPreset(
        fewMachinesPresetId,
        "Few Machines",
        StrategyConfig.builder()
                .allowBuildNewChannels(true)
                .newChannelSetupWeight(2.5)
                .build()
    );
    public static final StrategyPreset saveMaterialsPreset = new StrategyPreset(
        saveMaterialsPresetId,
        "Save Materials",
        StrategyConfig.builder()
                .allowBuildNewChannels(true)
                .materialWeight(3.0)
                .newChannelSetupWeight(0.5)
                .build()
    );
    public static final StrategyPreset stayAtBasePreset = new StrategyPreset(
        stayAtBasePresetId,
        "Stay at Base",
        StrategyConfig.builder()
                .allowBuildNewChannels(true)
                .materialWeight(2.5)
                .unpromotedBareLeafCost(1200.0)
                .build()
    );
    public static final StrategyPreset fewStepsPreset = new StrategyPreset(
        fewStepsPresetId,
        "Few Steps",
        StrategyConfig.builder()
                .allowBuildNewChannels(true)
                .stepWeight(3.0)
                .materialWeight(0.8)
                .build()
    );

    private static final List<StrategyPreset> builtInPresets = List.of(
        balancedPreset,
        oneOffPreset,
        fewMachinesPreset,
        saveMaterialsPreset,
        stayAtBasePreset,
        fewStepsPreset
    );

    private ChromeProfiles() {}

    /**
     * Returns the built-in solver planning modes supported by the active production solver.
     */
    public static List<StrategyPreset> availablePresets() {
        return builtInPresets;
    }

    public static boolean isPresetActive(StrategyPreset preset, @Nullable String currentId) {
        if (preset == null) {
            return false;
        }
        if (currentId == null || currentId.isBlank() || PlanningProfile.defaultPresetId.equals(currentId)) {
            return preset.id().equals(balancedPresetId);
        }
        return preset.id().toString().equals(currentId) || preset.id().getPath().equals(currentId);
    }

    public static Component presetLabel(StrategyPreset preset) {
        if (preset == null || preset.id().equals(balancedPresetId)) {
            return CirrusLangs.Workbench.Topbar.presetBalanced.get();
        }
        if (preset.id().equals(oneOffPresetId)) {
            return CirrusLangs.Workbench.Topbar.presetOneOff.get();
        }
        if (preset.id().equals(fewMachinesPresetId)) {
            return CirrusLangs.Workbench.Topbar.presetFewMachines.get();
        }
        if (preset.id().equals(saveMaterialsPresetId)) {
            return CirrusLangs.Workbench.Topbar.presetSaveMaterials.get();
        }
        if (preset.id().equals(stayAtBasePresetId)) {
            return CirrusLangs.Workbench.Topbar.presetStayAtBase.get();
        }
        if (preset.id().equals(fewStepsPresetId)) {
            return CirrusLangs.Workbench.Topbar.presetFewSteps.get();
        }
        return Component.literal(preset.displayName());
    }

    public static Component presetDescription(StrategyPreset preset) {
        if (preset == null || preset.id().equals(balancedPresetId)) {
            return CirrusLangs.Workbench.Topbar.presetBalancedDesc.get();
        }
        if (preset.id().equals(oneOffPresetId)) {
            return CirrusLangs.Workbench.Topbar.presetOneOffDesc.get();
        }
        if (preset.id().equals(fewMachinesPresetId)) {
            return CirrusLangs.Workbench.Topbar.presetFewMachinesDesc.get();
        }
        if (preset.id().equals(saveMaterialsPresetId)) {
            return CirrusLangs.Workbench.Topbar.presetSaveMaterialsDesc.get();
        }
        if (preset.id().equals(stayAtBasePresetId)) {
            return CirrusLangs.Workbench.Topbar.presetStayAtBaseDesc.get();
        }
        if (preset.id().equals(fewStepsPresetId)) {
            return CirrusLangs.Workbench.Topbar.presetFewStepsDesc.get();
        }
        return CirrusLangs.Workbench.Topbar.presetBalancedDesc.get();
    }

    private static boolean isBuiltInPresetId(ResourceLocation id) {
        for (StrategyPreset p : builtInPresets) {
            if (p.id().equals(id)) {
                return true;
            }
        }
        return false;
    }

    public static StrategyPreset findPresetById(@Nullable String presetId) {
        if (presetId == null
                || presetId.isBlank()
                || PlanningProfile.defaultPresetId.equals(presetId)
                || balancedPresetId.toString().equals(presetId)) {
            return balancedPreset;
        }
        for (StrategyPreset p : availablePresets()) {
            if (p.id().toString().equals(presetId) || p.id().getPath().equals(presetId)) {
                return p;
            }
        }
        return balancedPreset;
    }

    public static PlanningProfile forStrategyPreset(StrategyPreset preset, @Nullable PlanningProfile current) {
        Objects.requireNonNull(preset, "preset");
        PlanningProfile base = current == null ? PlanningProfile.defaultBalanced() : current;
        StrategyConfig cfg = preset.config();
        String profileId;
        if (preset.id().equals(balancedPresetId)) {
            profileId = PlanningProfile.defaultPresetId;
        } else if (isBuiltInPresetId(preset.id())) {
            profileId = preset.id().getPath();
        } else {
            profileId = preset.id().toString();
        }
        return new PlanningProfile(
            profileId,
            preset.displayName(),
            cfg,
            CostWeights.fromStrategy(cfg),
            base.modifiers(),
            Math.max(0.0, Math.min(1.0, cfg.closeCostRatioThreshold())),
            cfg.allowBuildNewChannels() ? Math.max(1, base.maxMachineRecursionDepth()) : 0,
            base.retainWorkingSeed()
        );
    }

    public static PlanningProfile withStrategy(@Nullable PlanningProfile current, StrategyConfig strategy) {
        Objects.requireNonNull(strategy, "strategy");
        PlanningProfile base = current == null ? PlanningProfile.defaultBalanced() : current;
        return base.withStrategy(strategy);
    }

    public static PlanningProfile withWeights(@Nullable PlanningProfile current, CostWeights weights) {
        Objects.requireNonNull(weights, "weights");
        PlanningProfile base = current == null ? PlanningProfile.defaultBalanced() : current;
        return base.withWeights(weights);
    }

    /**
     * Persists a user-defined composable strategy preset into the active {@link WorldPlanningProfileStore}.
     */
    public static StrategyPreset saveCustomPreset(String displayName, StrategyConfig config) {
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(config, "config");
        String cleanName = displayName.trim().isEmpty() ? "Custom" : displayName.trim();
        String path = sanitizePath(cleanName);
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(CirrusNamespaces.internal, "custom/" + path);
        StrategyPreset preset = new StrategyPreset(id, cleanName, config);
        WorldPlanningProfileStore store = resolveProfileStore();
        if (store != null) {
            WorldPlanningProfile updated = store.activeProfile().toBuilder()
                    .strategy(config)
                    .saveStrategyPreset(preset)
                    .build();
            store.putProfile(updated);
        }
        return preset;
    }

    public static double axisWeight(@Nullable CostWeights weights, int axis) {
        CostWeights source = weights == null ? CostWeights.balanced : weights;
        return switch (axis) {
            case 0 -> source.humanActiveWeight();
            case 1 -> source.passiveWaitWeight();
            case 2 -> source.machineSetupWeight();
            case 3 -> source.materialScarcityWeight();
            case 4 -> source.cognitiveFrictionWeight();
            default -> throw new IllegalArgumentException("axis must be in [0, 4], got " + axis);
        };
    }

    public static CostWeights replaceAxis(@Nullable CostWeights weights, int axis, double value) {
        double[] axes = new double[weightAxes];
        for (int index = 0; index < weightAxes; index++) {
            axes[index] = axisWeight(weights, index);
        }
        axes[axis] = clampWeight(value);
        return new CostWeights(axes[0], axes[1], axes[2], axes[3], axes[4]);
    }

    public static double clampWeight(double value) {
        if (!Double.isFinite(value)) {
            return weightMin;
        }
        return Math.max(weightMin, Math.min(weightMax, value));
    }

    public static PlanningBudget deepened(@Nullable PlanningBudget budget) {
        PlanningBudget base = budget == null ? PlanningBudget.defaultInteractive() : budget;
        Duration soft = scale(base.softTimeLimit());
        Duration hard = scale(base.hardTimeLimit());
        return new PlanningBudget(
            soft,
            hard,
            base.maxSubgraphNodes(),
            base.maxSubgraphRecipes(),
            base.maxReturnedPlans() + planLimitStep,
            base.maxDecisionPrompts(),
            base.enableMachineSetCoverRefinement(),
            base.enableBatchCouplingRefinement(),
            base.maxProducersPerResource(),
            base.searchWorkBudget()
        );
    }

    private static @Nullable WorldPlanningProfileStore resolveProfileStore() {
        return WorldPlanningProfileStore.mounted()
                .or(() -> CirrusPlanningRuntime.shared().map(CirrusPlanningRuntime::activeProfileStore))
                .orElse(null);
    }

    private static String sanitizePath(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char ch = lower.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-') {
                sb.append(ch);
            } else if (ch == ' ') {
                sb.append('_');
            }
        }
        return sb.isEmpty() ? "custom" : sb.toString();
    }

    private static Duration scale(Duration value) {
        long scaled = Math.max(1L, (long) (value.toMillis() * budgetScale));
        return Duration.ofMillis(scaled);
    }
}
