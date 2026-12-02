package dev.vfyjxf.cirrus.ui.workbench;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.api.content.value.ContentStack;
import dev.vfyjxf.cloudlib.api.util.Namespace;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.Locale;

/**
 * Pure workbench formatting: counts, fluid volumes (mB / B Buckets), stacks, durations, percentages and cost deltas.
 */
public final class WorkbenchFormatters {

    public static final int itemsPerStack = 64;
    public static final long millibucketsPerBucket = 1_000L;

    private static final long thousand = 1_000L;
    private static final double[] scaleSteps = {1e3, 1e6, 1e9, 1e12, 1e15, 1e18};
    private static final String[] scaleSuffixes = {"k", "M", "G", "T", "P", "E"};
    private static final String[] bucketScaleSuffixes = {"B", "kB", "MB", "GB", "TB", "PB"};
    private static final Namespace mcFluidType = Namespace.ofMc("fluid");

    private WorkbenchFormatters() {}

    public static boolean isFluid(@Nullable ComponentStackKey resource) {
        return resource != null && isFluidContentType(resource.contentTypeId());
    }

    public static boolean isFluid(@Nullable ContentStack<?, ?> stack) {
        return stack != null && !stack.isEmpty() && isFluidContentType(stack.type().contentType().typeId());
    }

    public static boolean isFluidContentType(@Nullable Namespace contentTypeId) {
        if (contentTypeId == null) {
            return false;
        }
        if (mcFluidType.equals(contentTypeId)) {
            return true;
        }
        String path = contentTypeId.path().toLowerCase(Locale.ROOT);
        return path.contains("fluid")
                || path.contains("chemical")
                || path.contains("gas")
                || path.contains("slurry")
                || path.contains("infuse_type")
                || path.contains("pigment");
    }

    public static String formatAmount(long amount) {
        BigDecimal magnitude = BigDecimal.valueOf(amount).abs();
        if (magnitude.compareTo(BigDecimal.valueOf(thousand)) < 0) {
            return Long.toString(amount);
        }
        String sign = amount < 0L ? "-" : "";
        for (int index = 0; index < scaleSteps.length; index++) {
            BigDecimal scaled = magnitude.divide(BigDecimal.valueOf(scaleSteps[index]), 1, RoundingMode.HALF_UP);
            if (index == scaleSteps.length - 1 || scaled.doubleValue() < thousand) {
                return sign + stripRound(scaled) + scaleSuffixes[index];
            }
        }
        return sign + Long.toString(amount);
    }

    /**
     * Formats a fluid/mB volume using Bucket ({@code B = 1,000 mB}) as the base unit above 999 mB:
     * {@code 500mB}, {@code 1B}, {@code 1.5B}, {@code 250B}, {@code 1kB} (1,000 B), {@code 1MB} (1,000,000 B).
     */
    public static String formatFluidAmount(long millibuckets) {
        BigDecimal magnitude = BigDecimal.valueOf(millibuckets).abs();
        if (magnitude.compareTo(BigDecimal.valueOf(millibucketsPerBucket)) < 0) {
            return millibuckets + "mB";
        }
        String sign = millibuckets < 0L ? "-" : "";
        for (int index = 0; index < scaleSteps.length; index++) {
            BigDecimal scaled = magnitude.divide(BigDecimal.valueOf(scaleSteps[index]), 1, RoundingMode.HALF_UP);
            if (index == scaleSteps.length - 1 || scaled.doubleValue() < thousand) {
                return sign + stripRound(scaled) + bucketScaleSuffixes[index];
            }
        }
        return sign + millibuckets + "mB";
    }

    /**
     * Detailed tooltip readout for fluids distinguishing Buckets from raw mB, e.g. {@code 500 mB} or
     * {@code 2.5 B (2,500 mB)} or {@code 1.2k B (1,200,000 mB)}.
     */
    public static String formatFluidDetailed(long millibuckets) {
        long abs = millibuckets == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(millibuckets);
        String exactMb = NumberFormat.getIntegerInstance(Locale.ROOT).format(millibuckets) + " mB";
        if (abs < millibucketsPerBucket) {
            return exactMb;
        }
        String bucketForm = formatFluidAmount(millibuckets);
        int bIdx = bucketForm.lastIndexOf('B');
        String spacedBucket = bIdx > 0 ? bucketForm.substring(0, bIdx) + " B" : bucketForm;
        return spacedBucket + " (" + exactMb + ")";
    }

    public static String formatResourceAmount(@Nullable ComponentStackKey resource, long amount) {
        return isFluid(resource) ? formatFluidAmount(amount) : formatAmount(amount);
    }

    /**
     * Formats an edge/card quantity label: fluids render as {@code 500mB} / {@code 1.5B} (no {@code ×}),
     * while countable items render as {@code ×32} / {@code ×1.2k}.
     */
    public static String formatResourceFlow(@Nullable ComponentStackKey resource, long amount) {
        return isFluid(resource) ? formatFluidAmount(amount) : "\u00d7" + formatAmount(amount);
    }

    /**
     * Detailed tooltip quantity readout: fluids show both Buckets and exact mB; items show exact count
     * plus stack breakdown when {@code >= 64}.
     */
    public static String formatResourceDetailed(@Nullable ComponentStackKey resource, long amount) {
        if (isFluid(resource)) {
            return formatFluidDetailed(amount);
        }
        String exact = NumberFormat.getIntegerInstance(Locale.ROOT).format(amount);
        if (amount >= itemsPerStack) {
            long[] parts = stackParts(amount);
            if (parts[1] == 0L) {
                return exact + " (" + formatAmount(parts[0]) + "\u00d764)";
            }
            return exact + " (" + formatAmount(parts[0]) + "\u00d764 + " + parts[1] + ")";
        }
        return exact;
    }

    public static String formatPercent(double fraction) {
        if (!Double.isFinite(fraction)) {
            return "0%";
        }
        return Math.round(fraction * 100.0) + "%";
    }

    public static String formatSeconds(double seconds) {
        if (!(seconds > 0.0) || !Double.isFinite(seconds)) {
            return "0s";
        }
        if (seconds >= 60.0) {
            long wholeSeconds = Math.round(seconds);
            return wholeSeconds / 60L + "m " + wholeSeconds % 60L + "s";
        }
        return stripRound(BigDecimal.valueOf(seconds).setScale(1, RoundingMode.HALF_UP)) + "s";
    }

    public static String formatSigned(double value, int decimals) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        BigDecimal rounded = BigDecimal.valueOf(value).setScale(decimals, RoundingMode.HALF_UP);
        if (rounded.signum() == 0) {
            return "0";
        }
        return stripRound(rounded);
    }

    public static long[] stackParts(long amount) {
        long safeAmount = Math.max(0L, amount);
        return new long[]{safeAmount / itemsPerStack, safeAmount % itemsPerStack};
    }

    public static String formatCompactCount(double value) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        if (Math.abs(value) < thousand) {
            return formatSigned(value, 1);
        }
        return formatAmount(Math.round(value));
    }

    private static String stripRound(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
