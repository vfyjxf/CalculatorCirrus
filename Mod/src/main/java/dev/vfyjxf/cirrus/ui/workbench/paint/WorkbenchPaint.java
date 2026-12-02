package dev.vfyjxf.cirrus.ui.workbench.paint;

import dev.vfyjxf.cirrus.ui.CirrusPalette;
import dev.vfyjxf.cloudlib.api.ui.canvas.SceneCanvas;
import dev.vfyjxf.cloudlib.api.ui.texture.VisualTexture;

public final class WorkbenchPaint {
    public static final int pulsePeriodMs = 2000;
    public static final double pulseMin = 0.35;
    public static final double pulseMax = 0.95;
    public static final int flowPeriodMs = 1600;
    public static final int flowParticleSpacingPx = 48;

    private WorkbenchPaint() {}

    public static VisualTexture tinted(VisualTexture texture, int argb) {
        return VisualTexture.tinted(texture, argb);
    }

    public static void card(
        SceneCanvas canvas,
        int x,
        int y,
        int width,
        int height,
        CirrusPalette palette,
        boolean hovered,
        boolean selected
    ) {
        OreUiPaint.raisedCard(canvas, x, y, width, height, palette, hovered, selected);
    }

    public static void shadowed(SceneCanvas canvas, int x, int y, int width, int height, CirrusPalette palette) {
        if (width <= 0 || height <= 0) {
            return;
        }
        canvas.shadow(x, y, width, height, 3f, 6f, 8f, palette.dropShadow());
    }

    public static void dotGrid(SceneCanvas canvas, int width, int height, float zoom, CirrusPalette palette) {
        dotGrid(canvas, width, height, 0.0f, 0.0f, zoom, palette);
    }

    /**
     * Multi-scale world-anchored blueprint grid (4 octaves: 6u / 24u / 96u / 384u) with smooth
     * pitch-based alpha transitions so the grid glides seamlessly across every LOD zoom range
     * and never disappears at macro zoom.
     */
    public static void dotGrid(
        SceneCanvas canvas,
        int width,
        int height,
        float camX,
        float camY,
        float zoom,
        CirrusPalette palette
    ) {
        if (width <= 0 || height <= 0 || !Float.isFinite(zoom) || zoom <= 0.001f) {
            return;
        }
        float safeCamX = Float.isFinite(camX) ? camX : 0.0f;
        float safeCamY = Float.isFinite(camY) ? camY : 0.0f;
        int minorBase = palette.canvasGridMinor();
        int majorBase = palette.canvasGridMajor();

        // Octave 0 (6u sub-minor): delicate drafting lines emerging smoothly at deep micro zoom
        float subAlpha = gridTierAlpha(6.0f * zoom, 9.0f, 16.0f) * 0.65f;
        if (subAlpha > 0.01f) {
            drawGridLines(
                canvas,
                width,
                height,
                safeCamX,
                safeCamY,
                zoom,
                6.0f,
                OreUiMotion.modulateAlpha(minorBase, subAlpha)
            );
        }

        // Octave 1 (24u standard minor): dissolves smoothly as zoom approaches macro LOD
        float minorAlpha = gridTierAlpha(24.0f * zoom, 10.0f, 20.0f);
        if (minorAlpha > 0.01f) {
            drawGridLines(
                canvas,
                width,
                height,
                safeCamX,
                safeCamY,
                zoom,
                24.0f,
                OreUiMotion.modulateAlpha(minorBase, minorAlpha)
            );
        }

        // Octave 2 (96u major): smoothly steps down to minor prominence at macro zoom (0.25x -> 24px!)
        float majorPitch = 96.0f * zoom;
        float majorAlpha = gridTierAlpha(majorPitch, 10.0f, 20.0f);
        float majorWeight = gridTierAlpha(majorPitch, 28.0f, 56.0f);
        if (majorAlpha > 0.01f) {
            int tierColor = OreUiMotion.lerpColor(minorBase, majorBase, majorWeight);
            drawGridLines(
                canvas,
                width,
                height,
                safeCamX,
                safeCamY,
                zoom,
                96.0f,
                OreUiMotion.modulateAlpha(tierColor, majorAlpha)
            );
        }

        // Octave 3 (384u super-major): takes over as primary macro major grid (0.25x -> 96px!) and hands off to 96u
        float superPitch = 384.0f * zoom;
        float superAlpha = gridTierAlpha(superPitch, 20.0f, 44.0f) * (1.0f - majorWeight);
        if (superAlpha > 0.01f) {
            drawGridLines(
                canvas,
                width,
                height,
                safeCamX,
                safeCamY,
                zoom,
                384.0f,
                OreUiMotion.modulateAlpha(majorBase, superAlpha)
            );
        }
    }

    /**
     * Smooth cubic visibility ramp [0..1] for a grid octave based on its on-screen pixel spacing.
     */
    public static float gridTierAlpha(float stepPx, float minPx, float fullPx) {
        if (!Float.isFinite(stepPx) || stepPx <= minPx) {
            return 0.0f;
        }
        if (stepPx >= fullPx || fullPx <= minPx) {
            return 1.0f;
        }
        float t = (stepPx - minPx) / (fullPx - minPx);
        return t * t * (3.0f - 2.0f * t);
    }

    /**
     * Returns the strongest active grid octave alpha [0..1] at the given zoom level.
     */
    public static float gridPeakAlpha(float zoom) {
        if (!Float.isFinite(zoom) || zoom <= 0.001f) {
            return 0.0f;
        }
        float sub = gridTierAlpha(6.0f * zoom, 9.0f, 16.0f) * 0.65f;
        float minor = gridTierAlpha(24.0f * zoom, 10.0f, 20.0f);
        float majorPitch = 96.0f * zoom;
        float major = gridTierAlpha(majorPitch, 10.0f, 20.0f);
        float majorWeight = gridTierAlpha(majorPitch, 28.0f, 56.0f);
        float superMajor = gridTierAlpha(384.0f * zoom, 20.0f, 44.0f) * (1.0f - majorWeight);
        return Math.max(Math.max(sub, minor), Math.max(major, superMajor));
    }

    private static void drawGridLines(
        SceneCanvas canvas,
        int width,
        int height,
        float camX,
        float camY,
        float zoom,
        float worldStep,
        int color
    ) {
        if ((color >>> 24) == 0) {
            return;
        }
        float stepPx = worldStep * zoom;
        if (!Float.isFinite(stepPx) || stepPx < 4.0f) {
            return;
        }
        float offsetX = (float) ((-camX * zoom) % stepPx);
        if (offsetX < 0.0f) {
            offsetX += stepPx;
        }
        float offsetY = (float) ((-camY * zoom) % stepPx);
        if (offsetY < 0.0f) {
            offsetY += stepPx;
        }
        int countX = (int) Math.ceil((width - offsetX) / stepPx);
        for (int i = 0; i <= countX; i++) {
            int ix = (int) Math.round(offsetX + i * (double) stepPx);
            if (ix >= 0 && ix < width) {
                canvas.fill(ix, 0, 1, height, color);
            }
        }
        int countY = (int) Math.ceil((height - offsetY) / stepPx);
        for (int i = 0; i <= countY; i++) {
            int iy = (int) Math.round(offsetY + i * (double) stepPx);
            if (iy >= 0 && iy < height) {
                canvas.fill(0, iy, width, 1, color);
            }
        }
    }

    public static double pulseAlpha(double timeMs, boolean reducedMotion) {
        if (reducedMotion) {
            return pulseMax;
        }
        double phase = (timeMs % pulsePeriodMs) / (double) pulsePeriodMs;
        double mid = (pulseMin + pulseMax) / 2.0;
        double amplitude = (pulseMax - pulseMin) / 2.0;
        return mid + amplitude * Math.sin(phase * Math.PI * 2.0);
    }

    public static void bezierGlow(
        SceneCanvas canvas,
        float x0,
        float y0,
        float cx0,
        float cy0,
        float cx1,
        float cy1,
        float x1,
        float y1,
        int argb
    ) {
        int glow = (argb & 0x00FFFFFF) | 0x33000000;
        canvas.bezierCubic(x0, y0, cx0, cy0, cx1, cy1, x1, y1, 6f, glow);
        canvas.bezierCubic(x0, y0, cx0, cy0, cx1, cy1, x1, y1, 2f, argb);
    }

    public static double flowParticleT(double timeMs, float pathLengthPx, int index) {
        if (!Double.isFinite(timeMs) || pathLengthPx <= 0 || index < 0) {
            return 0.0;
        }
        double spacing = flowParticleSpacingPx / (double) pathLengthPx;
        double base = (timeMs % flowPeriodMs) / (double) flowPeriodMs;
        double t = (base + index * spacing) % 1.0;
        return t < 0 ? t + 1.0 : t;
    }

    public static int flowParticleCount(float pathLengthPx) {
        if (pathLengthPx <= 0) {
            return 1;
        }
        return Math.max(1, (int) Math.ceil(pathLengthPx / (double) flowParticleSpacingPx));
    }
}
