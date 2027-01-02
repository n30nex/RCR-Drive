package org.canadaverse.rcr;

import java.util.function.BiConsumer;
import java.util.function.Supplier;

/** A single receiver worker's optional, synchronous position handoff. No queue or replay. */
public final class AircraftLive {
    private final Supplier<Long> windowStart;
    private final BiConsumer<Long, AircraftReport> onPosition;
    private long window;
    private long generation;

    public AircraftLive(Supplier<Long> windowStart, BiConsumer<Long, AircraftReport> onPosition) {
        this.windowStart = windowStart;
        this.onPosition = onPosition;
    }

    public boolean eligible(long utcMs) {
        return mark(utcMs) != 0;
    }

    // A lost fix or opt-out invalidates previous halves even if the same start second returns.
    long mark(long utcMs) {
        Long start;
        try {
            start = windowStart.get();
        } catch (RuntimeException unavailable) {
            start = null;
        }
        if (start == null || start <= 0 || start > utcMs / 1000) {
            window = 0;
            return 0;
        }
        if (window != start) {
            window = start;
            generation++;
        }
        return generation;
    }

    void offer(long pairGeneration, AircraftReport report) {
        if (pairGeneration == 0 || report.type != 3 || report.latitude == null || report.longitude == null
                || !Double.isFinite(report.latitude) || !Double.isFinite(report.longitude)
                || Math.abs(report.latitude) > 90 || Math.abs(report.longitude) > 180
                || (report.latitude == 0 && report.longitude == 0)) return;
        if (pairGeneration != mark(report.receivedMillis)) return;
        try {
            onPosition.accept(window, report);
        } catch (RuntimeException unavailable) {
            // Optional reporting cannot break offline reception or cause a retry of a past fix.
            window = 0;
        }
    }
}
