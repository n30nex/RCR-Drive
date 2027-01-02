package org.canadaverse.rcr;

import java.io.IOException;
import java.io.Writer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** One decoded transmission, never a merged or extrapolated aircraft track. */
public final class AircraftReport {
    private static final DateTimeFormatter UTC = DateTimeFormatter
            .ofPattern("uuuu/MM/dd,HH:mm:ss.SSS", Locale.ROOT).withZone(ZoneOffset.UTC);

    public final long receivedMillis;
    public final int address, type;
    public final String callsign;
    public final Integer altitudeFeet, groundSpeedKt, trackDegrees, verticalRateFpm;
    public final Double latitude, longitude;

    AircraftReport(long receivedMillis, int address, int type, String callsign,
                   Integer altitudeFeet, Integer groundSpeedKt, Integer trackDegrees,
                   Integer verticalRateFpm, Double latitude, Double longitude) {
        this.receivedMillis = receivedMillis;
        this.address = address;
        this.type = type;
        this.callsign = callsign;
        this.altitudeFeet = altitudeFeet;
        this.groundSpeedKt = groundSpeedKt;
        this.trackDegrees = trackDegrees;
        this.verticalRateFpm = verticalRateFpm;
        this.latitude = latitude;
        this.longitude = longitude;
    }

    /** BaseStation MSG fields 1-22. Unknown values (including status flags) are empty. */
    public void writeSbs(Writer out) throws IOException {
        String stamp = UTC.format(Instant.ofEpochMilli(receivedMillis));
        out.write(String.join(",", "MSG", Integer.toString(type), "", "",
                String.format(Locale.ROOT, "%06X", address), "", stamp, stamp,
                field(callsign), field(altitudeFeet), field(groundSpeedKt), field(trackDegrees),
                coordinate(latitude), coordinate(longitude), field(verticalRateFpm),
                "", "", "", "", type == 3 ? "0" : ""));
        out.write("\r\n");
    }

    private static String field(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String coordinate(Double value) {
        return value == null ? "" : String.format(Locale.ROOT, "%.6f", value);
    }
}
