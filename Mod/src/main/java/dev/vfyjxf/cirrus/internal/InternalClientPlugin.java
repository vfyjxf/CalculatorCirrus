package dev.vfyjxf.cirrus.internal;

import dev.vfyjxf.cirrus.api.CirrusTypes;
import dev.vfyjxf.cirrus.api.content.ui.ContentTypePresentation;
import dev.vfyjxf.cirrus.api.content.ui.PresentationGroups;
import dev.vfyjxf.cirrus.api.plugin.ClientCirrusPlugin;
import dev.vfyjxf.cirrus.api.recipe.machine.EmptyMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.ItemMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.StackMachineEntry;
import dev.vfyjxf.cirrus.api.recipe.machine.WorldInteractionMachineEntry;
import dev.vfyjxf.cirrus.api.register.ContentPresentationRegister;
import dev.vfyjxf.cirrus.api.register.ContentRendererRegister;
import dev.vfyjxf.cirrus.api.register.ExecutionDriverRegister;
import dev.vfyjxf.cirrus.api.register.MachineEntryRendererRegister;
import dev.vfyjxf.cirrus.api.register.StepCardRegister;
import dev.vfyjxf.cirrus.api.ui.card.StepCardRegistry;
import dev.vfyjxf.cirrus.content.renderer.FluidStackRenderer;
import dev.vfyjxf.cirrus.content.renderer.ItemStackRenderer;
import dev.vfyjxf.cirrus.content.ui.BuiltinContentPresentations;
import dev.vfyjxf.cirrus.recipe.execution.driver.slot.CraftingTableExecutionDriver;
import dev.vfyjxf.cirrus.recipe.execution.driver.slot.PlayerInventoryCraftingExecutionDriver;
import dev.vfyjxf.cirrus.recipe.handler.EmptyMachineEntryRenderer;
import dev.vfyjxf.cirrus.recipe.handler.ItemMachineEntryRenderer;
import dev.vfyjxf.cirrus.recipe.handler.StackMachineEntryRenderer;
import dev.vfyjxf.cirrus.recipe.handler.WorldInteractionMachineEntryRenderer;
import dev.vfyjxf.cirrus.ui.workbench.value.BuiltinValuePresentations;
import dev.vfyjxf.cloudlib.api.plugin.ModPlugin;
import dev.vfyjxf.cloudlib.api.plugin.PluginMarker;
import dev.vfyjxf.cloudlib.api.util.Namespace;

@PluginMarker
public class InternalClientPlugin implements ClientCirrusPlugin, ModPlugin {

    @Override
    public Namespace pluginId() {
        return builtin;
    }

    @Override
    public void registerContentRenderer(ContentRendererRegister register) {
        register.registerRenderer(CirrusTypes.Contents.itemStack, ItemStackRenderer.instance);
        register.registerRenderer(CirrusTypes.Contents.fluidStack, FluidStackRenderer.instance);
    }

    @Override
    public void registerContentPresentation(ContentPresentationRegister register) {
        register.registerGroup(PresentationGroups.item);
        register.registerGroup(PresentationGroups.fluid);
        register.registerGroup(PresentationGroups.mixed);
        register.registerGroup(PresentationGroups.catalyst);
        register.registerGroup(PresentationGroups.value);
        register.registerGroup(PresentationGroups.unknown);
        register.registerContentType(CirrusTypes.Contents.item, ContentTypePresentation.standardSlot(PresentationGroups.item));
        register.registerContentType(CirrusTypes.Contents.fluidConst, ContentTypePresentation.standardSlot(PresentationGroups.fluid));
        register.registerValueType(CirrusTypes.Contents.energy, BuiltinValuePresentations.gaugeMeter());
        register.registerValueType(CirrusTypes.Contents.time, BuiltinValuePresentations.gaugeMeter());
        register.registerFallbackValueType(BuiltinValuePresentations.gaugeMeter());
        BuiltinContentPresentations.registerAll(register);
    }

    @Override
    public void registerStepCard(StepCardRegister register) {
        StepCardRegistry.registerBuiltinDefaults(register);
    }

    @Override
    public void registerHandlerEntryRenderer(MachineEntryRendererRegister register) {
        register.registerHandlerRenderer(EmptyMachineEntry.class, EmptyMachineEntryRenderer.instance);
        register.registerHandlerRenderer(ItemMachineEntry.class, ItemMachineEntryRenderer.instance);
        register.registerHandlerRenderer(StackMachineEntry.class, StackMachineEntryRenderer.instance);
        register.registerHandlerRenderer(WorldInteractionMachineEntry.class, WorldInteractionMachineEntryRenderer.instance);
    }

    @Override
    public void registerExecutionDriver(ExecutionDriverRegister register) {
        register.registerClient(CraftingTableExecutionDriver.selector, CraftingTableExecutionDriver::create);
        register.registerClient(
            PlayerInventoryCraftingExecutionDriver.selector,
            PlayerInventoryCraftingExecutionDriver::create
        );
    }
}
