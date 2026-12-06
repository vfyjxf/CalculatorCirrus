package dev.vfyjxf.cirrus.planning.bridge;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOption;
import dev.vfyjxf.cirrus.api.planning.context.AcquisitionOracle;
import dev.vfyjxf.cirrus.api.planning.context.BaseBoundarySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.ContextAttributeView;
import dev.vfyjxf.cirrus.api.planning.context.FacilitySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.InventorySnapshot;
import dev.vfyjxf.cirrus.api.planning.context.PlanningBudget;
import dev.vfyjxf.cirrus.api.planning.context.PlanningContext;
import dev.vfyjxf.cirrus.api.planning.context.ProgressionState;
import dev.vfyjxf.cirrus.api.planning.cost.PlanningProfile;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.human.GuidanceRule;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceStore;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceView;
import dev.vfyjxf.cirrus.api.planning.model.StockLedger;
import dev.vfyjxf.cirrus.api.planning.model.TargetDemand;
import dev.vfyjxf.cirrus.api.planning.service.PlanningRequest;
import dev.vfyjxf.cirrus.api.planning.spi.BaseBoundaryProvider;
import dev.vfyjxf.cirrus.api.planning.spi.ContextContributor;
import dev.vfyjxf.cirrus.planning.core.cost.DefaultAcquisitionOracle;
import dev.vfyjxf.cirrus.planning.core.human.DefaultHumanGuidanceView;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Assembles extensible planning contexts from Cirrus StorageApi, WorldFacilityRegistry,
 * externalized DefaultDomainProfileProvider, and all registered plugin SPIs.
 */
public final class PlanningContextFactory {

    private static final int boundaryOracleCacheCapacity = 8;

    private final CompiledRecipeGraph graph;
    private volatile @Nullable DefaultAcquisitionOracle baseOracle;
    private final Map<BaseBoundarySnapshot, DefaultAcquisitionOracle> boundaryOracleCache = new LinkedHashMap<>(
        boundaryOracleCacheCapacity + 2,
        0.75f,
        true
    ) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<BaseBoundarySnapshot, DefaultAcquisitionOracle> eldest) {
            return size() > boundaryOracleCacheCapacity;
        }
    };

    public PlanningContextFactory(CompiledRecipeGraph graph) {
        this.graph = Objects.requireNonNull(graph, "graph");
    }

    public CompiledRecipeGraph graph() {
        return graph;
    }

    public DefaultAcquisitionOracle baseOracle() {
        DefaultAcquisitionOracle cached = baseOracle;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            cached = baseOracle;
            if (cached == null) {
                cached = new DefaultAcquisitionOracle(graph, DefaultDomainProfileProvider.defaultSnapshot(), null, true);
                baseOracle = cached;
            }
            return cached;
        }
    }

    public PlanningContext createContext(
        @Nullable Player player,
        @Nullable WorldFacilityRegistry facilityRegistry,
        @Nullable HumanGuidanceStore guidanceStore
    ) {
        return createContext(
            player,
            facilityRegistry,
            guidanceStore,
            StockLedger.empty,
            ProgressionState.overworldDefault,
            List.of(),
            List.of()
        );
    }

    public PlanningContext createContext(
        @Nullable Player player,
        @Nullable WorldFacilityRegistry facilityRegistry,
        @Nullable HumanGuidanceStore guidanceStore,
        StockLedger reserved,
        ProgressionState progression,
        List<GuidanceRule> sessionOverrides,
        List<GuidanceRule> queryOverrides
    ) {
        Objects.requireNonNull(reserved, "reserved");
        Objects.requireNonNull(progression, "progression");

        BaseBoundarySnapshot boundary = DefaultDomainProfileProvider.defaultSnapshot();
        InventorySnapshot inventory = StorageInventorySnapshotAdapter.capture(
            player,
            reserved,
            boundary.protectedRareResources()
        );
        FacilitySnapshot facilities = facilityRegistry != null
                ? facilityRegistry.facilitySnapshot()
                : FacilitySnapshot.empty;

        HumanGuidanceView guidance;
        if (guidanceStore != null) {
            guidance = guidanceStore.snapshotMergedView(
                sessionOverrides == null ? List.of() : sessionOverrides,
                queryOverrides == null ? List.of() : queryOverrides
            );
        } else {
            List<GuidanceRule> combined = new ArrayList<>();
            if (sessionOverrides != null) combined.addAll(sessionOverrides);
            if (queryOverrides != null) combined.addAll(queryOverrides);
            guidance = combined.isEmpty() ? DefaultHumanGuidanceView.empty() : DefaultHumanGuidanceView.of(combined);
        }

        // Merge plugin BaseBoundaryProviders and ContextContributors.
        PlanningExtensionRegistry ext = PlanningExtensionRegistry.instance();
        AcquisitionOracle lazyBaseOracle = (key, missingAmount, prog) -> baseOracle().assess(key, missingAmount, prog);
        PlanningContext prelim = new PlanningContext(
            inventory,
            facilities,
            boundary,
            lazyBaseOracle,
            guidance,
            progression,
            ContextAttributeView.empty
        );
        for (BaseBoundaryProvider provider : ext.baseProviders()) {
            try {
                boundary = boundary.mergeWith(provider.provide(graph, prelim));
            } catch (RuntimeException ignored) {}
        }

        ContextAttributeView.Builder attrBuilder = ContextAttributeView.builder();
        for (ContextContributor contributor : ext.contextContributors()) {
            try {
                contributor.contribute(attrBuilder, prelim);
            } catch (RuntimeException ignored) {}
        }
        ContextAttributeView attrs = attrBuilder.build();

        // Defer legacy DefaultAcquisitionOracle construction until assess() is actually invoked
        // (ProductionPlanningService uses Production v2 world truth directly and never calls assess(),
        // saving ~7 seconds per graph publish on 110k-recipe modpacks).
        BaseBoundarySnapshot finalBoundary = boundary;
        var estimators = ext.acquisitionEstimators();
        AcquisitionOracle lazyOracle = new AcquisitionOracle() {
            private volatile @Nullable AcquisitionOracle resolved;

            @Override
            public Optional<AcquisitionOption> assess(
                ComponentStackKey key,
                long missingAmount,
                ProgressionState prog
            ) {
                AcquisitionOracle target = resolved;
                if (target == null) {
                    DefaultAcquisitionOracle boundaryBase = oracleForBoundary(finalBoundary);
                    if (estimators.isEmpty()) {
                        target = guidance.allRules().isEmpty() ? boundaryBase : boundaryBase.withGuidance(guidance);
                    } else {
                        target = boundaryBase.withQueryContext(
                            guidance,
                            estimators,
                            prelim.withBaseBoundary(finalBoundary).withAttributes(attrs)
                        );
                    }
                    resolved = target;
                }
                return target.assess(key, missingAmount, prog);
            }
        };

        return new PlanningContext(inventory, facilities, finalBoundary, lazyOracle, guidance, progression, attrs);
    }

    private DefaultAcquisitionOracle oracleForBoundary(BaseBoundarySnapshot boundary) {
        DefaultAcquisitionOracle base = baseOracle();
        if (boundary.equals(base.baseBoundary())) {
            return base;
        }
        synchronized (boundaryOracleCache) {
            DefaultAcquisitionOracle cached = boundaryOracleCache.get(boundary);
            if (cached != null) {
                return cached;
            }
        }
        DefaultAcquisitionOracle built = new DefaultAcquisitionOracle(graph, boundary, null, true);
        synchronized (boundaryOracleCache) {
            boundaryOracleCache.put(boundary, built);
        }
        return built;
    }

    public PlanningRequest createRequest(
        ComponentStackKey target,
        long amount,
        @Nullable Player player,
        @Nullable WorldFacilityRegistry facilityRegistry,
        @Nullable HumanGuidanceStore guidanceStore
    ) {
        return createRequest(
            List.of(new TargetDemand(target, amount)),
            player,
            facilityRegistry,
            guidanceStore,
            PlanningProfile.defaultBalanced(),
            PlanningBudget.defaultInteractive()
        );
    }

    public PlanningRequest createRequest(
        List<TargetDemand> targets,
        @Nullable Player player,
        @Nullable WorldFacilityRegistry facilityRegistry,
        @Nullable HumanGuidanceStore guidanceStore,
        PlanningProfile profile,
        PlanningBudget budget
    ) {
        PlanningContext ctx = createContext(player, facilityRegistry, guidanceStore);
        return new PlanningRequest(targets, ctx, profile, budget);
    }

    public static InventorySnapshot excludeTargetStock(InventorySnapshot inventory, List<TargetDemand> targets) {
        if (inventory == null || targets == null || targets.isEmpty()) {
            return inventory == null ? InventorySnapshot.empty : inventory;
        }
        Set<ComponentStackKey> excluded = new HashSet<>(targets.size() * 2);
        for (TargetDemand target : targets) {
            excluded.add(target.resource());
        }
        return inventory.withoutResources(excluded);
    }
}
