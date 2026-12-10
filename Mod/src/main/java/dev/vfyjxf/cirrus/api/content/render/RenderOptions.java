package dev.vfyjxf.cirrus.api.content.render;

import org.jspecify.annotations.Nullable;

import java.util.function.LongFunction;

/**
 * Fine-grained, immutable per-submission rendering controls shared across {@link ContentRenderer},
 * {@link StackRenderer}, {@link dev.vfyjxf.cirrus.api.recipe.content.RecipeContentRenderer}, and
 * {@link dev.vfyjxf.cirrus.api.recipe.machine.MachineEntryRenderer}.
 *
 * <p>Use the static presets ({@link #baseOnly}, {@link #decorated}, {@link #countOnly},
 * {@link #overlayOnly}) on hot paths to avoid per-item allocations, or customize individual flags
 * via the fluent {@code with*} methods or {@link #builder()}.
 */
public record RenderOptions(
    boolean drawBase,
    boolean drawCount,
    boolean drawOverlay,
    boolean drawCustomDecorators,
    @Nullable String countLabelOverride,
    @Nullable LongFunction<String> countFormatter,
    int tintColor,
    float zOffset,
    boolean fastFlatModels,
    int visualIndex
) {

    /** Renders only the base visual (item model / fluid sprite / icon) with zero decorations. */
    public static final RenderOptions baseOnly = new RenderOptions(
        true,
        false,
        false,
        false,
        null,
        null,
        0xFFFFFFFF,
        0.0f,
        true,
        -1
    );

    /** Renders the base visual plus standard count, bars/cooldowns, and custom item decorators. */
    public static final RenderOptions decorated = new RenderOptions(
        true,
        true,
        true,
        true,
        null,
        null,
        0xFFFFFFFF,
        0.0f,
        true,
        -1
    );

    /** Alias for {@link #decorated}. */
    public static final RenderOptions defaults = decorated;

    /** Renders the base visual plus count text only (suppresses bars, cooldowns, and custom decorators). */
    public static final RenderOptions countOnly = new RenderOptions(
        true,
        true,
        false,
        false,
        null,
        null,
        0xFFFFFFFF,
        0.0f,
        true,
        -1
    );

    /** Renders only decorations/overlays without drawing the base visual. */
    public static final RenderOptions overlayOnly = new RenderOptions(
        false,
        true,
        true,
        true,
        null,
        null,
        0xFFFFFFFF,
        0.0f,
        true,
        -1
    );

    public boolean hasAnyDecoration() {
        return drawCount || drawOverlay || drawCustomDecorators;
    }

    public boolean hasExplicitVisualIndex() {
        return visualIndex >= 0;
    }

    /**
     * Resolves the count label to render for {@code amount}:
     * <ol>
     *   <li>If {@link #countLabelOverride} is non-null, returns it verbatim (empty suppresses text).</li>
     *   <li>Otherwise uses {@link #countFormatter} if provided, else {@code fallbackFormatter}.</li>
     * </ol>
     */
    public String resolveCountLabel(long amount, LongFunction<String> fallbackFormatter) {
        if (countLabelOverride != null) {
            return countLabelOverride;
        }
        LongFunction<String> formatter = countFormatter != null ? countFormatter : fallbackFormatter;
        return formatter.apply(amount);
    }

    public RenderOptions withoutDecorations() {
        if (!drawCount && !drawOverlay && !drawCustomDecorators) {
            return this;
        }
        if (drawBase && tintColor == 0xFFFFFFFF && zOffset == 0.0f && fastFlatModels && visualIndex < 0) {
            return baseOnly;
        }
        return new RenderOptions(
            drawBase,
            false,
            false,
            false,
            null,
            null,
            tintColor,
            zOffset,
            fastFlatModels,
            visualIndex
        );
    }

    public RenderOptions withDrawBase(boolean drawBase) {
        return this.drawBase == drawBase
                ? this
                : new RenderOptions(
                    drawBase,
                    drawCount,
                    drawOverlay,
                    drawCustomDecorators,
                    countLabelOverride,
                    countFormatter,
                    tintColor,
                    zOffset,
                    fastFlatModels,
                    visualIndex
                );
    }

    public RenderOptions withDrawCount(boolean drawCount) {
        return this.drawCount == drawCount
                ? this
                : new RenderOptions(
                    drawBase,
                    drawCount,
                    drawOverlay,
                    drawCustomDecorators,
                    countLabelOverride,
                    countFormatter,
                    tintColor,
                    zOffset,
                    fastFlatModels,
                    visualIndex
                );
    }

    public RenderOptions withDrawOverlay(boolean drawOverlay) {
        return this.drawOverlay == drawOverlay
                ? this
                : new RenderOptions(
                    drawBase,
                    drawCount,
                    drawOverlay,
                    drawCustomDecorators,
                    countLabelOverride,
                    countFormatter,
                    tintColor,
                    zOffset,
                    fastFlatModels,
                    visualIndex
                );
    }

    public RenderOptions withDrawCustomDecorators(boolean drawCustomDecorators) {
        return this.drawCustomDecorators == drawCustomDecorators
                ? this
                : new RenderOptions(
                    drawBase,
                    drawCount,
                    drawOverlay,
                    drawCustomDecorators,
                    countLabelOverride,
                    countFormatter,
                    tintColor,
                    zOffset,
                    fastFlatModels,
                    visualIndex
                );
    }

    public RenderOptions withCountLabel(@Nullable String label) {
        return new RenderOptions(
            drawBase,
            label != null && !label.isEmpty(),
            drawOverlay,
            drawCustomDecorators,
            label,
            countFormatter,
            tintColor,
            zOffset,
            fastFlatModels,
            visualIndex
        );
    }

    public RenderOptions withCountFormatter(@Nullable LongFunction<String> formatter) {
        return new RenderOptions(
            drawBase,
            true,
            drawOverlay,
            drawCustomDecorators,
            null,
            formatter,
            tintColor,
            zOffset,
            fastFlatModels,
            visualIndex
        );
    }

    public RenderOptions withTint(int argb) {
        return this.tintColor == argb
                ? this
                : new RenderOptions(
                    drawBase,
                    drawCount,
                    drawOverlay,
                    drawCustomDecorators,
                    countLabelOverride,
                    countFormatter,
                    argb,
                    zOffset,
                    fastFlatModels,
                    visualIndex
                );
    }

    public RenderOptions withAlpha(float alpha) {
        int a = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
        return withTint((a << 24) | (tintColor & 0x00FFFFFF));
    }

    public RenderOptions withZOffset(float zOffset) {
        return Float.compare(this.zOffset, zOffset) == 0
                ? this
                : new RenderOptions(
                    drawBase,
                    drawCount,
                    drawOverlay,
                    drawCustomDecorators,
                    countLabelOverride,
                    countFormatter,
                    tintColor,
                    zOffset,
                    fastFlatModels,
                    visualIndex
                );
    }

    public RenderOptions withFastFlatModels(boolean fastFlatModels) {
        return this.fastFlatModels == fastFlatModels
                ? this
                : new RenderOptions(
                    drawBase,
                    drawCount,
                    drawOverlay,
                    drawCustomDecorators,
                    countLabelOverride,
                    countFormatter,
                    tintColor,
                    zOffset,
                    fastFlatModels,
                    visualIndex
                );
    }

    public RenderOptions withVisualIndex(int visualIndex) {
        return this.visualIndex == visualIndex
                ? this
                : new RenderOptions(
                    drawBase,
                    drawCount,
                    drawOverlay,
                    drawCustomDecorators,
                    countLabelOverride,
                    countFormatter,
                    tintColor,
                    zOffset,
                    fastFlatModels,
                    visualIndex
                );
    }

    public static int multiplyColor(int base, int tint) {
        if (tint == 0xFFFFFFFF) {
            return base;
        }
        int a = (((base >>> 24) & 0xFF) * ((tint >>> 24) & 0xFF) + 127) / 255;
        int r = (((base >>> 16) & 0xFF) * ((tint >>> 16) & 0xFF) + 127) / 255;
        int g = (((base >>> 8) & 0xFF) * ((tint >>> 8) & 0xFF) + 127) / 255;
        int b = ((base & 0xFF) * (tint & 0xFF) + 127) / 255;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private boolean drawBase = true;
        private boolean drawCount = true;
        private boolean drawOverlay = true;
        private boolean drawCustomDecorators = true;
        private @Nullable String countLabelOverride;
        private @Nullable LongFunction<String> countFormatter;
        private int tintColor = 0xFFFFFFFF;
        private float zOffset;
        private boolean fastFlatModels = true;
        private int visualIndex = -1;

        private Builder() {}

        public Builder baseOnly() {
            this.drawBase = true;
            this.drawCount = false;
            this.drawOverlay = false;
            this.drawCustomDecorators = false;
            return this;
        }

        public Builder drawBase(boolean drawBase) {
            this.drawBase = drawBase;
            return this;
        }

        public Builder drawCount(boolean drawCount) {
            this.drawCount = drawCount;
            return this;
        }

        public Builder drawOverlay(boolean drawOverlay) {
            this.drawOverlay = drawOverlay;
            return this;
        }

        public Builder drawCustomDecorators(boolean drawCustomDecorators) {
            this.drawCustomDecorators = drawCustomDecorators;
            return this;
        }

        public Builder countLabel(@Nullable String label) {
            this.countLabelOverride = label;
            this.drawCount = label != null && !label.isEmpty();
            return this;
        }

        public Builder countFormatter(@Nullable LongFunction<String> formatter) {
            this.countFormatter = formatter;
            this.countLabelOverride = null;
            this.drawCount = true;
            return this;
        }

        public Builder tintColor(int argb) {
            this.tintColor = argb;
            return this;
        }

        public Builder alpha(float alpha) {
            int a = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
            this.tintColor = (a << 24) | (this.tintColor & 0x00FFFFFF);
            return this;
        }

        public Builder zOffset(float zOffset) {
            this.zOffset = zOffset;
            return this;
        }

        public Builder fastFlatModels(boolean fastFlatModels) {
            this.fastFlatModels = fastFlatModels;
            return this;
        }

        public Builder visualIndex(int visualIndex) {
            this.visualIndex = visualIndex;
            return this;
        }

        public RenderOptions build() {
            return new RenderOptions(
                drawBase,
                drawCount,
                drawOverlay,
                drawCustomDecorators,
                countLabelOverride,
                countFormatter,
                tintColor,
                zOffset,
                fastFlatModels,
                visualIndex
            );
        }
    }
}
