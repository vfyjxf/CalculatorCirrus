package dev.vfyjxf.cirrus.content.renderer;

import dev.vfyjxf.cirrus.api.content.render.MultiTypeBatchBufferSource;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.core.Direction;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ItemStackRendererBatchTest {

    @Test
    void southFaceExtractionKeepsAllFrontLayersForAxisAlignedGeneratedItem() {
        List<BakedQuad> quads = new ArrayList<>();
        BakedQuad southLayer0 = quad(
            Direction.SOUTH,
            0.0f, 0.0f, 0.53125f,
            1.0f, 0.0f, 0.53125f,
            1.0f, 1.0f, 0.53125f,
            0.0f, 1.0f, 0.53125f
        );
        BakedQuad southLayer1 = quad(
            Direction.SOUTH,
            0.0f, 0.0f, 0.53125f,
            1.0f, 0.0f, 0.53125f,
            1.0f, 1.0f, 0.53125f,
            0.0f, 1.0f, 0.53125f
        );
        BakedQuad northBack = quad(
            Direction.NORTH,
            0.0f, 0.0f, 0.46875f,
            1.0f, 0.0f, 0.46875f,
            1.0f, 1.0f, 0.46875f,
            0.0f, 1.0f, 0.46875f
        );
        quads.add(southLayer0);
        quads.add(southLayer1);
        quads.add(northBack);
        for (int i = 0; i < 8; i++) {
            float x = i / 16.0f;
            quads.add(
                quad(
                    Direction.EAST,
                    x, 0.0f, 0.46875f,
                    x, 0.0f, 0.53125f,
                    x, 1.0f, 0.53125f,
                    x, 1.0f, 0.46875f
                )
            );
            quads.add(
                quad(
                    Direction.UP,
                    0.0f, x, 0.46875f,
                    1.0f, x, 0.46875f,
                    1.0f, x, 0.53125f,
                    0.0f, x, 0.53125f
                )
            );
        }

        List<BakedQuad> extracted = ItemStackRenderer.extractSafeSouthFaces(quads);
        assertNotNull(extracted);
        assertEquals(2, extracted.size());
        assertSame(southLayer0, extracted.get(0));
        assertSame(southLayer1, extracted.get(1));
    }

    @Test
    void southFaceExtractionRejectsTiltedSideQuadOrFrontNorthQuad() {
        List<BakedQuad> tilted = List.of(
            quad(Direction.SOUTH, 0f, 0f, 0.5f, 1f, 0f, 0.5f, 1f, 1f, 0.5f, 0f, 1f, 0.5f),
            quad(Direction.NORTH, 0f, 0f, 0.4f, 1f, 0f, 0.4f, 1f, 1f, 0.4f, 0f, 1f, 0.4f),
            quad(Direction.EAST, 0.5f, 0f, 0.4f, 0.6f, 0f, 0.5f, 0.6f, 1f, 0.5f, 0.5f, 1f, 0.4f),
            quad(Direction.WEST, 0.0f, 0f, 0.4f, 0.0f, 0f, 0.5f, 0.0f, 1f, 0.5f, 0.0f, 1f, 0.4f),
            quad(Direction.UP, 0f, 1f, 0.4f, 1f, 1f, 0.4f, 1f, 1f, 0.5f, 0f, 1f, 0.5f)
        );
        assertNull(ItemStackRenderer.extractSafeSouthFaces(tilted));

        List<BakedQuad> frontNorth = List.of(
            quad(Direction.SOUTH, 0f, 0f, 0.5f, 1f, 0f, 0.5f, 1f, 1f, 0.5f, 0f, 1f, 0.5f),
            quad(Direction.NORTH, 0f, 0f, 0.8f, 1f, 0f, 0.8f, 1f, 1f, 0.8f, 0f, 1f, 0.8f),
            quad(Direction.EAST, 1f, 0f, 0.4f, 1f, 0f, 0.5f, 1f, 1f, 0.5f, 1f, 1f, 0.4f),
            quad(Direction.WEST, 0f, 0f, 0.4f, 0f, 0f, 0.5f, 0f, 1f, 0.5f, 0f, 1f, 0.4f),
            quad(Direction.UP, 0f, 1f, 0.4f, 1f, 1f, 0.4f, 1f, 1f, 0.5f, 0f, 1f, 0.5f)
        );
        assertNull(ItemStackRenderer.extractSafeSouthFaces(frontNorth));
    }

    @Test
    void guiTransformValidationRejectsRotatedOrMirroredTransforms() {
        assertTrue(ItemStackRenderer.isZeroRotationPositiveScale(ItemTransform.NO_TRANSFORM));
        assertTrue(
            ItemStackRenderer.isZeroRotationPositiveScale(
                new ItemTransform(new Vector3f(0f, 0f, 0f), new Vector3f(0.1f, -0.1f, 0f), new Vector3f(1.2f, 1.2f, 1f))
            )
        );
        assertFalse(
            ItemStackRenderer.isZeroRotationPositiveScale(
                new ItemTransform(new Vector3f(30f, 45f, 0f), new Vector3f(), new Vector3f(1f, 1f, 1f))
            )
        );
        assertFalse(
            ItemStackRenderer.isZeroRotationPositiveScale(
                new ItemTransform(new Vector3f(), new Vector3f(), new Vector3f(1f, 1f, 1f), new Vector3f(0f, 15f, 0f))
            )
        );
        assertFalse(
            ItemStackRenderer.isZeroRotationPositiveScale(
                new ItemTransform(new Vector3f(), new Vector3f(), new Vector3f(-1f, 1f, 1f))
            )
        );
    }

    @Test
    void multiTypeBatchBufferSourceSupportsPoolingAndReentrancy() {
        MultiTypeBatchBufferSource first = MultiTypeBatchBufferSource.acquire();
        MultiTypeBatchBufferSource nested = MultiTypeBatchBufferSource.acquire();
        try {
            assertNotSame(first, nested, "re-entrant acquire must return an isolated overflow instance");
            assertTrue(first.isEmpty());
            assertTrue(nested.isEmpty());
        } finally {
            nested.release();
            first.release();
        }
        MultiTypeBatchBufferSource reused = MultiTypeBatchBufferSource.acquire();
        try {
            assertSame(first, reused, "primary instance should be reused once released");
        } finally {
            reused.release();
        }
    }

    private static BakedQuad quad(
        Direction direction,
        float x0, float y0, float z0,
        float x1, float y1, float z1,
        float x2, float y2, float z2,
        float x3, float y3, float z3
    ) {
        int[] verts = new int[32];
        putPos(verts, 0, x0, y0, z0);
        putPos(verts, 8, x1, y1, z1);
        putPos(verts, 16, x2, y2, z2);
        putPos(verts, 24, x3, y3, z3);
        return new BakedQuad(verts, -1, direction, null, true);
    }

    private static void putPos(int[] verts, int base, float x, float y, float z) {
        verts[base] = Float.floatToRawIntBits(x);
        verts[base + 1] = Float.floatToRawIntBits(y);
        verts[base + 2] = Float.floatToRawIntBits(z);
    }
}
