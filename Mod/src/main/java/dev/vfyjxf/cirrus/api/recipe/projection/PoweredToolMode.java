package dev.vfyjxf.cirrus.api.recipe.projection;

/**
 * Controls how powered/electric tools ({@code EnergyToolContent}) are represented inside the
 * projection pipeline.
 */
public enum PoweredToolMode {
    /**
     * Keep electric tools as {@code EnergyToolContent} tool-charge slots (semantically equivalent
     * to {@code DurabilityContent} with {@code maxEnergy / energyCost} uses per charge).
     */
    toolCharge,
    /**
     * Pipeline equivalence bridge: unpack electric tool slots into a non-consumed tool catalyst
     * plus an explicit FE energy input ({@code EnergyValue}) assuming recharging infrastructure.
     */
    unpackToEnergy
}
