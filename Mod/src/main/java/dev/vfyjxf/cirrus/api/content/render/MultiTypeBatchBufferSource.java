package dev.vfyjxf.cirrus.api.content.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-bucket {@link MultiBufferSource} that keeps an independent open {@link BufferBuilder} per
 * active {@link RenderType} across an entire batched pass instead of flushing on every
 * {@link RenderType} transition.
 *
 * <p>Vanilla {@link MultiBufferSource.BufferSource} and CloudLib's {@code ForwardedBufferSource}
 * back all non-fixed render types (font glyph atlas pages, cutout/translucent item sheets, modded
 * layered item sheets) with a single shared allocator. That forces an immediate GPU draw call
 * whenever two adjacent CJK characters sit on different font pages or two adjacent items use
 * different sheets/multi-pass layers. Grouping vertices per {@link RenderType} collapses hundreds
 * or thousands of per-glyph / per-item draw calls into one draw call per unique {@link RenderType}.
 *
 * <p>Native {@link ByteBufferBuilder} instances are pooled and reused across frames on the render
 * thread so steady-state batching performs zero native allocations.
 */
public final class MultiTypeBatchBufferSource implements MultiBufferSource {

    private static final int initialBucketCapacityBytes = 16 * 1024;
    private static final int sortScratchCapacityBytes = 1 << 18;
    private static final int maxPooledAllocators = 48;

    private static final MultiTypeBatchBufferSource primary = new MultiTypeBatchBufferSource(true);

    private final boolean pooledInstance;
    private boolean inUse;

    private final Map<RenderType, Bucket> activeBuckets = new HashMap<>(16);
    private final List<Bucket> submissionOrder = new ArrayList<>(16);
    private final List<ByteBufferBuilder> freeAllocators = new ArrayList<>(16);
    private @Nullable ByteBufferBuilder sortScratch;

    private MultiTypeBatchBufferSource(boolean pooledInstance) {
        this.pooledInstance = pooledInstance;
    }

    /**
     * Acquires a render-thread {@link MultiTypeBatchBufferSource}. Reuses the shared render-thread
     * instance in the normal non-nested case and falls back to a temporary instance if entered
     * re-entrantly. Every call must be paired with {@link #release()} in a {@code finally} block.
     */
    public static MultiTypeBatchBufferSource acquire() {
        if (!primary.inUse) {
            primary.inUse = true;
            return primary;
        }
        MultiTypeBatchBufferSource overflow = new MultiTypeBatchBufferSource(false);
        overflow.inUse = true;
        return overflow;
    }

    public boolean isEmpty() {
        return submissionOrder.isEmpty();
    }

    public int activeBucketCount() {
        return submissionOrder.size();
    }

    @Override
    public VertexConsumer getBuffer(RenderType renderType) {
        Bucket bucket = activeBuckets.get(renderType);
        if (bucket != null) {
            if (!renderType.canConsolidateConsecutiveGeometry()) {
                flushSingleBucket(bucket, currentFadeAlpha());
                bucket.builder = new BufferBuilder(bucket.allocator, renderType.mode(), renderType.format());
            }
            return bucket.builder;
        }
        ByteBufferBuilder allocator = borrowAllocator();
        BufferBuilder builder = new BufferBuilder(allocator, renderType.mode(), renderType.format());
        Bucket created = new Bucket(renderType, allocator, builder);
        activeBuckets.put(renderType, created);
        submissionOrder.add(created);
        return builder;
    }

    /**
     * Flushes all accumulated buckets in deterministic pass order:
     * <ol>
     *   <li>Opaque / cutout / standard text render types (submission order)</li>
     *   <li>Translucent quad-sorted render types (submission order)</li>
     *   <li>Glint / foil overlay render types (submission order, after base depth writes)</li>
     * </ol>
     */
    public void endBatch(boolean depthTested) {
        if (submissionOrder.isEmpty()) {
            return;
        }
        float fadeAlpha = currentFadeAlpha();
        boolean faded = fadeAlpha < 0.999f;
        boolean prevDepthTest = GL11.glGetBoolean(GL11.GL_DEPTH_TEST);
        if (depthTested) {
            RenderSystem.enableDepthTest();
        } else {
            RenderSystem.disableDepthTest();
        }
        if (faded) {
            RenderSystem.blendFuncSeparate(
                GlStateManager.SourceFactor.SRC_ALPHA,
                GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ONE,
                GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA
            );
        }
        try {
            boolean hasTranslucent = false;
            boolean hasGlint = false;
            int count = submissionOrder.size();
            for (int i = 0; i < count; i++) {
                Bucket bucket = submissionOrder.get(i);
                int pass = drawPassOf(bucket.renderType);
                if (pass == 0) {
                    flushSingleBucket(bucket, fadeAlpha);
                } else if (pass == 1) {
                    hasTranslucent = true;
                } else {
                    hasGlint = true;
                }
            }
            if (hasTranslucent) {
                for (int i = 0; i < count; i++) {
                    Bucket bucket = submissionOrder.get(i);
                    if (drawPassOf(bucket.renderType) == 1) {
                        flushSingleBucket(bucket, fadeAlpha);
                    }
                }
            }
            if (hasGlint) {
                for (int i = 0; i < count; i++) {
                    Bucket bucket = submissionOrder.get(i);
                    if (drawPassOf(bucket.renderType) == 2) {
                        flushSingleBucket(bucket, fadeAlpha);
                    }
                }
            }
        } finally {
            returnAllAllocators();
            if (prevDepthTest) {
                RenderSystem.enableDepthTest();
            } else {
                RenderSystem.disableDepthTest();
            }
        }
    }

    /**
     * Releases this instance back to the render-thread pool (or frees native memory if this was a
     * re-entrant overflow instance). Any unflushed buckets are discarded safely.
     */
    public void release() {
        returnAllAllocators();
        if (!pooledInstance) {
            for (int i = 0; i < freeAllocators.size(); i++) {
                freeAllocators.get(i).close();
            }
            freeAllocators.clear();
            if (sortScratch != null) {
                sortScratch.close();
                sortScratch = null;
            }
        }
        inUse = false;
    }

    static int drawPassOf(RenderType type) {
        if (isGlintRenderType(type)) {
            return 2;
        }
        if (type.sortOnUpload()) {
            return 1;
        }
        return 0;
    }

    static boolean isGlintRenderType(RenderType type) {
        return type.equals(RenderType.glint())
                || type.equals(RenderType.glintTranslucent())
                || type.equals(RenderType.entityGlint())
                || type.equals(RenderType.entityGlintDirect())
                || type.equals(RenderType.armorEntityGlint());
    }

    private void flushSingleBucket(Bucket bucket, float fadeAlpha) {
        try (MeshData mesh = bucket.builder.build()) {
            if (mesh == null) {
                bucket.allocator.discard();
                return;
            }
            RenderType type = bucket.renderType;
            if (type.sortOnUpload()) {
                mesh.sortQuads(ensureSortScratch(), RenderSystem.getVertexSorting());
            }
            drawMesh(type, mesh, fadeAlpha);
        }
    }

    private static void drawMesh(RenderType renderType, MeshData mesh, float fadeAlpha) {
        boolean faded = fadeAlpha < 0.999f;
        boolean pinned = Minecraft.useShaderTransparency();
        int boundFbo = pinned ? GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING) : -1;
        renderType.setupRenderState();
        if (faded) {
            RenderSystem.enableBlend();
        }
        if (boundFbo >= 0) {
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, boundFbo);
        }
        BufferUploader.drawWithShader(mesh);
        renderType.clearRenderState();
        if (boundFbo >= 0) {
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, boundFbo);
        }
    }

    private ByteBufferBuilder borrowAllocator() {
        int size = freeAllocators.size();
        if (size > 0) {
            return freeAllocators.remove(size - 1);
        }
        return new ByteBufferBuilder(initialBucketCapacityBytes);
    }

    private ByteBufferBuilder ensureSortScratch() {
        ByteBufferBuilder scratch = sortScratch;
        if (scratch == null) {
            scratch = new ByteBufferBuilder(sortScratchCapacityBytes);
            sortScratch = scratch;
        }
        return scratch;
    }

    private void returnAllAllocators() {
        for (int i = 0; i < submissionOrder.size(); i++) {
            ByteBufferBuilder allocator = submissionOrder.get(i).allocator;
            allocator.discard();
            if (pooledInstance && freeAllocators.size() < maxPooledAllocators) {
                freeAllocators.add(allocator);
            } else {
                allocator.close();
            }
        }
        submissionOrder.clear();
        activeBuckets.clear();
    }

    private static float currentFadeAlpha() {
        float[] shaderColor = RenderSystem.getShaderColor();
        return shaderColor.length >= 4 ? shaderColor[3] : 1.0f;
    }

    private static final class Bucket {
        final RenderType renderType;
        final ByteBufferBuilder allocator;
        BufferBuilder builder;

        Bucket(RenderType renderType, ByteBufferBuilder allocator, BufferBuilder builder) {
            this.renderType = renderType;
            this.allocator = allocator;
            this.builder = builder;
        }
    }
}
