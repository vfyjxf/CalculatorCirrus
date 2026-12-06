package dev.vfyjxf.cirrus.planning.graph.purify;

import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Full summary report for a {@link RecipeGraphPurifier} execution.
 */
public record PurificationReport(
    int inputRecipeCount,
    int mainLogicalRecipeCount,
    int mainBranchCount,
    int packingFamilyCount,
    int packingStockOverlayCount,
    int variantFamilyCount,
    int variantMemberRecipeCount,
    int stockWakeupOverlayCount,
    int terminalUpgradeCount,
    Map<QuarantineBucket, Integer> quarantinedByBucket,
    int candidateBaseSourceCount,
    int carrierReturnResourceCount,
    long totalElapsedMicros,
    List<PassAuditEntry> passEntries
) {

    public PurificationReport {
        Objects.requireNonNull(quarantinedByBucket, "quarantinedByBucket");
        Objects.requireNonNull(passEntries, "passEntries");
        EnumMap<QuarantineBucket, Integer> copy = new EnumMap<>(QuarantineBucket.class);
        for (QuarantineBucket bucket : QuarantineBucket.values()) {
            copy.put(bucket, quarantinedByBucket.getOrDefault(bucket, 0));
        }
        quarantinedByBucket = Map.copyOf(copy);
        passEntries = List.copyOf(passEntries);
    }

    public int totalQuarantined() {
        int sum = 0;
        for (Map.Entry<QuarantineBucket, Integer> e : quarantinedByBucket.entrySet()) {
            if (e.getKey() != QuarantineBucket.none) {
                sum += e.getValue();
            }
        }
        return sum;
    }

    public int quarantinedCount(QuarantineBucket bucket) {
        return quarantinedByBucket.getOrDefault(bucket, 0);
    }

    public Optional<PassAuditEntry> entryFor(Namespace passId) {
        for (PassAuditEntry entry : passEntries) {
            if (entry.passId().equals(passId)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }
}
