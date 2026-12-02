package dev.vfyjxf.cirrus.recipe.handler;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.recipe.machine.EmptyMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntryRenderer;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import net.minecraft.network.chat.Component;

public class EmptyMachineEntryRenderer implements MachineEntryRenderer<EmptyMachineEntry> {

    public static final EmptyMachineEntryRenderer instance = new EmptyMachineEntryRenderer();

    private EmptyMachineEntryRenderer() {}

    @Override
    public void submit(
        ContentRenderBatch batch,
        EmptyMachineEntry entry,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {}

    @Override
    public Tooltip getTooltip(EmptyMachineEntry entry, TooltipContext context) {
        return Tooltip.create();
    }

    @Override
    public Component getName(EmptyMachineEntry entry) {
        return Component.empty();
    }
}
