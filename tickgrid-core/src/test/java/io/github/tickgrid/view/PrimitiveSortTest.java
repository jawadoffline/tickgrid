package io.github.tickgrid.view;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PrimitiveSortTest {

    private static void sort(long[] keys, int[] slots, boolean desc) {
        PrimitiveSort.sort(keys, slots, keys.length,
                new long[keys.length], new int[slots.length], desc);
    }

    @Test
    void sortsKeysAndPermutesSlotsTogether() {
        long[] keys = {30, 10, 20};
        int[] slots = {100, 101, 102};
        sort(keys, slots, false);
        assertArrayEquals(new long[]{10, 20, 30}, keys);
        assertArrayEquals(new int[]{101, 102, 100}, slots);
    }

    @Test
    void sortsDescending() {
        long[] keys = {30, 10, 20};
        int[] slots = {100, 101, 102};
        sort(keys, slots, true);
        assertArrayEquals(new long[]{30, 20, 10}, keys);
        assertArrayEquals(new int[]{100, 102, 101}, slots);
    }

    @Test
    void handlesTrivialSizes() {
        long[] empty = {};
        int[] emptySlots = {};
        sort(empty, emptySlots, false);            // must not throw

        long[] one = {5};
        int[] oneSlot = {7};
        sort(one, oneSlot, false);
        assertArrayEquals(new int[]{7}, oneSlot);
    }

    @Test
    void isStableOnTies() {
        long[] keys = {1, 1, 1, 1, 1, 1};
        int[] slots = {5, 3, 9, 1, 8, 2};
        sort(keys, slots, false);
        assertArrayEquals(new int[]{5, 3, 9, 1, 8, 2}, slots, "ties must not be reordered");
    }

    @Test
    void isStableOnTiesWhenDescending() {
        long[] keys = {2, 1, 2, 1};
        int[] slots = {10, 11, 12, 13};
        sort(keys, slots, true);
        assertArrayEquals(new long[]{2, 2, 1, 1}, keys);
        assertArrayEquals(new int[]{10, 12, 11, 13}, slots);
    }

    @Test
    void leavesAlreadyOrderedPrefixAndScratchUntouched() {
        for (boolean descending : new boolean[]{false, true}) {
            long first = descending ? Long.MAX_VALUE : Long.MIN_VALUE;
            long last = descending ? Long.MIN_VALUE : Long.MAX_VALUE;
            long[] keys = {first, 0, 0, last, first};
            int[] slots = {4, 3, 2, 1, 0};
            long[] keyScratch = {17, 17, 17, 17};
            int[] slotScratch = {19, 19, 19, 19};
            PrimitiveSort.sort(keys, slots, 4, keyScratch, slotScratch, descending);
            assertArrayEquals(new long[]{first, 0, 0, last, first}, keys);
            assertArrayEquals(new int[]{4, 3, 2, 1, 0}, slots);
            assertArrayEquals(new long[]{17, 17, 17, 17}, keyScratch);
            assertArrayEquals(new int[]{19, 19, 19, 19}, slotScratch);
        }
    }

    @Test
    void stillSortsWhenOnlyTheTailIsOutOfOrder() {
        long[] keys = {1, 2, 3, 4, 2};
        int[] slots = {10, 11, 12, 13, 14};
        sort(keys, slots, false);
        assertArrayEquals(new long[]{1, 2, 2, 3, 4}, keys);
        assertArrayEquals(new int[]{10, 11, 14, 12, 13}, slots);
    }

    @Test
    void radixPathPreservesStableOrderAcrossSignedNarrowRanges() {
        int[] counts = new int[PrimitiveSort.RADIX_COUNTS_SIZE];
        assertMatchesStableOrder(-35_000, 255, false, false, counts);
        assertMatchesStableOrder(-35_000, 256, true, false, counts);
        assertMatchesStableOrder(-35_000, 65_536, false, false, counts);
        assertMatchesStableOrder(Long.MIN_VALUE, 131_070, true, false, counts);
        assertMatchesStableOrder(Long.MAX_VALUE - 131_071, 131_071, false, false, counts);
        assertMatchesStableOrder(-35_000, 0xFF_FFFF, true, false, counts);
        assertMatchesStableOrder(-35_000, 255, false, false, counts);
        assertMatchesStableOrder(-35_000, 256, false, true, counts);
    }

    private static void assertMatchesStableOrder(long base, int span, boolean descending, boolean fullRange,
                                                 int[] counts) {
        int n = 5000;
        long[] keys = new long[n + 1];
        int[] slots = new int[n + 1];
        var random = new Random(45);
        for (int i = 0; i < n; i++) {
            keys[i] = base + random.nextInt(31) * (long) span / 30;
            slots[i] = Integer.MIN_VALUE + i;
        }
        if (fullRange) {
            keys[0] = Long.MAX_VALUE;
            keys[n - 1] = Long.MIN_VALUE;
        }
        keys[n] = 123;
        slots[n] = -1;
        long[] original = keys.clone();
        PrimitiveSort.sort(keys, slots, n, new long[n], new int[n], descending, counts);
        for (int i = 0; i < n; i++) {
            assertEquals(original[slots[i] - Integer.MIN_VALUE], keys[i]);
            if (i > 0) {
                assertTrue(descending ? keys[i - 1] >= keys[i] : keys[i - 1] <= keys[i]);
                if (keys[i - 1] == keys[i]) assertTrue(slots[i - 1] < slots[i]);
            }
        }
        assertEquals(123, keys[n]);
        assertEquals(-1, slots[n]);
    }

    @Test
    void handlesExtremeValues() {
        long[] keys = {Long.MAX_VALUE, Long.MIN_VALUE, 0, -1, 1};
        int[] slots = {0, 1, 2, 3, 4};
        sort(keys, slots, false);
        assertArrayEquals(new long[]{Long.MIN_VALUE, -1, 0, 1, Long.MAX_VALUE}, keys,
                "descending negation would overflow on MIN_VALUE; the flag must be used instead");
    }

    @Test
    void matchesJdkSortOnRandomInput() {
        Random rnd = new Random(20260823);
        for (int trial = 0; trial < 60; trial++) {
            int n = rnd.nextInt(400) + 1;
            long[] keys = new long[n];
            int[] slots = new int[n];
            for (int i = 0; i < n; i++) {
                keys[i] = rnd.nextInt(50) - 25;    // a small range, so plenty of ties
                slots[i] = i;
            }
            long[] expected = keys.clone();
            Arrays.sort(expected);

            sort(keys, slots, false);
            assertArrayEquals(expected, keys, "trial " + trial);

            // Stability: within a run of equal keys, the original slots must stay ascending,
            // because slots started in ascending order.
            for (int i = 1; i < n; i++) {
                if (keys[i] == keys[i - 1]) {
                    assertTrue(slots[i] > slots[i - 1], "unstable at " + i + " in trial " + trial);
                }
            }
        }
    }

    @Test
    void sortsAtScaleWithoutScratchGrowth() {
        int n = 200_000;
        Random rnd = new Random(7);
        long[] keys = new long[n];
        int[] slots = new int[n];
        for (int i = 0; i < n; i++) {
            keys[i] = rnd.nextLong();
            slots[i] = i;
        }
        long[] expected = keys.clone();
        Arrays.sort(expected);

        long[] ks = new long[n];
        int[] ss = new int[n];
        PrimitiveSort.sort(keys, slots, n, ks, ss, false);
        assertArrayEquals(expected, keys);
    }

    @Test
    void rejectsUndersizedScratch() {
        assertThrows(IllegalArgumentException.class, () ->
                PrimitiveSort.sort(new long[4], new int[4], 4, new long[2], new int[4], false));
    }

    // ------------------------------------------------------- double ordering

    @Test
    void sortableDoubleBitsOrderMatchesNumericOrder() {
        double[] values = {
                Double.NEGATIVE_INFINITY, -1e300, -1.5, -0.0, 0.0, Double.MIN_VALUE,
                1.5, 1e300, Double.POSITIVE_INFINITY
        };
        long previous = Long.MIN_VALUE;
        for (double d : values) {
            long mapped = PrimitiveSort.sortableDoubleBits(Double.doubleToRawLongBits(d));
            assertTrue(mapped >= previous, "ordering broke at " + d);
            previous = mapped;
        }
    }

    /**
     * Raw bits happen to order a negative below a positive correctly — the sign bit does that on
     * its own. Where they break is <em>among</em> negatives: a larger magnitude means larger bits
     * but a smaller number, so the whole negative range runs backwards. On a change-percent column
     * that puts the worst faller at the top of an ascending sort.
     */
    @Test
    void sortableDoubleBitsFixesTheReversedNegativeRange() {
        long rawMinusOne = Double.doubleToRawLongBits(-1.0);
        long rawMinusTwo = Double.doubleToRawLongBits(-2.0);
        assertTrue(rawMinusTwo > rawMinusOne,
                "raw bits really do order -2.0 above -1.0, which is why the mapping is needed");

        long mappedMinusOne = PrimitiveSort.sortableDoubleBits(rawMinusOne);
        long mappedMinusTwo = PrimitiveSort.sortableDoubleBits(rawMinusTwo);
        assertTrue(mappedMinusTwo < mappedMinusOne, "-2.0 must sort below -1.0");

        long mappedPlusOne = PrimitiveSort.sortableDoubleBits(Double.doubleToRawLongBits(1.0));
        assertTrue(mappedMinusOne < mappedPlusOne, "negatives must stay below positives");
    }

    @Test
    void sortableDoubleBitsAgreesWithJdkOnRandomDoubles() {
        Random rnd = new Random(11);
        for (int i = 0; i < 20_000; i++) {
            double a = rnd.nextBoolean() ? rnd.nextGaussian() * 1e6 : rnd.nextGaussian();
            double b = rnd.nextBoolean() ? rnd.nextGaussian() * 1e6 : rnd.nextGaussian();
            long ma = PrimitiveSort.sortableDoubleBits(Double.doubleToRawLongBits(a));
            long mb = PrimitiveSort.sortableDoubleBits(Double.doubleToRawLongBits(b));
            assertEquals(Math.signum(Double.compare(a, b)), Math.signum(Long.compare(ma, mb)),
                    "disagreed on " + a + " vs " + b);
        }
    }
}
