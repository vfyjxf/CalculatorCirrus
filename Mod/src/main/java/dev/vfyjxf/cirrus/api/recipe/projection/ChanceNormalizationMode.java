package dev.vfyjxf.cirrus.api.recipe.projection;

/**
 * Policy controlling how the built-in chance-normalization projection effect handles probabilistic
 * recipe slots ({@code 0 < chance < 1}).
 *
 * <p>Probabilistic normalization runs strictly at the recipe-projection layer (typically for bulk
 * crafting under explicit minimum-batch and minimum-chance guards) so downstream deterministic
 * planning receives integer {@code 100%} slots.
 */
public enum ChanceNormalizationMode {
    /** Leave probabilistic slots untouched (default). */
    off,
    /**
     * Strip mode: remove probabilistic output slots (never leaving a recipe with 0 outputs) and
     * optionally promote probabilistic consumed inputs conservatively to {@code 100%}.
     */
    strip,
    /**
     * Average (expected-value) mode: scale the recipe into a bulk batch (bounded by max scale) and
     * replace probabilistic slots with deterministic integer expected quantities at {@code 100%}.
     */
    average
}
