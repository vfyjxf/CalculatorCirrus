package dev.vfyjxf.cirrus.recipe.content.complex;

import dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer;
import dev.vfyjxf.cirrus.api.recipe.content.complex.CompoundContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DataComponentContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DifferenceComponent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.DurabilityContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.EnergyToolContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FallbackComplexContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.FluidContainerContent;
import dev.vfyjxf.cirrus.api.recipe.content.complex.IntersectionContent;
import dev.vfyjxf.cirrus.api.register.RecipeContentRendererRegister;

/**
 * Registers all built-in {@link dev.vfyjxf.cirrus.api.recipe.content.ComplexContentRenderer}
 * delegates. Shared by {@link dev.vfyjxf.cirrus.internal.InternalPlugin} and test bootstraps.
 */
public final class BuiltinComplexContentRenderers {

    private BuiltinComplexContentRenderers() {}

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void registerAll(RecipeContentRendererRegister register) {
        register.registerComplexRenderer(DurabilityContent.class, DurabilityComplexRenderer.instance);
        register.registerComplexRenderer(EnergyToolContent.class, EnergyToolComplexRenderer.instance);
        register.registerComplexRenderer(FluidContainerContent.class, FluidContainerComplexRenderer.instance);
        register.registerComplexRenderer(
            (Class) DataComponentContent.class,
            DataComponentComplexRenderer.instance
        );
        register.registerComplexRenderer(CompoundContent.class, CompoundComplexRenderer.instance);
        register.registerComplexRenderer(IntersectionContent.class, IntersectionComplexRenderer.instance);
        register.registerComplexRenderer(DifferenceComponent.class, DifferenceComplexRenderer.instance);
        register.registerComplexRenderer(
            FallbackComplexContent.class,
            (ComplexContentRenderer) FallbackComplexRenderer.instance
        );
        register.registerFallbackComplexRenderer(FallbackComplexRenderer.instance);
    }
}
