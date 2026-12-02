package dev.vfyjxf.cirrus.content.renderer;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.render.StackRenderer;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;

public class FluidStackRenderer implements StackRenderer<Fluid, FluidStack> {

    public static final FluidStackRenderer instance = new FluidStackRenderer();
    private static @Nullable TextureAtlas cachedBlockAtlas;
    private static final Map<Fluid, FluidVisual> visualCache = new IdentityHashMap<>();

    private FluidStackRenderer() {}

    @Override
    public void submit(
        ContentRenderBatch batch,
        ContentStack<Fluid, FluidStack> stack,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (stack.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        FluidStack value = stack.value();
        if (value.isEmpty()) {
            return;
        }
        if (options.drawBase()) {
            FluidVisual visual = visualFor(value);
            if (visual != null) {
                int argb = RenderOptions.multiplyColor(visual.argb(), options.tintColor());
                batch.atlasSprite(
                    InventoryMenu.BLOCK_ATLAS,
                    visual.sprite(),
                    x,
                    y,
                    width,
                    height,
                    argb,
                    options.zOffset()
                );
            }
        }
        if (options.drawCount()) {
            String countLabel = options.resolveCountLabel(stack.amount(), ignored -> "");
            if (!countLabel.isEmpty()) {
                int textColor = RenderOptions.multiplyColor(0xFFFFFFFF, options.tintColor());
                batch.slotCountText(countLabel, x, y, width, height, null, textColor, true);
            }
        }
    }

    private static @Nullable FluidVisual visualFor(FluidStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        Fluid fluid = stack.getFluid();
        Minecraft mc = Minecraft.getInstance();
        TextureAtlas atlas = mc.getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS);
        if (atlas != cachedBlockAtlas) {
            cachedBlockAtlas = atlas;
            visualCache.clear();
        }
        FluidVisual cached = visualCache.get(fluid);
        if (cached != null) {
            return cached;
        }
        IClientFluidTypeExtensions extension = IClientFluidTypeExtensions.of(fluid);
        TextureAtlasSprite sprite = atlas.getSprite(extension.getStillTexture());
        if (sprite.atlasLocation() == MissingTextureAtlasSprite.getLocation()) {
            return null;
        }
        FluidVisual visual = new FluidVisual(sprite, extension.getTintColor());
        visualCache.put(fluid, visual);
        return visual;
    }

    private record FluidVisual(TextureAtlasSprite sprite, int argb) {}

    @Override
    public Tooltip getTooltip(FluidStack stack, TooltipContext context) {
        Tooltip tooltip = Tooltip.create();
        Fluid fluid = stack.getFluid();
        if (fluid.isSame(Fluids.EMPTY)) {
            return tooltip;
        }
        tooltip.add(stack.getHoverName());
        if (context.flag().isAdvanced()) {
            ResourceLocation resourceLocation = BuiltInRegistries.FLUID.getKey(fluid);
            ResourceLocation defaultResourceLocation = BuiltInRegistries.FLUID.getDefaultKey();
            if (resourceLocation != defaultResourceLocation) {
                MutableComponent advancedId = Component.literal(resourceLocation.toString())
                        .withStyle(ChatFormatting.DARK_GRAY);
                tooltip.add(advancedId);
            }
        }
        return tooltip;
    }

    @Override
    public Component getName(FluidStack stack) {
        return stack.getHoverName();
    }
}
