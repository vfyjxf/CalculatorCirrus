package dev.vfyjxf.cirrus.ui.execution.support;

import dev.vfyjxf.cirrus.api.content.ui.ContentPresentation;
import dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry;
import dev.vfyjxf.cirrus.api.content.ui.LayoutSpec;
import dev.vfyjxf.cirrus.api.content.ui.PlacementZone;
import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroup;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.content.ui.PresentationSide;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.api.recipe.projection.GridSpec;
import dev.vfyjxf.cirrus.ui.CirrusTextures;
import dev.vfyjxf.cirrus.ui.process.ProcessNode.MaterialSlot;
import dev.vfyjxf.cirrus.ui.widget.common.CirrusSlotGroupRenderer;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Presentation-driven recipe preview layout engine.
 *
 * <p>Every slot resolves its {@link ContentPresentation} via {@link ContentPresentationRegistry},
 * allowing each content type or renderer to declare its own {@link PresentationGroup},
 * {@link PlacementZone}, cell dimensions, and optional custom {@link ContentPresentation.SurfaceRenderer}
 * without any hardcoded type dispatch in this layout class.
 */
public final class ExecutionRecipePreviewLayout {
    public static final int slotSize = LayoutSpec.defaultSlotSize;
    public static final int slotInnerSize = LayoutSpec.defaultSlotSize - LayoutSpec.defaultSlotInnerPadding * 2;
    public static final int slotStep = LayoutSpec.defaultSlotSize;
    private static final int sectionGap = 4;
    private static final int auxiliarySectionGap = 6;
    private static final int auxiliaryItemGap = 4;
    private static final int arrowGapLeft = 7;
    private static final int arrowGapRight = 12;

    private ExecutionRecipePreviewLayout() {}

    public static Layout build(List<@Nullable MaterialSlot> inputs, List<MaterialSlot> outputs) {
        return build(inputs, outputs, null, null);
    }

    public static Layout build(
        List<@Nullable MaterialSlot> inputs,
        List<MaterialSlot> outputs,
        @Nullable GridSpec inputGridSpec,
        @Nullable GridSpec outputGridSpec
    ) {
        List<@Nullable MaterialSlot> rawInputs = inputs == null ? List.of() : inputs;
        List<MaterialSlot> rawOutputs = outputs == null ? List.of() : outputs;

        ArrayList<ResolvedSlot> primaryInputs = new ArrayList<>(rawInputs.size());
        ArrayList<ResolvedSlot> auxiliaryEntries = new ArrayList<>();
        int inputAuxiliaryCount = 0;
        for (@Nullable
        MaterialSlot slot : rawInputs) {
            ResolvedSlot resolved = resolveSlot(Side.input, slot);
            if (resolved.slot() != null && resolved.presentation().layout().zone() != PlacementZone.primaryGrid) {
                auxiliaryEntries.add(resolved);
                inputAuxiliaryCount++;
            } else {
                primaryInputs.add(resolved);
            }
        }

        ArrayList<ResolvedSlot> primaryOutputs = new ArrayList<>(rawOutputs.size());
        int outputAuxiliaryCount = 0;
        for (@Nullable
        MaterialSlot slot : rawOutputs) {
            if (slot == null) {
                continue;
            }
            ResolvedSlot resolved = resolveSlot(Side.output, slot);
            if (resolved.presentation().layout().zone() != PlacementZone.primaryGrid) {
                auxiliaryEntries.add(resolved);
                outputAuxiliaryCount++;
            } else {
                primaryOutputs.add(resolved);
            }
        }

        SideLayout inputLayout = sideLayout(inputSections(primaryInputs, inputGridSpec));
        SideLayout outputLayout = sideLayout(outputSections(primaryOutputs, outputGridSpec));
        boolean hasSlots = inputLayout.hasSlots() || outputLayout.hasSlots();
        boolean showArrow = inputLayout.hasSlots() && outputLayout.hasSlots();
        int arrowWidth = showArrow ? CirrusTextures.Icon.Middle.arrowRight.width() : 0;
        int arrowHeight = showArrow ? CirrusTextures.Icon.Middle.arrowRight.height() : 0;
        int middleWidth = showArrow ? arrowGapLeft + arrowWidth + arrowGapRight : 0;
        int slotRowWidth = inputLayout.width() + middleWidth + outputLayout.width();
        int slotRowHeight = hasSlots ? Math.max(Math.max(inputLayout.height(), outputLayout.height()), arrowHeight) : 0;

        int auxCols = auxiliaryEntries.size() <= 1 ? 1 : 2;
        int maxAuxMinWidth = 0;
        for (ResolvedSlot aux : auxiliaryEntries) {
            maxAuxMinWidth = Math.max(maxAuxMinWidth, aux.presentation().layout().minWidth());
        }
        int minAuxStripWidth = auxiliaryEntries.isEmpty()
                ? 0
                : auxCols * maxAuxMinWidth + (auxCols - 1) * auxiliaryItemGap;
        int totalWidth = Math.max(slotRowWidth, minAuxStripWidth);
        int slotOffsetX = Math.max(0, (totalWidth - slotRowWidth) / 2);

        SideLayout shiftedInputs = inputLayout.offset(slotOffsetX, centeredOffset(slotRowHeight, inputLayout.height()));
        int outputBaseX = slotOffsetX + inputLayout.width() + middleWidth;
        SideLayout shiftedOutputs = outputLayout
                .offset(outputBaseX, centeredOffset(slotRowHeight, outputLayout.height()));

        ArrayList<AuxiliaryBox> auxiliaryBoxes = new ArrayList<>(auxiliaryEntries.size());
        int auxiliaryDividerY = -1;
        int totalHeight = slotRowHeight;
        if (!auxiliaryEntries.isEmpty()) {
            int stripTop = hasSlots ? slotRowHeight + auxiliarySectionGap : 0;
            if (hasSlots) {
                auxiliaryDividerY = slotRowHeight + auxiliarySectionGap / 2;
            }
            int cellWidth = auxCols == 1
                    ? totalWidth
                    : Math.max(maxAuxMinWidth, (totalWidth - auxiliaryItemGap) / 2);
            int curY = stripTop;
            int index = 0;
            while (index < auxiliaryEntries.size()) {
                int rowCount = Math.min(auxCols, auxiliaryEntries.size() - index);
                int rowHeight = 0;
                for (int c = 0; c < rowCount; c++) {
                    rowHeight = Math.max(
                        rowHeight,
                        auxiliaryEntries.get(index + c).presentation().layout().preferredHeight()
                    );
                }
                for (int c = 0; c < rowCount; c++) {
                    ResolvedSlot aux = auxiliaryEntries.get(index + c);
                    MaterialSlot auxSlot = aux.slot();
                    if (auxSlot == null) {
                        continue;
                    }
                    boolean spanFullRow = auxCols == 2 && rowCount == 1;
                    int boxW = spanFullRow ? totalWidth : cellWidth;
                    int boxX = c * (cellWidth + auxiliaryItemGap);
                    auxiliaryBoxes.add(
                        new AuxiliaryBox(
                            auxSlot,
                            aux.content(),
                            aux.presentation(),
                            aux.context(),
                            boxX,
                            curY,
                            boxW,
                            rowHeight
                        )
                    );
                }
                curY += rowHeight + auxiliaryItemGap;
                index += rowCount;
            }
            totalHeight = Math.max(slotRowHeight, curY - auxiliaryItemGap);
        }

        return new Layout(
            shiftedInputs.sections(),
            shiftedOutputs.sections(),
            List.copyOf(auxiliaryBoxes),
            inputAuxiliaryCount,
            outputAuxiliaryCount,
            auxiliaryDividerY,
            showArrow,
            slotOffsetX + inputLayout.width() + arrowGapLeft,
            centeredOffset(slotRowHeight, arrowHeight),
            totalWidth,
            totalHeight
        );
    }

    public static RecipeContent slotContent(@Nullable MaterialSlot slot) {
        if (slot == null) {
            return RecipeContent.empty();
        }
        RecipeContent content = slot.content();
        if (content != null && content != RecipeContent.empty()) {
            return content;
        }
        return RecipeContent.empty();
    }

    private static ResolvedSlot resolveSlot(Side side, @Nullable MaterialSlot slot) {
        PresentationSide presentationSide = side == Side.input ? PresentationSide.input : PresentationSide.output;
        boolean catalyst = side == Side.input && slot != null && slot.isCatalyst();
        long amount = slot == null ? 0L : slot.amount();
        double chance = slot == null ? 1.0d : slot.chance();
        PresentationContext context = PresentationContext.preview(presentationSide, catalyst, amount, chance);
        RecipeContent content = slotContent(slot);
        ContentPresentation presentation;
        if (content != RecipeContent.empty()) {
            presentation = ContentPresentationRegistry.instance().resolve(content, context);
        } else if (slot != null) {
            PresentationGroup group = catalyst ? PresentationGroups.catalyst : slot.group();
            presentation = ContentPresentation.standardSlot(group);
        } else {
            presentation = ContentPresentation.standardSlot(PresentationGroups.unknown);
        }
        return new ResolvedSlot(slot, content, presentation, context);
    }

    private static List<Section> inputSections(List<ResolvedSlot> slots, @Nullable GridSpec gridSpec) {
        if (slots.isEmpty()) {
            return List.of();
        }
        if (gridSpec != null && gridSpec.width() > 0 && gridSpec.height() > 0) {
            return List.of(fixedGridSection(Side.input, slots, gridSpec.width(), gridSpec.height()));
        }
        if (slots.size() == 9 && allUniformStandardGrid(slots)) {
            return List.of(fixedGridSection(Side.input, slots, 3, 3));
        }
        return groupedSections(Side.input, slots);
    }

    private static List<Section> outputSections(List<ResolvedSlot> slots, @Nullable GridSpec gridSpec) {
        if (slots.isEmpty()) {
            return List.of();
        }
        if (gridSpec != null && gridSpec.width() > 0 && gridSpec.height() > 0) {
            return List.of(fixedGridSection(Side.output, slots, gridSpec.width(), gridSpec.height()));
        }
        return groupedSections(Side.output, slots);
    }

    private static boolean allUniformStandardGrid(List<ResolvedSlot> slots) {
        for (ResolvedSlot resolved : slots) {
            LayoutSpec spec = resolved.presentation().layout();
            if (spec.preferredWidth() != slotSize || spec.preferredHeight() != slotSize || !spec.allowGridMerge()) {
                return false;
            }
        }
        return true;
    }

    private static Section fixedGridSection(
        Side side,
        List<ResolvedSlot> slots,
        int gridCols,
        int gridRows
    ) {
        int cols = Math.max(1, gridCols);
        int rows = Math.max(1, gridRows);
        int capacity = Math.max(cols * rows, slots.size());
        int actualRows = Math.max(rows, (capacity + cols - 1) / cols);

        int cellWidth = slotSize;
        int cellHeight = slotSize;
        int innerPadding = LayoutSpec.defaultSlotInnerPadding;
        PresentationGroup sectionGroup = PresentationGroups.item;
        boolean foundGroup = false;
        for (ResolvedSlot resolved : slots) {
            LayoutSpec spec = resolved.presentation().layout();
            cellWidth = Math.max(cellWidth, spec.preferredWidth());
            cellHeight = Math.max(cellHeight, spec.preferredHeight());
            if (!foundGroup && resolved.slot() != null) {
                sectionGroup = resolved.presentation().group();
                innerPadding = spec.innerPadding();
                foundGroup = true;
            }
        }

        ArrayList<SlotEntry> entries = new ArrayList<>(slots.size());
        for (int index = 0; index < slots.size(); index++) {
            ResolvedSlot resolved = slots.get(index);
            entries.add(
                new SlotEntry(
                    resolved.slot(),
                    resolved.presentation(),
                    resolved.context(),
                    (index % cols) * cellWidth,
                    (index / cols) * cellHeight,
                    cellWidth,
                    cellHeight
                )
            );
        }
        return new Section(
            side,
            sectionGroup,
            false,
            0,
            0,
            cols * cellWidth,
            actualRows * cellHeight,
            cellWidth,
            cellHeight,
            innerPadding,
            CirrusSlotGroupRenderer.rectCells(cols, actualRows),
            List.copyOf(entries)
        );
    }

    private static List<Section> groupedSections(Side side, List<ResolvedSlot> slots) {
        LinkedHashMap<SectionKey, ArrayList<ResolvedSlot>> grouped = new LinkedHashMap<>();
        int standaloneCounter = 0;
        for (ResolvedSlot resolved : slots) {
            if (resolved.slot() == null) {
                continue;
            }
            LayoutSpec spec = resolved.presentation().layout();
            int standaloneId = spec.allowGridMerge() ? -1 : standaloneCounter++;
            SectionKey key = SectionKey.of(side, resolved, standaloneId);
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(resolved);
        }
        ArrayList<Section> sections = new ArrayList<>(grouped.size());
        for (Map.Entry<SectionKey, ArrayList<ResolvedSlot>> entry : grouped.entrySet()) {
            SectionKey key = entry.getKey();
            sections.add(
                gridSection(
                    key.side(),
                    key.group(),
                    key.catalyst(),
                    key.cellWidth(),
                    key.cellHeight(),
                    key.innerPadding(),
                    entry.getValue(),
                    columnsFor(key.side(), entry.getValue().size())
                )
            );
        }
        sections.sort(Comparator.comparingInt(section -> section.group().sortOrder()));
        return List.copyOf(sections);
    }

    public static int dynamicColumnsFor(int count) {
        if (count <= 0) return 0;
        if (count <= 2) return count;
        if (count <= 9) return 3;
        return Math.min(9, (int) Math.ceil(Math.sqrt(count)));
    }

    private static int columnsFor(Side side, int count) {
        if (side == Side.output) {
            if (count <= 2) return count;
            if (count <= 6) return 3;
            if (count <= 16) return 4;
            return Math.min(9, (int) Math.ceil(Math.sqrt(count)));
        }
        return dynamicColumnsFor(count);
    }

    private static Section gridSection(
        Side side,
        PresentationGroup group,
        boolean catalyst,
        int cellWidth,
        int cellHeight,
        int innerPadding,
        List<ResolvedSlot> slots,
        int columns
    ) {
        int safeColumns = Math.max(1, columns);
        ArrayList<SlotEntry> entries = new ArrayList<>(slots.size());
        for (int index = 0; index < slots.size(); index++) {
            ResolvedSlot resolved = slots.get(index);
            entries.add(
                new SlotEntry(
                    resolved.slot(),
                    resolved.presentation(),
                    resolved.context(),
                    (index % safeColumns) * cellWidth,
                    (index / safeColumns) * cellHeight,
                    cellWidth,
                    cellHeight
                )
            );
        }
        int rows = (int) Math.ceil((double) slots.size() / (double) safeColumns);
        return new Section(
            side,
            group,
            catalyst,
            0,
            0,
            safeColumns * cellWidth,
            rows * cellHeight,
            cellWidth,
            cellHeight,
            innerPadding,
            cellsForSlots(entries, cellWidth, cellHeight),
            List.copyOf(entries)
        );
    }

    private static int centeredOffset(int container, int content) {
        return Math.max(0, (container - content) / 2);
    }

    private record ResolvedSlot(
        @Nullable MaterialSlot slot,
        RecipeContent content,
        ContentPresentation presentation,
        PresentationContext context
    ) {}

    private record SideLayout(List<Section> sections, int width, int height) {
        private boolean hasSlots() {
            return sections.stream().anyMatch(section -> !section.entries().isEmpty());
        }

        private SideLayout offset(int x, int y) {
            if (sections.isEmpty() || x == 0 && y == 0) {
                return this;
            }
            ArrayList<Section> out = new ArrayList<>(sections.size());
            for (Section section : sections) {
                out.add(section.offset(x, y));
            }
            return new SideLayout(List.copyOf(out), width, height);
        }
    }

    private static SideLayout sideLayout(List<Section> sections) {
        if (sections.isEmpty()) {
            return new SideLayout(List.of(), 0, 0);
        }
        ArrayList<Section> placed = new ArrayList<>(sections.size());
        int y = 0;
        int width = 0;
        for (Section section : sections) {
            Section shifted = section.offset(0, y);
            placed.add(shifted);
            width = Math.max(width, shifted.width());
            y += section.height() + sectionGap;
        }
        int height = Math.max(0, y - sectionGap);
        return new SideLayout(List.copyOf(placed), width, height);
    }

    public enum Side {
        input, output
    }

    private record SectionKey(
        Side side,
        PresentationGroup group,
        boolean catalyst,
        int cellWidth,
        int cellHeight,
        int innerPadding,
        int standaloneId
    ) {
        private static SectionKey of(Side side, ResolvedSlot resolved, int standaloneId) {
            boolean catalyst = side == Side.input && resolved.slot() != null && resolved.slot().isCatalyst();
            PresentationGroup group = catalyst ? PresentationGroups.catalyst : resolved.presentation().group();
            LayoutSpec spec = resolved.presentation().layout();
            return new SectionKey(
                side,
                group,
                catalyst,
                spec.preferredWidth(),
                spec.preferredHeight(),
                spec.innerPadding(),
                standaloneId
            );
        }
    }

    public record Section(
        Side side,
        PresentationGroup group,
        boolean catalyst,
        int x,
        int y,
        int width,
        int height,
        int cellWidth,
        int cellHeight,
        int innerPadding,
        List<CirrusSlotGroupRenderer.Cell> cells,
        List<SlotEntry> entries
    ) {
        public Section {
            cells = List.copyOf(cells);
            entries = List.copyOf(entries);
        }

        private Section offset(int x, int y) {
            if (x == 0 && y == 0) {
                return this;
            }
            ArrayList<SlotEntry> out = new ArrayList<>(entries.size());
            for (SlotEntry entry : entries) {
                out.add(
                    new SlotEntry(
                        entry.slot(),
                        entry.presentation(),
                        entry.context(),
                        entry.x() + x,
                        entry.y() + y,
                        entry.width(),
                        entry.height()
                    )
                );
            }
            return new Section(
                side,
                group,
                catalyst,
                this.x + x,
                this.y + y,
                width,
                height,
                cellWidth,
                cellHeight,
                innerPadding,
                cells,
                List.copyOf(out)
            );
        }
    }

    public record SlotEntry(
        @Nullable MaterialSlot slot,
        ContentPresentation presentation,
        PresentationContext context,
        int x,
        int y,
        int width,
        int height
    ) {}

    public record AuxiliaryBox(
        MaterialSlot slot,
        RecipeContent content,
        ContentPresentation presentation,
        PresentationContext context,
        int x,
        int y,
        int width,
        int height
    ) {}

    public record Layout(
        List<Section> inputSections,
        List<Section> outputSections,
        List<AuxiliaryBox> auxiliaryEntries,
        int inputAuxiliaryCount,
        int outputAuxiliaryCount,
        int auxiliaryDividerY,
        boolean showArrow,
        int arrowX,
        int arrowY,
        int width,
        int height
    ) {
        public Layout {
            auxiliaryEntries = auxiliaryEntries == null ? List.of() : List.copyOf(auxiliaryEntries);
        }

        public List<SlotEntry> inputs() {
            return flatten(inputSections);
        }

        public List<SlotEntry> outputs() {
            return flatten(outputSections);
        }

        public int inputSlotCount() {
            return inputSections.stream().mapToInt(section -> section.entries().size()).sum() + inputAuxiliaryCount;
        }

        public int outputSlotCount() {
            return outputSections.stream().mapToInt(section -> section.entries().size()).sum() + outputAuxiliaryCount;
        }

        public int auxiliaryCount() {
            return auxiliaryEntries.size();
        }

        public int sectionCount() {
            return inputSections.size() + outputSections.size();
        }

        public boolean hasTypedSections() {
            return sectionCount() > 2
                    || inputSections.stream().anyMatch(Section::catalyst)
                    || outputSections.stream().map(Section::group).distinct().count() > 1;
        }

        public boolean hasSlots() {
            return inputSlotCount() > 0 || outputSlotCount() > 0 || !auxiliaryEntries.isEmpty();
        }

        public @Nullable AuxiliaryBox auxiliaryAt(double x, double y) {
            for (AuxiliaryBox box : auxiliaryEntries) {
                if (x >= box.x() && x < box.x() + box.width() && y >= box.y() && y < box.y() + box.height()) {
                    return box;
                }
            }
            return null;
        }

        public @Nullable SlotEntry slotAt(double x, double y) {
            for (Section section : inputSections) {
                for (SlotEntry entry : section.entries()) {
                    if (x >= entry.x()
                            && x < entry.x() + entry.width()
                            && y >= entry.y()
                            && y < entry.y() + entry.height()) {
                        return entry;
                    }
                }
            }
            for (Section section : outputSections) {
                for (SlotEntry entry : section.entries()) {
                    if (x >= entry.x()
                            && x < entry.x() + entry.width()
                            && y >= entry.y()
                            && y < entry.y() + entry.height()) {
                        return entry;
                    }
                }
            }
            return null;
        }

        private static List<SlotEntry> flatten(List<Section> sections) {
            ArrayList<SlotEntry> out = new ArrayList<>();
            for (Section section : sections) {
                out.addAll(section.entries());
            }
            return List.copyOf(out);
        }
    }

    public static List<CirrusSlotGroupRenderer.Cell> cellsForSlots(List<SlotEntry> entries) {
        return cellsForSlots(entries, slotStep, slotStep);
    }

    public static List<CirrusSlotGroupRenderer.Cell> cellsForSlots(
        List<SlotEntry> entries,
        int cellWidth,
        int cellHeight
    ) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        int safeW = Math.max(1, cellWidth);
        int safeH = Math.max(1, cellHeight);
        ArrayList<CirrusSlotGroupRenderer.Cell> cells = new ArrayList<>(entries.size());
        for (SlotEntry entry : entries) {
            cells.add(new CirrusSlotGroupRenderer.Cell(Math.max(0, entry.x() / safeW), Math.max(0, entry.y() / safeH)));
        }
        return List.copyOf(cells);
    }
}
