package net.openvoxel.engine.net;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;

public final class Protocol {
    public static final int INVENTORY_SYNC = 0x1B;
    public static final int SLOT_CLICK = 0x1C;
    public static final int OPEN_CONTAINER = 0x1D;
    public static final int CONTAINER_OPEN = 0x1E;
    public static final int CONTAINER_CLOSE = 0x1F;
    public static final int ENTITY_HANDS = 0x20;
    public static final int CREATIVE_SET_HELD = 0x21;
    public static final int ITEM_REGISTRY = 0x22;
    public static final int ASSET = 0x24;
    public static final int SET_RENDER_DISTANCE = 0x25;
    public static final int PARTICLE = 0x26;
    public static final int GAME_MODE = 0x27;
    public static final int MODE_SURVIVAL = 0;
    public static final int MODE_CREATIVE = 1;
    public static final int WEATHER = 0x28;
    public static final int WEATHER_CLEAR = 0;
    public static final int WEATHER_RAIN = 1;
    public static final int WEATHER_SNOW = 2;
    public static final int TIME = 0x29;
    public static final int CLOUDS = 0x2A;
    public static final int DAY_TICKS = 24000;
    public static final int CLICK_LEFT = 0;
    public static final int CLICK_RIGHT = 1;
    public static final int CLICK_SHIFT = 2;
    public static final int CLICK_DROP = 4;
    public static final int CLICK_DROP_ONE = 5;
    public static final int CLICK_HOTBAR = 6;
    public static final int HELLO_CONFIRM = 0x2B;
    public static final int RECIPE_SYNC = 0x2C;
    public static final int CRAFT_REQUEST = 0x2D;
    public static final int CRAFT_RESULT = 0x2E;
    public static final int PICK_BLOCK = 0x2F;
    public static final int BLOCK_REGISTRY = 0x30;
    public static final int SLOT_MAIN_HAND = 0xFFFE;
    public static final int SLOT_OFF_HAND = 0xFFFF;
    public static final int SLOT_CURSOR = 0xFFFD;
    public static final int SLOT_OUTSIDE = 0xFFFC;
    public static final int MAX_INVENTORY_SLOTS = 512;
    public static final int POSE_CROUCH   = 1;
    public static final int POSE_SPRINT   = 2;
    public static final int POSE_AIRBORNE = 4;
    public static final int POSE_SITTING  = 8;
    public static final int POSE_RIDING   = 16;
    public static final int HELLO = 0x01;
    public static final int HELLO_ACK = 0x02;
    public static final int CHUNK = 0x03;
    public static final int SET_BLOCK = 0x04;
    public static final int BLOCK_UPDATE = 0x05;
    public static final int PLAYER_POS = 0x06;
    public static final int KICK = 0x07;
    public static final int PING = 0x08;
    public static final int PONG = 0x09;
    public static final int PLAYER_JOIN = 0x0A;
    public static final int PLAYER_LEAVE = 0x0B;
    public static final int PLAYER_STATE = 0x0C;
    public static final int CHAT = 0x0D;
    public static final int ENTITY_SPAWN = 0x0E;
    public static final int ENTITY_REMOVE = 0x0F;
    public static final int PLAYER_SWING = 0x10;
    public static final int HEALTH = 0x11;
    public static final int RESPAWN = 0x12;
    public static final int SPAWN = 0x13;
    public static final int ENTITY_VELOCITY = 0x14;
    public static final int ENTITY_RIDE = 0x15;
    public static final int UI_OPEN = 0x16;
    public static final int UI_CLOSE = 0x17;
    public static final int UI_EVENT = 0x18;
    public static final int UI_UPDATE = 0x19;
    public static final int UI_ASSET = 0x1A;
    public static final int UI_MAX_ELEMENTS = 96;
    public static final int UI_MAX_TEXT = 256;
    public static final int UI_MAX_TITLE = 64;
    public static final int UI_MAX_ID = 32;
    public static final int UI_MAX_OPTIONS = 12;
    public static final int UI_MAX_ASSETS = 32;
    public static final int UI_MAX_ASSET_BYTES = 65536;
    public static final int UI_MAX_ASSET_DIM = 256;
    public static final int MAX_FRAME = 8 * 1024 * 1024;

    public static int yawToWire(double deg) {
        double n = deg % 360.0;
        if (n < 0) n += 360.0;
        return (int) Math.round(n * 100.0) & 0xFFFF;
    }

    public static double yawFromWire(int v) { return (v & 0xFFFF) / 100.0; }

    public static int pitchToWire(double deg) {
        return (int) Math.round(Math.max(-90.0, Math.min(90.0, deg)) * 100.0);
    }

    public static double pitchFromWire(int v) { return v / 100.0; }

    private Protocol() {}

    public static final int CHUNK_SIZE = 1024;
    private static final int CHUNK_MORE = 0x01;

    public static void writeFrame(DataOutputStream out, byte[] payload) throws IOException {
        synchronized (out) {
            int total = payload.length;
            int off = 0;
            do {
                int n = Math.min(CHUNK_SIZE, total - off);
                boolean more = off + n < total;
                out.writeInt(n);
                out.writeByte(more ? CHUNK_MORE : 0);
                out.write(payload, off, n);
                off += n;
            } while (off < total);
            out.flush();
        }
    }

    public static byte[] readFrame(DataInputStream in) throws IOException {
        int len;
        try {
            len = in.readInt();
        } catch (EOFException e) {
            return null;
        }
        if (len < 0 || len > CHUNK_SIZE) throw new IOException("bad chunk length " + len);
        int flags = in.readUnsignedByte();
        byte[] first = new byte[len];
        in.readFully(first);
        if ((flags & CHUNK_MORE) == 0) return first;

        // Read continuation bytes directly into a growing array rather than
        // allocating a separate 1 KiB array for every wire fragment.
        byte[] acc = java.util.Arrays.copyOf(first, Math.max(len * 2, 64));
        int size = len;
        while (true) {
            int clen;
            try {
                clen = in.readInt();
            } catch (EOFException e) {
                throw new IOException("truncated chunked frame", e);
            }
            if (clen < 0 || clen > CHUNK_SIZE) throw new IOException("bad chunk length " + clen);
            int cflags = in.readUnsignedByte();
            if (size + clen > MAX_FRAME) throw new IOException("frame exceeds MAX_FRAME");
            int end = size + clen;
            if (end > acc.length)
                acc = java.util.Arrays.copyOf(acc, Math.min(MAX_FRAME, Math.max(end, acc.length * 2)));
            in.readFully(acc, size, clen);
            size = end;
            if ((cflags & CHUNK_MORE) == 0)
                return size == acc.length ? acc : java.util.Arrays.copyOf(acc, size);
        }
    }

    public static final class PayloadWriter {
        private final java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        private final DataOutputStream out = new DataOutputStream(buf);

        public PayloadWriter id(int packetId) { u8(packetId); return this; }
        public PayloadWriter u8(int v) { try { out.writeByte(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter u16(int v) { try { out.writeShort(v & 0xffff); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter i16(int v) { try { out.writeShort(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter i32(int v) { try { out.writeInt(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter u32(long v) { return i32((int) (v & 0xffffffffL)); }
        public PayloadWriter i64(long v) { try { out.writeLong(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter f32(float v) { try { out.writeFloat(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter f64(double v) { try { out.writeDouble(v); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter utf(String s) { try { out.writeUTF(s == null ? "" : s); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public PayloadWriter bytes(byte[] b) { try { out.write(b); } catch (IOException e) { throw new RuntimeException(e); } return this; }
        public byte[] toArray() { return buf.toByteArray(); }
        public DataOutputStream out() { return out; }
    }

    public static final class PayloadReader {
        private final DataInputStream in;
        public PayloadReader(byte[] payload, int offset) {
            in = new DataInputStream(new java.io.ByteArrayInputStream(payload, offset, payload.length - offset));
        }
        public int u8() throws IOException { return in.readByte() & 0xff; }
        public int u16() throws IOException { return in.readShort() & 0xffff; }
        public int i16() throws IOException { return in.readShort(); }
        public int i32() throws IOException { return in.readInt(); }
        public long u32() throws IOException { return in.readInt() & 0xffffffffL; }
        public long i64() throws IOException { return in.readLong(); }
        public float f32() throws IOException { return in.readFloat(); }
        public double f64() throws IOException { return in.readDouble(); }
        public String utf() throws IOException { return in.readUTF(); }
        public void bytes(byte[] dst) throws IOException { in.readFully(dst); }
        public DataInputStream in() { return in; }
        public boolean hasMore() {
            try { return in.available() > 0; } catch (IOException e) { return false; }
        }
    }
}
