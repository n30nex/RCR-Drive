package org.canadaverse.rcr;

/**
 * A frame-local index of the singular protobuf fields used by MeshSession.
 * Never descends into a length-delimited value until its caller asks it to.
 * Deliberately rejects duplicate fields, groups and unsupported field numbers.
 */
final class MeshWire {
    private final byte[] frame;
    private final int end;
    private int cursor;
    private final int[] tags = new int[32];
    private final long[] values = new long[32];
    private final int[] starts = new int[32];
    private int present;

    MeshWire(byte[] frame) {
        this(frame, 0, frame.length, false);
    }

    private MeshWire(byte[] frame, int offset, int length, boolean lora) {
        this.frame = frame;
        cursor = offset;
        end = offset + length;
        while (cursor < end) {
            long tag = varint();
            // LoRaConfig also has unrelated high-number options (103-108).
            // Skip their values only here, never in a packet or its envelope.
            if (lora && (tag >>> 3) >= 103 && (tag >>> 3) <= 108) {
                if ((tag & 7) == 0) varint();
                else if (tag == (103 << 3 | 2)) skip(varint());
                else throw new IllegalArgumentException();
                continue;
            }
            if (tag < 8 || tag > 255) throw new IllegalArgumentException();
            int field = (int) tag >>> 3;
            if (has(field)) throw new IllegalArgumentException();
            tags[field] = (int) tag;
            present |= 1 << field;
            switch ((int) tag & 7) {
                case 0 -> values[field] = varint();
                case 1 -> skip(8);
                case 2 -> {
                    long size = varint();
                    starts[field] = cursor;
                    values[field] = size;
                    skip(size);
                }
                case 5 -> {
                    int start = cursor;
                    skip(4);
                    for (int i = 0; i < 4; i++) {
                        values[field] |= (frame[start + i] & 255L) << (8 * i);
                    }
                }
                default -> throw new IllegalArgumentException();
            }
        }
    }

    private void skip(long size) {
        if (size < 0 || size > end - cursor) throw new IllegalArgumentException();
        cursor += (int) size;
    }

    private long varint() {
        long value = 0;
        for (int shift = 0; shift <= 63 && cursor < end; shift += 7) {
            int b = frame[cursor++] & 255;
            if (shift == 63 && b > 1) throw new IllegalArgumentException();
            value |= (long) (b & 127) << shift;
            if (b < 128) {
                if (shift > 0 && b == 0) throw new IllegalArgumentException();
                return value;
            }
        }
        throw new IllegalArgumentException();
    }

    boolean has(int field) {
        return tags[field] != 0;
    }

    // FromRadio permits an optional packet id, then exactly one payload variant.
    int variant() {
        uint(1);
        int payload = present & ~(1 << 1);
        if (Integer.bitCount(payload) != 1) throw new IllegalArgumentException();
        return Integer.numberOfTrailingZeros(payload);
    }

    private long get(int field, int type) {
        if (has(field) && (tags[field] & 7) != type) throw new IllegalArgumentException();
        return values[field];
    }

    long uint(int field) {
        long n = get(field, 0);
        if (n < 0 || n > 0xffff_ffffL) throw new IllegalArgumentException();
        return n;
    }

    long fixed(int field) {
        return get(field, 5);
    }

    int size(int field) {
        return (int) get(field, 2);
    }

    int octet(int field, int index) {
        if (index < 0 || index >= size(field)) throw new IllegalArgumentException();
        return frame[starts[field] + index] & 255;
    }

    MeshWire child(int field) {
        if (!has(field)) throw new IllegalArgumentException();
        return new MeshWire(frame, starts[field], size(field), false);
    }

    MeshWire loraConfig() {
        if (present != (1 << 6)) throw new IllegalArgumentException();
        return new MeshWire(frame, starts[6], size(6), true);
    }
}
