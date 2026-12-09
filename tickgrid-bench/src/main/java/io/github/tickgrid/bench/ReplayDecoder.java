package io.github.tickgrid.bench;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Decodes the integer-valued, ASCII CSV fixture emitted by the replay benchmark. */
interface ReplayDecoder {
    String HEADER = "timestamp_ms,symbol,price,quantity";

    boolean next(Trade trade) throws IOException;

    static ReplayDecoder open(InputStream input, boolean bytes) throws IOException {
        return bytes ? new Bytes(input) : new Lines(input);
    }

    final class Trade {
        long timestamp;
        int instrument;
        long price;
        long quantity;
    }

    /** Original line decoder retained as a benchmark control. */
    final class Lines implements ReplayDecoder {
        private final BufferedReader reader;

        Lines(InputStream input) throws IOException {
            reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.US_ASCII));
            if (!HEADER.equals(reader.readLine())) throw new IOException("invalid TickReplay header");
        }

        @Override
        public boolean next(Trade trade) throws IOException {
            String line = reader.readLine();
            if (line == null) return false;
            int first = line.indexOf(',');
            int second = line.indexOf(',', first + 1);
            int third = line.indexOf(',', second + 1);
            trade.timestamp = Long.parseLong(line, 0, first, 10);
            trade.instrument = Integer.parseInt(line, first + 2, second, 10);
            trade.price = Long.parseLong(line, second + 1, third, 10);
            trade.quantity = Long.parseLong(line, third + 1, line.length(), 10);
            return true;
        }
    }

    /** Parses canonical TickReplay output without constructing per-trade strings. */
    final class Bytes implements ReplayDecoder {
        private final InputStream input;
        private final byte[] buffer = new byte[64 * 1024];
        private int position;
        private int limit;

        Bytes(InputStream input) throws IOException {
            this.input = input;
            for (int i = 0; i < HEADER.length(); i++) {
                if (read() != HEADER.charAt(i)) throw new IOException("invalid TickReplay header");
            }
            if (read() != '\n') throw new IOException("invalid TickReplay header terminator");
        }

        @Override
        public boolean next(Trade trade) throws IOException {
            int first = read();
            if (first == -1) return false;
            trade.timestamp = integer(first, ',');
            if (read() != 'S') throw new IOException("invalid benchmark symbol");
            long instrument = integer(read(), ',');
            if (instrument > Integer.MAX_VALUE) throw new IOException("benchmark instrument ID is out of range");
            trade.instrument = (int) instrument;
            trade.price = integer(read(), ',');
            trade.quantity = integer(read(), '\n');
            return true;
        }

        private long integer(int first, int separator) throws IOException {
            long value = 0;
            int digits = 0;
            for (int ch = first; ch != separator; ch = read()) {
                int digit = ch - '0';
                if (digit < 0 || digit > 9) throw new IOException("invalid or truncated benchmark integer");
                if (++digits >= 19 && (value > Long.MAX_VALUE / 10
                        || (value == Long.MAX_VALUE / 10 && digit > Long.MAX_VALUE % 10))) {
                    throw new IOException("benchmark integer is out of range");
                }
                value = value * 10 + digit;
            }
            if (digits == 0) throw new IOException("missing benchmark integer");
            return value;
        }

        private int read() throws IOException {
            while (position == limit) {
                limit = input.read(buffer);
                position = 0;
                if (limit < 0) {
                    limit = 0;
                    return -1;
                }
            }
            return buffer[position++] & 0xff;
        }
    }
}
