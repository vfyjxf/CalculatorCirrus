package dev.vfyjxf.cirrus.ui.workbench.state;

public enum DagLodLevel {
    macro, blueprint, microRecipe;

    public static final float blueprintMinZoom = 0.50f;
    public static final float microRecipeMinZoom = 1.20f;

    /**
     * Smoothly interpolated LOD transition factors:
     * <ul>
     *   <li>{@code detail}: {@code 0.0} in pure {@link #macro}, {@code 1.0} in {@link #blueprint}/{@link #microRecipe}.</li>
     *   <li>{@code micro}: {@code 0.0} in {@link #macro}/{@link #blueprint}, {@code 1.0} in {@link #microRecipe}.</li>
     * </ul>
     */
    public record Blend(DagLodLevel target, float detail, float micro) {

        public static final Blend macro = new Blend(DagLodLevel.macro, 0.0f, 0.0f);
        public static final Blend blueprint = new Blend(DagLodLevel.blueprint, 1.0f, 0.0f);
        public static final Blend microRecipe = new Blend(DagLodLevel.microRecipe, 1.0f, 1.0f);

        public Blend {
            target = target == null ? DagLodLevel.blueprint : target;
            detail = clamp01(detail);
            micro = clamp01(micro);
        }

        public static Blend steady(DagLodLevel level) {
            if (level == null || level == DagLodLevel.blueprint) {
                return blueprint;
            }
            return level == DagLodLevel.macro ? macro : microRecipe;
        }

        public boolean isTransitioning() {
            return (detail > 0.005f && detail < 0.995f) || (micro > 0.005f && micro < 0.995f);
        }

        private static float clamp01(float value) {
            if (!Float.isFinite(value)) {
                return 0.0f;
            }
            return Math.max(0.0f, Math.min(1.0f, value));
        }
    }

    public static DagLodLevel forZoom(float zoom) {
        if (Float.isNaN(zoom)) {
            return blueprint;
        }
        if (zoom < blueprintMinZoom) {
            return macro;
        }
        if (zoom < microRecipeMinZoom) {
            return blueprint;
        }
        return microRecipe;
    }
}
