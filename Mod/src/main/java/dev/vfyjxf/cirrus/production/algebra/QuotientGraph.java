package dev.vfyjxf.cirrus.production.algebra;

import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.MachineCapabilityId;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.tag.RecipeEvidenceTier;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.production.universe.RecipeOriginKind;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ContainerReturnSlot;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.tags.TagKey;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable algebraic quotient graph produced by {@link QuotientCompressor}.
 *
 * <p>Guarantees:
 * <ul>
 *     <li>Only strictly hand-craftable, channel-free, same-content-type reversible ratio cliques
 *         with bounded integer lattice span ({@code <= maxClassRatioSpan}) are merged — zero
 *         hidden machines and zero {@code long} overflow.</li>
 *     <li>All quotient stoichiometries are exact positive {@code long} integers expressed in each
 *         class's finest integer lattice unit.</li>
 *     <li>Multi-candidate input pools are represented as exact bipartite pool hubs preserving
 *         100% of held stock, modifiers, durability, and machines.</li>
 * </ul>
 */
public final class QuotientGraph {

    public record InternalConversion(
        int universeRecipeId,
        CompiledRecipeKey key,
        int fromResourceId,
        long fromAmount,
        int toResourceId,
        long toAmount
    ) {}

    public record QuotientClass(
        int classId,
        int canonicalResourceId,
        int[] memberResourceIds,
        long[] memberLatticeMultipliers,
        long maxMultiplierSpan,
        double unitDivisor,
        List<InternalConversion> internalConversions
    ) {
        public QuotientClass {
            Objects.requireNonNull(memberResourceIds, "memberResourceIds");
            Objects.requireNonNull(memberLatticeMultipliers, "memberLatticeMultipliers");
            Objects.requireNonNull(internalConversions, "internalConversions");
            memberResourceIds = memberResourceIds.clone();
            memberLatticeMultipliers = memberLatticeMultipliers.clone();
            internalConversions = List.copyOf(internalConversions);
        }

        public int memberCount() {
            return memberResourceIds.length;
        }

        @SuppressWarnings("PMD.MethodReturnsInternalArray")
        public int[] memberResourceIdsUnsafe() {
            return memberResourceIds;
        }

        @SuppressWarnings("PMD.MethodReturnsInternalArray")
        public long[] memberLatticeMultipliersUnsafe() {
            return memberLatticeMultipliers;
        }
    }

    /**
     * Exact bipartite pool hub in quotient space.
     *
     * <p>Each entry {@code k} routes {@code memberUnitAmounts[k]} lattice units of quotient class
     * {@code memberClassIds[k]} into 1 abstract unit of this hub, guaranteeing exact integer
     * conservation even when a tag mixes resources from different lattice scales.
     */
    public record QuotientPoolHub(
        int hubId,
        Optional<TagKey<?>> tag,
        int[] memberClassIds,
        long[] memberUnitAmounts
    ) {
        public QuotientPoolHub {
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(memberClassIds, "memberClassIds");
            Objects.requireNonNull(memberUnitAmounts, "memberUnitAmounts");
            if (memberClassIds.length != memberUnitAmounts.length) {
                throw new IllegalArgumentException("memberClassIds and memberUnitAmounts length mismatch");
            }
            memberClassIds = memberClassIds.clone();
            memberUnitAmounts = memberUnitAmounts.clone();
        }

        public int size() {
            return memberClassIds.length;
        }

        public boolean isSingleton() {
            return memberClassIds.length == 1;
        }

        @SuppressWarnings("PMD.MethodReturnsInternalArray")
        public int[] memberClassIdsUnsafe() {
            return memberClassIds;
        }

        @SuppressWarnings("PMD.MethodReturnsInternalArray")
        public long[] memberUnitAmountsUnsafe() {
            return memberUnitAmounts;
        }
    }

    public record QuotientInputSlot(
        int hubId,
        long amount,
        SlotMatchMode matchMode,
        boolean hasPredicate
    ) {
        public QuotientInputSlot {
            if (amount <= 0L) {
                throw new IllegalArgumentException("amount must be > 0");
            }
            Objects.requireNonNull(matchMode, "matchMode");
        }
    }

    public record QuotientOutputSlot(
        int classId,
        long latticeAmount,
        float chance
    ) {
        public QuotientOutputSlot {
            if (classId < 0) {
                throw new IllegalArgumentException("classId must be >= 0");
            }
            if (latticeAmount <= 0L) {
                throw new IllegalArgumentException("latticeAmount must be > 0");
            }
        }

        public boolean isDeterministic() {
            return Float.compare(chance, 1.0f) >= 0;
        }

        public double expectedLatticeAmount() {
            return (double) latticeAmount * (double) chance;
        }
    }

    public record QuotientBranch(
        int universeRecipeId,
        CompiledRecipeKey key,
        Namespace systemId,
        MachineCapabilityId capability,
        List<MachineEntry> compatibleMachines,
        boolean handCraftable,
        RecipeEvidenceTier evidenceTier,
        double structuralFidelity,
        Set<Namespace> systemTags,
        Set<Namespace> categoryTags,
        List<ChannelRequirement> channelRequirements,
        long durationTicks,
        long energyFe
    ) {
        public QuotientBranch {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(systemId, "systemId");
            Objects.requireNonNull(capability, "capability");
            compatibleMachines = List.copyOf(compatibleMachines);
            Objects.requireNonNull(evidenceTier, "evidenceTier");
            systemTags = Set.copyOf(systemTags);
            categoryTags = Set.copyOf(categoryTags);
            channelRequirements = List.copyOf(channelRequirements);
        }
    }

    public record QuotientRecipe(
        int quotientRecipeId,
        RecipeOriginKind originKind,
        List<QuotientInputSlot> inputs,
        List<QuotientOutputSlot> outputs,
        List<ContainerReturnSlot> containerReturns,
        List<QuotientBranch> branches
    ) {
        public QuotientRecipe {
            Objects.requireNonNull(originKind, "originKind");
            inputs = List.copyOf(inputs);
            outputs = List.copyOf(outputs);
            containerReturns = List.copyOf(containerReturns);
            branches = List.copyOf(branches);
            if (branches.isEmpty()) {
                throw new IllegalArgumentException("QuotientRecipe must have >= 1 branch");
            }
        }

        public RecipeEvidenceTier bestEvidenceTier() {
            RecipeEvidenceTier best = RecipeEvidenceTier.tierC;
            for (QuotientBranch b : branches) {
                if (b.evidenceTier() == RecipeEvidenceTier.tierA) {
                    return RecipeEvidenceTier.tierA;
                }
                if (b.evidenceTier() == RecipeEvidenceTier.tierB) {
                    best = RecipeEvidenceTier.tierB;
                }
            }
            return best;
        }

        public boolean anyHandCraftable() {
            for (QuotientBranch b : branches) {
                if (b.handCraftable()) {
                    return true;
                }
            }
            return false;
        }

        public CompiledRecipeKey primaryKey() {
            return branches.get(0).key();
        }

        public Namespace primarySystemId() {
            return branches.get(0).systemId();
        }
    }

    private final RecipeUniverse universe;
    private final List<QuotientClass> classes;
    private final int[] resourceToClass;
    private final long[] resourceLatticeMultiplier;
    private final List<QuotientPoolHub> poolHubs;
    private final List<QuotientRecipe> recipes;
    private final int[][] producersByClass;
    private final int[][] consumersByClass;
    private final int[][] hubsByClass;
    private final int[][] consumersByHub;
    private final int internalConversionRecipeCount;
    private final int machineGatedPairsSkipped;
    private final int ratioSpanPairsSkipped;
    private final int inconsistentRatioPairsSkipped;

    @SuppressWarnings("PMD.ArrayIsStoredDirectly")
    QuotientGraph(
        RecipeUniverse universe,
        List<QuotientClass> classes,
        int[] resourceToClass,
        long[] resourceLatticeMultiplier,
        List<QuotientPoolHub> poolHubs,
        List<QuotientRecipe> recipes,
        int[][] producersByClass,
        int[][] consumersByClass,
        int[][] hubsByClass,
        int[][] consumersByHub,
        int internalConversionRecipeCount,
        int machineGatedPairsSkipped,
        int ratioSpanPairsSkipped,
        int inconsistentRatioPairsSkipped
    ) {
        this.universe = Objects.requireNonNull(universe, "universe");
        this.classes = Collections.unmodifiableList(classes);
        this.resourceToClass = resourceToClass;
        this.resourceLatticeMultiplier = resourceLatticeMultiplier;
        this.poolHubs = Collections.unmodifiableList(poolHubs);
        this.recipes = Collections.unmodifiableList(recipes);
        this.producersByClass = producersByClass;
        this.consumersByClass = consumersByClass;
        this.hubsByClass = hubsByClass;
        this.consumersByHub = consumersByHub;
        this.internalConversionRecipeCount = internalConversionRecipeCount;
        this.machineGatedPairsSkipped = machineGatedPairsSkipped;
        this.ratioSpanPairsSkipped = ratioSpanPairsSkipped;
        this.inconsistentRatioPairsSkipped = inconsistentRatioPairsSkipped;
    }

    public RecipeUniverse universe() {
        return universe;
    }

    public int classCount() {
        return classes.size();
    }

    public List<QuotientClass> classes() {
        return classes;
    }

    public QuotientClass classOf(int classId) {
        return classes.get(classId);
    }

    public int classIdOfResource(int resourceId) {
        return resourceToClass[resourceId];
    }

    public long latticeMultiplierOfResource(int resourceId) {
        return resourceLatticeMultiplier[resourceId];
    }

    public int poolHubCount() {
        return poolHubs.size();
    }

    public List<QuotientPoolHub> poolHubs() {
        return poolHubs;
    }

    public QuotientPoolHub poolHubOf(int hubId) {
        return poolHubs.get(hubId);
    }

    public int recipeCount() {
        return recipes.size();
    }

    public List<QuotientRecipe> recipes() {
        return recipes;
    }

    public QuotientRecipe recipeOf(int quotientRecipeId) {
        return recipes.get(quotientRecipeId);
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] producersOfClass(int classId) {
        return producersByClass[classId];
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] directConsumersOfClass(int classId) {
        return consumersByClass[classId];
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] hubsContainingClass(int classId) {
        return hubsByClass[classId];
    }

    @SuppressWarnings("PMD.MethodReturnsInternalArray")
    public int[] consumersOfHub(int hubId) {
        return consumersByHub[hubId];
    }

    public int internalConversionRecipeCount() {
        return internalConversionRecipeCount;
    }

    public int machineGatedPairsSkipped() {
        return machineGatedPairsSkipped;
    }

    public int ratioSpanPairsSkipped() {
        return ratioSpanPairsSkipped;
    }

    public int inconsistentRatioPairsSkipped() {
        return inconsistentRatioPairsSkipped;
    }

    public double normalizedLatticeAmount(int classId, double latticeAmount) {
        return latticeAmount / classes.get(classId).unitDivisor();
    }

    static int[] toSortedUniqueIntArray(int[] arr, int len) {
        if (len == 0) {
            return new int[0];
        }
        int[] copy = Arrays.copyOf(arr, len);
        Arrays.sort(copy);
        int w = 1;
        for (int i = 1; i < copy.length; i++) {
            if (copy[i] != copy[w - 1]) {
                copy[w++] = copy[i];
            }
        }
        return w == copy.length ? copy : Arrays.copyOf(copy, w);
    }
}
