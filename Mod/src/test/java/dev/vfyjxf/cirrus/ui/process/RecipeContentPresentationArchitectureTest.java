package dev.vfyjxf.cirrus.ui.process;

import com.mojang.serialization.Codec;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.render.RenderPass;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.type.TagType;
import dev.vfyjxf.cirrus.api.content.type.VariantType;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.DisplaySurface;
import dev.vfyjxf.cirrus.api.content.ui.LayoutSpec;
import dev.vfyjxf.cirrus.api.content.ui.PlacementZone;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroup;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.ContentVariant;
import dev.vfyjxf.cirrus.api.recipe.RecipeContentType;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.ContentDomain;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.complex.CompoundContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DifferenceComponent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FallbackComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.IntersectionContent;
import dev.vfyjxf.cirrus.content.ui.ContentPresentationRegistryBuilder;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.recipe.content.ComplexRecipeContentRenderer;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRendererApi;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRendererRegistryBuilder;
import dev.vfyjxf.cirrus.recipe.content.RecipeContentRendererTestBootstrap;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionRecipePreviewLayout;
import dev.vfyjxf.cirrus.ui.process.ProcessNode.MaterialSlot;
import dev.vfyjxf.cirrus.ui.widget.calculator.calc.RecipeContentSlotsWidget;
import dev.vfyjxf.cirrus.ui.widget.common.ContentPresentationRenderer;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipEntry;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.crafting.ICustomIngredient;
import net.neoforged.neoforge.common.crafting.IngredientType;
import org.jetbrains.annotations.Range;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeContentPresentationArchitectureTest {

    @Test
    void typedAndHomogeneousStackListsResolveContentTypeGroupWithMultiCandidateOverlayAndTooltip() {
        FakeContentType gasType = new FakeContentType(Namespace.of("mekanism", "gas"));
        FakeStackType gasStackType = new FakeStackType(gasType);
        PresentationGroup chemicalGroup = new PresentationGroup(
            Namespace.of("mekanism", "chemical"),
            Component.literal("Chemical"),
            0xFF7AD9C0,
            250
        );

        ContentPresentationRegistryBuilder builder = new ContentPresentationRegistryBuilder();
        builder.registerGroup(chemicalGroup);
        builder.registerContentType(
            gasType,
            (type, sample, ctx) -> ContentPresentation.of(chemicalGroup, LayoutSpec.gridCell(18, 36, 1, true))
        );
        ContentPresentationRegistry registry = builder.build();
        PresentationContext ctx = PresentationContext.preview(PresentationSide.input, false, 100L, 1.0d);

        ContentStack<String, String> oxygen = ContentStack.fromContent(gasStackType, "oxygen", 100L);
        ContentStack<String, String> hydrogen = ContentStack.fromContent(gasStackType, "hydrogen", 100L);

        InputContent typedList = InputContent.fromTypedStackList(gasStackType, List.of("oxygen", "hydrogen"), 100L);
        ContentPresentation typedPres = registry.resolve(typedList, ctx);
        assertEquals(chemicalGroup, typedPres.group());
        assertEquals(36, typedPres.layout().preferredHeight());
        assertTrue(typedPres.hasOverlays());
        assertTooltipContains(typedPres.resolveTooltip(typedList, ctx, null), "2 alternatives");

        InputContent homogeneousList = InputContent.fromStackList(List.of(oxygen, hydrogen), 100L, 1.0f);
        ContentPresentation homoPres = registry.resolve(homogeneousList, ctx);
        assertEquals(chemicalGroup, homoPres.group());
        assertEquals(36, homoPres.layout().preferredHeight());
        assertTrue(homoPres.hasOverlays());

        ContentRenderBatch batch = ContentRenderBatch.create();
        homoPres.submitOverlays(batch, homogeneousList, 0, 0, 16, 34, ctx, false);
        assertFalse(batch.isEmpty());
        assertTrue(batch.fillCount() >= 4, "multi-candidate emblem should render OreUI stacked-card pixels");
        assertEquals(0, batch.textCount(), "top-left emblem must not emit colliding bare numbers");
    }

    @Test
    void heterogeneousStackListAndCompoundRouteToMixedGroupWithOverlay() {
        FakeContentType gasType = new FakeContentType(Namespace.of("mekanism", "gas"));
        FakeStackType gasStackType = new FakeStackType(gasType);
        FakeContentType auraType = new FakeContentType(Namespace.of("naturesaura", "aura"));
        FakeStackType auraStackType = new FakeStackType(auraType);

        ContentPresentationRegistry registry = ContentPresentationRegistry.createBuiltinDefault();
        PresentationContext ctx = PresentationContext.preview(PresentationSide.input, false, 1L, 1.0d);

        ContentStack<String, String> gas = ContentStack.fromContent(gasStackType, "oxygen", 1L);
        ContentStack<String, String> aura = ContentStack.fromContent(auraStackType, "sunlight", 1L);

        InputContent mixedList = InputContent.fromStackList(List.of(gas, aura), 1L, 1.0f);
        ContentPresentation mixedPres = registry.resolve(mixedList, ctx);
        assertEquals(PresentationGroups.mixed, mixedPres.group());
        assertTrue(mixedPres.hasOverlays());
        assertTooltipContains(mixedPres.resolveTooltip(mixedList, ctx, null), "Gas");
        assertTooltipContains(mixedPres.resolveTooltip(mixedList, ctx, null), "Aura");

        InputContent mixedCompound = CompoundContent
                .fromContents(List.of(InputContent.fromStack(gas), InputContent.fromStack(aura)), 1L, 1.0f);
        ContentPresentation compoundPres = registry.resolve(mixedCompound, ctx);
        assertEquals(PresentationGroups.mixed, compoundPres.group());
        assertTrue(compoundPres.hasOverlays());
        assertTooltipContains(compoundPres.resolveTooltip(mixedCompound, ctx, null), "2 conditions");
    }

    @Test
    void builtinComplexSubtypesResolveHeadlesslyWithoutRendererApi() {
        ContentPresentationRegistry registry = ContentPresentationRegistry.createBuiltinDefault();
        PresentationContext ctx = PresentationContext.preview(PresentationSide.input, false, 1L, 1.0d);

        InputContent pickaxe = InputContent.fromStack(OfflineContentTypes.item("minecraft:diamond_pickaxe").stack());
        InputContent axe = InputContent.fromStack(OfflineContentTypes.item("minecraft:diamond_axe").stack());

        InputContent durability = DurabilityContent.from(pickaxe, 4, 2L, 1.0f);
        ContentPresentation durPres = registry.resolve(durability, ctx);
        assertNotEquals(PresentationGroups.unknown, durPres.group());
        assertTrue(durPres.hasOverlays());
        assertTrue(durPres.managesAmountOverlay());
        ContentRenderBatch durBatch = ContentRenderBatch.create();
        durPres.submitOverlays(durBatch, durability, 0, 0, 16, 16, ctx, false);
        assertEquals(2, durBatch.textCount());

        InputContent energyTool = EnergyToolContent.from(pickaxe, 500L, 10_000L, 1L, 1.0f);
        ContentPresentation energyPres = registry.resolve(energyTool, ctx);
        assertNotEquals(PresentationGroups.unknown, energyPres.group());
        assertTrue(energyPres.hasOverlays());
        assertTrue(energyPres.managesAmountOverlay());
        ContentRenderBatch energyBatch = ContentRenderBatch.create();
        energyPres.submitOverlays(energyBatch, energyTool, 0, 0, 16, 16, ctx, false);
        assertEquals(1, energyBatch.textCount());

        InputContent intersection = IntersectionContent.fromContents(List.of(pickaxe, axe), 1L, 1.0f);
        ContentPresentation interPres = registry.resolve(intersection, ctx);
        assertNotEquals(PresentationGroups.unknown, interPres.group());
        assertTrue(interPres.hasOverlays());
        ContentRenderBatch interBatch = ContentRenderBatch.create();
        interPres.submitOverlays(interBatch, intersection, 0, 0, 16, 16, ctx, false);
        assertTrue(interBatch.fillCount() >= 4, "intersection emblem should render OreUI Venn pixels");
        assertEquals(0, interBatch.textCount());
        assertTooltipContains(interPres.resolveTooltip(intersection, ctx, null), "2 constraints");

        InputContent difference = DifferenceComponent.from(
            InputContent.fromStackList(
                List.of(
                    OfflineContentTypes.item("minecraft:oak_planks").stack(),
                    OfflineContentTypes.item("minecraft:birch_planks").stack()
                ),
                1L,
                1.0f
            ),
            InputContent.fromStack(OfflineContentTypes.item("minecraft:birch_planks").stack()),
            1L,
            1.0f
        );
        ContentPresentation diffPres = registry.resolve(difference, ctx);
        assertNotEquals(PresentationGroups.unknown, diffPres.group());
        // Recursive delegation preserves inner StackList overlay and composes Difference overlay on top!
        assertEquals(2, diffPres.overlays().size());
        ContentRenderBatch diffBatch = ContentRenderBatch.create();
        diffPres.submitOverlays(diffBatch, difference, 0, 0, 16, 16, ctx, false);
        assertTrue(diffBatch.fillCount() >= 6, "composed stack-list + difference overlays should render OreUI pixels");
        assertEquals(0, diffBatch.textCount());
        assertTooltipContains(diffPres.resolveTooltip(difference, ctx, null), "Excludes");

        InputContent fallback = FallbackComplexContent.from(new DummyCustomIngredient(), 1L, 1.0f);
        ContentPresentation fallbackPres = registry.resolve(fallback, ctx);
        assertEquals(PresentationGroups.item, fallbackPres.group());
        assertTrue(fallbackPres.hasOverlays());
        ContentRenderBatch fallbackBatch = ContentRenderBatch.create();
        fallbackPres.submitOverlays(fallbackBatch, fallback, 0, 0, 16, 16, ctx, false);
        assertTrue(fallbackBatch.fillCount() >= 4, "fallback complex emblem should render OreUI cog pixels");
        assertEquals(0, fallbackBatch.textCount());
        assertTooltipContains(fallbackPres.resolveTooltip(fallback, ctx, null), "DummyCustomIngredient");
    }

    @Test
    void thirdPartyComplexContentSupportsInterfaceAndSubtypePresentationAndRendererDelegation() {
        FakeContentType manaType = new FakeContentType(Namespace.of("botania", "mana"));
        PresentationGroup manaGroup = new PresentationGroup(
            Namespace.of("botania", "mana"),
            Component.literal("Mana"),
            0xFF55CCFF,
            240
        );

        AtomicInteger baseOverlayHits = new AtomicInteger();
        AtomicInteger specificOverlayHits = new AtomicInteger();

        ContentPresentationRegistryBuilder builder = new ContentPresentationRegistryBuilder();
        builder.registerGroup(manaGroup);
        builder.registerComplexContent(
            CustomMagicComplex.class,
            (content, ctx, reg) -> ContentPresentation.of(manaGroup, LayoutSpec.gridCell(24, 24, 1, false))
                    .withOverlay((batch, raw, x, y, w, h, c, hovered) -> {
                        baseOverlayHits.incrementAndGet();
                        batch.fill(RenderPass.overlay, x, y, 4, 4, 0xFF55CCFF);
                    })
                    .withTooltipAugmenter((tip, raw, c) -> tip.add(Component.literal("Magic tier: base")))
        );
        builder.registerComplexContent(
            CustomLensComplex.class,
            (content, ctx, reg) -> ContentPresentation.of(manaGroup, LayoutSpec.auxiliaryStrip(104, 20))
                    .withOverlay((batch, raw, x, y, w, h, c, hovered) -> {
                        specificOverlayHits.incrementAndGet();
                        batch.textScaled("LENS", x + 2, y + 2, 0.6f, 0xFFFFFFFF, false);
                    })
                    .withTooltipAugmenter((tip, raw, c) -> tip.add(Component.literal("Lens: " + content.lensName())))
        );

        ContentPresentationRegistry customRegistry = builder.build();
        ContentPresentationRegistry previousRegistry = ContentPresentationRegistry.instance();
        ContentPresentationRegistry.attach(customRegistry);
        try {
            PresentationContext ctx = PresentationContext.preview(PresentationSide.input, false, 1L, 1.0d);

            // Subtype without direct registration inherits interface-level registration.
            CustomRuneComplex rune = new CustomRuneComplex(manaType);
            ContentPresentation runePres = customRegistry.resolve(rune, ctx);
            assertEquals(manaGroup, runePres.group());
            assertEquals(24, runePres.layout().preferredWidth());
            assertFalse(runePres.layout().allowGridMerge());
            ContentRenderBatch runeBatch = ContentRenderBatch.create();
            runePres.submitOverlays(runeBatch, rune, 0, 0, 22, 22, ctx, false);
            assertEquals(1, baseOverlayHits.get());
            assertTooltipContains(runePres.resolveTooltip(rune, ctx, null), "Magic tier: base");

            // Concrete subtype registration overrides interface registration and routes to auxiliary strip.
            CustomLensComplex lens = new CustomLensComplex(manaType, "Velocity");
            ContentPresentation lensPres = customRegistry.resolve(lens, ctx);
            assertEquals(PlacementZone.auxiliaryStrip, lensPres.layout().zone());
            ContentRenderBatch lensBatch = ContentRenderBatch.create();
            lensPres.submitOverlays(lensBatch, lens, 0, 0, 100, 20, ctx, false);
            assertEquals(1, specificOverlayHits.get());
            assertTooltipContains(lensPres.resolveTooltip(lens, ctx, null), "Lens: Velocity");

            // Layout engine respects both custom grid cell and auxiliary strip from third-party ComplexContents.
            ExecutionRecipePreviewLayout.Layout layout = ExecutionRecipePreviewLayout.build(
                List.of(
                    MaterialSlot.of("Rune", 1, 1.0, false, rune),
                    MaterialSlot.of("Lens", 1, 1.0, false, lens)
                ),
                List.of(new MaterialSlot("Out", 1, PresentationGroups.item))
            );
            assertEquals(1, layout.inputSections().size());
            assertEquals(24, layout.inputSections().get(0).cellWidth());
            assertEquals(1, layout.auxiliaryCount());
            ExecutionRecipePreviewLayout.AuxiliaryBox auxBox = layout.auxiliaryEntries().get(0);
            assertEquals(manaGroup, auxBox.presentation().group());
            assertEquals(LayoutSpec.auxiliaryStrip(104, 20), auxBox.presentation().layout());
            assertTrue(auxBox.presentation().hasOverlays());
            auxBox.presentation().submitOverlays(lensBatch, auxBox.content(), 0, 0, auxBox.width(), auxBox.height(), auxBox.context(), false);
            assertEquals(2, specificOverlayHits.get());
            assertTooltipContains(auxBox.presentation().resolveTooltip(auxBox.content(), auxBox.context(), null), "Lens: Velocity");

            // Unregistered ComplexContent falls back to domain-derived ContentType group instead of unknown.
            UnregisteredCustomComplex unregistered = new UnregisteredCustomComplex(manaType);
            ContentPresentation unregPres = customRegistry.resolve(unregistered, ctx);
            assertEquals(manaGroup, unregPres.group());
            assertTrue(unregPres.hasOverlays());
        } finally {
            ContentPresentationRegistry.attach(previousRegistry);
        }

        // Verify ComplexRecipeContentRenderer delegates to registered ComplexContentRenderer with zero instanceof.
        RecipeContentRendererRegistryBuilder rendererBuilder = new RecipeContentRendererRegistryBuilder();
        RecipeContentRendererTestBootstrap.registerBuiltins(rendererBuilder);
        AtomicInteger submitCalls = new AtomicInteger();
        rendererBuilder.registerComplexRenderer(CustomLensComplex.class, new ComplexContentRenderer<>() {
            @Override
            public int visualCount(CustomLensComplex content) {
                return 3;
            }

            @Override
            public void submit(
                ContentRenderBatch batch,
                CustomLensComplex content,
                int visualIndex,
                int x,
                int y,
                int width,
                int height,
                RenderOptions options
            ) {
                submitCalls.incrementAndGet();
                batch.fill(RenderPass.underlay, x, y, width, height, 0xFF55CCFF);
            }

            @Override
            public Component getName(CustomLensComplex content) {
                return Component.literal("Lens:" + content.lensName());
            }
        });
        RecipeContentRendererApi.attach(new RecipeContentRendererApi(rendererBuilder));
        try {
            CustomLensComplex lens = new CustomLensComplex(manaType, "Bore");
            RecipeContentRenderer<ComplexContent> router = ComplexRecipeContentRenderer.instance;
            assertEquals(3, router.visualCount(lens));
            assertEquals(Component.literal("Lens:Bore"), router.getName(lens));
            ContentRenderBatch batch = ContentRenderBatch.create();
            router.submit(batch, lens, 0, 0, 0, 16, 16, RenderOptions.baseOnly);
            assertEquals(1, submitCalls.get());
        } finally {
            RecipeContentRendererRegistryBuilder defaults = new RecipeContentRendererRegistryBuilder();
            RecipeContentRendererTestBootstrap.registerBuiltins(defaults);
            RecipeContentRendererApi.attach(new RecipeContentRendererApi(defaults));
        }
    }

    @Test
    void outputChanceAppliesComposableOverlayAndTooltipWithoutAffectingInput() {
        ContentPresentationRegistry registry = ContentPresentationRegistry.createBuiltinDefault();
        InputContent item = InputContent.fromStack(OfflineContentTypes.item("minecraft:iron_ingot").stack());

        PresentationContext outCtx = PresentationContext.preview(PresentationSide.output, false, 1L, 0.25d);
        ContentPresentation outPres = registry.resolve(item, outCtx);
        assertTrue(outPres.hasOverlays());
        assertTooltipContains(outPres.resolveTooltip(item, outCtx, null), "25%");

        PresentationContext inCtx = PresentationContext.preview(PresentationSide.input, false, 1L, 0.25d);
        ContentPresentation inPres = registry.resolve(item, inCtx);
        assertFalse(inPres.hasOverlays());
    }

    @Test
    void slotsWidgetAndResourceRendererApplyPresentationOverlaysUniformly() {
        var iron = OfflineContentTypes.item("minecraft:iron_ingot").stack();
        var copper = OfflineContentTypes.item("minecraft:copper_ingot").stack();
        var hammer = OfflineContentTypes.item("minecraft:iron_pickaxe").stack();

        InputContent multiInput = InputContent.fromStackList(List.of(iron, copper), 2L, 1.0f);
        InputContent durability = DurabilityContent.from(InputContent.fromStack(hammer), 4, 1L, 1.0f);

        PresentationContext dagCtx = PresentationContext.of(DisplaySurface.dagCard, PresentationSide.input, false, 2L, 1.0d);
        ContentPresentation multiPres = ContentPresentationRenderer
                .resolveForResource(OfflineContentTypes.item("minecraft:iron_ingot"), iron, multiInput, dagCtx)
                .presentation();
        assertTrue(multiPres.hasOverlays());

        ContentPresentation durPres = ContentPresentationRenderer
                .resolveForResource(OfflineContentTypes.item("minecraft:iron_pickaxe"), hammer, durability, dagCtx)
                .presentation();
        assertTrue(durPres.hasOverlays());
        assertTrue(durPres.managesAmountOverlay());

        // RecipeContentSlotsWidget submits presentation overlays into batch with zero ToolUsageContent hardcode.
        ContentRenderBatch slotsBatch = ContentRenderBatch.create();
        RecipeContentSlotsWidget.submitContents(slotsBatch, List.of(durability, multiInput), 0, 0, 2, 1, true);
        assertFalse(slotsBatch.isEmpty());
        assertTrue(slotsBatch.textCount() >= 1, "batch should contain durability -4 badge");
        assertTrue(slotsBatch.fillCount() >= 8, "batch should contain both durability corner ticks/plate and multi-candidate pixel emblem");
    }

    private static void assertTooltipContains(@Nullable Tooltip tooltip, String expected) {
        assertNotNull(tooltip, "Expected tooltip containing: " + expected);
        StringBuilder sb = new StringBuilder();
        for (TooltipEntry entry : tooltip.flatEntries()) {
            if (entry instanceof TooltipEntry.TextEntry(var text)) {
                sb.append(text.getString()).append('\n');
            } else {
                sb.append(entry).append('\n');
            }
        }
        assertTrue(
            sb.toString().contains(expected),
            "Expected tooltip to contain '" + expected + "' but got: " + sb
        );
    }

    private interface CustomMagicComplex extends ComplexContent {}

    private static final class CustomRuneComplex implements CustomMagicComplex {
        private final ContentType<?> domainType;

        private CustomRuneComplex(ContentType<?> domainType) {
            this.domainType = domainType;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public @Range(from = 0, to = Long.MAX_VALUE) long amount() {
            return 1L;
        }

        @Override
        public @Range(from = 0, to = 1) float chance() {
            return MAX_CHANCE;
        }

        @Override
        public RecipeContentType<? extends RecipeContent> recipeType() {
            return RecipeContentType.COMPLEX;
        }

        @Override
        public InputContent copy() {
            return this;
        }

        @Override
        public InputContent copyWithAmount(long amount) {
            return this;
        }

        @Override
        public InputContent copyWithChance(float chance) {
            return this;
        }

        @Override
        public InputContent copyWithAmountAndChance(long amount, float chance) {
            return this;
        }

        @Override
        public boolean mergeable(RecipeContent other) {
            return other == this;
        }

        @Override
        public boolean satisfy(ContentVariant actual) {
            return false;
        }

        @Override
        public ContentDomain contentDomain() {
            return ContentDomain.ofType(domainType);
        }
    }

    private static final class CustomLensComplex implements CustomMagicComplex {
        private final ContentType<?> domainType;
        private final String lensName;

        private CustomLensComplex(ContentType<?> domainType, String lensName) {
            this.domainType = domainType;
            this.lensName = lensName;
        }

        private String lensName() {
            return lensName;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public @Range(from = 0, to = Long.MAX_VALUE) long amount() {
            return 1L;
        }

        @Override
        public @Range(from = 0, to = 1) float chance() {
            return MAX_CHANCE;
        }

        @Override
        public RecipeContentType<? extends RecipeContent> recipeType() {
            return RecipeContentType.COMPLEX;
        }

        @Override
        public InputContent copy() {
            return this;
        }

        @Override
        public InputContent copyWithAmount(long amount) {
            return this;
        }

        @Override
        public InputContent copyWithChance(float chance) {
            return this;
        }

        @Override
        public InputContent copyWithAmountAndChance(long amount, float chance) {
            return this;
        }

        @Override
        public boolean mergeable(RecipeContent other) {
            return other == this;
        }

        @Override
        public boolean satisfy(ContentVariant actual) {
            return false;
        }

        @Override
        public ContentDomain contentDomain() {
            return ContentDomain.ofType(domainType);
        }
    }

    private static final class UnregisteredCustomComplex implements ComplexContent {
        private final ContentType<?> domainType;

        private UnregisteredCustomComplex(ContentType<?> domainType) {
            this.domainType = domainType;
        }

        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public @Range(from = 0, to = Long.MAX_VALUE) long amount() {
            return 1L;
        }

        @Override
        public @Range(from = 0, to = 1) float chance() {
            return MAX_CHANCE;
        }

        @Override
        public RecipeContentType<? extends RecipeContent> recipeType() {
            return RecipeContentType.COMPLEX;
        }

        @Override
        public InputContent copy() {
            return this;
        }

        @Override
        public InputContent copyWithAmount(long amount) {
            return this;
        }

        @Override
        public InputContent copyWithChance(float chance) {
            return this;
        }

        @Override
        public InputContent copyWithAmountAndChance(long amount, float chance) {
            return this;
        }

        @Override
        public boolean mergeable(RecipeContent other) {
            return other == this;
        }

        @Override
        public boolean satisfy(ContentVariant actual) {
            return false;
        }

        @Override
        public ContentDomain contentDomain() {
            return ContentDomain.ofType(domainType);
        }
    }

    private static final class DummyCustomIngredient implements ICustomIngredient {
        @Override
        public boolean test(ItemStack stack) {
            return false;
        }

        @Override
        public Stream<ItemStack> getItems() {
            return Stream.empty();
        }

        @Override
        public boolean isSimple() {
            return false;
        }

        @Override
        public IngredientType<?> getType() {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeContentType implements ContentType<String> {
        private final Namespace id;

        private FakeContentType(Namespace id) {
            this.id = id;
        }

        @Override
        public Namespace typeId() {
            return id;
        }

        @Override
        public @Nullable TagType<String> tagType() {
            return null;
        }

        @Override
        public @Nullable ResourceLocation getLocation(String value) {
            return ResourceLocation.fromNamespaceAndPath("test", value);
        }

        @Override
        public @Nullable ResourceKey<Registry<String>> getRegistryKey() {
            return null;
        }

        @Override
        public boolean isEmpty(String value) {
            return value == null || value.isEmpty();
        }

        @Override
        public boolean matches(String value1, String value2) {
            return Objects.equals(value1, value2);
        }

        @Override
        public int hash(String value) {
            return Objects.hashCode(value);
        }

        @Override
        public @Nullable Codec<String> contentCodec() {
            return null;
        }
    }

    private static final class FakeStackType implements StackType<String, String> {
        private final FakeContentType contentType;

        private FakeStackType(FakeContentType contentType) {
            this.contentType = contentType;
        }

        @Override
        public Namespace typeId() {
            return contentType.typeId();
        }

        @Override
        public ContentType<String> contentType() {
            return contentType;
        }

        @Override
        public String getContent(String stack) {
            return stack;
        }

        @Override
        public long maxAmount() {
            return Long.MAX_VALUE;
        }

        @Override
        public long quantity() {
            return 1L;
        }

        @Override
        public long getAmount(String stack) {
            return isEmpty(stack) ? 0L : 1L;
        }

        @Override
        public long getMaxStackSize(String stack) {
            return Long.MAX_VALUE;
        }

        @Override
        public boolean isEmpty(String stack) {
            return stack == null || stack.isEmpty();
        }

        @Override
        public boolean supportComponents() {
            return false;
        }

        @Override
        public @Nullable DataComponentMap getComponents(String stack) {
            return DataComponentMap.EMPTY;
        }

        @Override
        public DataComponentPatch getComponentsPatch(String stack) {
            return DataComponentPatch.EMPTY;
        }

        @Override
        public boolean hasComponent(String stack, DataComponentType<?> componentType) {
            return false;
        }

        @Override
        public <C> @Nullable C getComponent(String stack, DataComponentType<? extends C> componentType) {
            return null;
        }

        @Override
        public @Nullable Codec<String> stackCodec() {
            return null;
        }

        @Override
        public boolean matchesIdentity(String stack1, String stack2, VariantType<String, String> variantType) {
            return Objects.equals(stack1, stack2);
        }

        @Override
        public boolean matches(
            String stack1,
            String stack2,
            VariantType<String, String> variantType,
            MatchStrategy strategy
        ) {
            return Objects.equals(stack1, stack2);
        }

        @Override
        public long mergeDiff(String stack1, String stack2, MatchStrategy strategy) {
            return 0L;
        }

        @Override
        public String copy(String stack) {
            return stack;
        }

        @Override
        public String copyWithAmount(String stack, long amount) {
            return amount <= 0 ? "" : stack;
        }

        @Override
        public String normalize(String stack) {
            return stack;
        }

        @Override
        public String wildcard(String stack) {
            return stack;
        }

        @Override
        public String fromStack(String stack, long amount, DataComponentPatch componentPatch) {
            return amount <= 0 ? "" : stack;
        }

        @Override
        public String fromContent(String content, long amount, DataComponentPatch componentPatch) {
            return amount <= 0 ? "" : content;
        }
    }
}
