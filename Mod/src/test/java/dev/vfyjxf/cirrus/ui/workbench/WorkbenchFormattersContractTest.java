package dev.vfyjxf.cirrus.ui.workbench;

import dev.vfyjxf.cirrus.api.content.value.ComponentStackKey;
import dev.vfyjxf.cirrus.planning.adapter.OfflineContentTypes;
import dev.vfyjxf.cirrus.ui.workbench.paint.OreUiSlotAmount;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkbenchFormattersContractTest {

    @Test
    void formatAmountUsesKAndMSuffixesWithOneDecimal() {
        assertEquals("0", WorkbenchFormatters.formatAmount(0L));
        assertEquals("999", WorkbenchFormatters.formatAmount(999L));
        assertEquals("1k", WorkbenchFormatters.formatAmount(1000L));
        assertEquals("1.2k", WorkbenchFormatters.formatAmount(1234L));
        assertEquals("2.5k", WorkbenchFormatters.formatAmount(2500L));
        assertEquals("1M", WorkbenchFormatters.formatAmount(999_999L));
        assertEquals("1.2M", WorkbenchFormatters.formatAmount(1_234_567L));
        assertEquals("1G", WorkbenchFormatters.formatAmount(1_000_000_000L));
        assertEquals("-1.2k", WorkbenchFormatters.formatAmount(-1234L));
        assertEquals("-999", WorkbenchFormatters.formatAmount(-999L));
    }

    @Test
    void fluidFormattingDistinguishesMillibucketsBucketsAndScaledBucketsFromItemCounts() {
        ComponentStackKey water = OfflineContentTypes.fluid("minecraft:water");
        ComponentStackKey iron = OfflineContentTypes.item("minecraft:iron_ingot");
        assertTrue(WorkbenchFormatters.isFluid(water));
        assertFalse(WorkbenchFormatters.isFluid(iron));

        assertEquals("0mB", WorkbenchFormatters.formatFluidAmount(0L));
        assertEquals("500mB", WorkbenchFormatters.formatFluidAmount(500L));
        assertEquals("1B", WorkbenchFormatters.formatFluidAmount(1_000L));
        assertEquals("1.5B", WorkbenchFormatters.formatFluidAmount(1_500L));
        assertEquals("250B", WorkbenchFormatters.formatFluidAmount(250_000L));
        assertEquals("1kB", WorkbenchFormatters.formatFluidAmount(1_000_000L));
        assertEquals("1.2MB", WorkbenchFormatters.formatFluidAmount(1_200_000_000L));
        assertEquals("1GB", WorkbenchFormatters.formatFluidAmount(1_000_000_000_000L));

        assertEquals("500 mB", WorkbenchFormatters.formatFluidDetailed(500L));
        assertEquals("1.5 B (1,500 mB)", WorkbenchFormatters.formatFluidDetailed(1_500L));
        assertEquals("1k B (1,000,000 mB)", WorkbenchFormatters.formatFluidDetailed(1_000_000L));

        assertEquals("1.5B", WorkbenchFormatters.formatResourceFlow(water, 1_500L));
        assertEquals("500mB", WorkbenchFormatters.formatResourceFlow(water, 500L));
        assertEquals("\u00d71.5k", WorkbenchFormatters.formatResourceFlow(iron, 1_500L));
        assertEquals("\u00d71G", WorkbenchFormatters.formatResourceFlow(iron, 1_000_000_000L));

        assertEquals("500mB", OreUiSlotAmount.format(water, 500L));
        assertEquals("1B", OreUiSlotAmount.format(water, 1_000L));
        assertEquals("1kB", OreUiSlotAmount.format(water, 1_000_000L));
        assertEquals("", OreUiSlotAmount.format(iron, 1L));
        assertEquals("1G", OreUiSlotAmount.format(iron, 1_000_000_000L));

        assertEquals(500L, OreUiSlotAmount.parseCount("500mB"));
        assertEquals(1_000L, OreUiSlotAmount.parseCount("1B"));
        assertEquals(1_500L, OreUiSlotAmount.parseCount("1.5B"));
        assertEquals(1_000_000L, OreUiSlotAmount.parseCount("1kB"));
        assertEquals(1_000_000_000L, OreUiSlotAmount.parseCount("1MB"));
        assertEquals(1_000_000_000L, OreUiSlotAmount.parseCount("1G"));
    }

    @Test
    void formatPercentRoundsToWholePercent() {
        assertEquals("38%", WorkbenchFormatters.formatPercent(0.384));
        assertEquals("0%", WorkbenchFormatters.formatPercent(0.0));
        assertEquals("100%", WorkbenchFormatters.formatPercent(1.0));
        assertEquals("50%", WorkbenchFormatters.formatPercent(0.5));
        assertEquals("0%", WorkbenchFormatters.formatPercent(Double.NaN));
    }

    @Test
    void formatSecondsSplitsMinutesAndKeepsOneDecimalBelowAMinute() {
        assertEquals("0s", WorkbenchFormatters.formatSeconds(0.0));
        assertEquals("4.2s", WorkbenchFormatters.formatSeconds(4.23));
        assertEquals("4s", WorkbenchFormatters.formatSeconds(4.0));
        assertEquals("59.9s", WorkbenchFormatters.formatSeconds(59.94));
        assertEquals("1m 32s", WorkbenchFormatters.formatSeconds(92.0));
        assertEquals("1m 0s", WorkbenchFormatters.formatSeconds(60.0));
        assertEquals("0s", WorkbenchFormatters.formatSeconds(-3.0));
    }

    @Test
    void formatSignedStripsTrailingZerosAndSignsZeroOnce() {
        assertEquals("-45.2", WorkbenchFormatters.formatSigned(-45.23, 1));
        assertEquals("0", WorkbenchFormatters.formatSigned(0.0, 1));
        assertEquals("0", WorkbenchFormatters.formatSigned(-0.04, 1));
        assertEquals("12", WorkbenchFormatters.formatSigned(12.0, 1));
        assertEquals("45.3", WorkbenchFormatters.formatSigned(45.25, 1));
        assertEquals("3.142", WorkbenchFormatters.formatSigned(3.14159, 3));
    }

    @Test
    void stackPartsSplitByItemsPerStack() {
        assertEquals(64, WorkbenchFormatters.itemsPerStack);
        assertArrayEquals(new long[]{0L, 0L}, WorkbenchFormatters.stackParts(0L));
        assertArrayEquals(new long[]{1L, 0L}, WorkbenchFormatters.stackParts(64L));
        assertArrayEquals(new long[]{2L, 1L}, WorkbenchFormatters.stackParts(129L));
        assertArrayEquals(new long[]{0L, 63L}, WorkbenchFormatters.stackParts(63L));
    }

    @Test
    void formatCompactCountRoundsToAtMostOneDecimal() {
        assertEquals("0", WorkbenchFormatters.formatCompactCount(0.0));
        assertEquals("7", WorkbenchFormatters.formatCompactCount(7.0));
        assertEquals("12.3", WorkbenchFormatters.formatCompactCount(12.34));
        assertEquals("1.2k", WorkbenchFormatters.formatCompactCount(1234.56));
        assertEquals("1M", WorkbenchFormatters.formatCompactCount(999_999.4));
    }
}
