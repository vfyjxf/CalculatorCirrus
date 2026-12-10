package dev.vfyjxf.cirrus.production.refinement;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.TagCoverage;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Non-destructive polymorphism overlay attached to a {@link dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan}
 * by the post-solve refinement pipeline.
 *
 * <p>Every concrete witness {@link StackKey} and conservation invariant in the underlying plan
 * remains untouched; this overlay strictly certifies proven alternative members, lifted mapping
 * recipe families, mixing policies, and honest post-hoc tag coverage labels.
 */
public final class PlanPolymorphismOverlay {

    public static final PlanPolymorphismOverlay empty = new PlanPolymorphismOverlay(Map.of(), Map.of(), Map.of());

    /**
     * Structural mixing policy for a generalized resource domain.
     */
    public enum MixPolicy {
        /** Members of the domain may be freely mixed across slots and batches (e.g. planks for sticks). */
        mixable,
        /** Each individual batch must use a uniform member, though different batches may differ (e.g. 3 same-color wool -> 1 bed). */
        uniformPerBatch
    }

    /**
     * Proven set of equivalent resources centered on a concrete solved {@link #witness()}.
     */
    public record ResourceDomain(
        StackKey witness,
        List<StackKey> acceptedMembers,
        @Nullable TagCoverage tagCoverage,
        MixPolicy mixPolicy
    ) {
        public ResourceDomain {
            Objects.requireNonNull(witness, "witness");
            Objects.requireNonNull(acceptedMembers, "acceptedMembers");
            Objects.requireNonNull(mixPolicy, "mixPolicy");
            acceptedMembers = List.copyOf(acceptedMembers);
            if (acceptedMembers.isEmpty()) {
                throw new IllegalArgumentException("acceptedMembers must not be empty");
            }
        }

        public boolean isGeneralized() {
            return acceptedMembers.size() >= 2;
        }
    }

    /**
     * A concrete transient step lifted into a verified restriction of a compiled mapping recipe.
     */
    public record LiftedStepFamily(
        int transientStepIndex,
        int mappingId,
        CompiledRecipeKey witnessRecipe,
        int familySize,
        int axisInputSlotIndex,
        ResourceDomain inputDomain,
        ResourceDomain outputDomain,
        MixPolicy mixPolicy
    ) {
        public LiftedStepFamily {
            Objects.requireNonNull(witnessRecipe, "witnessRecipe");
            Objects.requireNonNull(inputDomain, "inputDomain");
            Objects.requireNonNull(outputDomain, "outputDomain");
            Objects.requireNonNull(mixPolicy, "mixPolicy");
            if (transientStepIndex < 0) {
                throw new IllegalArgumentException("transientStepIndex must be >= 0");
            }
            if (familySize < 2) {
                throw new IllegalArgumentException("familySize must be >= 2");
            }
        }
    }

    private final Map<StackKey, ResourceDomain> terminalAcquireDomains;
    private final Map<Integer, Map<Integer, ResourceDomain>> stepInputSlotDomains;
    private final Map<Integer, LiftedStepFamily> liftedSteps;

    public PlanPolymorphismOverlay(
        Map<StackKey, ResourceDomain> terminalAcquireDomains,
        Map<Integer, Map<Integer, ResourceDomain>> stepInputSlotDomains,
        Map<Integer, LiftedStepFamily> liftedSteps
    ) {
        Objects.requireNonNull(terminalAcquireDomains, "terminalAcquireDomains");
        Objects.requireNonNull(stepInputSlotDomains, "stepInputSlotDomains");
        Objects.requireNonNull(liftedSteps, "liftedSteps");
        this.terminalAcquireDomains = terminalAcquireDomains.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(terminalAcquireDomains));
        if (stepInputSlotDomains.isEmpty()) {
            this.stepInputSlotDomains = Map.of();
        } else {
            Map<Integer, Map<Integer, ResourceDomain>> copy = new LinkedHashMap<>(stepInputSlotDomains.size() * 2);
            for (Map.Entry<Integer, Map<Integer, ResourceDomain>> e : stepInputSlotDomains.entrySet()) {
                if (!e.getValue().isEmpty()) {
                    copy.put(e.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(e.getValue())));
                }
            }
            this.stepInputSlotDomains = copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy);
        }
        this.liftedSteps = liftedSteps.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(liftedSteps));
    }

    public Map<StackKey, ResourceDomain> terminalAcquireDomains() {
        return terminalAcquireDomains;
    }

    public @Nullable ResourceDomain acquireDomainOf(StackKey witness) {
        return terminalAcquireDomains.get(witness);
    }

    public Map<Integer, Map<Integer, ResourceDomain>> stepInputSlotDomains() {
        return stepInputSlotDomains;
    }

    public Map<Integer, ResourceDomain> inputSlotDomainsOf(int transientStepIndex) {
        return stepInputSlotDomains.getOrDefault(transientStepIndex, Map.of());
    }

    public Map<Integer, LiftedStepFamily> liftedSteps() {
        return liftedSteps;
    }

    public @Nullable LiftedStepFamily liftedStepOf(int transientStepIndex) {
        return liftedSteps.get(transientStepIndex);
    }

    public boolean isEmpty() {
        return terminalAcquireDomains.isEmpty() && stepInputSlotDomains.isEmpty() && liftedSteps.isEmpty();
    }
}
