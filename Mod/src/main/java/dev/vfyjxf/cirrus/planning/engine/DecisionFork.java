package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Structured human-in-the-loop decision fork surfaced either as a non-blocking highlight on a
 * solved plan graph or as an interactive pause prompt when competing channel routes are close in
 * cost or an early-stop signal fires.
 *
 * <p>Every {@link DecisionOption} carries typed {@link DecisionWriteback} actions that commit the
 * user's choice directly back into Layer 2 {@link WorldPlanningProfile}.
 */
public record DecisionFork(
    ComponentStackKey forkResource,
    ComponentStackKey primaryTarget,
    ForkKind kind,
    List<DecisionOption> options
) {

    public DecisionFork(
        ComponentStackKey forkResource,
        ForkKind kind,
        List<DecisionOption> options
    ) {
        this(forkResource, forkResource, kind, options);
    }

    public enum ForkKind {
        /** Competing Pareto-optimal channel routes whose honest costs are within the closeness threshold. */
        closeChannelRoutes,
        /** Non-blocking structural alternative highlighted on the plan graph for optional manual override. */
        highlightedAlternative,
        /** Early-stop cut/time limit hit; user picks which competing branch to commit. */
        earlyStopChoice,
        /** Route relies on unpromoted/world-loot/mob-drop/hidden-time/exotic source vs standard crafting. */
        sourceBoundaryChoice,
        /** Winning route requires provisioning many new facilities; confirm ownership or lighter route. */
        facilityReadinessCheck,
        /** Minimal unreachable resource/cycle source SCC blocking target; ask whether obtainable in world. */
        unreachableResourceBlocker,
        /** Minimal unreachable facility/channel source SCC blocking target; ask whether owned/buildable. */
        unreachableFacilityBlocker
    }

    /**
     * Typed writeback action committing a human decision into a {@link WorldPlanningProfile}.
     */
    public sealed interface DecisionWriteback
            permits DecisionWriteback.PinRoute,
            DecisionWriteback.DeclareChannelsOwned,
            DecisionWriteback.BanRoute,
            DecisionWriteback.PreferSystem,
            DecisionWriteback.OptInExoticSystem,
            DecisionWriteback.PromoteBaseSource,
            DecisionWriteback.DismissBlocker {

        WorldPlanningProfile applyTo(WorldPlanningProfile profile);

        record PinRoute(
            CompiledRecipeKey chosenRecipe,
            List<CompiledRecipeKey> rejectedCompetitors
        ) implements DecisionWriteback {
            public PinRoute {
                Objects.requireNonNull(chosenRecipe, "chosenRecipe");
                Objects.requireNonNull(rejectedCompetitors, "rejectedCompetitors");
                rejectedCompetitors = List.copyOf(rejectedCompetitors);
            }

            @Override
            public WorldPlanningProfile applyTo(WorldPlanningProfile profile) {
                WorldPlanningProfile.Builder b = profile.toBuilder().pinRecipe(chosenRecipe);
                for (CompiledRecipeKey rejected : rejectedCompetitors) {
                    if (!rejected.equals(chosenRecipe)) {
                        b.banRecipe(rejected);
                    }
                }
                return b.build();
            }
        }

        record DeclareChannelsOwned(List<ReusableChannel> channels) implements DecisionWriteback {
            public DeclareChannelsOwned {
                Objects.requireNonNull(channels, "channels");
                channels = List.copyOf(channels);
            }

            @Override
            public WorldPlanningProfile applyTo(WorldPlanningProfile profile) {
                WorldPlanningProfile.Builder b = profile.toBuilder();
                for (ReusableChannel ch : channels) {
                    switch (ch) {
                        case ReusableChannel.MachineChannel mc -> {
                            b.ownMachineCapability(mc.capability(), 1);
                            if (!mc.compatibleMachines().isEmpty()) {
                                b.ownMachine(mc.compatibleMachines().get(0), 1);
                            }
                        }
                        case ReusableChannel.CatalystChannel cc -> {
                            if (!cc.candidates().isEmpty()) {
                                b.ownCatalyst(cc.candidates().get(0), cc.demandSpec().requiredUnitsPerCraft());
                            }
                        }
                        case ReusableChannel.ContainerChannel container ->
                            b.ownCatalyst(container.container(), container.demandSpec().requiredUnitsPerCraft());
                        case ReusableChannel.SeedChannel seed -> b.ownCatalyst(seed.seed(), seed.minSeedCount());
                    }
                }
                return b.build();
            }
        }

        record BanRoute(CompiledRecipeKey rejectedRecipe) implements DecisionWriteback {
            public BanRoute {
                Objects.requireNonNull(rejectedRecipe, "rejectedRecipe");
            }

            @Override
            public WorldPlanningProfile applyTo(WorldPlanningProfile profile) {
                return profile.toBuilder().banRecipe(rejectedRecipe).build();
            }
        }

        record PreferSystem(Namespace preferredSystem, List<Namespace> bannedSystems) implements DecisionWriteback {
            public PreferSystem {
                Objects.requireNonNull(preferredSystem, "preferredSystem");
                Objects.requireNonNull(bannedSystems, "bannedSystems");
                bannedSystems = List.copyOf(bannedSystems);
            }

            @Override
            public WorldPlanningProfile applyTo(WorldPlanningProfile profile) {
                WorldPlanningProfile.Builder b = profile.toBuilder().preferSystem(preferredSystem);
                for (Namespace banned : bannedSystems) {
                    if (!banned.equals(preferredSystem)) {
                        b.banSystem(banned);
                    }
                }
                return b.build();
            }
        }

        record OptInExoticSystem(Namespace systemId) implements DecisionWriteback {
            public OptInExoticSystem {
                Objects.requireNonNull(systemId, "systemId");
            }

            @Override
            public WorldPlanningProfile applyTo(WorldPlanningProfile profile) {
                return profile.toBuilder().optInExoticSystem(systemId).build();
            }
        }

        record PromoteBaseSource(ComponentStackKey resource) implements DecisionWriteback {
            public PromoteBaseSource {
                Objects.requireNonNull(resource, "resource");
            }

            @Override
            public WorldPlanningProfile applyTo(WorldPlanningProfile profile) {
                return profile.toBuilder().promoteBaseSource(resource).build();
            }
        }

        record DismissBlocker(ComponentStackKey subject) implements DecisionWriteback {
            public DismissBlocker {
                Objects.requireNonNull(subject, "subject");
            }

            @Override
            public WorldPlanningProfile applyTo(WorldPlanningProfile profile) {
                return profile;
            }
        }
    }

    public record DecisionOption(
        CompiledRecipeKey representativeRecipe,
        Namespace systemId,
        List<ReusableChannel> requiredChannels,
        List<ReusableChannel> unownedChannelsToBuild,
        double totalHonestCost,
        double materialAndStepCost,
        double newChannelSetupCost,
        double relativeGapToBest,
        Map<ComponentStackKey, Long> keyBaseMaterials,
        Map<ComponentStackKey, Long> baseMaterialDelta,
        List<ComponentStackKey> unpromotedLeafSources,
        boolean usesHiddenTimeOrExotic,
        int craftStepCount,
        DecisionWriteback primaryWriteback,
        List<DecisionWriteback> alternateWritebacks
    ) {
        public DecisionOption(
            CompiledRecipeKey representativeRecipe,
            Namespace systemId,
            List<ReusableChannel> requiredChannels,
            List<ReusableChannel> unownedChannelsToBuild,
            double totalHonestCost,
            double materialAndStepCost,
            double newChannelSetupCost,
            double relativeGapToBest,
            Map<ComponentStackKey, Long> keyBaseMaterials,
            DecisionWriteback primaryWriteback,
            List<DecisionWriteback> alternateWritebacks
        ) {
            this(
                representativeRecipe,
                systemId,
                requiredChannels,
                unownedChannelsToBuild,
                totalHonestCost,
                materialAndStepCost,
                newChannelSetupCost,
                relativeGapToBest,
                keyBaseMaterials,
                Map.of(),
                List.of(),
                false,
                0,
                primaryWriteback,
                alternateWritebacks
            );
        }

        public DecisionOption {
            Objects.requireNonNull(representativeRecipe, "representativeRecipe");
            Objects.requireNonNull(systemId, "systemId");
            Objects.requireNonNull(requiredChannels, "requiredChannels");
            Objects.requireNonNull(unownedChannelsToBuild, "unownedChannelsToBuild");
            Objects.requireNonNull(keyBaseMaterials, "keyBaseMaterials");
            Objects.requireNonNull(baseMaterialDelta, "baseMaterialDelta");
            Objects.requireNonNull(unpromotedLeafSources, "unpromotedLeafSources");
            Objects.requireNonNull(primaryWriteback, "primaryWriteback");
            Objects.requireNonNull(alternateWritebacks, "alternateWritebacks");
            requiredChannels = List.copyOf(requiredChannels);
            unownedChannelsToBuild = List.copyOf(unownedChannelsToBuild);
            keyBaseMaterials = Collections.unmodifiableMap(new LinkedHashMap<>(keyBaseMaterials));
            baseMaterialDelta = Collections.unmodifiableMap(new LinkedHashMap<>(baseMaterialDelta));
            unpromotedLeafSources = List.copyOf(unpromotedLeafSources);
            alternateWritebacks = List.copyOf(alternateWritebacks);
        }
    }

    public DecisionFork {
        Objects.requireNonNull(forkResource, "forkResource");
        Objects.requireNonNull(primaryTarget, "primaryTarget");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(options, "options");
        options = List.copyOf(options);
    }
}
