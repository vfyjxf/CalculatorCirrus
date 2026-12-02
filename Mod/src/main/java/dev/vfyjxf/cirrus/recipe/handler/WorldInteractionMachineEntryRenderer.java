package dev.vfyjxf.cirrus.recipe.handler;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntryRenderer;
import dev.vfyjxf.cirrus.api.recipe.machine.WorldInteractionMachineEntry;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.util.Optional;

public final class WorldInteractionMachineEntryRenderer implements MachineEntryRenderer<WorldInteractionMachineEntry> {

    public static final WorldInteractionMachineEntryRenderer instance = new WorldInteractionMachineEntryRenderer();

    private WorldInteractionMachineEntryRenderer() {}

    @Override
    public void submit(
        ContentRenderBatch batch,
        WorldInteractionMachineEntry entry,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        entry.iconStack().ifPresent(icon -> batch.submitStack(icon, x, y, width, height, options));
    }

    @Override
    public Tooltip getTooltip(WorldInteractionMachineEntry entry, TooltipContext context) {
        Tooltip tooltip = Tooltip.create().add(entry.displayName());
        entry.interactionHint().ifPresent(hint -> tooltip.add(hint.copy().withStyle(ChatFormatting.GRAY)));
        return tooltip;
    }

    @Override
    public Component getName(WorldInteractionMachineEntry entry) {
        return entry.displayName();
    }

    @Override
    public Optional<ContentStack<?, ?>> representativeStack(WorldInteractionMachineEntry entry) {
        return entry.iconStack().map(icon -> icon);
    }
}
