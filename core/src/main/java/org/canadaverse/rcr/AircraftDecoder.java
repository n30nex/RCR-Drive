package org.canadaverse.rcr;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/** One drive's strict DF17 decoder. Feed from one worker; read snapshots after stopping. */
public final class AircraftDecoder {
    static final int HISTORY = 4096;
    private final BitSet seen = new BitSet();
    private final ArrayDeque<AircraftReport> history = new ArrayDeque<>(HISTORY);
    private final AircraftCpr positions = new AircraftCpr();
    private final AircraftLive live;
    private int count;
    private long reports;

    public AircraftDecoder() { this(null); }
    public AircraftDecoder(AircraftLive live) { this.live = live; }

    public int count() { return count; }
    public long reports() { return reports; }
    public List<AircraftReport> snapshot() { return new ArrayList<>(history); }

    public boolean accept(byte[] frame, long elapsedMs, long utcMs) {
        if (frame == null || frame.length != 14 || (frame[0] & 0xf8) != 0x88) return false;
        int capability = frame[0] & 7;
        if (capability > 0 && capability < 4) return false;
        int address = (frame[1] & 255) << 16 | (frame[2] & 255) << 8 | (frame[3] & 255);
        if (address == 0 || address == 0xffffff || !validParity(frame)) return false;

        long me = 0;
        for (int i = 4; i < 11; i++) me = (me << 8) | (frame[i] & 255);
        int tc = bits(me, 1, 5);
        int subtype = bits(me, 6, 8);
        AircraftReport report;
        long pairGeneration = 0;
        if (tc >= 1 && tc <= 4) {
            // Exclude declared surface vehicles and obstacles.
            if (tc == 2 && subtype != 0) return false;
            String name = callsign(me);
            if (name == null) return false;
            report = new AircraftReport(utcMs, address, 1, name, null, null, null, null, null, null);
        } else if ((tc >= 9 && tc <= 18) || (tc >= 20 && tc <= 22)) {
            boolean geometric = tc >= 20;
            int altitude = bits(me, 9, 20);
            Integer feet = null;
            if (!geometric && (altitude & 16) != 0) {
                int n = ((altitude >> 5) << 4) | (altitude & 15);
                feet = 25 * n - 1000;
            }
            int lat = bits(me, 23, 39), lon = bits(me, 40, 56);
            if (lat == 0 && lon == 0 && altitude == 0) return false;
            long generation = live == null ? 0 : live.mark(utcMs);
            AircraftCpr.Fix fix = positions.accept(address, geometric, bits(me, 22, 22) != 0,
                    lat, lon, elapsedMs, utcMs, generation);
            if (feet == null && fix == null) return false;
            if (fix != null) pairGeneration = fix.generation;
            report = new AircraftReport(utcMs, address, 3, null, feet, null, null, null,
                    fix == null ? null : fix.latitude, fix == null ? null : fix.longitude);
        } else if (tc == 19 && (subtype == 1 || subtype == 2)) {
            int east = bits(me, 15, 24) - 1;
            int north = bits(me, 26, 35) - 1;
            if (east < 0 || north < 0) return false;
            if (bits(me, 14, 14) != 0) east = -east;
            if (bits(me, 25, 25) != 0) north = -north;
            int speed = (int) Math.round(Math.hypot(east, north) * (subtype == 1 ? 1 : 4));
            Integer track = speed == 0 ? null :
                    (int) Math.round(Math.toDegrees(Math.atan2(east, north)) + 360) % 360;
            int rate = bits(me, 38, 46) - 1;
            Integer fpm = rate < 0 ? null : rate * (bits(me, 37, 37) == 0 ? 64 : -64);
            report = new AircraftReport(utcMs, address, 4, null, null, speed, track, fpm, null, null);
        } else return false;

        if (!seen.get(address)) {
            seen.set(address);
            count++;
        }
        if (history.size() == HISTORY) history.removeFirst();
        history.addLast(report);
        reports++;
        if (pairGeneration != 0) live.offer(pairGeneration, report);
        return true;
    }

    // DF17 transmits unoverlaid parity. A valid full 112-bit codeword has zero remainder.
    private static boolean validParity(byte[] frame) {
        int remainder = 0;
        for (byte b : frame) {
            remainder ^= (b & 255) << 16;
            for (int i = 0; i < 8; i++) {
                boolean high = (remainder & 0x800000) != 0;
                remainder = (remainder << 1) & 0xffffff;
                if (high) remainder ^= 0xfff409;
            }
        }
        return remainder == 0;
    }

    // The 56-bit extended squitter payload is numbered from bit 1 (most significant).
    private static int bits(long me, int first, int last) {
        return (int) (me >>> (56 - last)) & ((1 << (last - first + 1)) - 1);
    }

    private static String callsign(long me) {
        StringBuilder name = new StringBuilder(8);
        for (int at = 9; at <= 51; at += 6) {
            int ch = bits(me, at, at + 5);
            if (ch >= 1 && ch <= 26) name.append((char) ('A' - 1 + ch));
            else if (ch == 32 || (ch >= 48 && ch <= 57)) name.append((char) ch);
            else return null;
        }
        String trimmed = name.toString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
