package dev.vfyjxf.cirrus.ui.execution.support;

import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.projection.GridSpec;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeDisplayLayout;
import dev.vfyjxf.cirrus.api.recipe.render.RecipeDisplayResolver;
import dev.vfyjxf.cirrus.ui.process.ProcessNode.MaterialSlot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class DatabaseRecipeGridAdaptationTest {

    @Test
    void respectsExplicitGridSpecMetadataWhenProvided() {
        List<MaterialSlot> inputs = dummySlots(15);
        List<MaterialSlot> outputs = dummySlots(1);
        ExecutionRecipePreviewLayout.Layout layout = ExecutionRecipePreviewLayout
                .build(inputs, outputs, new GridSpec(5, 3), null);
        assertEquals(1, layout.inputSections().size());
        assertEquals(5 * ExecutionRecipePreviewLayout.slotStep, layout.inputSections().get(0).width());
        assertEquals(3 * ExecutionRecipePreviewLayout.slotStep, layout.inputSections().get(0).height());
    }

    @Test
    void dynamicallyComputes9x9And5x5WhenUnadaptedInsteadOfForcing3Columns() {
        List<MaterialSlot> slots81 = dummySlots(81);
        List<MaterialSlot> slots25 = dummySlots(25);
        List<MaterialSlot> out = dummySlots(1);

        ExecutionRecipePreviewLayout.Layout layout81 = ExecutionRecipePreviewLayout.build(slots81, out);
        assertEquals(9 * ExecutionRecipePreviewLayout.slotStep, layout81.inputSections().get(0).width());
        assertEquals(9 * ExecutionRecipePreviewLayout.slotStep, layout81.inputSections().get(0).height());

        ExecutionRecipePreviewLayout.Layout layout25 = ExecutionRecipePreviewLayout.build(slots25, out);
        assertEquals(5 * ExecutionRecipePreviewLayout.slotStep, layout25.inputSections().get(0).width());
        assertEquals(5 * ExecutionRecipePreviewLayout.slotStep, layout25.inputSections().get(0).height());

        List<RecipeContent> flat81 = new ArrayList<>(81);
        for (int i = 0; i < 81; i++) {
            flat81.add(RecipeContent.empty());
        }
        RecipeDisplayLayout resolved = RecipeDisplayResolver
                .resolve(new RecipeDisplayResolver.Request(null, null, flat81, List.of(), false));
        assertEquals(9, resolved.gridCols());
        assertEquals(9, resolved.gridRows());
    }

    private static List<MaterialSlot> dummySlots(int count) {
        List<MaterialSlot> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(new MaterialSlot("item-" + i, 1, PresentationGroups.item));
        }
        return list;
    }
}
