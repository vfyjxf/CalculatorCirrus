package dev.vfyjxf.cirrus.production.belief;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.production.belief.ProductionBeliefStore.EntryKind;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * One checkbox candidate produced by {@link ScanCandidateExtractor} awaiting explicit player confirmation.
 */
public record ScanCandidate(
    String candidateId,
    EntryKind suggestedKind,
    @Nullable ComponentStackKey resource,
    @Nullable String wormholeId,
    long quantity,
    ScanSourceKind sourceKind,
    String displayTitle,
    String reason,
    boolean prechecked
) {
    public ScanCandidate {
        Objects.requireNonNull(candidateId, "candidateId");
        Objects.requireNonNull(suggestedKind, "suggestedKind");
        Objects.requireNonNull(sourceKind, "sourceKind");
        Objects.requireNonNull(displayTitle, "displayTitle");
        Objects.requireNonNull(reason, "reason");
        if (suggestedKind == EntryKind.enabledWormhole) {
            Objects.requireNonNull(wormholeId, "wormholeId required for enabledWormhole candidate");
        } else {
            Objects.requireNonNull(resource, "resource required for resource candidate");
        }
    }
}
