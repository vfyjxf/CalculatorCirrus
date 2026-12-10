package dev.vfyjxf.cirrus.api.planning.graph;

import dev.vfyjxf.cirrus.api.content.value.StackKey;

import java.util.List;

public interface QuerySubgraph {

    List<StackKey> activeNodes();

    List<CompiledRecipe> activeRecipes();

    int acquisitionTierOf(StackKey resource);

    List<EquivalenceClass> reducedCandidates(int recipeCompactId, int slotIndex);

    List<CoupledComponent> coupledComponents();

    int collapsedOrCandidateCount();

    boolean truncatedByBudget();
}
