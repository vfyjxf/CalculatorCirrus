package dev.vfyjxf.cirrus.production.session;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.solver.BlockerDecision;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Explicit, auditable one-click action applied to a {@link ProductionSession}'s belief ledger.
 *
 * <p>Every UI decision card button, wormhole toggle, facility confirmation, and ledger revert button
 * maps 1:1 to a {@link DecisionAction}.
 */
public record DecisionAction(
    ActionKind kind,
    String label,
    @Nullable ComponentStackKey resource,
    @Nullable String targetId,
    @Nullable Namespace systemId,
    @Nullable CompiledRecipeKey recipeKey,
    long quantity,
    String note
) {

    public enum ActionKind {
        confirmWorldSource,
        blockWorldSource,
        banResource,
        setOwnedStock,
        confirmOwnedFacility,
        enableWormhole,
        disableWormhole,
        preferSystem,
        avoidSystem,
        pinRecipe,
        banRecipe,
        removeBeliefEntry
    }

    public DecisionAction {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(note, "note");
    }

    public static DecisionAction confirmWorldSource(ComponentStackKey resource, String note) {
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

    public static DecisionAction banResource(ComponentStackKey resource, String note) {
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

    public static DecisionAction setOwnedStock(ComponentStackKey resource, long quantity, String note) {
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

    public static DecisionAction confirmOwnedFacility(ComponentStackKey facility, int count, String note) {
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
                    ComponentStackKey fac = blocker.involvedResources().getFirst();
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
                    ComponentStackKey rep = blocker.involvedResources().getFirst();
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
                    ComponentStackKey seed = blocker.involvedResources().getFirst();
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
        }
        return List.copyOf(options);
    }
}
