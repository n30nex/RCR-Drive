package org.canadaverse.rcr;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;

import static org.canadaverse.rcr.MeshSession.Radio.*;
import static org.canadaverse.rcr.MeshSession.State.*;

/** Synthetic fixtures only. Also runnable with plain Java, without Android or JUnit. */
public final class MeshChecks {
    private static final long NOW = 1_800_000_000L;
    private static final long SELF = 0x12345678L;
    private static final long PEER = 0xfedcba98L;
    private static final long ALL = 0xffff_ffffL;
    private static final byte[] EMPTY = {};

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static byte[] concat(byte[]... pieces) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] b : pieces) out.writeBytes(b);
        return out.toByteArray();
    }

    private static byte[] var(long v) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (v > 127) {
            out.write((int) v | 128);
            v >>>= 7;
        }
        out.write((int) v);
        return out.toByteArray();
    }

    private static byte[] number(int n, long v) {
        return concat(var(8L * n), var(v));
    }

    private static byte[] fixed(int n, long v) {
        return concat(var(8L * n + 5), new byte[] {
                (byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24)});
    }

    private static byte[] bytes(int n, byte[]... pieces) {
        byte[] data = concat(pieces);
        return concat(var(8L * n + 2), var(data.length), data);
    }

    private static byte[] advert(int code, int id) {
        byte[] data = new byte[code == 0x80 ? 33 : 148];
        data[0] = (byte) code;
        data[1] = (byte) id;
        data[2] = (byte) (id >> 8);
        data[32] = 3;
        if (data.length == 148) data[33] = 2;
        return data;
    }

    private static MeshSession companion() {
        return companion(null);
    }

    private static MeshSession companion(MeshSession.Observer observer) {
        MeshSession s = new MeshSession(MESHCORE, observer);
        check(Arrays.equals(s.handshake(), new byte[] {1,0,0,0,0,0,0,0,82,67,82}));
        s.receive(advert(0x80, 1), NOW);
        s.receive(advert(0x8a, 2), NOW);
        check(s.state() == STARTING && s.count() == 0);
        byte[] self = new byte[58];
        self[0] = 5;
        self[1] = 1;
        System.arraycopy(advert(0x80, 99), 1, self, 4, 32);
        s.receive(self, NOW);
        check(s.state() == LISTENING);
        return s;
    }

    static void meshCore() {
        MeshSession s = companion();
        for (int code : new int[] {3, 7, 16, 0x81, 0x83, 0x88, 0x8c}) {
            s.receive(advert(code, code), NOW);
        }
        s.receive(new byte[] {(byte) 0x80}, NOW);
        s.receive(Arrays.copyOf(advert(0x80, 4), 34), NOW);
        s.receive(Arrays.copyOf(advert(0x8a, 5), 147), NOW);
        s.receive(Arrays.copyOf(new byte[] {(byte) 0x80}, 33), NOW);
        s.receive(advert(0x8a, 99), NOW);
        check(s.count() == 0);
        s.receive(advert(0x8a, 1), NOW);
        s.receive(advert(0x80, 1), NOW);
        s.receive(advert(0x80, 2), NOW);
        s.receive(advert(0x8a, 2), NOW);
        check(s.count() == 2);
        s.stop();
        s.stop();
        s.receive(advert(0x80, 3), NOW);
        check(s.count() == 2 && s.state() == STOPPED);
        check(companion().count() == 0);
    }

    private static byte[] channel(int marker, byte[]... extra) {
        return bytes(10, bytes(2, bytes(2, new byte[] {(byte) marker}), concat(extra)), number(3, 1));
    }

    private static MeshSession setup() {
        return setup(null);
    }

    private static MeshSession setup(MeshSession.Observer observer) {
        MeshSession s = new MeshSession(MESHTASTIC, observer);
        check(Arrays.equals(s.handshake(), number(3, 69420)));
        s.receive(bytes(3, number(1, SELF)), NOW);
        return s;
    }

    private static byte[] data(int port, long user) {
        byte[] id = ("!" + String.format("%08x", user)).getBytes(StandardCharsets.US_ASCII);
        return bytes(4, number(1, port), bytes(2, bytes(1, id)));
    }

    private static byte[] packet(long sender, long to, long at, byte[] data, byte[]... extra) {
        return bytes(2, fixed(1, sender), fixed(2, to), data, fixed(7, at), concat(extra));
    }

    private static byte[] live(long sender, byte[]... extra) {
        return packet(sender, ALL, NOW + 1, data(4, sender), number(21, 1), concat(extra));
    }

    private static MeshSession listening() {
        MeshSession s = setup();
        s.receive(channel(1), NOW);
        s.receive(bytes(10, number(1, 2), number(3, 2)), NOW);
        s.receive(bytes(4, number(1, PEER)), NOW);
        s.receive(live(PEER), NOW + 1);
        s.receive(EMPTY, NOW);
        check(s.state() == STARTING);
        s.receive(number(7, 69420), NOW);
        s.receive(live(PEER), NOW + 1);
        check(s.state() == DRAINING && s.count() == 0);
        s.receive(EMPTY, NOW);
        check(s.state() == LISTENING);
        return s;
    }

    static void setupGates() {
        for (byte[] bad : new byte[][] {EMPTY, channel(0), channel(2),
                channel(1, bytes(3, new byte[] {65})), bytes(10, bytes(2, bytes(2, new byte[16])), number(3, 1)),
                bytes(10, number(1, 1), bytes(2, bytes(2, new byte[] {1})), number(3, 1))}) {
            MeshSession s = setup();
            s.receive(bad, NOW);
            s.receive(number(7, 69420), NOW);
            s.receive(EMPTY, NOW);
            s.receive(live(PEER), NOW + 1);
            check(s.state() == UNSUPPORTED && s.count() == 0);
        }
        MeshSession s = setup();
        s.receive(channel(1), NOW);
        s.receive(number(7, 123), NOW);
        check(s.state() == UNSUPPORTED);
        s = new MeshSession(MESHTASTIC);
        s.receive(channel(1), NOW);
        s.receive(number(7, 69420), NOW);
        check(s.state() == UNSUPPORTED);
        for (byte[] change : new byte[][] {number(8, 1), channel(1), number(7, 69420)}) {
            s = listening();
            s.receive(change, NOW);
            s.receive(live(PEER), NOW + 1);
            check(s.state() == UNSUPPORTED && s.count() == 0);
        }
    }

    static void meshtastic() {
        MeshSession s = listening();
        byte[] user = data(4, PEER);
        byte[] lora = number(21, 1);
        for (byte[] rejected : new byte[][] {
                bytes(4, number(1, PEER)), live(SELF), live(0), live(ALL),
                packet(PEER, SELF, NOW + 1, user, lora),
                packet(PEER, ALL, NOW + 1, data(1, PEER), lora),
                packet(PEER, ALL, NOW + 1, data(4, SELF), lora),
                packet(PEER, ALL, NOW + 1, bytes(4, number(1, 4), bytes(2,
                    bytes(1, "!fedcba98".getBytes(StandardCharsets.US_ASCII))), fixed(6, 7)), lora),
                packet(PEER, ALL, NOW + 1, bytes(4, number(1, 4)), lora),
                packet(PEER, ALL, NOW, user, lora), packet(PEER, ALL, NOW + 2, user, lora),
                packet(PEER, ALL, NOW + 1, user), packet(PEER, ALL, NOW + 1, user, number(21, 5)),
                live(PEER, number(3, 1)), live(PEER, number(14, 1)), live(PEER, number(17, 1)),
                live(PEER, number(13, 1)), live(PEER, bytes(5, EMPTY)), live(PEER, fixed(2, ALL)),
                concat(live(PEER), bytes(4, EMPTY)), live(PEER, fixed(14, 0))}) {
            s.receive(rejected, NOW + 1);
        }
        s.receive(live(PEER), NOW + 62);
        check(s.count() == 0);
        s.receive(concat(number(1, 5), live(PEER)), NOW + 1);
        s.receive(live(PEER), NOW + 1);
        s.receive(live(PEER - 1), NOW + 1);
        check(s.count() == 2);
        s.stop();
        s.receive(live(PEER - 2), NOW + 1);
        check(s.state() == STOPPED && s.count() == 2);
    }

    static void limits() {
        MeshSession stopped = setup();
        stopped.stop();
        stopped.receive(channel(1), NOW);
        stopped.receive(number(7, 69420), NOW);
        stopped.receive(EMPTY, NOW);
        stopped.receive(live(PEER), NOW + 1);
        check(stopped.state() == STOPPED && stopped.count() == 0);
        MeshSession s = listening();
        byte[] good = live(PEER);
        for (int i = 0; i < good.length; i++) s.receive(Arrays.copyOf(good, i), NOW + 1);
        for (byte[] malformed : new byte[][] {
                {18, -1, -1, -1, -1, 15}, {18, -128, 0}, {18, 1, 13},
                {18, -1, -1, -1, -1, -1, -1, -1, -1, -1, 2}, {18, 1, 0}}) {
            s.receive(malformed, NOW + 1);
        }
        check(s.count() == 0);
        s.receive(good, NOW + 1);
        check(s.count() == 1);
        s.receive(new byte[513], NOW);
        check(s.state() == UNSUPPORTED);
        s = companion();
        for (int i = 100; i < MeshSession.LIMIT + 110; i++) s.receive(advert(0x80, i), NOW);
        check(s.state() == FULL && s.count() == MeshSession.LIMIT);
        Random random = new Random(173);
        for (int i = 0; i < 10000; i++) {
            byte[] noise = new byte[random.nextInt(513)];
            random.nextBytes(noise);
            try {
                new MeshWire(noise).variant();
            } catch (IllegalArgumentException expected) { /* malformed frame */ }
        }
    }

    private record Event(long window, String network, String id, String role, double lat, double lon, long heard) {}

    private static final class Trip implements MeshSession.Observer {
        Long window = NOW;
        int calls;
        boolean revokeOnRead;
        Event last;

        @Override public Long windowStart() {
            Long current = window;
            if (revokeOnRead) window = null;
            return current;
        }

        @Override public void mesh(long start, String network, String id, String role,
                                   double lat, double lon, long heard) {
            check(window != null && start == window && heard > start);
            calls++;
            last = new Event(start, network, id, role, lat, lon, heard);
        }
    }

    private static byte[] fullAdvert(int type, long advertised, long heard, int lat, int lon) {
        byte[] frame = advert(0x8a, 1);
        ByteBuffer b = ByteBuffer.wrap(frame);
        b.putLong(1, 0x01ab02cd03ef04ffL);
        frame[33] = (byte) type;
        frame[35] = -1;
        b.order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(132, (int) advertised).putInt(136, lat).putInt(140, lon).putInt(144, (int) heard);
        return frame;
    }

    static void companionReports() {
        Trip trip = new Trip();
        MeshSession s = companion(trip);
        long t = NOW + 5;
        byte[] good = fullAdvert(3, t - 1, t, -12345678, 123456789);
        byte[] self = good.clone();
        System.arraycopy(advert(0x80, 99), 1, self, 1, 32);
        byte[] shortId = good.clone();
        Arrays.fill(shortId, 9, 33, (byte) 0);
        byte[] cached = good.clone();
        cached[0] = 3;
        byte[] flagged = good.clone();
        flagged[34] = 1;
        for (byte[] bad : new byte[][] {
                cached, flagged, shortId, self, advert(0x80, 1), Arrays.copyOf(good, 147),
                fullAdvert(9, t, t, 1, 1), fullAdvert(1, t, t, 0, 0),
                fullAdvert(1, t, t, 90000001, 1), fullAdvert(1, t, t, 1, -180000001),
                fullAdvert(1, NOW, t, 1, 1), fullAdvert(1, t, NOW, 1, 1),
                fullAdvert(1, t + 1, t, 1, 1), fullAdvert(1, t, t + 1, 1, 1)
        }) s.receive(bad, t);
        s.receive(good, t + 61);
        check(trip.calls == 0);
        s.receive(good, t + 1);
        s.receive(good, t + 2);
        check(trip.calls == 1 && trip.last.equals(new Event(NOW, "meshcore", "01ab02cd03ef04ff",
                "ROOM_SERVER", -12.345678, 123.456789, t)));
        String[] roles = {"COMPANION", "REPEATER", "ROOM_SERVER", "SENSOR"};
        for (int i = 0; i < roles.length; i++) {
            s.receive(fullAdvert(i + 1, t + i, t + i, 1, 2), t + i);
            check(trip.last.role().equals(roles[i]));
        }
        check(trip.calls == 5);
        trip.window = null;
        s.receive(fullAdvert(1, t + 4, t + 4, 1, 2), t + 4);
        trip.window = t + 5;
        s.receive(fullAdvert(1, t + 5, t + 6, 1, 2), t + 6);
        trip.revokeOnRead = true;
        s.receive(fullAdvert(1, t + 7, t + 7, 1, 2), t + 7);
        check(trip.calls == 5);
        s.stop();
        trip.window = NOW;
        trip.revokeOnRead = false;
        s.receive(fullAdvert(1, t + 8, t + 8, 1, 2), t + 8);
        check(trip.calls == 5);
    }

    private static byte[] preset(byte[]... options) {
        return bytes(5, bytes(6, number(1, 1), number(104, 1), bytes(103, var(5)), concat(options)));
    }

    private static byte[] roleData(long sender, byte[] privacy, byte[]... fields) {
        byte[] id = ("!" + String.format("%08x", sender)).getBytes(StandardCharsets.US_ASCII);
        return bytes(4, number(1, 4), bytes(2, bytes(1, id), concat(fields)), privacy);
    }

    private static byte[] role(long sender, long at) {
        return packet(sender, ALL, at, roleData(sender, number(9, 1), number(7, 2)), number(21, 1));
    }

    private static byte[] positionData(byte[] privacy, byte[]... fields) {
        return bytes(4, number(1, 3), bytes(2, concat(fields)), privacy);
    }

    private static byte[] location(long at) {
        return positionData(number(9, 1), fixed(1, 123456789), fixed(2, -1001234567),
                fixed(4, at), fixed(7, at), number(23, 32));
    }

    private static byte[] position(long sender, long at) {
        return packet(sender, ALL, at, location(at), number(21, 1));
    }

    private static MeshSession eligible(Trip trip, byte[] primary, byte[] config) {
        MeshSession s = setup(trip);
        s.receive(primary, NOW);
        s.receive(config, NOW);
        s.receive(number(7, 69420), NOW);
        s.receive(role(PEER, NOW + 1), NOW + 1);
        s.receive(position(PEER, NOW + 1), NOW + 1);
        check(s.state() == DRAINING && trip.calls == 0);
        s.receive(EMPTY, NOW + 1);
        return s;
    }

    static void publicPositions() {
        Trip trip = new Trip();
        MeshSession s = eligible(trip, channel(1), preset());
        long t = NOW + 6;
        s.receive(position(PEER, t), t); // drained role cannot qualify
        s.receive(role(PEER, t), t);
        s.receive(position(PEER - 1, t), t);
        s.receive(bytes(4, number(1, PEER), bytes(3, fixed(1, 1), fixed(2, 2))), t);
        s.receive(role(SELF, t), t);
        s.receive(position(SELF, t), t);
        check(trip.calls == 0 && s.count() == 1);
        s.receive(position(PEER, t + 1), t + 2);
        s.receive(new byte[] {18, 1, 13}, t + 2);
        s.receive(role(PEER, t + 1), t + 2);
        s.receive(position(PEER, t + 1), t + 2);
        check(trip.calls == 1 && trip.last.equals(new Event(NOW, "meshtastic", "fedcba98",
                "ROUTER", 12.3456789, -100.1234567, t + 1)));
        s.receive(role(4, t + 3), t + 3);
        s.receive(position(4, t + 4), t + 4);
        check(trip.calls == 2 && trip.last.id().equals("00000004"));
        s.receive(position(PEER, t + 62), t + 62);
        check(trip.calls == 2);
        s.stop();
        s.receive(role(PEER, t + 62), t + 62);
        s.receive(position(PEER, t + 63), t + 63);
        check(trip.calls == 2 && s.count() == 2);
    }

    static void reportPolicy() {
        long t = NOW + 8;
        Trip trip = new Trip();
        for (byte[] config : new byte[][] {EMPTY, bytes(5, bytes(6, number(1, 0))),
                preset(number(11, 4)), preset(fixed(14, 2)), preset(fixed(6, 2)), preset(number(2, 99))}) {
            MeshSession s = eligible(trip, channel(1), config);
            s.receive(role(PEER, t), t);
            s.receive(position(PEER, t + 1), t + 1);
            check(trip.calls == 0 && s.count() == 1);
        }
        for (byte[] setting : new byte[][] {number(1, 1), fixed(4, 1), number(8, 1), bytes(7, number(2, 1))}) {
            MeshSession s = eligible(trip, channel(1, setting), preset());
            s.receive(role(PEER, t), t);
            s.receive(position(PEER, t + 1), t + 1);
            check(trip.calls == 0 && s.count() == 1);
        }
        MeshSession s = eligible(trip, channel(1), preset());
        byte[] lora = number(21, 1);
        byte[] ok = number(9, 1);
        for (byte[] bad : new byte[][] {roleData(PEER, EMPTY, number(7, 1)),
                roleData(PEER, number(9, 2), number(7, 1)), roleData(PEER, ok),
                roleData(PEER, ok, number(7, 8)), roleData(PEER, ok, number(7, 64)),
                roleData(PEER, ok, number(7, 2), number(9, 1))}) {
            s.receive(role(PEER, t), t);
            s.receive(packet(PEER, ALL, t, bad, lora), t);
            s.receive(position(PEER, t), t);
            check(trip.calls == 0);
        }
        byte[] coords = concat(fixed(1, 12345678), fixed(2, -23456789));
        byte[] precision = number(23, 32);
        for (byte[] bad : new byte[][] {
                positionData(EMPTY, coords, fixed(7, t), precision),
                positionData(number(9, 0), coords, fixed(7, t), precision),
                positionData(ok, coords, fixed(7, t), number(23, 13)),
                positionData(ok, coords, fixed(7, t)), positionData(ok, coords, precision),
                positionData(ok, coords, fixed(4, t), precision),
                positionData(ok, coords, fixed(7, NOW), precision),
                positionData(ok, coords, fixed(4, t + 1), fixed(7, t), precision),
                positionData(ok, coords, fixed(4, t), fixed(7, NOW - 1), precision),
                positionData(ok, coords, fixed(7, t + 1), precision),
                positionData(ok, coords, fixed(7, t), number(8, 1), precision),
                positionData(ok, coords, fixed(7, t), number(17, 8), precision),
                positionData(ok, coords, fixed(7, t), number(18, 1), precision),
                positionData(ok, fixed(1, 0), fixed(2, 0), fixed(7, t), precision),
                positionData(ok, fixed(1, 900000001), fixed(2, 1), fixed(7, t), precision),
                positionData(ok, fixed(1, 1), fixed(2, -1800000001), fixed(7, t), precision),
                positionData(ok, fixed(1, 1), fixed(7, t), precision),
                positionData(ok, coords, fixed(2, 1), fixed(7, t), precision)}) {
            s.receive(role(PEER, t), t);
            s.receive(packet(PEER, ALL, t, bad, lora), t);
            check(trip.calls == 0);
        }
        s.receive(role(PEER, t), t);
        byte[] fix = location(t);
        for (byte[] bad : new byte[][] {
                packet(PEER, SELF, t, fix, lora), packet(PEER, ALL, t, fix, lora, number(3, 1)),
                packet(PEER, ALL, t, fix, lora, number(14, 1)), packet(PEER, ALL, t, fix, number(21, 5)),
                packet(PEER, ALL, t, fix, lora, number(17, 1)), packet(PEER, ALL, t, fix, lora, number(13, 1)),
                packet(PEER, ALL, t, fix, lora, bytes(5, EMPTY)), position(PEER, t + 1),
                packet(PEER, ALL, t, bytes(4, number(1, 1), bytes(2, coords), ok), lora)
        }) s.receive(bad, t);
        check(trip.calls == 0);
        s.receive(packet(PEER, ALL, t, positionData(number(9, 0), coords, fixed(7, t), precision), lora), t);
        s.receive(position(PEER, t + 1), t + 1); // opt-out invalidated the match
        check(trip.calls == 0);
        s.receive(role(PEER, t + 2), t + 2);
        s.receive(preset(), t + 3); // configuration changed after the drain
        s.receive(position(PEER, t + 4), t + 4);
        check(trip.calls == 0 && s.count() == 1);
    }

    static void reportWindows() {
        Trip trip = new Trip();
        trip.window = null;
        MeshSession s = eligible(trip, channel(1), preset());
        long t = NOW + 9;
        s.receive(role(PEER, t), t);
        s.receive(position(PEER, t), t);
        check(trip.calls == 0 && s.count() == 1);
        trip.window = t;
        s.receive(role(PEER, t), t + 1); // RX exactly at the consent boundary
        s.receive(position(PEER, t + 1), t + 1);
        check(trip.calls == 0);
        s.receive(role(PEER, t + 2), t + 2);
        trip.window = t + 3;
        s.receive(position(PEER, t + 4), t + 4);
        s.receive(role(PEER, t + 5), t + 5);
        trip.window = null;
        s.receive(EMPTY, t + 6);
        trip.window = t + 3;
        s.receive(position(PEER, t + 7), t + 7);
        check(trip.calls == 0);
        s.receive(role(PEER, t + 8), t + 8);
        trip.revokeOnRead = true;
        s.receive(position(PEER, t + 9), t + 9);
        check(trip.calls == 0);
        trip.revokeOnRead = false;
        trip.window = t + 10;
        for (int i = 0; i <= MeshReports.ROLE_LIMIT; i++) s.receive(role(PEER - i, t + 11), t + 11);
        s.receive(position(PEER, t + 12), t + 12);
        check(trip.calls == 0);
        s.receive(position(PEER - 1, t + 12), t + 12);
        check(trip.calls == 1 && trip.last.window() == t + 10);
    }

    public static void main(String[] args) {
        meshCore();
        setupGates();
        meshtastic();
        limits();
        companionReports();
        publicPositions();
        reportPolicy();
        reportWindows();
        System.out.println("Mesh synthetic checks passed");
    }
}
