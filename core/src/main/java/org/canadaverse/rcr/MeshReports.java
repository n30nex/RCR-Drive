package org.canadaverse.rcr;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** A separate, fail-closed path. No saved coordinates, names, packets or raw IDs. */
final class MeshReports {
    static final int ROLE_LIMIT = 256;
    private static final int MAX_AGE = 60;
    private record Role(String name, long heard) {}

    private final MeshSession.Observer observer;
    private final Map<ByteBuffer, Role> roles = new LinkedHashMap<>();
    // Only already-counted identities can reach emit, bounded by MeshSession.LIMIT.
    private final Map<ByteBuffer, Long> lastReport = new HashMap<>();
    private long window;

    MeshReports(MeshSession.Observer observer) {
        this.observer = observer;
    }

    void clear() {
        window = 0;
        roles.clear();
        lastReport.clear();
    }

    void beginFrame(long now) {
        if (observer == null) return;
        Long start = observer.windowStart();
        if (start == null || start <= 0 || start >= now) {
            clear();
        } else if (start != window) {
            clear();
            window = start;
        }
    }

    boolean active() { return window != 0; }

    void invalidateRoles() {
        roles.clear(); // malformed traffic must not also erase replay protection
    }

    private boolean fresh(long time, long now) {
        return time > window && time <= now && now - time <= MAX_AGE;
    }

    void companion(ByteBuffer peer, byte[] frame, long liveAfter, long now) {
        if (!active() || frame[34] != 0) return;
        String role = switch (frame[33]) {
            case 1 -> "COMPANION";
            case 2 -> "REPEATER";
            case 3 -> "ROOM_SERVER";
            case 4 -> "SENSOR";
            default -> null;
        };
        if (role == null) return;
        // writeContactRespFrame: full 32-byte public key, not a padded path hash.
        ByteBuffer input = ByteBuffer.wrap(frame);
        long prefix = input.getLong(1);
        if (prefix == 0 || prefix == -1L ||
                (input.getLong(9) | input.getLong(17) | input.getLong(25)) == 0) return;
        input.order(ByteOrder.LITTLE_ENDIAN);
        long advertised = Integer.toUnsignedLong(input.getInt(132));
        long heard = Integer.toUnsignedLong(input.getInt(144));
        if (!fresh(advertised, now) || !fresh(heard, now) || advertised > heard || heard <= liveAfter) return;
        emit(peer, "meshcore", hex(prefix, 16), role, input.getInt(136) / 1e6,
                input.getInt(140) / 1e6, heard, advertised);
    }

    // Respect the sender's public forwarding bit on both halves, independently of trip consent.
    boolean allowed(ByteBuffer peer, MeshWire data, long heard, long now) {
        if (!active() || !fresh(heard, now)) return false;
        if ((data.uint(9) & 1) == 0) { // Data.bitfield: ok_to_mqtt
            roles.remove(peer);
            return false;
        }
        return true;
    }

    void nodeInfo(ByteBuffer peer, MeshWire user, long heard) {
        Role previous = roles.remove(peer);
        if (previous != null && previous.heard() > heard) return;
        // Do not infer CLIENT from an omitted field, or forward CLIENT_HIDDEN.
        if (!user.has(7) || user.uint(9) != 0) return;
        String role = switch ((int) user.uint(7)) {
            case 0 -> "CLIENT";
            case 1 -> "CLIENT_MUTE";
            case 2 -> "ROUTER";
            case 3 -> "ROUTER_CLIENT";
            case 4 -> "REPEATER";
            case 5 -> "TRACKER";
            case 6 -> "SENSOR";
            case 7 -> "TAK";
            case 9 -> "LOST_AND_FOUND";
            case 10 -> "TAK_TRACKER";
            case 11 -> "ROUTER_LATE";
            case 12 -> "CLIENT_BASE";
            default -> null;
        };
        if (role == null) return;
        if (roles.size() >= ROLE_LIMIT) roles.remove(roles.keySet().iterator().next());
        roles.put(peer, new Role(role, heard));
    }

    void position(ByteBuffer peer, long sender, MeshWire data, long heard, long now) {
        Role role = roles.get(peer);
        if (role == null || role.heard() > heard || !fresh(role.heard(), now)) return;
        MeshWire position = data.child(2);
        if (!position.has(1) || !position.has(2) || position.uint(23) != 32) return;
        // A cached PositionLite can be rebroadcast with a new Position.time.
        // Only Position.timestamp dates the actual fix. Do not infer it from RX.
        long sent = position.fixed(4);
        long fix = position.fixed(7);
        if (!fresh(fix, now) || fix > heard || position.uint(8) != 0) return;
        if (position.has(4) && (!fresh(sent, now) || sent > heard || fix > sent)) return;
        if (position.uint(5) > 3) return;
        if (position.has(17) && (position.uint(17) == 0 || position.uint(17) > 5)) return;
        if (position.has(18) && (position.uint(18) < 2 || position.uint(18) > 3)) return;
        emit(peer, "meshtastic", hex(sender, 8), role.name(),
                (int) position.fixed(1) / 1e7, (int) position.fixed(2) / 1e7,
                heard, fix);
    }

    private void emit(ByteBuffer peer, String network, String id, String role, double lat, double lon,
                      long heard, long sourceTime) {
        if (Math.abs(lat) > 90 || Math.abs(lon) > 180 || (lat == 0 && lon == 0)) return;
        if (sourceTime <= lastReport.getOrDefault(peer, 0L)) return;
        Long current = observer.windowStart();
        if (current == null || current != window) {
            clear();
            return;
        }
        lastReport.put(peer, sourceTime);
        observer.mesh(window, network, id, role, lat, lon, heard);
    }

    private static String hex(long bits, int width) {
        char[] result = new char[width];
        for (int i = width - 1; i >= 0; i--) {
            result[i] = Character.forDigit((int) bits & 15, 16);
            bits >>>= 4;
        }
        return new String(result);
    }
}
