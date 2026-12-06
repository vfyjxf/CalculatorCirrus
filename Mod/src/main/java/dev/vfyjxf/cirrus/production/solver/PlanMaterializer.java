package dev.vfyjxf.cirrus.production.solver;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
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
import java.util.Comparator;
import java.util.HashMap;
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
 * <p>Guarantees that every concrete {@link ComponentStackKey} in a materialized transient plan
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

        // 1. Materialize steady-state layer first so coupled mode knows exact integer machine ceilings!
        List<SteadyStateStep> steadySteps = new ArrayList<>();
        Map<ComponentStackKey, Double> steadyWorldRates = new LinkedHashMap<>();
        Map<ComponentStackKey, Double> steadyAssumedRates = new LinkedHashMap<>();
        Map<ComponentStackKey, Double> steadyByproductRates = new LinkedHashMap<>();
        List<SteadyMachineRequirement> steadyMachines = new ArrayList<>();
        Map<Integer, Integer> coupledExtraMachineDemands = new LinkedHashMap<>();

        if (query.hasSteadyState()) {
            materializeSteadyLayer(
                graph,
                universe,
                belief,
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
        Map<ComponentStackKey, Long> ownedStockUsed = new LinkedHashMap<>();
        Map<ComponentStackKey, Long> worldAcquired = new LinkedHashMap<>();
        Map<ComponentStackKey, Long> assumedResources = new LinkedHashMap<>();
        Map<ComponentStackKey, Long> transientSurplus = new LinkedHashMap<>();
        List<ComponentStackKey> newFacilitiesToBuild = new ArrayList<>();
        List<MaterializedCycleLoop> cycleLoops = new ArrayList<>();

        if (query.hasTransient()) {
            materializeTransientLayer(
                graph,
                universe,
                belief,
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
        Map<ComponentStackKey, Double> steadyWorldRates,
        Map<ComponentStackKey, Double> steadyAssumedRates,
        Map<ComponentStackKey, Double> steadyByproductRates,
        List<SteadyMachineRequirement> steadyMachines,
        Map<Integer, Integer> coupledExtraMachineDemands
    ) {
        // Compute hub member weights from steadyHubTransferRates.
        Map<Integer, Map<Integer, Double>> hubWeights = new HashMap<>();
        for (Map.Entry<HubTransferKey, Double> e : flow.steadyHubTransferRates().entrySet()) {
            hubWeights.computeIfAbsent(e.getKey().hubId(), k -> new LinkedHashMap<>())
                    .merge(e.getKey().memberClassId(), e.getValue(), Double::sum);
        }

        Map<ComponentStackKey, Double> netBalance = new LinkedHashMap<>();
        for (Map.Entry<ComponentStackKey, Double> d : query.steadyStateRatesPerSecond().entrySet()) {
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

            Map<ComponentStackKey, Double> inRates = new LinkedHashMap<>();
            Map<ComponentStackKey, Double> outRates = new LinkedHashMap<>();

            for (ConsumedInputSlot slot : ur.consumedInputs()) {
                CandidatePool pool = universe.poolOf(slot.poolId());
                if (pool.isEmpty()) {
                    continue;
                }
                int chosenRes = chooseConcreteResourceForSlot(graph, universe, pool, hubWeights);
                ComponentStackKey key = universe.resourceOf(chosenRes);
                double amt = (double) slot.amount() * rate;
                inRates.merge(key, amt, Double::sum);
                netBalance.merge(key, -amt, Double::sum);
            }
            for (ProducedOutputSlot out : ur.outputs()) {
                ComponentStackKey key = universe.resourceOf(out.resourceId());
                double amt = (double) out.amount() * rate;
                outRates.merge(key, amt, Double::sum);
                netBalance.merge(key, amt, Double::sum);
            }
            for (ContainerReturnSlot ret : ur.containerReturns()) {
                ComponentStackKey key = universe.resourceOf(ret.resourceId());
                double amt = (double) ret.amount() * rate;
                outRates.merge(key, amt, Double::sum);
                netBalance.merge(key, amt, Double::sum);
            }

            ComponentStackKey reqMachine = resolvePrimaryMachineKey(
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
        Map<Integer, List<ComponentStackKey>> touchedByClass = new LinkedHashMap<>();
        for (ComponentStackKey key : netBalance.keySet()) {
            int resId = universe.resourceIdOf(key);
            if (resId >= 0) {
                touchedByClass.computeIfAbsent(graph.classIdOfResource(resId), k -> new ArrayList<>(2)).add(key);
            }
        }
        for (Map.Entry<Integer, List<ComponentStackKey>> ce : touchedByClass.entrySet()) {
            int cid = ce.getKey();
            QuotientClass qc = graph.classOf(cid);
            if (qc.memberCount() <= 1 || ce.getValue().size() <= 1) {
                continue;
            }
            expandSteadyIntraClassConversions(qc, graph, universe, netBalance, steadySteps);
        }

        // Assign positive deficits to steadyWorldRates / steadyAssumedRates and positive excesses to byproducts.
        for (Map.Entry<ComponentStackKey, Double> e : netBalance.entrySet()) {
            ComponentStackKey key = e.getKey();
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
            ComponentStackKey mKey = universe.resourceOf(graph.classOf(mCid).canonicalResourceId());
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
        Map<ComponentStackKey, Long> ownedStockUsed,
        Map<ComponentStackKey, Long> worldAcquired,
        Map<ComponentStackKey, Long> assumedResources,
        Map<ComponentStackKey, Long> transientSurplus,
        List<ComponentStackKey> newFacilitiesToBuild,
        List<MaterializedCycleLoop> cycleLoops
    ) {
        // 1. Collect total quotient-class lattice demands (query + unowned transient facilities + coupled machines).
        Int2LongOpenHashMap needLattice = new Int2LongOpenHashMap();
        IntOpenHashSet directQueryClasses = new IntOpenHashSet(query.transientDemands().size() * 2 + 2);
        for (Map.Entry<ComponentStackKey, Long> e : query.transientDemands().entrySet()) {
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
        Int2LongOpenHashMap ampSeedMinByClass = new Int2LongOpenHashMap();
        Set<BranchKey> allCycleBranches = new LinkedHashSet<>();
        for (WorkingCapitalCycle wc : flow.workingCapitalCycles()) {
            allCycleBranches.addAll(wc.orderedBranches());
            for (Map.Entry<Integer, Long> se : wc.seedLatticeByClass().entrySet()) {
                int sc = se.getKey();
                long seedLat = se.getValue();
                if (seedLat <= 0L) {
                    continue;
                }
                if (wc.amplifyingClasses().contains(sc)) {
                    ampSeedMinByClass.merge(sc, seedLat, Math::max);
                } else if (!directQueryClasses.contains(sc)) {
                    needLattice.addTo(sc, seedLat);
                }
            }
        }

        // Identify facility classes genuinely referenced by at least one material active transient branch
        // (either as primary machine or reusable catalyst) so unused facilities never float as sinks.
        IntOpenHashSet usedTransientFacClasses = new IntOpenHashSet(flow.builtFacilityClasses().size() + 4);
        for (Map.Entry<BranchKey, Integer> e : flow.branchPrimaryFacilityClasses().entrySet()) {
            if (flow.transientBranchBatches().getOrDefault(e.getKey(), 0.0) > 1e-6 && e.getValue() >= 0) {
                usedTransientFacClasses.add(e.getValue().intValue());
            }
        }
        for (Map.Entry<BranchKey, List<Integer>> e : flow.branchCatalystClasses().entrySet()) {
            if (flow.transientBranchBatches().getOrDefault(e.getKey(), 0.0) > 1e-6) {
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
            ComponentStackKey fKey = universe.resourceOf(graph.classOf(facClass).canonicalResourceId());
            if (belief.ownedFacilityCount(fKey) > 0 || belief.ownedStockAmount(fKey) > 0L) {
                continue;
            }
            newFacilitiesToBuild.add(fKey);
            long mult = graph.classOf(facClass).memberLatticeMultipliersUnsafe()[0];
            needLattice.addTo(facClass, mult);
        }
        for (Map.Entry<Integer, Integer> e : coupledExtraMachineDemands.entrySet()) {
            int facClass = e.getKey();
            long mult = graph.classOf(facClass).memberLatticeMultipliersUnsafe()[0];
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
                activeProducersByClass.computeIfAbsent(out.classId(), k -> new ArrayList<>(2)).add(bk);
            }
        }
        // Only register container-return recipes as fallback producers for a class when no primary
        // producer is active, so crafting e.g. 1 bootstrap bucket uses its real recipe rather than a
        // recipe that merely returns an empty bucket as crafting remainder!
        for (BranchKey bk : flow.transientBranchBatches().keySet()) {
            QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
            for (ContainerReturnSlot ret : qr.containerReturns()) {
                int rCid = graph.classIdOfResource(ret.resourceId());
                if (!activeProducersByClass.containsKey(rCid)) {
                    activeProducersByClass.computeIfAbsent(rCid, k -> new ArrayList<>(2)).add(bk);
                }
            }
        }

        // Remaining owned stock in lattice units per class.
        Int2LongOpenHashMap remainingStockLattice = new Int2LongOpenHashMap();
        for (Map.Entry<ComponentStackKey, Long> e : belief.ownedStock().entrySet()) {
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

        // Bottom-up exact integer rounding (up to 16 sweeps for deep machine-bootstrap & feedback chains;
        // terminates immediately on !anyChange so DAGs finish in 1-2 sweeps without prematurely dumping
        // craftable targets or intermediates into world/assumed deficits).
        final int maxRoundingSweeps = 16;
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
                    1.0, (double) graph.classOf(cid).memberLatticeMultipliersUnsafe()[0]
                            * graph.classOf(cid).unitDivisor()
                );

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
                        intBatches.merge(bk, addBatches, Math::addExact);
                        applyBatchEffects(
                            graph,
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
        Map<ComponentStackKey, Long> concreteNet = new LinkedHashMap<>();
        for (Map.Entry<ComponentStackKey, Long> d : query.transientDemands().entrySet()) {
            concreteNet.merge(d.getKey(), -d.getValue(), Math::addExact);
        }
        for (ComponentStackKey fac : newFacilitiesToBuild) {
            concreteNet.merge(fac, -1L, Math::addExact);
        }
        for (Map.Entry<Integer, Integer> e : coupledExtraMachineDemands.entrySet()) {
            ComponentStackKey fKey = universe.resourceOf(graph.classOf(e.getKey()).canonicalResourceId());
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

            Map<ComponentStackKey, Long> inMap = new LinkedHashMap<>();
            Map<ComponentStackKey, Long> outMap = new LinkedHashMap<>();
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
                ComponentStackKey key = universe.resourceOf(chosenRes);
                long amt = Math.multiplyExact(slot.amount(), batches);
                inMap.merge(key, amt, Math::addExact);
                concreteNet.merge(key, -amt, Math::addExact);
            }
            for (ProducedOutputSlot out : ur.outputs()) {
                ComponentStackKey key = universe.resourceOf(out.resourceId());
                long amt = Math.multiplyExact(out.amount(), batches);
                outMap.merge(key, amt, Math::addExact);
                concreteNet.merge(key, amt, Math::addExact);
            }
            for (ContainerReturnSlot ret : ur.containerReturns()) {
                ComponentStackKey key = universe.resourceOf(ret.resourceId());
                long amt = Math.multiplyExact(ret.amount(), batches);
                outMap.merge(key, amt, Math::addExact);
                concreteNet.merge(key, amt, Math::addExact);
            }

            ComponentStackKey reqMach = resolvePrimaryMachineKey(
                graph,
                universe,
                belief,
                flow.builtFacilityClasses(),
                flow.branchPrimaryFacilityClasses().get(bk),
                br
            );
            List<Integer> catClasses = flow.branchCatalystClasses().get(bk);
            List<ComponentStackKey> reqCats;
            if (catClasses == null || catClasses.isEmpty()) {
                reqCats = List.of();
            } else {
                reqCats = new ArrayList<>(catClasses.size());
                for (int cc : catClasses) {
                    reqCats.add(universe.resourceOf(graph.classOf(cc).canonicalResourceId()));
                }
            }
            stepIdxByBranch.put(bk, transientSteps.size());
            transientSteps.add(
                new TransientStep(br.key(), br.systemId(), batches, inMap, outMap, reqMach, reqCats, false)
            );
        }

        // Preserve concrete materialized working-capital cycle loops (in Petri-Net causal firing order).
        for (WorkingCapitalCycle wc : flow.workingCapitalCycles()) {
            List<Integer> stepIndices = new ArrayList<>(wc.orderedBranches().size());
            boolean complete = !wc.orderedBranches().isEmpty();
            for (BranchKey bk : wc.orderedBranches()) {
                Integer idx = stepIdxByBranch.get(bk);
                if (idx == null) {
                    complete = false;
                    break;
                }
                stepIndices.add(idx);
            }
            if (!complete) {
                continue;
            }
            Map<ComponentStackKey, Long> concreteSeeds = new LinkedHashMap<>(wc.seedLatticeByClass().size() * 2);
            for (Map.Entry<Integer, Long> se : wc.seedLatticeByClass().entrySet()) {
                int sc = se.getKey();
                long seedLat = se.getValue();
                if (seedLat <= 0L) {
                    continue;
                }
                int chosenResId = -1;
                for (int sIdx : stepIndices) {
                    for (ComponentStackKey inKey : transientSteps.get(sIdx).inputs().keySet()) {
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
        for (ComponentStackKey key : concreteNet.keySet()) {
            int resId = universe.resourceIdOf(key);
            if (resId >= 0) {
                touchedResourcesByClass.computeIfAbsent(graph.classIdOfResource(resId), k -> new LinkedHashSet<>())
                        .add(resId);
            }
        }
        // Also include owned stock items belonging to any touched class (so e.g. iron_block stock can satisfy iron_ingot!).
        for (Map.Entry<ComponentStackKey, Long> st : belief.ownedStock().entrySet()) {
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
                ComponentStackKey key = universe.resourceOf(resId);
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
                    ComponentStackKey key = universe.resourceOf(resId);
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
                        ComponentStackKey key = universe.resourceOf(resId);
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
                // Expand exact intra-class hand-craftable conversions (unpack blocks -> ingots -> nuggets, pack upward).
                expandTransientIntraClassConversions(qc, graph, universe, concreteNet, transientSteps);
            }
        }

        // 4. Prune any newFacilitiesToBuild that ended up unused by all emitted TransientSteps
        //    (e.g. when a tiny fractional LP branch rounded to 0 batches), shifting its 1 unit into
        //    transientSurplus so exact integer conservation (maxTransientError == 0) is preserved
        //    with ZERO floating ProvisionMachineStep sinks!
        if (!newFacilitiesToBuild.isEmpty()) {
            Set<ComponentStackKey> usedInEmittedSteps = new LinkedHashSet<>(transientSteps.size());
            for (TransientStep ts : transientSteps) {
                if (ts.requiredMachine() != null) {
                    usedInEmittedSteps.add(ts.requiredMachine());
                }
                usedInEmittedSteps.addAll(ts.requiredCatalysts());
            }
            newFacilitiesToBuild.removeIf(fac -> {
                if (usedInEmittedSteps.contains(fac)) {
                    return false;
                }
                concreteNet.merge(fac, 1L, Math::addExact);
                return true;
            });
        }

        // 5. Final concrete settlement: any remaining negative balance is world-acquired (or assumed);
        // any remaining positive balance is exact integer surplus!
        for (Map.Entry<ComponentStackKey, Long> e : concreteNet.entrySet()) {
            ComponentStackKey key = e.getKey();
            long bal = e.getValue();
            if (bal < 0L) {
                int resId = universe.resourceIdOf(key);
                int cid = resId >= 0 ? graph.classIdOfResource(resId) : -1;
                if (cid >= 0 && flow.transientAssumed().containsKey(cid) && !flow.transientWorldAcquired().containsKey(cid)) {
                    assumedResources.merge(key, -bal, Math::addExact);
                } else {
                    worldAcquired.merge(key, -bal, Math::addExact);
                }
            } else if (bal > 0L) {
                transientSurplus.merge(key, bal, Math::addExact);
            }
        }
    }

    /**
     * Converts surplus members to deficit members within a multi-member hand-craftable quotient class
     * using exact {@link InternalConversion} edges (e.g. unpacking blocks -> ingots, packing nuggets -> ingots).
     */
    private static void expandTransientIntraClassConversions(
        QuotientClass qc,
        QuotientGraph graph,
        RecipeUniverse universe,
        Map<ComponentStackKey, Long> concreteNet,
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
        for (int iter = 0; iter < 16; iter++) {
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
            if (deficitRes < 0 || surplusRes < 0) {
                break;
            }
            List<InternalConversion> path = shortestConversionPath(surplusRes, deficitRes, outgoing);
            if (path.isEmpty()) {
                break;
            }
            // Execute path one step at a time, only converting as much as needed to satisfy deficitRes.
            long neededAtEnd = -concreteNet.getOrDefault(universe.resourceOf(deficitRes), 0L);
            long availAtStart = concreteNet.getOrDefault(universe.resourceOf(surplusRes), 0L);
            long multStart = graph.latticeMultiplierOfResource(surplusRes);
            long multEnd = graph.latticeMultiplierOfResource(deficitRes);
            long neededLattice = Math.multiplyExact(neededAtEnd, multEnd);
            long maxStartToUse = Math.min(availAtStart, Math.ceilDiv(neededLattice, multStart));
            if (maxStartToUse <= 0L) {
                break;
            }
            long curFlow = maxStartToUse;
            boolean moved = false;
            for (InternalConversion step : path) {
                long toMult = graph.latticeMultiplierOfResource(step.toResourceId());
                long stepOutNeeded = Math.ceilDiv(neededLattice, toMult);
                long batchesByNeed = Math.ceilDiv(stepOutNeeded, step.toAmount());
                long batchesByAvail = curFlow / step.fromAmount();
                long batches = Math.min(batchesByAvail, batchesByNeed);
                if (batches <= 0L) {
                    break;
                }
                ComponentStackKey fromKey = universe.resourceOf(step.fromResourceId());
                ComponentStackKey toKey = universe.resourceOf(step.toResourceId());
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
            if (!moved) {
                break;
            }
        }
    }

    private static void expandSteadyIntraClassConversions(
        QuotientClass qc,
        QuotientGraph graph,
        RecipeUniverse universe,
        Map<ComponentStackKey, Double> netBalance,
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
        for (int iter = 0; iter < 16; iter++) {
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
                ComponentStackKey fromKey = universe.resourceOf(step.fromResourceId());
                ComponentStackKey toKey = universe.resourceOf(step.toResourceId());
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
        BranchKey bk,
        long addBatches,
        Map<Integer, Map<Integer, Double>> hubWeights,
        Map<BranchKey, Map<Integer, Integer>> chosenHubMemberByBranchSlot,
        Int2LongOpenHashMap producedLattice,
        Int2LongOpenHashMap needLattice
    ) {
        QuotientRecipe qr = graph.recipeOf(bk.quotientRecipeId());
        for (QuotientOutputSlot out : qr.outputs()) {
            producedLattice.addTo(out.classId(), Math.multiplyExact(addBatches, out.latticeAmount()));
        }
        for (ContainerReturnSlot ret : qr.containerReturns()) {
            int rCid = graph.classIdOfResource(ret.resourceId());
            long rLat = Math.multiplyExact(ret.amount(), graph.latticeMultiplierOfResource(ret.resourceId()));
            producedLattice.addTo(rCid, Math.multiplyExact(addBatches, rLat));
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
            ComponentStackKey machKey = resolvePrimaryMachineKey(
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

    /**
     * Resolves the concrete workstation for {@code branch}, prioritizing:
     * <ol>
     *     <li>An already owned facility or owned stock item.</li>
     *     <li>The exact facility class chosen and built by {@link UnifiedProductionSolver}
     *         ({@code builtFacilityClasses}), guaranteeing CraftStep &harr; ProvisionMachineStep alignment.</li>
     *     <li>First compatible machine as deterministic fallback.</li>
     * </ol>
     */
    private static @Nullable ComponentStackKey resolvePrimaryMachineKey(
        QuotientGraph graph,
        RecipeUniverse universe,
        ProductionBeliefSnapshot belief,
        Set<Integer> builtFacilityClasses,
        QuotientBranch branch
    ) {
        return resolvePrimaryMachineKey(graph, universe, belief, builtFacilityClasses, null, branch);
    }

    private static @Nullable ComponentStackKey resolvePrimaryMachineKey(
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
            ComponentStackKey exactKey = universe.resourceOf(
                graph.classOf(solverChosenFacilityClass).canonicalResourceId()
            );
            if (belief.ownsFacility(exactKey)
                    || belief.ownedStockAmount(exactKey) > 0L
                    || builtFacilityClasses.contains(solverChosenFacilityClass)) {
                return exactKey;
            }
        }
        ComponentStackKey firstBuilt = null;
        ComponentStackKey first = null;
        for (MachineEntry entry : branch.compatibleMachines()) {
            Optional<ComponentStackKey> opt = entry.contentKey();
            if (opt.isEmpty()) {
                continue;
            }
            ComponentStackKey k = opt.get();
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
        Map<ComponentStackKey, Long> ownedStockUsed,
        Map<ComponentStackKey, Long> worldAcquired,
        Map<ComponentStackKey, Long> assumedResources,
        Map<ComponentStackKey, Long> transientSurplus,
        List<ComponentStackKey> newFacilitiesToBuild,
        List<SteadyMachineRequirement> steadyMachines,
        List<SteadyStateStep> steadySteps,
        Map<ComponentStackKey, Double> steadyWorldRates,
        Map<ComponentStackKey, Double> steadyAssumedRates,
        Map<ComponentStackKey, Double> steadyByproductRates
    ) {
        Map<ComponentStackKey, Long> transCheck = new LinkedHashMap<>();
        ownedStockUsed.forEach((k, v) -> transCheck.merge(k, v, Math::addExact));
        worldAcquired.forEach((k, v) -> transCheck.merge(k, v, Math::addExact));
        assumedResources.forEach((k, v) -> transCheck.merge(k, v, Math::addExact));
        for (TransientStep s : transientSteps) {
            s.outputs().forEach((k, v) -> transCheck.merge(k, v, Math::addExact));
            s.inputs().forEach((k, v) -> transCheck.merge(k, -v, Math::addExact));
        }
        query.transientDemands().forEach((k, v) -> transCheck.merge(k, -v, Math::addExact));
        for (ComponentStackKey fac : newFacilitiesToBuild) {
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

        Map<ComponentStackKey, Double> steadyCheck = new LinkedHashMap<>();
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
