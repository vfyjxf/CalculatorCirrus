package dev.vfyjxf.cirrus.content.renderer;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.vfyjxf.cirrus.api.content.render.BatchPassKey;
import dev.vfyjxf.cirrus.api.content.render.BatchRenderContext;
import dev.vfyjxf.cirrus.api.content.render.ContentRenderBatch;
import dev.vfyjxf.cirrus.api.content.render.RenderOptions;
import dev.vfyjxf.cirrus.api.content.render.RenderPass;
import dev.vfyjxf.cirrus.api.content.render.StackRenderer;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cirrus.mixin.ItemDecoratorHandlerAccessor;
import dev.vfyjxf.cirrus.util.NumberUtils;
import dev.vfyjxf.cloudlib.api.ui.tooltip.Tooltip;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipContext;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipEntry;
import dev.vfyjxf.cloudlib.api.ui.tooltip.TooltipLocator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.ChunkRenderTypeSet;
import net.neoforged.neoforge.client.ItemDecoratorHandler;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public class ItemStackRenderer implements StackRenderer<Item, ItemStack> {

    public static final ItemStackRenderer instance = new ItemStackRenderer();
    private static final float edgeTolerance = 1e-4f;
    private static final int blockVertexStrideInts = 8;
    private static final RandomSource modelInspectRandom = RandomSource.create(42L);
    private static @Nullable TextureAtlas cachedBlockAtlas;
    private static final Map<BakedModel, BakedModel> flatGuiModelCache = new IdentityHashMap<>();
    private static final Map<Item, DecoratorState> decoratorStateCache = new IdentityHashMap<>();

    private static final BatchPassKey<List<ResolvedModelEntry>> flatModelPass = new ModelPassKey(RenderPass.flatModel);
    private static final BatchPassKey<List<ResolvedModelEntry>> litModelPass = new ModelPassKey(RenderPass.litModel);
    private static final BatchPassKey<List<CustomModelEntry>> customModelPass = new BatchPassKey<>() {
        @Override
        public RenderPass pass() {
            return RenderPass.customModel;
        }

        @Override
        public List<CustomModelEntry> createState() {
            return new ArrayList<>(8);
        }

        @Override
        public void flush(BatchRenderContext context, List<CustomModelEntry> entries) {
            if (entries.isEmpty()) {
                return;
            }
            renderCustomModelPass(context.graphics(), entries);
        }

        @Override
        public void reset(List<CustomModelEntry> entries) {
            entries.clear();
        }
    };
    private static final BatchPassKey<List<PostDecoratorEntry>> postDecoratorPass = new BatchPassKey<>() {
        @Override
        public RenderPass pass() {
            return RenderPass.postDecorator;
        }

        @Override
        public List<PostDecoratorEntry> createState() {
            return new ArrayList<>(8);
        }

        @Override
        public void flush(BatchRenderContext context, List<PostDecoratorEntry> entries) {
            if (entries.isEmpty()) {
                return;
            }
            renderPostDecorators(context.graphics(), entries);
        }

        @Override
        public void reset(List<PostDecoratorEntry> entries) {
            entries.clear();
        }
    };

    private ItemStackRenderer() {}

    public static String countDecorationText(long amount) {
        return amount <= 1L ? "" : NumberUtils.toSuffix(amount);
    }

    @Override
    public String formatCount(ContentStack<Item, ItemStack> stack) {
        return countDecorationText(stack.amount());
    }

    @Override
    public void submit(
        ContentRenderBatch batch,
        ContentStack<Item, ItemStack> stack,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        if (stack.isEmpty() || width <= 0 || height <= 0) {
            return;
        }
        ItemStack value = stack.value();
        if (value.isEmpty()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (options.drawBase()) {
            submitBaseModel(batch, minecraft, value, x, y, width, height, options);
        }
        if (!options.hasAnyDecoration()) {
            return;
        }
        if (options.drawCount()) {
            String countLabel = options.resolveCountLabel(stack.amount(), ItemStackRenderer::countDecorationText);
            if (!countLabel.isEmpty()) {
                Font font = getFont(value, minecraft);
                int textColor = RenderOptions.multiplyColor(0xFFFFFFFF, options.tintColor());
                batch.slotCountText(countLabel, x, y, width, height, font, textColor, true);
            }
        }
        if (options.drawOverlay()) {
            submitOverlays(batch, minecraft, value, x, y, width, height, options.tintColor());
        }
        if (options.drawCustomDecorators()) {
            DecoratorState decorator = decoratorStateFor(value);
            if (decorator.hasCustomDecorators()) {
                batch.stateFor(postDecoratorPass)
                        .add(
                            new PostDecoratorEntry(
                                value,
                                x,
                                y,
                                width,
                                height,
                                getFont(value, minecraft),
                                decorator.handler()
                            )
                        );
            }
        }
    }

    private static void submitBaseModel(
        ContentRenderBatch batch,
        Minecraft minecraft,
        ItemStack value,
        int x,
        int y,
        int width,
        int height,
        RenderOptions options
    ) {
        ItemRenderer itemRenderer = minecraft.getItemRenderer();
        Level level = minecraft.level;
        syncModelCacheAtlas(minecraft);
        BakedModel model = itemRenderer.getModel(value, level, null, 0);
        if (model.isCustomRenderer()) {
            batch.stateFor(customModelPass)
                    .add(new CustomModelEntry(value, x, y, width, height, options.tintColor(), options.zOffset()));
        } else if (!model.usesBlockLight()) {
            BakedModel resolved = options.fastFlatModels() ? resolveFlatGuiModel(model) : model;
            batch.stateFor(flatModelPass)
                    .add(
                        new ResolvedModelEntry(
                            value,
                            resolved,
                            x,
                            y,
                            width,
                            height,
                            options.tintColor(),
                            options.zOffset()
                        )
                    );
        } else {
            batch.stateFor(litModelPass)
                    .add(
                        new ResolvedModelEntry(
                            value,
                            model,
                            x,
                            y,
                            width,
                            height,
                            options.tintColor(),
                            options.zOffset()
                        )
                    );
        }
    }

    private static void submitOverlays(
        ContentRenderBatch batch,
        Minecraft minecraft,
        ItemStack value,
        int x,
        int y,
        int width,
        int height,
        int tintColor
    ) {
        if (value.isBarVisible()) {
            int barWidth = value.getBarWidth();
            int barColor = value.getBarColor() | 0xFF000000;
            int bgColor = RenderOptions.multiplyColor(0xFF000000, tintColor);
            int fgColor = RenderOptions.multiplyColor(barColor, tintColor);
            if (width == 16 && height == 16) {
                batch.fill(RenderPass.overlay, x + 2, y + 13, 13, 2, bgColor);
                if (barWidth > 0) {
                    batch.fill(RenderPass.overlay, x + 2, y + 13, barWidth, 1, fgColor);
                }
            } else {
                float sx = width / 16.0F;
                float sy = height / 16.0F;
                int barX = x + Math.round(2.0F * sx);
                int barY = y + Math.round(13.0F * sy);
                int bgW = Math.max(1, Math.round(13.0F * sx));
                int bgH = Math.max(1, Math.round(2.0F * sy));
                int fillW = barWidth <= 0 ? 0 : Math.max(1, Math.round(barWidth * sx));
                int fillH = Math.max(1, Math.round(sy));
                batch.fill(RenderPass.overlay, barX, barY, bgW, bgH, bgColor);
                if (fillW > 0) {
                    batch.fill(RenderPass.overlay, barX, barY, fillW, fillH, fgColor);
                }
            }
        }
        LocalPlayer player = minecraft.player;
        if (player != null) {
            float partialTick = minecraft.getTimer().getGameTimeDeltaPartialTick(true);
            float cooldown = player.getCooldowns().getCooldownPercent(value.getItem(), partialTick);
            if (cooldown > 0.0F) {
                int top = y + Mth.floor(height * (1.0F - cooldown));
                int curtainH = Mth.ceil(height * cooldown);
                batch.fill(
                    RenderPass.overlay,
                    x,
                    top,
                    width,
                    curtainH,
                    RenderOptions.multiplyColor(Integer.MAX_VALUE, tintColor)
                );
            }
        }
    }

    private static DecoratorState decoratorStateFor(ItemStack value) {
        return decoratorStateCache.computeIfAbsent(value.getItem(), ignored -> {
            ItemDecoratorHandler handler = ItemDecoratorHandler.of(value); // NOPMD - NeoForge offers no public replacement for the internal decorator handler
            return new DecoratorState(handler, hasItemDecorators(handler));
        });
    }

    private static boolean hasItemDecorators(ItemDecoratorHandler handler) {
        return !((ItemDecoratorHandlerAccessor) (Object) handler).cirrusGetItemDecorators().isEmpty();
    }

    private static void renderModelPass(BatchRenderContext context, List<ResolvedModelEntry> entries) {
        GuiGraphics graphics = context.graphics();
        ItemRenderer itemRenderer = Minecraft.getInstance().getItemRenderer();
        MultiBufferSource bufferSource = context.bufferSource();
        PoseStack pose = graphics.pose();

        int activeTint = 0xFFFFFFFF;
        float @Nullable [] savedShaderColor = null;
        try {
            for (int i = 0; i < entries.size(); i++) {
                ResolvedModelEntry entry = entries.get(i);
                if (entry.tintColor() != activeTint) {
                    context.flushBuffers(true);
                    if (savedShaderColor == null) {
                        float[] cur = RenderSystem.getShaderColor();
                        savedShaderColor = new float[]{cur[0], cur[1], cur[2], cur[3]};
                    }
                    activeTint = entry.tintColor();
                    applyMultipliedShaderColor(savedShaderColor, activeTint);
                }
                renderSingleModel(pose, itemRenderer, entry, bufferSource);
            }
            if (activeTint != 0xFFFFFFFF) {
                context.flushBuffers(true);
            }
        } finally {
            if (savedShaderColor != null) {
                RenderSystem.setShaderColor(
                    savedShaderColor[0],
                    savedShaderColor[1],
                    savedShaderColor[2],
                    savedShaderColor[3]
                );
            }
        }
    }

    private static void renderSingleModel(
        PoseStack pose,
        ItemRenderer itemRenderer,
        ResolvedModelEntry entry,
        MultiBufferSource bufferSource
    ) {
        pose.pushPose();
        try {
            float z = 150.0F + entry.zOffset();
            if (entry.width() == 16 && entry.height() == 16) {
                pose.last().normal().identity();
                pose.translate(entry.x() + 8.0F, entry.y() + 8.0F, z);
            } else {
                pose.translate(entry.x(), entry.y(), 0.0F);
                pose.scale(entry.width() / 16.0F, entry.height() / 16.0F, 1.0F);
                pose.last().normal().identity();
                pose.translate(8.0F, 8.0F, z);
            }
            pose.scale(16.0F, -16.0F, 16.0F);
            itemRenderer.render(
                entry.stack(),
                ItemDisplayContext.GUI,
                false,
                pose,
                bufferSource,
                LightTexture.FULL_BRIGHT,
                OverlayTexture.NO_OVERLAY,
                entry.model()
            );
        } finally {
            pose.popPose();
        }
    }

    private static void renderCustomModelPass(GuiGraphics graphics, List<CustomModelEntry> entries) {
        PoseStack pose = graphics.pose();
        int activeTint = 0xFFFFFFFF;
        float @Nullable [] savedShaderColor = null;
        try {
            for (int i = 0; i < entries.size(); i++) {
                CustomModelEntry entry = entries.get(i);
                if (entry.tintColor() != activeTint) {
                    graphics.flush();
                    if (savedShaderColor == null) {
                        float[] cur = RenderSystem.getShaderColor();
                        savedShaderColor = new float[]{cur[0], cur[1], cur[2], cur[3]};
                    }
                    activeTint = entry.tintColor();
                    applyMultipliedShaderColor(savedShaderColor, activeTint);
                }
                pose.pushPose();
                try {
                    RenderSystem.enableDepthTest();
                    if (entry.width() == 16 && entry.height() == 16) {
                        if (entry.zOffset() != 0.0F) {
                            pose.translate(0.0F, 0.0F, entry.zOffset());
                        }
                        pose.last().normal().identity();
                        graphics.renderFakeItem(entry.stack(), entry.x(), entry.y());
                    } else {
                        pose.translate(entry.x(), entry.y(), entry.zOffset());
                        pose.scale(entry.width() / 16.0F, entry.height() / 16.0F, 1.0F);
                        pose.last().normal().identity();
                        graphics.renderFakeItem(entry.stack(), 0, 0);
                    }
                } finally {
                    pose.popPose();
                }
            }
            if (activeTint != 0xFFFFFFFF) {
                graphics.flush();
            }
        } finally {
            if (savedShaderColor != null) {
                RenderSystem.setShaderColor(
                    savedShaderColor[0],
                    savedShaderColor[1],
                    savedShaderColor[2],
                    savedShaderColor[3]
                );
            }
        }
    }

    private static void renderPostDecorators(GuiGraphics graphics, List<PostDecoratorEntry> entries) {
        PoseStack pose = graphics.pose();
        for (int i = 0; i < entries.size(); i++) {
            PostDecoratorEntry entry = entries.get(i);
            if (entry.width() == 16 && entry.height() == 16) {
                entry.handler().render(graphics, entry.font(), entry.stack(), entry.x(), entry.y()); // NOPMD - NeoForge internal decorator handler
            } else {
                pose.pushPose();
                try {
                    pose.translate(entry.x(), entry.y(), 0.0F);
                    pose.scale(entry.width() / 16.0F, entry.height() / 16.0F, 1.0F);
                    entry.handler().render(graphics, entry.font(), entry.stack(), 0, 0); // NOPMD - NeoForge internal decorator handler
                } finally {
                    pose.popPose();
                }
            }
        }
    }

    private static void applyMultipliedShaderColor(float[] base, int tintColor) {
        if (tintColor == 0xFFFFFFFF) {
            RenderSystem.setShaderColor(base[0], base[1], base[2], base[3]);
            return;
        }
        float a = ((tintColor >>> 24) & 0xFF) / 255.0F;
        float r = ((tintColor >>> 16) & 0xFF) / 255.0F;
        float g = ((tintColor >>> 8) & 0xFF) / 255.0F;
        float b = (tintColor & 0xFF) / 255.0F;
        RenderSystem.setShaderColor(base[0] * r, base[1] * g, base[2] * b, base[3] * a);
    }

    private static void syncModelCacheAtlas(Minecraft minecraft) {
        TextureAtlas atlas = minecraft.getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS);
        if (atlas != cachedBlockAtlas) {
            cachedBlockAtlas = atlas;
            flatGuiModelCache.clear();
        }
    }

    private static BakedModel resolveFlatGuiModel(BakedModel model) {
        BakedModel cached = flatGuiModelCache.get(model);
        if (cached != null) {
            return cached;
        }
        BakedModel resolved = tryBuildSouthFaceOnlyModel(model);
        flatGuiModelCache.put(model, resolved);
        return resolved;
    }

    private static BakedModel tryBuildSouthFaceOnlyModel(BakedModel model) {
        if (model.getClass() != SimpleBakedModel.class
                || model.isGui3d()
                || model.usesBlockLight()
                || model.isCustomRenderer()) {
            return model;
        }
        ItemTransform gui = model.getTransforms().gui;
        if (!isZeroRotationPositiveScale(gui)) {
            return model;
        }
        for (Direction dir : Direction.values()) {
            if (!model.getQuads(null, dir, modelInspectRandom).isEmpty()) {
                return model;
            }
        }
        List<BakedQuad> allQuads = model.getQuads(null, null, modelInspectRandom);
        List<BakedQuad> southQuads = extractSafeSouthFaces(allQuads);
        if (southQuads == null) {
            return model;
        }
        return new SouthFaceOnlyModel(model, southQuads);
    }

    static boolean isZeroRotationPositiveScale(@Nullable ItemTransform transform) {
        if (transform == null || transform == ItemTransform.NO_TRANSFORM) {
            return true;
        }
        return Math.abs(transform.rotation.x()) < edgeTolerance
                && Math.abs(transform.rotation.y()) < edgeTolerance
                && Math.abs(transform.rotation.z()) < edgeTolerance
                && Math.abs(transform.rightRotation.x()) < edgeTolerance
                && Math.abs(transform.rightRotation.y()) < edgeTolerance
                && Math.abs(transform.rightRotation.z()) < edgeTolerance
                && transform.scale.x() > 0.0f
                && transform.scale.y() > 0.0f
                && transform.scale.z() > 0.0f;
    }

    /**
     * Extracts front-facing {@link Direction#SOUTH} quads from a flat orthographic 2D item model
     * only when every discarded quad is mathematically proven to be either edge-on (zero screen
     * area under zero-rotation orthographic GUI projection) or strictly behind the front face.
     * Returns {@code null} whenever the model is ineligible or contains any tilted/visible side quad.
     */
    static @Nullable List<BakedQuad> extractSafeSouthFaces(List<BakedQuad> allQuads) {
        int total = allQuads.size();
        if (total <= 4) {
            return null;
        }
        List<BakedQuad> southQuads = new ArrayList<>(4);
        float minSouthZ = Float.POSITIVE_INFINITY;
        for (int i = 0; i < total; i++) {
            BakedQuad quad = allQuads.get(i);
            if (quad.getDirection() == Direction.SOUTH) {
                int[] verts = quad.getVertices();
                if (verts.length < blockVertexStrideInts * 4) {
                    return null;
                }
                for (int v = 0; v < 4; v++) {
                    float z = Float.intBitsToFloat(verts[v * blockVertexStrideInts + 2]);
                    if (z < minSouthZ) {
                        minSouthZ = z;
                    }
                }
                southQuads.add(quad);
            }
        }
        if (southQuads.isEmpty() || southQuads.size() == total || !Float.isFinite(minSouthZ)) {
            return null;
        }
        for (int i = 0; i < total; i++) {
            BakedQuad quad = allQuads.get(i);
            Direction dir = quad.getDirection();
            if (dir == Direction.SOUTH) {
                continue;
            }
            if (!isStrictlyHiddenFlatGuiQuad(quad, dir, minSouthZ)) {
                return null;
            }
        }
        return List.copyOf(southQuads);
    }

    private static boolean isStrictlyHiddenFlatGuiQuad(BakedQuad quad, @Nullable Direction dir, float minSouthZ) {
        if (dir == null) {
            return false;
        }
        int[] verts = quad.getVertices();
        if (verts.length < blockVertexStrideInts * 4) {
            return false;
        }
        return switch (dir) {
            case EAST, WEST -> {
                float x0 = Float.intBitsToFloat(verts[0]);
                for (int v = 1; v < 4; v++) {
                    if (Math.abs(Float.intBitsToFloat(verts[v * blockVertexStrideInts]) - x0) >= edgeTolerance) {
                        yield false;
                    }
                }
                yield true;
            }
            case UP, DOWN -> {
                float y0 = Float.intBitsToFloat(verts[1]);
                for (int v = 1; v < 4; v++) {
                    if (Math.abs(Float.intBitsToFloat(verts[v * blockVertexStrideInts + 1]) - y0) >= edgeTolerance) {
                        yield false;
                    }
                }
                yield true;
            }
            case NORTH -> {
                for (int v = 0; v < 4; v++) {
                    float z = Float.intBitsToFloat(verts[v * blockVertexStrideInts + 2]);
                    if (z > minSouthZ + edgeTolerance) {
                        yield false;
                    }
                }
                yield true;
            }
            case SOUTH -> true;
        };
    }

    @Override
    public Font getFont(ItemStack stack, Minecraft minecraft) {
        IClientItemExtensions extensions = IClientItemExtensions.of(stack);
        Font font = extensions.getFont(stack, IClientItemExtensions.FontContext.TOOLTIP);
        return font == null ? minecraft.font : font;
    }

    @Override
    public Tooltip getTooltip(ItemStack stack, TooltipContext context) {
        if (stack.isEmpty()) return new Tooltip();
        var tooltip = new Tooltip();
        var lines = stack.getTooltipLines(context, context.player(), context.flag());
        for (var line : lines) tooltip.add(line);
        var tooltipImage = stack.getTooltipImage();
        tooltipImage.ifPresent(
            tooltipComponent -> tooltip
                    .insert(TooltipEntry.component(tooltipComponent), Tooltip.body, TooltipLocator.after(Tooltip.title))
        );
        return tooltip;
    }

    @Override
    public Component getName(ItemStack stack) {
        return stack.getDisplayName();
    }

    private record ModelPassKey(RenderPass pass) implements BatchPassKey<List<ResolvedModelEntry>> {
        @Override
        public List<ResolvedModelEntry> createState() {
            return new ArrayList<>(64);
        }

        @Override
        public void flush(BatchRenderContext context, List<ResolvedModelEntry> entries) {
            if (entries.isEmpty()) {
                return;
            }
            renderModelPass(context, entries);
        }

        @Override
        public void reset(List<ResolvedModelEntry> entries) {
            entries.clear();
        }
    }

    private record ResolvedModelEntry(
        ItemStack stack,
        BakedModel model,
        int x,
        int y,
        int width,
        int height,
        int tintColor,
        float zOffset
    ) {}

    private record CustomModelEntry(
        ItemStack stack,
        int x,
        int y,
        int width,
        int height,
        int tintColor,
        float zOffset
    ) {}

    private record DecoratorState(ItemDecoratorHandler handler, boolean hasCustomDecorators) {}

    private record PostDecoratorEntry(
        ItemStack stack,
        int x,
        int y,
        int width,
        int height,
        Font font,
        ItemDecoratorHandler handler
    ) {}

    private static final class SouthFaceOnlyModel implements BakedModel {
        private final BakedModel delegate;
        private final List<BakedQuad> southQuads;

        private SouthFaceOnlyModel(BakedModel delegate, List<BakedQuad> southQuads) {
            this.delegate = delegate;
            this.southQuads = southQuads;
        }

        @Override
        public List<BakedQuad> getQuads(
            @Nullable BlockState state,
            @Nullable Direction direction,
            RandomSource random
        ) {
            return direction == null ? southQuads : Collections.emptyList();
        }

        @Override
        public List<BakedQuad> getQuads(
            @Nullable BlockState state,
            @Nullable Direction side,
            RandomSource rand,
            ModelData data,
            @Nullable RenderType renderType
        ) {
            return side == null ? southQuads : Collections.emptyList();
        }

        @Override
        public boolean useAmbientOcclusion() {
            return delegate.useAmbientOcclusion();
        }

        @Override
        public boolean isGui3d() {
            return delegate.isGui3d();
        }

        @Override
        public boolean usesBlockLight() {
            return delegate.usesBlockLight();
        }

        @Override
        public boolean isCustomRenderer() {
            return delegate.isCustomRenderer();
        }

        @Override
        public TextureAtlasSprite getParticleIcon() {
            return delegate.getParticleIcon();
        }

        @Override
        public ItemTransforms getTransforms() {
            return delegate.getTransforms();
        }

        @Override
        public ItemOverrides getOverrides() {
            return delegate.getOverrides();
        }

        @Override
        public ChunkRenderTypeSet getRenderTypes(BlockState state, RandomSource rand, ModelData data) {
            return delegate.getRenderTypes(state, rand, data);
        }

        @Override
        public List<RenderType> getRenderTypes(ItemStack itemStack, boolean fabulous) {
            return delegate.getRenderTypes(itemStack, fabulous);
        }
    }
}
