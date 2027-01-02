package org.canadaverse.rcr;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.net.ProtocolException;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Generated messages and waveforms only. Runs under JUnit or directly on a Java 17 JVM. */
public final class AircraftVectors {
    private static final long ID = 0x204834b1ca0820L; // "RCR12   "
    private static final long UTC = 1704067200123L;

    public static void main(String[] args) throws Exception {
        parityAndFields();
        positions();
        livePositions();
        samples();
        lifecycle();
        boundAndExport();
        System.out.println("Aircraft synthetic checks passed: parity, fields, CPR, drive windows, I/Q, cancellation, limits and SBS.");
    }

    private static void check(boolean ok, String why) {
        if (!ok) throw new AssertionError(why);
    }

    // Independent polynomial long division on an expanded bit array, not the decoder's LFSR.
    private static byte[] frame(int header, int address, long me) {
        byte[] bytes = new byte[14];
        bytes[0] = (byte) header;
        for (int i = 0; i < 3; i++) bytes[3 - i] = (byte) (address >>> (8 * i));
        for (int i = 0; i < 7; i++) bytes[10 - i] = (byte) (me >>> (8 * i));
        int[] bits = new int[112];
        for (int i = 0; i < 88; i++) bits[i] = bytes[i / 8] >> (7 - i % 8) & 1;
        for (int i = 0; i < 88; i++) {
            if (bits[i] == 0) continue;
            for (int k = 0; k <= 24; k++) bits[i + k] ^= 0x1fff409 >> (24 - k) & 1;
        }
        for (int i = 88; i < 112; i++) bytes[i / 8] |= (byte) (bits[i] << (7 - i % 8));
        return bytes;
    }

    static void parityAndFields() {
        AircraftDecoder d = new AircraftDecoder();
        byte[] valid = HexFormat.of().parseHex("8d010203204834b1ca08209c019d");
        check(Arrays.equals(valid, frame(0x8d, 0x010203, ID)), "independent parity fixture");
        for (int i = 0; i < 112; i++) {
            byte[] bad = valid.clone();
            bad[i / 8] ^= (byte) (1 << (i % 8));
            check(!d.accept(bad, 0, UTC), "bit flip " + i);
        }
        check(!d.accept(null, 0, UTC) && !d.accept(new byte[13], 0, UTC), "length");
        check(!d.accept(frame(0x95, 5, ID), 0, UTC), "non DF17 with correct parity");
        check(!d.accept(frame(0x89, 5, ID), 0, UTC), "reserved capability");
        for (int a : new int[]{0, 0xffffff}) check(!d.accept(frame(0x8d, a, ID), 0, UTC), "address");
        for (long payload : new long[]{0, 31L << 51, 0x20L << 48, ID | 63, 0x11L << 48 | (ID & 0xffffffffffffL),
                0x99L << 48, 0x9bL << 48, 0x58L << 48}) {
            check(!d.accept(frame(0x8d, 5, payload), 0, UTC), "invalid or unsupported payload");
        }
        check(d.count() == 0 && d.reports() == 0, "no false positives");
        check(d.accept(valid, 0, UTC) && d.accept(valid, 2, UTC), "valid repeated ID");
        check(d.count() == 1 && d.reports() == 2, "deduplication");
        check("RCR12".equals(d.snapshot().get(0).callsign), "callsign");
        long velocity = 0x99L << 48 | 1L << 42 | 31L << 32 | 41L << 21 | 1L << 19 | 11L << 10;
        check(d.accept(frame(0x8d, 5, velocity), 3, UTC), "velocity");
        AircraftReport v = d.snapshot().get(2);
        check(v.groundSpeedKt == 50 && v.trackDegrees == 323 && v.verticalRateFpm == -640, "vector signs");
        check(d.accept(frame(0x8d, 5, 0x9aL << 48 | 1L << 32 | 6L << 21), 4, UTC), "fast velocity");
        v = d.snapshot().get(3);
        check(v.groundSpeedKt == 20 && v.trackDegrees == 0 && v.verticalRateFpm == null, "scale, no rate");
        check(d.accept(frame(0x8d, 5, 0x99L << 48 | 1L << 32 | 1L << 21), 5, UTC), "stationary");
        check(d.snapshot().get(4).trackDegrees == null && d.count() == 2, "undefined track");
    }

    private static int encode(double degrees, int zones) {
        double scaled = degrees * zones / 360;
        return (int) Math.round((scaled - Math.floor(scaled)) * 131072) & 0x1ffff;
    }

    private static byte[] position(int address, int kind, double lat, double lon, int nl, int parity) {
        // 12000 ft Q=1, or a deliberately uninterpreted height word for geometric messages.
        int n = (12000 + 1000) / 25;
        int ac = ((n >> 4) << 5) | 16 | (n & 15);
        long me = (long) kind << 51 | (long) ac << 36 | (long) parity << 34
                | (long) encode(lat, 60 - parity) << 17 | encode(lon, Math.max(1, nl - parity));
        return frame(0x8d, address, me);
    }

    static void positions() {
        for (double[] values : new double[][]{{1.25, 179.99, 59}, {-45, -111.5, 42}, {88, 25, 1}}) {
            double y = values[0], x = values[1];
            int nl = (int) values[2];
            for (int first : new int[]{0, 1}) {
                AircraftDecoder d = new AircraftDecoder();
                check(d.accept(position(7, 11, y, x, nl, first), 10, UTC), "single altitude");
                AircraftReport a = d.snapshot().get(0);
                check(a.latitude == null && a.longitude == null && a.altitudeFeet == 12000, "no single fix");
                check(d.accept(position(7, 11, y, x, nl, 1 - first), 10010, UTC - 1000), "position pair");
                AircraftReport b = d.snapshot().get(1);
                check(b.latitude != null && Math.abs(b.latitude - y) < 0.00005
                        && Math.abs((b.longitude - x) * Math.cos(Math.toRadians(y))) < 0.0001, "global CPR");
            }
        }

        byte[] even = position(7, 11, 1, 1, 59, 0);
        byte[] odd = position(7, 11, 1, 1, 59, 1);
        for (int time : new int[]{-1, 10001}) {
            AircraftDecoder d = new AircraftDecoder();
            d.accept(even, 0, UTC);
            d.accept(odd, time, UTC);
            check(d.snapshot().get(1).latitude == null, "stale or reversed clock");
        }
        for (byte[] next : new byte[][]{even, position(8, 11, 1, 1, 59, 1), position(7, 11, 1.02, 1, 59, 1)}) {
            AircraftDecoder d = new AircraftDecoder();
            d.accept(even, 0, UTC);
            d.accept(next, 100, UTC);
            check(d.snapshot().get(1).latitude == null, "same parity, mixed addresses, jump");
        }
        AircraftDecoder d = new AircraftDecoder();
        d.accept(even, 0, UTC);
        check(!d.accept(position(7, 20, 1, 1, 59, 1), 200, UTC), "mixed height sources");
        check(d.accept(position(7, 20, 1, 1, 59, 0), 400, UTC), "geometric pair");
        check(d.snapshot().get(1).altitudeFeet == null && d.snapshot().get(1).latitude != null, "no invented altitude");
    }

    static void livePositions() {
        final long start = UTC / 1000;
        byte[] even = position(17, 11, 1.25, 2.5, 59, 0);
        byte[] odd = position(17, 11, 1.25, 2.5, 59, 1);
        byte[] damaged = odd.clone();
        damaged[13] ^= 1;
        class Trip {
            Long window;
            int reads;
            final List<Long> windows = new ArrayList<>();
            final List<AircraftReport> sent = new ArrayList<>();
            final AircraftLive live = new AircraftLive(() -> {
                reads++;
                return window;
            }, (w, report) -> {
                windows.add(w);
                sent.add(report);
            });
            final AircraftDecoder decoder = new AircraftDecoder(live);
        }

        Trip trip = new Trip();
        AircraftIq stream = new AircraftIq(trip.decoder);
        stream.feed(new byte[65536], 65536, 0, UTC);
        trip.decoder.accept(frame(0x8d, 17, ID), 1, UTC);
        trip.decoder.accept(frame(0x8d, 17, 0x99L << 48 | 31L << 32 | 41L << 21), 2, UTC);
        trip.decoder.accept(damaged, 3, UTC);
        check(trip.reads == 0, "noise, ID, velocity and bad CRC never poll eligibility");
        stream.feed(iq(even), 480, 10, UTC);
        stream.feed(iq(odd), 480, 20, UTC + 10);
        check(trip.sent.isEmpty() && trip.decoder.snapshot().get(3).latitude != null,
                "no live handoff for an offline pair");

        trip.window = start;
        check(trip.live.eligible(UTC + 20), "eligible");
        trip.decoder.snapshot();
        check(trip.sent.isEmpty(), "enabling and reading local history never replay");
        stream.feed(iq(even), 480, 30, UTC + 20);
        check(trip.sent.isEmpty(), "pre-opt-in half in same UTC second");
        stream.feed(iq(odd), 480, 40, UTC + 30);
        check(trip.sent.size() == 1 && trip.windows.get(0) == start, "eligible pair delivered once");
        AircraftReport fix = trip.sent.get(0);
        check(fix == trip.decoder.snapshot().get(5) && fix.type == 3 && fix.address == 17
                && fix.receivedMillis == UTC + 30 && fix.altitudeFeet == 12000
                && Math.abs(fix.latitude - 1.25) < 0.00005 && Math.abs(fix.longitude - 2.5) < 0.00005
                && fix.callsign == null && fix.trackDegrees == null && fix.groundSpeedKt == null
                && fix.verticalRateFpm == null, "fresh report only, no merged fields");
        trip.window = start + 1;
        trip.decoder.accept(even, 1010, UTC + 1000);
        check(trip.sent.size() == 1, "cannot pair across drives");
        trip.decoder.accept(odd, 1020, UTC + 1010);
        check(trip.sent.size() == 2 && trip.windows.get(1) == start + 1, "new drive needs two halves");
        trip.window = null;
        check(!trip.live.eligible(UTC + 1020), "lost eligibility");
        trip.window = start + 1;
        trip.decoder.accept(even, 1040, UTC + 1030);
        check(trip.sent.size() == 2, "no reuse after GPS loss and recovery");
        trip.window = null;
        trip.decoder.accept(odd, 1050, UTC + 1040);
        check(trip.sent.size() == 2 && trip.decoder.count() == 1, "opt-out keeps offline count");

        Trip invalid = new Trip();
        invalid.window = start;
        invalid.decoder.accept(even, 10, start * 1000 - 1);
        invalid.decoder.accept(odd, 150, UTC);
        invalid.decoder.accept(even, 151, UTC - 1);
        invalid.decoder.accept(odd, 152, UTC + 10001);
        invalid.decoder.accept(even, 10153, UTC + 10002);
        invalid.decoder.accept(even, 10154, UTC + 10003);
        invalid.decoder.accept(damaged, 10155, UTC + 10004);
        invalid.decoder.accept(position(18, 11, 1.25, 2.5, 59, 1), 10156, UTC + 10005);
        invalid.decoder.accept(position(17, 20, 1.25, 2.5, 59, 1), 10157, UTC + 10006);
        invalid.decoder.accept(position(17, 11, 1.27, 2.5, 59, 1), 10158, UTC + 10007);
        check(invalid.sent.isEmpty(), "pre-window, clock jumps, invalid, stale or mixed pairs");

        Trip geometric = new Trip();
        geometric.window = start;
        geometric.decoder.accept(position(19, 20, 1.25, 2.5, 59, 1), 0, UTC);
        check(geometric.sent.isEmpty(), "one geometric half alone is not a position");
        geometric.decoder.accept(position(19, 20, 1.25, 2.5, 59, 0), 50, UTC + 50);
        check(geometric.sent.size() == 1 && geometric.sent.get(0).altitudeFeet == null,
                "valid geometric fix with no fabricated barometric altitude");
        new AircraftDecoder(geometric.live).accept(position(19, 20, 1.25, 2.5, 59, 1), 60, UTC + 60);
        check(geometric.sent.size() == 1, "fresh receiver cannot see old receiver halves");

        int[] reads = {0};
        AircraftDecoder expired = new AircraftDecoder(new AircraftLive(
                () -> ++reads[0] <= 2 ? start : null,
                (w, r) -> { throw new AssertionError("window closed before dispatch"); }));
        expired.accept(even, 1, UTC);
        expired.accept(odd, 2, UTC + 1);
        check(reads[0] == 3 && expired.reports() == 2, "recheck at delivery");
        AircraftDecoder failing = new AircraftDecoder(new AircraftLive(() -> start,
                (w, r) -> { throw new IllegalStateException("synthetic failure"); }));
        failing.accept(even, 1, UTC);
        failing.accept(odd, 2, UTC + 1);
        check(failing.reports() == 2 && failing.count() == 1, "consumer cannot break offline decoder");
    }

    private static byte[] iq(byte[] frame) {
        boolean[] pulse = new boolean[240];
        for (int p : new int[]{0, 2, 7, 9}) pulse[p] = true;
        for (int i = 0; i < 112; i++) {
            int bit = frame[i / 8] >> (7 - i % 8) & 1;
            pulse[16 + i * 2 + 1 - bit] = true;
        }
        Random r = new Random(314159);
        byte[] out = new byte[480];
        for (int i = 0; i < pulse.length; i++) {
            double phase = 0.13 * i;
            double amp = (pulse[i] ? 72 : 0) + (i > 0 && pulse[i - 1] ? 13 : 0);
            out[2 * i] = (byte) (128 + amp * Math.cos(phase) + r.nextInt(9) - 4);
            out[2 * i + 1] = (byte) (128 + amp * Math.sin(phase) + r.nextInt(9) - 4);
        }
        return out;
    }

    static void samples() throws IOException {
        byte[] header = HexFormat.of().parseHex("52544c30000000050000001d");
        byte[] wave = iq(frame(0x8d, 11, ID));
        for (int length = 0; length < 12; length++) {
            try {
                AircraftIq.readHeader(new ByteArrayInputStream(header, 0, length));
                throw new AssertionError("short header");
            } catch (EOFException expected) { /* rejected */ }
        }
        try {
            AircraftIq.readHeader(new ByteArrayInputStream(wave));
            throw new AssertionError("non RTL0 stream");
        } catch (ProtocolException expected) { /* rejected */ }

        for (int cut = 1; cut < wave.length; cut++) {
            AircraftDecoder d = new AircraftDecoder();
            AircraftIq iq = new AircraftIq(d);
            iq.feed(wave, cut, 0, UTC);
            check(d.reports() == 0, "partial frame");
            iq.feed(Arrays.copyOfRange(wave, cut, wave.length), wave.length - cut, 0, UTC);
            check(d.reports() == 1, "split at byte " + cut);
        }

        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.write(header);
        byte[] noise = new byte[AircraftIq.BLOCK_BYTES * 5 - 50];
        new Random(1234).nextBytes(noise);
        data.write(noise);
        byte[] bad = frame(0x8d, 22, ID);
        bad[12] ^= 2;
        data.write(iq(bad));
        byte[] wrong = iq(frame(0x8d, 33, ID));
        Arrays.fill(wrong, 0, 32, (byte) 128);
        data.write(wrong);
        data.write(wave);
        data.write(wave);
        data.write(iq(frame(0x8d, 12, ID)));
        data.write(wave, 0, 479);
        byte[] all = data.toByteArray();
        for (int chunk : new int[]{1, 7, 313, AircraftIq.BLOCK_BYTES, all.length}) {
            ByteArrayInputStream in = new ByteArrayInputStream(all);
            AircraftIq.readHeader(in);
            AircraftDecoder d = new AircraftDecoder();
            AircraftIq iq = new AircraftIq(d);
            byte[] block = new byte[chunk];
            int n;
            while ((n = in.read(block)) != -1) iq.feed(block, n, 0, UTC);
            check(d.count() == 2 && d.reports() == 3, "framing, noise and back-to-back transmissions");
        }
    }

    static void lifecycle() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.write(HexFormat.of().parseHex("52544c30000000050000001d"));
        stream.write(iq(frame(0x8d, 13, ID)));
        stream.write(iq(frame(0x8d, 14, ID)), 0, 479);
        byte[] data = stream.toByteArray();

        AircraftDecoder ended = new AircraftDecoder();
        new AircraftIq(ended).receive(new ByteArrayInputStream(data), () -> false,
                () -> 123, () -> UTC, time -> check(time == 123, "monotonic clock"));
        check(ended.count() == 1 && ended.reports() == 1 && ended.snapshot().get(0).receivedMillis == UTC,
                "EOF retains complete frames only");
        ByteArrayInputStream unused = new ByteArrayInputStream(data);
        new AircraftIq(ended).receive(unused, () -> true, () -> 0, () -> UTC,
                time -> { throw new AssertionError("callback after cancellation"); });
        check(unused.available() == data.length, "cancel before header");
        new AircraftIq(ended).receive(new ByteArrayInputStream(data, 0, 13), () -> false, () -> 0, () -> UTC,
                time -> { throw new AssertionError("partial I/Q is not a stream"); });

        AtomicBoolean cancelled = new AtomicBoolean();
        CountDownLatch waiting = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        InputStream blocked = new FilterInputStream(new ByteArrayInputStream(data)) {
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                if (in.available() > 0) return super.read(bytes, offset, length);
                waiting.countDown();
                try {
                    if (!closed.await(5, TimeUnit.SECONDS)) throw new AssertionError("close timeout");
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                throw new IOException("synthetic close");
            }

            @Override public void close() {
                closed.countDown();
            }
        };
        AircraftDecoder cancelledRun = new AircraftDecoder();
        CompletableFuture<Void> worker = CompletableFuture.runAsync(() -> {
            try {
                new AircraftIq(cancelledRun).receive(blocked, cancelled::get, () -> 10, () -> UTC,
                        time -> check(!cancelled.get(), "late callback"));
                throw new AssertionError("expected interrupted read");
            } catch (IOException expected) {
                check(cancelled.get(), "unexpected disconnect");
            }
        });
        try {
            check(waiting.await(5, TimeUnit.SECONDS), "worker did not block");
        } finally {
            cancelled.set(true);
            blocked.close();
        }
        worker.get(5, TimeUnit.SECONDS);
        check(cancelledRun.count() == 1 && cancelledRun.reports() == 1, "cancel retains completed results");
        check(new AircraftDecoder().count() == 0, "new session clears results");
    }

    static void boundAndExport() throws IOException {
        AircraftDecoder d = new AircraftDecoder();
        byte[] id = frame(0x8d, 3, ID);
        d.accept(frame(0x8d, 2, ID), 0, UTC);
        for (int i = 0; i < AircraftDecoder.HISTORY; i++) d.accept(id, 1, UTC);
        List<AircraftReport> rows = d.snapshot();
        check(rows.size() == AircraftDecoder.HISTORY && rows.get(0).address == 3, "rolling history");
        d.accept(frame(0x8d, 2, ID), 100, UTC);
        check(d.count() == 2 && d.reports() == AircraftDecoder.HISTORY + 2, "evicted ID still known");
        StringWriter out = new StringWriter();
        rows.get(0).writeSbs(out);
        check(out.toString().equals("MSG,1,,,000003,,2024/01/01,00:00:00.123,2024/01/01,00:00:00.123,RCR12,,,,,,,,,,,\r\n"),
                "SBS identification fields and UTC");
        d.accept(position(3, 11, 1.25, 2.5, 59, 0), 200, UTC);
        d.accept(position(3, 11, 1.25, 2.5, 59, 1), 300, UTC);
        out = new StringWriter();
        d.snapshot().get(AircraftDecoder.HISTORY - 1).writeSbs(out);
        String[] fields = out.toString().trim().split(",", -1);
        check(fields.length == 22 && fields[1].equals("3") && fields[10].isEmpty() && fields[11].equals("12000")
                && Math.abs(Double.parseDouble(fields[14]) - 1.25) < 0.00005
                && Math.abs(Double.parseDouble(fields[15]) - 2.5) < 0.00005 && fields[21].equals("0"),
                "SBS airborne fields");
    }
}
