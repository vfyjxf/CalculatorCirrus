package dev.vfyjxf.cirrus.planning.engine;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.model.SlotMatchMode;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.VerificationCertificate;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.AcquireBaseStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ConsumeStockStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.CraftBatchStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ProvisionChannelStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ResolvedChannelBinding;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.ScheduledStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.SlotBindingSpec;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.SteadyCycleLoopStep;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.StockOverlayKind;
import dev.vfyjxf.cirrus.planning.engine.ExecutionGraph.StockOverlayStep;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.LogicalRecipe;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.PackingEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.PackingFamily;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.RecipeBranch;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.VariantFamily;
import dev.vfyjxf.cirrus.planning.graph.purify.PurifiedRecipeGraph.VariantStarEdge;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ChannelSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.ConsumedInputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.OutputSlot;
import dev.vfyjxf.cirrus.planning.graph.purify.RawRecipeGraph.RawRecipe;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Owned;
import dev.vfyjxf.cirrus.planning.world.ChannelStatus.Provisionable;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResolvedBranch;
import dev.vfyjxf.cirrus.planning.world.ResolvedWorldView.ResourceStatus;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.CatalystChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelDemandSpec;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ChannelKey;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.ContainerChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.MachineChannel;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.PlanningMode;
import dev.vfyjxf.cirrus.planning.world.ReusableChannel.SeedChannel;
import dev.vfyjxf.cirrus.planning.world.WorldPlanningProfile;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Independent, zero-trust deterministic plan verifier that simulates an {@link ExecutionGraph}
 * step-by-step from scratch to certify:
 * <ul>
 *     <li>Strict sequential DAG acyclicity (and projected {@link PlanStep} DAG acyclicity);</li>
 *     <li>Exact integer batch validity and per-slot binding consistency;</li>
 *     <li>Strict {@code baseSource} legality for every {@link AcquireBaseStep};</li>
 *     <li>Strict initial-stock upper bounds for every {@link ConsumeStockStep};</li>
 *     <li>Exact step-by-step non-negative mass conservation (zero borrowing from future steps);</li>
 *     <li>Facility / catalyst / seed availability and durability conservation before every craft step;</li>
 *     <li>Complete delivery of all requested targets and exact surplus/ledger consistency.</li>
 * </ul>
 */
public final class PlanVerifier {

    private PlanVerifier() {}

    public static VerificationCertificate verify(
        ResolvedWorldView world,
        ExecutionGraph graph,
        Map<Integer, Long> targetDemandsByGlobalRes
    ) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(targetDemandsByGlobalRes, "targetDemandsByGlobalRes");
        Map<ComponentStackKey, Long> byKey = new LinkedHashMap<>(targetDemandsByGlobalRes.size() * 2);
        for (Map.Entry<Integer, Long> e : targetDemandsByGlobalRes.entrySet()) {
            if (e.getValue() > 0L) {
                byKey.merge(world.graph().resourceOf(e.getKey()), e.getValue(), SafeMath::addSaturating);
            }
        }
        return verifyByKey(world, graph, byKey, null);
    }

    public static VerificationCertificate verifyProjectedPlan(
        ResolvedWorldView world,
        ExecutionGraph graph,
        List<PlanStep> projectedSteps,
        Map<ComponentStackKey, Long> targetDemands
    ) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(projectedSteps, "projectedSteps");
        Objects.requireNonNull(targetDemands, "targetDemands");
        return verifyByKey(world, graph, targetDemands, projectedSteps);
    }

    private static VerificationCertificate verifyByKey(
        ResolvedWorldView world,
        ExecutionGraph graph,
        Map<ComponentStackKey, Long> targetDemands,
        @Nullable List<PlanStep> projectedSteps
    ) {
        List<String> violations = new ArrayList<>();
        boolean dagAcyclic = true;
        boolean massBalanced = true;
        boolean facilitiesSatisfied = true;
        boolean integerBatchesValid = true;
        boolean surplusConsistent = true;

        PlanningMode planningMode = world.strategy().planningMode();
        Map<ComponentStackKey, Long> simPool = new LinkedHashMap<>();
        Map<ComponentStackKey, Long> simBaseAcquired = new LinkedHashMap<>();
        Map<ComponentStackKey, Long> simStockConsumed = new LinkedHashMap<>();

        // Build targeted authoritative recipe ground-truth index ONLY for recipe keys referenced in graph.steps().
        Map<CompiledRecipeKey, List<AuthoritativeRecipe>> truthIndex = buildGroundTruthIndex(world, graph.steps());

        // Initialize owned channel counts & durability pools directly from ResolvedWorldView snapshot.
        Map<ChannelKey, Long> availableChannelCount = new LinkedHashMap<>();
        Map<ChannelKey, Long> availableDurabilityPool = new LinkedHashMap<>();
        for (Map.Entry<ChannelKey, ChannelStatus> e : world.channelStatuses().entrySet()) {
            if (e.getValue() instanceof Owned owned) {
                ChannelKey ck = e.getKey();
                availableChannelCount.put(ck, (long) owned.ownedCount());
                ReusableChannel ch = world.channels().get(ck);
                if (ch instanceof CatalystChannel cc && cc.consumesDurability()) {
                    availableDurabilityPool.put(ck, SafeMath.mulSaturating(owned.ownedCount(), cc.maxDurability()));
                }
            }
        }

        List<ScheduledStep> steps = graph.steps();
        for (int idx = 0; idx < steps.size(); idx++) {
            ScheduledStep step = steps.get(idx);
            if (step.stepIndex() != idx) {
                dagAcyclic = false;
                violations.add("Non-contiguous stepIndex at position " + idx + ": got " + step.stepIndex());
            }

            if (step instanceof AcquireBaseStep acq) {
                if (acq.amount() <= 0L) {
                    integerBatchesValid = false;
                    violations.add("Step " + idx + ": AcquireBaseStep amount <= 0 for " + acq.resource().displayId());
                    continue;
                }
                Optional<ResourceStatus> stOpt = world.resourceStatus(acq.resource());
                if (stOpt.isEmpty() || !stOpt.get().baseSource()) {
                    massBalanced = false;
                    violations.add(
                        "Step " + idx + ": illegal AcquireBaseStep for non-baseSource resource "
                                + acq.resource().displayId()
                    );
                }
                simPool.merge(acq.resource(), acq.amount(), SafeMath::addSaturating);
                simBaseAcquired.merge(acq.resource(), acq.amount(), SafeMath::addSaturating);
            } else if (step instanceof ConsumeStockStep cs) {
                if (cs.amount() <= 0L) {
                    integerBatchesValid = false;
                    violations.add("Step " + idx + ": ConsumeStockStep amount <= 0 for " + cs.resource().displayId());
                    continue;
                }
                long newUsed = SafeMath.addSaturating(simStockConsumed.getOrDefault(cs.resource(), 0L), cs.amount());
                simStockConsumed.put(cs.resource(), newUsed);
                long maxStock = world.resourceStatus(cs.resource()).map(ResourceStatus::stockAmount).orElse(0L);
                long lockedOwned = world.lockedOwnedInventoryAmount(cs.resource());
                long totalInv = world.totalInventoryAmount(cs.resource());
                if (newUsed > maxStock || SafeMath.addSaturating(newUsed, lockedOwned) > totalInv) {
                    massBalanced = false;
                    violations.add(
                        "Step " + idx + ": stock over-consumed for " + cs.resource().displayId()
                                + " (used=" + newUsed + ", lockedOwned=" + lockedOwned + ", totalInventory=" + totalInv + ")"
                    );
                }
                simPool.merge(cs.resource(), cs.amount(), SafeMath::addSaturating);
            } else if (step instanceof StockOverlayStep ov) {
                if (ov.batches() <= 0L) {
                    integerBatchesValid = false;
                    violations.add("Step " + idx + ": StockOverlayStep batches <= 0 for " + ov.recipeKey());
                }
                if (!verifySlotBindingsConsistent(ov.slotBindings(), ov.batches(), ov.consumedInputs())) {
                    integerBatchesValid = false;
                    violations.add("Step " + idx + ": StockOverlayStep slotBindings mismatch for " + ov.recipeKey());
                }
                if (!verifyOverlayAgainstWorldTruth(world, truthIndex, ov, idx, violations)) {
                    massBalanced = false;
                }
                for (Map.Entry<ComponentStackKey, Long> in : ov.consumedInputs().entrySet()) {
                    long have = simPool.getOrDefault(in.getKey(), 0L);
                    if (have < in.getValue()) {
                        massBalanced = false;
                        violations.add(
                            "Step " + idx + ": StockOverlayStep " + ov.recipeKey() + " lacks " + in.getKey().displayId()
                                    + " (need=" + in.getValue() + ", have=" + have + ")"
                        );
                    }
                    simPool.put(in.getKey(), Math.max(0L, have - in.getValue()));
                }
                for (Map.Entry<ComponentStackKey, Long> out : ov.producedOutputs().entrySet()) {
                    if (out.getValue() > 0L) {
                        simPool.merge(out.getKey(), out.getValue(), SafeMath::addSaturating);
                    }
                }
            } else if (step instanceof CraftBatchStep cb) {
                if (cb.batches() <= 0L) {
                    integerBatchesValid = false;
                    violations.add("Step " + idx + ": CraftBatchStep batches <= 0 for " + cb.recipeKey());
                }
                if (!verifySlotBindingsConsistent(cb.slotBindings(), cb.batches(), cb.consumedInputs())) {
                    integerBatchesValid = false;
                    violations.add("Step " + idx + ": CraftBatchStep slotBindings mismatch for " + cb.recipeKey());
                }
                TruthCheckResult truth = verifyCraftAgainstWorldTruth(world, truthIndex, cb, idx, violations);
                if (!truth.stoichiometryValid) {
                    massBalanced = false;
                }
                if (!truth.channelsValid) {
                    facilitiesSatisfied = false;
                }
                // Verify all required channels & durability pools BEFORE executing craft step.
                if (!consumeCraftChannelsAndDurability(
                    cb,
                    1L,
                    planningMode,
                    availableChannelCount,
                    availableDurabilityPool,
                    idx,
                    violations
                )) {
                    facilitiesSatisfied = false;
                }
                for (Map.Entry<ComponentStackKey, Long> in : cb.consumedInputs().entrySet()) {
                    long have = simPool.getOrDefault(in.getKey(), 0L);
                    if (have < in.getValue()) {
                        massBalanced = false;
                        violations.add(
                            "Step " + idx + ": CraftBatchStep " + cb.recipeKey() + " lacks " + in.getKey().displayId()
                                    + " (need=" + in.getValue() + ", have=" + have + ")"
                        );
                    }
                    simPool.put(in.getKey(), Math.max(0L, have - in.getValue()));
                }
                for (Map.Entry<ComponentStackKey, Long> out : cb.producedOutputs().entrySet()) {
                    if (out.getValue() > 0L) {
                        simPool.merge(out.getKey(), out.getValue(), SafeMath::addSaturating);
                    }
                }
                for (Map.Entry<ComponentStackKey, Long> car : cb.carrierReturnByproducts().entrySet()) {
                    if (car.getValue() > 0L) {
                        simPool.merge(car.getKey(), car.getValue(), SafeMath::addSaturating);
                    }
                }
            } else if (step instanceof SteadyCycleLoopStep loop) {
                if (loop.iterations() <= 0L || loop.singleIterationTemplate().isEmpty()) {
                    integerBatchesValid = false;
                    violations.add("Step " + idx + ": invalid SteadyCycleLoopStep iterations/template");
                    continue;
                }
                // 1. Verify working seeds + total external inputs exist in simPool BEFORE entering the loop.
                for (Map.Entry<ComponentStackKey, Long> se : loop.workingSeedAmounts().entrySet()) {
                    long have = simPool.getOrDefault(se.getKey(), 0L);
                    if (have < se.getValue()) {
                        massBalanced = false;
                        violations.add(
                            "Step " + idx + ": SteadyCycleLoopStep lacks working seed " + se.getKey().displayId()
                                    + " (need=" + se.getValue() + ", have=" + have + ")"
                        );
                    }
                }
                for (Map.Entry<ComponentStackKey, Long> in : loop.externalConsumedInputsPerIteration().entrySet()) {
                    long totalNeed = SafeMath.mulSaturating(loop.iterations(), in.getValue());
                    long seedNeed = loop.workingSeedAmounts().getOrDefault(in.getKey(), 0L);
                    long have = simPool.getOrDefault(in.getKey(), 0L);
                    if (have < SafeMath.addSaturating(totalNeed, seedNeed)) {
                        massBalanced = false;
                        violations.add(
                            "Step " + idx + ": SteadyCycleLoopStep lacks external input " + in.getKey().displayId()
                                    + " (need=" + SafeMath.addSaturating(totalNeed, seedNeed) + ", have=" + have + ")"
                        );
                    }
                }
                // 2. Inductive single-iteration simulation: verify each template CraftBatchStep against world truth,
                //    causal step-by-step mass balance, durability * iterations, and non-decreasing working seeds!
                Map<ComponentStackKey, Long> iterPool = new LinkedHashMap<>();
                for (Map.Entry<ComponentStackKey, Long> se : loop.workingSeedAmounts().entrySet()) {
                    iterPool.merge(se.getKey(), se.getValue(), SafeMath::addSaturating);
                }
                for (Map.Entry<ComponentStackKey, Long> in : loop.externalConsumedInputsPerIteration().entrySet()) {
                    iterPool.merge(in.getKey(), in.getValue(), SafeMath::addSaturating);
                }
                for (CraftBatchStep ts : loop.singleIterationTemplate()) {
                    if (!verifySlotBindingsConsistent(ts.slotBindings(), ts.batches(), ts.consumedInputs())) {
                        integerBatchesValid = false;
                        violations.add("Step " + idx + ": SteadyCycleLoopStep template slotBindings mismatch for " + ts.recipeKey());
                    }
                    TruthCheckResult truth = verifyCraftAgainstWorldTruth(world, truthIndex, ts, idx, violations);
                    if (!truth.stoichiometryValid) {
                        massBalanced = false;
                    }
                    if (!truth.channelsValid) {
                        facilitiesSatisfied = false;
                    }
                    if (!consumeCraftChannelsAndDurability(
                        ts,
                        loop.iterations(),
                        planningMode,
                        availableChannelCount,
                        availableDurabilityPool,
                        idx,
                        violations
                    )) {
                        facilitiesSatisfied = false;
                    }
                    for (Map.Entry<ComponentStackKey, Long> in : ts.consumedInputs().entrySet()) {
                        long have = iterPool.getOrDefault(in.getKey(), 0L);
                        if (have < in.getValue()) {
                            massBalanced = false;
                            violations.add(
                                "Step " + idx + ": SteadyCycleLoopStep template " + ts.recipeKey()
                                        + " lacks " + in.getKey().displayId() + " during 1-iteration simulation"
                            );
                        }
                        iterPool.put(in.getKey(), Math.max(0L, have - in.getValue()));
                    }
                    for (Map.Entry<ComponentStackKey, Long> out : ts.producedOutputs().entrySet()) {
                        if (out.getValue() > 0L) {
                            iterPool.merge(out.getKey(), out.getValue(), SafeMath::addSaturating);
                        }
                    }
                    for (Map.Entry<ComponentStackKey, Long> car : ts.carrierReturnByproducts().entrySet()) {
                        if (car.getValue() > 0L) {
                            iterPool.merge(car.getKey(), car.getValue(), SafeMath::addSaturating);
                        }
                    }
                }
                // Verify inductive invariant: working seeds are fully restored after 1 iteration, and net outputs match!
                Map<ComponentStackKey, Long> actualNetOut = new LinkedHashMap<>();
                for (Map.Entry<ComponentStackKey, Long> se : loop.workingSeedAmounts().entrySet()) {
                    long after = iterPool.getOrDefault(se.getKey(), 0L);
                    if (after < se.getValue()) {
                        massBalanced = false;
                        violations.add(
                            "Step " + idx + ": SteadyCycleLoopStep failed to restore working seed " + se.getKey().displayId()
                                    + " (seed=" + se.getValue() + ", after=" + after + ")"
                        );
                    }
                }
                for (Map.Entry<ComponentStackKey, Long> pe : iterPool.entrySet()) {
                    long seedAmt = loop.workingSeedAmounts().getOrDefault(pe.getKey(), 0L);
                    long net = pe.getValue() - seedAmt;
                    if (net > 0L) {
                        actualNetOut.put(pe.getKey(), net);
                    }
                }
                Map<ComponentStackKey, Long> declaredNetOut = new LinkedHashMap<>(loop.externalProducedOutputsPerIteration());
                for (Map.Entry<ComponentStackKey, Long> ce : loop.carrierReturnByproductsPerIteration().entrySet()) {
                    declaredNetOut.merge(ce.getKey(), ce.getValue(), SafeMath::addSaturating);
                }
                if (!actualNetOut.equals(declaredNetOut)) {
                    massBalanced = false;
                    violations.add("Step " + idx + ": SteadyCycleLoopStep net per-iteration outputs mismatch template simulation");
                }
                // 3. Apply all iterations to global simPool.
                for (Map.Entry<ComponentStackKey, Long> in : loop.externalConsumedInputsPerIteration().entrySet()) {
                    long total = SafeMath.mulSaturating(loop.iterations(), in.getValue());
                    long have = simPool.getOrDefault(in.getKey(), 0L);
                    simPool.put(in.getKey(), Math.max(0L, have - total));
                }
                for (Map.Entry<ComponentStackKey, Long> out : loop.externalProducedOutputsPerIteration().entrySet()) {
                    if (out.getValue() > 0L) {
                        simPool.merge(out.getKey(), SafeMath.mulSaturating(loop.iterations(), out.getValue()), SafeMath::addSaturating);
                    }
                }
                for (Map.Entry<ComponentStackKey, Long> car : loop.carrierReturnByproductsPerIteration().entrySet()) {
                    if (car.getValue() > 0L) {
                        simPool.merge(car.getKey(), SafeMath.mulSaturating(loop.iterations(), car.getValue()), SafeMath::addSaturating);
                    }
                }
            } else if (step instanceof ProvisionChannelStep prov) {
                if (prov.count() <= 0L) {
                    integerBatchesValid = false;
                    violations.add("Step " + idx + ": ProvisionChannelStep count <= 0 for " + prov.channel().key());
                }
                if (!verifyProvisionChannelAgainstWorld(world, prov, idx, violations)) {
                    facilitiesSatisfied = false;
                }
                if (!prov.worldConstructible()) {
                    long have = simPool.getOrDefault(prov.itemConsumed(), 0L);
                    if (have < prov.count()) {
                        massBalanced = false;
                        facilitiesSatisfied = false;
                        violations.add(
                            "Step " + idx + ": ProvisionChannelStep " + prov.channel().key() + " lacks item "
                                    + prov.itemConsumed().displayId() + " (need=" + prov.count() + ", have=" + have + ")"
                        );
                    }
                    simPool.put(prov.itemConsumed(), Math.max(0L, have - prov.count()));
                }
                creditProvisionedChannel(prov.channel(), prov.count(), availableChannelCount, availableDurabilityPool);
                for (ReusableChannel extra : prov.additionalUnlockedChannels()) {
                    creditProvisionedChannel(extra, prov.count(), availableChannelCount, availableDurabilityPool);
                }
            }
        }

        // Verify all requested targets are delivered in full.
        for (Map.Entry<ComponentStackKey, Long> te : targetDemands.entrySet()) {
            long need = te.getValue();
            if (need <= 0L) {
                continue;
            }
            long have = simPool.getOrDefault(te.getKey(), 0L);
            if (have < need) {
                massBalanced = false;
                violations.add(
                    "Target shortfall for " + te.getKey().displayId() + " (need=" + need + ", delivered=" + have + ")"
                );
            }
            simPool.put(te.getKey(), Math.max(0L, have - need));
        }

        // Verify surplus & ledger consistency against ExecutionGraph summaries.
        Map<ComponentStackKey, Long> simSurplus = new LinkedHashMap<>();
        for (Map.Entry<ComponentStackKey, Long> e : simPool.entrySet()) {
            if (e.getValue() > 0L) {
                simSurplus.put(e.getKey(), e.getValue());
            }
        }
        if (!simSurplus.equals(graph.totalSurplusByproducts())) {
            surplusConsistent = false;
            violations.add(
                "Surplus mismatch: simulated=" + simSurplus.size() + " entries vs reported="
                        + graph.totalSurplusByproducts().size()
            );
        }
        if (!simBaseAcquired.equals(graph.totalBaseAcquisitions())) {
            surplusConsistent = false;
            violations.add("Total base acquisition ledger does not match simulated AcquireBaseSteps");
        }
        if (!simStockConsumed.equals(graph.totalStockConsumed())) {
            surplusConsistent = false;
            violations.add("Total stock consumed ledger does not match simulated ConsumeStockSteps");
        }

        // Verify projected PlanStep DAG acyclicity & dependency integrity when provided.
        if (projectedSteps != null && !verifyProjectedStepDag(projectedSteps, violations)) {
            dagAcyclic = false;
        }

        boolean valid = violations.isEmpty()
                && dagAcyclic
                && massBalanced
                && facilitiesSatisfied
                && integerBatchesValid
                && surplusConsistent;
        return new VerificationCertificate(
            valid,
            dagAcyclic,
            massBalanced,
            facilitiesSatisfied,
            integerBatchesValid,
            surplusConsistent,
            violations
        );
    }

    private record AuthoritativeRecipe(
        CompiledRecipeKey recipeKey,
        List<ConsumedInputSlot> consumedInputs,
        List<OutputSlot> outputs,
        List<ReusableChannel> requiredChannels,
        boolean overlayAllowed
    ) {}

    private record TruthCheckResult(boolean stoichiometryValid, boolean channelsValid) {}

    private static Map<CompiledRecipeKey, List<AuthoritativeRecipe>> buildGroundTruthIndex(
        ResolvedWorldView world,
        List<ScheduledStep> steps
    ) {
        Set<CompiledRecipeKey> referenced = new LinkedHashSet<>();
        for (ScheduledStep step : steps) {
            if (step instanceof CraftBatchStep cb) {
                referenced.add(cb.recipeKey());
            } else if (step instanceof StockOverlayStep ov) {
                referenced.add(ov.recipeKey());
            } else if (step instanceof SteadyCycleLoopStep loop) {
                for (CraftBatchStep ts : loop.singleIterationTemplate()) {
                    referenced.add(ts.recipeKey());
                }
            }
        }
        if (referenced.isEmpty()) {
            return Map.of();
        }
        PurifiedRecipeGraph graph = world.graph();
        WorldPlanningProfile profile = world.profile();
        Map<CompiledRecipeKey, List<AuthoritativeRecipe>> index = new HashMap<>(referenced.size() * 2);

        // 1. Active MAIN logical recipes & non-banned branches.
        int mainCount = graph.mainRecipes().size();
        for (int lid = 0; lid < mainCount; lid++) {
            LogicalRecipe lr = graph.mainRecipe(lid);
            for (ResolvedBranch rb : world.resolvedBranchesOf(lid)) {
                CompiledRecipeKey key = rb.branch().recipeKey();
                if (referenced.contains(key)) {
                    index.computeIfAbsent(key, k -> new ArrayList<>(2)).add(
                        new AuthoritativeRecipe(key, lr.consumedInputs(), lr.outputs(), rb.requiredChannels(), false)
                    );
                }
            }
        }

        // 2. Variant families (star edges & baseTargetEdges / stock conversion edges).
        for (VariantFamily vf : graph.variantFamilies()) {
            for (VariantStarEdge edge : vf.allStarEdges()) {
                for (RecipeBranch br : edge.branches()) {
                    if (!referenced.contains(br.recipeKey()) || isBranchBanned(br, profile)) {
                        continue;
                    }
                    List<ConsumedInputSlot> inputs = new ArrayList<>(1 + edge.modifierInputs().size());
                    inputs.add(
                        new ConsumedInputSlot(
                            Optional.empty(),
                            new int[]{edge.canonicalBaseResourceId()},
                            edge.baseAmount(),
                            SlotMatchMode.identity,
                            Optional.empty()
                        )
                    );
                    inputs.addAll(edge.modifierInputs());
                    List<OutputSlot> outputs = List.of(new OutputSlot(edge.targetResourceId(), edge.outputAmount(), 1.0f));
                    List<ReusableChannel> reqs = extractChannelsFromBranch(graph, br);
                    index.computeIfAbsent(br.recipeKey(), k -> new ArrayList<>(2)).add(
                        new AuthoritativeRecipe(br.recipeKey(), inputs, outputs, reqs, true)
                    );
                }
            }
            for (VariantStarEdge edge : vf.baseTargetEdges()) {
                for (RecipeBranch br : edge.branches()) {
                    if (!referenced.contains(br.recipeKey()) || isBranchBanned(br, profile)) {
                        continue;
                    }
                    List<ConsumedInputSlot> inputs = new ArrayList<>(1 + edge.modifierInputs().size());
                    inputs.add(
                        new ConsumedInputSlot(
                            Optional.empty(),
                            new int[]{edge.canonicalBaseResourceId()},
                            edge.baseAmount(),
                            SlotMatchMode.identity,
                            Optional.empty()
                        )
                    );
                    inputs.addAll(edge.modifierInputs());
                    List<OutputSlot> outputs = List.of(new OutputSlot(edge.targetResourceId(), edge.outputAmount(), 1.0f));
                    List<ReusableChannel> reqs = extractChannelsFromBranch(graph, br);
                    index.computeIfAbsent(br.recipeKey(), k -> new ArrayList<>(2)).add(
                        new AuthoritativeRecipe(br.recipeKey(), inputs, outputs, reqs, true)
                    );
                }
            }
            for (RawRecipe orig : vf.originalRecipes()) {
                if (!referenced.contains(orig.key()) || isRawRecipeBanned(orig, profile)) {
                    continue;
                }
                List<ReusableChannel> reqs = extractChannelsFromRawRecipe(graph, orig);
                index.computeIfAbsent(orig.key(), k -> new ArrayList<>(2)).add(
                    new AuthoritativeRecipe(orig.key(), orig.consumedInputs(), orig.outputs(), reqs, true)
                );
            }
        }

        // 3. Packing family inward edges (used by BOTH packingStockUnpack and externalPackingUnpack).
        for (PackingFamily pf : graph.packingFamilies()) {
            for (PackingEdge pe : pf.inwardStockEdges()) {
                RawRecipe rec = pe.recipe();
                if (!referenced.contains(rec.key()) || isRawRecipeBanned(rec, profile)) {
                    continue;
                }
                List<ConsumedInputSlot> inputs = List.of(
                    new ConsumedInputSlot(
                        Optional.empty(),
                        new int[]{pe.fromResourceId()},
                        pe.fromAmount(),
                        SlotMatchMode.identity,
                        Optional.empty()
                    )
                );
                List<OutputSlot> outputs = List.of(new OutputSlot(pe.toResourceId(), pe.toAmount(), 1.0f));
                List<ReusableChannel> reqs = extractChannelsFromRawRecipe(graph, rec);
                index.computeIfAbsent(rec.key(), k -> new ArrayList<>(2)).add(
                    new AuthoritativeRecipe(rec.key(), inputs, outputs, reqs, true)
                );
            }
        }

        // 4. Active stock-wakeup, opt-in exotic, and terminal component upgrades.
        for (RawRecipe rec : world.activeStockWakeupRecipes()) {
            if (referenced.contains(rec.key()) && !isRawRecipeBanned(rec, profile)) {
                index.computeIfAbsent(rec.key(), k -> new ArrayList<>(2)).add(
                    new AuthoritativeRecipe(rec.key(), rec.consumedInputs(), rec.outputs(), extractChannelsFromRawRecipe(graph, rec), true)
                );
            }
        }
        for (RawRecipe rec : world.activeOptInExoticRecipes()) {
            if (referenced.contains(rec.key()) && !isRawRecipeBanned(rec, profile)) {
                index.computeIfAbsent(rec.key(), k -> new ArrayList<>(2)).add(
                    new AuthoritativeRecipe(rec.key(), rec.consumedInputs(), rec.outputs(), extractChannelsFromRawRecipe(graph, rec), false)
                );
            }
        }
        int resCount = graph.resourceCount();
        for (int rid = 0; rid < resCount; rid++) {
            for (RawRecipe rec : world.terminalUpgradesForTarget(rid)) {
                if (referenced.contains(rec.key()) && !isRawRecipeBanned(rec, profile)) {
                    index.computeIfAbsent(rec.key(), k -> new ArrayList<>(2)).add(
                        new AuthoritativeRecipe(rec.key(), rec.consumedInputs(), rec.outputs(), extractChannelsFromRawRecipe(graph, rec), false)
                    );
                }
            }
        }

        return index;
    }

    private static TruthCheckResult verifyCraftAgainstWorldTruth(
        ResolvedWorldView world,
        Map<CompiledRecipeKey, List<AuthoritativeRecipe>> truthIndex,
        CraftBatchStep cb,
        int stepIdx,
        List<String> violations
    ) {
        List<AuthoritativeRecipe> candidates = truthIndex.get(cb.recipeKey());
        if (candidates == null || candidates.isEmpty()) {
            violations.add("Step " + stepIdx + ": CraftBatchStep references unknown or banned recipe " + cb.recipeKey());
            return new TruthCheckResult(false, false);
        }
        PurifiedRecipeGraph graph = world.graph();
        boolean anyStoichMatch = false;
        boolean anyFullMatch = false;
        for (AuthoritativeRecipe auth : candidates) {
            boolean stoichOk = matchesStoichiometry(
                graph,
                auth,
                cb.batches(),
                cb.slotBindings(),
                cb.consumedInputs(),
                cb.producedOutputs(),
                cb.carrierReturnByproducts()
            );
            if (stoichOk) {
                anyStoichMatch = true;
                if (matchesRequiredChannels(auth.requiredChannels(), cb.requiredChannels())) {
                    anyFullMatch = true;
                    break;
                }
            }
        }
        if (!anyStoichMatch) {
            violations.add("Step " + stepIdx + ": CraftBatchStep stoichiometry mismatch against world graph for " + cb.recipeKey());
            return new TruthCheckResult(false, true);
        }
        if (!anyFullMatch) {
            violations.add("Step " + stepIdx + ": CraftBatchStep missing or tampered requiredChannels for " + cb.recipeKey());
            return new TruthCheckResult(true, false);
        }
        // Verify concrete channelBindings (if present) belong to their channels.
        for (ResolvedChannelBinding binding : cb.channelBindings()) {
            if (binding.boundItem().isPresent() && !channelAcceptsItem(binding.channel(), binding.boundItem().get())) {
                violations.add(
                    "Step " + stepIdx + ": CraftBatchStep channelBinding item " + binding.boundItem().get().displayId()
                            + " is invalid for channel " + binding.channel().key()
                );
                return new TruthCheckResult(true, false);
            }
        }
        return new TruthCheckResult(true, true);
    }

    private static boolean verifyOverlayAgainstWorldTruth(
        ResolvedWorldView world,
        Map<CompiledRecipeKey, List<AuthoritativeRecipe>> truthIndex,
        StockOverlayStep ov,
        int stepIdx,
        List<String> violations
    ) {
        List<AuthoritativeRecipe> candidates = truthIndex.get(ov.recipeKey());
        if (candidates == null || candidates.isEmpty()) {
            violations.add("Step " + stepIdx + ": StockOverlayStep references unknown or banned recipe " + ov.recipeKey());
            return false;
        }
        PurifiedRecipeGraph graph = world.graph();
        for (AuthoritativeRecipe auth : candidates) {
            if (!auth.overlayAllowed && ov.overlayKind() != StockOverlayKind.packingStockUnpack) {
                continue;
            }
            if (matchesStoichiometry(
                graph,
                auth,
                ov.batches(),
                ov.slotBindings(),
                ov.consumedInputs(),
                ov.producedOutputs(),
                Map.of()
            )) {
                return true;
            }
        }
        violations.add("Step " + stepIdx + ": StockOverlayStep stoichiometry mismatch against world graph for " + ov.recipeKey());
        return false;
    }

    private static boolean matchesStoichiometry(
        PurifiedRecipeGraph graph,
        AuthoritativeRecipe auth,
        long batches,
        List<SlotBindingSpec> bindings,
        Map<ComponentStackKey, Long> consumedInputs,
        Map<ComponentStackKey, Long> producedOutputs,
        Map<ComponentStackKey, Long> carrierReturnByproducts
    ) {
        // 1. Validate outputs & carrier returns using authoritative chance/amount semantics (zero fabricated output!).
        Map<ComponentStackKey, Long> expectedOut = new LinkedHashMap<>();
        Map<ComponentStackKey, Long> expectedCarrier = new LinkedHashMap<>();
        for (OutputSlot out : auth.outputs()) {
            long amt = DeterministicPlanScheduler.effectiveBatchOutput(batches, out.amount(), out.chance());
            if (amt <= 0L) {
                continue;
            }
            ComponentStackKey key = graph.resourceOf(out.resourceId());
            if (out.carrierReturnByproduct()) {
                expectedCarrier.merge(key, amt, SafeMath::addSaturating);
            } else {
                expectedOut.merge(key, amt, SafeMath::addSaturating);
            }
        }
        if (!expectedOut.equals(producedOutputs) || !expectedCarrier.equals(carrierReturnByproducts)) {
            return false;
        }

        // 2. Validate consumed inputs against authoritative ConsumedInputSlots.
        List<ConsumedInputSlot> expectedSlots = auth.consumedInputs();
        if (!bindings.isEmpty()) {
            if (bindings.size() != expectedSlots.size()) {
                return false;
            }
            Map<ComponentStackKey, Long> expectedIn = new LinkedHashMap<>();
            for (int si = 0; si < expectedSlots.size(); si++) {
                ConsumedInputSlot slot = expectedSlots.get(si);
                SlotBindingSpec b = bindings.get(si);
                if (b.amountPerBatch() != slot.amount()) {
                    return false;
                }
                int chosenId = graph.resourceIdOf(b.chosenResource());
                boolean candidateValid = false;
                for (int cid : slot.candidateResourceIds()) {
                    if (cid == chosenId) {
                        candidateValid = true;
                        break;
                    }
                }
                if (!candidateValid) {
                    return false;
                }
                expectedIn.merge(b.chosenResource(), SafeMath.mulSaturating(batches, slot.amount()), SafeMath::addSaturating);
            }
            return expectedIn.equals(consumedInputs);
        }

        // Legacy step without slotBindings: verify consumedInputs satisfies all slots cleanly.
        if (expectedSlots.isEmpty()) {
            return consumedInputs.isEmpty();
        }
        Map<ComponentStackKey, Long> remaining = new LinkedHashMap<>(consumedInputs);
        for (ConsumedInputSlot slot : expectedSlots) {
            long need = SafeMath.mulSaturating(batches, slot.amount());
            boolean matched = false;
            for (int cid : slot.candidateResourceIds()) {
                ComponentStackKey candKey = graph.resourceOf(cid);
                long avail = remaining.getOrDefault(candKey, 0L);
                if (avail >= need) {
                    if (avail == need) {
                        remaining.remove(candKey);
                    } else {
                        remaining.put(candKey, avail - need);
                    }
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return false;
            }
        }
        return remaining.isEmpty();
    }

    private static boolean matchesRequiredChannels(
        List<ReusableChannel> expected,
        List<ReusableChannel> declared
    ) {
        if (expected.isEmpty()) {
            return true;
        }
        Map<ChannelKey, ReusableChannel> declaredByKey = new HashMap<>(declared.size() * 2);
        for (ReusableChannel ch : declared) {
            declaredByKey.put(ch.key(), ch);
        }
        for (ReusableChannel exp : expected) {
            ReusableChannel got = declaredByKey.get(exp.key());
            if (got == null) {
                return false;
            }
            if (exp instanceof CatalystChannel expCc) {
                if (!(got instanceof CatalystChannel gotCc)
                        || gotCc.durabilityCostPerBatch() < expCc.durabilityCostPerBatch()
                        || gotCc.maxDurability() > expCc.maxDurability()) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean verifyProvisionChannelAgainstWorld(
        ResolvedWorldView world,
        ProvisionChannelStep prov,
        int stepIdx,
        List<String> violations
    ) {
        ChannelKey ck = prov.channel().key();
        ReusableChannel worldCh = world.channels().get(ck);
        if (worldCh == null) {
            violations.add("Step " + stepIdx + ": ProvisionChannelStep references unknown channel " + ck);
            return false;
        }
        if (prov.worldConstructible()) {
            Optional<Provisionable> spec = world.provisionableSpecOf(ck);
            if (spec.isEmpty() || !spec.get().worldConstructible()) {
                violations.add("Step " + stepIdx + ": ProvisionChannelStep forged worldConstructible=true for " + ck);
                return false;
            }
        } else if (!channelAcceptsItem(worldCh, prov.itemConsumed())) {
            violations.add(
                "Step " + stepIdx + ": ProvisionChannelStep item " + prov.itemConsumed().displayId()
                        + " does not satisfy channel " + ck
            );
            return false;
        }
        for (ReusableChannel extra : prov.additionalUnlockedChannels()) {
            ReusableChannel extraWorld = world.channels().get(extra.key());
            if (extraWorld == null || (!prov.worldConstructible() && !channelAcceptsItem(extraWorld, prov.itemConsumed()))) {
                violations.add(
                    "Step " + stepIdx + ": ProvisionChannelStep item " + prov.itemConsumed().displayId()
                            + " does not satisfy additional channel " + extra.key()
                );
                return false;
            }
        }
        return true;
    }

    private static boolean channelAcceptsItem(ReusableChannel ch, ComponentStackKey item) {
        ComponentStackKey bare = item.hasComponents() ? item.withoutComponents() : item;
        for (ComponentStackKey cand : ch.candidateItems()) {
            if (cand.equals(item) || (!cand.hasComponents() && cand.equals(bare))) {
                return true;
            }
        }
        if (ch instanceof MachineChannel mc) {
            for (MachineEntry m : mc.compatibleMachines()) {
                if (m.contentKey().map(k -> k.equals(item) || (!k.hasComponents() && k.equals(bare))).orElse(false)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean consumeCraftChannelsAndDurability(
        CraftBatchStep cb,
        long iterationMultiplier,
        PlanningMode planningMode,
        Map<ChannelKey, Long> availableChannelCount,
        Map<ChannelKey, Long> availableDurabilityPool,
        int stepIdx,
        List<String> violations
    ) {
        boolean ok = true;
        long totalBatches = SafeMath.mulSaturating(cb.batches(), iterationMultiplier);
        for (ReusableChannel ch : cb.requiredChannels()) {
            ChannelKey ck = ch.key();
            long reqUnits = ch.requiredCount(planningMode);
            long availUnits = availableChannelCount.getOrDefault(ck, 0L);
            if (availUnits < reqUnits) {
                ok = false;
                violations.add(
                    "Step " + stepIdx + ": CraftBatchStep " + cb.recipeKey() + " missing channel " + ck
                            + " (need=" + reqUnits + ", have=" + availUnits + ")"
                );
            }
            if (ch instanceof CatalystChannel cc && cc.consumesDurability()) {
                long durNeed = SafeMath.mulSaturating(totalBatches, cc.durabilityCostPerBatch());
                long durHave = availableDurabilityPool.getOrDefault(ck, 0L);
                if (durHave < durNeed) {
                    ok = false;
                    violations.add(
                        "Step " + stepIdx + ": CraftBatchStep " + cb.recipeKey() + " durability shortfall on " + ck
                                + " (need=" + durNeed + ", have=" + durHave + ")"
                    );
                }
                availableDurabilityPool.put(ck, Math.max(0L, durHave - durNeed));
            }
        }
        return ok;
    }

    private static boolean isBranchBanned(RecipeBranch br, WorldPlanningProfile profile) {
        if (profile.pinnedRecipes().contains(br.recipeKey())) {
            return false;
        }
        return profile.bannedRecipes().contains(br.recipeKey()) || profile.bannedSystems().contains(br.systemId());
    }

    private static boolean isRawRecipeBanned(RawRecipe rec, WorldPlanningProfile profile) {
        if (profile.pinnedRecipes().contains(rec.key())) {
            return false;
        }
        return profile.bannedRecipes().contains(rec.key()) || profile.bannedSystems().contains(rec.systemId());
    }

    private static List<ReusableChannel> extractChannelsFromBranch(PurifiedRecipeGraph graph, RecipeBranch br) {
        List<ReusableChannel> reqs = new ArrayList<>(1 + br.channelSlots().size());
        if (!br.handCraftable() && !br.compatibleMachines().isEmpty()) {
            reqs.add(
                new MachineChannel(
                    br.machineCapability(),
                    br.compatibleMachines(),
                    new ChannelDemandSpec(1L, br.durationTicks(), 1)
                )
            );
        }
        for (ChannelSlot slot : br.channelSlots()) {
            ReusableChannel ch = toReusableChannel(graph, slot, br.durationTicks());
            if (ch != null) {
                reqs.add(ch);
            }
        }
        return reqs;
    }

    private static List<ReusableChannel> extractChannelsFromRawRecipe(PurifiedRecipeGraph graph, RawRecipe rec) {
        List<ReusableChannel> reqs = new ArrayList<>(1 + rec.channelSlots().size());
        if (!rec.handCraftable() && !rec.compatibleMachines().isEmpty()) {
            reqs.add(
                new MachineChannel(
                    rec.machineCapability(),
                    rec.compatibleMachines(),
                    new ChannelDemandSpec(1L, rec.durationTicks(), 1)
                )
            );
        }
        for (ChannelSlot slot : rec.channelSlots()) {
            ReusableChannel ch = toReusableChannel(graph, slot, rec.durationTicks());
            if (ch != null) {
                reqs.add(ch);
            }
        }
        return reqs;
    }

    private static @Nullable ReusableChannel toReusableChannel(
        PurifiedRecipeGraph graph,
        ChannelSlot slot,
        long durationTicks
    ) {
        int[] candIds = slot.candidateResourceIds();
        if (candIds.length == 0) {
            return null;
        }
        List<ComponentStackKey> cands = new ArrayList<>(candIds.length);
        for (int cid : candIds) {
            cands.add(graph.resourceOf(cid));
        }
        ChannelDemandSpec demand = new ChannelDemandSpec(slot.requiredCount(), durationTicks, 1);
        return switch (slot.kind()) {
            case catalyst -> new CatalystChannel(
                slot.tag(),
                cands,
                slot.durabilityCostPerBatch(),
                slot.maxDurability(),
                demand,
                slot.matchMode()
            );
            case container -> new ContainerChannel(cands.get(0), demand, slot.matchMode());
            case seed -> new SeedChannel(cands.get(0), slot.requiredCount(), demand);
        };
    }

    private static void creditProvisionedChannel(
        ReusableChannel ch,
        long count,
        Map<ChannelKey, Long> availableChannelCount,
        Map<ChannelKey, Long> availableDurabilityPool
    ) {
        ChannelKey ck = ch.key();
        availableChannelCount.merge(ck, count, SafeMath::addSaturating);
        if (ch instanceof CatalystChannel cc && cc.consumesDurability()) {
            long addedDur = SafeMath.mulSaturating(count, cc.maxDurability());
            availableDurabilityPool.merge(ck, addedDur, SafeMath::addSaturating);
        }
    }

    private static boolean verifySlotBindingsConsistent(
        List<SlotBindingSpec> bindings,
        long batches,
        Map<ComponentStackKey, Long> consumedInputs
    ) {
        if (bindings.isEmpty()) {
            return true;
        }
        Map<ComponentStackKey, Long> fromBindings = new LinkedHashMap<>(bindings.size() * 2);
        for (SlotBindingSpec spec : bindings) {
            if (!spec.candidates().contains(spec.chosenResource())) {
                return false;
            }
            long total = SafeMath.mulSaturating(batches, spec.amountPerBatch());
            fromBindings.merge(spec.chosenResource(), total, SafeMath::addSaturating);
        }
        return fromBindings.equals(consumedInputs);
    }

    private static boolean verifyProjectedStepDag(List<PlanStep> steps, List<String> violations) {
        Set<String> validIds = new LinkedHashSet<>(steps.size() * 2);
        for (PlanStep s : steps) {
            if (!validIds.add(s.stepId())) {
                violations.add("Duplicate projected PlanStep ID: " + s.stepId());
                return false;
            }
        }
        Map<String, Integer> inDegree = new LinkedHashMap<>(steps.size() * 2);
        Map<String, List<String>> adj = new LinkedHashMap<>(steps.size() * 2);
        for (PlanStep s : steps) {
            inDegree.put(s.stepId(), 0);
            adj.put(s.stepId(), new ArrayList<>(2));
        }
        for (PlanStep s : steps) {
            Set<String> seenDeps = new LinkedHashSet<>(s.dependsOnStepIds().size() * 2);
            for (String dep : s.dependsOnStepIds()) {
                if (!validIds.contains(dep)) {
                    violations.add("Projected PlanStep " + s.stepId() + " references unknown dependency " + dep);
                    return false;
                }
                if (dep.equals(s.stepId())) {
                    violations.add("Projected PlanStep " + s.stepId() + " has self-dependency");
                    return false;
                }
                if (seenDeps.add(dep)) {
                    List<String> nexts = adj.get(dep);
                    if (nexts != null) {
                        nexts.add(s.stepId());
                    }
                    inDegree.put(s.stepId(), inDegree.getOrDefault(s.stepId(), 0) + 1);
                }
            }
        }
        ArrayDeque<String> q = new ArrayDeque<>();
        for (Map.Entry<String, Integer> e : inDegree.entrySet()) {
            if (e.getValue() == 0) {
                q.add(e.getKey());
            }
        }
        int visited = 0;
        while (!q.isEmpty()) {
            String cur = q.poll();
            visited++;
            List<String> nexts = adj.get(cur);
            if (nexts != null) {
                for (String nxt : nexts) {
                    int deg = inDegree.getOrDefault(nxt, 1) - 1;
                    inDegree.put(nxt, deg);
                    if (deg == 0) {
                        q.add(nxt);
                    }
                }
            }
        }
        if (visited != steps.size()) {
            violations.add("Projected PlanStep graph contains a cycle (" + visited + "/" + steps.size() + " visited)");
            return false;
        }
        return true;
    }
}
