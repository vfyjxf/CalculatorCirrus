package dev.vfyjxf.cirrus.api.planning.graph;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledCycleMacroKey;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface CompiledRecipeGraph {

    long catalogVersion();

    SystemAdmission admissionOf(Namespace systemId);

    List<CompiledRecipe> producersOf(StackKey output);

    List<CompiledRecipe> consumersOf(StackKey input);

    List<CompiledCycleMacro> cycleMacrosProducing(StackKey output);

    Optional<CompiledRecipe> recipeByCompactId(int compactId);

    Optional<CompiledRecipe> recipeByKey(CompiledRecipeKey key);

    Set<StackKey> allProducibleResources();

    SccTopology sccTopology();

    GraphCompilationStats stats();

    default long sourceRefOf(int compactId) {
        return 0L;
    }

    default Optional<CompiledCycleMacro> cycleMacroByKey(CompiledCycleMacroKey key) {
        return Optional.empty();
    }

    default List<CompiledCycleMacro> allCycleMacros() {
        return List.of();
    }

    default Set<StackKey> unresolvedOutputs() {
        return Set.of();
    }

    default List<CompiledRecipe> recipesInSystem(Namespace systemId) {
        if (systemId == null) {
            return List.of();
        }
        Set<CompiledRecipeKey> seen = new LinkedHashSet<>();
        List<CompiledRecipe> out = new ArrayList<>();
        for (StackKey res : allProducibleResources()) {
            for (CompiledRecipe recipe : producersOf(res)) {
                if (systemId.equals(recipe.key().systemId()) && seen.add(recipe.key())) {
                    out.add(recipe);
                }
            }
        }
        return List.copyOf(out);
    }
}
