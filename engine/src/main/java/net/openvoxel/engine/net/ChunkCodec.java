package net.openvoxel.engine.net;

import net.openvoxel.engine.world.Chunk;

public final class ChunkCodec {
    public static final int N = Chunk.SIZE * Chunk.SIZE * Chunk.HEIGHT;

    static final byte FMT_RAW = 0;
    static final byte FMT_PALETTE = 1;

    private ChunkCodec() {}

    private static final java.util.concurrent.ConcurrentLinkedQueue<long[]> ENC_POOL =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final java.util.concurrent.ConcurrentLinkedQueue<long[]> DEC_POOL =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final int ENC_POOL_MAX = 8;
    private static final int DEC_POOL_MAX = 8;

    private static long[] takeStates() {
        long[] a = ENC_POOL.poll();
        return a != null ? a : new long[N];
    }

    private static void releaseEncode(long[] a) {
        if (a != null && a.length == N && ENC_POOL.size() < ENC_POOL_MAX)
            ENC_POOL.offer(a);
    }

    public static void releaseStates(long[] a) {
        if (a != null && a.length == N && DEC_POOL.size() < DEC_POOL_MAX)
            DEC_POOL.offer(a);
    }

    public static byte[] encode(Chunk chunk) {
        long[] states = takeStates();
        long[] palette = new long[64];
        int paletteSize = 0;
        java.util.HashMap<Long, Integer> index = null;
        int p = 0;
        for (int x = 0; x < Chunk.SIZE; x++)
            for (int z = 0; z < Chunk.SIZE; z++)
                for (int y = 0; y < Chunk.HEIGHT; y++) {
                    long v = chunk.getState(x, y, z);
                    states[p++] = v;
                    boolean known;
                    if (index != null) {
                        known = index.containsKey(v);
                    } else {
                        known = false;
                        for (int i = 0; i < paletteSize; i++)
                            if (palette[i] == v) { known = true; break; }
                    }
                    if (!known) {
                        if (paletteSize == palette.length) {
                            long[] grown = new long[palette.length * 4];
                            System.arraycopy(palette, 0, grown, 0, palette.length);
                            palette = grown;
                        }
                        if (index == null && paletteSize >= 32) {
                            index = new java.util.HashMap<>(paletteSize * 4);
                            for (int i = 0; i < paletteSize; i++) index.put(palette[i], i);
                        }
                        if (index != null) index.put(v, paletteSize);
                        palette[paletteSize++] = v;
                    }
                }

        int rawSize = 1 + N * 8;

        if (paletteSize > 0 && paletteSize <= 0xFFFF) {
            int bpe = Math.max(1, 32 - Integer.numberOfLeadingZeros(paletteSize - 1));
            int entriesPerLong = 64 / bpe;
            int longCount = (N + entriesPerLong - 1) / entriesPerLong;
            int palSize = 1 + 2 + paletteSize * 8 + 1 + 4 + longCount * 8;

            if (palSize < rawSize) {
                byte[] out = new byte[palSize];
                int o = 0;
                out[o++] = FMT_PALETTE;
                out[o++] = (byte) (paletteSize >>> 8);
                out[o++] = (byte) paletteSize;
                for (int i = 0; i < paletteSize; i++) {
                    long v = palette[i];
                    out[o++] = (byte) (v >>> 56);
                    out[o++] = (byte) (v >>> 48);
                    out[o++] = (byte) (v >>> 40);
                    out[o++] = (byte) (v >>> 32);
                    out[o++] = (byte) (v >>> 24);
                    out[o++] = (byte) (v >>> 16);
                    out[o++] = (byte) (v >>> 8);
                    out[o++] = (byte) v;
                }
                out[o++] = (byte) bpe;
                int packedLen = longCount * 8;
                out[o++] = (byte) (packedLen >>> 24);
                out[o++] = (byte) (packedLen >>> 16);
                out[o++] = (byte) (packedLen >>> 8);
                out[o++] = (byte) packedLen;

                int mask = (1 << bpe) - 1;
                long cur = 0;
                int slot = 0;
                for (int i = 0; i < N; i++) {
                    long v = states[i];
                    int idx;
                    if (index != null) {
                        idx = index.get(v);
                    } else {
                        idx = 0;
                        for (int k = 0; k < paletteSize; k++)
                            if (palette[k] == v) { idx = k; break; }
                    }
                    cur |= (long) (idx & mask) << (slot * bpe);
                    if (++slot == entriesPerLong) {
                        for (int s = 56; s >= 0; s -= 8) out[o++] = (byte) (cur >>> s);
                        cur = 0;
                        slot = 0;
                    }
                }
                if (slot != 0) {
                    for (int s = 56; s >= 0; s -= 8) out[o++] = (byte) (cur >>> s);
                }
                releaseEncode(states);
                return out;
            }
        }

        byte[] out = new byte[rawSize];
        out[0] = FMT_RAW;
        int o = 1;
        for (int i = 0; i < N; i++) {
            long v = states[i];
            out[o++] = (byte) (v >>> 56);
            out[o++] = (byte) (v >>> 48);
            out[o++] = (byte) (v >>> 40);
            out[o++] = (byte) (v >>> 32);
            out[o++] = (byte) (v >>> 24);
            out[o++] = (byte) (v >>> 16);
            out[o++] = (byte) (v >>> 8);
            out[o++] = (byte) v;
        }
        releaseEncode(states);
        return out;
    }

    public static long[] decode(byte[] payload) {
        return decode(payload, payload == null ? 0 : payload.length);
    }

    /** Decode only the valid prefix of a reusable inflate buffer, not its capacity. */
    public static long[] decode(byte[] payload, int length) {
        if (payload == null || length < 1 || length > payload.length)
            throw new IllegalArgumentException("empty/invalid chunk payload");
        int fmt = payload[0] & 0xff;
        if (fmt == FMT_RAW && length != 1 + N * 8)
            throw new IllegalArgumentException("invalid raw chunk length: " + length);
        if (fmt != FMT_RAW && fmt != FMT_PALETTE)
            throw new IllegalArgumentException("unknown chunk format: " + fmt);
        long[] pooled = DEC_POOL.poll();
        long[] states = pooled != null ? pooled : new long[N];
        boolean success = false;
        try {
            if (fmt == FMT_RAW) {
                int o = 1;
                for (int i = 0; i < N; i++) {
                    states[i] = readLong(payload, o);
                    o += 8;
                }
            } else {
                if (length < 8) throw new IllegalArgumentException("short palette header");
                int paletteSize = ((payload[1] & 0xff) << 8) | (payload[2] & 0xff);
                if (paletteSize == 0 || 8L + 8L * paletteSize > length)
                    throw new IllegalArgumentException("invalid palette size: " + paletteSize);
                int o = 3;
                long[] palette = new long[paletteSize];
                for (int i = 0; i < paletteSize; i++) {
                    palette[i] = readLong(payload, o); o += 8;
                }
                int bpe = payload[o++] & 0xff;
                if (bpe < 1 || bpe > 32 || paletteSize > (1L << bpe))
                    throw new IllegalArgumentException("bad bpe: " + bpe);
                int packedLen = ((payload[o] & 0xff) << 24) | ((payload[o + 1] & 0xff) << 16)
                        | ((payload[o + 2] & 0xff) << 8) | (payload[o + 3] & 0xff);
                o += 4;
                int entriesPerLong = 64 / bpe;
                int expected = ((N + entriesPerLong - 1) / entriesPerLong) * 8;
                if (packedLen != expected || packedLen != length - o)
                    throw new IllegalArgumentException("invalid packed chunk length: " + packedLen);
                long mask = (1L << bpe) - 1;
                int i = 0;
                while (i < N) {
                    long cur = readLong(payload, o); o += 8;
                    for (int slot = 0; slot < entriesPerLong && i < N; slot++) {
                        long idx = cur & mask;
                        cur >>>= bpe;
                        if (idx >= paletteSize)
                            throw new IllegalArgumentException("palette index out of range: " + idx);
                        states[i++] = palette[(int)idx];
                    }
                }
            }
            success = true;
            return states;
        } finally {
            if (!success) releaseStates(states);
        }
    }

    private static long readLong(byte[] b, int o) {
        return ((long)(b[o] & 255) << 56) | ((long)(b[o+1] & 255) << 48)
                | ((long)(b[o+2] & 255) << 40) | ((long)(b[o+3] & 255) << 32)
                | ((long)(b[o+4] & 255) << 24) | ((long)(b[o+5] & 255) << 16)
                | ((long)(b[o+6] & 255) << 8) | (long)(b[o+7] & 255);
    }
}
