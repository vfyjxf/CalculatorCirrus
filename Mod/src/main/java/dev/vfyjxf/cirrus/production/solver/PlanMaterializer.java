package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.InternalConversion;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientBranch;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientClass;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientInputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientOutputSlot;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientPoolHub;
import dev.vfyjxf.cirrus.production.algebra.QuotientGraph.QuotientRecipe;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefSnapshot;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.ConservationAudit;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.MaterializedCycleLoop;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.SteadyMachineRequirement;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.SteadyStateStep;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.BranchKey;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.HubTransferKey;
import dev.vfyjxf.cirrus.production.solver.SolvedFlowResult.WorkingCapitalCycle;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ContainerReturnSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Exact bottom-up integer materializer, intra-class quotient lattice expander, and independent
 * conservation verifier.
 *
 * <p>Guarantees that every concrete {@link StackKey} in a materialized transient plan
 * satisfies exact integer conservation ({@code maxTransientError == 0L}) and every resource in a
 * materialized steady-state plan satisfies continuous rate conservation ({@code <= 1e-5}).
 */
public final class PlanMaterializer {

    private static final double defaultSteadyDurationSec = 1.0;
    private static final double steadyEps = 1e-9;

    public MaterializedProductionPlan materialize(
        AnalyzedProductionModel model,
        ProductionBeliefSnapshot belief,
        ProductionQuery query,
        SolvedFlowResult flow
    ) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(belief, "belief");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(flow, "flow");

        if (!flow.isFeasible()) {
            return new MaterializedProductionPlan(
                flow.status(),
                query.mode(),
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                List.of(),
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                List.of(),
                flow.blockerDecisions(),
                new ConservationAudit(true, 0L, true, 0.0, 0, 0),
                flow.telemetry(),
                flow.detail()
            );
        }

        QuotientGraph graph = model.quotientGraph();
        RecipeUniverse universe = model.universe();
        ProductionBeliefSnapshot effectiveBelief = projectBeliefToUniverse(universe, belief);

        // 1. Materialize steady-state layer first so coupled mode knows exact integer machine ceilings!
        List<SteadyStateStep> steadySteps = new ArrayList<>();
        Map<StackKey, Double> steadyWorldRates = new LinkedHashMap<>();
        Map<StackKey, Double> steadyAssumedRates = new LinkedHashMap<>();
        Map<StackKey, Double> steadyByproductRates = new LinkedHashMap<>();
        List<SteadyMachineRequirement> steadyMachines = new ArrayList<>();
        Map<Integer, Integer> coupledExtraMachineDemands = new LinkedHashMap<>();

        if (query.hasSteadyState()) {
            materializeSteadyLayer(
                graph,
                universe,
                effectiveBelief,
                query,
                flow,
                steadySteps,
                steadyWorldRates,
                steadyAssumedRates,
                steadyByproductRates,
                steadyMachines,
                coupledExtraMachineDemands
            );
        }

        // 2. Materialize transient layer (exact bottom-up integer rounding + intra-class conversion expansion).
        List<TransientStep> transientSteps = new ArrayList<>();
        Map<StackKey, Long> ownedStockUsed = new LinkedHashMap<>();
        Map<StackKey, Long> worldAcquired = new LinkedHashMap<>();
        Map<StackKey, Long> assumedResources = new LinkedHashMap<>();
        Map<StackKey, Long> transientSurplus = new LinkedHashMap<>();
        List<StackKey> newFacilitiesToBuild = new ArrayList<>();
        List<MaterializedCycleLoop> cycleLoops = new ArrayList<>();

        if (query.hasTransient()) {
            materializeTransientLayer(
                graph,
                universe,
                effectiveBelief,
                query,
                flow,
                coupledExtraMachineDemands,
                transientSteps,
                ownedStockUsed,
                worldAcquired,
                assumedResources,
                transientSurplus,
                newFacilitiesToBuild,
                cycleLoops
            );
        }

        // 3. Independent end-to-end concrete conservation audit.
        ConservationAudit audit = verifyConservation(
            query,
            transientSteps,
            ownedStockUsed,
            worldAcquired,
            assumedResources,
            transientSurplus,
            newFacilitiesToBuild,
            steadyMachines,
            steadySteps,
            steadyWorldRates,
            steadyAssumedRates,
            steadyByproductRates
        );

        return new MaterializedProductionPlan(
            flow.status(),
            query.mode(),
            transientSteps,
            ownedStockUsed,
            worldAcquired,
            assumedResources,
            transientSurplus,
            newFacilitiesToBuild,
            steadySteps,
            steadyWorldRates,
            steadyAssumedRates,
            steadyByproductRates,
            steadyMachines,
            flow.blockerDecisions(),
            audit,
            flow.telemetry(),
            flow.detail(),
            cycleLoops
        );
    }

    private void materializeSteadyLayer(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        ProductionQuery query,
        SolvedFlowResult flow,
        List<SteadyStateStep> steadySteps,
        Map<StackKey, Double> steadyWorldRates,
        Map<StackKey, Double> steadyAssumedRates,
        Map<StackKey, Double> steadyByproductRates,
        List<SteadyMachineRequirement> steadyMachines,
        Map<Integer, Integer> coupledExtraMachineDemands
    ) {
        // Compute hub member weights from steadyHubTransferRates.
        Map<Integer, Map<Integer, Double>> hubWeights = new HashMap<>();
        for (Map.Entry<HubTransferKey, Double> e : flow.steadyHubTransferRates().entrySet()) {
            hubWeights.computeIfAbsent(e.getKey().hubId(), k -> new LinkedHashMap<>())
                    .merge(e.getKey().memberClassId(), e.getValue(), Double::sum);
        }

        Map<StackKey, Double> netBalance = new LinkedHashMap<>();
        for (Map.Entry<StackKey, Double> d : query.steadyStateRatesPerSecond().entrySet()) {
            netBalance.merge(d.getKey(), -d.getValue(), Double::sum);
        }

        Map<Integer, Double> exactMachineLoadByClass = new LinkedHashMap<>();
        Set<Integer> unknownDurClasses = new LinkedHashSet<>(flow.durationUnknownMachineClasses());

        for (Map.Entry<BranchKey, Double> e : flow.steadyBranchRates().entrySet()) {
            BranchKey bk = e.getKey();
            double rate = e.getValue();
            if (rate <= steadyEps) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            QuotientBranch br = qr.branches().get(bk.branchIndex());
            UniverseRecipe ur = universe.recipeOf(br.universeRecipeId());

            Map<StackKey, Double> inRates = new LinkedHashMap<>();
            Map<StackKey, Double> outRates = new LinkedHashMap<>();

            for (ConsumedInputSlot slot : ur.consumedInputs()) {
                CandidatePool pool = universe.poolOf(slot.poolId());
                if (pool.isEmpty()) {
                    continue;
                }
                int chosenRes = chooseConcreteResourceForSlot(graph, universe, pool, hubWeights);
                StackKey key = universe.resourceOf(chosenRes);
                double amt = (double) slot.amount() * rate;
                inRates.merge(key, amt, Double::sum);
                netBalance.merge(key, -amt, Double::sum);
            }
            for (ProducedOutputSlot out : ur.outputs()) {
                StackKey key = universe.resourceOf(out.resourceId());
                double amt = (double) out.amount() * rate;
                outRates.merge(key, amt, Double::sum);
                netBalance.merge(key, amt, Double::sum);
            }
            for (ContainerReturnSlot ret : ur.containerReturns()) {
                StackKey key = universe.resourceOf(ret.resourceId());
                double amt = (double) ret.amount() * rate;
                outRates.merge(key, amt, Double::sum);
                netBalance.merge(key, amt, Double::sum);
            }

            StackKey reqMachine = resolvePrimaryMachineKey(
                graph,
                universe,
                belief,
                flow.builtFacilityClasses(),
                br
            );
            double durSec = br.durationTicks() > 0L ? (double) br.durationTicks() / 20.0 : defaultSteadyDurationSec;
            boolean durUnknown = br.durationTicks() == 0L && reqMachine != null;
            double machLoad = reqMachine != null ? rate * durSec : 0.0;
            if (reqMachine != null) {
                int mResId = universe.resourceIdOf(reqMachine);
                if (mResId >= 0) {
                    int mCid = graph.classIdOfResource(mResId);
                    exactMachineLoadByClass.merge(mCid, machLoad, Double::sum);
                    if (durUnknown) {
                        unknownDurClasses.add(mCid);
                    }
                }
            }
            steadySteps.add(
                new SteadyStateStep(
                    br.key(),
                    br.systemId(),
                    rate,
                    inRates,
                    outRates,
                    reqMachine,
                    machLoad,
                    durUnknown
                )
            );
        }

        // Resolve intra-class steady-state quotient conversions if multiple resources share a class.
        Map<Integer, List<StackKey>> touchedByClass = new LinkedHashMap<>();
        for (StackKey key : netBalance.keySet()) {
            int resId = universe.resourceIdOf(key);
            if (resId >= 0) {
                touchedByClass.computeIfAbsent(graph.classIdOfResource(resId), k -> new ArrayList<>(2)).add(key);
            }
        }
        for (Map.Entry<Integer, List<StackKey>> ce : touchedByClass.entrySet()) {
            int cid = ce.getKey();
            QuotientClass qc = graph.classOf(cid);
            if (qc.memberCount() <= 1 || ce.getValue().size() <= 1) {
                continue;
            }
            expandSteadyIntraClassConversions(qc, graph, universe, netBalance, steadySteps);
        }

        // Assign positive deficits to steadyWorldRates / steadyAssumedRates and positive excesses to byproducts.
        for (Map.Entry<StackKey, Double> e : netBalance.entrySet()) {
            StackKey key = e.getKey();
            double bal = e.getValue();
            if (bal < -1e-7) {
                int resId = universe.resourceIdOf(key);
                int cid = resId >= 0 ? graph.classIdOfResource(resId) : -1;
                if (cid >= 0 && flow.steadyAssumedRates().containsKey(cid) && !flow.steadyWorldRates().containsKey(cid)) {
                    steadyAssumedRates.merge(key, -bal, Double::sum);
                } else {
                    steadyWorldRates.merge(key, -bal, Double::sum);
                }
            } else if (bal > 1e-7) {
                steadyByproductRates.merge(key, bal, Double::sum);
            }
        }

        // Emit parallel machine requirements with P0-4 floor (>= 1 machine whenever active!).
        Set<Integer> allMachClasses = new LinkedHashSet<>(exactMachineLoadByClass.keySet());
        allMachClasses.addAll(flow.steadyMachineCounts().keySet());
        for (int mCid : allMachClasses) {
            double fromSteps = exactMachineLoadByClass.getOrDefault(mCid, 0.0);
            double fromLp = flow.steadyMachineCounts().getOrDefault(mCid, 0.0);
            double exact = Math.max(fromSteps, fromLp);
            if (exact <= 1e-7) {
                continue;
            }
            StackKey mKey = universe.resourceOf(graph.classOf(mCid).canonicalResourceId());
            int ceilCount = Math.max(1, (int) Math.ceil(exact - 1e-7));
            int owned = belief.ownedFacilityCount(mKey);
            int toBuild = Math.max(0, ceilCount - owned);
            steadyMachines.add(
                new SteadyMachineRequirement(
                    mKey,
                    exact,
                    ceilCount,
                    owned,
                    toBuild,
                    unknownDurClasses.contains(mCid)
                )
            );
            if (query.hasTransient() && toBuild > 0) {
                coupledExtraMachineDemands.put(mCid, toBuild);
            }
        }
    }

    private void materializeTransientLayer(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        ProductionQuery query,
        SolvedFlowResult flow,
        Map<Integer, Integer> coupledExtraMachineDemands,
        List<TransientStep> transientSteps,
        Map<StackKey, Long> ownedStockUsed,
        Map<StackKey, Long> worldAcquired,
        Map<StackKey, Long> assumedResources,
        Map<StackKey, Long> transientSurplus,
        List<StackKey> newFacilitiesToBuild,
        List<MaterializedCycleLoop> cycleLoops
    ) {
        // 1. Collect total quotient-class lattice demands (query + unowned transient facilities + coupled machines).
        Int2LongOpenHashMap needLattice = new Int2LongOpenHashMap();
        IntOpenHashSet directQueryClasses = new IntOpenHashSet(query.transientDemands().size() * 2 + 2);
        for (Map.Entry<StackKey, Long> e : query.transientDemands().entrySet()) {
            int resId = universe.resourceIdOf(e.getKey());
            if (resId < 0) {
                continue;
            }
            int cid = graph.classIdOfResource(resId);
            directQueryClasses.add(cid);
            long lat = Math.multiplyExact(e.getValue(), graph.latticeMultiplierOfResource(resId));
            needLattice.addTo(cid, lat);
        }

        // Budget retained working-capital seeds for non-amplifying cycle carriers (e.g. catalyst / acid seeds)
        // and track amplifying cycle seed classes so external bootstrap recipes always run >= seedLattice!
        // Also track non-amplifying cycle branches per class so net deficits of lossy/conserved working
        // carriers (e.g. sulfuric_acid in manganese electrolysis) route strictly to external producers
        // instead of bouncing around the lossy cycle and diverging!
        Int2LongOpenHashMap ampSeedMinByClass = new Int2LongOpenHashMap();
        Set<BranchKey> allCycleBranches = new LinkedHashSet<>();
        Map<Integer, Set<BranchKey>> nonAmpCycleBranchesByClass = new HashMap<>();
        for (WorkingCapitalCycle wc : flow.workingCapitalCycles()) {
            allCycleBranches.addAll(wc.orderedBranches());
            for (int wcCid : wc.classIds()) {
                if (!wc.amplifyingClasses().contains(wcCid)) {
                    nonAmpCycleBranchesByClass.computeIfAbsent(wcCid, k -> new HashSet<>()).addAll(wc.orderedBranches());
                }
            }
            for (Map.Entry<Integer, Long> se : wc.seedLatticeByClass().entrySet()) {
                int sc = se.getKey();
                long seedLat = se.getValue();
                if (seedLat <= 0L) {
                    continue;
                }
                if (wc.amplifyingClasses().contains(sc)) {
                    ampSeedMinByClass.merge(sc, seedLat, Math::max);
                } else {
                    ampSeedMinByClass.merge(sc, seedLat, Math::max);
                    if (!directQueryClasses.contains(sc)) {
                        needLattice.addTo(sc, seedLat);
                    }
                }
            }
        }

        // Identify facility classes genuinely referenced by at least one material active transient branch
        // (either as primary machine or reusable catalyst) so unused facilities never float as sinks.
        IntOpenHashSet usedTransientFacClasses = new IntOpenHashSet(flow.builtFacilityClasses().size() + 4);
        for (Map.Entry<BranchKey, Integer> e : flow.branchPrimaryFacilityClasses().entrySet()) {
            if (flow.transientBranchBatches().getOrDefault(e.getKey(), 0.0) > 1e-12 && e.getValue() >= 0) {
                usedTransientFacClasses.add(e.getValue().intValue());
            }
        }
        for (Map.Entry<BranchKey, List<Integer>> e : flow.branchCatalystClasses().entrySet()) {
            if (flow.transientBranchBatches().getOrDefault(e.getKey(), 0.0) > 1e-12) {
                for (int cc : e.getValue()) {
                    usedTransientFacClasses.add(cc);
                }
            }
        }
        boolean hasExactFacMap = !flow.branchPrimaryFacilityClasses().isEmpty() || !flow.branchCatalystClasses().isEmpty();

        // Track new facilities to build (transient-only unowned facilities not already counted in coupled steady).
        for (int facClass : flow.builtFacilityClasses()) {
            if (coupledExtraMachineDemands.containsKey(facClass)) {
                continue;
            }
            if (hasExactFacMap && !usedTransientFacClasses.contains(facClass)) {
                continue;
            }
            StackKey fKey = universe.resourceOf(graph.classOf(facClass).canonicalResourceId());
            if (belief.ownedFacilityCount(fKey) > 0 || belief.ownedStockAmount(fKey) > 0L) {
                continue;
            }
            newFacilitiesToBuild.add(fKey);
            long mult = graph.latticeMultiplierOfResource(graph.classOf(facClass).canonicalResourceId());
            needLattice.addTo(facClass, mult);
        }
        for (Map.Entry<Integer, Integer> e : coupledExtraMachineDemands.entrySet()) {
            int facClass = e.getKey();
            long mult = graph.latticeMultiplierOfResource(graph.classOf(facClass).canonicalResourceId());
            needLattice.addTo(facClass, Math.multiplyExact((long) e.getValue(), mult));
        }

        // Build per-class active producers map and hub choice distribution from LP solution.
        Map<Integer, List<BranchKey>> activeProducersByClass = new HashMap<>();
        Map<Integer, Map<Integer, Double>> hubWeights = new HashMap<>();
        for (Map.Entry<HubTransferKey, Double> e : flow.transientHubTransfers().entrySet()) {
            hubWeights.computeIfAbsent(e.getKey().hubId(), k -> new LinkedHashMap<>())
                    .merge(e.getKey().memberClassId(), e.getValue(), Double::sum);
        }
        for (BranchKey bk : flow.transientBranchBatches().keySet()) {
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            for (QuotientOutputSlot out : qr.outputs()) {
                if (!flow.isByproductOutputExcluded(bk.quotientRecipeId(), out.classId())) {
                    activeProducersByClass.computeIfAbsent(out.classId(), k -> new ArrayList<>(2)).add(bk);
                }
            }
        }
        // Only register container-return recipes as fallback producers for a class when no primary
        // producer is active, so crafting e.g. 1 bootstrap bucket uses its real recipe rather than a
        // recipe that merely returns an empty bucket as crafting remainder!
        for (BranchKey bk : flow.transientBranchBatches().keySet()) {
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            for (ContainerReturnSlot ret : qr.containerReturns()) {
                int rCid = graph.classIdOfResource(ret.resourceId());
                if (!flow.isByproductOutputExcluded(bk.quotientRecipeId(), rCid)
                        && !activeProducersByClass.containsKey(rCid)) {
                    activeProducersByClass.computeIfAbsent(rCid, k -> new ArrayList<>(2)).add(bk);
                }
            }
        }

        // Remaining owned stock in lattice units per class.
        Int2LongOpenHashMap remainingStockLattice = new Int2LongOpenHashMap();
        for (Map.Entry<StackKey, Long> e : belief.ownedStock().entrySet()) {
            if (e.getValue() <= 0L) {
                continue;
            }
            int resId = universe.resourceIdOf(e.getKey());
            if (resId >= 0) {
                int cid = graph.classIdOfResource(resId);
                long lat = Math.multiplyExact(e.getValue(), graph.latticeMultiplierOfResource(resId));
                remainingStockLattice.addTo(cid, lat);
            }
        }

        // Build topological order of active classes (producers + facilities -> consumers; reverse = targets first).
        List<Integer> topoOrder = topologicalOrderActiveClasses(graph, universe, belief, flow, needLattice.keySet());

        Map<BranchKey, Long> intBatches = new LinkedHashMap<>();
        Map<BranchKey, Map<Integer, Integer>> chosenHubMemberByBranchHub = new HashMap<>();
        Int2LongOpenHashMap producedLattice = new Int2LongOpenHashMap();
        Int2LongOpenHashMap stockUsedLattice = new Int2LongOpenHashMap();
        Int2LongOpenHashMap worldLattice = new Int2LongOpenHashMap();
        Int2LongOpenHashMap assumedLattice = new Int2LongOpenHashMap();

        // Bottom-up exact integer rounding (up to 48 sweeps for deep endgame chains like atm_star;
        // terminates immediately on !anyChange so normal DAGs still finish in 1-2 sweeps without
        // prematurely dumping craftable intermediates into world/assumed deficits).
        final int maxRoundingSweeps = 48;
        for (int sweep = 0; sweep < maxRoundingSweeps; sweep++) {
            boolean anyChange = false;
            for (int idx = topoOrder.size() - 1; idx >= 0; idx--) {
                int cid = topoOrder.get(idx);
                long need = needLattice.get(cid);
                long have = producedLattice.get(cid)
                        + stockUsedLattice.get(cid)
                        + worldLattice.get(cid)
                        + assumedLattice.get(cid);
                long deficit = need - have;
                if (deficit <= 0L) {
                    continue;
                }
                // Consume owned stock first if LP used stock for cid (or any remaining stock).
                long availStock = remainingStockLattice.get(cid);
                if (availStock > 0L) {
                    long use = Math.min(deficit, availStock);
                    stockUsedLattice.addTo(cid, use);
                    remainingStockLattice.addTo(cid, -use);
                    deficit -= use;
                    anyChange = true;
                }
                if (deficit <= 0L) {
                    continue;
                }

                List<BranchKey> prods = activeProducersByClass.get(cid);
                double lpWorld = flow.transientWorldAcquired().getOrDefault(cid, 0.0);
                double lpAssume = flow.transientAssumed().getOrDefault(cid, 0.0);
                double scale = Math.max(
                    1.0, (double) graph.latticeMultiplierOfResource(graph.classOf(cid).canonicalResourceId())
                            * graph.classOf(cid).unitDivisor()
                );

                // For a non-amplifying (conserved or lossy) carrier inside a working-capital cycle,
                // allow cycle branches to realize their LP-planned regeneration batches first, but once
                // every cycle branch has already met its LP batch count, route any residual net-loss
                // rounding deficit strictly to external non-cycle producers/world/assumed supply so the
                // deficit never bounces around a lossy cycle and diverges past ceil(lpB).
                Set<BranchKey> nonAmpCycleBks = nonAmpCycleBranchesByClass.get(cid);
                if (nonAmpCycleBks != null && prods != null && !prods.isEmpty()) {
                    boolean anyCycleBranchHasRemLp = false;
                    List<BranchKey> externalProds = null;
                    for (BranchKey bk : prods) {
                        if (nonAmpCycleBks.contains(bk)) {
                            double lpB = flow.transientBranchBatches().getOrDefault(bk, 0.0);
                            if (lpB - (double) intBatches.getOrDefault(bk, 0L) > 1e-6) {
                                anyCycleBranchHasRemLp = true;
                            }
                        } else {
                            if (externalProds == null) {
                                externalProds = new ArrayList<>(prods.size());
                            }
                            externalProds.add(bk);
                        }
                    }
                    if (!anyCycleBranchHasRemLp && (externalProds != null || lpWorld > 1e-9 || lpAssume > 1e-9)) {
                        prods = externalProds;
                    }
                }

                double lpProdLattice = 0.0;
                if (prods != null) {
                    for (BranchKey bk : prods) {
                        long effOut = netEffectiveOutputLatticeOf(graph, bk.quotientRecipeId(), cid);
                        if (effOut > 0L) {
                            lpProdLattice += flow.transientBranchBatches().getOrDefault(bk, 0.0) * effOut;
                        }
                    }
                }
                double lpWorldLattice = lpWorld * scale;
                double lpAssumeLattice = lpAssume * scale;
                double totalLpSupply = lpProdLattice + lpWorldLattice + lpAssumeLattice;

                if (prods != null && !prods.isEmpty() && lpProdLattice > 1e-9 && sweep < maxRoundingSweeps - 1) {
                    long prodTarget = totalLpSupply > 1e-9
                            ? (long) Math.ceil((double) deficit * (lpProdLattice / totalLpSupply))
                            : deficit;
                    long remainingProdTarget = Math.min(deficit, Math.max(1L, prodTarget));
                    // For amplifying working-capital seed classes (e.g. self_amp_gem), guarantee external
                    // non-cycle bootstrap producers supply at least the required initial seed before cycle loops.
                    long ampSeedMin = ampSeedMinByClass.getOrDefault(cid, 0L);
                    if (ampSeedMin > 0L && stockUsedLattice.get(cid) < ampSeedMin) {
                        long extProducedSoFar = 0L;
                        for (BranchKey bk : prods) {
                            if (!allCycleBranches.contains(bk)) {
                                extProducedSoFar += Math.multiplyExact(
                                    intBatches.getOrDefault(bk, 0L),
                                    outputLatticeOf(graph, bk.quotientRecipeId(), cid)
                                );
                            }
                        }
                        long seedShortfall = ampSeedMin - stockUsedLattice.get(cid) - extProducedSoFar;
                        if (seedShortfall > 0L) {
                            for (BranchKey bk : prods) {
                                if (allCycleBranches.contains(bk) || seedShortfall <= 0L) {
                                    continue;
                                }
                                long perBatchOut = outputLatticeOf(graph, bk.quotientRecipeId(), cid);
                                if (perBatchOut <= 0L) {
                                    continue;
                                }
                                long addBatches = Math.ceilDiv(seedShortfall, perBatchOut);
                                intBatches.merge(bk, addBatches, Math::addExact);
                                applyBatchEffects(
                                    graph,
                                    flow,
                                    bk,
                                    addBatches,
                                    hubWeights,
                                    chosenHubMemberByBranchHub,
                                    producedLattice,
                                    needLattice
                                );
                                long gained = Math.multiplyExact(addBatches, perBatchOut);
                                seedShortfall -= Math.min(seedShortfall, gained);
                                remainingProdTarget -= Math.min(remainingProdTarget, gained);
                                anyChange = true;
                            }
                        }
                    }
                    // Distribute remaining target across active producers proportionally to remaining LP net contribution.
                    double remLpNetSum = 0.0;
                    for (BranchKey bk : prods) {
                        long effPerBatch = netEffectiveOutputLatticeOf(graph, bk.quotientRecipeId(), cid);
                        if (effPerBatch > 0L) {
                            double remB = Math.max(0.0, flow.transientBranchBatches().getOrDefault(bk, 0.0) - intBatches.getOrDefault(bk, 0L));
                            remLpNetSum += remB * (double) effPerBatch;
                        }
                    }
                    boolean useRemLp = remLpNetSum > 1e-9;
                    double denomLp = useRemLp ? remLpNetSum : lpProdLattice;
                    long baseTarget = remainingProdTarget;
                    for (int pi = 0; pi < prods.size() && remainingProdTarget > 0L; pi++) {
                        BranchKey bk = prods.get(pi);
                        long effPerBatch = netEffectiveOutputLatticeOf(graph, bk.quotientRecipeId(), cid);
                        if (effPerBatch <= 0L) {
                            continue;
                        }
                        double lpB = flow.transientBranchBatches().getOrDefault(bk, 0.0);
                        double weightB = useRemLp ? Math.max(0.0, lpB - intBatches.getOrDefault(bk, 0L)) : lpB;
                        double shareFrac = (weightB * (double) effPerBatch) / denomLp;
                        long share = (pi == prods.size() - 1)
                                ? remainingProdTarget
                                : Math.min(remainingProdTarget, Math.max(0L, Math.round((double) baseTarget * shareFrac)));
                        if (share <= 0L) {
                            continue;
                        }
                        long addBatches = Math.ceilDiv(share, effPerBatch);
                        long prevBatches = intBatches.getOrDefault(bk, 0L);
                        // Guard against runaway divergence if an unresolved non-amplifying cycle bounces
                        // deficits across sweeps, while still scaling with legitimate large LP demand
                        // (e.g. 9x compressed logs or 200B mB endgame fluid trees).
                        long scaledLpCap = Math.min(
                            1_000_000_000_000L,
                            Math.max(64L, (long) Math.ceil(Math.max(0.0, lpB) * 16.0) + 64L)
                        );
                        long cycleCap = sweep >= 12 ? scaledLpCap : Math.max(50_000_000L, scaledLpCap);
                        if (addBatches <= 0L || prevBatches >= cycleCap || addBatches > cycleCap - prevBatches) {
                            continue;
                        }
                        intBatches.put(bk, prevBatches + addBatches);
                        applyBatchEffects(
                            graph,
                            flow,
                            bk,
                            addBatches,
                            hubWeights,
                            chosenHubMemberByBranchHub,
                            producedLattice,
                            needLattice
                        );
                        remainingProdTarget -= Math.min(remainingProdTarget, Math.multiplyExact(addBatches, effPerBatch));
                        anyChange = true;
                    }
                    // Recompute residual deficit after integer batch rounding.
                    have = producedLattice.get(cid)
                            + stockUsedLattice.get(cid)
                            + worldLattice.get(cid)
                            + assumedLattice.get(cid);
                    deficit = needLattice.get(cid) - have;
                }

                if (deficit > 0L) {
                    boolean canDeferToNextCraftSweep = sweep < maxRoundingSweeps - 1
                            && prods != null
                            && !prods.isEmpty()
                            && lpProdLattice > 1e-9
                            && lpWorld <= 1e-9
                            && lpAssume <= 1e-9;
                    if (!canDeferToNextCraftSweep) {
                        if (lpAssume > 1e-9 && lpWorld <= 1e-9) {
                            assumedLattice.addTo(cid, deficit);
                        } else {
                            worldLattice.addTo(cid, deficit);
                        }
                        anyChange = true;
                    }
                }
            }
            if (!anyChange) {
                break;
            }
        }

        // 2. Concrete resource-level materialization & intra-class quotient lattice expansion.
        Map<StackKey, Long> concreteNet = new LinkedHashMap<>();
        for (Map.Entry<StackKey, Long> d : query.transientDemands().entrySet()) {
            concreteNet.merge(d.getKey(), -d.getValue(), Math::addExact);
        }
        for (StackKey fac : newFacilitiesToBuild) {
            concreteNet.merge(fac, -1L, Math::addExact);
        }
        for (Map.Entry<Integer, Integer> e : coupledExtraMachineDemands.entrySet()) {
            StackKey fKey = universe.resourceOf(graph.classOf(e.getKey()).canonicalResourceId());
            concreteNet.merge(fKey, -(long) e.getValue(), Math::addExact);
        }

        // Emit concrete TransientSteps in forward topological order (raw -> intermediates -> targets).
        List<BranchKey> orderedBranches = orderBranchesForward(graph, intBatches.keySet(), topoOrder);
        Map<BranchKey, Integer> stepIdxByBranch = new HashMap<>(orderedBranches.size() * 2 + 4);
        for (BranchKey bk : orderedBranches) {
            long batches = intBatches.getOrDefault(bk, 0L);
            if (batches <= 0L) {
                continue;
            }
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            QuotientBranch br = qr.branches().get(bk.branchIndex());
            UniverseRecipe ur = universe.recipeOf(br.universeRecipeId());

            Map<StackKey, Long> inMap = new LinkedHashMap<>();
            Map<StackKey, Long> outMap = new LinkedHashMap<>();
            Map<Integer, Integer> hubClassChoices = chosenHubMemberByBranchHub.getOrDefault(bk, Map.of());

            List<ConsumedInputSlot> uInputs = ur.consumedInputs();
            for (int si = 0; si < uInputs.size(); si++) {
                ConsumedInputSlot slot = uInputs.get(si);
                CandidatePool pool = universe.poolOf(slot.poolId());
                if (pool.isEmpty()) {
                    continue;
                }
                int targetClass = resolveTargetClassForInputPool(graph, qr, pool, hubClassChoices);
                int chosenRes = chooseConcreteResourceInClass(graph, pool, targetClass, belief);
                StackKey key = universe.resourceOf(chosenRes);
                long amt = Math.multiplyExact(slot.amount(), batches);
                inMap.merge(key, amt, Math::addExact);
                concreteNet.merge(key, -amt, Math::addExact);
            }
            for (ProducedOutputSlot out : ur.outputs()) {
                StackKey key = universe.resourceOf(out.resourceId());
                long amt = Math.multiplyExact(out.amount(), batches);
                outMap.merge(key, amt, Math::addExact);
                concreteNet.merge(key, amt, Math::addExact);
            }
            for (ContainerReturnSlot ret : ur.containerReturns()) {
                StackKey key = universe.resourceOf(ret.resourceId());
                long amt = Math.multiplyExact(ret.amount(), batches);
                outMap.merge(key, amt, Math::addExact);
                concreteNet.merge(key, amt, Math::addExact);
            }

            StackKey reqMach = resolvePrimaryMachineKey(
                graph,
                universe,
                belief,
                flow.builtFacilityClasses(),
                flow.branchPrimaryFacilityClasses().get(bk),
                br
            );
            List<StackKey> reqCats = resolveRequiredCatalysts(
                graph,
                universe,
                belief,
                flow.builtFacilityClasses(),
                flow.branchCatalystClasses().get(bk),
                ur
            );
            stepIdxByBranch.put(bk, transientSteps.size());
            transientSteps.add(
                new TransientStep(br.key(), br.systemId(), batches, inMap, outMap, reqMach, reqCats, false)
            );
        }

        // Preserve concrete materialized working-capital cycle loops (in Petri-Net causal firing order).
        // Even if one auxiliary branch of a detected cycle dropped to 0 flow during MIP/rounding, keep
        // any remaining active subset that still forms a concrete item cycle (e.g. sulfuric_acid <-> water+oxygen).
        for (WorkingCapitalCycle wc : flow.workingCapitalCycles()) {
            List<Integer> stepIndices = new ArrayList<>(wc.orderedBranches().size());
            for (BranchKey bk : wc.orderedBranches()) {
                Integer idx = stepIdxByBranch.get(bk);
                if (idx != null && !stepIndices.contains(idx)) {
                    stepIndices.add(idx);
                }
            }
            if (stepIndices.isEmpty()) {
                continue;
            }
            if (stepIndices.size() < wc.orderedBranches().size() && !hasInternalConcreteCycle(transientSteps, stepIndices)) {
                continue;
            }
            Map<StackKey, Long> concreteSeeds = new LinkedHashMap<>(wc.seedLatticeByClass().size() * 2);
            for (Map.Entry<Integer, Long> se : wc.seedLatticeByClass().entrySet()) {
                int sc = se.getKey();
                long seedLat = se.getValue();
                if (seedLat <= 0L) {
                    continue;
                }
                int chosenResId = -1;
                for (int sIdx : stepIndices) {
                    for (StackKey inKey : transientSteps.get(sIdx).inputs().keySet()) {
                        int rid = universe.resourceIdOf(inKey);
                        if (rid >= 0 && graph.classIdOfResource(rid) == sc) {
                            chosenResId = rid;
                            break;
                        }
                    }
                    if (chosenResId >= 0) {
                        break;
                    }
                }
                if (chosenResId < 0) {
                    chosenResId = graph.classOf(sc).canonicalResourceId();
                }
                long mult = Math.max(1L, graph.latticeMultiplierOfResource(chosenResId));
                long concreteAmt = Math.max(1L, Math.ceilDiv(seedLat, mult));
                concreteSeeds.merge(universe.resourceOf(chosenResId), concreteAmt, Math::addExact);
            }
            if (!concreteSeeds.isEmpty()) {
                cycleLoops.add(new MaterializedCycleLoop(stepIndices, concreteSeeds));
            }
        }

        // 3. Apply concrete owned stock and expand intra-class quotient conversions (exact conservation!).
        Map<Integer, Set<Integer>> touchedResourcesByClass = new LinkedHashMap<>();
        for (StackKey key : concreteNet.keySet()) {
            int resId = universe.resourceIdOf(key);
            if (resId >= 0) {
                touchedResourcesByClass.computeIfAbsent(graph.classIdOfResource(resId), k -> new LinkedHashSet<>())
                        .add(resId);
            }
        }
        // Also include owned stock items belonging to any touched class (so e.g. iron_block stock can satisfy iron_ingot!).
        for (Map.Entry<StackKey, Long> st : belief.ownedStock().entrySet()) {
            if (st.getValue() <= 0L) {
                continue;
            }
            int resId = universe.resourceIdOf(st.getKey());
            if (resId >= 0) {
                int cid = graph.classIdOfResource(resId);
                if (touchedResourcesByClass.containsKey(cid)) {
                    touchedResourcesByClass.get(cid).add(resId);
                }
            }
        }

        for (Map.Entry<Integer, Set<Integer>> ce : touchedResourcesByClass.entrySet()) {
            int cid = ce.getKey();
            QuotientClass qc = graph.classOf(cid);
            // First consume concrete owned stock directly matching concrete deficits.
            for (int resId : ce.getValue()) {
                StackKey key = universe.resourceOf(resId);
                long bal = concreteNet.getOrDefault(key, 0L);
                long stock = belief.ownedStockAmount(key);
                if (bal < 0L && stock > 0L) {
                    long use = Math.min(-bal, stock);
                    ownedStockUsed.merge(key, use, Math::addExact);
                    concreteNet.merge(key, use, Math::addExact);
                }
            }
            if (qc.memberCount() > 1) {
                // If class still has concrete deficits, check if other owned-stock members in this class can cover them.
                long classDeficitLattice = 0L;
                for (int resId : ce.getValue()) {
                    StackKey key = universe.resourceOf(resId);
                    long bal = concreteNet.getOrDefault(key, 0L);
                    if (bal < 0L) {
                        classDeficitLattice += (-bal) * graph.latticeMultiplierOfResource(resId);
                    } else if (bal > 0L) {
                        classDeficitLattice -= bal * graph.latticeMultiplierOfResource(resId);
                    }
                }
                if (classDeficitLattice > 0L) {
                    // Pull additional owned stock from larger/other members of the same quotient class.
                    for (int resId : qc.memberResourceIdsUnsafe()) {
                        if (classDeficitLattice <= 0L) {
                            break;
                        }
                        StackKey key = universe.resourceOf(resId);
                        long alreadyUsed = ownedStockUsed.getOrDefault(key, 0L);
                        long avail = belief.ownedStockAmount(key) - alreadyUsed;
                        if (avail <= 0L) {
                            continue;
                        }
                        long mult = graph.latticeMultiplierOfResource(resId);
                        long take = Math.min(avail, Math.ceilDiv(classDeficitLattice, mult));
                        ownedStockUsed.merge(key, take, Math::addExact);
                        concreteNet.merge(key, take, Math::addExact);
                        classDeficitLattice -= take * mult;
                    }
                }
                // Expand exact intra-class hand-craftable conversions (unpack blocks -> ingots -> nuggets, pack upward,
                // plus multi-input conversions like 3 planks -> 6 slabs and routing non-world deficits to world sources).
                expandTransientIntraClassConversions(qc, graph, universe, belief, concreteNet, transientSteps);
            }
        }

        // 4. Fixed-point pruning of unused built facilities, reverse-unreachable dead steps,
        //    and excess over-batched non-loop steps BEFORE final concrete settlement!
        pruneDeadStepsAndUnusedFacilities(
            graph,
            universe,
            query,
            coupledExtraMachineDemands,
            concreteNet,
            transientSteps,
            newFacilitiesToBuild,
            cycleLoops
        );
        trimExcessBatchesBackward(graph, universe, belief, flow, ownedStockUsed, concreteNet, transientSteps, cycleLoops);
        pruneDeadStepsAndUnusedFacilities(
            graph,
            universe,
            query,
            coupledExtraMachineDemands,
            concreteNet,
            transientSteps,
            newFacilitiesToBuild,
            cycleLoops
        );

        // 5. Final concrete settlement:
        //    (a) Respect flow.excludedByproductOutputs(): post-machine byproduct outputs explicitly
        //        excluded by the solver must NOT be credited toward pre-machine deficits; settle the
        //        full pre-byproduct deficit externally and carry the later byproduct as exact surplus.
        //    (b) Respect WorkingCapitalCycle external startup seeds: amplifying cycles (e.g. 1 bucket -> 2
        //        or 1 spruce_log -> 9) leave positive concreteNet, so settlement must STILL supply any
        //        missing external startup seed from ownedStock / worldAcquired / assumedResources and
        //        account for the extra resulting surplus identically!
        Map<StackKey, Long> excludedByproductReserve = computeExcludedByproductReserve(
            graph, universe, flow, transientSteps
        );
        for (Map.Entry<StackKey, Long> e : concreteNet.entrySet()) {
            StackKey key = e.getKey();
            long bal = e.getValue();
            long exRes = excludedByproductReserve.getOrDefault(key, 0L);
            long preByproductBal = bal - exRes;
            if (preByproductBal < 0L) {
                long needExt = -preByproductBal;
                long availStock = Math.max(0L, belief.ownedStockAmount(key) - ownedStockUsed.getOrDefault(key, 0L));
                long fromStock = Math.min(needExt, availStock);
                if (fromStock > 0L) {
                    ownedStockUsed.merge(key, fromStock, Math::addExact);
                    needExt -= fromStock;
                }
                if (needExt > 0L) {
                    int resId = universe.resourceIdOf(key);
                    int cid = resId >= 0 ? graph.classIdOfResource(resId) : -1;
                    if (cid >= 0 && flow.transientAssumed().containsKey(cid) && !flow.transientWorldAcquired().containsKey(cid)) {
                        assumedResources.merge(key, needExt, Math::addExact);
                    } else {
                        worldAcquired.merge(key, needExt, Math::addExact);
                    }
                }
                long finalBal = Math.addExact(bal, -preByproductBal);
                if (finalBal > 0L) {
                    transientSurplus.merge(key, finalBal, Math::addExact);
                }
            } else if (bal > 0L) {
                transientSurplus.merge(key, bal, Math::addExact);
            }
        }

        // 5b. Consolidate overlapping cycle loops and absorb any concrete intra-class conversion
        //     bridges belonging to the same concrete SCC as an existing working-capital cycle.
        consolidateConcreteCycleLoops(transientSteps, cycleLoops);

        // 5c. Guarantee every working-capital cycle's startup seed has sufficient strictly-external
        //     supply (ownedStockUsed + worldAcquired + assumedResources + non-loop producers), even
        //     when an amplifying cycle's own net output made concreteNet >= 0.
        ensureWorkingCycleExternalSeeds(
            graph,
            universe,
            belief,
            flow,
            transientSteps,
            cycleLoops,
            ownedStockUsed,
            worldAcquired,
            assumedResources,
            transientSurplus
        );

        // 6. Concrete causal scheduling over ALL steps (main steps + intra-class conversions + machines/catalysts)
        //    so every producer, conversion, machine build, and catalyst precedes its consumers!
        orderTransientStepsCausally(
            graph,
            universe,
            belief,
            coupledExtraMachineDemands,
            ownedStockUsed,
            worldAcquired,
            assumedResources,
            newFacilitiesToBuild,
            transientSteps,
            cycleLoops
        );
    }

    private static List<StackKey> resolveRequiredCatalysts(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        Set<Integer> builtFacilityClasses,
        @Nullable List<Integer> solverCatClasses,
        UniverseRecipe ur
    ) {
        List<StackKey> reqCats = new ArrayList<>(
            (solverCatClasses != null ? solverCatClasses.size() : 0) + ur.channelRequirements().size()
        );
        Set<StackKey> seenKeys = new LinkedHashSet<>();
        IntOpenHashSet seenClasses = new IntOpenHashSet();
        if (solverCatClasses != null) {
            for (int cc : solverCatClasses) {
                StackKey k = universe.resourceOf(graph.classOf(cc).canonicalResourceId());
                if (seenKeys.add(k)) {
                    reqCats.add(k);
                    seenClasses.add(cc);
                }
            }
        }
        for (var req : ur.channelRequirements()) {
            if (req.durabilityCostPerBatch() > 0 && req.maxDurability() > 0) {
                continue;
            }
            CandidatePool pool = universe.poolOf(req.poolId());
            if (pool.isEmpty()) {
                continue;
            }
            boolean alreadyCovered = false;
            for (int rid : pool.memberIdsUnsafe()) {
                StackKey cand = universe.resourceOf(rid);
                if (seenKeys.contains(cand) || seenClasses.contains(graph.classIdOfResource(rid))) {
                    alreadyCovered = true;
                    break;
                }
            }
            if (alreadyCovered) {
                continue;
            }
            StackKey chosen = null;
            for (int rid : pool.memberIdsUnsafe()) {
                StackKey cand = universe.resourceOf(rid);
                if (belief.ownsFacility(cand)
                        || belief.ownedStockAmount(cand) > 0L
                        || universe.worldTruth().inWorldFacilities().contains(cand)) {
                    chosen = cand;
                    break;
                }
            }
            if (chosen == null && !builtFacilityClasses.isEmpty()) {
                for (int rid : pool.memberIdsUnsafe()) {
                    int cid = graph.classIdOfResource(rid);
                    if (builtFacilityClasses.contains(cid)) {
                        chosen = universe.resourceOf(graph.classOf(cid).canonicalResourceId());
                        break;
                    }
                }
            }
            if (chosen == null) {
                chosen = universe.resourceOf(pool.memberIdsUnsafe()[0]);
            }
            if (seenKeys.add(chosen)) {
                reqCats.add(chosen);
                int rid = universe.resourceIdOf(chosen);
                if (rid >= 0) {
                    seenClasses.add(graph.classIdOfResource(rid));
                }
            }
        }
        return reqCats.isEmpty() ? List.of() : List.copyOf(reqCats);
    }

    private static void pruneDeadStepsAndUnusedFacilities(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionQuery query,
        Map<Integer, Integer> coupledExtraMachineDemands,
        Map<StackKey, Long> concreteNet,
        List<TransientStep> transientSteps,
        List<StackKey> newFacilitiesToBuild,
        List<MaterializedCycleLoop> cycleLoops
    ) {
        for (int pass = 0; pass < 8; pass++) {
            boolean changed = false;

            // 1. Prune newFacilitiesToBuild not referenced by any current step.
            if (!newFacilitiesToBuild.isEmpty()) {
                Set<StackKey> usedInSteps = new LinkedHashSet<>(transientSteps.size());
                for (TransientStep ts : transientSteps) {
                    if (ts.requiredMachine() != null) {
                        usedInSteps.add(ts.requiredMachine());
                    }
                    usedInSteps.addAll(ts.requiredCatalysts());
                }
                boolean removedFac = newFacilitiesToBuild.removeIf(fac -> {
                    if (usedInSteps.contains(fac)) {
                        return false;
                    }
                    concreteNet.merge(fac, 1L, Math::addExact);
                    return true;
                });
                if (removedFac) {
                    changed = true;
                }
            }

            if (transientSteps.isEmpty()) {
                break;
            }

            // 2. Compute backward dependency closure from query targets + coupled steady machines.
            Set<StackKey> needed = new LinkedHashSet<>(query.transientDemands().keySet());
            for (int fc : coupledExtraMachineDemands.keySet()) {
                needed.add(universe.resourceOf(graph.classOf(fc).canonicalResourceId()));
            }
            Map<Integer, MaterializedCycleLoop> loopByStep = new HashMap<>();
            for (MaterializedCycleLoop loop : cycleLoops) {
                for (int idx : loop.transientStepIndices()) {
                    loopByStep.put(idx, loop);
                }
            }
            int sz = transientSteps.size();
            boolean[] active = new boolean[sz];
            boolean closureChanged = true;
            while (closureChanged) {
                closureChanged = false;
                for (int i = sz - 1; i >= 0; i--) {
                    if (active[i]) {
                        continue;
                    }
                    TransientStep s = transientSteps.get(i);
                    boolean hit = false;
                    for (StackKey out : s.outputs().keySet()) {
                        if (needed.contains(out)) {
                            hit = true;
                            break;
                        }
                    }
                    if (!hit) {
                        continue;
                    }
                    active[i] = true;
                    closureChanged = true;
                    needed.addAll(s.inputs().keySet());
                    if (s.requiredMachine() != null) {
                        needed.add(s.requiredMachine());
                    }
                    needed.addAll(s.requiredCatalysts());
                    MaterializedCycleLoop loop = loopByStep.get(i);
                    if (loop != null) {
                        needed.addAll(loop.workingSeedAmounts().keySet());
                        for (int li : loop.transientStepIndices()) {
                            if (li >= 0 && li < sz && !active[li]) {
                                active[li] = true;
                                TransientStep ls = transientSteps.get(li);
                                needed.addAll(ls.inputs().keySet());
                                if (ls.requiredMachine() != null) {
                                    needed.add(ls.requiredMachine());
                                }
                                needed.addAll(ls.requiredCatalysts());
                            }
                        }
                    }
                }
            }

            int deadCount = 0;
            for (int i = 0; i < sz; i++) {
                if (!active[i]) {
                    deadCount++;
                }
            }
            if (deadCount > 0) {
                int[] remap = new int[sz];
                Arrays.fill(remap, -1);
                List<TransientStep> kept = new ArrayList<>(sz - deadCount);
                for (int i = 0; i < sz; i++) {
                    TransientStep s = transientSteps.get(i);
                    if (active[i]) {
                        remap[i] = kept.size();
                        kept.add(s);
                    } else {
                        for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
                            concreteNet.merge(ie.getKey(), ie.getValue(), Math::addExact);
                        }
                        for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                            concreteNet.merge(oe.getKey(), -oe.getValue(), Math::addExact);
                        }
                    }
                }
                transientSteps.clear();
                transientSteps.addAll(kept);
                remapCycleLoops(cycleLoops, remap);
                changed = true;
            }
            if (!changed) {
                break;
            }
        }
    }

    private static void trimExcessBatchesBackward(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        SolvedFlowResult flow,
        Map<StackKey, Long> ownedStockUsed,
        Map<StackKey, Long> concreteNet,
        List<TransientStep> transientSteps,
        List<MaterializedCycleLoop> cycleLoops
    ) {
        if (transientSteps.isEmpty()) {
            return;
        }
        Set<Integer> loopSteps = new HashSet<>();
        Map<StackKey, Long> cycleSeedReserve = new HashMap<>();
        Map<StackKey, Long> netReserve = new HashMap<>();
        for (MaterializedCycleLoop loop : cycleLoops) {
            loopSteps.addAll(loop.transientStepIndices());
            for (Map.Entry<StackKey, Long> se : loop.workingSeedAmounts().entrySet()) {
                cycleSeedReserve.merge(se.getKey(), se.getValue(), Math::max);
                netReserve.merge(se.getKey(), se.getValue(), Math::max);
            }
        }
        // Track strictly external (non-loop) supply for every working-capital seed so an amplifying
        // cycle's own post-start output (e.g. oil/water producing +10000 mB water) NEVER justifies
        // trimming the external bootstrap producer (e.g. biomass_pellet x5 = 250 mB) below seed!
        Map<StackKey, Long> externalSeedSupply = new HashMap<>();
        if (!cycleSeedReserve.isEmpty()) {
            for (StackKey sk : cycleSeedReserve.keySet()) {
                long ext = Math.max(ownedStockUsed.getOrDefault(sk, 0L), belief.ownedStockAmount(sk));
                long net = concreteNet.getOrDefault(sk, 0L);
                if (net < 0L) {
                    ext = Math.addExact(ext, -net);
                }
                externalSeedSupply.put(sk, ext);
            }
            for (int i = 0; i < transientSteps.size(); i++) {
                if (loopSteps.contains(i)) {
                    continue;
                }
                for (Map.Entry<StackKey, Long> oe : transientSteps.get(i).outputs().entrySet()) {
                    if (cycleSeedReserve.containsKey(oe.getKey())) {
                        externalSeedSupply.merge(oe.getKey(), oe.getValue(), Math::addExact);
                    }
                }
            }
        }
        // Do not let causally-excluded post-machine byproduct outputs justify trimming an upstream
        // producer whose output is needed before the machine exists (e.g. bucket before fluid_laser_base).
        Map<StackKey, Long> exResMap = computeExcludedByproductReserve(graph, universe, flow, transientSteps);
        for (Map.Entry<StackKey, Long> exE : exResMap.entrySet()) {
            netReserve.merge(exE.getKey(), exE.getValue(), Math::addExact);
        }
        for (int sweep = 0; sweep < 4; sweep++) {
            boolean anyTrimmed = false;
            for (int i = transientSteps.size() - 1; i >= 0; i--) {
                if (loopSteps.contains(i)) {
                    continue;
                }
                TransientStep s = transientSteps.get(i);
                long oldB = s.batches();
                if (oldB <= 1L || s.outputs().isEmpty()) {
                    continue;
                }
                long reducible = oldB - 1L;
                for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                    long totalOut = oe.getValue();
                    if (totalOut % oldB != 0L) {
                        reducible = 0L;
                        break;
                    }
                    long perBatch = totalOut / oldB;
                    if (perBatch <= 0L) {
                        reducible = 0L;
                        break;
                    }
                    long reserve = netReserve.getOrDefault(oe.getKey(), 0L);
                    long excess = concreteNet.getOrDefault(oe.getKey(), 0L) - reserve;
                    long cycleSeed = cycleSeedReserve.getOrDefault(oe.getKey(), 0L);
                    if (cycleSeed > 0L) {
                        long extExcess = externalSeedSupply.getOrDefault(oe.getKey(), 0L) - cycleSeed;
                        excess = Math.min(excess, extExcess);
                    }
                    if (excess < perBatch) {
                        reducible = 0L;
                        break;
                    }
                    reducible = Math.min(reducible, excess / perBatch);
                }
                if (reducible <= 0L) {
                    continue;
                }
                boolean inputsExact = true;
                for (long totalIn : s.inputs().values()) {
                    if (totalIn % oldB != 0L) {
                        inputsExact = false;
                        break;
                    }
                }
                if (!inputsExact) {
                    continue;
                }
                long newB = oldB - reducible;
                Map<StackKey, Long> newIns = new LinkedHashMap<>(s.inputs().size() * 2);
                for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
                    long perB = ie.getValue() / oldB;
                    long newAmt = Math.multiplyExact(perB, newB);
                    long delta = ie.getValue() - newAmt;
                    newIns.put(ie.getKey(), newAmt);
                    concreteNet.merge(ie.getKey(), delta, Math::addExact);
                }
                Map<StackKey, Long> newOuts = new LinkedHashMap<>(s.outputs().size() * 2);
                for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                    long perB = oe.getValue() / oldB;
                    long newAmt = Math.multiplyExact(perB, newB);
                    long delta = oe.getValue() - newAmt;
                    newOuts.put(oe.getKey(), newAmt);
                    concreteNet.merge(oe.getKey(), -delta, Math::addExact);
                    if (cycleSeedReserve.containsKey(oe.getKey())) {
                        externalSeedSupply.merge(oe.getKey(), -delta, Math::addExact);
                    }
                }
                transientSteps.set(
                    i,
                    new TransientStep(
                        s.recipeKey(),
                        s.systemId(),
                        newB,
                        newIns,
                        newOuts,
                        s.requiredMachine(),
                        s.requiredCatalysts(),
                        s.internalQuotientConversion()
                    )
                );
                anyTrimmed = true;
            }
            if (!anyTrimmed) {
                break;
            }
        }
    }

    private static void remapCycleLoops(List<MaterializedCycleLoop> cycleLoops, int[] remap) {
        if (cycleLoops.isEmpty()) {
            return;
        }
        List<MaterializedCycleLoop> updated = new ArrayList<>(cycleLoops.size());
        for (MaterializedCycleLoop loop : cycleLoops) {
            List<Integer> newIdxs = new ArrayList<>(loop.transientStepIndices().size());
            boolean complete = !loop.transientStepIndices().isEmpty();
            for (int oldIdx : loop.transientStepIndices()) {
                if (oldIdx < 0 || oldIdx >= remap.length || remap[oldIdx] < 0) {
                    complete = false;
                    break;
                }
                newIdxs.add(remap[oldIdx]);
            }
            if (complete) {
                updated.add(new MaterializedCycleLoop(newIdxs, loop.workingSeedAmounts()));
            }
        }
        cycleLoops.clear();
        cycleLoops.addAll(updated);
    }

    private static boolean hasInternalConcreteCycle(List<TransientStep> steps, List<Integer> idxs) {
        if (idxs.size() == 1) {
            TransientStep s = steps.get(idxs.getFirst());
            for (StackKey inK : s.inputs().keySet()) {
                if (s.outputs().containsKey(inK)) {
                    return true;
                }
            }
            return false;
        }
        for (int a : idxs) {
            TransientStep sa = steps.get(a);
            boolean feedsOther = false;
            boolean fedByOther = false;
            for (int b : idxs) {
                if (a == b) {
                    continue;
                }
                TransientStep sb = steps.get(b);
                for (StackKey outK : sa.outputs().keySet()) {
                    if (sb.inputs().containsKey(outK)) {
                        feedsOther = true;
                        break;
                    }
                }
                for (StackKey inK : sa.inputs().keySet()) {
                    if (sb.outputs().containsKey(inK)) {
                        fedByOther = true;
                        break;
                    }
                }
            }
            if (feedsOther && fedByOther) {
                return true;
            }
        }
        return false;
    }

    /**
     * Normalizes {@code cycleLoops} onto exact non-trivial concrete Tarjan SCCs of {@code steps}.
     *
     * <p>Graph-theoretic guarantee:
     * <ol>
     *     <li>Every emitted {@link MaterializedCycleLoop} is a complete non-trivial concrete Tarjan SCC
     *         ({@code |S| >= 2} or a concrete self-loop {@code inputs ∩ outputs != ∅}), so it is
     *         strictly convex in the concrete dependency graph (no path can exit and re-enter a loop)
     *         and mutually disjoint from every other loop.</li>
     *     <li>Quotient-level phantom loops whose concrete steps are actually acyclic (e.g. distinct
     *         fluid/item members of a shared quotient class) dissolve cleanly into normal DAG steps.</li>
     *     <li>Every concrete bridge step (including multi-step intra-class conversions) lying inside
     *         the same concrete SCC as an active cycle is automatically absorbed into that loop.</li>
     * </ol>
     */
    private static void consolidateConcreteCycleLoops(
        List<TransientStep> steps,
        List<MaterializedCycleLoop> cycleLoops
    ) {
        int n = steps.size();
        if (n == 0) {
            cycleLoops.clear();
            return;
        }

        // Build concrete material-flow adjacency i -> j (step i outputs an input of step j).
        Map<StackKey, List<Integer>> producers = new HashMap<>(n * 2);
        for (int i = 0; i < n; i++) {
            for (StackKey out : steps.get(i).outputs().keySet()) {
                producers.computeIfAbsent(out, k -> new ArrayList<>(2)).add(i);
            }
        }
        @SuppressWarnings("unchecked")
        List<Integer>[] adj = new List[n];
        boolean[] selfLoop = new boolean[n];
        for (int i = 0; i < n; i++) {
            adj[i] = new ArrayList<>(4);
            TransientStep s = steps.get(i);
            for (StackKey in : s.inputs().keySet()) {
                if (s.outputs().containsKey(in)) {
                    selfLoop[i] = true;
                    break;
                }
            }
        }
        for (int j = 0; j < n; j++) {
            for (StackKey in : steps.get(j).inputs().keySet()) {
                List<Integer> ps = producers.get(in);
                if (ps == null) {
                    continue;
                }
                for (int i : ps) {
                    if (i != j && !adj[i].contains(j)) {
                        adj[i].add(j);
                    }
                }
            }
        }

        // Iterative Tarjan SCC on concrete step graph 0..n-1.
        int[] dfn = new int[n];
        Arrays.fill(dfn, -1);
        int[] low = new int[n];
        boolean[] onStack = new boolean[n];
        int[] tarjanStack = new int[n];
        int[] dfsNode = new int[n];
        int[] dfsEdge = new int[n];
        int[] sccOf = new int[n];
        Arrays.fill(sccOf, -1);
        List<List<Integer>> sccMembers = new ArrayList<>();
        int sTop = 0;
        int nextDfn = 0;
        for (int start = 0; start < n; start++) {
            if (dfn[start] >= 0) {
                continue;
            }
            int dTop = 0;
            dfsNode[0] = start;
            dfsEdge[0] = 0;
            dfn[start] = low[start] = nextDfn++;
            tarjanStack[sTop++] = start;
            onStack[start] = true;
            while (dTop >= 0) {
                int u = dfsNode[dTop];
                int ei = dfsEdge[dTop];
                if (ei < adj[u].size()) {
                    dfsEdge[dTop] = ei + 1;
                    int w = adj[u].get(ei);
                    if (dfn[w] < 0) {
                        dfn[w] = low[w] = nextDfn++;
                        tarjanStack[sTop++] = w;
                        onStack[w] = true;
                        dTop++;
                        dfsNode[dTop] = w;
                        dfsEdge[dTop] = 0;
                    } else if (onStack[w] && dfn[w] < low[u]) {
                        low[u] = dfn[w];
                    }
                } else {
                    if (low[u] == dfn[u]) {
                        int sid = sccMembers.size();
                        List<Integer> mems = new ArrayList<>(2);
                        while (true) {
                            int w = tarjanStack[--sTop];
                            onStack[w] = false;
                            sccOf[w] = sid;
                            mems.add(w);
                            if (w == u) {
                                break;
                            }
                        }
                        sccMembers.add(mems);
                    }
                    dTop--;
                    if (dTop >= 0) {
                        int p = dfsNode[dTop];
                        if (low[u] < low[p]) {
                            low[p] = low[u];
                        }
                    }
                }
            }
        }

        // Index solver-provided loop order and seeds per concrete SCC.
        Map<Integer, List<Integer>> preferredOrderByScc = new LinkedHashMap<>();
        Map<Integer, Map<StackKey, Long>> seedsByScc = new LinkedHashMap<>();
        for (MaterializedCycleLoop loop : cycleLoops) {
            Set<Integer> touchedSccs = new LinkedHashSet<>(4);
            for (int sIdx : loop.transientStepIndices()) {
                if (sIdx < 0 || sIdx >= n) {
                    continue;
                }
                int sid = sccOf[sIdx];
                List<Integer> mems = sccMembers.get(sid);
                if (mems.size() < 2 && !selfLoop[sIdx]) {
                    continue; // Concrete step is acyclic; do not lock into a phantom loop.
                }
                touchedSccs.add(sid);
                List<Integer> pref = preferredOrderByScc.computeIfAbsent(sid, k -> new ArrayList<>(mems.size()));
                if (!pref.contains(sIdx)) {
                    pref.add(sIdx);
                }
            }
            for (int sid : touchedSccs) {
                Map<StackKey, Long> acc = seedsByScc.computeIfAbsent(sid, k -> new LinkedHashMap<>());
                for (Map.Entry<StackKey, Long> se : loop.workingSeedAmounts().entrySet()) {
                    if (se.getValue() > 0L) {
                        acc.merge(se.getKey(), se.getValue(), Math::max);
                    }
                }
            }
        }

        // Also promote any newly formed concrete SCC containing an expanded internalQuotientConversion step.
        List<MaterializedCycleLoop> normalized = new ArrayList<>();
        Set<Integer> emittedSccs = new LinkedHashSet<>();
        for (int sid : preferredOrderByScc.keySet()) {
            emittedSccs.add(sid);
            emitNormalizedSccLoop(steps, sccMembers.get(sid), preferredOrderByScc.get(sid), seedsByScc.get(sid), normalized);
        }
        for (int sid = 0; sid < sccMembers.size(); sid++) {
            if (emittedSccs.contains(sid)) {
                continue;
            }
            List<Integer> mems = sccMembers.get(sid);
            if (mems.size() < 2) {
                continue;
            }
            boolean hasConv = false;
            for (int idx : mems) {
                if (steps.get(idx).internalQuotientConversion()) {
                    hasConv = true;
                    break;
                }
            }
            if (!hasConv) {
                continue;
            }
            emittedSccs.add(sid);
            emitNormalizedSccLoop(steps, mems, List.of(), Map.of(), normalized);
        }

        cycleLoops.clear();
        cycleLoops.addAll(normalized);
    }

    private static void emitNormalizedSccLoop(
        List<TransientStep> steps,
        List<Integer> allSccMembers,
        @Nullable List<Integer> preferredOrder,
        @Nullable Map<StackKey, Long> solverSeeds,
        List<MaterializedCycleLoop> out
    ) {
        List<Integer> ordered = new ArrayList<>(allSccMembers.size());
        if (preferredOrder != null) {
            for (int idx : preferredOrder) {
                if (!ordered.contains(idx)) {
                    ordered.add(idx);
                }
            }
        }
        List<Integer> remaining = new ArrayList<>(allSccMembers.size());
        for (int idx : allSccMembers) {
            if (!ordered.contains(idx)) {
                remaining.add(idx);
            }
        }
        remaining.sort(Integer::compareTo);
        ordered.addAll(remaining);

        // Restrict seeds strictly to resources actually consumed inside this concrete SCC.
        Set<StackKey> consumedInScc = new LinkedHashSet<>();
        Set<StackKey> producedInScc = new LinkedHashSet<>();
        for (int idx : ordered) {
            consumedInScc.addAll(steps.get(idx).inputs().keySet());
            producedInScc.addAll(steps.get(idx).outputs().keySet());
        }
        Map<StackKey, Long> cleanSeeds = new LinkedHashMap<>();
        if (solverSeeds != null) {
            for (Map.Entry<StackKey, Long> se : solverSeeds.entrySet()) {
                if (se.getValue() > 0L && consumedInScc.contains(se.getKey())) {
                    cleanSeeds.put(se.getKey(), se.getValue());
                }
            }
        }
        if (cleanSeeds.isEmpty()) {
            // Pick one concrete internal seed (consumed and produced within this SCC) for newly formed conversion loops.
            for (int idx : ordered) {
                TransientStep s = steps.get(idx);
                if (s.internalQuotientConversion()) {
                    continue;
                }
                for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
                    if (producedInScc.contains(ie.getKey())) {
                        long perBatch = Math.max(1L, ie.getValue() / Math.max(1L, s.batches()));
                        cleanSeeds.put(ie.getKey(), perBatch);
                        break;
                    }
                }
                if (!cleanSeeds.isEmpty()) {
                    break;
                }
            }
        }
        out.add(new MaterializedCycleLoop(ordered, cleanSeeds));
    }

    private static Map<StackKey, Long> computeExcludedByproductReserve(
        QuotientGraph graph,
        RecipeUniverse universe,
        SolvedFlowResult flow,
        List<TransientStep> transientSteps
    ) {
        if (flow.excludedByproductOutputs().isEmpty()) {
            return Map.of();
        }
        Map<CompiledRecipeKey, IntOpenHashSet> excludedByKey = new HashMap<>(
            flow.excludedByproductOutputs().size() * 2 + 2
        );
        for (long pair : flow.excludedByproductOutputs()) {
            int qrid = (int) (pair >>> 32);
            int oc = (int) pair;
            if (qrid >= 0 && qrid < graph.recipeCount()) {
                for (QuotientBranch br : graph.recipeOf(qrid).branches()) {
                    excludedByKey.computeIfAbsent(br.key(), k -> new IntOpenHashSet(2)).add(oc);
                }
            }
        }
        Map<StackKey, Long> reserve = new LinkedHashMap<>();
        for (TransientStep s : transientSteps) {
            IntOpenHashSet exCls = excludedByKey.get(s.recipeKey());
            if (exCls == null) {
                continue;
            }
            for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                int rid = universe.resourceIdOf(oe.getKey());
                if (rid >= 0 && exCls.contains(graph.classIdOfResource(rid))) {
                    reserve.merge(oe.getKey(), oe.getValue(), Math::addExact);
                }
            }
        }
        return reserve;
    }

    private static void ensureWorkingCycleExternalSeeds(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        SolvedFlowResult flow,
        List<TransientStep> transientSteps,
        List<MaterializedCycleLoop> cycleLoops,
        Map<StackKey, Long> ownedStockUsed,
        Map<StackKey, Long> worldAcquired,
        Map<StackKey, Long> assumedResources,
        Map<StackKey, Long> transientSurplus
    ) {
        if (cycleLoops.isEmpty()) {
            return;
        }
        Set<Integer> allLoopSteps = new HashSet<>();
        Map<StackKey, Long> requiredSeeds = new LinkedHashMap<>();
        for (MaterializedCycleLoop loop : cycleLoops) {
            allLoopSteps.addAll(loop.transientStepIndices());
            for (Map.Entry<StackKey, Long> se : loop.workingSeedAmounts().entrySet()) {
                if (se.getValue() > 0L) {
                    requiredSeeds.merge(se.getKey(), se.getValue(), Math::max);
                }
            }
        }
        if (requiredSeeds.isEmpty()) {
            return;
        }
        Map<StackKey, Long> externalSupply = new HashMap<>(requiredSeeds.size() * 2 + 4);
        for (StackKey sk : requiredSeeds.keySet()) {
            long ext = ownedStockUsed.getOrDefault(sk, 0L)
                    + worldAcquired.getOrDefault(sk, 0L)
                    + assumedResources.getOrDefault(sk, 0L);
            externalSupply.put(sk, ext);
        }
        for (int i = 0; i < transientSteps.size(); i++) {
            if (allLoopSteps.contains(i)) {
                continue;
            }
            for (Map.Entry<StackKey, Long> oe : transientSteps.get(i).outputs().entrySet()) {
                if (requiredSeeds.containsKey(oe.getKey())) {
                    externalSupply.merge(oe.getKey(), oe.getValue(), Math::addExact);
                }
            }
        }
        for (Map.Entry<StackKey, Long> re : requiredSeeds.entrySet()) {
            StackKey sk = re.getKey();
            long need = re.getValue();
            long have = externalSupply.getOrDefault(sk, 0L);
            if (have >= need) {
                continue;
            }
            long deficit = need - have;
            long availStock = Math.max(0L, belief.ownedStockAmount(sk) - ownedStockUsed.getOrDefault(sk, 0L));
            long fromStock = Math.min(deficit, availStock);
            if (fromStock > 0L) {
                ownedStockUsed.merge(sk, fromStock, Math::addExact);
                transientSurplus.merge(sk, fromStock, Math::addExact);
                deficit -= fromStock;
            }
            if (deficit > 0L) {
                int resId = universe.resourceIdOf(sk);
                int cid = resId >= 0 ? graph.classIdOfResource(resId) : -1;
                if (cid >= 0 && flow.transientAssumed().containsKey(cid) && !flow.transientWorldAcquired().containsKey(cid)) {
                    assumedResources.merge(sk, deficit, Math::addExact);
                } else {
                    worldAcquired.merge(sk, deficit, Math::addExact);
                }
                transientSurplus.merge(sk, deficit, Math::addExact);
            }
        }
    }

    private static void orderTransientStepsCausally(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        Map<Integer, Integer> coupledExtraMachineDemands,
        Map<StackKey, Long> ownedStockUsed,
        Map<StackKey, Long> worldAcquired,
        Map<StackKey, Long> assumedResources,
        List<StackKey> newFacilitiesToBuild,
        List<TransientStep> transientSteps,
        List<MaterializedCycleLoop> cycleLoops
    ) {
        int n = transientSteps.size();
        if (n <= 1) {
            return;
        }

        // Group steps: each cycle loop moves as one ordered unit; every other step is a singleton unit.
        List<int[]> units = new ArrayList<>(n);
        List<@Nullable Map<StackKey, Long>> unitSeeds = new ArrayList<>(n);
        boolean[] inLoop = new boolean[n];
        Map<Integer, MaterializedCycleLoop> loopAtFirst = new HashMap<>();
        for (MaterializedCycleLoop loop : cycleLoops) {
            int first = Integer.MAX_VALUE;
            boolean ok = !loop.transientStepIndices().isEmpty();
            for (int idx : loop.transientStepIndices()) {
                if (idx < 0 || idx >= n || inLoop[idx]) {
                    ok = false;
                    break;
                }
                if (idx < first) {
                    first = idx;
                }
            }
            if (ok && first < n) {
                for (int idx : loop.transientStepIndices()) {
                    inLoop[idx] = true;
                }
                loopAtFirst.put(first, loop);
            }
        }
        for (int i = 0; i < n; i++) {
            MaterializedCycleLoop loop = loopAtFirst.get(i);
            if (loop != null) {
                int[] arr = new int[loop.transientStepIndices().size()];
                for (int k = 0; k < arr.length; k++) {
                    arr[k] = loop.transientStepIndices().get(k);
                }
                units.add(arr);
                unitSeeds.add(loop.workingSeedAmounts());
            } else if (!inLoop[i]) {
                units.add(new int[]{i});
                unitSeeds.add(null);
            }
        }

        Map<StackKey, Long> simInv = new LinkedHashMap<>();
        ownedStockUsed.forEach((k, v) -> simInv.merge(k, v, Math::addExact));
        worldAcquired.forEach((k, v) -> simInv.merge(k, v, Math::addExact));
        assumedResources.forEach((k, v) -> simInv.merge(k, v, Math::addExact));
        for (MaterializedCycleLoop loop : cycleLoops) {
            for (Map.Entry<StackKey, Long> se : loop.workingSeedAmounts().entrySet()) {
                long need = se.getValue();
                if (need <= 0L) {
                    continue;
                }
                StackKey sk = se.getKey();
                long freeStock = Math.max(0L, belief.ownedStockAmount(sk) - ownedStockUsed.getOrDefault(sk, 0L));
                long loan = Math.min(freeStock, need);
                if (loan > 0L) {
                    long cur = simInv.getOrDefault(sk, 0L);
                    long want = Math.addExact(ownedStockUsed.getOrDefault(sk, 0L), loan);
                    if (cur < want) {
                        simInv.put(sk, want);
                    }
                }
            }
        }

        Set<StackKey> readyFacs = new HashSet<>(belief.ownedFacilities());
        IntOpenHashSet readyFacClasses = new IntOpenHashSet();
        for (StackKey fk : belief.ownedFacilities()) {
            int rid = universe.resourceIdOf(fk);
            if (rid >= 0) {
                readyFacClasses.add(graph.classIdOfResource(rid));
            }
        }
        for (Map.Entry<StackKey, Long> se : belief.ownedStock().entrySet()) {
            if (se.getValue() > 0L) {
                readyFacs.add(se.getKey());
                int rid = universe.resourceIdOf(se.getKey());
                if (rid >= 0) {
                    readyFacClasses.add(graph.classIdOfResource(rid));
                }
            }
        }
        for (StackKey iwf : universe.worldTruth().inWorldFacilities()) {
            readyFacs.add(iwf);
            int rid = universe.resourceIdOf(iwf);
            if (rid >= 0) {
                readyFacClasses.add(graph.classIdOfResource(rid));
            }
        }

        Map<StackKey, Long> unplacedFacs = new LinkedHashMap<>();
        for (StackKey fk : newFacilitiesToBuild) {
            unplacedFacs.merge(fk, 1L, Long::sum);
        }
        for (Map.Entry<Integer, Integer> ce : coupledExtraMachineDemands.entrySet()) {
            if (ce.getValue() > 0) {
                StackKey fk = universe.resourceOf(graph.classOf(ce.getKey()).canonicalResourceId());
                unplacedFacs.merge(fk, (long) ce.getValue(), Long::sum);
            }
        }

        int uCount = units.size();
        boolean[] scheduled = new boolean[uCount];
        List<TransientStep> ordered = new ArrayList<>(n);
        int[] remap = new int[n];
        Arrays.fill(remap, -1);

        for (int placed = 0; placed < uCount; placed++) {
            // Compute active seed reserve required by still-unscheduled working-capital cycle loops.
            Map<StackKey, Long> activeSeedReserve = null;
            for (int ui = 0; ui < uCount; ui++) {
                if (scheduled[ui]) {
                    continue;
                }
                Map<StackKey, Long> seeds = unitSeeds.get(ui);
                if (seeds != null && !seeds.isEmpty()) {
                    if (activeSeedReserve == null) {
                        activeSeedReserve = new HashMap<>(4);
                    }
                    for (Map.Entry<StackKey, Long> se : seeds.entrySet()) {
                        activeSeedReserve.merge(se.getKey(), se.getValue(), Math::max);
                    }
                }
            }

            int chosenU = -1;
            // Pass 1: prioritize any ready working-capital cycle loop immediately so downstream consumers
            // never steal its bootstrap seed before the cycle amplifies/fires!
            for (int ui = 0; ui < uCount; ui++) {
                if (scheduled[ui] || unitSeeds.get(ui) == null) {
                    continue;
                }
                if (isUnitCausallyReady(
                    graph,
                    universe,
                    transientSteps,
                    units.get(ui),
                    true,
                    simInv,
                    readyFacs,
                    readyFacClasses,
                    unplacedFacs
                )) {
                    chosenU = ui;
                    break;
                }
            }
            // Pass 2: schedule ready non-loop units that do not eat below any unscheduled cycle's seed reserve.
            if (chosenU < 0) {
                for (int ui = 0; ui < uCount; ui++) {
                    if (scheduled[ui] || unitSeeds.get(ui) != null) {
                        continue;
                    }
                    if (isUnitCausallyReady(
                        graph,
                        universe,
                        transientSteps,
                        units.get(ui),
                        false,
                        simInv,
                        readyFacs,
                        readyFacClasses,
                        unplacedFacs
                    ) && preservesCycleSeedReserve(transientSteps.get(units.get(ui)[0]), simInv, activeSeedReserve)) {
                        chosenU = ui;
                        break;
                    }
                }
            }
            // Pass 3: relax seed reserve if no seed-preserving non-loop unit was ready.
            if (chosenU < 0 && activeSeedReserve != null) {
                for (int ui = 0; ui < uCount; ui++) {
                    if (scheduled[ui] || unitSeeds.get(ui) != null) {
                        continue;
                    }
                    if (isUnitCausallyReady(
                        graph,
                        universe,
                        transientSteps,
                        units.get(ui),
                        false,
                        simInv,
                        readyFacs,
                        readyFacClasses,
                        unplacedFacs
                    )) {
                        chosenU = ui;
                        break;
                    }
                }
            }
            if (chosenU < 0) {
                // Fallback when a partial deficit or unbootstrapped cycle exists: always prefer an
                // unscheduled unit with the fewest unscheduled upstream producers of its missing
                // inputs/facilities first, then minimum shortfall — preserving topological producer order!
                Set<StackKey> unscheduledProduced = new HashSet<>();
                for (int ui = 0; ui < uCount; ui++) {
                    if (scheduled[ui]) {
                        continue;
                    }
                    for (int idx : units.get(ui)) {
                        unscheduledProduced.addAll(transientSteps.get(idx).outputs().keySet());
                    }
                }
                long bestPenalty = Long.MAX_VALUE;
                for (int ui = 0; ui < uCount; ui++) {
                    if (scheduled[ui]) {
                        continue;
                    }
                    long pen = estimateUnitShortfall(
                        graph,
                        universe,
                        transientSteps,
                        units.get(ui),
                        simInv,
                        readyFacs,
                        readyFacClasses,
                        unplacedFacs,
                        unscheduledProduced
                    );
                    if (pen < bestPenalty) {
                        bestPenalty = pen;
                        chosenU = ui;
                    }
                }
            }
            scheduled[chosenU] = true;
            for (int oldIdx : units.get(chosenU)) {
                TransientStep step = transientSteps.get(oldIdx);
                placeRequiredFacilities(graph, universe, step, simInv, readyFacs, readyFacClasses, unplacedFacs);
                for (Map.Entry<StackKey, Long> ie : step.inputs().entrySet()) {
                    simInv.merge(ie.getKey(), -ie.getValue(), Long::sum);
                }
                for (Map.Entry<StackKey, Long> oe : step.outputs().entrySet()) {
                    simInv.merge(oe.getKey(), oe.getValue(), Long::sum);
                }
                remap[oldIdx] = ordered.size();
                ordered.add(step);
            }
        }

        transientSteps.clear();
        transientSteps.addAll(ordered);
        remapCycleLoops(cycleLoops, remap);
    }

    private static boolean preservesCycleSeedReserve(
        TransientStep step,
        Map<StackKey, Long> simInv,
        @Nullable Map<StackKey, Long> activeSeedReserve
    ) {
        if (activeSeedReserve == null || activeSeedReserve.isEmpty()) {
            return true;
        }
        for (Map.Entry<StackKey, Long> ie : step.inputs().entrySet()) {
            long reserve = activeSeedReserve.getOrDefault(ie.getKey(), 0L);
            if (reserve <= 0L) {
                continue;
            }
            long outAmt = step.outputs().getOrDefault(ie.getKey(), 0L);
            if (outAmt >= ie.getValue()) {
                continue;
            }
            long after = simInv.getOrDefault(ie.getKey(), 0L) - ie.getValue() + outAmt;
            if (after < reserve) {
                return false;
            }
        }
        return true;
    }

    private static boolean isUnitCausallyReady(
        QuotientGraph graph,
        RecipeUniverse universe,
        List<TransientStep> steps,
        int[] unit,
        boolean isLoopUnit,
        Map<StackKey, Long> simInv,
        Set<StackKey> readyFacs,
        IntOpenHashSet readyFacClasses,
        Map<StackKey, Long> unplacedFacs
    ) {
        if (!isLoopUnit && unit.length == 1) {
            TransientStep s = steps.get(unit[0]);
            Map<StackKey, Long> facConsumed = new HashMap<>(4);
            Set<StackKey> newlyReadyInUnit = new HashSet<>(4);
            if (!canSatisfyFacility(graph, universe, s.requiredMachine(), simInv, readyFacs, readyFacClasses, unplacedFacs, facConsumed, newlyReadyInUnit)) {
                return false;
            }
            for (StackKey cat : s.requiredCatalysts()) {
                if (!canSatisfyFacility(graph, universe, cat, simInv, readyFacs, readyFacClasses, unplacedFacs, facConsumed, newlyReadyInUnit)) {
                    return false;
                }
            }
            for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
                long avail = simInv.getOrDefault(ie.getKey(), 0L) - facConsumed.getOrDefault(ie.getKey(), 0L);
                if (avail < ie.getValue()) {
                    return false;
                }
            }
            return true;
        }
        // Multi-step working-capital cycle: check all facilities ready AND at least one firing round can start.
        Map<StackKey, Long> facConsumed = new HashMap<>(4);
        Set<StackKey> newlyReadyInUnit = new HashSet<>(4);
        for (int idx : unit) {
            TransientStep s = steps.get(idx);
            if (!canSatisfyFacility(graph, universe, s.requiredMachine(), simInv, readyFacs, readyFacClasses, unplacedFacs, facConsumed, newlyReadyInUnit)) {
                return false;
            }
            for (StackKey cat : s.requiredCatalysts()) {
                if (!canSatisfyFacility(graph, universe, cat, simInv, readyFacs, readyFacClasses, unplacedFacs, facConsumed, newlyReadyInUnit)) {
                    return false;
                }
            }
        }
        // Simulate on scratch inventory to confirm the cycle can fire to completion.
        Map<StackKey, Long> scratchInv = new HashMap<>(simInv);
        for (Map.Entry<StackKey, Long> fc : facConsumed.entrySet()) {
            scratchInv.merge(fc.getKey(), -fc.getValue(), Long::sum);
        }
        long[] rem = new long[unit.length];
        for (int k = 0; k < unit.length; k++) {
            rem[k] = steps.get(unit[k]).batches();
        }
        for (int round = 0; round < 512; round++) {
            boolean anyRem = false;
            boolean progress = false;
            Map<StackKey, Long> beforeRound = new HashMap<>(scratchInv);
            long[] firedInRound = new long[unit.length];
            Map<StackKey, Long> roundIn = new HashMap<>(8);
            for (int k = 0; k < unit.length; k++) {
                if (rem[k] <= 0L) {
                    continue;
                }
                anyRem = true;
                TransientStep s = steps.get(unit[k]);
                long fire = rem[k];
                for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
                    long perB = Math.max(1L, ie.getValue() / s.batches());
                    long have = Math.max(0L, scratchInv.getOrDefault(ie.getKey(), 0L));
                    fire = Math.min(fire, have / perB);
                    if (fire <= 0L) {
                        break;
                    }
                }
                if (fire > 0L) {
                    for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
                        long amt = (ie.getValue() / s.batches()) * fire;
                        scratchInv.merge(ie.getKey(), -amt, Long::sum);
                        roundIn.merge(ie.getKey(), amt, Long::sum);
                    }
                    for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
                        scratchInv.merge(oe.getKey(), (oe.getValue() / s.batches()) * fire, Long::sum);
                    }
                    rem[k] -= fire;
                    firedInRound[k] = fire;
                    progress = true;
                }
            }
            if (!anyRem) {
                return true;
            }
            if (!progress) {
                return false;
            }
            // Exact O(1) integer fast-forward for identical repeating rounds (e.g. 132k bucket reuses).
            long extra = Long.MAX_VALUE;
            boolean anyFired = false;
            for (int k = 0; k < unit.length; k++) {
                if (firedInRound[k] > 0L) {
                    anyFired = true;
                    extra = Math.min(extra, rem[k] / firedInRound[k]);
                }
            }
            if (anyFired && extra > 0L && extra < Long.MAX_VALUE) {
                Set<StackKey> touched = new HashSet<>(beforeRound.keySet());
                touched.addAll(scratchInv.keySet());
                for (StackKey tk : touched) {
                    long delta = scratchInv.getOrDefault(tk, 0L) - beforeRound.getOrDefault(tk, 0L);
                    if (delta < 0L) {
                        long availAfter = scratchInv.getOrDefault(tk, 0L);
                        long needOne = roundIn.getOrDefault(tk, 0L);
                        extra = Math.min(extra, Math.max(0L, (availAfter - needOne) / (-delta)));
                    }
                }
                if (extra > 0L) {
                    for (int k = 0; k < unit.length; k++) {
                        if (firedInRound[k] > 0L) {
                            rem[k] -= firedInRound[k] * extra;
                        }
                    }
                    for (StackKey tk : touched) {
                        long delta = scratchInv.getOrDefault(tk, 0L) - beforeRound.getOrDefault(tk, 0L);
                        if (delta != 0L) {
                            scratchInv.merge(tk, delta * extra, Long::sum);
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean canSatisfyFacility(
        QuotientGraph graph,
        RecipeUniverse universe,
        @Nullable StackKey fac,
        Map<StackKey, Long> simInv,
        Set<StackKey> readyFacs,
        IntOpenHashSet readyFacClasses,
        Map<StackKey, Long> unplacedFacs,
        Map<StackKey, Long> facConsumed,
        Set<StackKey> newlyReadyInUnit
    ) {
        if (fac == null || readyFacs.contains(fac) || newlyReadyInUnit.contains(fac)) {
            return true;
        }
        int rid = universe.resourceIdOf(fac);
        int cid = rid >= 0 ? graph.classIdOfResource(rid) : -1;
        if (cid >= 0 && readyFacClasses.contains(cid)) {
            return true;
        }
        long used = facConsumed.getOrDefault(fac, 0L);
        if (unplacedFacs.getOrDefault(fac, 0L) > used && simInv.getOrDefault(fac, 0L) > used) {
            facConsumed.put(fac, used + 1L);
            newlyReadyInUnit.add(fac);
            return true;
        }
        if (cid >= 0) {
            for (int memRid : graph.classOf(cid).memberResourceIdsUnsafe()) {
                StackKey sib = universe.resourceOf(memRid);
                if (newlyReadyInUnit.contains(sib)) {
                    return true;
                }
                long sibUsed = facConsumed.getOrDefault(sib, 0L);
                if (unplacedFacs.getOrDefault(sib, 0L) > sibUsed && simInv.getOrDefault(sib, 0L) > sibUsed) {
                    facConsumed.put(sib, sibUsed + 1L);
                    newlyReadyInUnit.add(sib);
                    return true;
                }
            }
        }
        return false;
    }

    private static void placeRequiredFacilities(
        QuotientGraph graph,
        RecipeUniverse universe,
        TransientStep step,
        Map<StackKey, Long> simInv,
        Set<StackKey> readyFacs,
        IntOpenHashSet readyFacClasses,
        Map<StackKey, Long> unplacedFacs
    ) {
        placeSingleFacility(graph, universe, step.requiredMachine(), simInv, readyFacs, readyFacClasses, unplacedFacs);
        for (StackKey cat : step.requiredCatalysts()) {
            placeSingleFacility(graph, universe, cat, simInv, readyFacs, readyFacClasses, unplacedFacs);
        }
    }

    private static void placeSingleFacility(
        QuotientGraph graph,
        RecipeUniverse universe,
        @Nullable StackKey fac,
        Map<StackKey, Long> simInv,
        Set<StackKey> readyFacs,
        IntOpenHashSet readyFacClasses,
        Map<StackKey, Long> unplacedFacs
    ) {
        if (fac == null || readyFacs.contains(fac)) {
            return;
        }
        int rid = universe.resourceIdOf(fac);
        int cid = rid >= 0 ? graph.classIdOfResource(rid) : -1;
        if (cid >= 0 && readyFacClasses.contains(cid)) {
            return;
        }
        long unplaced = unplacedFacs.getOrDefault(fac, 0L);
        if (unplaced > 0L && simInv.getOrDefault(fac, 0L) > 0L) {
            simInv.merge(fac, -1L, Long::sum);
            if (unplaced == 1L) {
                unplacedFacs.remove(fac);
            } else {
                unplacedFacs.put(fac, unplaced - 1L);
            }
            readyFacs.add(fac);
            if (cid >= 0) {
                readyFacClasses.add(cid);
            }
            return;
        }
        if (cid >= 0) {
            for (int memRid : graph.classOf(cid).memberResourceIdsUnsafe()) {
                StackKey sib = universe.resourceOf(memRid);
                long sibUnplaced = unplacedFacs.getOrDefault(sib, 0L);
                if (sibUnplaced > 0L && simInv.getOrDefault(sib, 0L) > 0L) {
                    simInv.merge(sib, -1L, Long::sum);
                    if (sibUnplaced == 1L) {
                        unplacedFacs.remove(sib);
                    } else {
                        unplacedFacs.put(sib, sibUnplaced - 1L);
                    }
                    readyFacs.add(sib);
                    readyFacClasses.add(cid);
                    return;
                }
            }
        }
    }

    private static long estimateUnitShortfall(
        QuotientGraph graph,
        RecipeUniverse universe,
        List<TransientStep> steps,
        int[] unit,
        Map<StackKey, Long> simInv,
        Set<StackKey> readyFacs,
        IntOpenHashSet readyFacClasses,
        Map<StackKey, Long> unplacedFacs,
        Set<StackKey> unscheduledProduced
    ) {
        long pen = 0L;
        Map<StackKey, Long> dummy = new HashMap<>(4);
        Set<StackKey> newlyReady = new HashSet<>(4);
        Set<StackKey> unitProduced = new HashSet<>(4);
        for (int idx : unit) {
            unitProduced.addAll(steps.get(idx).outputs().keySet());
        }
        for (int idx : unit) {
            TransientStep s = steps.get(idx);
            if (!canSatisfyFacility(graph, universe, s.requiredMachine(), simInv, readyFacs, readyFacClasses, unplacedFacs, dummy, newlyReady)) {
                pen += (s.requiredMachine() != null && unscheduledProduced.contains(s.requiredMachine())) ? 10_000_000L : 100_000L;
            }
            for (StackKey cat : s.requiredCatalysts()) {
                if (!canSatisfyFacility(graph, universe, cat, simInv, readyFacs, readyFacClasses, unplacedFacs, dummy, newlyReady)) {
                    pen += unscheduledProduced.contains(cat) ? 10_000_000L : 100_000L;
                }
            }
            for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
                long miss = ie.getValue() - simInv.getOrDefault(ie.getKey(), 0L);
                if (miss > 0L) {
                    if (unscheduledProduced.contains(ie.getKey()) && !unitProduced.contains(ie.getKey())) {
                        pen += 1_000_000L;
                    }
                    pen += Math.min(100_000L, miss);
                }
            }
        }
        return pen;
    }

    /**
     * Converts surplus members to deficit members within a multi-member hand-craftable quotient class
     * using exact {@link InternalConversion} edges (e.g. unpacking blocks -> ingots, packing nuggets -> ingots).
     */
    private static void expandTransientIntraClassConversions(
        QuotientClass qc,
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        Map<StackKey, Long> concreteNet,
        List<TransientStep> transientSteps
    ) {
        List<InternalConversion> convs = qc.internalConversions();
        if (convs.isEmpty()) {
            return;
        }
        // Build directed adjacency among member resource IDs.
        Map<Integer, List<InternalConversion>> outgoing = new HashMap<>();
        for (InternalConversion ic : convs) {
            outgoing.computeIfAbsent(ic.fromResourceId(), k -> new ArrayList<>(2)).add(ic);
        }

        // Iteratively route surplus members toward deficit members along shortest conversion paths.
        // Satisfy larger-multiplier deficits first (e.g. ingots before nuggets) so unpacking a block
        // leaves exact intermediate ingots intact rather than over-shredding the entire block to nuggets.
        for (int iter = 0; iter < 32; iter++) {
            int deficitRes = -1;
            long bestDeficitMult = -1L;
            int surplusRes = -1;
            for (int r : qc.memberResourceIdsUnsafe()) {
                long bal = concreteNet.getOrDefault(universe.resourceOf(r), 0L);
                if (bal < 0L) {
                    long mult = graph.latticeMultiplierOfResource(r);
                    if (mult > bestDeficitMult) {
                        bestDeficitMult = mult;
                        deficitRes = r;
                    }
                } else if (bal > 0L && surplusRes < 0) {
                    surplusRes = r;
                }
            }
            if (deficitRes < 0) {
                break;
            }
            boolean moved = false;
            if (surplusRes >= 0) {
                List<InternalConversion> path = shortestConversionPath(surplusRes, deficitRes, outgoing);
                if (!path.isEmpty()) {
                    long neededAtEnd = -concreteNet.getOrDefault(universe.resourceOf(deficitRes), 0L);
                    long availAtStart = concreteNet.getOrDefault(universe.resourceOf(surplusRes), 0L);
                    long multStart = graph.latticeMultiplierOfResource(surplusRes);
                    long multEnd = graph.latticeMultiplierOfResource(deficitRes);
                    long neededLattice = Math.multiplyExact(neededAtEnd, multEnd);
                    long maxStartToUse = Math.min(availAtStart, Math.ceilDiv(neededLattice, multStart));
                    if (maxStartToUse > 0L) {
                        long curFlow = maxStartToUse;
                        for (InternalConversion step : path) {
                            long toMult = graph.latticeMultiplierOfResource(step.toResourceId());
                            long stepOutNeeded = Math.ceilDiv(neededLattice, toMult);
                            long batchesByNeed = Math.ceilDiv(stepOutNeeded, step.toAmount());
                            long batchesByAvail = curFlow / step.fromAmount();
                            long batches = Math.min(batchesByAvail, batchesByNeed);
                            if (batches <= 0L) {
                                break;
                            }
                            StackKey fromKey = universe.resourceOf(step.fromResourceId());
                            StackKey toKey = universe.resourceOf(step.toResourceId());
                            long inAmt = Math.multiplyExact(batches, step.fromAmount());
                            long outAmt = Math.multiplyExact(batches, step.toAmount());
                            concreteNet.merge(fromKey, -inAmt, Math::addExact);
                            concreteNet.merge(toKey, outAmt, Math::addExact);
                            UniverseRecipe ur = universe.recipeOf(step.universeRecipeId());
                            transientSteps.add(
                                new TransientStep(
                                    step.key(),
                                    ur.systemId(),
                                    batches,
                                    Map.of(fromKey, inAmt),
                                    Map.of(toKey, outAmt),
                                    null,
                                    true
                                )
                            );
                            curFlow = outAmt;
                            moved = true;
                        }
                    }
                }
            }
            if (moved) {
                continue;
            }
            // Fallback for multi-input conversions (e.g. 3 oak_planks -> 6 oak_slab when only 0..2 planks are in surplus)
            // or non-world-source deficits (e.g. oak_slab deficit when oak_planks is produced or a world source):
            // route from an actively produced member (topping up its producer chain cleanly) or a legitimate world source.
            StackKey deficitKey = universe.resourceOf(deficitRes);
            int chosenSrc = -1;
            List<InternalConversion> chosenPath = List.of();
            boolean srcIsWorld = false;
            for (int r : qc.memberResourceIdsUnsafe()) {
                if (r == deficitRes) {
                    continue;
                }
                List<InternalConversion> p = shortestConversionPath(r, deficitRes, outgoing);
                if (p.isEmpty()) {
                    continue;
                }
                StackKey rk = universe.resourceOf(r);
                int pIdx = findNonConversionProducerStep(transientSteps, rk);
                if (pIdx >= 0) {
                    chosenSrc = r;
                    chosenPath = p;
                    srcIsWorld = false;
                    break;
                }
                if (!isDirectWorldSourceMember(universe, belief, deficitKey)
                        && isDirectWorldSourceMember(universe, belief, rk)
                        && chosenSrc < 0) {
                    chosenSrc = r;
                    chosenPath = p;
                    srcIsWorld = true;
                }
            }
            if (chosenSrc < 0 || chosenPath.isEmpty()) {
                break;
            }
            long needEnd = -concreteNet.getOrDefault(deficitKey, 0L);
            long[] pathBatches = new long[chosenPath.size()];
            long needStart = needEnd;
            for (int pi = chosenPath.size() - 1; pi >= 0; pi--) {
                InternalConversion st = chosenPath.get(pi);
                long b = Math.ceilDiv(needStart, st.toAmount());
                pathBatches[pi] = b;
                needStart = Math.multiplyExact(b, st.fromAmount());
            }
            StackKey srcKey = universe.resourceOf(chosenSrc);
            long availSrc = Math.max(0L, concreteNet.getOrDefault(srcKey, 0L));
            long extraNeeded = Math.max(0L, needStart - availSrc);
            if (!srcIsWorld && extraNeeded > 0L) {
                if (!tryTopUpProducerChain(universe, belief, srcKey, extraNeeded, concreteNet, transientSteps, 0, new HashSet<>())) {
                    break;
                }
            }
            for (int pi = 0; pi < chosenPath.size(); pi++) {
                InternalConversion st = chosenPath.get(pi);
                long batches = pathBatches[pi];
                StackKey fromKey = universe.resourceOf(st.fromResourceId());
                StackKey toKey = universe.resourceOf(st.toResourceId());
                long inAmt = Math.multiplyExact(batches, st.fromAmount());
                long outAmt = Math.multiplyExact(batches, st.toAmount());
                concreteNet.merge(fromKey, -inAmt, Math::addExact);
                concreteNet.merge(toKey, outAmt, Math::addExact);
                UniverseRecipe ur = universe.recipeOf(st.universeRecipeId());
                transientSteps.add(
                    new TransientStep(
                        st.key(),
                        ur.systemId(),
                        batches,
                        Map.of(fromKey, inAmt),
                        Map.of(toKey, outAmt),
                        null,
                        true
                    )
                );
                moved = true;
            }
            if (!moved) {
                break;
            }
        }
    }

    private static boolean isDirectWorldSourceMember(
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        StackKey key
    ) {
        if (belief.bannedResources().contains(key) || belief.blockedWorldSources().contains(key)) {
            return false;
        }
        if (belief.confirmedWorldSources().contains(key) || belief.isBaseSupply(key)) {
            return true;
        }
        return universe.worldTruth().worldSources().containsKey(key);
    }

    private static int findNonConversionProducerStep(List<TransientStep> steps, StackKey target) {
        for (int i = 0; i < steps.size(); i++) {
            TransientStep s = steps.get(i);
            if (!s.internalQuotientConversion() && s.outputs().getOrDefault(target, 0L) > 0L && s.batches() > 0L) {
                return i;
            }
        }
        return -1;
    }

    private static boolean tryTopUpProducerChain(
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        StackKey target,
        long extraAmount,
        Map<StackKey, Long> concreteNet,
        List<TransientStep> steps,
        int depth,
        Set<StackKey> visiting
    ) {
        if (extraAmount <= 0L) {
            return true;
        }
        if (depth > 6 || !visiting.add(target)) {
            return false;
        }
        int pIdx = findNonConversionProducerStep(steps, target);
        if (pIdx < 0) {
            visiting.remove(target);
            return isDirectWorldSourceMember(universe, belief, target);
        }
        TransientStep s = steps.get(pIdx);
        long oldB = s.batches();
        long totalOut = s.outputs().getOrDefault(target, 0L);
        if (totalOut <= 0L || totalOut % oldB != 0L) {
            visiting.remove(target);
            return false;
        }
        long perBatchOut = totalOut / oldB;
        long addB = Math.ceilDiv(extraAmount, perBatchOut);
        // Verify inputs divide cleanly by oldB and can be satisfied cleanly (either surplus, world source, or recursive top-up).
        for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
            if (ie.getValue() % oldB != 0L) {
                visiting.remove(target);
                return false;
            }
            long perIn = ie.getValue() / oldB;
            long needIn = Math.multiplyExact(perIn, addB);
            long haveIn = Math.max(0L, concreteNet.getOrDefault(ie.getKey(), 0L));
            long missIn = needIn - haveIn;
            if (missIn > 0L && !isDirectWorldSourceMember(universe, belief, ie.getKey())) {
                if (!tryTopUpProducerChain(universe, belief, ie.getKey(), missIn, concreteNet, steps, depth + 1, visiting)) {
                    visiting.remove(target);
                    return false;
                }
            }
        }
        // Re-fetch step in case recursive top-up updated another index (pIdx stays valid because list only replaces in-place).
        s = steps.get(pIdx);
        long curB = s.batches();
        long newB = Math.addExact(curB, addB);
        Map<StackKey, Long> newIns = new LinkedHashMap<>(s.inputs().size() * 2);
        for (Map.Entry<StackKey, Long> ie : s.inputs().entrySet()) {
            long perIn = ie.getValue() / curB;
            long delta = Math.multiplyExact(perIn, addB);
            newIns.put(ie.getKey(), Math.addExact(ie.getValue(), delta));
            concreteNet.merge(ie.getKey(), -delta, Math::addExact);
        }
        Map<StackKey, Long> newOuts = new LinkedHashMap<>(s.outputs().size() * 2);
        for (Map.Entry<StackKey, Long> oe : s.outputs().entrySet()) {
            long perOut = oe.getValue() / curB;
            long delta = Math.multiplyExact(perOut, addB);
            newOuts.put(oe.getKey(), Math.addExact(oe.getValue(), delta));
            concreteNet.merge(oe.getKey(), delta, Math::addExact);
        }
        steps.set(
            pIdx,
            new TransientStep(
                s.recipeKey(),
                s.systemId(),
                newB,
                newIns,
                newOuts,
                s.requiredMachine(),
                s.requiredCatalysts(),
                s.internalQuotientConversion()
            )
        );
        visiting.remove(target);
        return true;
    }

    private static void expandSteadyIntraClassConversions(
        QuotientClass qc,
        QuotientGraph graph,
        RecipeUniverse universe,
        Map<StackKey, Double> netBalance,
        List<SteadyStateStep> steadySteps
    ) {
        List<InternalConversion> convs = qc.internalConversions();
        if (convs.isEmpty()) {
            return;
        }
        Map<Integer, List<InternalConversion>> outgoing = new HashMap<>();
        for (InternalConversion ic : convs) {
            outgoing.computeIfAbsent(ic.fromResourceId(), k -> new ArrayList<>(2)).add(ic);
        }
        for (int iter = 0; iter < 32; iter++) {
            int deficitRes = -1;
            int surplusRes = -1;
            for (int r : qc.memberResourceIdsUnsafe()) {
                double bal = netBalance.getOrDefault(universe.resourceOf(r), 0.0);
                if (bal < -1e-7 && deficitRes < 0) {
                    deficitRes = r;
                } else if (bal > 1e-7 && surplusRes < 0) {
                    surplusRes = r;
                }
            }
            if (deficitRes < 0 || surplusRes < 0) {
                break;
            }
            List<InternalConversion> path = shortestConversionPath(surplusRes, deficitRes, outgoing);
            if (path.isEmpty()) {
                break;
            }
            double needEnd = -netBalance.getOrDefault(universe.resourceOf(deficitRes), 0.0);
            double availStart = netBalance.getOrDefault(universe.resourceOf(surplusRes), 0.0);
            double multStart = (double) graph.latticeMultiplierOfResource(surplusRes);
            double multEnd = (double) graph.latticeMultiplierOfResource(deficitRes);
            double startFlow = Math.min(availStart, needEnd * (multEnd / multStart));
            if (startFlow <= 1e-9) {
                break;
            }
            double curFlow = startFlow;
            for (InternalConversion step : path) {
                double batchesPerSec = curFlow / (double) step.fromAmount();
                double inRate = batchesPerSec * (double) step.fromAmount();
                double outRate = batchesPerSec * (double) step.toAmount();
                StackKey fromKey = universe.resourceOf(step.fromResourceId());
                StackKey toKey = universe.resourceOf(step.toResourceId());
                netBalance.merge(fromKey, -inRate, Double::sum);
                netBalance.merge(toKey, outRate, Double::sum);
                UniverseRecipe ur = universe.recipeOf(step.universeRecipeId());
                steadySteps.add(
                    new SteadyStateStep(
                        step.key(),
                        ur.systemId(),
                        batchesPerSec,
                        Map.of(fromKey, inRate),
                        Map.of(toKey, outRate),
                        null,
                        0.0,
                        false
                    )
                );
                curFlow = outRate;
            }
        }
    }

    private static List<InternalConversion> shortestConversionPath(
        int startRes,
        int endRes,
        Map<Integer, List<InternalConversion>> outgoing
    ) {
        ArrayDeque<Integer> q = new ArrayDeque<>();
        Map<Integer, InternalConversion> prevEdge = new HashMap<>();
        Set<Integer> visited = new LinkedHashSet<>();
        visited.add(startRes);
        q.add(startRes);
        while (!q.isEmpty()) {
            int cur = q.poll();
            if (cur == endRes) {
                List<InternalConversion> rev = new ArrayList<>();
                int node = endRes;
                while (node != startRes) {
                    InternalConversion e = prevEdge.get(node);
                    if (e == null) {
                        return List.of();
                    }
                    rev.add(e);
                    node = e.fromResourceId();
                }
                List<InternalConversion> fwd = new ArrayList<>(rev.size());
                for (int i = rev.size() - 1; i >= 0; i--) {
                    fwd.add(rev.get(i));
                }
                return fwd;
            }
            for (InternalConversion e : outgoing.getOrDefault(cur, List.of())) {
                if (visited.add(e.toResourceId())) {
                    prevEdge.put(e.toResourceId(), e);
                    q.add(e.toResourceId());
                }
            }
        }
        return List.of();
    }

    private static void applyBatchEffects(
        QuotientGraph graph,
        SolvedFlowResult flow,
        BranchKey bk,
        long addBatches,
        Map<Integer, Map<Integer, Double>> hubWeights,
        Map<BranchKey, Map<Integer, Integer>> chosenHubMemberByBranchSlot,
        Int2LongOpenHashMap producedLattice,
        Int2LongOpenHashMap needLattice
    ) {
        QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
        for (QuotientOutputSlot out : qr.outputs()) {
            if (!flow.isByproductOutputExcluded(bk.quotientRecipeId(), out.classId())) {
                producedLattice.addTo(out.classId(), Math.multiplyExact(addBatches, out.latticeAmount()));
            }
        }
        for (ContainerReturnSlot ret : qr.containerReturns()) {
            int rCid = graph.classIdOfResource(ret.resourceId());
            if (!flow.isByproductOutputExcluded(bk.quotientRecipeId(), rCid)) {
                long rLat = Math.multiplyExact(ret.amount(), graph.latticeMultiplierOfResource(ret.resourceId()));
                producedLattice.addTo(rCid, Math.multiplyExact(addBatches, rLat));
            }
        }
        Map<Integer, Integer> hubChoices = null;
        List<QuotientInputSlot> inputs = qr.inputs();
        for (int si = 0, iSz = inputs.size(); si < iSz; si++) {
            QuotientInputSlot slot = inputs.get(si);
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.size() == 0) {
                continue;
            }
            int chosenIdx = 0;
            if (hub.size() > 1) {
                Map<Integer, Double> weights = hubWeights.get(hub.hubId());
                if (weights != null && !weights.isEmpty()) {
                    double bestW = -1.0;
                    int[] ms = hub.memberClassIdsUnsafe();
                    for (int k = 0; k < ms.length; k++) {
                        double w = weights.getOrDefault(ms[k], 0.0);
                        if (w > bestW) {
                            bestW = w;
                            chosenIdx = k;
                        }
                    }
                }
                int chosenClass = hub.memberClassIdsUnsafe()[chosenIdx];
                if (hubChoices == null) {
                    hubChoices = chosenHubMemberByBranchSlot.computeIfAbsent(bk, k -> new HashMap<>(4));
                }
                hubChoices.putIfAbsent(slot.hubId(), chosenClass);
                long unitLat = hub.memberUnitAmountsUnsafe()[chosenIdx];
                long needLat = Math.multiplyExact(addBatches, Math.multiplyExact(slot.amount(), unitLat));
                needLattice.addTo(chosenClass, needLat);
            } else {
                int chosenClass = hub.memberClassIdsUnsafe()[0];
                long unitLat = hub.memberUnitAmountsUnsafe()[0];
                long needLat = Math.multiplyExact(addBatches, Math.multiplyExact(slot.amount(), unitLat));
                needLattice.addTo(chosenClass, needLat);
            }
        }
    }

    private static long netEffectiveOutputLatticeOf(QuotientGraph graph, int qRecId, int targetClass) {
        long grossOut = outputLatticeOf(graph, qRecId, targetClass);
        if (grossOut <= 0L) {
            return 0L;
        }
        QuotientRecipe qr = graph.recipeOf(qRecId);
        long selfIn = 0L;
        for (QuotientInputSlot slot : qr.inputs()) {
            QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
            if (hub.isSingleton() && hub.memberClassIdsUnsafe()[0] == targetClass) {
                selfIn += Math.multiplyExact(slot.amount(), hub.memberUnitAmountsUnsafe()[0]);
            }
        }
        return selfIn > 0L && grossOut > selfIn ? grossOut - selfIn : grossOut;
    }

    private static long outputLatticeOf(QuotientGraph graph, int qRecId, int targetClass) {
        QuotientRecipe qr = graph.recipeOf(qRecId);
        long sum = 0L;
        for (QuotientOutputSlot out : qr.outputs()) {
            if (out.classId() == targetClass) {
                sum += out.latticeAmount();
            }
        }
        for (ContainerReturnSlot ret : qr.containerReturns()) {
            if (graph.classIdOfResource(ret.resourceId()) == targetClass) {
                sum += ret.amount() * graph.latticeMultiplierOfResource(ret.resourceId());
            }
        }
        return sum;
    }

    private static List<Integer> topologicalOrderActiveClasses(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        SolvedFlowResult flow,
        IntSet demandClasses
    ) {
        IntOpenHashSet nodes = new IntOpenHashSet(demandClasses);
        Int2ObjectOpenHashMap<IntOpenHashSet> adj = new Int2ObjectOpenHashMap<>(flow.transientBranchBatches().size() * 2 + 16);
        Int2IntOpenHashMap inDeg = new Int2IntOpenHashMap(flow.transientBranchBatches().size() * 2 + 16);
        IntArrayList inClasses = new IntArrayList(8);

        for (BranchKey bk : flow.transientBranchBatches().keySet()) {
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            QuotientBranch br = qr.branches().get(bk.branchIndex());
            inClasses.clear();
            for (QuotientInputSlot slot : qr.inputs()) {
                QuotientPoolHub hub = graph.poolHubOf(slot.hubId());
                for (int mc : hub.memberClassIdsUnsafe()) {
                    if (hub.isSingleton()
                            || flow.transientHubTransfers().containsKey(new HubTransferKey(hub.hubId(), mc))) {
                        inClasses.add(mc);
                        nodes.add(mc);
                    }
                }
            }
            StackKey machKey = resolvePrimaryMachineKey(
                graph,
                universe,
                belief,
                flow.builtFacilityClasses(),
                flow.branchPrimaryFacilityClasses().get(bk),
                br
            );
            if (machKey != null) {
                int mResId = universe.resourceIdOf(machKey);
                if (mResId >= 0) {
                    int mCid = graph.classIdOfResource(mResId);
                    inClasses.add(mCid);
                    nodes.add(mCid);
                }
            }
            List<Integer> catClasses = flow.branchCatalystClasses().get(bk);
            if (catClasses != null) {
                for (int cc : catClasses) {
                    inClasses.add(cc);
                    nodes.add(cc);
                }
            }
            for (QuotientOutputSlot out : qr.outputs()) {
                int oc = out.classId();
                nodes.add(oc);
                for (int i = 0; i < inClasses.size(); i++) {
                    int ic = inClasses.getInt(i);
                    if (ic != oc) {
                        IntOpenHashSet outSet = adj.get(ic);
                        if (outSet == null) {
                            outSet = new IntOpenHashSet(4);
                            adj.put(ic, outSet);
                        }
                        if (outSet.add(oc)) {
                            inDeg.addTo(oc, 1);
                        }
                    }
                }
            }
        }

        IntArrayList q = new IntArrayList(nodes.size());
        int qHead = 0;
        var nIt = nodes.iterator();
        while (nIt.hasNext()) {
            int c = nIt.nextInt();
            if (inDeg.get(c) == 0) {
                q.add(c);
            }
        }
        List<Integer> order = new ArrayList<>(nodes.size());
        IntOpenHashSet placed = new IntOpenHashSet(nodes.size() * 2);
        while (qHead < q.size()) {
            int u = q.getInt(qHead++);
            if (!placed.add(u)) {
                continue;
            }
            order.add(u);
            IntOpenHashSet outs = adj.get(u);
            if (outs != null) {
                var oIt = outs.iterator();
                while (oIt.hasNext()) {
                    int v = oIt.nextInt();
                    int d = inDeg.addTo(v, -1) - 1;
                    if (d <= 0) {
                        q.add(v);
                    }
                }
            }
        }
        // Append any remaining cycle nodes deterministically.
        nIt = nodes.iterator();
        while (nIt.hasNext()) {
            int c = nIt.nextInt();
            if (placed.add(c)) {
                order.add(c);
            }
        }
        return order;
    }

    private static List<BranchKey> orderBranchesForward(
        QuotientGraph graph,
        Set<BranchKey> branches,
        List<Integer> topoOrder
    ) {
        Map<Integer, Integer> pos = new HashMap<>(topoOrder.size() * 2);
        for (int i = 0; i < topoOrder.size(); i++) {
            pos.put(topoOrder.get(i), i);
        }
        List<BranchKey> list = new ArrayList<>(branches);
        list.sort(Comparator.comparingInt(bk -> {
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            int minPos = Integer.MAX_VALUE;
            for (QuotientOutputSlot out : qr.outputs()) {
                minPos = Math.min(minPos, pos.getOrDefault(out.classId(), Integer.MAX_VALUE));
            }
            return minPos;
        }));
        return list;
    }

    /**
     * Resolves the exact LP-chosen quotient class for a raw {@link CandidatePool} input slot.
     * Because {@link QuotientRecipe#inputs()} sorts and deduplicates slots by {@code hubId}, raw slot
     * indices in {@link UniverseRecipe#consumedInputs()} do NOT correspond 1:1 to quotient slot indices;
     * matching by hub membership guarantees concrete materialization always binds the exact class
     * budgeted and produced by the solver (eliminating orphaned surplus &amp; phantom world deficits).
     */
    private static int resolveTargetClassForInputPool(
        QuotientGraph graph,
        QuotientRecipe qr,
        CandidatePool pool,
        Map<Integer, Integer> hubClassChoices
    ) {
        int[] members = pool.memberIdsUnsafe();
        if (members.length == 0) {
            return -1;
        }
        int firstCid = graph.classIdOfResource(members[0]);
        boolean singleClass = true;
        for (int i = 1; i < members.length; i++) {
            if (graph.classIdOfResource(members[i]) != firstCid) {
                singleClass = false;
                break;
            }
        }
        if (singleClass || hubClassChoices.isEmpty()) {
            return firstCid;
        }
        // 1. Exact hub match: find the QuotientInputSlot whose hub has the exact same class set as pool.
        int fallbackChoice = -1;
        for (QuotientInputSlot qSlot : qr.inputs()) {
            Integer chosenCid = hubClassChoices.get(qSlot.hubId());
            if (chosenCid == null || !poolContainsClass(graph, members, chosenCid)) {
                continue;
            }
            if (fallbackChoice < 0) {
                fallbackChoice = chosenCid;
            }
            QuotientPoolHub hub = graph.poolHubOf(qSlot.hubId());
            if (hubCoversPoolExactly(graph, hub, members)) {
                return chosenCid;
            }
        }
        return fallbackChoice >= 0 ? fallbackChoice : firstCid;
    }

    private static boolean poolContainsClass(QuotientGraph graph, int[] poolMembers, int targetCid) {
        for (int resId : poolMembers) {
            if (graph.classIdOfResource(resId) == targetCid) {
                return true;
            }
        }
        return false;
    }

    private static boolean hubCoversPoolExactly(QuotientGraph graph, QuotientPoolHub hub, int[] poolMembers) {
        int[] hubClasses = hub.memberClassIdsUnsafe();
        int matchedHubBits = 0;
        for (int resId : poolMembers) {
            int cid = graph.classIdOfResource(resId);
            boolean found = false;
            for (int hi = 0; hi < hubClasses.length; hi++) {
                if (hubClasses[hi] == cid) {
                    found = true;
                    if (hi < 31) {
                        matchedHubBits |= (1 << hi);
                    }
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        if (hubClasses.length < 31) {
            return Integer.bitCount(matchedHubBits) == hubClasses.length;
        }
        return true;
    }

    private static int chooseConcreteResourceInClass(
        QuotientGraph graph,
        CandidatePool pool,
        int targetClass,
        ProductionBeliefSnapshot belief
    ) {
        int[] members = pool.memberIdsUnsafe();
        if (targetClass < 0) {
            return members[0];
        }
        int best = -1;
        for (int resId : members) {
            if (graph.classIdOfResource(resId) == targetClass) {
                if (belief.ownedStockAmount(graph.universe().resourceOf(resId)) > 0L) {
                    return resId;
                }
                if (best < 0) {
                    best = resId;
                }
            }
        }
        return best >= 0 ? best : members[0];
    }

    private static int chooseConcreteResourceForSlot(
        QuotientGraph graph,
        RecipeUniverse universe,
        CandidatePool pool,
        Map<Integer, Map<Integer, Double>> hubWeights
    ) {
        int[] members = pool.memberIdsUnsafe();
        if (members.length == 1) {
            return members[0];
        }
        // Match against whichever member class received positive LP hub transfer.
        int bestRes = members[0];
        double bestWeight = -1.0;
        for (int resId : members) {
            int cid = graph.classIdOfResource(resId);
            for (Map<Integer, Double> wMap : hubWeights.values()) {
                Double w = wMap.get(cid);
                if (w != null && w > bestWeight) {
                    bestWeight = w;
                    bestRes = resId;
                }
            }
        }
        return bestRes;
    }

    private static ProductionBeliefSnapshot projectBeliefToUniverse(
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief
    ) {
        boolean needsProjection = false;
        for (StackKey key : belief.ownedStock().keySet()) {
            if (universe.resourceIdOf(key) < 0
                    && key.hasExtraComponents()
                    && universe.resourceIdOf(key.toIdentity()) >= 0) {
                needsProjection = true;
                break;
            }
        }
        if (!needsProjection) {
            for (StackKey key : belief.ownedFacilityCounts().keySet()) {
                if (universe.resourceIdOf(key) < 0
                        && key.hasExtraComponents()
                        && universe.resourceIdOf(key.toIdentity()) >= 0) {
                    needsProjection = true;
                    break;
                }
            }
        }
        if (!needsProjection) {
            return belief;
        }
        ProductionBeliefSnapshot.Builder builder = belief.toBuilder();
        for (Map.Entry<StackKey, Long> e : belief.ownedStock().entrySet()) {
            StackKey key = e.getKey();
            long amount = e.getValue();
            if (amount <= 0L) {
                continue;
            }
            if (universe.resourceIdOf(key) < 0 && key.hasExtraComponents()) {
                int idResId = universe.resourceIdOf(key.toIdentity());
                if (idResId >= 0) {
                    builder.addOwnedStock(universe.resourceOf(idResId), amount);
                }
            }
        }
        for (Map.Entry<StackKey, Integer> e : belief.ownedFacilityCounts().entrySet()) {
            StackKey key = e.getKey();
            int count = e.getValue();
            if (count <= 0) {
                continue;
            }
            if (universe.resourceIdOf(key) < 0 && key.hasExtraComponents()) {
                int idResId = universe.resourceIdOf(key.toIdentity());
                if (idResId >= 0) {
                    StackKey identity = universe.resourceOf(idResId);
                    int merged = Math.max(belief.ownedFacilityCount(identity), count);
                    builder.putOwnedFacilityCount(identity, merged);
                }
            }
        }
        return builder.build();
    }

    /**
     * Resolves the concrete workstation for {@code branch}, prioritizing:
     * <ol>
     *     <li>An already owned facility or owned stock item.</li>
     *     <li>The exact facility class chosen and built by {@link UnifiedProductionSolver}
     *         ({@code builtFacilityClasses}), guaranteeing CraftStep &harr; ProvisionMachineStep alignment.</li>
     *     <li>First compatible machine as deterministic fallback.</li>
     * </ol>
     */
    private static @Nullable StackKey resolvePrimaryMachineKey(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        Set<Integer> builtFacilityClasses,
        QuotientBranch branch
    ) {
        return resolvePrimaryMachineKey(graph, universe, belief, builtFacilityClasses, null, branch);
    }

    private static @Nullable StackKey resolvePrimaryMachineKey(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        Set<Integer> builtFacilityClasses,
        @Nullable Integer solverChosenFacilityClass,
        QuotientBranch branch
    ) {
        if (branch.handCraftable() || branch.compatibleMachines().isEmpty()) {
            return null;
        }
        if (solverChosenFacilityClass != null && solverChosenFacilityClass >= 0) {
            StackKey exactKey = universe.resourceOf(
                graph.classOf(solverChosenFacilityClass).canonicalResourceId()
            );
            if (belief.ownsFacility(exactKey)
                    || belief.ownedStockAmount(exactKey) > 0L
                    || builtFacilityClasses.contains(solverChosenFacilityClass)) {
                return exactKey;
            }
        }
        StackKey firstBuilt = null;
        StackKey first = null;
        for (MachineEntry entry : branch.compatibleMachines()) {
            Optional<StackKey> opt = entry.contentKey();
            if (opt.isEmpty()) {
                continue;
            }
            StackKey k = opt.get();
            if (belief.ownsFacility(k) || belief.ownedStockAmount(k) > 0L) {
                return k;
            }
            if (firstBuilt == null && !builtFacilityClasses.isEmpty()) {
                int resId = universe.resourceIdOf(k);
                if (resId >= 0) {
                    int mCid = graph.classIdOfResource(resId);
                    if (builtFacilityClasses.contains(mCid)) {
                        firstBuilt = universe.resourceOf(graph.classOf(mCid).canonicalResourceId());
                    }
                }
            }
            if (first == null) {
                first = k;
            }
        }
        return firstBuilt != null ? firstBuilt : first;
    }

    private static ConservationAudit verifyConservation(
        ProductionQuery query,
        List<TransientStep> transientSteps,
        Map<StackKey, Long> ownedStockUsed,
        Map<StackKey, Long> worldAcquired,
        Map<StackKey, Long> assumedResources,
        Map<StackKey, Long> transientSurplus,
        List<StackKey> newFacilitiesToBuild,
        List<SteadyMachineRequirement> steadyMachines,
        List<SteadyStateStep> steadySteps,
        Map<StackKey, Double> steadyWorldRates,
        Map<StackKey, Double> steadyAssumedRates,
        Map<StackKey, Double> steadyByproductRates
    ) {
        Map<StackKey, Long> transCheck = new LinkedHashMap<>();
        ownedStockUsed.forEach((k, v) -> transCheck.merge(k, v, Math::addExact));
        worldAcquired.forEach((k, v) -> transCheck.merge(k, v, Math::addExact));
        assumedResources.forEach((k, v) -> transCheck.merge(k, v, Math::addExact));
        for (TransientStep s : transientSteps) {
            s.outputs().forEach((k, v) -> transCheck.merge(k, v, Math::addExact));
            s.inputs().forEach((k, v) -> transCheck.merge(k, -v, Math::addExact));
        }
        query.transientDemands().forEach((k, v) -> transCheck.merge(k, -v, Math::addExact));
        for (StackKey fac : newFacilitiesToBuild) {
            transCheck.merge(fac, -1L, Math::addExact);
        }
        if (query.hasTransient() && query.hasSteadyState()) {
            for (SteadyMachineRequirement sm : steadyMachines) {
                if (sm.newMachinesToBuild() > 0) {
                    transCheck.merge(sm.machine(), -(long) sm.newMachinesToBuild(), Math::addExact);
                }
            }
        }
        transientSurplus.forEach((k, v) -> transCheck.merge(k, -v, Math::addExact));

        long maxTransErr = 0L;
        for (long err : transCheck.values()) {
            maxTransErr = Math.max(maxTransErr, Math.abs(err));
        }

        Map<StackKey, Double> steadyCheck = new LinkedHashMap<>();
        steadyWorldRates.forEach((k, v) -> steadyCheck.merge(k, v, Double::sum));
        steadyAssumedRates.forEach((k, v) -> steadyCheck.merge(k, v, Double::sum));
        for (SteadyStateStep s : steadySteps) {
            s.outputRatesPerSecond().forEach((k, v) -> steadyCheck.merge(k, v, Double::sum));
            s.inputRatesPerSecond().forEach((k, v) -> steadyCheck.merge(k, -v, Double::sum));
        }
        query.steadyStateRatesPerSecond().forEach((k, v) -> steadyCheck.merge(k, -v, Double::sum));
        steadyByproductRates.forEach((k, v) -> steadyCheck.merge(k, -v, Double::sum));

        double maxSteadyErr = 0.0;
        for (double err : steadyCheck.values()) {
            maxSteadyErr = Math.max(maxSteadyErr, Math.abs(err));
        }

        return new ConservationAudit(
            maxTransErr == 0L,
            maxTransErr,
            maxSteadyErr <= 1e-5,
            maxSteadyErr,
            transCheck.size(),
            steadyCheck.size()
        );
    }
}
