package dev.vfyjxf.cirrus.planning.core.cost;

import dev.vfyjxf.cirrus.api.planning.cost.CostVector;
import dev.vfyjxf.cirrus.api.planning.cost.CostWeights;
import dev.vfyjxf.cirrus.api.planning.human.HumanGuidanceView;
import dev.vfyjxf.cirrus.api.planning.plan.AcquireStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.CycleLoopStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.ProductionPlan;
import dev.vfyjxf.cirrus.api.planning.plan.ProvisionMachineStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 6D Physical CostVector aggregator:
 * aggregates H_craft, H_trip (deduplicating shared trip episodes), parallel passive wall-clock W,
 * K_mach, M_scarcity, and F_steps without leaking any soft rules into reported physical quantities.
 */
public final class PlanCosts {

    private PlanCosts() {}

    public static CostVector aggregate(List<PlanStep> steps) {
        double hCraft = 0.0;
        double hTrip = 0.0;
        double k = 0.0;
        double s = 0.0;
        double f = 0.0;
        double maxFinishP = 0.0;

        Map<String, Double> finishP = new HashMap<>(steps.size() * 2);
        Set<MachineEntry> distinctMachines = new HashSet<>();
        Set<String> seenTripEpisodes = new HashSet<>();

        for (PlanStep step : steps) {
            CostVector sc = step.stepCost();
            hCraft += sc.humanActiveSeconds();
            double tripAdd = sc.tripActiveSeconds();
            if (step instanceof AcquireStep as && !as.tripEpisodeId().isEmpty() && as.fixedTripHumanSeconds() > 0.0) {
                if (!seenTripEpisodes.add(as.tripEpisodeId())) {
                    tripAdd = Math.max(0.0, tripAdd - as.fixedTripHumanSeconds());
                }
            }
            hTrip += tripAdd;
            k += sc.machineSetupCapital();
            s += sc.materialScarcity();
            f += sc.cognitiveFriction();

            double depMax = 0.0;
            for (String depId : step.dependsOnStepIds()) {
                Double depFinish = finishP.get(depId);
                if (depFinish != null && depFinish > depMax) {
                    depMax = depFinish;
                }
            }
            double myFinish = depMax + sc.passiveWaitSeconds();
            finishP.put(step.stepId(), myFinish);
            if (myFinish > maxFinishP) {
                maxFinishP = myFinish;
            }

            collectMachines(step, distinctMachines);
        }

        f += 0.5 * distinctMachines.size();
        return new CostVector(hCraft, hTrip, maxFinishP, k, s, f);
    }

    /**
     * Guidance-adjusted scalar cost used strictly for ranking/tie-breaking without mutating
     * the physical 6D {@link CostVector}.
     */
    public static double guidedScalar(ProductionPlan plan, CostWeights weights, HumanGuidanceView guidance) {
        double base = weights.scalarize(plan.totalCost());
        if (guidance == null || guidance.allRules().isEmpty()) {
            return base;
        }
        double adj = 0.0;
        for (PlanStep step : plan.steps()) {
            if (step instanceof CraftStep cs) {
                if (guidance.isRecipePinned(cs.recipeKey())) {
                    adj -= Math.max(1000.0, weights.scalarize(cs.stepCost()) * 10.0);
                }
                double m = guidance.softCostMultiplier(cs.recipeKey(), cs.chosenMachine());
                if (m != 1.0) {
                    adj += Math.max(5.0, weights.scalarize(cs.stepCost())) * (m - 1.0);
                }
            } else if (step instanceof AcquireStep ac) {
                double m = guidance.resourceSoftMultiplier(ac.resource());
                if (m != 1.0) {
                    adj += Math.max(2.0, weights.scalarize(ac.stepCost())) * (m - 1.0);
                }
            } else if (step instanceof CycleLoopStep cl) {
                for (CraftStep inner : cl.singleIterationTemplate()) {
                    if (guidance.isRecipePinned(inner.recipeKey())) {
                        adj -= Math.max(1000.0, weights.scalarize(inner.stepCost()) * cl.iterations() * 10.0);
                    }
                    double m = guidance.softCostMultiplier(inner.recipeKey(), inner.chosenMachine());
                    if (m != 1.0) {
                        adj += Math.max(5.0, weights.scalarize(inner.stepCost())) * cl.iterations() * (m - 1.0);
                    }
                }
            }
        }
        return Math.max(0.0, base + adj);
    }

    private static void collectMachines(PlanStep step, Set<MachineEntry> machines) {
        switch (step) {
            case CraftStep cs -> cs.chosenMachine().ifPresent(machines::add);
            case ProvisionMachineStep pm -> machines.add(pm.machine());
            case SetupLineStep sl -> machines.add(sl.primaryMachine());
            case CycleLoopStep loop -> {
                for (CraftStep inner : loop.singleIterationTemplate()) {
                    inner.chosenMachine().ifPresent(machines::add);
                }
            }
            default -> {}
        }
    }
}
