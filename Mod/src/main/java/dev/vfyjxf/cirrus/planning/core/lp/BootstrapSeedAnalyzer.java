package dev.vfyjxf.cirrus.planning.core.lp;

import dev.vfyjxf.cirrus.planning.core.lang.SafeMath;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Simulates discrete execution on a rationalized SCC cycle template to determine:
 * <ol>
 *   <li>An ordered single-iteration execution sequence ({@link TemplateInvocation}) that minimizes
 *       intra-iteration peak draw (interleaving small multi-batch steps when beneficial).</li>
 *   <li>The exact minimal non-redundant {@code workingSeeds} (preferring already-stocked carriers,
 *       then lowest-cost externally producible carriers).</li>
 *   <li>Exact {@code netDeltaPerIter} and reagent {@code peakDraw} matching
 *       {@code DefaultPlanVerifier}'s 1-iteration sandbox induction contract.</li>
 *   <li>Iteration count under both delivery-includes-seed ({@code retainWorkingSeed = false}) and
 *       retained-seed ({@code retainWorkingSeed = true}) semantics.</li>
 * </ol>
 */
public final class BootstrapSeedAnalyzer {

    private static final int maxInterleavedTemplateSteps = 32;

    private BootstrapSeedAnalyzer() {}

    public record TemplateStepSpec(
        int stepIndex,
        int localRecipe,
        long totalBatches,
        Map<Integer, Long> inputsPerBatch,
        Map<Integer, Long> outputsPerBatch,
        Map<Integer, Long> minCatalystPresence
    ) {}

    public record TemplateInvocation(int stepIndex, long batches) {}

    public record AnalysisResult(
        List<TemplateInvocation> executionOrder,
        Map<Integer, Long> workingSeeds,
        Map<Integer, Long> netDeltaPerIter,
        Map<Integer, Long> peakDraw,
        Map<Integer, Long> extraReagentPeak
    ) {}

    /**
     * Analyzes a rationalized cycle SCC and computes an execution order + minimal working seeds.
     */
    public static AnalysisResult analyze(
        List<TemplateStepSpec> steps,
        long[] availableStock,
        boolean[] externallyProducible,
        double[] externalCostHint
    ) {
        int k = steps.size();
        // Precompute exact aggregate netDelta per iteration across all steps.
        Map<Integer, Long> aggregateDelta = new TreeMap<>();
        long totalStepBatches = 0L;
        for (TemplateStepSpec st : steps) {
            totalStepBatches = SafeMath.addSaturating(totalStepBatches, st.totalBatches());
            for (var e : st.inputsPerBatch().entrySet()) {
                long c = SafeMath.mulSaturating(st.totalBatches(), e.getValue());
                aggregateDelta.merge(e.getKey(), -c, SafeMath::addSaturating);
            }
            for (var e : st.outputsPerBatch().entrySet()) {
                long p = SafeMath.mulSaturating(st.totalBatches(), e.getValue());
                aggregateDelta.merge(e.getKey(), p, SafeMath::addSaturating);
            }
        }

        // Run discrete push simulation starting from empty carrier stock (external reagents pre-funded
        // with their net per-iteration consumption so deadlock-breaking isolates true cycle carriers).
        List<TemplateInvocation> bestOrder = simulateDiscreteOrder(
            steps,
            aggregateDelta,
            availableStock,
            externallyProducible,
            externalCostHint,
            totalStepBatches <= maxInterleavedTemplateSteps,
            -1
        );
        AnalysisResult best = replayExactMetrics(steps, bestOrder);
        double bestSeedScore = scoreSeeds(best.workingSeeds(), availableStock, externallyProducible, externalCostHint);

        // For compact SCCs (k <= 12), probe forcing each stocked / externally-producible step first
        // to guarantee global minimum bootstrap cost across alternative cycle entry points.
        if (k > 1 && k <= 12 && bestSeedScore > 0.0) {
            for (int startIdx = 0; startIdx < k; startIdx++) {
                List<TemplateInvocation> candOrder = simulateDiscreteOrder(
                    steps,
                    aggregateDelta,
                    availableStock,
                    externallyProducible,
                    externalCostHint,
                    totalStepBatches <= maxInterleavedTemplateSteps,
                    startIdx
                );
                AnalysisResult cand = replayExactMetrics(steps, candOrder);
                double candScore = scoreSeeds(cand.workingSeeds(), availableStock, externallyProducible, externalCostHint);
                if (candScore + 1e-9 < bestSeedScore
                        || (Math.abs(candScore - bestSeedScore) <= 1e-9
                                && totalSeedUnits(cand.workingSeeds()) < totalSeedUnits(best.workingSeeds()))) {
                    best = cand;
                    bestSeedScore = candScore;
                }
            }
        }
        return best;
    }

    /**
     * Computes exact loop iterations required to satisfy {@code neededExports} under either
     * delivery-includes-seed ({@code retainWorkingSeed = false}) or retained-seed mode.
     *
     * <p>Returns {@code 0L} when {@code retainWorkingSeed == false} and the bootstrapped/stocked
     * {@code workingSeeds} alone already satisfy all required exports (in which case callers must
     * omit emitting a 0-iteration {@code CycleLoopStep}).
     */
    public static long computeIterations(
        Map<Integer, Long> neededExports,
        Map<Integer, Long> netDeltaPerIter,
        Map<Integer, Long> workingSeeds,
        boolean retainWorkingSeed
    ) {
        long maxIters = 0L;
        for (var e : neededExports.entrySet()) {
            int u = e.getKey();
            long need = e.getValue();
            if (need <= 0L) continue;
            long delta = netDeltaPerIter.getOrDefault(u, 0L);
            if (delta <= 0L) continue;
            long itersForU;
            if (retainWorkingSeed) {
                itersForU = SafeMath.ceilDiv(need, delta);
            } else {
                long seedW = workingSeeds.getOrDefault(u, 0L);
                long rem = Math.max(0L, need - seedW);
                itersForU = rem == 0L ? 0L : SafeMath.ceilDiv(rem, delta);
            }
            if (itersForU > maxIters) {
                maxIters = itersForU;
            }
        }
        return maxIters;
    }

    private static List<TemplateInvocation> simulateDiscreteOrder(
        List<TemplateStepSpec> steps,
        Map<Integer, Long> aggregateDelta,
        long[] availableStock,
        boolean[] externallyProducible,
        double[] externalCostHint,
        boolean allowFineInterleave,
        int forcedFirstStep
    ) {
        int k = steps.size();
        long[] remaining = new long[k];
        for (int i = 0; i < k; i++) {
            remaining[i] = steps.get(i).totalBatches();
        }
        Map<Integer, Long> simStock = new HashMap<>();
        for (var e : aggregateDelta.entrySet()) {
            if (e.getValue() < 0L) {
                simStock.put(e.getKey(), -e.getValue());
            }
        }
        long[] virtualAvailStock = availableStock.clone();
        List<TemplateInvocation> seq = new ArrayList<>(k * 2);

        if (forcedFirstStep >= 0 && forcedFirstStep < k && remaining[forcedFirstStep] > 0L) {
            long fire = allowFineInterleave ? 1L : remaining[forcedFirstStep];
            injectMissingFor(steps.get(forcedFirstStep), fire, simStock, virtualAvailStock);
            applyStep(steps.get(forcedFirstStep), fire, simStock);
            remaining[forcedFirstStep] -= fire;
            appendMerged(seq, forcedFirstStep, fire);
        }

        int safetyGuard = 0;
        int maxRounds = Math.max(64, k * 64);
        while (safetyGuard++ < maxRounds) {
            // 1. Try firing any step whose inputs and catalysts are already satisfied.
            int fireIdx = -1;
            long fireBatches = 0L;
            for (int i = 0; i < k; i++) {
                if (remaining[i] <= 0L) continue;
                long maxFire = maxFireableBatches(steps.get(i), remaining[i], simStock);
                if (maxFire > 0L) {
                    fireIdx = i;
                    fireBatches = allowFineInterleave && seq.size() < maxInterleavedTemplateSteps
                            ? Math.min(1L, maxFire)
                            : maxFire;
                    break;
                }
            }
            if (fireIdx >= 0) {
                applyStep(steps.get(fireIdx), fireBatches, simStock);
                remaining[fireIdx] -= fireBatches;
                appendMerged(seq, fireIdx, fireBatches);
                continue;
            }

            // 2. Check if all steps finished.
            boolean anyLeft = false;
            for (int i = 0; i < k; i++) {
                if (remaining[i] > 0L) {
                    anyLeft = true;
                    break;
                }
            }
            if (!anyLeft) {
                break;
            }

            // 3. Deadlock: choose the blocked step with cheapest bootstrap injection cost.
            int bestIdx = -1;
            int bestTier = Integer.MAX_VALUE;
            double bestCost = Double.POSITIVE_INFINITY;
            long bestMissUnits = Long.MAX_VALUE;

            for (int i = 0; i < k; i++) {
                if (remaining[i] <= 0L) continue;
                TemplateStepSpec st = steps.get(i);
                long batchTry = (allowFineInterleave && seq.size() < maxInterleavedTemplateSteps)
                        ? 1L
                        : remaining[i];
                Map<Integer, Long> miss = computeMissing(st, batchTry, simStock);
                int tier = 0;
                double cost = 0.0;
                long missTotal = 0L;
                for (var me : miss.entrySet()) {
                    int u = me.getKey();
                    long need = me.getValue();
                    missTotal = SafeMath.addSaturating(missTotal, need);
                    long fromStock = u < virtualAvailStock.length ? Math.min(need, virtualAvailStock[u]) : 0L;
                    long external = need - fromStock;
                    if (external > 0L) {
                        if (u < externallyProducible.length && externallyProducible[u]) {
                            tier = Math.max(tier, 1);
                            double unit = (u < externalCostHint.length && Double.isFinite(externalCostHint[u]))
                                    ? externalCostHint[u]
                                    : 100.0;
                            cost += unit * external;
                        } else {
                            tier = 2;
                            cost += 1e9 * external;
                        }
                    }
                }
                if (tier < bestTier
                        || (tier == bestTier && cost + 1e-9 < bestCost)
                        || (tier == bestTier && Math.abs(cost - bestCost) <= 1e-9 && missTotal < bestMissUnits)) {
                    bestTier = tier;
                    bestCost = cost;
                    bestMissUnits = missTotal;
                    bestIdx = i;
                }
            }
            if (bestIdx < 0) {
                break;
            }
            long batchToFire = (allowFineInterleave && seq.size() < maxInterleavedTemplateSteps)
                    ? 1L
                    : remaining[bestIdx];
            injectMissingFor(steps.get(bestIdx), batchToFire, simStock, virtualAvailStock);
            applyStep(steps.get(bestIdx), batchToFire, simStock);
            remaining[bestIdx] -= batchToFire;
            appendMerged(seq, bestIdx, batchToFire);
        }

        // Flush any leftovers safely if maxRounds was hit.
        for (int i = 0; i < k; i++) {
            if (remaining[i] > 0L) {
                appendMerged(seq, i, remaining[i]);
            }
        }
        return List.copyOf(seq);
    }

    /**
     * Exact single-iteration sandbox replay mirroring {@code DefaultPlanVerifier.verifyCycleLoop}.
     */
    public static AnalysisResult replayExactMetrics(
        List<TemplateStepSpec> steps,
        List<TemplateInvocation> sequence
    ) {
        Map<Integer, Long> running = new TreeMap<>();
        Map<Integer, Long> peakDraw = new TreeMap<>();
        Map<Integer, Long> catPresenceAtStart = new TreeMap<>();
        TreeSet<Integer> touched = new TreeSet<>();

        for (TemplateInvocation inv : sequence) {
            TemplateStepSpec st = steps.get(inv.stepIndex());
            long b = inv.batches();

            for (var ce : st.minCatalystPresence().entrySet()) {
                int cu = ce.getKey();
                long minReq = ce.getValue();
                if (minReq <= 0L) continue;
                touched.add(cu);
                long cur = running.getOrDefault(cu, 0L);
                long needAtStart = Math.max(0L, minReq - cur);
                catPresenceAtStart.merge(cu, needAtStart, Math::max);
            }
            for (var ie : st.inputsPerBatch().entrySet()) {
                int iu = ie.getKey();
                long consume = SafeMath.mulSaturating(b, ie.getValue());
                touched.add(iu);
                long after = SafeMath.addSaturating(running.getOrDefault(iu, 0L), -consume);
                running.put(iu, after);
                if (after < 0L) {
                    peakDraw.merge(iu, -after, Math::max);
                }
            }
            for (var oe : st.outputsPerBatch().entrySet()) {
                int ou = oe.getKey();
                long prod = SafeMath.mulSaturating(b, oe.getValue());
                touched.add(ou);
                running.put(ou, SafeMath.addSaturating(running.getOrDefault(ou, 0L), prod));
            }
        }

        Map<Integer, Long> netDelta = new TreeMap<>();
        Map<Integer, Long> workingSeeds = new TreeMap<>();
        Map<Integer, Long> extraReagentPeak = new TreeMap<>();

        for (int u : touched) {
            long d = running.getOrDefault(u, 0L);
            long peak = peakDraw.getOrDefault(u, 0L);
            long catReq = catPresenceAtStart.getOrDefault(u, 0L);
            if (d != 0L || peak > 0L || catReq > 0L) {
                netDelta.put(u, d);
            }
            if (d >= 0L) {
                long seed = Math.max(peak, catReq);
                if (seed > 0L) {
                    workingSeeds.put(u, seed);
                }
            } else {
                long negDelta = -d;
                long reqPeak = Math.max(peak, catReq);
                if (reqPeak > negDelta) {
                    extraReagentPeak.put(u, reqPeak - negDelta);
                }
            }
        }
        return new AnalysisResult(sequence, workingSeeds, netDelta, peakDraw, extraReagentPeak);
    }

    private static long maxFireableBatches(TemplateStepSpec st, long maxWant, Map<Integer, Long> simStock) {
        for (var ce : st.minCatalystPresence().entrySet()) {
            if (simStock.getOrDefault(ce.getKey(), 0L) < ce.getValue()) {
                return 0L;
            }
        }
        long allowed = maxWant;
        for (var ie : st.inputsPerBatch().entrySet()) {
            long per = ie.getValue();
            if (per <= 0L) continue;
            long have = simStock.getOrDefault(ie.getKey(), 0L);
            long can = have / per;
            if (can <= 0L) return 0L;
            if (can < allowed) allowed = can;
        }
        return allowed;
    }

    private static Map<Integer, Long> computeMissing(TemplateStepSpec st, long batches, Map<Integer, Long> simStock) {
        Map<Integer, Long> miss = new TreeMap<>();
        for (var ce : st.minCatalystPresence().entrySet()) {
            long have = simStock.getOrDefault(ce.getKey(), 0L);
            if (have < ce.getValue()) {
                miss.merge(ce.getKey(), ce.getValue() - have, Math::max);
            }
        }
        for (var ie : st.inputsPerBatch().entrySet()) {
            long need = SafeMath.mulSaturating(batches, ie.getValue());
            long have = simStock.getOrDefault(ie.getKey(), 0L);
            if (have < need) {
                miss.merge(ie.getKey(), need - have, Math::max);
            }
        }
        return miss;
    }

    private static void injectMissingFor(
        TemplateStepSpec st,
        long batches,
        Map<Integer, Long> simStock,
        long[] virtualAvailStock
    ) {
        Map<Integer, Long> miss = computeMissing(st, batches, simStock);
        for (var e : miss.entrySet()) {
            int u = e.getKey();
            long add = e.getValue();
            simStock.merge(u, add, SafeMath::addSaturating);
            if (u >= 0 && u < virtualAvailStock.length) {
                virtualAvailStock[u] = Math.max(0L, virtualAvailStock[u] - add);
            }
        }
    }

    private static void applyStep(TemplateStepSpec st, long batches, Map<Integer, Long> simStock) {
        for (var ie : st.inputsPerBatch().entrySet()) {
            long c = SafeMath.mulSaturating(batches, ie.getValue());
            simStock.merge(ie.getKey(), -c, SafeMath::addSaturating);
        }
        for (var oe : st.outputsPerBatch().entrySet()) {
            long p = SafeMath.mulSaturating(batches, oe.getValue());
            simStock.merge(oe.getKey(), p, SafeMath::addSaturating);
        }
    }

    private static void appendMerged(List<TemplateInvocation> seq, int stepIndex, long batches) {
        if (!seq.isEmpty()) {
            TemplateInvocation last = seq.get(seq.size() - 1);
            if (last.stepIndex() == stepIndex) {
                seq.set(seq.size() - 1, new TemplateInvocation(stepIndex, SafeMath.addSaturating(last.batches(), batches)));
                return;
            }
        }
        seq.add(new TemplateInvocation(stepIndex, batches));
    }

    private static double scoreSeeds(
        Map<Integer, Long> seeds,
        long[] availableStock,
        boolean[] externallyProducible,
        double[] externalCostHint
    ) {
        double score = 0.0;
        for (var e : seeds.entrySet()) {
            int u = e.getKey();
            long need = e.getValue();
            long fromStock = u < availableStock.length ? Math.min(need, availableStock[u]) : 0L;
            long ext = need - fromStock;
            if (ext > 0L) {
                if (u < externallyProducible.length && externallyProducible[u]) {
                    double unit = (u < externalCostHint.length && Double.isFinite(externalCostHint[u]))
                            ? externalCostHint[u]
                            : 100.0;
                    score += unit * ext + 1.0;
                } else {
                    score += 1e12 * ext;
                }
            }
        }
        return score;
    }

    private static long totalSeedUnits(Map<Integer, Long> seeds) {
        long sum = 0L;
        for (long v : seeds.values()) {
            sum = SafeMath.addSaturating(sum, v);
        }
        return sum;
    }
}
