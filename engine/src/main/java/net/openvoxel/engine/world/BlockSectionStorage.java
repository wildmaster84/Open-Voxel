package net.openvoxel.engine.world;

import java.util.*;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

final class BlockSectionStorage {
    static final int SX = 16, SY = 16, SZ = 16, COUNT = SX * SY * SZ;
    private static final int MIN_BITS = 4;
    private static final int DIRECT_BITS = 64;

    private int bitsPerBlock;
    private boolean direct;
    private long[] data;
    private final Map<Long,Integer> palette = new HashMap<>();
    private final ArrayList<Long> inverse = new ArrayList<>();

    private int entriesPerLong;
    private long valueMask;

    BlockSectionStorage() {
        this.bitsPerBlock = MIN_BITS;
        this.direct = false;
        this.entriesPerLong = Math.max(1, 64 / bitsPerBlock);
        this.valueMask = (bitsPerBlock == 64) ? ~0L : ((1L << bitsPerBlock) - 1L);
        int longsNeeded = (int)Math.ceil((double)COUNT / entriesPerLong);
        this.data = new long[longsNeeded];

        palette.put(0L, 0);
        inverse.add(0L);
    }
    
    BlockSectionStorage(boolean skipInit) {
        this.bitsPerBlock = 0;
        this.direct = false;
        this.entriesPerLong = 0;
        this.valueMask = 0L;
        this.data = new long[0];
    }

    private static int idx(int x, int y, int z) {
    	return (y * SZ + z) * SX + x;
    }
    
    private static void checkLocal(int x, int y, int z) {
        if ((x | y | z) < 0 || x >= SX || y >= SY || z >= SZ) {
            throw new IndexOutOfBoundsException("Local out of range x=" + x + " y=" + y + " z=" + z);
        }
    }

    long getId(int x, int y, int z) {
        checkLocal(x, y, z);
        long index = readIndex(idx(x, y, z));
        return direct ? index : inverse.get((int) index);
    }

    void setId(int x, int y, int z, long id) {
        checkLocal(x, y, z);
        if (id < 0) throw new IllegalArgumentException("Negative block state: " + id);

        writeIndex(idx(x, y, z), internIndex(id));
    }

    /** Registers {@code id} in the palette (growing bits / switching to
     *  direct exactly like per-cell setId) and returns the value writeIndex
     *  expects: the palette index, or the raw id once direct. */
    private long internIndex(long id) {
        if (!direct) {
            Integer got = palette.get(id);
            if (got == null) {
                got = palette.size();
                palette.put(id, got);
                inverse.add(id);

                int needBits = Math.max(MIN_BITS, ceilLog2(inverse.size()));
                if (needBits > bitsPerBlock) {
                    if (needBits > 24) {
                        switchToDirect();
                    } else {
                        resizeBits(needBits);
                    }
                }
            }
            // switchToDirect may have flipped us mid-intern: in direct mode
            // the raw id is the value to write.
            return direct ? id : got;
        }
        if ((id & ~((1L << DIRECT_BITS) - 1L)) != 0) {
            throw new IllegalArgumentException("State too large for direct mode: " + id);
        }
        return id;
    }

    /** Bulk fill in section-local order ((y*16+z)*16+x). Same result as
     *  per-cell setId, but interns each DISTINCT state once (boxing ~10
 *      values instead of 4096 boxed map lookups) and writes raw indices in
     *  one pass. Used by Chunk.setAllStates for network chunk fills. */
    void setAll(long[] secStates) {
        long[] distinct = new long[16];
        int nDistinct = 0;
        int[] map = new int[COUNT];
        for (int i = 0; i < COUNT; i++) {
            long id = secStates[i];
            if (id < 0) throw new IllegalArgumentException("Negative block state: " + id);
            int d = 0;
            while (d < nDistinct && distinct[d] != id) d++;
            if (d == nDistinct) {
                if (nDistinct == distinct.length)
                    distinct = java.util.Arrays.copyOf(distinct, nDistinct * 4);
                distinct[nDistinct++] = id;
            }
            map[i] = d;
        }
        // Intern all distinct states up front so any resize / direct switch
        // happens before we snapshot the palette indices.
        for (int d = 0; d < nDistinct; d++) internIndex(distinct[d]);
        long[] palIdx = new long[nDistinct];
        for (int d = 0; d < nDistinct; d++)
            palIdx[d] = direct ? distinct[d] : palette.get(distinct[d]);
        for (int i = 0; i < COUNT; i++)
            writeIndex(i, palIdx[map[i]]);
    }

    /** True if this section's palette contains any emissive block type —
     *  lets the block-light pass skip whole sections (daytime chunks with
     *  no torches/lava cost ~32 palette checks instead of 131k state
     *  decodes). Direct mode conservatively returns true. */
    boolean possibleEmission() {
        if (direct) return true;
        for (int i = 0; i < inverse.size(); i++) {
            if (BlockType.fromId(BlockState.typeId(inverse.get(i))).lightEmission() > 0)
                return true;
        }
        return false;
    }

    void fillColumn(int x, int z, int y0, int y1, long id) {
        if (y0 < 0) y0 = 0;
        if (y1 >= SY) y1 = SY - 1;
        if (y0 > y1) return;

        int linear = idx(x, y0, z);
        final int step = SX * SZ;

        for (int y = y0; y <= y1; y++) {
            setIdUncheckedIndex(linear, id);
            linear += step;
        }
    }
    
    void setIdUncheckedIndex(int linearIndex, long id) {
        long paletteIndex;

        if (!direct) {
            Integer got = palette.get(id);
            if (got == null) {
                int next = palette.size();
                palette.put(id, next);
                inverse.add(id);

                int needBits = Math.max(MIN_BITS, ceilLog2(inverse.size()));
                if (needBits > bitsPerBlock) {
                    if (needBits > 24) {
                        switchToDirect();
                        // after switch, direct mode uses raw IDs
            paletteIndex = id;
                        writeIndex(linearIndex, paletteIndex);
                        return;
                    } else {
                        resizeBits(needBits);
                    }
                }
                paletteIndex = next;
            } else {
            paletteIndex = got;
            }
        } else {
            paletteIndex = id;
        }

        writeIndex(linearIndex, paletteIndex);
    }


    private void recalcPacking() {
        this.entriesPerLong = Math.max(1, 64 / bitsPerBlock);
        this.valueMask = (bitsPerBlock == 64) ? ~0L : ((1L << bitsPerBlock) - 1L);
    }

    private void resizeBits(int newBits) {
        int oldBits = this.bitsPerBlock;
        if (newBits == oldBits) return;

        long[] oldData = this.data;
        int oldEntriesPerLong = this.entriesPerLong;

        this.bitsPerBlock = newBits;
        recalcPacking();
        int longsNeeded = (int)Math.ceil((double)COUNT / entriesPerLong);
        this.data = new long[longsNeeded];

        for (int i = 0; i < COUNT; i++) {
            int oldWord = i / oldEntriesPerLong;
            int oldOffset = (i % oldEntriesPerLong) * oldBits;
            long v = (oldData[oldWord] >>> oldOffset) & ((oldBits == 64) ? ~0L : ((1L << oldBits) - 1L));
            writeIndex(i, v);
        }
    }

    private void switchToDirect() {
        this.direct = true;
        this.bitsPerBlock = DIRECT_BITS;
        recalcPacking();

        int oldBitsPerBlock = Math.max(MIN_BITS, ceilLog2(inverse.size()));
        int snapBits = oldBitsPerBlock;
        int snapEntriesPerLong = Math.max(1, 64 / snapBits);
        long snapMask = (snapBits == 64) ? ~0L : ((1L << snapBits) - 1L);
        long[] snap = this.data;

        this.bitsPerBlock = DIRECT_BITS;
        recalcPacking();
        this.data = new long[(int)Math.ceil((double)COUNT / entriesPerLong)];

        for (int i = 0; i < COUNT; i++) {
            int w = i / snapEntriesPerLong;
            int o = (i % snapEntriesPerLong) * snapBits;
            long paletteIndex = (snap[w] >>> o) & snapMask;
            long realId = inverse.get((int)paletteIndex);
            writeIndex(i, realId);
        }

        palette.clear();
        inverse.clear();
    }

    private long readIndex(int i) {
        int word = i / entriesPerLong;
        int offset = (i % entriesPerLong) * bitsPerBlock;

        return (data[word] >>> offset) & valueMask;
    }

    private void writeIndex(int i, long value) {
        int word = i / entriesPerLong;
        int offset = (i % entriesPerLong) * bitsPerBlock;
        long mask = ~(valueMask << offset);
        data[word] = (data[word] & mask) | ((long)value & valueMask) << offset;
    }

    private static int ceilLog2(int n) {
        if (n <= 1) return 1;
        return 32 - Integer.numberOfLeadingZeros(n - 1);
    }
    
    private static void writeShortLE(byte[] arr, int pos, int v) {
        arr[pos    ] = (byte) (v       & 0xFF);
        arr[pos + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void writeIntLE(byte[] arr, int pos, int v) {
        arr[pos    ] = (byte) (v        & 0xFF);
        arr[pos + 1] = (byte) ((v >>>  8) & 0xFF);
        arr[pos + 2] = (byte) ((v >>> 16) & 0xFF);
        arr[pos + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void writeLongLE(byte[] arr, int pos, long v) {
        arr[pos    ] = (byte) (v        & 0xFFL);
        arr[pos + 1] = (byte) ((v >>>  8) & 0xFFL);
        arr[pos + 2] = (byte) ((v >>> 16) & 0xFFL);
        arr[pos + 3] = (byte) ((v >>> 24) & 0xFFL);
        arr[pos + 4] = (byte) ((v >>> 32) & 0xFFL);
        arr[pos + 5] = (byte) ((v >>> 40) & 0xFFL);
        arr[pos + 6] = (byte) ((v >>> 48) & 0xFFL);
        arr[pos + 7] = (byte) ((v >>> 56) & 0xFFL);
    }


    byte[] serialize() {
        int palSize = inverse.size();
        int len = data.length;

        int capacity =
                1 + // version
                1 + // direct
                1 + // bitsPerBlock
                2 + // palette size
                palSize * 8 +
                4 + // data length
                len * 8;

        byte[] out = new byte[capacity];
        int pos = 0;

        out[pos++] = (byte) SECTION_VERSION_CURRENT;
        out[pos++] = (byte) (direct ? 1 : 0);
        out[pos++] = (byte) bitsPerBlock;

        writeShortLE(out, pos, palSize);
        pos += 2;

        for (int i = 0; i < palSize; i++) {
            long id = inverse.get(i);
            writeLongLE(out, pos, id);
            pos += 8;
        }

        writeIntLE(out, pos, len);
        pos += 4;

        for (int i = 0; i < len; i++) {
            writeLongLE(out, pos, data[i]);
            pos += 8;
        }

        return out;
    }

    private static int readShortLE(byte[] arr, int pos) {
        return (arr[pos] & 0xFF) | ((arr[pos + 1] & 0xFF) << 8);
    }

    private static int readIntLE(byte[] arr, int pos) {
        return (arr[pos] & 0xFF)
             | ((arr[pos + 1] & 0xFF) << 8)
             | ((arr[pos + 2] & 0xFF) << 16)
             | ((arr[pos + 3] & 0xFF) << 24);
    }

    private static long readLongLE(byte[] arr, int pos) {
        return ((long)arr[pos]       & 0xFFL)
             | (((long)arr[pos + 1] & 0xFFL) << 8)
             | (((long)arr[pos + 2] & 0xFFL) << 16)
             | (((long)arr[pos + 3] & 0xFFL) << 24)
             | (((long)arr[pos + 4] & 0xFFL) << 32)
             | (((long)arr[pos + 5] & 0xFFL) << 40)
             | (((long)arr[pos + 6] & 0xFFL) << 48)
             | (((long)arr[pos + 7] & 0xFFL) << 56);
    }

    // ---- section codec registry ----
    // Wire/save format for sections is version-stamped (first byte of the
    // blob). Decoders for old versions are FROZEN: a format change adds a new
    // version + decoder here and never edits an existing one. Chunks loaded
    // from an old version are marked dirty by the caller (see peekVersion)
    // so the next save rewrites them in the current format — worlds upgrade
    // themselves lazily, no bulk migration pass, no updater tool.

    /** Version this build WRITES. v3 = 64-bit block states (BlockState). */
    static final int SECTION_VERSION_CURRENT = 3;

    @FunctionalInterface
    private interface SectionDecoder {
        BlockSectionStorage decode(byte[] arr);
    }

    private static final java.util.Map<Integer, SectionDecoder> DECODERS = new java.util.HashMap<>();
    static {
        DECODERS.put(1, BlockSectionStorage::decodeV1); // overloaded-bit layout
        DECODERS.put(2, BlockSectionStorage::decodeV2); // 32-bit states
        DECODERS.put(3, BlockSectionStorage::decodeV3); // 64-bit states (current)
    }

    /** Version stamp of a serialized blob, without decoding it. */
    static int peekVersion(byte[] arr) {
        int v = arr[0] & 0xFF;
        if (!DECODERS.containsKey(v))
            throw new IllegalArgumentException("Unsupported BlockSectionStorage version: " + v);
        return v;
    }

    static BlockSectionStorage deserialize(byte[] arr) {
        int version = peekVersion(arr);
        return DECODERS.get(version).decode(arr);
    }

    // v1: overloaded bit layout (pre-2026-10-04). FROZEN — never edit.
    private static BlockSectionStorage decodeV1(byte[] arr) {
        return decodeLegacy(arr, 1);
    }

    // v2: 32-bit state layout (2026-10-04..05). FROZEN — never edit.
    private static BlockSectionStorage decodeV2(byte[] arr) {
        return decodeLegacy(arr, 2);
    }

    // Shared body of the frozen v1/v2 decoders (both 32-bit palette entries
    // with a per-version state transform). Also frozen.
    private static BlockSectionStorage decodeLegacy(byte[] arr, final int version) {
        int pos = 0;
        pos++; // version byte, already dispatched

        boolean direct = arr[pos++] != 0;
        int bits = arr[pos++] & 0xFF;

        int palSize = readShortLE(arr, pos);
        pos += 2;

        BlockSectionStorage s = new BlockSectionStorage(true);
        s.direct = direct;
        s.bitsPerBlock = bits;
        s.recalcPacking();

        s.palette.clear();
        s.inverse.clear();
        s.inverse.ensureCapacity(palSize);

        for (int i = 0; i < palSize; i++) {
            long id = readIntLE(arr, pos) & 0xFFFFFFFFL;
            pos += 4;
            id = (version == 1) ? BlockState.migrateV1((int) id) : BlockState.fromV2((int) id);
            s.palette.put(id, i);
            s.inverse.add(id);
        }

        int dataLen = readIntLE(arr, pos);
        pos += 4;

        // A corrupt save must fail as a clean exception, not a multi-GB
        // allocation: dataLen is bounded by the packing math, the palette
        // by 1 << bits.
        int maxLongs = (int) Math.ceil((double) COUNT / Math.max(1, 64 / Math.max(1, bits)));
        if (palSize < 0 || palSize > (1 << Math.min(bits, 16))
                || dataLen < 0 || dataLen > maxLongs
                || pos + 8L * dataLen > arr.length) {
            throw new IllegalArgumentException("Corrupt section data: palSize=" + palSize
                    + " bits=" + bits + " dataLen=" + dataLen + " (max " + maxLongs + ")");
        }

        s.data = new long[dataLen];

        // Read longs
        for (int i = 0; i < dataLen; i++) {
            s.data[i] = readLongLE(arr, pos);
            pos += 8;
        }

        return s;
    }

    // v3: 64-bit states (current). When the format changes again, this
    // decoder becomes frozen too and a new one is appended above.
    private static BlockSectionStorage decodeV3(byte[] arr) {
        int pos = 0;
        pos++; // version byte, already dispatched

        boolean direct = arr[pos++] != 0;
        int bits = arr[pos++] & 0xFF;

        int palSize = readShortLE(arr, pos);
        pos += 2;

        BlockSectionStorage s = new BlockSectionStorage(true);
        s.direct = direct;
        s.bitsPerBlock = bits;
        s.recalcPacking();

        s.palette.clear();
        s.inverse.clear();
        s.inverse.ensureCapacity(palSize);

        for (int i = 0; i < palSize; i++) {
            long id = readLongLE(arr, pos);
            pos += 8;
            s.palette.put(id, i);
            s.inverse.add(id);
        }

        int dataLen = readIntLE(arr, pos);
        pos += 4;

        int maxLongs = (int) Math.ceil((double) COUNT / Math.max(1, 64 / Math.max(1, bits)));
        if (palSize < 0 || palSize > (1 << Math.min(bits, 16))
                || dataLen < 0 || dataLen > maxLongs
                || pos + 8L * dataLen > arr.length) {
            throw new IllegalArgumentException("Corrupt section data: palSize=" + palSize
                    + " bits=" + bits + " dataLen=" + dataLen + " (max " + maxLongs + ")");
        }

        s.data = new long[dataLen];

        for (int i = 0; i < dataLen; i++) {
            s.data[i] = readLongLE(arr, pos);
            pos += 8;
        }

        return s;
    }

}
