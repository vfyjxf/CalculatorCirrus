package dev.vfyjxf.cirrus.recipe.handler;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.machine.ItemMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntryRenderer;
import dev.vfyjxf.cirrus.content.renderer.ItemStackRenderer;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import net.minecraft.network.chat.Component;

import java.util.Objects;
import java.util.Optional;

public final class ItemMachineEntryRenderer implements MachineEntryRenderer<ItemMachineEntry> {

    public static final ItemMachineEntryRenderer instance = new ItemMachineEntryRenderer();

    private ItemMachineEntryRenderer() {}

    @Override
    public void submit(
        ContentRenderBatch batch,
        ItemMachineEntry entry,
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
    public Tooltip getTooltip(ItemMachineEntry entry, TooltipContext context) {
        Tooltip tooltip = ItemStackRenderer.instance.getTooltip(entry.machineStack().value(), context);
        return Objects.requireNonNull(tooltip);
    }

    @Override
    public Component getName(ItemMachineEntry entry) {
        return ItemStackRenderer.instance.getName(entry.machineStack().value());
    }

    @Override
    public Optional<ContentStack<?, ?>> representativeStack(ItemMachineEntry entry) {
        return entry.isEmpty() ? Optional.empty() : Optional.of(entry.machineStack());
    }
}
