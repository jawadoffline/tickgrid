package io.github.tickgrid.view;

import java.util.Arrays;

/**
 * Stable sorting over parallel {@code long[]} keys and {@code int[]} slots.
 *
 * <h2>Why not {@code Arrays.sort}</h2>
 * Sorting an {@code int[]} of slots by an external key needs a comparator, and a comparator needs
 * {@code Integer[]} — boxing a million slots on every re-sort. The primitive overload cannot help
 * because the key lives in another array. So the sort permutes both arrays together.
 *
 * <h2>Why merge sort rather than quicksort</h2>
 * Stability is a visible property here, not a theoretical one. A blotter has ties everywhere — a
 * hundred symbols with zero volume, a whole column of identical statuses — and an unstable sort
 * reshuffles those rows on every recompute. At 4 Hz that is a grid that will not sit still under
 * the cursor. Merge sort keeps equal-key rows in their previous relative order, so ties stay put.
 * It also gives a guaranteed O(n log n) rather than a quadratic worst case on adversarial input.
 *
 * <p>The cost is a scratch buffer the size of the input, which the caller owns and reuses.
 * The view model also supplies byte counts for a radix path on large inputs with a narrow key range.
 */
public final class PrimitiveSort {
    private static final int RADIX_BUCKETS = 256;
    private static final int RADIX_MASK = RADIX_BUCKETS - 1;
    static final int RADIX_COUNTS_SIZE = 3 * RADIX_BUCKETS;
    private static final int RADIX_MIN_ROWS = 4096;
    // Three byte passes cover this span, including when the range crosses zero.
    private static final long RADIX_MAX_SPAN = 0xFF_FFFFL;


    private PrimitiveSort() {
    }

    /**
     * Sorts {@code slots[0..n)} by {@code keys[0..n)}, permuting both. Stable.
     *
     * @param keyScratch  scratch of at least {@code n}, owned by the caller
     * @param slotScratch scratch of at least {@code n}, owned by the caller
     */
    public static void sort(long[] keys, int[] slots, int n,
                            long[] keyScratch, int[] slotScratch, boolean descending) {
        sort(keys, slots, n, keyScratch, slotScratch, descending, null);
    }

    static void sort(long[] keys, int[] slots, int n, long[] keyScratch, int[] slotScratch,
                     boolean descending, int[] radixCounts) {
        if (n < 2) return;
        if (keyScratch.length < n || slotScratch.length < n) {
            throw new IllegalArgumentException("scratch too small for n=" + n);
        }
        // A stable sort leaves an already ordered prefix exactly as it is. Scanning once avoids
        // copying every key and slot through the full merge tree on repeated view recomputes.
        if (isOrdered(keys, n, descending)) return;
        if (radixCounts != null && n >= RADIX_MIN_ROWS) {
            long min = keys[0];
            long max = keys[0];
            for (int i = 1; i < n; i++) {
                min = Math.min(min, keys[i]);
                max = Math.max(max, keys[i]);
            }
            long span = max - min;
            if (Long.compareUnsigned(span, RADIX_MAX_SPAN) <= 0) {
                radixSort(keys, slots, n, keyScratch, descending, min, max, span, radixCounts);
                return;
            }
        }

        long[] srcK = keys, dstK = keyScratch;
        int[] srcS = slots, dstS = slotScratch;
        boolean inScratch = false;

        for (int width = 1; width < n; width <<= 1) {
            for (int lo = 0; lo < n; lo += width << 1) {
                final int mid = Math.min(lo + width, n);
                final int hi = Math.min(lo + (width << 1), n);
                merge(srcK, srcS, dstK, dstS, lo, mid, hi, descending);
            }
            long[] tk = srcK; srcK = dstK; dstK = tk;
            int[] ts = srcS; srcS = dstS; dstS = ts;
            inScratch = !inScratch;
        }

        if (inScratch) {
            System.arraycopy(srcK, 0, keys, 0, n);
            System.arraycopy(srcS, 0, slots, 0, n);
        }
    }

    private static boolean isOrdered(long[] keys, int n, boolean descending) {
        for (int i = 1; i < n; i++) {
            if (descending ? keys[i - 1] < keys[i] : keys[i - 1] > keys[i]) return false;
        }
        return true;
    }

    /**
     * Pack the 24-bit key offset above the 32-bit slot so each scatter moves one word.
     * Histogram counts are independent of order, so collect them for all passes during packing.
     */
    private static void radixSort(long[] keys, int[] slots, int n, long[] keyScratch,
                                  boolean descending, long min, long max, long span, int[] counts) {
        long base = descending ? max : min;
        int passes = (Long.SIZE - Long.numberOfLeadingZeros(span) + Byte.SIZE - 1) / Byte.SIZE;
        Arrays.fill(counts, 0, passes * RADIX_BUCKETS, 0);
        for (int i = 0; i < n; i++) {
            // Subtracting from max reverses the key order without negating signed long keys.
            int offset = (int) (descending ? base - keys[i] : keys[i] - base);
            keys[i] = ((long) offset << Integer.SIZE) | Integer.toUnsignedLong(slots[i]);
            counts[offset & RADIX_MASK]++;
            if (passes >= 2) {
                counts[RADIX_BUCKETS + ((offset >>> 8) & RADIX_MASK)]++;
            }
            if (passes == 3) {
                counts[2 * RADIX_BUCKETS + (offset >>> 16)]++;
            }
        }

        long[] source = keys;
        long[] destination = keyScratch;
        for (int pass = 0; pass < passes; pass++) {
            int histogram = pass * RADIX_BUCKETS;
            int shift = Integer.SIZE + pass * Byte.SIZE;
            int start = 0;
            for (int bucket = histogram; bucket < histogram + RADIX_BUCKETS; bucket++) {
                int size = counts[bucket];
                counts[bucket] = start;
                start += size;
            }
            for (int i = 0; i < n; i++) {
                long entry = source[i];
                int bucket = histogram + ((int) (entry >>> shift) & RADIX_MASK);
                destination[counts[bucket]++] = entry;
            }
            long[] swap = source;
            source = destination;
            destination = swap;
        }
        for (int i = 0; i < n; i++) {
            long entry = source[i];
            long offset = entry >>> Integer.SIZE;
            keys[i] = descending ? base - offset : base + offset;
            slots[i] = (int) entry;
        }
    }

    private static void merge(long[] srcK, int[] srcS, long[] dstK, int[] dstS,
                              int lo, int mid, int hi, boolean descending) {
        int i = lo, j = mid, k = lo;
        while (i < mid && j < hi) {
            // Taking the left run on ties is what makes this stable.
            final boolean takeLeft = descending ? srcK[i] >= srcK[j] : srcK[i] <= srcK[j];
            if (takeLeft) {
                dstK[k] = srcK[i]; dstS[k] = srcS[i]; i++;
            } else {
                dstK[k] = srcK[j]; dstS[k] = srcS[j]; j++;
            }
            k++;
        }
        while (i < mid) { dstK[k] = srcK[i]; dstS[k] = srcS[i]; i++; k++; }
        while (j < hi)  { dstK[k] = srcK[j]; dstS[k] = srcS[j]; j++; k++; }
    }

    /**
     * Maps raw IEEE-754 bits to a signed long whose natural order matches numeric order.
     *
     * <p>Raw double bits do not sort correctly as longs: negatives run backwards, because a larger
     * magnitude means larger bits while meaning a smaller number. Flipping every bit but the sign
     * for negative values reverses that run and leaves them below the positives, where they belong.
     * NaN sorts to the top, which is where an unknown value should sit in a blotter.
     */
    public static long sortableDoubleBits(long rawBits) {
        return rawBits ^ ((rawBits >> 63) & 0x7FFF_FFFF_FFFF_FFFFL);
    }
}
