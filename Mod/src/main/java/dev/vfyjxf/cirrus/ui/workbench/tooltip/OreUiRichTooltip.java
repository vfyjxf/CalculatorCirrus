package dev.vfyjxf.cirrus.ui.workbench.tooltip;

import dev.vfyjxf.cirrus.api.content.ui.PresentationContext;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cirrus.ui.workbench.copilot.CoPilotPaint;
import dev.vfyjxf.cloudlib.api.ui.texture.ImageTexture;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

public final class OreUiRichTooltip {

    public enum Tone {
        primary, secondary, muted, accent, positive, warning, danger, costH, costP, costK, costS, costC;

        public int resolve(CirrusPalette palette) {
            return switch (this) {
                case primary -> palette.textPrimary();
                case secondary -> palette.textSecondary();
                case muted -> palette.textMuted();
                case accent -> palette.focusRing();
                case positive -> palette.ruleSoftPrefer();
                case warning -> palette.advisoryDiscouraged();
                case danger -> palette.ruleHardBan();
                case costH -> palette.costH();
                case costP -> palette.costP();
                case costK -> palette.costK();
                case costS -> palette.costS();
                case costC -> palette.costC();
            };
        }
    }

    public record Pill(Component label, Tone tone, @Nullable Integer explicitColor) {

        public Pill {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(tone, "tone");
        }

        public static Pill of(Component label, Tone tone) {
            return new Pill(label, tone, null);
        }

        public static Pill of(String label, Tone tone) {
            return new Pill(Component.literal(label), tone, null);
        }

        public static Pill colored(Component label, int color) {
            return new Pill(label, Tone.accent, color);
        }

        public int color(CirrusPalette palette) {
            return explicitColor != null ? explicitColor : tone.resolve(palette);
        }
    }

    public record ItemBadge(@Nullable ContentStack<?, ?> stack, @Nullable Component countLabel) {

        public static ItemBadge of(@Nullable StackKey resource, @Nullable String countLabel) {
            return new ItemBadge(
                CoPilotPaint.stackOf(resource, 1L),
                countLabel == null ? null : Component.literal(countLabel)
            );
        }

        public static ItemBadge of(@Nullable ContentStack<?, ?> stack, @Nullable Component countLabel) {
            return new ItemBadge(stack, countLabel);
        }
    }

    public record ItemEntry(
        @Nullable ContentStack<?, ?> stack,
        Component name,
        @Nullable Component trailing,
        Tone trailingTone,
        @Nullable Integer explicitColor
    ) {

        public ItemEntry {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(trailingTone, "trailingTone");
        }

        public static ItemEntry of(
            @Nullable StackKey resource,
            Component name,
            @Nullable Component trailing,
            Tone tone
        ) {
            return new ItemEntry(CoPilotPaint.stackOf(resource, 1L), name, trailing, tone, null);
        }

        public static ItemEntry of(
            @Nullable ContentStack<?, ?> stack,
            Component name,
            @Nullable Component trailing,
            int color
        ) {
            return new ItemEntry(stack, name, trailing, Tone.accent, color);
        }

        public int trailingColor(CirrusPalette palette) {
            return explicitColor != null ? explicitColor : trailingTone.resolve(palette);
        }
    }

    public record RecipeRow(
        @Nullable Component prefix,
        List<ItemBadge> inputs,
        @Nullable ContentStack<?, ?> machine,
        List<ItemBadge> outputs,
        @Nullable Component trailing,
        Tone trailingTone,
        @Nullable Integer explicitColor
    ) {

        public RecipeRow {
            inputs = inputs == null ? List.of() : List.copyOf(inputs);
            outputs = outputs == null ? List.of() : List.copyOf(outputs);
            trailingTone = trailingTone == null ? Tone.secondary : trailingTone;
        }

        public static RecipeRow of(
            @Nullable Component prefix,
            List<ItemBadge> inputs,
            @Nullable ContentStack<?, ?> machine,
            List<ItemBadge> outputs,
            @Nullable Component trailing,
            Tone trailingTone
        ) {
            return new RecipeRow(prefix, inputs, machine, outputs, trailing, trailingTone, null);
        }

        public int trailingColor(CirrusPalette palette) {
            return explicitColor != null ? explicitColor : trailingTone.resolve(palette);
        }
    }

    public record ConstraintRow(
        @Nullable ContentStack<?, ?> iconStack,
        @Nullable RecipeContent iconContent,
        @Nullable VisualTexture iconBadge,
        @Nullable Component prefix,
        Component label,
        @Nullable Component value,
        Tone valueTone,
        boolean strictAccent,
        @Nullable OreUiRichTooltip hoverTooltip
    ) {

        public ConstraintRow {
            Objects.requireNonNull(label, "label");
            valueTone = valueTone == null ? Tone.secondary : valueTone;
        }

        public static ConstraintRow keyValue(
            Component label,
            @Nullable Component value,
            boolean strictAccent
        ) {
            return new ConstraintRow(
                null,
                null,
                null,
                null,
                label,
                value,
                strictAccent ? Tone.accent : Tone.primary,
                strictAccent,
                null
            );
        }

        public static ConstraintRow condition(
            @Nullable ContentStack<?, ?> iconStack,
            @Nullable RecipeContent iconContent,
            @Nullable VisualTexture iconBadge,
            @Nullable Component prefix,
            Component label,
            @Nullable Component value,
            Tone valueTone,
            boolean strictAccent,
            @Nullable OreUiRichTooltip hoverTooltip
        ) {
            return new ConstraintRow(
                iconStack,
                iconContent,
                iconBadge,
                prefix,
                label,
                value,
                valueTone,
                strictAccent,
                hoverTooltip
            );
        }
    }

    public sealed interface Block {

        record Divider() implements Block {}

        record RuleHeader(
            @Nullable VisualTexture badge,
            Component title,
            @Nullable Component pill,
            Tone pillTone,
            @Nullable Integer explicitPillColor
        ) implements Block {

            public RuleHeader {
                Objects.requireNonNull(title, "title");
                pillTone = pillTone == null ? Tone.accent : pillTone;
            }

            public int pillColor(CirrusPalette palette) {
                return explicitPillColor != null ? explicitPillColor : pillTone.resolve(palette);
            }
        }

        record TextLine(Component text, Tone tone, @Nullable Integer explicitColor) implements Block {

            public int color(CirrusPalette palette) {
                return explicitColor != null ? explicitColor : tone.resolve(palette);
            }
        }

        record KeyValue(Component key, Component value, Tone valueTone, @Nullable Integer explicitColor)
                implements
                    Block {

            public int valueColor(CirrusPalette palette) {
                return explicitColor != null ? explicitColor : valueTone.resolve(palette);
            }
        }

        record MetricPills(List<Pill> pills) implements Block {
            public MetricPills {
                pills = pills == null ? List.of() : List.copyOf(pills);
            }
        }

        record Meter(
            Component label,
            double fraction,
            Component readout,
            Tone tone,
            @Nullable Integer explicitColor,
            boolean framed
        ) implements Block {

            public Meter(
                Component label,
                double fraction,
                Component readout,
                Tone tone,
                @Nullable Integer explicitColor
            ) {
                this(label, fraction, readout, tone, explicitColor, false);
            }

            public int fillColor(CirrusPalette palette) {
                return explicitColor != null ? explicitColor : tone.resolve(palette);
            }
        }

        record ConstraintList(
            @Nullable Component heading,
            List<ConstraintRow> rows,
            int maxVisible
        ) implements Block {

            public ConstraintList {
                rows = rows == null ? List.of() : List.copyOf(rows);
                maxVisible = Math.max(1, maxVisible);
            }

            public boolean isScrollable() {
                return rows.size() > maxVisible;
            }

            public boolean hasHoverSubTooltips() {
                for (ConstraintRow row : rows) {
                    if (row.hoverTooltip() != null && !row.hoverTooltip().isEmpty()) {
                        return true;
                    }
                }
                return false;
            }

            public boolean isInteractive() {
                return !rows.isEmpty() && (isScrollable() || hasHoverSubTooltips());
            }
        }

        record ItemFlow(@Nullable Component label, List<ItemBadge> inputs, List<ItemBadge> outputs) implements Block {

            public ItemFlow {
                inputs = inputs == null ? List.of() : List.copyOf(inputs);
                outputs = outputs == null ? List.of() : List.copyOf(outputs);
            }
        }

        record ItemList(@Nullable Component heading, List<ItemEntry> entries, int maxVisible) implements Block {

            public ItemList {
                entries = entries == null ? List.of() : List.copyOf(entries);
                maxVisible = Math.max(1, maxVisible);
            }
        }

        record RecipeFlowRows(
            @Nullable Component heading,
            List<RecipeRow> rows,
            int maxVisible,
            @Nullable RecipeFlowInteraction interaction
        ) implements Block {

            public RecipeFlowRows(@Nullable Component heading, List<RecipeRow> rows, int maxVisible) {
                this(heading, rows, maxVisible, null);
            }

            public RecipeFlowRows {
                rows = rows == null ? List.of() : List.copyOf(rows);
                maxVisible = Math.max(1, maxVisible);
            }

            public boolean isInteractive() {
                return interaction != null && !rows.isEmpty();
            }
        }

        record ItemGrid(
            @Nullable Component heading,
            List<ContentStack<?, ?>> items,
            int maxColumns,
            int maxRows,
            int activeIndex,
            Set<Integer> excludedIndices,
            @Nullable GridInteraction interaction
        ) implements Block {

            public ItemGrid(
                @Nullable Component heading,
                List<ContentStack<?, ?>> items,
                int maxColumns,
                int maxRows,
                int activeIndex,
                @Nullable GridInteraction interaction
            ) {
                this(heading, items, maxColumns, maxRows, activeIndex, Set.of(), interaction);
            }

            public ItemGrid {
                items = items == null ? List.of() : List.copyOf(items);
                maxColumns = Math.max(1, maxColumns);
                maxRows = Math.max(1, maxRows);
                excludedIndices = excludedIndices == null ? Set.of() : Set.copyOf(excludedIndices);
            }

            public boolean isExcluded(int index) {
                return excludedIndices.contains(index);
            }

            public boolean isInteractive() {
                return interaction != null && !items.isEmpty();
            }
        }

        record NumberSlider(
            @Nullable Component heading,
            double min,
            double max,
            double step,
            boolean logarithmic,
            @Nullable Component unitSuffix,
            List<SliderPreset> presets,
            Tone tone,
            @Nullable NumberSliderInteraction interaction
        ) implements Block {

            public NumberSlider {
                min = Double.isFinite(min) ? min : 0.0d;
                max = Double.isFinite(max) && max > min ? max : min + 1.0d;
                step = Double.isFinite(step) && step > 0.0d ? step : (max - min) / 20.0d;
                presets = presets == null ? List.of() : List.copyOf(presets);
                tone = tone == null ? Tone.accent : tone;
            }

            public boolean isInteractive() {
                return interaction != null;
            }

            public double clamp(double value) {
                if (!Double.isFinite(value)) {
                    return min;
                }
                return Math.max(min, Math.min(max, value));
            }

            public double valueToFraction(double value) {
                double clamped = clamp(value);
                if (logarithmic && min > 0.0d && max > min) {
                    double ratio = Math.log(clamped / min) / Math.log(max / min);
                    return Math.max(0.0d, Math.min(1.0d, ratio));
                }
                return Math.max(0.0d, Math.min(1.0d, (clamped - min) / (max - min)));
            }

            public double fractionToValue(double fraction) {
                double t = Math.max(0.0d, Math.min(1.0d, Double.isFinite(fraction) ? fraction : 0.0d));
                double raw;
                if (logarithmic && min > 0.0d && max > min) {
                    raw = min * Math.pow(max / min, t);
                    if (raw < 2.0d) {
                        raw = Math.round(raw * 4.0d) / 4.0d;
                    } else if (raw < 10.0d) {
                        raw = Math.round(raw * 2.0d) / 2.0d;
                    } else {
                        raw = Math.round(raw);
                    }
                } else {
                    raw = min + (max - min) * t;
                    raw = min + Math.round((raw - min) / step) * step;
                }
                return clamp(raw);
            }

            public double nudge(double current, int direction) {
                if (direction == 0) {
                    return clamp(current);
                }
                double delta = step;
                if (logarithmic) {
                    double cur = clamp(current);
                    if (cur < 2.0d || (direction < 0 && cur <= 2.0d)) {
                        delta = 0.25d;
                    } else if (cur < 10.0d || (direction < 0 && cur <= 10.0d)) {
                        delta = 0.5d;
                    } else {
                        delta = 1.0d;
                    }
                }
                double next = clamp(current + direction * delta);
                return Math.round(next * 100.0d) / 100.0d;
            }
        }

        record FooterHint(Component hint) implements Block {}
    }

    public record SliderPreset(Component label, double value) {
        public SliderPreset {
            Objects.requireNonNull(label, "label");
        }
    }

    /**
     * Interactive hooks for an embedded {@link Block.NumberSlider} once the tooltip is pinned
     * via {@code Shift} (or kept open while editing the numeric input box).
     */
    public interface NumberSliderInteraction {

        double value();

        void onValueChanged(double value);

        default String formatEditable(double value) {
            double rounded = Math.round(value * 100.0d) / 100.0d;
            if (Math.abs(rounded - Math.rint(rounded)) < 1e-6d) {
                return Long.toString(Math.round(rounded));
            }
            if (Math.abs(rounded * 10.0d - Math.rint(rounded * 10.0d)) < 1e-6d) {
                return String.format(Locale.ROOT, "%.1f", rounded);
            }
            return String.format(Locale.ROOT, "%.2f", rounded);
        }

        default Component pinnedFooterHint(boolean editingNumber) {
            return Component.translatable(
                editingNumber
                        ? "cirrus.ui.workbench.tooltip.pinned_slider_typing"
                        : "cirrus.ui.workbench.tooltip.pinned_slider"
            );
        }
    }

    /**
     * JEI-style interaction hooks for an embedded {@link Block.ItemGrid} once the tooltip is pinned
     * via {@code Shift}: supplies per-slot rich tooltips on hover and handles slot activation.
     */
    public interface GridInteraction {

        @Nullable
        OreUiRichTooltip tooltipForItem(int index, ContentStack<?, ?> item);

        default void onItemClick(int index, ContentStack<?, ?> item) {}

        default void onItemClick(int index, ContentStack<?, ?> item, int button) {
            onItemClick(index, item);
        }

        default Component pinnedFooterHint(boolean scrollable) {
            return Component.translatable(
                scrollable
                        ? "cirrus.ui.workbench.tooltip.pinned_scroll_filter"
                        : "cirrus.ui.workbench.tooltip.pinned_filter"
            );
        }
    }

    /**
     * JEI-style interaction hooks for an embedded {@link Block.RecipeFlowRows} once the tooltip is
     * pinned via {@code Shift}: supplies per-badge / per-machine sub-tooltips on hover and
     * contextual pinned footer hints for vertical &amp; per-row horizontal scrolling.
     */
    public interface RecipeFlowInteraction {

        default @Nullable OreUiRichTooltip tooltipForBadge(
            int rowIndex,
            boolean output,
            int badgeIndex,
            ItemBadge badge
        ) {
            return null;
        }

        default @Nullable OreUiRichTooltip tooltipForMachine(int rowIndex, @Nullable ContentStack<?, ?> machine) {
            return null;
        }

        default Component pinnedFooterHint(boolean verticalScrollable, boolean horizontalScrollable) {
            if (verticalScrollable && horizontalScrollable) {
                return Component.translatable("cirrus.ui.workbench.tooltip.pinned_scroll_both");
            }
            if (verticalScrollable || horizontalScrollable) {
                return Component.translatable("cirrus.ui.workbench.tooltip.pinned_scroll_flow");
            }
            return Component.translatable("cirrus.ui.workbench.tooltip.pinned_inspect");
        }
    }

    private final Component title;
    private final @Nullable Supplier<Component> dynamicTitle;
    private final @Nullable Component subtitle;
    private final @Nullable ContentStack<?, ?> iconStack;
    private final @Nullable RecipeContent iconContent;
    private final @Nullable PresentationContext iconPresentationContext;
    private final int iconVisualIndex;
    private final @Nullable ImageTexture iconTexture;
    private final @Nullable Component badge;
    private final @Nullable Supplier<Component> dynamicBadge;
    private final Tone accentTone;
    private final @Nullable Integer explicitAccent;
    private final boolean pinnable;
    private final List<Block> blocks;

    private OreUiRichTooltip(
        Component title,
        @Nullable Supplier<Component> dynamicTitle,
        @Nullable Component subtitle,
        @Nullable ContentStack<?, ?> iconStack,
        @Nullable RecipeContent iconContent,
        @Nullable PresentationContext iconPresentationContext,
        int iconVisualIndex,
        @Nullable ImageTexture iconTexture,
        @Nullable Component badge,
        @Nullable Supplier<Component> dynamicBadge,
        Tone accentTone,
        @Nullable Integer explicitAccent,
        boolean pinnable,
        List<Block> blocks
    ) {
        this.title = Objects.requireNonNull(title, "title");
        this.dynamicTitle = dynamicTitle;
        this.subtitle = subtitle;
        this.iconStack = iconStack;
        this.iconContent = iconContent;
        this.iconPresentationContext = iconPresentationContext;
        this.iconVisualIndex = iconVisualIndex;
        this.iconTexture = iconTexture;
        this.badge = badge;
        this.dynamicBadge = dynamicBadge;
        this.accentTone = Objects.requireNonNull(accentTone, "accentTone");
        this.explicitAccent = explicitAccent;
        this.pinnable = pinnable;
        this.blocks = List.copyOf(blocks);
    }

    public static Builder builder(Component title) {
        return new Builder(title);
    }

    public static Builder builder(String title) {
        return new Builder(Component.literal(title));
    }

    public Component title() {
        if (dynamicTitle != null) {
            Component live = dynamicTitle.get();
            if (live != null) {
                return live;
            }
        }
        return title;
    }

    public @Nullable Component subtitle() {
        return subtitle;
    }

    public @Nullable ContentStack<?, ?> iconStack() {
        return iconStack;
    }

    public @Nullable RecipeContent iconContent() {
        return iconContent;
    }

    public @Nullable PresentationContext iconPresentationContext() {
        return iconPresentationContext;
    }

    public int iconVisualIndex() {
        return iconVisualIndex;
    }

    public @Nullable ImageTexture iconTexture() {
        return iconTexture;
    }

    public @Nullable Component badge() {
        if (dynamicBadge != null) {
            Component live = dynamicBadge.get();
            if (live != null) {
                return live;
            }
        }
        return badge;
    }

    public int accent(CirrusPalette palette) {
        return explicitAccent != null ? explicitAccent : accentTone.resolve(palette);
    }

    public boolean isPinnable() {
        return pinnable;
    }

    public List<Block> blocks() {
        return blocks;
    }

    public boolean isEmpty() {
        return title.getString().isEmpty() && blocks.isEmpty();
    }

    public Block.@Nullable ItemGrid interactiveGrid() {
        for (Block block : blocks) {
            if (block instanceof Block.ItemGrid grid && grid.isInteractive()) {
                return grid;
            }
        }
        return null;
    }

    public boolean hasInteractiveGrid() {
        return interactiveGrid() != null;
    }

    public Block.@Nullable ConstraintList interactiveConstraintList() {
        for (Block block : blocks) {
            if (block instanceof Block.ConstraintList list && list.isInteractive()) {
                return list;
            }
        }
        return null;
    }

    public boolean hasInteractiveConstraintList() {
        return interactiveConstraintList() != null;
    }

    public Block.@Nullable RecipeFlowRows interactiveRecipeFlow() {
        for (Block block : blocks) {
            if (block instanceof Block.RecipeFlowRows flow && flow.isInteractive()) {
                return flow;
            }
        }
        return null;
    }

    public boolean hasInteractiveRecipeFlow() {
        return interactiveRecipeFlow() != null;
    }

    public Block.@Nullable NumberSlider interactiveNumberSlider() {
        for (Block block : blocks) {
            if (block instanceof Block.NumberSlider slider && slider.isInteractive()) {
                return slider;
            }
        }
        return null;
    }

    public boolean hasInteractiveNumberSlider() {
        return interactiveNumberSlider() != null;
    }

    public boolean hasInteractiveContent() {
        return pinnable
                || hasInteractiveGrid()
                || hasInteractiveConstraintList()
                || hasInteractiveRecipeFlow()
                || hasInteractiveNumberSlider();
    }

    public static final class Builder {

        private final Component title;
        private @Nullable Supplier<Component> dynamicTitle;
        private @Nullable Component subtitle;
        private @Nullable ContentStack<?, ?> iconStack;
        private @Nullable RecipeContent iconContent;
        private @Nullable PresentationContext iconPresentationContext;
        private int iconVisualIndex;
        private @Nullable ImageTexture iconTexture;
        private @Nullable Component badge;
        private @Nullable Supplier<Component> dynamicBadge;
        private Tone accentTone = Tone.accent;
        private @Nullable Integer explicitAccent;
        private boolean pinnable;
        private final List<Block> blocks = new ArrayList<>();

        private Builder(Component title) {
            this.title = Objects.requireNonNull(title, "title");
        }

        public Builder liveTitle(@Nullable Supplier<Component> titleSupplier) {
            this.dynamicTitle = titleSupplier;
            return this;
        }

        public Builder liveBadge(@Nullable Supplier<Component> badgeSupplier, Tone tone) {
            this.dynamicBadge = badgeSupplier;
            this.accentTone = tone == null ? Tone.accent : tone;
            this.explicitAccent = null;
            return this;
        }

        public Builder subtitle(@Nullable Component subtitle) {
            this.subtitle = subtitle;
            return this;
        }

        public Builder subtitle(@Nullable String subtitle) {
            this.subtitle = subtitle == null || subtitle.isBlank() ? null : Component.literal(subtitle);
            return this;
        }

        public Builder icon(@Nullable StackKey resource) {
            this.iconStack = CoPilotPaint.stackOf(resource, 1L);
            return this;
        }

        public Builder icon(@Nullable ContentStack<?, ?> stack) {
            this.iconStack = stack;
            return this;
        }

        public Builder icon(@Nullable ImageTexture texture) {
            this.iconTexture = texture;
            return this;
        }

        public Builder iconContent(
            @Nullable RecipeContent content,
            @Nullable PresentationContext context,
            int visualIndex
        ) {
            this.iconContent = content;
            this.iconPresentationContext = context;
            this.iconVisualIndex = Math.max(0, visualIndex);
            return this;
        }

        public Builder pinnable(boolean pinnable) {
            this.pinnable = pinnable;
            return this;
        }

        public Builder badge(@Nullable Component badge, Tone tone) {
            this.badge = badge;
            this.accentTone = tone == null ? Tone.accent : tone;
            this.explicitAccent = null;
            return this;
        }

        public Builder badge(@Nullable Component badge, int accentColor) {
            this.badge = badge;
            this.explicitAccent = accentColor;
            return this;
        }

        public Builder badge(@Nullable String badge, Tone tone) {
            return badge(badge == null || badge.isBlank() ? null : Component.literal(badge), tone);
        }

        public Builder badge(@Nullable String badge, int accentColor) {
            return badge(badge == null || badge.isBlank() ? null : Component.literal(badge), accentColor);
        }

        public Builder accent(Tone tone) {
            this.accentTone = tone == null ? Tone.accent : tone;
            this.explicitAccent = null;
            return this;
        }

        public Builder accent(int color) {
            this.explicitAccent = color;
            return this;
        }

        public Builder divider() {
            blocks.add(new Block.Divider());
            return this;
        }

        public Builder ruleHeader(
            @Nullable VisualTexture badge,
            Component title,
            @Nullable Component pill,
            Tone pillTone
        ) {
            blocks.add(new Block.RuleHeader(badge, title, pill, pillTone, null));
            return this;
        }

        public Builder ruleHeader(
            @Nullable VisualTexture badge,
            Component title,
            @Nullable Component pill,
            int pillColor
        ) {
            blocks.add(new Block.RuleHeader(badge, title, pill, Tone.accent, pillColor));
            return this;
        }

        public Builder constraintList(@Nullable Component heading, List<ConstraintRow> rows, int maxVisible) {
            if (rows != null && !rows.isEmpty()) {
                blocks.add(new Block.ConstraintList(heading, rows, maxVisible));
            }
            return this;
        }

        public Builder text(Component text, Tone tone) {
            if (text != null && !text.getString().isEmpty()) {
                blocks.add(new Block.TextLine(text, tone == null ? Tone.secondary : tone, null));
            }
            return this;
        }

        public Builder text(String text, Tone tone) {
            return text == null || text.isEmpty() ? this : text(Component.literal(text), tone);
        }

        public Builder keyValue(Component key, Component value, Tone tone) {
            blocks.add(new Block.KeyValue(key, value, tone == null ? Tone.primary : tone, null));
            return this;
        }

        public Builder keyValue(String key, String value, Tone tone) {
            return keyValue(Component.literal(key), Component.literal(value), tone);
        }

        public Builder keyValue(Component key, Component value, int color) {
            blocks.add(new Block.KeyValue(key, value, Tone.primary, color));
            return this;
        }

        public Builder pills(List<Pill> pills) {
            if (pills != null && !pills.isEmpty()) {
                blocks.add(new Block.MetricPills(pills));
            }
            return this;
        }

        public Builder pills(Pill... pills) {
            if (pills != null && pills.length > 0) {
                blocks.add(new Block.MetricPills(List.of(pills)));
            }
            return this;
        }

        public Builder meter(Component label, double fraction, Component readout, Tone tone) {
            blocks.add(new Block.Meter(label, fraction, readout, tone == null ? Tone.accent : tone, null));
            return this;
        }

        public Builder meter(String label, double fraction, String readout, Tone tone) {
            return meter(Component.literal(label), fraction, Component.literal(readout), tone);
        }

        public Builder meter(Component label, double fraction, Component readout, int color) {
            blocks.add(new Block.Meter(label, fraction, readout, Tone.accent, color, false));
            return this;
        }

        public Builder framedMeter(Component label, double fraction, Component readout, Tone tone) {
            blocks.add(new Block.Meter(label, fraction, readout, tone == null ? Tone.accent : tone, null, true));
            return this;
        }

        public Builder itemFlow(@Nullable Component label, List<ItemBadge> inputs, List<ItemBadge> outputs) {
            if ((inputs != null && !inputs.isEmpty()) || (outputs != null && !outputs.isEmpty())) {
                blocks.add(new Block.ItemFlow(label, inputs, outputs));
            }
            return this;
        }

        public Builder itemList(@Nullable Component heading, List<ItemEntry> entries, int maxVisible) {
            if (entries != null && !entries.isEmpty()) {
                blocks.add(new Block.ItemList(heading, entries, maxVisible));
            }
            return this;
        }

        public Builder recipeFlowRows(@Nullable Component heading, List<RecipeRow> rows, int maxVisible) {
            return recipeFlowRows(heading, rows, maxVisible, null);
        }

        public Builder recipeFlowRows(
            @Nullable Component heading,
            List<RecipeRow> rows,
            int maxVisible,
            @Nullable RecipeFlowInteraction interaction
        ) {
            if (rows != null && !rows.isEmpty()) {
                blocks.add(new Block.RecipeFlowRows(heading, rows, maxVisible, interaction));
            }
            return this;
        }

        public Builder itemGrid(
            @Nullable Component heading,
            List<? extends ContentStack<?, ?>> items,
            int maxColumns,
            int maxRows,
            int activeIndex,
            @Nullable GridInteraction interaction
        ) {
            return itemGrid(heading, items, maxColumns, maxRows, activeIndex, Set.of(), interaction);
        }

        public Builder itemGrid(
            @Nullable Component heading,
            List<? extends ContentStack<?, ?>> items,
            int maxColumns,
            int maxRows,
            int activeIndex,
            Set<Integer> excludedIndices,
            @Nullable GridInteraction interaction
        ) {
            if (items != null && !items.isEmpty()) {
                List<ContentStack<?, ?>> copy = new ArrayList<>(items.size());
                for (ContentStack<?, ?> item : items) {
                    if (item != null && !item.isEmpty()) {
                        copy.add(item);
                    }
                }
                if (!copy.isEmpty()) {
                    blocks.add(
                        new Block.ItemGrid(heading, copy, maxColumns, maxRows, activeIndex, excludedIndices, interaction)
                    );
                }
            }
            return this;
        }

        public Builder itemGrid(
            @Nullable Component heading,
            List<? extends ContentStack<?, ?>> items,
            @Nullable GridInteraction interaction
        ) {
            return itemGrid(heading, items, 10, 4, -1, interaction);
        }

        public Builder numberSlider(
            @Nullable Component heading,
            double min,
            double max,
            double step,
            boolean logarithmic,
            @Nullable Component unitSuffix,
            List<SliderPreset> presets,
            Tone tone,
            @Nullable NumberSliderInteraction interaction
        ) {
            blocks.add(
                new Block.NumberSlider(heading, min, max, step, logarithmic, unitSuffix, presets, tone, interaction)
            );
            return this;
        }

        public Builder footer(Component hint) {
            if (hint != null && !hint.getString().isEmpty()) {
                blocks.add(new Block.FooterHint(hint));
            }
            return this;
        }

        public Builder footer(String hint) {
            return hint == null || hint.isEmpty() ? this : footer(Component.literal(hint));
        }

        public OreUiRichTooltip build() {
            return new OreUiRichTooltip(
                title,
                dynamicTitle,
                subtitle,
                iconStack,
                iconContent,
                iconPresentationContext,
                iconVisualIndex,
                iconTexture,
                badge,
                dynamicBadge,
                accentTone,
                explicitAccent,
                pinnable,
                blocks
            );
        }
    }
}
