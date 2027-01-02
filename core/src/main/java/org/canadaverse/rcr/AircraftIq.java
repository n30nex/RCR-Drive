package org.canadaverse.rcr;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ProtocolException;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/** Streaming unsigned interleaved I/Q at exactly two samples per Mode S bit. */
public final class AircraftIq {
    public static final int SAMPLE_RATE = 2_000_000;
    public static final int FREQUENCY = 1_090_000_000;
    public static final int BLOCK_BYTES = 32768;
    private static final int WINDOW = 16 + 112 * 2;
    private final int[] power = new int[BLOCK_BYTES / 2 + WINDOW];
    private final byte[] frame = new byte[14];
    private final AircraftDecoder decoder;
    private int size;
    private int pendingI = -1;

    public AircraftIq(AircraftDecoder decoder) {
        this.decoder = decoder;
    }

    public static void readHeader(InputStream input) throws IOException {
        DataInputStream data = new DataInputStream(input);
        if (data.readInt() != 0x52544c30) throw new ProtocolException("Expected RTL0");
        data.readInt(); // Tuner type
        data.readInt(); // Number of gain settings
    }

    /** The caller owns input and closes its transport to unblock a pending read on stop. */
    public void receive(InputStream input, BooleanSupplier stopped, LongSupplier elapsed,
                        LongSupplier utc, LongConsumer progress) throws IOException {
        if (stopped.getAsBoolean()) return;
        readHeader(input);
        byte[] block = new byte[BLOCK_BYTES];
        while (!stopped.getAsBoolean()) {
            int n = input.read(block);
            if (n < 0 || stopped.getAsBoolean()) return;
            if (n == 0) continue;
            boolean hasSample = n >= 2 || pendingI >= 0;
            long now = elapsed.getAsLong();
            feed(block, n, now, utc.getAsLong());
            if (hasSample) progress.accept(now);
        }
    }

    public void feed(byte[] bytes, int length, long elapsedMs, long utcMs) {
        if (length < 0 || length > bytes.length) throw new IllegalArgumentException("length");
        int offset = 0;
        while (offset < length) {
            int end = offset + Math.min(BLOCK_BYTES, length - offset);
            if (pendingI >= 0) {
                power[size++] = energy(pendingI, bytes[offset++] & 255);
                pendingI = -1;
            }
            while (offset + 1 < end) {
                power[size++] = energy(bytes[offset] & 255, bytes[offset + 1] & 255);
                offset += 2;
            }
            if (offset < end) pendingI = bytes[offset++] & 255;
            scan(elapsedMs, utcMs);
        }
    }

    private static int energy(int i, int q) {
        int x = 2 * i - 255;
        int y = 2 * q - 255;
        return x * x + y * y;
    }

    private void scan(long elapsedMs, long utcMs) {
        int p = 0;
        while (size - p >= WINDOW) {
            if (preamble(p) && slice(p + 16) && decoder.accept(frame, elapsedMs, utcMs)) {
                p += WINDOW;
            } else {
                p++;
            }
        }
        if (p != 0) {
            size -= p;
            System.arraycopy(power, p, power, 0, size);
        }
    }

    private boolean preamble(int p) {
        // Four half-microsecond pulses at 0, 1, 3.5 and 4.5 us, separated by quiet gaps.
        int[] a = power;
        if (a[p] <= a[p + 1] || a[p + 2] <= a[p + 1] || a[p + 2] <= a[p + 3]
                || a[p + 7] <= a[p + 6] || a[p + 7] <= a[p + 8]
                || a[p + 9] <= a[p + 8] || a[p + 9] <= a[p + 10]) return false;
        int gap = a[p + 4] + a[p + 5] + a[p + 11] + a[p + 12] + a[p + 13] + a[p + 14];
        int weakest = Math.min(Math.min(a[p], a[p + 2]), Math.min(a[p + 7], a[p + 9]));
        return weakest > 32 && weakest * 3 > gap;
    }

    private boolean slice(int start) {
        int p = start;
        for (int j = 0; j < frame.length; j++) {
            int value = 0;
            for (int bit = 0; bit < 8; bit++) {
                int difference = power[p] - power[p + 1];
                if (difference == 0) return false;
                value = value * 2 + (difference > 0 ? 1 : 0);
                p += 2;
            }
            if (j == 0 && (value >> 3) != 17) return false;
            frame[j] = (byte) value;
        }
        return true;
    }
}
