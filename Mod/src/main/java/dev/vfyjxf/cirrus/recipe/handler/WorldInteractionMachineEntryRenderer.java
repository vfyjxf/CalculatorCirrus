package dev.vfyjxf.cirrus.recipe.handler;

import dev.vfyjxf.cirrus.api.recipe.machine.MachineEntryRenderer;
import dev.vfyjxf.cirrus.api.recipe.machine.WorldInteractionMachineEntry;
import dev.vfyjxf.cirrus.content.renderer.ItemStackRenderer;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;

public final class WorldInteractionMachineEntryRenderer implements MachineEntryRenderer<WorldInteractionMachineEntry> {

    public static final WorldInteractionMachineEntryRenderer instance = new WorldInteractionMachineEntryRenderer();

    private WorldInteractionMachineEntryRenderer() {}

    @Override
    public void render(WorldInteractionMachineEntry entry, GuiGraphics graphics, int width, int height, float delta) {
        entry.iconStack().ifPresent(
            icon -> ItemStackRenderer.instance.render(graphics, icon, width, height, delta)
        );
    }

    @Override
    public Tooltip getTooltip(WorldInteractionMachineEntry entry) {
        Tooltip tooltip = Tooltip.create().add(entry.displayName());
        entry.interactionHint().ifPresent(hint -> tooltip.add(hint.copy().withStyle(ChatFormatting.GRAY)));
        return tooltip;
    }
}
