package dev.vfyjxf.cirrus.api.ui.card;

import dev.vfyjxf.cirrus.api.content.value.StackKey;
import dev.vfyjxf.cirrus.api.recipe.content.RecipeContent;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Rich, extensible visual tile contributed to a step card's scrollable extension rail
 * ({@link CardSurfaceMode#dagCardRail}) and full-detail inspector panel
 * ({@link CardSurfaceMode#inspectorDetail}).
 *
 * <p>Supports non-text graphical chips, real item/fluid/block slots (reusing
 * {@link dev.vfyjxf.cirrus.api.content.ui.ContentPresentationRegistry}), discrete tier steppers,
 * interactive action buttons, and arbitrary custom {@link SceneCanvas} renderers.
 */
public sealed interface CardExtensionTile {

    Namespace id();

    Component title();

    Component detail();

    int accentColor();

    /** Preferred column span (1 or 2) when rendered in {@link CardSurfaceMode#inspectorDetail}. */
    int inspectorColumnSpan();

    @Nullable
    Runnable onClick();

    @FunctionalInterface
    interface CustomTileRenderer {
        void render(
            SceneCanvas canvas,
            StepCardContext context,
            int x,
            int y,
            int width,
            int height,
            float alpha,
            boolean hovered
        );
    }

    /**
     * Compact graphical emblem + label + value (e.g. Cleanroom filter grid, Moon phase, Biome).
     */
    record IconChipTile(
        Namespace id,
        String iconGlyph,
        Component title,
        Component detail,
        int accentColor,
        int inspectorColumnSpan,
        @Nullable Runnable onClick
    ) implements CardExtensionTile {
        public IconChipTile {
            Objects.requireNonNull(id, "id");
            iconGlyph = iconGlyph == null ? "" : iconGlyph;
            Objects.requireNonNull(title, "title");
            detail = detail == null ? Component.empty() : detail;
            inspectorColumnSpan = Math.max(1, Math.min(2, inspectorColumnSpan));
        }

        public static IconChipTile of(Namespace id, String glyph, Component title, Component detail, int accentColor) {
            return new IconChipTile(id, glyph, title, detail, accentColor, 1, null);
        }
    }

    /**
     * Real Minecraft item/fluid/block condition slot paired with a label and value
     * (e.g. Nichrome Coil 3600K, Cryo Coolant 100 mB/s, Catalyst block).
     */
    record ContentSlotTile(
        Namespace id,
        StackKey resource,
        @Nullable RecipeContent sourceContent,
        long amount,
        Component title,
        Component detail,
        int accentColor,
        int inspectorColumnSpan,
        @Nullable Runnable onClick
    ) implements CardExtensionTile {
        public ContentSlotTile {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(resource, "resource");
            amount = Math.max(1L, amount);
            Objects.requireNonNull(title, "title");
            detail = detail == null ? Component.empty() : detail;
            inspectorColumnSpan = Math.max(1, Math.min(2, inspectorColumnSpan));
        }

        public static ContentSlotTile of(
            Namespace id,
            StackKey resource,
            long amount,
            Component title,
            Component detail,
            int accentColor
        ) {
            return new ContentSlotTile(id, resource, null, amount, title, detail, accentColor, 1, null);
        }
    }

    /**
     * Discrete multi-tier architectural stepper (e.g. voltage tiers LV..IV, coil tiers, altar tiers).
     */
    record TierStepperTile(
        Namespace id,
        Component title,
        Component detail,
        List<String> tiers,
        int activeIndex,
        int accentColor,
        int inspectorColumnSpan,
        @Nullable Runnable onClick
    ) implements CardExtensionTile {
        public TierStepperTile {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(title, "title");
            detail = detail == null ? Component.empty() : detail;
            tiers = tiers == null ? List.of() : List.copyOf(tiers);
            activeIndex = tiers.isEmpty() ? -1 : Math.max(0, Math.min(tiers.size() - 1, activeIndex));
            inspectorColumnSpan = Math.max(1, Math.min(2, inspectorColumnSpan));
        }
    }

    /**
     * Clickable external action button tile (e.g. AE2 Encode Pattern, Open Multiblock Preview).
     */
    record ActionTile(
        Namespace id,
        Component title,
        Component buttonLabel,
        int accentColor,
        int inspectorColumnSpan,
        Runnable onClick
    ) implements CardExtensionTile {
        public ActionTile {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(buttonLabel, "buttonLabel");
            Objects.requireNonNull(onClick, "onClick");
            inspectorColumnSpan = Math.max(1, Math.min(2, inspectorColumnSpan));
        }

        @Override
        public Component detail() {
            return buttonLabel;
        }
    }

    /**
     * Arbitrary custom {@link SceneCanvas} visual tile for third-party mod graphics.
     */
    record CustomCanvasTile(
        Namespace id,
        Component title,
        Component detail,
        int railPreferredWidth,
        int inspectorPreferredHeight,
        int accentColor,
        int inspectorColumnSpan,
        CustomTileRenderer renderer,
        @Nullable Runnable onClick
    ) implements CardExtensionTile {
        public CustomCanvasTile {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(title, "title");
            detail = detail == null ? Component.empty() : detail;
            railPreferredWidth = Math.max(24, railPreferredWidth);
            inspectorPreferredHeight = Math.max(20, inspectorPreferredHeight);
            inspectorColumnSpan = Math.max(1, Math.min(2, inspectorColumnSpan));
            Objects.requireNonNull(renderer, "renderer");
        }
    }
}
