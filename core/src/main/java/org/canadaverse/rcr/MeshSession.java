package org.canadaverse.rcr;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** One bonded receiver, one connection. The BLE owner serializes calls. */
public final class MeshSession {
    public interface Observer {
        Long windowStart();
        void mesh(long window, String network, String id, String role, double lat, double lon, long heard);
    }

    public enum Radio { MESHCORE, MESHTASTIC }
    public enum State { STARTING, DRAINING, LISTENING, UNSUPPORTED, FULL, STOPPED }
    public static final int LIMIT = 4096;
    private static final int CONFIG_ONLY = 69420; // PhoneAPI.h: SPECIAL_NONCE_ONLY_CONFIG
    private static final long BROADCAST = 0xffff_ffffL;

    private final Radio radio;
    private final MeshReports reports;
    private State state = State.STARTING;
    private final byte[] salt = new byte[16];
    private final Set<ByteBuffer> seen = new HashSet<>();
    private ByteBuffer self;
    private int count;
    private boolean publicPrimary;
    private boolean defaultPreset;
    private boolean reportsBlocked;
    private long liveAfter;

    public MeshSession(Radio radio) {
        this(radio, null);
    }

    public MeshSession(Radio radio, Observer observer) {
        this.radio = radio;
        reports = new MeshReports(observer);
        reportsBlocked = observer == null;
        new SecureRandom().nextBytes(salt);
    }

    // Only local client initialization. Neither frame contains a mesh send request.
    public byte[] handshake() {
        return switch (radio) {
            case MESHCORE -> new byte[] {1, 0, 0, 0, 0, 0, 0, 0, 'R', 'C', 'R'}; // APP_START
            case MESHTASTIC -> new byte[] {0x18, (byte) 0xac, (byte) 0x9e, 4}; // want_config_id
        };
    }

    public State state() { return state; }
    public int count() { return count; }

    public void stop() {
        state = State.STOPPED;
        reports.clear();
        seen.clear();
        self = null;
        Arrays.fill(salt, (byte) 0);
    }

    /** A complete TX notification (MeshCore) or FromRadio read, including EOF (Meshtastic). */
    public void receive(byte[] frame, long nowSeconds) {
        if (state == State.STOPPED || state == State.UNSUPPORTED || state == State.FULL) return;
        if (frame == null || frame.length > 512) {
            state = State.UNSUPPORTED;
            reports.clear();
            return;
        }
        if (!reportsBlocked) reports.beginFrame(nowSeconds);
        if (radio == Radio.MESHCORE) {
            companion(frame, nowSeconds);
        } else {
            try {
                meshtastic(frame, nowSeconds);
            } catch (IllegalArgumentException malformed) {
                // Never keep a possibly stale channel policy after invalid setup data.
                if (state != State.LISTENING) state = State.UNSUPPORTED;
                reports.invalidateRoles();
            }
        }
        if (state == State.FULL || state == State.UNSUPPORTED || reportsBlocked) reports.clear();
    }

    private void companion(byte[] frame, long now) {
        if (frame.length == 0) return;
        int code = frame[0] & 255;
        if (state == State.STARTING) {
            // SELF_INFO is the queue boundary. Do not inspect the location or name.
            if (code == 5 && frame.length >= 58 && frame.length <= 90 && frame[1] == 1) {
                self = companionId(frame, 4);
                liveAfter = now;
                state = self == null ? State.UNSUPPORTED : State.LISTENING;
            }
            return;
        }
        // Firmware onDiscoveredContact: an existing peer or a new advert, never CONTACT.
        boolean known = code == 0x80 && frame.length == 33;
        boolean fresh = code == 0x8a && frame.length == 148 && frame[33] >= 1 && frame[33] <= 4;
        if (known || fresh) {
            ByteBuffer peer = companionId(frame, 1);
            if (peer == null || peer.equals(self)) return;
            record(peer);
            if (fresh) reports.companion(peer, frame, liveAfter, now);
        }
    }

    private ByteBuffer companionId(byte[] frame, int offset) {
        int any = 0;
        int all = 255;
        for (int i = offset; i < offset + 32; i++) {
            any |= frame[i] & 255;
            all &= frame[i] & 255;
        }
        return any == 0 || all == 255 ? null : fingerprint(frame, offset, 32);
    }

    private void meshtastic(byte[] frame, long now) {
        if (frame.length == 0) {
            // Even after config_complete_id, the phone queue may contain earlier packets.
            if (state == State.DRAINING && now > 0) {
                liveAfter = now;
                state = State.LISTENING;
            }
            return;
        }
        MeshWire from = new MeshWire(frame);
        int variant = from.variant();
        if (variant == 8 || (state != State.STARTING && (variant == 3 || variant == 7 || variant == 10))) {
            state = State.UNSUPPORTED; // reboot or configuration changed; require a new session
            return;
        }
        if (state == State.STARTING) {
            switch (variant) {
                case 3 -> {
                    long number = from.child(3).uint(1); // MyNodeInfo.my_node_num
                    if (self != null || !validNode(number)) state = State.UNSUPPORTED;
                    else self = nodeId(number);
                }
                case 5 -> {
                    if (!reportsBlocked) checkPreset(from);
                }
                case 10 -> channel(from.child(10));
                case 7 -> state = from.uint(7) == CONFIG_ONLY && self != null && publicPrimary
                        ? State.DRAINING : State.UNSUPPORTED;
                default -> { } // includes every cached NodeInfo and all packet bodies
            }
        } else if (variant == 5) {
            reportsBlocked = true; // configuration changed; no more reports until a new handshake
        } else if (variant == 2 && state == State.LISTENING) {
            announcement(from.child(2), now);
        }
    }

    private void checkPreset(MeshWire from) {
        try {
            MeshWire config = from.child(5);
            if (!config.has(6)) return;
            MeshWire lora = config.loraConfig();
            // Channel zero with a default key can still be on a custom frequency.
            if (defaultPreset || lora.uint(1) != 1 || lora.uint(2) > 16
                    || lora.fixed(6) != 0 || lora.uint(11) != 0 || lora.fixed(14) != 0) {
                reportsBlocked = true;
            } else {
                defaultPreset = true;
            }
        } catch (IllegalArgumentException unsupported) {
            reportsBlocked = true; // local counting does not need these extra settings
        }
    }

    private void channel(MeshWire channel) {
        if (channel.uint(1) != 0) return;
        // Index zero alone does not imply public. Accept only the firmware's unnamed
        // default primary and its one-byte public preset marker, never custom keys.
        MeshWire settings = channel.child(2);
        if (publicPrimary || channel.uint(3) != 1 || settings.size(3) != 0
                || settings.size(2) != 1 || settings.octet(2, 0) != 1) {
            state = State.UNSUPPORTED;
        } else {
            publicPrimary = true;
            if (!reportsBlocked) {
                try {
                    reportsBlocked = settings.uint(1) != 0 || settings.fixed(4) != 0
                            || settings.uint(8) != 0
                            || (settings.has(7) && settings.child(7).uint(2) != 0);
                } catch (IllegalArgumentException unsupported) {
                    reportsBlocked = true;
                }
            }
        }
    }

    private void announcement(MeshWire packet, long now) {
        long sender = packet.fixed(1);
        long received = packet.fixed(7);
        long transport = packet.uint(21);
        if (!validNode(sender) || packet.fixed(2) != BROADCAST || packet.uint(3) != 0
                || packet.has(5) || packet.uint(13) != 0 || packet.uint(14) != 0 || packet.uint(17) != 0
                || transport < 1 || transport > 4 || received <= liveAfter || received > now
                || now - received > 60 || !packet.has(4)) return;
        MeshWire data = packet.child(4);
        long port = data.uint(1);
        if (port != 4 && (port != 3 || !reports.active() || !defaultPreset)) return;
        if ((data.fixed(4) != 0 && data.fixed(4) != BROADCAST)
                || (data.fixed(5) != 0 && data.fixed(5) != sender)
                || data.fixed(6) != 0 || data.fixed(7) != 0
                || data.size(2) == 0 || data.size(2) > (port == 4 ? 115 : 144)) return;
        ByteBuffer peer = nodeId(sender);
        if (peer.equals(self)) return;
        if (port == 3) { // POSITION_APP is never counted and never cached for a later role.
            if (reports.allowed(peer, data, received, now)) reports.position(peer, sender, data, received, now);
            return;
        }
        MeshWire user = data.child(2);
        if (user.size(1) != 9 || user.octet(1, 0) != '!') return;
        for (int i = 1; i <= 8; i++) {
            int expected = Character.forDigit((int) (sender >>> (32 - i * 4)) & 15, 16);
            if (user.octet(1, i) != expected) return;
        }
        record(peer);
        if (defaultPreset && reports.allowed(peer, data, received, now)) reports.nodeInfo(peer, user, received);
    }

    private static boolean validNode(long number) {
        return number >= 4 && number < BROADCAST;
    }

    private ByteBuffer nodeId(long number) {
        return fingerprint(ByteBuffer.allocate(4).putInt((int) number).array(), 0, 4);
    }

    private ByteBuffer fingerprint(byte[] frame, int offset, int length) {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            hash.update(salt);
            hash.update(frame, offset, length);
            return ByteBuffer.wrap(hash.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void record(ByteBuffer id) {
        if (id == null || id.equals(self) || !seen.add(id)) return;
        count++;
        if (count == LIMIT) state = State.FULL;
    }
}
