package dev.vfyjxf.cirrus.api.recipe.machine;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.content.ClientContentApiImpl;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.util.Checks;
import net.minecraft.network.chat.Component;

import java.util.Optional;

/**
 * Batch-first renderer contract for {@link MachineEntry} implementations (item machines, generic
 * content-stack machines, world-interaction stations, and custom modded machine entries).
 *
 * <p>All rendering goes through {@link ContentRenderBatch} ({@link #submit},
 * {@link ContentRenderBatch#submitMachine}, or {@link ContentRenderBatch#render}).
 */
public interface MachineEntryRenderer<T extends MachineEntry> {

    @SuppressWarnings("unchecked")
    static <T extends MachineEntry> MachineEntryRenderer<T> getRenderer(T entry) {
        Checks.checkNotNull(entry, "entry");
        var type = entry.getClass();
        return (MachineEntryRenderer<T>) ClientContentApiImpl.instance().getHandlerEntryRenderer(type);
    }

    /**
     * Submits {@code entry} into a shared {@link ContentRenderBatch} alongside items, fluids,
     * recipe contents, and overlays without breaking batching.
     */
    void submit(
        ContentRenderBatch batch,
        T entry,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    );

    default void submit(ContentRenderBatch batch, T entry, int x, int y, int width, int height) {
        submit(batch, entry, x, y, width, height, RenderOptions.baseOnly);
    }

    Tooltip getTooltip(T entry, TooltipContext context);

    default Component getName(T entry) {
        return Component.literal(entry.canonicalKey());
    }

    /** Optional representative stack backing this machine's primary icon, if any. */
    default Optional<ContentStack<?, ?>> representativeStack(T entry) {
        return Optional.empty();
    }
}
