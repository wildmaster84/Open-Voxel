package net.openvoxel.engine.net;

import net.openvoxel.engine.world.Chunk;

/**
 * Chunk state serialization for the CHUNK packet (64-bit states, protocol v4).
 *
 * Iteration order is (x*16+z)*HEIGHT+y — x outer, y inner — matching both
 * the server's old raw writer and RemoteWorld.applyChunkData.
 *
 * Two formats, chosen per chunk by whichever is smaller:
 *
 *   RAW (0):     u8 0, then N u64 state longs (big-endian)
 *   PALETTE (1): u8 1, u16 paletteSize, paletteSize x u64 state,
 *                u8 bitsPerEntry, u32 packedByteLen, packed longs
 *                (big-endian longs, indices LSB-first, entries never
 *                straddle a long boundary)
 *
 * Natural terrain has ~5-15 unique states per chunk, so palette indices
 * pack at 3-4 bits/block vs the old 64 — a ~8x smaller deflate input.
 * The whole payload is zlib-deflated by the caller as before.
 */
public final class ChunkCodec {
    public static final int N = Chunk.SIZE * Chunk.SIZE * Chunk.HEIGHT;

    static final byte FMT_RAW = 0;
    static final byte FMT_PALETTE = 1;

    private ChunkCodec() {}

    /** Pools for the N-long (1 MB) states scratch arrays. Every chunk on the
     *  wire costs one here on BOTH sides (encode scratch, decode output —
     *  JFR: ~1.5 GB/min combined during exploration), and the arrays are
     *  transient: encode discards after writing bytes, the client's
     *  applyChunkData copies cell-by-cell and drops it. Fixed length N, so
     *  exact-size pooling always matches.
     *
     *  SEPARATE pools per side: a single shared pool starved the encoder —
     *  its released scratch was instantly snatched by the net thread's
     *  decode, which then parked the array in the pendingWorldEdits backlog
     *  (the render thread is busy meshing during join storms), so every
     *  encode found the pool empty and allocated 1 MB per chunk. Encode is
     *  effectively single-threaded per connection, so a tiny pool suffices;
     *  the decode pool must cover the in-flight apply backlog. */
    private static final java.util.concurrent.ConcurrentLinkedQueue<long[]> ENC_POOL =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final java.util.concurrent.ConcurrentLinkedQueue<long[]> DEC_POOL =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final int ENC_POOL_MAX = 8;
    private static final int DEC_POOL_MAX = 64;

    private static long[] takeStates() {
        long[] a = ENC_POOL.poll();
        return a != null ? a : new long[N];
    }

    private static void releaseEncode(long[] a) {
        if (a != null && a.length == N && ENC_POOL.size() < ENC_POOL_MAX)
            ENC_POOL.offer(a);
    }

    /** Returns a decoded states array to the pool. Must not be referenced
     *  afterwards. Called by RemoteWorld.applyChunkData (render thread). */
    public static void releaseStates(long[] a) {
        if (a != null && a.length == N && DEC_POOL.size() < DEC_POOL_MAX)
            DEC_POOL.offer(a);
    }

    /** Serialize a chunk's states (uncompressed payload — caller deflates). */
    public static byte[] encode(Chunk chunk) {
        long[] states = takeStates();
        long[] palette = new long[64];   // grows if needed
        int paletteSize = 0;
        // state -> palette index. Linear scan while the palette is small
        // (natural terrain: ~5-15 states — allocation-free and fastest);
        // promote to a HashMap past 32 entries so pathological chunks
        // (thousands of states) can't hang the encoder.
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

                // Second pass: resolve indices and pack. (Storing N indices
                // from pass one would cost 512KB; a re-resolve is cheaper.)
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

        // Raw fallback (pathological palettes would be bigger than raw).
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

    /** Decode an uncompressed payload back into N state longs. */
    public static long[] decode(byte[] payload) {
        if (payload == null || payload.length < 1)
            throw new IllegalArgumentException("empty chunk payload");
        int fmt = payload[0] & 0xff;
        long[] pooled = DEC_POOL.poll();
        long[] states = pooled != null ? pooled : new long[N];

        if (fmt == FMT_RAW) {
            if (payload.length < 1 + N * 8)
                throw new IllegalArgumentException("short raw chunk: " + payload.length);
            int o = 1;
            for (int i = 0; i < N; i++) {
                states[i] = ((long) (payload[o] & 0xff) << 56) | ((long) (payload[o + 1] & 0xff) << 48)
                        | ((long) (payload[o + 2] & 0xff) << 40) | ((long) (payload[o + 3] & 0xff) << 32)
                        | ((long) (payload[o + 4] & 0xff) << 24) | ((long) (payload[o + 5] & 0xff) << 16)
                        | ((long) (payload[o + 6] & 0xff) << 8) | (long) (payload[o + 7] & 0xff);
                o += 8;
            }
            return states;
        }

        if (fmt == FMT_PALETTE) {
            int o = 1;
            int paletteSize = ((payload[o] & 0xff) << 8) | (payload[o + 1] & 0xff);
            o += 2;
            if (paletteSize == 0) throw new IllegalArgumentException("empty palette");
            long[] palette = new long[paletteSize];
            for (int i = 0; i < paletteSize; i++) {
                palette[i] = ((long) (payload[o] & 0xff) << 56) | ((long) (payload[o + 1] & 0xff) << 48)
                        | ((long) (payload[o + 2] & 0xff) << 40) | ((long) (payload[o + 3] & 0xff) << 32)
                        | ((long) (payload[o + 4] & 0xff) << 24) | ((long) (payload[o + 5] & 0xff) << 16)
                        | ((long) (payload[o + 6] & 0xff) << 8) | (long) (payload[o + 7] & 0xff);
                o += 8;
            }
            int bpe = payload[o++] & 0xff;
            if (bpe < 1 || bpe > 32) throw new IllegalArgumentException("bad bpe: " + bpe);
            int packedLen = ((payload[o] & 0xff) << 24) | ((payload[o + 1] & 0xff) << 16)
                    | ((payload[o + 2] & 0xff) << 8) | (payload[o + 3] & 0xff);
            o += 4;
            if (payload.length < o + packedLen)
                throw new IllegalArgumentException("short packed chunk: " + payload.length);

            int entriesPerLong = 64 / bpe;
            int i = 0;
            int end = o + packedLen;
            while (o < end && i < N) {
                long cur = 0;
                for (int s = 56; s >= 0; s -= 8) cur |= (long) (payload[o++] & 0xff) << s;
                for (int slot = 0; slot < entriesPerLong && i < N; slot++) {
                    int idx = (int) (cur & ((1L << bpe) - 1));
                    cur >>>= bpe;
                    if (idx >= paletteSize)
                        throw new IllegalArgumentException("palette index out of range: " + idx + "/" + paletteSize);
                    states[i++] = palette[idx];
                }
            }
            if (i < N) throw new IllegalArgumentException("packed chunk underrun: " + i + "/" + N);
            return states;
        }

        throw new IllegalArgumentException("unknown chunk format: " + fmt);
    }
}
