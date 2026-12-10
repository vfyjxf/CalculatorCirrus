package dev.vfyjxf.cirrus.api.planning.context;

import dev.vfyjxf.cirrus.api.content.value.StackKey;

import java.util.Optional;

public interface AcquisitionOracle {

    Optional<AcquisitionOption> assess(StackKey key, long missingAmount, ProgressionState progression);
}
