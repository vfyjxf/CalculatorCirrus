package dev.vfyjxf.cirrus.ui.process;

import com.mojang.serialization.Codec;
import dev.vfyjxf.cirrus.api.content.MatchStrategy;
import dev.vfyjxf.cirrus.api.content.type.ContentType;
import dev.vfyjxf.cirrus.api.content.type.StackType;
import dev.vfyjxf.cirrus.api.content.type.TagType;
import dev.vfyjxf.cirrus.api.content.type.VariantType;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.LayoutSpec;
import dev.vfyjxf.cirrus.api.content.ui.PlacementZone;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroup;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.content.InputContent;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.content.type.BasicValueType;
import dev.vfyjxf.cirrus.content.ui.ContentPresentationRegistryBuilder;
import dev.vfyjxf.cirrus.ui.execution.support.ExecutionRecipePreviewLayout;
import dev.vfyjxf.cirrus.ui.process.ProcessNode.MaterialSlot;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContentPresentationAndLayoutTest {

    @Test
    void unregisteredThirdPartyContentTypeDerivesDedicatedGroupInsteadOfItem() {
        ContentPresentationRegistry registry = ContentPresentationRegistry.createBuiltinDefault();
        FakeContentType gasType = new FakeContentType(Namespace.of("mekanism", "gas"));

        PresentationContext ctx = PresentationContext.preview(PresentationSide.input, false, 200L, 1.0d);
        ContentPresentation first = registry.resolveForContentType(gasType, null, ctx);
        ContentPresentation second = registry.resolveForContentType(gasType, null, ctx);

        assertNotEquals(PresentationGroups.item, first.group());
        assertEquals(Namespace.of("mekanism", "gas"), first.group().id());
        assertEquals("Gas", first.group().displayText());
        assertEquals(PresentationGroups.extensionDefaultOrder, first.group().sortOrder());
        assertSame(first.group(), second.group());
        assertEquals(PlacementZone.primaryGrid, first.layout().zone());
        assertEquals(LayoutSpec.defaultSlotSize, first.layout().preferredWidth());
        assertEquals(LayoutSpec.defaultSlotSize, first.layout().preferredHeight());
    }

    @Test
    void registeredThirdPartyContentTypeDrivesRectangularCellLayoutAndCustomRenderer() {
        FakeContentType gasType = new FakeContentType(Namespace.of("mekanism", "gas"));
        FakeStackType gasStackType = new FakeStackType(gasType);
        PresentationGroup chemicalGroup = new PresentationGroup(
            Namespace.of("mekanism", "chemical"),
            Component.literal("Chemical"),
            0xFF7AD9C0,
            250
        );
        ContentPresentation.SurfaceRenderer customTankRenderer = (
            canvas,
            content,
            x,
            y,
            width,
            height,
            context,
            hovered,
            partialTicks) -> {};

        ContentPresentationRegistryBuilder builder = new ContentPresentationRegistryBuilder();
        builder.registerGroup(PresentationGroups.item);
        builder.registerGroup(PresentationGroups.fluid);
        builder.registerGroup(PresentationGroups.catalyst);
        builder.registerGroup(chemicalGroup);
        builder.registerContentType(
            gasType,
            (type, stack, ctx) -> new ContentPresentation(
                chemicalGroup,
                LayoutSpec.gridCell(18, 36, 1, true),
                customTankRenderer,
                null
            )
        );

        ContentPresentationRegistry previous = ContentPresentationRegistry.instance();
        ContentPresentationRegistry.attach(builder.build());
        try {
            ContentStack<String, String> oxygenStack = ContentStack.fromContent(gasStackType, "oxygen", 500L);
            RecipeContent gasContent = InputContent.fromStack(oxygenStack);
            MaterialSlot itemSlot = new MaterialSlot("Iron", 1, PresentationGroups.item);
            MaterialSlot gasSlot = new MaterialSlot("Oxygen", 500, chemicalGroup, 1.0, false, gasContent);
            MaterialSlot outSlot = new MaterialSlot("Steel", 1, PresentationGroups.item);

            // Pass gas BEFORE item to verify deterministic sortOrder ordering (item 100 < chemical 250).
            ExecutionRecipePreviewLayout.Layout layout = ExecutionRecipePreviewLayout
                    .build(List.of(gasSlot, itemSlot), List.of(outSlot));

            assertEquals(2, layout.inputSections().size());
            ExecutionRecipePreviewLayout.Section firstSection = layout.inputSections().get(0);
            ExecutionRecipePreviewLayout.Section secondSection = layout.inputSections().get(1);

            assertEquals(PresentationGroups.item, firstSection.group());
            assertEquals(18, firstSection.cellWidth());
            assertEquals(18, firstSection.cellHeight());

            assertEquals(chemicalGroup, secondSection.group());
            assertEquals(18, secondSection.cellWidth());
            assertEquals(36, secondSection.cellHeight());
            assertEquals(36, secondSection.height());
            assertSame(customTankRenderer, secondSection.entries().get(0).presentation().surfaceRenderer());
            assertEquals(36, secondSection.entries().get(0).height());
        } finally {
            ContentPresentationRegistry.attach(previous);
        }
    }

    @Test
    void nonMergeableLayoutSpecSplitsEntriesIntoStandaloneSections() {
        FakeContentType auraType = new FakeContentType(Namespace.of("naturesaura", "aura"));
        FakeStackType auraStackType = new FakeStackType(auraType);
        PresentationGroup auraGroup = new PresentationGroup(
            Namespace.of("naturesaura", "aura"),
            Component.literal("Aura"),
            0xFFA6E37B,
            260
        );

        ContentPresentationRegistryBuilder builder = new ContentPresentationRegistryBuilder();
        builder.registerGroup(auraGroup);
        builder.registerContentType(
            auraType,
            (type, stack, ctx) -> ContentPresentation.of(auraGroup, LayoutSpec.gridCell(36, 18, 1, false))
        );

        ContentPresentationRegistry previous = ContentPresentationRegistry.instance();
        ContentPresentationRegistry.attach(builder.build());
        try {
            MaterialSlot first = new MaterialSlot(
                "Aura A",
                100,
                auraGroup,
                1.0,
                false,
                InputContent.fromStack(ContentStack.fromContent(auraStackType, "aura_a", 100L))
            );
            MaterialSlot second = new MaterialSlot(
                "Aura B",
                200,
                auraGroup,
                1.0,
                false,
                InputContent.fromStack(ContentStack.fromContent(auraStackType, "aura_b", 200L))
            );
            ExecutionRecipePreviewLayout.Layout layout = ExecutionRecipePreviewLayout.build(
                List.of(first, second),
                List.of(new MaterialSlot("Out", 1, PresentationGroups.item))
            );

            assertEquals(2, layout.inputSections().size());
            assertEquals(36, layout.inputSections().get(0).cellWidth());
            assertEquals(18, layout.inputSections().get(0).cellHeight());
            assertEquals(36, layout.inputSections().get(1).cellWidth());
            assertEquals(18, layout.inputSections().get(1).cellHeight());
        } finally {
            ContentPresentationRegistry.attach(previous);
        }
    }

    @Test
    void registeredValueTypePresentationRoutesToAuxiliaryStripWithCustomSizing() {
        BasicValueType<Long> stressType = new BasicValueType<>(Namespace.of("create", "stress")) {
            @Override
            public long getValue(Long content) {
                return content;
            }

            @Override
            public boolean matches(Long first, Long second) {
                return Objects.equals(first, second);
            }

            @Override
            public Long fromValue(long value) {
                return value;
            }

            @Override
            public Long copy(Long content) {
                return content;
            }
        };
        ContentPresentation.SurfaceRenderer stressRenderer = (
            canvas,
            content,
            x,
            y,
            width,
            height,
            context,
            hovered,
            partialTicks) -> {};

        ContentPresentationRegistryBuilder builder = new ContentPresentationRegistryBuilder();
        builder.registerGroup(PresentationGroups.item);
        builder.registerGroup(PresentationGroups.value);
        builder.registerValueType(
            stressType,
            (type, content, ctx) -> new ContentPresentation(
                PresentationGroups.value,
                LayoutSpec.auxiliaryStrip(110, 22),
                stressRenderer,
                null
            )
        );

        ContentPresentationRegistry previous = ContentPresentationRegistry.instance();
        ContentPresentationRegistry.attach(builder.build());
        try {
            MaterialSlot itemSlot = new MaterialSlot("Shaft", 1, PresentationGroups.item);
            MaterialSlot stressSlot = new MaterialSlot(
                "Stress",
                256,
                PresentationGroups.value,
                1.0,
                false,
                InputContent.fromValue(stressType, 256L)
            );
            MaterialSlot outSlot = new MaterialSlot("Gearbox", 1, PresentationGroups.item);

            ExecutionRecipePreviewLayout.Layout layout = ExecutionRecipePreviewLayout
                    .build(List.of(itemSlot, stressSlot), List.of(outSlot));

            assertEquals(1, layout.inputSections().size());
            assertEquals(1, layout.auxiliaryCount());
            assertTrue(layout.auxiliaryDividerY() > 0);
            ExecutionRecipePreviewLayout.AuxiliaryBox box = layout.auxiliaryEntries().get(0);
            assertTrue(box.width() >= 110);
            assertEquals(22, box.height());
            assertSame(stressRenderer, box.presentation().surfaceRenderer());
            assertNotNull(layout.auxiliaryAt(box.x() + 1, box.y() + 1));
        } finally {
            ContentPresentationRegistry.attach(previous);
        }
    }

    @Test
    void builtinGroupsOrderDeterministicallyBySortOrder() {
        ExecutionRecipePreviewLayout.Layout layout = ExecutionRecipePreviewLayout.build(
            List.of(
                new MaterialSlot("Mold", 1, PresentationGroups.catalyst, true),
                new MaterialSlot("Water", 1000, PresentationGroups.fluid),
                new MaterialSlot("Iron", 1, PresentationGroups.item)
            ),
            List.of(new MaterialSlot("Plate", 1, PresentationGroups.item))
        );

        assertEquals(3, layout.inputSections().size());
        assertEquals(PresentationGroups.item, layout.inputSections().get(0).group());
        assertEquals(PresentationGroups.fluid, layout.inputSections().get(1).group());
        assertEquals(PresentationGroups.catalyst, layout.inputSections().get(2).group());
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
