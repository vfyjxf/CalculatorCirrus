package dev.vfyjxf.cirrus.integration.mekanism;

import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.render.StackRenderer;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;

public final class ChemicalStackRenderer implements StackRenderer<Chemical, ChemicalStack> {

    public static final ChemicalStackRenderer instance = new ChemicalStackRenderer();
    private static @Nullable TextureAtlas cachedBlockAtlas;
    private static final Map<Chemical, ChemicalVisual> visualCache = new IdentityHashMap<>();

    private ChemicalStackRenderer() {}

    @Override
    public void submit(
        ContentRenderBatch batch,
        ContentStack<Chemical, ChemicalStack> stack,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (stack.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        ChemicalStack value = stack.value();
        if (value.isEmpty()) {
            return;
        }
        if (options.drawBase()) {
            ChemicalVisual visual = visualFor(value);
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

    private static @Nullable ChemicalVisual visualFor(ChemicalStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        Chemical chemical = stack.getChemical();
        Minecraft mc = Minecraft.getInstance();
        TextureAtlas atlas = mc.getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS);
        if (atlas != cachedBlockAtlas) {
            cachedBlockAtlas = atlas;
            visualCache.clear();
        }
        ChemicalVisual cached = visualCache.get(chemical);
        if (cached != null) {
            return cached;
        }
        TextureAtlasSprite sprite = atlas.getSprite(chemical.getIcon());
        if (sprite.atlasLocation() == MissingTextureAtlasSprite.getLocation()) {
            return null;
        }
        int argb = 0xFF000000 | (chemical.getTint() & 0x00FFFFFF);
        ChemicalVisual visual = new ChemicalVisual(sprite, argb);
        visualCache.put(chemical, visual);
        return visual;
    }

    private record ChemicalVisual(TextureAtlasSprite sprite, int argb) {}

    @Override
    public Tooltip getTooltip(ChemicalStack stack, TooltipContext context) {
        Tooltip tooltip = Tooltip.create();
        if (stack.isEmpty()) {
            return tooltip;
        }
        tooltip.add(stack.getTextComponent());
        if (context.flag().isAdvanced()) {
            ResourceLocation id = MekanismAPI.CHEMICAL_REGISTRY.getKey(stack.getChemical());
            if (id != null) {
                tooltip.add(Component.literal(id.toString()).withStyle(ChatFormatting.DARK_GRAY));
            }
        }
        return tooltip;
    }

    @Override
    public Component getName(ChemicalStack stack) {
        return stack.getTextComponent();
    }
}
