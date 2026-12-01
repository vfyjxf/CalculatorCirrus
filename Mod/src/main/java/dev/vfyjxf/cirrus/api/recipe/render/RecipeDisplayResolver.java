package dev.vfyjxf.cirrus.api.recipe.render;

import dev.vfyjxf.cirrus.api.recipe.RecipeEntry;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.OutputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.execution.InputBinding;
import dev.vfyjxf.cirrus.api.recipe.projection.RecipeProjection;
import dev.vfyjxf.cirrus.api.recipe.projection.display.ProjectionDisplayModel;
import dev.vfyjxf.cirrus.ui.execution.tooltip.ExecutionRecipeTooltipPreview;
import dev.vfyjxf.cirrus.ui.process.ProcessNode;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.eclipse.collections.api.factory.Lists;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Priority-ordered resolver turning any {@link RecipeEntry} / {@link RecipeProjection} into a unified
 * {@link RecipeDisplayLayout}.
 *
 * <p>Resolution order:
 * <ol>
 *   <li>Registered external providers (e.g., JEI {@code IRecipeLayoutDrawable} spatial layout at priority 100)</li>
 *   <li>Vanilla {@link CraftingRecipe} 3x3 spatial grid (preserving exact shaped coordinates &amp; tags)</li>
 *   <li>{@link ProjectionDisplayModel} 2D grid / loose slots</li>
 *   <li>Fallback flat input/output lists</li>
 * </ol>
 */
public final class RecipeDisplayResolver {

    public record Request(
        @Nullable RecipeEntry<?> recipe,
        @Nullable RecipeProjection projection,
        List<RecipeContent> fallbackInputs,
        List<RecipeContent> fallbackOutputs,
        boolean preferExternalProvider
    ) {
        public Request {
            fallbackInputs = fallbackInputs == null ? List.of() : List.copyOf(fallbackInputs);
            fallbackOutputs = fallbackOutputs == null ? List.of() : List.copyOf(fallbackOutputs);
        }
    }

    @FunctionalInterface
    public interface Provider {
        @Nullable
        RecipeDisplayLayout resolve(Request request);
    }

    private record RegisteredProvider(int priority, Provider provider) {}

    private static final CopyOnWriteArrayList<RegisteredProvider> providers = new CopyOnWriteArrayList<>();

    private RecipeDisplayResolver() {}

    public static void registerProvider(int priority, Provider provider) {
        if (provider == null) {
            return;
        }
        providers.removeIf(p -> p.provider() == provider);
        providers.add(new RegisteredProvider(priority, provider));
    }

    public static void unregisterProvider(Provider provider) {
        if (provider != null) {
            providers.removeIf(p -> p.provider() == provider);
        }
    }

    public static RecipeDisplayLayout resolve(
        @Nullable RecipeEntry<?> recipe,
        @Nullable RecipeProjection projection,
        List<RecipeContent> fallbackInputs,
        List<RecipeContent> fallbackOutputs
    ) {
        return resolve(new Request(recipe, projection, fallbackInputs, fallbackOutputs, true));
    }

    public static RecipeDisplayLayout resolve(Request request) {
        // 1. Registered external providers (e.g., JEI live layout provider)
        if (request.preferExternalProvider() && !providers.isEmpty()) {
            List<RegisteredProvider> sorted = new ArrayList<>(providers);
            sorted.sort(Comparator.comparingInt(RegisteredProvider::priority).reversed());
            for (RegisteredProvider entry : sorted) {
                try {
                    RecipeDisplayLayout resolved = entry.provider().resolve(request);
                    if (resolved != null && resolved.notEmpty()) {
                        return resolved;
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    // Fall back cleanly if an optional integration provider fails.
                }
            }
        }

        // 2. Vanilla CraftingRecipe 3x3 spatial grid (unwraps RecipeHolder<CraftingRecipe>)
        if (isVanillaCraftingRecipe(request.recipe())) {
            RecipeDisplayLayout craftingLayout = resolveVanillaCraftingGrid(request);
            if (craftingLayout != null && craftingLayout.notEmpty()) {
                return craftingLayout;
            }
        }

        // 3. ProjectionDisplayModel (preserves exact 2D GridSpec coordinates + loose slots)
        RecipeProjection projection = request.projection();
        if (projection == null && request.recipe() != null) {
            try {
                projection = request.recipe().resolve();
            } catch (RuntimeException | LinkageError ignored) {
                projection = null;
            }
        }
        if (projection != null) {
            RecipeDisplayLayout projLayout = resolveFromProjection(projection, request.fallbackOutputs());
            if (projLayout != null && projLayout.notEmpty()) {
                return projLayout;
            }
        }

        // 4. Flat fallback inputs/outputs
        return resolveFallback(request.fallbackInputs(), request.fallbackOutputs());
    }

    public static boolean isVanillaCraftingRecipe(@Nullable RecipeEntry<?> recipe) {
        if (recipe == null) {
            return false;
        }
        Object raw = recipe.recipe();
        return raw instanceof CraftingRecipe
                || (raw instanceof RecipeHolder<?> holder && holder.value() instanceof CraftingRecipe);
    }

    private static @Nullable RecipeDisplayLayout resolveVanillaCraftingGrid(Request request) {
        RecipeEntry<?> recipe = request.recipe();
        if (recipe == null) {
            return null;
        }
        RecipeProjection projection = request.projection();
        if (projection == null) {
            try {
                projection = recipe.resolve();
            } catch (RuntimeException | LinkageError ignored) {
                projection = null;
            }
        }
        List<ProcessNode.MaterialSlot> previewSlots = projection != null
                ? ExecutionRecipeTooltipPreview.previewInputSlots(recipe, projection, null)
                : List.of();
        if (previewSlots.isEmpty()) {
            ArrayList<InputBinding> bindings = new ArrayList<>();
            for (RecipeContent c : request.fallbackInputs()) {
                if (c instanceof InputContent ic && ic.notEmpty()) {
                    bindings.add(new InputBinding(ic, Math.max(1L, ic.amount())));
                }
            }
            if (!bindings.isEmpty()) {
                previewSlots = ExecutionRecipeTooltipPreview.previewInputSlots(recipe, Lists.immutable.ofAll(bindings));
            }
        }

        List<RecipeDisplaySlot> inputs = new ArrayList<>(9);
        for (int i = 0; i < 9; i++) {
            int col = i % 3;
            int row = i / 3;
            RecipeContent content = null;
            if (i < previewSlots.size() && previewSlots.get(i) != null) {
                content = previewSlots.get(i).content();
            }
            inputs.add(RecipeContentDisplay.slotOf(i, col, row, RecipeDisplaySlot.SlotRole.input, content));
        }

        List<RecipeDisplaySlot> outputs = buildOutputSlots(request.fallbackOutputs(), projection);
        return new RecipeDisplayLayout(
            RecipeDisplayLayout.DisplaySource.craftingGrid,
            3,
            3,
            true,
            inputs,
            outputs,
            List.of(),
            null
        );
    }

    private static @Nullable RecipeDisplayLayout resolveFromProjection(
        RecipeProjection projection,
        List<RecipeContent> fallbackOutputs
    ) {
        ProjectionDisplayModel model = ProjectionDisplayModel.fromProjection(projection);
        if (!model.hasContent()) {
            return null;
        }
        ProjectionDisplayModel.SideView inSide = model.inputSide();
        List<RecipeDisplaySlot> inputs = new ArrayList<>();
        int cols;
        int rows;
        boolean spatial;
        if (inSide.usesGrid() && inSide.grid() != null) {
            ProjectionDisplayModel.GridView grid = inSide.grid();
            cols = grid.spec().width();
            rows = grid.spec().height();
            spatial = true;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    int idx = r * cols + c;
                    RecipeContent content = grid.cell(c, r).displayContent();
                    inputs.add(RecipeContentDisplay.slotOf(idx, c, r, RecipeDisplaySlot.SlotRole.input, content));
                }
            }
            for (ProjectionDisplayModel.SlotView loose : inSide.looseSlots()) {
                RecipeContent content = loose.displayContent();
                if (content != null && content.notEmpty()) {
                    inputs.add(RecipeContentDisplay.slotOf(-1, -1, -1, RecipeDisplaySlot.SlotRole.input, content));
                }
            }
        } else {
            spatial = false;
            int idx = 0;
            for (ProjectionDisplayModel.SlotView loose : inSide.looseSlots()) {
                RecipeContent content = loose.displayContent();
                if (content != null && content.notEmpty()) {
                    inputs.add(RecipeContentDisplay.slotOf(idx++, -1, -1, RecipeDisplaySlot.SlotRole.input, content));
                }
            }
            cols = dynamicLooseColumns(inputs.size());
            rows = cols == 0 ? 0 : (inputs.size() + cols - 1) / cols;
        }

        List<RecipeDisplaySlot> outputs = new ArrayList<>();
        ProjectionDisplayModel.SideView outSide = model.outputSide();
        if (outSide.usesGrid() && outSide.grid() != null) {
            ProjectionDisplayModel.GridView grid = outSide.grid();
            for (int r = 0; r < grid.spec().height(); r++) {
                for (int c = 0; c < grid.spec().width(); c++) {
                    RecipeContent content = grid.cell(c, r).displayContent();
                    if (content != null && content.notEmpty()) {
                        outputs.add(
                            RecipeContentDisplay.slotOf(
                                r * grid.spec().width() + c,
                                c,
                                r,
                                RecipeDisplaySlot.SlotRole.output,
                                content
                            )
                        );
                    }
                }
            }
        }
        for (ProjectionDisplayModel.SlotView loose : outSide.looseSlots()) {
            RecipeContent content = loose.displayContent();
            if (content != null && content.notEmpty()) {
                outputs.add(RecipeContentDisplay.slotOf(outputs.size(), -1, -1, RecipeDisplaySlot.SlotRole.output, content));
            }
        }
        if (outputs.isEmpty() && !fallbackOutputs.isEmpty()) {
            outputs = buildOutputSlots(fallbackOutputs, null);
        }

        return new RecipeDisplayLayout(
            RecipeDisplayLayout.DisplaySource.projection,
            cols,
            rows,
            spatial,
            inputs,
            outputs,
            List.of(),
            null
        );
    }

    private static RecipeDisplayLayout resolveFallback(
        List<RecipeContent> fallbackInputs,
        List<RecipeContent> fallbackOutputs
    ) {
        if (fallbackInputs.isEmpty() && fallbackOutputs.isEmpty()) {
            return RecipeDisplayLayout.empty;
        }
        List<RecipeDisplaySlot> inputs = new ArrayList<>(fallbackInputs.size());
        for (int i = 0; i < fallbackInputs.size(); i++) {
            inputs.add(RecipeContentDisplay.slotOf(i, -1, -1, RecipeDisplaySlot.SlotRole.input, fallbackInputs.get(i)));
        }
        List<RecipeDisplaySlot> outputs = buildOutputSlots(fallbackOutputs, null);
        int cols = dynamicLooseColumns(inputs.size());
        int rows = cols == 0 ? 0 : (inputs.size() + cols - 1) / cols;
        return new RecipeDisplayLayout(
            RecipeDisplayLayout.DisplaySource.fallback,
            cols,
            rows,
            false,
            inputs,
            outputs,
            List.of(),
            null
        );
    }

    private static int dynamicLooseColumns(int count) {
        if (count <= 0) {
            return 0;
        }
        if (count <= 3) {
            return count;
        }
        if (count <= 9) {
            return 3;
        }
        return Math.min(9, (int) Math.ceil(Math.sqrt(count)));
    }

    private static List<RecipeDisplaySlot> buildOutputSlots(
        List<RecipeContent> fallbackOutputs,
        @Nullable RecipeProjection projection
    ) {
        List<RecipeDisplaySlot> out = new ArrayList<>();
        if (!fallbackOutputs.isEmpty()) {
            for (int i = 0; i < fallbackOutputs.size(); i++) {
                RecipeContent c = fallbackOutputs.get(i);
                if (c != null && c.notEmpty()) {
                    out.add(RecipeContentDisplay.slotOf(i, -1, -1, RecipeDisplaySlot.SlotRole.output, c));
                }
            }
            return out;
        }
        if (projection != null) {
            int idx = 0;
            for (var slot : projection.outputs()) {
                OutputContent c = slot.content();
                if (c != null && c.notEmpty()) {
                    out.add(RecipeContentDisplay.slotOf(idx++, -1, -1, RecipeDisplaySlot.SlotRole.output, c));
                }
            }
        }
        return out;
    }
}
