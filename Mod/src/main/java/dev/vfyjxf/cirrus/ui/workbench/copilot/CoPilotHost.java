package dev.vfyjxf.cirrus.ui.workbench.copilot;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.human.HumanFeedback;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.state.HistoryEntry;
import dev.vfyjxf.cirrus.ui.workbench.state.WorkbenchUiSnapshot;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import dev.vfyjxf.cloudlib.data.lang.LangEntry;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * Every host capability the Co-Pilot dock widgets need; the workbench shell adapts them to the planning controller.
 */
public interface CoPilotHost {

    WorkbenchUiSnapshot snapshot();

    CirrusPalette palette();

    void refine(HumanFeedback feedback, @Nullable HistoryEntry entry);

    void jumpToHistory(int index);

    void relaxConflictRules(List<String> ruleIds);

    void promoteSessionRulesToWorld(@Nullable String singleRuleId);

    void selectPlan(@Nullable String planId);

    void setComparePlan(@Nullable String planId);

    void setSelectedSteps(Set<String> stepIds);

    void focusStepInDag(String stepId);

    void openAlternativesFor(StackKey resource);

    default void openSimilarRecipeBlocker(
        Namespace systemId,
        @Nullable CompiledRecipeKey highlightRecipe,
        boolean persistToWorld
    ) {}

    default void openSimilarRecipeBlocker(
        Namespace systemId,
        @Nullable CompiledRecipeKey highlightRecipe,
        @Nullable CompiledRecipeGraph graphOverride,
        @Nullable WorkbenchUiSnapshot snapshotOverride,
        boolean persistToWorld
    ) {
        openSimilarRecipeBlocker(systemId, highlightRecipe, persistToWorld);
    }

    default void openRecipeInDatabase(@Nullable CompiledRecipeKey recipeKey) {}

    void toast(LangEntry message);

    boolean isReducedMotion();
}
