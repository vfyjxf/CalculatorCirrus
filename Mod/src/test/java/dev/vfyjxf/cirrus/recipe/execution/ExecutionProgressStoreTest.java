package dev.vfyjxf.cirrus.recipe.execution;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.execution.ExecutionCapability;
import dev.vfyjxf.cirrus.api.recipe.execution.ExecutionSession;
import dev.vfyjxf.cirrus.api.recipe.execution.ExecutionSideRequirement;
import dev.vfyjxf.cirrus.api.recipe.execution.InteractionExecutionPlan;
import dev.vfyjxf.cirrus.api.recipe.execution.InteractionStep;
import dev.vfyjxf.cirrus.api.recipe.execution.view.ExecutionFlowNode;
import dev.vfyjxf.cirrus.api.recipe.system.RecipeSystem;
import dev.vfyjxf.cirrus.recipe.execution.driver.slot.SlotExecutionDriver;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.eclipse.collections.api.RichIterable;
import org.eclipse.collections.api.factory.Lists;
import org.eclipse.collections.api.list.MutableList;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionProgressStoreTest {

    private static final Namespace invInteractionId = Namespace.of("cirrus", "player_inventory");
    private static final Namespace tableInteractionId = Namespace.of("cirrus", "crafting_table");
    private static final TestRecipeSystem system = new TestRecipeSystem();
    private static final RecipeEntry<?> planks = RecipeEntry.of(system, new TestRecipe("minecraft:oak_planks"));
    private static final RecipeEntry<?> stick = RecipeEntry.of(system, new TestRecipe("minecraft:stick"));
    private static final RecipeEntry<?> table = RecipeEntry.of(system, new TestRecipe("minecraft:crafting_table"));
    private static final RecipeEntry<?> campfire = RecipeEntry.of(system, new TestRecipe("minecraft:campfire"));

    @AfterEach
    void cleanup() {
        ExecutionHistoryStore.clearAll();
        ExecutionQueueStore.clearAll();
        ExecutionCheckpointStore.clearAll();
        ExecutionProgressStore.clearAll();
        ExecutionTargetRecipeState.clear();
    }

    @Test
    void progressSurvives2x2To3x3ConditioningWithoutUiAndNeverDoubleCounts() {
        ExecutionTargetRecipeState.Selection selection = ExecutionTargetRecipeState.set(campfire, 1);

        // 2x2 Inventory plan: Planks x2, Stick x1, Crafting Table x1, Campfire x1 (16 steps)
        ExecutionSession invSession = ExecutionProgressStore.applyAndBind(
            selection,
            startSession(
                campfire,
                invInteractionId,
                List.of(
                    new StageSpec(planks, 2),
                    new StageSpec(stick, 1),
                    new StageSpec(table, 1),
                    new StageSpec(campfire, 1)
                )
            )
        );
        assertEquals(0, invSession.nextStepIndex());

        // Execute Stages 0, 1, 2 (12 steps) purely through SlotExecutionDriver — zero UI involved.
        SlotExecutionDriver invDriver = new SlotExecutionDriver(
            invInteractionId,
            SlotExecutionDriver.automaticInteraction(invInteractionId),
            (ExecutionRuntime) null
        );
        invDriver.initialize(invSession);
        invDriver.advanceSteps(12);
        assertEquals(12, invDriver.session().nextStepIndex());

        // Ledger must record Planks x2, Stick x1, Crafting Table x1.
        var snap = ExecutionProgressStore.snapshot(selection);
        assertNotNull(snap);
        assertFalse(snap.completed());
        assertEquals(2, snap.completedByStageKey().get(ExecutionProgressStore.recipeKey(planks)));
        assertEquals(1, snap.completedByStageKey().get(ExecutionProgressStore.recipeKey(stick)));
        assertEquals(1, snap.completedByStageKey().get(ExecutionProgressStore.recipeKey(table)));

        // Now player opens 3x3 Crafting Table: conditioned plan pruned Crafting Table & shrunk Planks to x1 (12 steps).
        ExecutionSession tableSession = ExecutionProgressStore.applyAndBind(
            selection,
            startSession(
                campfire,
                tableInteractionId,
                List.of(
                    new StageSpec(planks, 1),
                    new StageSpec(stick, 1),
                    new StageSpec(campfire, 1)
                )
            )
        );
        // Must auto-resume directly at Stage 2 (Campfire x1, step 8), skipping Planks x1 & Stick x1!
        assertEquals(8, tableSession.nextStepIndex());
        assertFalse(tableSession.completed());

        // Re-opening 2x2 or 3x3 again must NOT double-count Planks/Stick.
        ExecutionSession tableSessionAgain = ExecutionProgressStore.applyAndBind(
            selection,
            startSession(
                campfire,
                tableInteractionId,
                List.of(
                    new StageSpec(planks, 1),
                    new StageSpec(stick, 1),
                    new StageSpec(campfire, 1)
                )
            )
        );
        assertEquals(8, tableSessionAgain.nextStepIndex());

        // Finish Campfire x1 in 3x3 Crafting Table.
        SlotExecutionDriver tableDriver = new SlotExecutionDriver(
            tableInteractionId,
            SlotExecutionDriver.automaticInteraction(tableInteractionId),
            (ExecutionRuntime) null
        );
        tableDriver.initialize(tableSessionAgain);
        tableDriver.advanceSteps(4);
        assertTrue(tableDriver.session().completed());

        var doneSnap = ExecutionProgressStore.snapshot(selection);
        assertNotNull(doneSnap);
        assertTrue(doneSnap.completed());
        assertEquals(2, doneSnap.completedByStageKey().get(ExecutionProgressStore.recipeKey(planks)));
        assertEquals(1, doneSnap.completedByStageKey().get(ExecutionProgressStore.recipeKey(campfire)));

        // Starting a brand-new run (new Selection version) for the same target must start fresh from step 0.
        ExecutionTargetRecipeState.Selection freshRun = ExecutionTargetRecipeState.set(campfire, 1);
        ExecutionSession freshSession = ExecutionProgressStore.applyAndBind(
            freshRun,
            startSession(
                campfire,
                tableInteractionId,
                List.of(
                    new StageSpec(planks, 1),
                    new StageSpec(stick, 1),
                    new StageSpec(campfire, 1)
                )
            )
        );
        assertEquals(0, freshSession.nextStepIndex());
    }

    @Test
    void jumpBackwardAndResetUpdateProgressLedgerAcrossStations() {
        ExecutionTargetRecipeState.Selection selection = ExecutionTargetRecipeState.set(campfire, 1);

        ExecutionSession invSession = ExecutionProgressStore.applyAndBind(
            selection,
            startSession(
                campfire,
                invInteractionId,
                List.of(
                    new StageSpec(planks, 2),
                    new StageSpec(stick, 1),
                    new StageSpec(campfire, 1)
                )
            )
        );
        SlotExecutionDriver invDriver = new SlotExecutionDriver(
            invInteractionId,
            SlotExecutionDriver.automaticInteraction(invInteractionId),
            (ExecutionRuntime) null
        );
        invDriver.initialize(invSession);
        invDriver.advanceSteps(8); // finish Planks + Stick
        assertEquals(8, invDriver.session().nextStepIndex());

        // Jump backward to Stage 1 (step 4): Stick should no longer be marked completed.
        invDriver.jumpToStep(4);
        ExecutionSession tableAfterBackJump = ExecutionProgressStore.applyAndBind(
            selection,
            startSession(
                campfire,
                tableInteractionId,
                List.of(
                    new StageSpec(planks, 1),
                    new StageSpec(stick, 1),
                    new StageSpec(campfire, 1)
                )
            )
        );
        assertEquals(4, tableAfterBackJump.nextStepIndex(), "must resume at Stick after jumping back to Stick");

        // Reset clears ledger completely across stations.
        invDriver.reset();
        assertNull(ExecutionProgressStore.snapshot(selection));
        ExecutionSession tableAfterReset = ExecutionProgressStore.applyAndBind(
            selection,
            startSession(
                campfire,
                tableInteractionId,
                List.of(
                    new StageSpec(planks, 1),
                    new StageSpec(stick, 1),
                    new StageSpec(campfire, 1)
                )
            )
        );
        assertEquals(0, tableAfterReset.nextStepIndex());
    }

    @Test
    void historyRestorePreservesRecipeProgressAcrossDifferentStations() {
        ExecutionTargetRecipeState.Selection selection = ExecutionTargetRecipeState.set(campfire, 1);
        ExecutionSession invSession = ExecutionProgressStore.applyAndBind(
            selection,
            startSession(
                campfire,
                invInteractionId,
                List.of(
                    new StageSpec(planks, 2),
                    new StageSpec(stick, 1),
                    new StageSpec(table, 1),
                    new StageSpec(campfire, 1)
                )
            )
        );
        SlotExecutionDriver invDriver = new SlotExecutionDriver(
            invInteractionId,
            SlotExecutionDriver.automaticInteraction(invInteractionId),
            (ExecutionRuntime) null
        );
        invDriver.initialize(invSession);
        invDriver.advanceSteps(12); // completed Planks x2, Stick x1, Table x1 in 2x2

        // Archive to history and clear active state.
        ExecutionHistoryStore.Entry archived = ExecutionHistoryStore.record(selection, 4, 12, 16, false);
        assertNotNull(archived);
        ExecutionProgressStore.clear(selection);
        ExecutionTargetRecipeState.clear();

        // Restore from history and open directly in 3x3 Crafting Table.
        assertNotNull(ExecutionHistoryStore.restore(archived.id()));
        ExecutionTargetRecipeState.Selection restored = ExecutionTargetRecipeState.current();
        assertNotNull(restored);

        ExecutionSession tableSession = ExecutionProgressStore.applyAndBind(
            restored,
            startSession(
                campfire,
                tableInteractionId,
                List.of(
                    new StageSpec(planks, 1),
                    new StageSpec(stick, 1),
                    new StageSpec(campfire, 1)
                )
            )
        );
        assertEquals(8, tableSession.nextStepIndex(), "history restore must resume at Campfire in conditioned 3x3 plan");
    }

    private record StageSpec(RecipeEntry<?> recipe, int times) {}

    private static ExecutionSession startSession(
        RecipeEntry<?> target,
        Namespace interactionId,
        List<StageSpec> stages
    ) {
        MutableList<InteractionStep> steps = Lists.mutable.empty();
        for (StageSpec stage : stages) {
            steps.add(
                new InteractionStep.OpenInteractionStep(
                    ExecutionSideRequirement.clientSide,
                    ExecutionCapability.interactionAccess,
                    stage.recipe(),
                    stage.times(),
                    interactionId
                )
            );
            steps.add(
                new InteractionStep.PrepareInputsStep(
                    ExecutionSideRequirement.clientSide,
                    ExecutionCapability.inventoryTransfer,
                    stage.recipe(),
                    Lists.immutable.empty()
                )
            );
            steps.add(
                new InteractionStep.ExecuteRecipeStep(
                    ExecutionSideRequirement.clientSide,
                    ExecutionCapability.interactionPerform,
                    stage.recipe(),
                    stage.times(),
                    Lists.immutable.empty(),
                    Lists.immutable.empty()
                )
            );
            steps.add(
                new InteractionStep.CollectOutputsStep(
                    ExecutionSideRequirement.clientSide,
                    ExecutionCapability.inventoryTransfer,
                    stage.recipe(),
                    Lists.immutable.empty()
                )
            );
        }
        InteractionExecutionPlan plan = new InteractionExecutionPlan(target, 1, steps.toImmutable());
        ExecutionFlowNode root = ExecutionFlowNode.pending(
            interactionId.toString(),
            Component.literal("Test"),
            plan.steps(),
            null,
            Lists.immutable.empty()
        );
        return ExecutionSession.start(plan, root);
    }

    private record TestRecipe(String id) {}

    private static final class TestRecipeSystem implements RecipeSystem<TestRecipe> {
        @Override
        public Namespace systemId() {
            return Namespace.of("minecraft", "crafting");
        }

        @Override
        public Class<?> basicType() {
            return TestRecipe.class;
        }

        @Override
        public @Nullable ResourceLocation getId(TestRecipe recipe) {
            return ResourceLocation.parse(recipe.id());
        }

        @Override
        public @Nullable TestRecipe findRecipe(String uniqueId) {
            return null;
        }

        @Override
        public @Nullable TestRecipe findRecipe(ResourceLocation registryName) {
            return null;
        }

        @Override
        public int hash(TestRecipe recipe) {
            return recipe.hashCode();
        }

        @Override
        public boolean sameRecipe(TestRecipe first, TestRecipe second) {
            return Objects.equals(first, second);
        }

        @Override
        public RichIterable<TestRecipe> allRecipes() {
            return Lists.immutable.empty();
        }
    }
}
