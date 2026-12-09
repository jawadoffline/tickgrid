package io.github.tickgrid.bench;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplayDecoderTest {
    @Test
    void matchesLineDecoderAcrossShortReads() throws IOException {
        String csv = ReplayDecoder.HEADER + "\n0,S000019,100,2\n"
                + "0,S499999,125,10\n2400,S000000,9223372036854775807,1\n"
                + "9223372036854775807,S2147483647,9,9223372036854775807\n";
        for (int chunk : new int[]{1, 7, 32, 8192}) {
            var bytes = ReplayDecoder.open(stream(csv, chunk), true);
            var lines = ReplayDecoder.open(stream(csv, chunk), false);
            var actual = new ReplayDecoder.Trade();
            var expected = new ReplayDecoder.Trade();
            int rows = 0;
            while (lines.next(expected)) {
                assertTrue(bytes.next(actual));
                assertEquals(expected.timestamp, actual.timestamp);
                assertEquals(expected.instrument, actual.instrument);
                assertEquals(expected.price, actual.price);
                assertEquals(expected.quantity, actual.quantity);
                rows++;
            }
            assertEquals(4, rows);
            assertFalse(bytes.next(actual));
        }
    }

    @Test
    void rejectsTruncationAndIntegerOverflow() throws IOException {
        assertThrows(IOException.class, () -> ReplayDecoder.open(stream("timestamp_ms", 3), true));
        for (String row : new String[]{"0,S000001,1,2", "0,S000001,1,\n", "0,S2147483648,1,1\n",
                "0,S000001,1,9223372036854775808\n", "0,X000001,1,1\n", "0,S000001,1,1,2\n"}) {
            var decoder = ReplayDecoder.open(stream(ReplayDecoder.HEADER + "\n" + row, 3), true);
            assertThrows(IOException.class, () -> decoder.next(new ReplayDecoder.Trade()), row);
        }
    }

    private static ByteArrayInputStream stream(String csv, int chunk) {
        return new ByteArrayInputStream(csv.getBytes(StandardCharsets.US_ASCII)) {
            @Override
            public synchronized int read(byte[] bytes, int offset, int length) {
                return super.read(bytes, offset, Math.min(chunk, length));
            }
        };
    }
}
