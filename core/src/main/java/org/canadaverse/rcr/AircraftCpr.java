package org.canadaverse.rcr;

import java.util.LinkedHashMap;

/** Global airborne CPR. Each fix needs two recent, opposite-parity transmissions. */
final class AircraftCpr {
    private static final double SCALE = 131072.0;
    private static final int CAPACITY = 512;
    private final LinkedHashMap<Integer, Half> halves = new LinkedHashMap<>(64, 0.75f, true);

    private static final class Half {
        final boolean odd;
        final double y, x;
        final long time, utcMs, generation;

        Half(boolean odd, int lat, int lon, long time, long utcMs, long generation) {
            this.odd = odd;
            this.y = lat / SCALE;
            this.x = lon / SCALE;
            this.time = time;
            this.utcMs = utcMs;
            this.generation = generation;
        }
    }

    static final class Fix {
        final double latitude, longitude;
        final long generation;

        Fix(double latitude, double longitude, Half previous, Half current) {
            this.latitude = latitude;
            this.longitude = longitude;
            // Wall-clock changes or a window boundary disqualify only the live handoff.
            this.generation = previous.generation == current.generation
                    && current.utcMs >= previous.utcMs && current.utcMs - previous.utcMs <= 10000
                    ? current.generation : 0;
        }
    }

    Fix accept(int address, boolean geometric, boolean odd, int lat, int lon, long elapsedMs,
               long utcMs, long generation) {
        int key = geometric ? address | 0x1000000 : address;
        Half current = new Half(odd, lat, lon, elapsedMs, utcMs, generation);
        Half previous = halves.put(key, current);
        if (halves.size() > CAPACITY) halves.remove(halves.keySet().iterator().next());
        if (previous == null || previous.odd == odd || elapsedMs < previous.time
                || elapsedMs - previous.time > 10000) return null;

        Half even = odd ? previous : current;
        Half other = odd ? current : previous;
        int j = (int) Math.floor(59 * even.y - 60 * other.y + 0.5);
        double y0 = latitude(j, 60, even.y);
        double y1 = latitude(j, 59, other.y);
        if (Math.abs(y0) > 90 || Math.abs(y1) > 90) return null;
        int nl = zones(y0);
        if (nl != zones(y1)) return null;

        int m = (int) Math.floor((nl - 1) * even.x - nl * other.x + 0.5);
        double x0 = 360 * (Math.floorMod(m, nl) + even.x) / nl;
        int n1 = Math.max(1, nl - 1);
        double x1 = 360 * (Math.floorMod(m, n1) + other.x) / n1;

        // Reject physically inconsistent pairs, including long jumps across the date line.
        double dy = Math.sin(Math.toRadians(y1 - y0) / 2);
        double dx = Math.sin(Math.toRadians(x1 - x0) / 2);
        double h = dy * dy + dx * dx * Math.cos(Math.toRadians(y0)) * Math.cos(Math.toRadians(y1));
        double limit = Math.sin((0.5 + (elapsedMs - previous.time) * 0.001) / (2 * 6371));
        if (h > limit * limit) return null;
        double x = odd ? x1 : x0;
        return new Fix(odd ? y1 : y0, x >= 180 ? x - 360 : x, previous, current);
    }

    private static double latitude(int j, int zones, double fraction) {
        double result = 360 * (Math.floorMod(j, zones) + fraction) / zones;
        return result >= 270 ? result - 360 : result;
    }

    private static int zones(double latitude) {
        double absolute = Math.abs(latitude);
        if (absolute >= 87) return absolute == 87 ? 2 : 1;
        double r = Math.sin(Math.PI / 60) / Math.cos(Math.toRadians(latitude));
        return Math.min(59, (int) Math.floor(Math.PI / Math.asin(r)));
    }
}
