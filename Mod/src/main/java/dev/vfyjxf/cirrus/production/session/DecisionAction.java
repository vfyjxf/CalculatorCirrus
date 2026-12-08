package dev.vfyjxf.cirrus.production.session;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.EcosystemStance;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot.WorldDomainKey;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery.ObjectiveProfile;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Explicit, auditable one-click action applied to a {@link ProductionSession}'s belief ledger.
 *
 * <p>Every UI decision card button, wormhole toggle, facility confirmation, ecosystem stance,
 * base supply boundary, world-domain gate, atomic batch cluster confirmation, and ledger revert
 * button maps 1:1 to a {@link DecisionAction}.
 */
public record DecisionAction(
    ActionKind kind,
    String label,
    @Nullable StackKey resource,
    @Nullable String targetId,
    @Nullable Namespace systemId,
    @Nullable CompiledRecipeKey recipeKey,
    long quantity,
    String note,
    List<DecisionAction> subActions
) {

    public enum ActionKind {
        confirmWorldSource,
        blockWorldSource,
        banResource,
        setOwnedStock,
        confirmOwnedFacility,
        setBaseSupply,
        removeBaseSupply,
        enableWormhole,
        disableWormhole,
        preferSystem,
        avoidSystem,
        setEcosystemStance,
        setWorldDomainAccess,
        preferResource,
        setObjectiveProfile,
        pinRecipe,
        banRecipe,
        removeBeliefEntry,
        batch
    }

    public DecisionAction(
        ActionKind kind,
        String label,
        @Nullable StackKey resource,
        @Nullable String targetId,
        @Nullable Namespace systemId,
        @Nullable CompiledRecipeKey recipeKey,
        long quantity,
        String note
    ) {
        this(kind, label, resource, targetId, systemId, recipeKey, quantity, note, List.of());
    }

    public DecisionAction {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(note, "note");
        subActions = subActions == null ? List.of() : List.copyOf(subActions);
    }

    public static DecisionAction confirmWorldSource(StackKey resource, String note) {
        Objects.requireNonNull(resource, "resource");
        return new DecisionAction(
            ActionKind.confirmWorldSource,
            "Mark world-obtainable: " + resource.displayId(),
            resource,
            null,
            null,
            null,
            1L,
            note
        );
    }

    public static DecisionAction banResource(StackKey resource, String note) {
        Objects.requireNonNull(resource, "resource");
        return new DecisionAction(
            ActionKind.banResource,
            "Don't use: " + resource.displayId(),
            resource,
            null,
            null,
            null,
            1L,
            note
        );
    }

    public static DecisionAction setOwnedStock(StackKey resource, long quantity, String note) {
        Objects.requireNonNull(resource, "resource");
        return new DecisionAction(
            ActionKind.setOwnedStock,
            "Set stock " + resource.displayId() + " x" + quantity,
            resource,
            null,
            null,
            null,
            Math.max(0L, quantity),
            note
        );
    }

    public static DecisionAction confirmOwnedFacility(StackKey facility, int count, String note) {
        Objects.requireNonNull(facility, "facility");
        return new DecisionAction(
            ActionKind.confirmOwnedFacility,
            "I own " + facility.displayId() + " x" + Math.max(1, count),
            facility,
            null,
            null,
            null,
            Math.max(1, count),
            note
        );
    }

    public static DecisionAction enableWormhole(String wormholeId, String note) {
        Objects.requireNonNull(wormholeId, "wormholeId");
        return new DecisionAction(
            ActionKind.enableWormhole,
            "Enable wormhole: " + wormholeId,
            null,
            wormholeId,
            null,
            null,
            1L,
            note
        );
    }

    public static DecisionAction disableWormhole(String wormholeId) {
        Objects.requireNonNull(wormholeId, "wormholeId");
        return new DecisionAction(
            ActionKind.disableWormhole,
            "Disable wormhole: " + wormholeId,
            null,
            wormholeId,
            null,
            null,
            0L,
            "Disabled by player"
        );
    }

    public static DecisionAction pinRecipe(CompiledRecipeKey recipeKey, String note) {
        Objects.requireNonNull(recipeKey, "recipeKey");
        return new DecisionAction(
            ActionKind.pinRecipe,
            "Pin recipe: " + recipeKey.shortString(),
            null,
            null,
            null,
            recipeKey,
            1L,
            note
        );
    }

    public static DecisionAction banRecipe(CompiledRecipeKey recipeKey, String note) {
        Objects.requireNonNull(recipeKey, "recipeKey");
        return new DecisionAction(
            ActionKind.banRecipe,
            "Ban recipe: " + recipeKey.shortString(),
            null,
            null,
            null,
            recipeKey,
            1L,
            note
        );
    }

    public static DecisionAction preferSystem(Namespace systemId, String note) {
        Objects.requireNonNull(systemId, "systemId");
        return new DecisionAction(
            ActionKind.preferSystem,
            "Prefer system: " + systemId,
            null,
            null,
            systemId,
            null,
            1L,
            note
        );
    }

    public static DecisionAction avoidSystem(Namespace systemId, String note) {
        Objects.requireNonNull(systemId, "systemId");
        return new DecisionAction(
            ActionKind.avoidSystem,
            "Avoid system: " + systemId,
            null,
            null,
            systemId,
            null,
            1L,
            note
        );
    }

    public static DecisionAction removeBeliefEntry(String entryId) {
        Objects.requireNonNull(entryId, "entryId");
        return new DecisionAction(
            ActionKind.removeBeliefEntry,
            "Revert: " + entryId,
            null,
            entryId,
            null,
            null,
            0L,
            "Reverted from belief ledger"
        );
    }

    public static DecisionAction setBaseSupply(StackKey resource, String note) {
        Objects.requireNonNull(resource, "resource");
        return new DecisionAction(
            ActionKind.setBaseSupply,
            "Base supply (unlimited): " + resource.displayId(),
            resource,
            null,
            null,
            null,
            1L,
            note
        );
    }

    public static DecisionAction removeBaseSupply(StackKey resource, String note) {
        Objects.requireNonNull(resource, "resource");
        return new DecisionAction(
            ActionKind.removeBaseSupply,
            "Remove base supply: " + resource.displayId(),
            resource,
            null,
            null,
            null,
            0L,
            note
        );
    }

    public static DecisionAction setEcosystemStance(String modNamespace, EcosystemStance stance, String note) {
        Objects.requireNonNull(modNamespace, "modNamespace");
        Objects.requireNonNull(stance, "stance");
        return new DecisionAction(
            ActionKind.setEcosystemStance,
            "Ecosystem " + modNamespace + " -> " + stance.name(),
            null,
            modNamespace + "=" + stance.name(),
            null,
            null,
            stance.ordinal(),
            note
        );
    }

    public static DecisionAction setWorldDomainAccess(WorldDomainKey domainKey, boolean allowed, String note) {
        Objects.requireNonNull(domainKey, "domainKey");
        return new DecisionAction(
            ActionKind.setWorldDomainAccess,
            (allowed ? "Unlock world domain: " : "Block world domain: ") + domainKey.encodedId(),
            null,
            domainKey.encodedId(),
            null,
            null,
            allowed ? 1L : 0L,
            note
        );
    }

    public static DecisionAction preferResource(StackKey resource, String note) {
        Objects.requireNonNull(resource, "resource");
        return new DecisionAction(
            ActionKind.preferResource,
            "Prefer material family: " + resource.displayId(),
            resource,
            null,
            null,
            null,
            1L,
            note
        );
    }

    public static DecisionAction setObjectiveProfile(ObjectiveProfile profile, String note) {
        Objects.requireNonNull(profile, "profile");
        return new DecisionAction(
            ActionKind.setObjectiveProfile,
            "Switch intent: " + profile.name(),
            null,
            profile.name(),
            null,
            null,
            profile.ordinal(),
            note
        );
    }

    public static DecisionAction batch(String label, List<DecisionAction> actions, String note) {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(actions, "actions");
        return new DecisionAction(
            ActionKind.batch,
            label,
            null,
            null,
            null,
            null,
            actions.size(),
            note,
            List.copyOf(actions)
        );
    }

    /**
     * Generates clean one-click player confirmation options for any solver {@link BlockerDecision}.
     */
    public static List<DecisionAction> optionsForBlocker(BlockerDecision blocker) {
        Objects.requireNonNull(blocker, "blocker");
        List<DecisionAction> options = new ArrayList<>(3);
        switch (blocker.kind()) {
            case wormholeGate -> {
                if (blocker.wormholeId() != null) {
                    options.add(
                        enableWormhole(
                            blocker.wormholeId(),
                            "Unlocked from blocker card: " + blocker.decisionId()
                        )
                    );
                }
            }
            case unownedFacilityChain -> {
                if (!blocker.involvedResources().isEmpty()) {
                    StackKey fac = blocker.involvedResources().getFirst();
                    options.add(
                        confirmOwnedFacility(
                            fac,
                            1,
                            "Confirmed facility from blocker card: " + blocker.decisionId()
                        )
                    );
                    options.add(
                        confirmWorldSource(
                            fac,
                            "Marked world-obtainable from blocker card: " + blocker.decisionId()
                        )
                    );
                    options.add(
                        banResource(
                            fac,
                            "Excluded facility from blocker card: " + blocker.decisionId()
                        )
                    );
                }
            }
            case unreachableSourceScc -> {
                if (!blocker.involvedResources().isEmpty()) {
                    StackKey rep = blocker.involvedResources().getFirst();
                    long suggestedQty = Math.max(1L, Math.round(Math.ceil(blocker.assumedMacroAmount())));
                    options.add(
                        confirmWorldSource(
                            rep,
                            "Confirmed world source from blocker card: " + blocker.decisionId()
                        )
                    );
                    options.add(
                        setOwnedStock(
                            rep,
                            suggestedQty,
                            "Declared stock from blocker card: " + blocker.decisionId()
                        )
                    );
                    options.add(
                        banResource(
                            rep,
                            "Excluded route from blocker card: " + blocker.decisionId()
                        )
                    );
                }
            }
            case mandatoryBreederSeed -> {
                if (!blocker.involvedResources().isEmpty()) {
                    StackKey seed = blocker.involvedResources().getFirst();
                    options.add(
                        setOwnedStock(
                            seed,
                            1L,
                            "Provided starter seed from blocker card: " + blocker.decisionId()
                        )
                    );
                    options.add(
                        confirmWorldSource(
                            seed,
                            "Marked starter seed world-obtainable: " + blocker.decisionId()
                        )
                    );
                    options.add(
                        banResource(
                            seed,
                            "Excluded breeder cycle from blocker card: " + blocker.decisionId()
                        )
                    );
                }
            }
            case coRequiredCluster -> {
                List<StackKey> members = blocker.involvedResources();
                if (!members.isEmpty()) {
                    boolean facCluster = blocker.decisionId().startsWith("cluster_fac:");
                    List<DecisionAction> confirmAll = new ArrayList<>(members.size());
                    List<DecisionAction> banAll = new ArrayList<>(members.size());
                    for (StackKey key : members) {
                        if (facCluster) {
                            confirmAll.add(confirmOwnedFacility(key, 1, "Cluster confirm: " + blocker.decisionId()));
                        } else {
                            confirmAll.add(confirmWorldSource(key, "Cluster confirm: " + blocker.decisionId()));
                        }
                        banAll.add(banResource(key, "Cluster exclude: " + blocker.decisionId()));
                    }
                    String lead = members.getFirst().displayId();
                    options.add(
                        batch(
                            (facCluster ? "I own all " : "Mark all ") + members.size()
                                    + (facCluster ? " facilities (" : " sources (") + lead + ", ...)",
                            confirmAll,
                            "Atomic cluster confirmation: " + blocker.decisionId()
                        )
                    );
                    if (facCluster) {
                        options.add(
                            confirmOwnedFacility(
                                members.getFirst(),
                                1,
                                "Confirm lead facility: " + blocker.decisionId()
                            )
                        );
                    } else {
                        options.add(
                            confirmWorldSource(
                                members.getFirst(),
                                "Confirm lead source: " + blocker.decisionId()
                            )
                        );
                    }
                    options.add(
                        batch(
                            "Don't use cluster (" + members.size() + " items)",
                            banAll,
                            "Atomic cluster exclusion: " + blocker.decisionId()
                        )
                    );
                }
            }
            case worldDomainGate -> {
                if (blocker.wormholeId() != null) {
                    WorldDomainKey domKey = WorldDomainKey.parseEncoded(blocker.wormholeId());
                    options.add(
                        setWorldDomainAccess(
                            domKey,
                            true,
                            "Unlocked world domain from gate: " + blocker.decisionId()
                        )
                    );
                    options.add(
                        setWorldDomainAccess(
                            domKey,
                            false,
                            "Blocked world domain from gate: " + blocker.decisionId()
                        )
                    );
                }
                if (!blocker.involvedResources().isEmpty()) {
                    StackKey rep = blocker.involvedResources().getFirst();
                    options.add(
                        confirmWorldSource(
                            rep,
                            "Confirmed specific source from gate: " + blocker.decisionId()
                        )
                    );
                }
            }
        }
        return List.copyOf(options);
    }
}
