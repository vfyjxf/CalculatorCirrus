package dev.vfyjxf.cirrus.integration.mekanism;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.vfyjxf.cirrus.api.content.render.BatchableStackRenderer;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

public final class ChemicalStackRenderer implements BatchableStackRenderer<Chemical, ChemicalStack> {

    public static final ChemicalStackRenderer instance = new ChemicalStackRenderer();

    private ChemicalStackRenderer() {}

    @Override
    public void render(GuiGraphics graphics, ChemicalStack stack, int width, int height, float delta) {
        renderBase(graphics, stack, width, height, delta);
        decorate(graphics, stack, width, height, delta);
    }

    @Override
    public void render(
        GuiGraphics graphics,
        ContentStack<Chemical, ChemicalStack> stack,
        int width,
        int height,
        float delta
    ) {
        renderBase(graphics, stack, width, height, delta);
        decorate(graphics, stack, width, height, delta);
    }

    @Override
    public void renderBase(GuiGraphics graphics, ChemicalStack stack, int width, int height, float delta) {
        renderBaseAt(graphics, stack, 0, 0, width, height, delta);
    }

    @Override
    public void renderBaseAt(
        GuiGraphics graphics,
        ChemicalStack stack,
        int x,
        int y,
        int width,
        int height,
        float delta
    ) {
        ChemicalVisual visual = visualFor(stack);
        if (visual == null) {
            return;
        }
        RenderSystem.setShaderTexture(0, InventoryMenu.BLOCK_ATLAS);
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
        Matrix4f matrix = graphics.pose().last().pose();
        BufferBuilder buffer = Tesselator.getInstance()
                .begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        addQuad(buffer, matrix, visual, x, y, width, height);
        BufferUploader.drawWithShader(buffer.buildOrThrow());
    }

    @Override
    public void renderBase(
        GuiGraphics graphics,
        ContentStack<Chemical, ChemicalStack> stack,
        int width,
        int height,
        float delta
    ) {
        if (stack.isEmpty()) {
            return;
        }
        renderBase(graphics, stack.value(), width, height, delta);
    }

    @Override
    public void renderBaseBatch(
        GuiGraphics graphics,
        List<BatchableStackRenderer.Entry<Chemical, ChemicalStack>> entries,
        float delta
    ) {
        renderBaseBatch(graphics, entries, delta, null);
    }

    @Override
    public @Nullable Object createBatchContext() {
        return new BatchContext();
    }

    @Override
    public void renderBaseBatch(
        GuiGraphics graphics,
        List<BatchableStackRenderer.Entry<Chemical, ChemicalStack>> entries,
        float delta,
        @Nullable Object context
    ) {
        BatchContext batchContext = context instanceof BatchContext typed ? typed : new BatchContext();
        batchContext.begin(graphics);
        BufferBuilder buffer = Objects.requireNonNull(batchContext.buffer());
        Matrix4f matrix = Objects.requireNonNull(batchContext.matrix());
        for (BatchableStackRenderer.Entry<Chemical, ChemicalStack> entry : entries) {
            ContentStack<Chemical, ChemicalStack> stack = entry.stack();
            if (stack.isEmpty()) {
                continue;
            }
            ChemicalVisual visual = visualFor(stack.value());
            if (visual == null) {
                continue;
            }
            addQuad(buffer, matrix, visual, entry.x(), entry.y(), entry.width(), entry.height());
        }
        batchContext.flush();
    }

    private static @Nullable ChemicalVisual visualFor(ChemicalStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        Chemical chemical = stack.getChemical();
        TextureAtlasSprite sprite = Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS)
                .apply(chemical.getIcon());
        if (sprite.atlasLocation() == MissingTextureAtlasSprite.getLocation()) {
            return null;
        }
        int tint = chemical.getTint();
        return new ChemicalVisual(
            sprite,
            ((tint >> 16) & 0xFF) / 255.0F,
            ((tint >> 8) & 0xFF) / 255.0F,
            (tint & 0xFF) / 255.0F,
            1.0F
        );
    }

    private static void addQuad(
        BufferBuilder buffer,
        Matrix4f matrix,
        ChemicalVisual visual,
        int x,
        int y,
        int width,
        int height
    ) {
        TextureAtlasSprite sprite = visual.sprite();
        float uMin = sprite.getU0();
        float uMax = sprite.getU1();
        float vMin = sprite.getV0();
        float vMax = sprite.getV1();
        buffer.addVertex(matrix, x, y, 0).setColor(visual.red(), visual.green(), visual.blue(), visual.alpha())
                .setUv(uMin, vMin);
        buffer.addVertex(matrix, x, y + height, 0).setColor(visual.red(), visual.green(), visual.blue(), visual.alpha())
                .setUv(uMin, vMax);
        buffer.addVertex(matrix, x + width, y + height, 0)
                .setColor(visual.red(), visual.green(), visual.blue(), visual.alpha()).setUv(uMax, vMax);
        buffer.addVertex(matrix, x + width, y, 0).setColor(visual.red(), visual.green(), visual.blue(), visual.alpha())
                .setUv(uMax, vMin);
    }

    private record ChemicalVisual(TextureAtlasSprite sprite, float red, float green, float blue, float alpha) {}

    @Override
    public void decorate(GuiGraphics graphics, ChemicalStack stack, int width, int height, float delta) {}

    @Override
    public void decorate(
        GuiGraphics graphics,
        ContentStack<Chemical, ChemicalStack> stack,
        int width,
        int height,
        float delta
    ) {}

    @Override
    public void decorateAt(
        GuiGraphics graphics,
        ChemicalStack stack,
        int x,
        int y,
        int width,
        int height,
        float delta
    ) {}

    @Override
    public void decorateBatch(
        GuiGraphics graphics,
        List<BatchableStackRenderer.Entry<Chemical, ChemicalStack>> entries,
        float delta
    ) {}

    @Override
    public void decorateBatch(
        GuiGraphics graphics,
        List<BatchableStackRenderer.Entry<Chemical, ChemicalStack>> entries,
        float delta,
        @Nullable Object context
    ) {}

    private static final class BatchContext {
        private @Nullable BufferBuilder buffer;
        private @Nullable Matrix4f matrix;

        private void begin(GuiGraphics graphics) {
            buffer = null;
            matrix = null;
            RenderSystem.setShaderTexture(0, InventoryMenu.BLOCK_ATLAS);
            RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
            matrix = graphics.pose().last().pose();
            buffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        }

        private @Nullable BufferBuilder buffer() {
            return buffer;
        }

        private @Nullable Matrix4f matrix() {
            return matrix;
        }

        private void flush() {
            if (buffer != null) {
                BufferUploader.drawWithShader(buffer.buildOrThrow());
                buffer = null;
                matrix = null;
            }
        }
    }

    @Override
    public Font getFont(ChemicalStack stack, Minecraft minecraft) {
        return minecraft.font;
    }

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
