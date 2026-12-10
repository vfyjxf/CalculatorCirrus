package dev.vfyjxf.cirrus.api.ui.card;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipe;
import dev.vfyjxf.cirrus.api.planning.graph.CompiledRecipeGraph;
import dev.vfyjxf.cirrus.api.planning.graph.RecipeAdvisory;
import dev.vfyjxf.cirrus.api.planning.model.CompiledRecipeKey;
import dev.vfyjxf.cirrus.api.planning.plan.ConvertStep;
import dev.vfyjxf.cirrus.api.planning.plan.CraftStep;
import dev.vfyjxf.cirrus.api.planning.plan.PlanStep;
import dev.vfyjxf.cirrus.api.planning.plan.SetupLineStep;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntry;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Immutable context snapshot passed to {@link StepCardRegistry} body layout providers,
 * extension contributors, spine contributors, and macro renderers.
 */
public record StepCardContext(
    PlanStep step,
    @Nullable CompiledRecipe recipe,
    @Nullable CompiledRecipeGraph graph,
    List<ResourceEntry> inputs,
    List<ResourceEntry> outputs,
    List<StackKey> catalysts,
    List<ValueMetric> values,
    @Nullable MachineEntry activeMachine,
    List<MachineEntry> compatibleMachines,
    boolean machineSpecialized,
    RecipeAdvisory advisory,
    long batches,
    CardLodTier lod,
    CardSurfaceMode surface,
    boolean darkTheme
) {

    public record ResourceEntry(
        StackKey resource,
        long totalAmount,
        long perBatchAmount,
        @Nullable RecipeContent sourceContent,
        boolean catalyst
    ) {
        public ResourceEntry {
            Objects.requireNonNull(resource, "resource");
            totalAmount = Math.max(0L, totalAmount);
            perBatchAmount = Math.max(0L, perBatchAmount);
        }
    }

    public record ValueMetric(Namespace typeId, long totalAmount, long perBatchAmount) {
        public ValueMetric {
            Objects.requireNonNull(typeId, "typeId");
        }
    }

    public StepCardContext {
        Objects.requireNonNull(step, "step");
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        outputs = outputs == null ? List.of() : List.copyOf(outputs);
        catalysts = catalysts == null ? List.of() : List.copyOf(catalysts);
        values = values == null ? List.of() : List.copyOf(values);
        compatibleMachines = compatibleMachines == null ? List.of() : List.copyOf(compatibleMachines);
        advisory = advisory == null ? RecipeAdvisory.none : advisory;
        batches = Math.max(1L, batches);
        lod = lod == null ? CardLodTier.standard : lod;
        surface = surface == null ? CardSurfaceMode.dagCardRail : surface;
    }

    public @Nullable CompiledRecipeKey recipeKey() {
        return switch (step) {
            case CraftStep craft -> craft.recipeKey();
            case ConvertStep convert -> convert.conversionRecipeKey();
            default -> recipe != null ? recipe.key() : null;
        };
    }

    public @Nullable Namespace systemId() {
        CompiledRecipeKey key = recipeKey();
        if (key != null) {
            return key.systemId();
        }
        if (step instanceof SetupLineStep setup) {
            return setup.systemId();
        }
        return null;
    }

    public boolean hasValueType(Namespace valueTypeId) {
        if (valueTypeId == null) {
            return false;
        }
        for (ValueMetric metric : values) {
            if (valueTypeId.equals(metric.typeId())) {
                return true;
            }
        }
        return false;
    }

    public boolean hasSystemTag(Namespace tag) {
        return tag != null && recipe != null && recipe.systemTags().contains(tag);
    }

    public StepCardContext withLod(CardLodTier newLod) {
        if (newLod == lod) {
            return this;
        }
        return new StepCardContext(
            step,
            recipe,
            graph,
            inputs,
            outputs,
            catalysts,
            values,
            activeMachine,
            compatibleMachines,
            machineSpecialized,
            advisory,
            batches,
            newLod,
            surface,
            darkTheme
        );
    }

    public StepCardContext withSurface(CardSurfaceMode newSurface) {
        if (newSurface == surface) {
            return this;
        }
        return new StepCardContext(
            step,
            recipe,
            graph,
            inputs,
            outputs,
            catalysts,
            values,
            activeMachine,
            compatibleMachines,
            machineSpecialized,
            advisory,
            batches,
            lod,
            newSurface,
            darkTheme
        );
    }
}
