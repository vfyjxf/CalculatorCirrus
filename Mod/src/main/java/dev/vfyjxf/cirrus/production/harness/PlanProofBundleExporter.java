package dev.vfyjxf.cirrus.production.harness;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.production.algebra.AnalyzedProductionModel;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.CompiledMappingRecipe;
import dev.vfyjxf.cirrus.production.algebra.CompiledMappingCatalog.MappingEntry;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay;
import dev.vfyjxf.cirrus.production.refinement.PlanPolymorphismOverlay.LiftedStepFamily;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.MaterializedCycleLoop;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.SteadyMachineRequirement;
import dev.vfyjxf.cirrus.production.solver.MaterializedProductionPlan.TransientStep;
import dev.vfyjxf.cirrus.production.solver.ProductionQuery;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.CandidatePool;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ChannelRequirement;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ConsumedInputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ContainerReturnSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.ProducedOutputSlot;
import dev.vfyjxf.cirrus.production.universe.RecipeUniverse.UniverseRecipe;
import dev.vfyjxf.cirrus.production.universe.WorldTruthSnapshot.WorldSourceFact;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Exports a self-contained, solver-independent JSON mass-conservation proof bundle
 * ({@code cirrus_mass_proof_v1}) for an offline {@link MaterializedProductionPlan}.
 *
 * <p>Every raw recipe and candidate pool embedded in the bundle is pulled directly from Layer 0
 * {@link RecipeUniverse} (never from {@code QuotientGraph} or solver internals), allowing an
 * external zero-dependency verifier ({@code scripts/verify_plan_proof.py}) to audit exact integer
 * stoichiometry, strict causal non-negative bag replay, working-capital cycles, polymorphism
 * lifting soundness, and zero-delta mass conservation without trusting any solver code.
 */
public final class PlanProofBundleExporter {

    public static final String schemaVersion = "cirrus_mass_proof_v1";

    private PlanProofBundleExporter() {}

    public static JsonObject buildProofBundle(
        String packId,
        String scenarioId,
        String targetLabel,
        RecipeUniverse universe,
        AnalyzedProductionModel model,
        ProductionQuery query,
        MaterializedProductionPlan plan
    ) {
        Objects.requireNonNull(packId, "packId");
        Objects.requireNonNull(scenarioId, "scenarioId");
        Objects.requireNonNull(targetLabel, "targetLabel");
        Objects.requireNonNull(universe, "universe");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(plan, "plan");

        KeyRegistry keys = new KeyRegistry();
        Map<Integer, UniverseRecipe> usedRecipes = new LinkedHashMap<>();
        Set<Integer> usedPoolIds = new LinkedHashSet<>();

        JsonObject root = new JsonObject();
        root.addProperty("schema", schemaVersion);
        root.addProperty("packId", packId);
        root.addProperty("scenario", scenarioId);
        root.addProperty("target", targetLabel);
        root.addProperty("status", plan.status().name());
        root.addProperty("feasible", plan.isFeasible());

        root.add("targets", encodeAmountMap(query.transientDemands(), keys));
        root.add("initialStock", encodeAmountMap(plan.ownedStockUsed(), keys));
        root.add("worldAcquired", encodeAmountMap(plan.worldResourcesAcquired(), keys));
        root.add("assumedResources", encodeAmountMap(plan.assumedResources(), keys));

        JsonArray newFacs = new JsonArray();
        for (StackKey fac : plan.newFacilitiesToBuild()) {
            newFacs.add(keys.idOf(fac));
        }
        if (query.hasTransient() && query.hasSteadyState()) {
            for (SteadyMachineRequirement sm : plan.steadyMachines()) {
                for (int i = 0; i < sm.newMachinesToBuild(); i++) {
                    newFacs.add(keys.idOf(sm.machine()));
                }
            }
        }
        root.add("newFacilitiesToBuild", newFacs);
        root.add("declaredSurplus", encodeAmountMap(plan.transientSurplus(), keys));

        // Steps & matching raw Layer-0 UniverseRecipes.
        List<TransientStep> tSteps = plan.transientSteps();
        int[] resolvedRecipeIds = new int[tSteps.size()];
        JsonArray stepsArr = new JsonArray();
        for (int i = 0; i < tSteps.size(); i++) {
            TransientStep step = tSteps.get(i);
            UniverseRecipe ur = resolveRawRecipe(universe, step);
            int rid = ur != null ? ur.recipeId() : -1;
            resolvedRecipeIds[i] = rid;
            if (ur != null) {
                recordRawRecipe(ur, usedRecipes, usedPoolIds);
            }
            JsonObject so = new JsonObject();
            so.addProperty("index", i);
            so.addProperty("recipeId", rid);
            so.addProperty("recipeKey", step.recipeKey().shortString());
            so.addProperty("batches", step.batches());
            so.add("inputs", encodeAmountMap(step.inputs(), keys));
            so.add("outputs", encodeAmountMap(step.outputs(), keys));
            stepsArr.add(so);
        }
        root.add("steps", stepsArr);

        // Working-capital cycle loops.
        JsonArray cyclesArr = new JsonArray();
        for (MaterializedCycleLoop loop : plan.cycleLoops()) {
            JsonObject lo = new JsonObject();
            JsonArray idxArr = new JsonArray();
            for (int idx : loop.transientStepIndices()) {
                idxArr.add(idx);
            }
            lo.add("stepIndices", idxArr);
            lo.add("workingSeeds", encodeAmountMap(loop.workingSeedAmounts(), keys));
            cyclesArr.add(lo);
        }
        root.add("cycleLoops", cyclesArr);

        // Post-solve polymorphism lifted families (including every member's raw recipe).
        JsonObject polyObj = encodePolymorphism(
            universe,
            model.mappingCatalog(),
            plan.polymorphismOverlay(),
            resolvedRecipeIds,
            usedRecipes,
            usedPoolIds,
            keys
        );
        root.add("polymorphism", polyObj);

        // World-source audit annotations for external inputs.
        JsonObject worldAudit = new JsonObject();
        recordWorldAudit(universe, plan.worldResourcesAcquired(), keys, worldAudit);
        recordWorldAudit(universe, plan.assumedResources(), keys, worldAudit);
        root.add("worldSourceAudit", worldAudit);

        // Layer-0 raw recipes and candidate pools (strictly scoped to used IDs).
        JsonObject recipesObj = new JsonObject();
        for (UniverseRecipe ur : usedRecipes.values()) {
            recipesObj.add(Integer.toString(ur.recipeId()), encodeRawRecipe(universe, ur, keys));
        }
        root.add("rawRecipes", recipesObj);

        JsonObject poolsObj = new JsonObject();
        for (int poolId : usedPoolIds) {
            CandidatePool pool = universe.poolOf(poolId);
            JsonObject po = new JsonObject();
            pool.tag().ifPresent(tag -> po.addProperty("tag", "#" + tag.location()));
            JsonArray members = new JsonArray();
            for (int resId : pool.memberIdsUnsafe()) {
                members.add(keys.idOf(universe.resourceOf(resId)));
            }
            po.add("members", members);
            poolsObj.add(Integer.toString(poolId), po);
        }
        root.add("pools", poolsObj);

        // Human-readable names for boundary audit output.
        JsonObject displayNames = new JsonObject();
        for (Map.Entry<String, StackKey> e : keys.entries().entrySet()) {
            displayNames.addProperty(e.getKey(), e.getValue().displayId());
        }
        root.add("displayNames", displayNames);

        return root;
    }

    private static JsonObject encodePolymorphism(
        RecipeUniverse universe,
        CompiledMappingCatalog catalog,
        PlanPolymorphismOverlay overlay,
        int[] resolvedRecipeIds,
        Map<Integer, UniverseRecipe> usedRecipes,
        Set<Integer> usedPoolIds,
        KeyRegistry keys
    ) {
        JsonObject polyObj = new JsonObject();
        JsonArray liftedArr = new JsonArray();
        for (LiftedStepFamily fam : overlay.liftedSteps().values()) {
            if (fam.mappingId() < 0 || fam.mappingId() >= catalog.mappingCount()) {
                continue;
            }
            CompiledMappingRecipe mapping = catalog.mappingOf(fam.mappingId());
            int stepIdx = fam.transientStepIndex();
            int witnessRid = (stepIdx >= 0 && stepIdx < resolvedRecipeIds.length) ? resolvedRecipeIds[stepIdx] : -1;

            Set<StackKey> allowedInputs = new LinkedHashSet<>(fam.inputDomain().acceptedMembers());
            Set<StackKey> allowedOutputs = new LinkedHashSet<>(fam.outputDomain().acceptedMembers());

            JsonObject fo = new JsonObject();
            fo.addProperty("stepIndex", stepIdx);
            fo.addProperty("witnessRecipeId", witnessRid);
            fo.addProperty("axisInputAmount", mapping.axisInputAmount());
            fo.addProperty("primaryOutputAmount", mapping.primaryOutputAmount());
            fo.addProperty("mixPolicy", fam.mixPolicy().name());

            JsonArray memberArr = new JsonArray();
            for (MappingEntry entry : mapping.entries()) {
                StackKey outKey = universe.resourceOf(entry.outputResourceId());
                if (!allowedOutputs.contains(outKey)) {
                    continue;
                }
                CandidatePool axisPool = universe.poolOf(entry.axisPoolId());
                UniverseRecipe entryUr = universe.recipeOf(entry.recipeId());
                boolean matchedAny = false;
                for (int inResId : axisPool.memberIdsUnsafe()) {
                    StackKey inKey = universe.resourceOf(inResId);
                    if (!allowedInputs.contains(inKey)) {
                        continue;
                    }
                    JsonObject mo = new JsonObject();
                    mo.addProperty("input", keys.idOf(inKey));
                    mo.addProperty("output", keys.idOf(outKey));
                    mo.addProperty("recipeId", entry.recipeId());
                    mo.addProperty("axisPoolId", entry.axisPoolId());
                    memberArr.add(mo);
                    matchedAny = true;
                }
                if (matchedAny) {
                    recordRawRecipe(entryUr, usedRecipes, usedPoolIds);
                    usedPoolIds.add(entry.axisPoolId());
                }
            }
            fo.add("members", memberArr);
            liftedArr.add(fo);
        }
        polyObj.add("liftedSteps", liftedArr);
        return polyObj;
    }

    private static void recordWorldAudit(
        RecipeUniverse universe,
        Map<StackKey, Long> amounts,
        KeyRegistry keys,
        JsonObject out
    ) {
        for (Map.Entry<StackKey, Long> e : amounts.entrySet()) {
            if (e.getValue() <= 0L) {
                continue;
            }
            String id = keys.idOf(e.getKey());
            WorldSourceFact fact = universe.worldTruth().worldSources().get(e.getKey());
            out.addProperty(id, fact != null ? fact.kind().name() : "unlisted");
        }
    }

    private static void recordRawRecipe(
        UniverseRecipe ur,
        Map<Integer, UniverseRecipe> usedRecipes,
        Set<Integer> usedPoolIds
    ) {
        if (usedRecipes.putIfAbsent(ur.recipeId(), ur) != null) {
            return;
        }
        for (ConsumedInputSlot slot : ur.consumedInputs()) {
            usedPoolIds.add(slot.poolId());
        }
        for (ChannelRequirement req : ur.channelRequirements()) {
            if (req.durabilityCostPerBatch() > 0 && req.maxDurability() > 0) {
                usedPoolIds.add(req.poolId());
            }
        }
    }

    private static JsonObject encodeRawRecipe(RecipeUniverse universe, UniverseRecipe ur, KeyRegistry keys) {
        JsonObject ro = new JsonObject();
        ro.addProperty("key", ur.key().shortString());
        ro.addProperty("system", ur.systemId().toString());
        ro.addProperty("origin", ur.originKind().name());

        JsonArray inArr = new JsonArray();
        for (ConsumedInputSlot slot : ur.consumedInputs()) {
            JsonObject so = new JsonObject();
            so.addProperty("pool", slot.poolId());
            so.addProperty("amount", slot.amount());
            inArr.add(so);
        }
        ro.add("consumedInputs", inArr);

        JsonArray durArr = new JsonArray();
        for (ChannelRequirement req : ur.channelRequirements()) {
            if (req.durabilityCostPerBatch() > 0 && req.maxDurability() > 0) {
                JsonObject dObj = new JsonObject();
                dObj.addProperty("pool", req.poolId());
                dObj.addProperty("costPerBatch", req.durabilityCostPerBatch());
                dObj.addProperty("maxDurability", req.maxDurability());
                durArr.add(dObj);
            }
        }
        ro.add("durabilityTools", durArr);

        JsonArray retArr = new JsonArray();
        for (ContainerReturnSlot ret : ur.containerReturns()) {
            JsonObject co = new JsonObject();
            co.addProperty("item", keys.idOf(universe.resourceOf(ret.resourceId())));
            co.addProperty("amount", ret.amount());
            retArr.add(co);
        }
        ro.add("containerReturns", retArr);

        JsonArray outArr = new JsonArray();
        for (ProducedOutputSlot out : ur.outputs()) {
            JsonObject oo = new JsonObject();
            oo.addProperty("item", keys.idOf(universe.resourceOf(out.resourceId())));
            oo.addProperty("amount", out.amount());
            oo.addProperty("chance", out.chance());
            outArr.add(oo);
        }
        ro.add("outputs", outArr);
        return ro;
    }

    private static @Nullable UniverseRecipe resolveRawRecipe(RecipeUniverse universe, TransientStep step) {
        UniverseRecipe primary = universe.recipeByKey(step.recipeKey());
        if (primary == null) {
            return null;
        }
        if (outputsMatchRaw(universe, primary, step)) {
            return primary;
        }
        for (UniverseRecipe cand : universe.recipes()) {
            if (cand.recipeId() != primary.recipeId()
                    && cand.key().equals(step.recipeKey())
                    && outputsMatchRaw(universe, cand, step)) {
                return cand;
            }
        }
        return primary;
    }

    private static boolean outputsMatchRaw(RecipeUniverse universe, UniverseRecipe ur, TransientStep step) {
        Map<StackKey, Long> expected = new LinkedHashMap<>();
        long batches = step.batches();
        for (ProducedOutputSlot out : ur.outputs()) {
            expected.merge(universe.resourceOf(out.resourceId()), Math.multiplyExact(out.amount(), batches), Math::addExact);
        }
        for (ContainerReturnSlot ret : ur.containerReturns()) {
            expected.merge(universe.resourceOf(ret.resourceId()), Math.multiplyExact(ret.amount(), batches), Math::addExact);
        }
        return expected.equals(step.outputs());
    }

    private static JsonObject encodeAmountMap(Map<StackKey, Long> map, KeyRegistry keys) {
        JsonObject obj = new JsonObject();
        for (Map.Entry<StackKey, Long> e : map.entrySet()) {
            long amount = e.getValue();
            if (amount != 0L) {
                obj.addProperty(keys.idOf(e.getKey()), amount);
            }
        }
        return obj;
    }

    private static final class KeyRegistry {
        private final Map<String, StackKey> byCanonical = new LinkedHashMap<>();

        String idOf(StackKey key) {
            String canonical = key.canonicalKey();
            StackKey prev = byCanonical.putIfAbsent(canonical, key);
            if (prev != null && !prev.equals(key)) {
                throw new IllegalStateException(
                    "StackKey canonicalKey collision: '" + canonical + "' shared by " + prev + " and " + key
                );
            }
            return canonical;
        }

        Map<String, StackKey> entries() {
            return byCanonical;
        }
    }
}
