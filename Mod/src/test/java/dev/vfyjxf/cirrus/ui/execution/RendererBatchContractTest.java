package dev.vfyjxf.cirrus.ui.execution;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.machine.EmptyMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.StackMachineEntry;
import dev.vfyjxf.cirrus.content.renderer.FluidStackRenderer;
import dev.vfyjxf.cirrus.content.renderer.ItemStackRenderer;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRendererTestBootstrap;
import dev.vfyjxf.cirrus.recipe.handler.EmptyMachineEntryRenderer;
import dev.vfyjxf.cirrus.recipe.handler.ItemMachineEntryRenderer;
import dev.vfyjxf.cirrus.recipe.handler.StackMachineEntryRenderer;
import dev.vfyjxf.cirrus.recipe.handler.WorldInteractionMachineEntryRenderer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RendererBatchContractTest {

    @BeforeAll
    static void bootstrapDefaults() {
        RecipeContentRendererTestBootstrap.ensureInitialized();
    }

    @Test
    void itemStackAmountDecorationOmitsSingleCounts() {
        assertEquals("", ItemStackRenderer.countDecorationText(0));
        assertEquals("", ItemStackRenderer.countDecorationText(1));
        assertEquals("2", ItemStackRenderer.countDecorationText(2));
    }

    @Test
    void builtinRecipeContentRenderersAreRegisteredAndBatchFirst() {
        assertNotNull(RecipeContentRenderer.getRenderer(RecipeContentType.empty));
        assertNotNull(RecipeContentRenderer.getRenderer(RecipeContentType.STACK));
        assertNotNull(RecipeContentRenderer.getRenderer(RecipeContentType.value));
        assertNotNull(RecipeContentRenderer.getRenderer(RecipeContentType.TAG_STACK));
        assertNotNull(RecipeContentRenderer.getRenderer(RecipeContentType.STACK_LIST));
        assertNotNull(RecipeContentRenderer.getRenderer(RecipeContentType.TYPED_STACK_LIST));
        assertNotNull(RecipeContentRenderer.getRenderer(RecipeContentType.COMPLEX));
    }

    @Test
    void builtinStackAndMachineRenderersSupportUnifiedBatchSubmission() {
        assertNotNull(ItemStackRenderer.instance);
        assertNotNull(FluidStackRenderer.instance);
        assertNotNull(EmptyMachineEntryRenderer.instance);
        assertNotNull(ItemMachineEntryRenderer.instance);
        assertNotNull(StackMachineEntryRenderer.instance);
        assertNotNull(WorldInteractionMachineEntryRenderer.instance);

        ContentRenderBatch batch = ContentRenderBatch.create();
        EmptyMachineEntryRenderer.instance.submit(
            batch,
            (EmptyMachineEntry) EmptyMachineEntry.instance,
            0,
            0,
            16,
            16,
            RenderOptions.baseOnly
        );
        assertTrue(batch.isEmpty());

        StackMachineEntry stackMachine = new StackMachineEntry(OfflineContentTypes.item("minecraft:furnace").stack());
        assertTrue(StackMachineEntryRenderer.instance.representativeStack(stackMachine).isPresent());
        assertEquals(
            stackMachine.machineStack(),
            StackMachineEntryRenderer.instance.representativeStack(stackMachine).orElseThrow()
        );
    }
}
