package dev.vfyjxf.cirrus.recipe.handler;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.render.StackRenderer;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntryRenderer;
import dev.vfyjxf.cirrus.api.recipe.machine.StackMachineEntry;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import net.minecraft.network.chat.Component;

import java.util.Objects;
import java.util.Optional;

/**
 * Unified {@link MachineEntryRenderer} for generic {@link StackMachineEntry} machines, delegating
 * rendering, tooltips, and names to the registered {@link StackRenderer} for the backing stack.
 */
public final class StackMachineEntryRenderer implements MachineEntryRenderer<StackMachineEntry> {

    public static final StackMachineEntryRenderer instance = new StackMachineEntryRenderer();

    private StackMachineEntryRenderer() {}

    @Override
    public void submit(
        ContentRenderBatch batch,
        StackMachineEntry entry,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (entry.isEmpty()) {
            return;
        }
        batch.submitStack(entry.machineStack(), x, y, width, height, options);
    }

    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public Tooltip getTooltip(StackMachineEntry entry, TooltipContext context) {
        ContentStack stack = entry.machineStack();
        if (stack.isEmpty()) {
            return Tooltip.create();
        }
        StackRenderer renderer = StackRenderer.getStackRenderer(stack);
        return Objects.requireNonNull(renderer.getTooltip(stack.value(), context));
    }

    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public Component getName(StackMachineEntry entry) {
        ContentStack stack = entry.machineStack();
        if (stack.isEmpty()) {
            return Component.empty();
        }
        StackRenderer renderer = StackRenderer.getStackRenderer(stack);
        return renderer.getName(stack.value());
    }

    @Override
    public Optional<ContentStack<?, ?>> representativeStack(StackMachineEntry entry) {
        return entry.isEmpty() ? Optional.empty() : Optional.of(entry.machineStack());
    }
}
