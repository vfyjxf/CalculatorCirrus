package dev.vfyjxf.cirrus.ui.execution;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DataComponentContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FluidContainerContent;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRendererTestBootstrap;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionOverlayContentHelper;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionRecipePreviewLayout;
import dev.vfyjxf.cirrus.ui.process.ProcessNode.MaterialSlot;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipEntry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.common.crafting.DataComponentIngredient;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.testframework.junit.EphemeralTestServerProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(EphemeralTestServerProvider.class)
class RecipeContentRendererTest {

    @BeforeAll
    static void bootstrapRenderers() {
        RecipeContentRendererTestBootstrap.ensureInitialized();
    }

    @Test
    void tagInputKeepsTagSemanticsInsteadOfPickingRandomItem(MinecraftServer server) {
        InputContent input = InputContent.fromItemTag(ItemTags.PLANKS, 2);
        RecipeContentRenderer<InputContent> renderer = RecipeContentRenderer.getRenderer(input);

        assertTrue(input.preserveOriginalShortageSemantics());
        assertTrue(ExecutionOverlayContentHelper.stackFromInputContent(input).isEmpty());
    }

    @Test
    void stackListInputKeepsAlternativesInsteadOfPickingFirstItem(MinecraftServer server) {
        InputContent input = InputContent.fromTypedStackList(
            CirrusTypes.Contents.itemStack,
            List.of(Items.OAK_PLANKS.getDefaultInstance(), Items.BIRCH_PLANKS.getDefaultInstance()),
            1
        );
        RecipeContentRenderer<InputContent> renderer = RecipeContentRenderer.getRenderer(input);

        assertTrue(input.preserveOriginalShortageSemantics());
        assertEquals(2, renderer.visualCount(input));
        assertTrue(ExecutionOverlayContentHelper.stackFromInputContent(input).isEmpty());
    }

    @Test
    void rendererLookupUsesRegisteredDefaults(MinecraftServer server) {
        InputContent input = InputContent.fromItemStack(Items.STICK.getDefaultInstance(), 1);

        RecipeContentRenderer<InputContent> renderer = RecipeContentRenderer.getRenderer(input);

        assertEquals(1, renderer.visualCount(input));
    }

    @Test
    void tagPopulatedAndEmptyResolveItemGroupOverlayAndTooltip(MinecraftServer server) {
        ContentPresentationRegistry registry = ContentPresentationRegistry.createBuiltinDefault();
        PresentationContext ctx = PresentationContext.preview(PresentationSide.input, false, 2L, 1.0d);

        InputContent planksTag = InputContent.fromItemTag(ItemTags.PLANKS, 2);
        ContentPresentation populated = registry.resolve(planksTag, ctx);
        assertEquals(PresentationGroups.item, populated.group());
        assertTrue(populated.hasOverlays());
        Tooltip popTip = populated.resolveTooltip(planksTag, ctx, null);
        assertTrue(tooltipText(popTip).contains("#minecraft:planks"));

        TagKey<Item> emptyTagKey = TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("cirrus", "empty_test_tag"));
        InputContent emptyTag = InputContent.fromItemTag(emptyTagKey, 1);
        ContentPresentation emptyPres = registry.resolve(emptyTag, ctx);
        assertEquals(PresentationGroups.item, emptyPres.group());
        assertTrue(emptyPres.hasOverlays());
        ContentRenderBatch emptyBatch = ContentRenderBatch.create();
        emptyPres.submitOverlays(emptyBatch, emptyTag, 0, 0, 16, 16, ctx, false);
        assertFalse(emptyBatch.isEmpty());
        assertEquals(1, emptyBatch.textCount());

        Tooltip emptyTip = emptyPres.resolveTooltip(emptyTag, ctx, null);
        assertTrue(tooltipText(emptyTip).contains("#cirrus:empty_test_tag"));
        assertTrue(tooltipText(emptyTip).contains("Empty tag"));

        // Ensure layout preserves empty tag slot in Item section instead of unknown.
        ExecutionRecipePreviewLayout.Layout layout = ExecutionRecipePreviewLayout.build(
            List.of(MaterialSlot.of("#cirrus:empty_test_tag", 1, 1.0, false, emptyTag)),
            List.of(new MaterialSlot("Stick", 1, PresentationGroups.item))
        );
        assertEquals(1, layout.inputSections().size());
        assertEquals(PresentationGroups.item, layout.inputSections().get(0).group());
        assertTrue(layout.inputSections().get(0).entries().get(0).presentation().hasOverlays());
    }

    @Test
    void durabilityWrappingTagComposesInnerAndOuterOverlaysAndTooltips(MinecraftServer server) {
        ContentPresentationRegistry registry = ContentPresentationRegistry.createBuiltinDefault();
        PresentationContext ctx = PresentationContext.preview(PresentationSide.input, false, 1L, 1.0d);

        InputContent pickaxesTag = InputContent.fromItemTag(ItemTags.PICKAXES, 1);
        InputContent durabilityTag = DurabilityContent.from(pickaxesTag, 3, 1L, 1.0f);

        ContentPresentation presentation = registry.resolve(durabilityTag, ctx);
        assertEquals(PresentationGroups.item, presentation.group());
        assertEquals(2, presentation.overlays().size());
        assertTrue(presentation.managesAmountOverlay());

        Tooltip tooltip = presentation.resolveTooltip(durabilityTag, ctx, null);
        String rendered = tooltipText(tooltip);
        assertTrue(rendered.contains("#minecraft:pickaxes"));
        assertTrue(rendered.contains("durability"));
    }

    @Test
    void fluidContainerAndDataComponentResolveThroughDedicatedDelegates(MinecraftServer server) {
        ContentPresentationRegistry registry = ContentPresentationRegistry.createBuiltinDefault();
        PresentationContext ctx = PresentationContext.preview(PresentationSide.input, false, 1L, 1.0d);

        InputContent bucket = FluidContainerContent.from(
            Items.WATER_BUCKET.getDefaultInstance(),
            List.of(ContentStack.fromStack(new FluidStack(Fluids.WATER, 1000))),
            1L,
            1.0f
        );
        ContentPresentation bucketPres = registry.resolve(bucket, ctx);
        assertEquals(PresentationGroups.item, bucketPres.group());
        assertTrue(bucketPres.hasOverlays());
        Tooltip bucketTip = bucketPres.resolveTooltip(bucket, ctx, null);
        assertTrue(tooltipText(bucketTip).contains("water"));
        assertEquals(1, RecipeContentRenderer.getRenderer(bucket).visualCount(bucket));

        ItemStack namedStick = Items.STICK.getDefaultInstance();
        namedStick.set(DataComponents.CUSTOM_NAME, Component.literal("Special Stick"));
        InputContent dataComp = DataComponentContent
                .fromItemIngredient((DataComponentIngredient) DataComponentIngredient.of(true, namedStick).getCustomIngredient(), 1L, 1.0f);
        ContentPresentation dataPres = registry.resolve(dataComp, ctx);
        assertEquals(PresentationGroups.item, dataPres.group());
        assertTrue(dataPres.hasOverlays());
        Tooltip dataTip = dataPres.resolveTooltip(dataComp, ctx, null);
        assertTrue(tooltipText(dataTip).contains("Exact components required"));
    }

    private static String tooltipText(@Nullable Tooltip tooltip) {
        assertNotNull(tooltip);
        StringBuilder sb = new StringBuilder();
        for (TooltipEntry entry : tooltip.flatEntries()) {
            if (entry instanceof TooltipEntry.TextEntry(var text)) {
                sb.append(text.getString()).append('\n');
            } else {
                sb.append(entry).append('\n');
            }
        }
        return sb.toString();
    }
}
