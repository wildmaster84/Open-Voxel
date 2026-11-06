package net.openvoxel.engine.world;

import java.util.*;

import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

/**
 * Packed 16x16x16 block-state storage with a paletted bit layout.
 *
 * <p><b>Concurrency model.</b> Sections are written by the main thread, the
 * liquid sim thread, and network chunk fills, while mesh/light worker
 * threads read them constantly (LightEngine's BFS alone touches hundreds
 * of thousands of cells per chunk rebuild). Locking reads would be far too
 * hot, and lock-free reads used to race the writer's palette resize:
 * resizeBits updated bitsPerBlock/entriesPerLong <i>before</i> swapping the
 * data array, so a concurrent readIndex computed a word index with the NEW
 * packing against the OLD array — ArrayIndexOutOfBoundsException (index 328
 * into a 256-long array) when it landed in the window, and silently garbage
 * palette indices the rest of the time. That was the "place water near a
 * tree and the liquid glitches / sections stop rendering" bug: tree
 * sections sit at the 16-entry palette boundary and water's flowing states
 * push them over it, resizing mid-read.
 *
 * <p>The fix: every reader goes through {@link #view}, an immutable snapshot
 * of (packing + data array + palette array) published with a single volatile
 * write. A reader that grabs one View reference always gets a
 * self-consistent packing/data/palette triple — either fully before or
 * fully after any resize. Structural changes (palette growth, bit resize,
 * direct switch) happen under the section monitor and publish a new View
 * with the new data array built <i>completely</i> first. Per-cell writes
 * mutate the current View's data array in place under the same monitor; a
 * reader may observe a cell's old or new value (benign — meshes are
 * version-checked anyway) but never an out-of-bounds index or a mixed
 * packing.
 */
final class BlockSectionStorage {
    static final int SX = 16, SY = 16, SZ = 16, COUNT = SX * SY * SZ;
    private static final int MIN_BITS = 4;
    private static final int DIRECT_BITS = 64;
    private static final long[] EMPTY_INVERSE = new long[0];

    /** Immutable reader snapshot. All fields final; the data array is
     *  shared with writers (in-place cell writes) but its LENGTH and the
     *  packing used to decode it never change for a given View. */
    private static final class View {
        final int bitsPerBlock;
        final int entriesPerLong;
        final long valueMask;
        final boolean direct;
        final long[] data;
        final long[] inverse;   // palette index -> state id (direct: empty)

        View(int bitsPerBlock, int entriesPerLong, long valueMask,
             boolean direct, long[] data, long[] inverse) {
            this.bitsPerBlock = bitsPerBlock;
            this.entriesPerLong = entriesPerLong;
            this.valueMask = valueMask;
            this.direct = direct;
            this.data = data;
            this.inverse = inverse;
        }
    }

    /** Published reader snapshot. Writers replace it (under the monitor)
     *  on every structural change; readers never lock. */
    private volatile View view;

    /** Writer-side palette state, guarded by the section monitor. Kept in
     *  lockstep with view.inverse: after every publish,
     *  inverse.size() == view.inverse.length. */
    private final Map<Long,Integer> palette = new HashMap<>();
    private final ArrayList<Long> inverse = new ArrayList<>();

    BlockSectionStorage() {
        palette.put(0L, 0);
        inverse.add(0L);
        int bits = MIN_BITS;
        int epl = Math.max(1, 64 / bits);
        long mask = (bits == 64) ? ~0L : ((1L << bits) - 1L);
        view = new View(bits, epl, mask, false,
                new long[(COUNT + epl - 1) / epl], new long[]{0L});
    }

    /** Placeholder for the decode paths: fields are filled in, then the
     *  View is published once at the end. Never shared before that. */
    BlockSectionStorage(boolean skipInit) {
        view = new View(0, 0, 0L, false, new long[0], EMPTY_INVERSE);
    }

    private static int idx(int x, int y, int z) {
        return (y * SZ + z) * SX + x;
    }

    private static void checkLocal(int x, int y, int z) {
        if ((x | y | z) < 0 || x >= SX || y >= SY || z >= SZ) {
            throw new IndexOutOfBoundsException("Local out of range x=" + x + " y=" + y + " z=" + z);
        }
    }

    // ---- reads (lock-free) ----

    long getId(int x, int y, int z) {
        checkLocal(x, y, z);
        View v = view;
        long index = readIndex(v, idx(x, y, z));
        return v.direct ? index : v.inverse[(int) index];
    }

    /** True if this section's palette contains any emissive block type —
     *  lets the block-light pass skip whole sections (daytime chunks with
     *  no torches/lava cost ~32 palette checks instead of 131k state
     *  decodes). Direct mode conservatively returns true. */
    boolean possibleEmission() {
        View v = view;
        if (v.direct) return true;
        for (int i = 0; i < v.inverse.length; i++) {
            if (BlockType.fromId(BlockState.typeId(v.inverse[i])).lightEmission() > 0)
                return true;
        }
        return false;
    }

    // ---- writes (guarded by the section monitor) ----

    void setId(int x, int y, int z, long id) {
        checkLocal(x, y, z);
        if (id < 0) throw new IllegalArgumentException("Negative block state: " + id);
        synchronized (this) {
            View v = view;
            if (v.direct) { writeIndex(v, idx(x, y, z), id); return; }
            Integer got = palette.get(id);
            if (got != null) { writeIndex(v, idx(x, y, z), got); return; }
            // internLocked may publish a new View (palette growth / bit
            // resize) — read `view` AFTER it returns, never as an argument
            // evaluated before it (Java evaluates arguments left-to-right,
            // which would write the new palette index into the OLD packing).
            long value = internLocked(id);
            writeIndex(view, idx(x, y, z), value);
        }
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
        if (id < 0) throw new IllegalArgumentException("Negative block state: " + id);
        synchronized (this) {
            View v = view;
            if (v.direct) { writeIndex(v, linearIndex, id); return; }
            Integer got = palette.get(id);
            if (got != null) { writeIndex(v, linearIndex, got); return; }
            long value = internLocked(id);
            writeIndex(view, linearIndex, value);
        }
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
        synchronized (this) {
            // Intern all distinct states up front so any resize / direct
            // switch happens before we snapshot the palette indices.
            for (int d = 0; d < nDistinct; d++) internLocked(distinct[d]);
            View v = view;
            long[] palIdx = new long[nDistinct];
            for (int d = 0; d < nDistinct; d++)
                palIdx[d] = v.direct ? distinct[d] : palette.get(distinct[d]);
            for (int i = 0; i < COUNT; i++)
                writeIndex(v, i, palIdx[map[i]]);
        }
    }

    // ---- structural changes (monitor held) ----

    /** Interns {@code id}, growing the palette (publishing a new View with
     *  the extended inverse snapshot) and resizing bits / switching to
     *  direct exactly like per-cell setId. Returns the value writeIndex
     *  expects: the palette index, or the raw id once direct. */
    private long internLocked(long id) {
        View v = view;
        if (v.direct) return id;
        Integer got = palette.get(id);
        if (got != null) return got;

        int next = inverse.size();
        palette.put(id, next);
        inverse.add(id);
        long[] invSnap = java.util.Arrays.copyOf(v.inverse, v.inverse.length + 1);
        invSnap[v.inverse.length] = id;

        int needBits = Math.max(MIN_BITS, ceilLog2(invSnap.length));
        if (needBits > v.bitsPerBlock) {
            if (needBits > 24) {
                switchToDirectLocked();
                return id;
            }
            resizeBitsLocked(needBits, invSnap);
            return next;
        }
        // Same packing, same data array — only the palette grew.
        view = new View(v.bitsPerBlock, v.entriesPerLong, v.valueMask, false, v.data, invSnap);
        return next;
    }

    /** Repacks data into a new array with the new bit width, building it
     *  completely before publishing. The old View and its array stay
     *  untouched for readers still holding them. */
    private void resizeBitsLocked(int newBits, long[] invSnap) {
        View v = view;
        if (newBits == v.bitsPerBlock) return;

        int newEntries = Math.max(1, 64 / newBits);
        long newMask = (newBits == 64) ? ~0L : ((1L << newBits) - 1L);
        long[] newData = new long[(COUNT + newEntries - 1) / newEntries];

        for (int i = 0; i < COUNT; i++) {
            int oldWord = i / v.entriesPerLong;
            int oldOffset = (i % v.entriesPerLong) * v.bitsPerBlock;
            long val = (v.data[oldWord] >>> oldOffset) & v.valueMask;
            int newWord = i / newEntries;
            int newOffset = (i % newEntries) * newBits;
            newData[newWord] |= val << newOffset;
        }
        view = new View(newBits, newEntries, newMask, false, newData, invSnap);
    }

    /** Switches to 64-bit direct storage (one raw state per long), building
     *  the new array completely before publishing. */
    private void switchToDirectLocked() {
        View v = view;
        long[] newData = new long[COUNT];
        for (int i = 0; i < COUNT; i++) {
            int oldWord = i / v.entriesPerLong;
            int oldOffset = (i % v.entriesPerLong) * v.bitsPerBlock;
            long val = (v.data[oldWord] >>> oldOffset) & v.valueMask;
            newData[i] = v.direct ? val : v.inverse[(int) val];
        }
        palette.clear();
        inverse.clear();
        view = new View(DIRECT_BITS, 1, ~0L, true, newData, EMPTY_INVERSE);
    }

    // ---- packed access ----

    private static long readIndex(View v, int i) {
        int word = i / v.entriesPerLong;
        int offset = (i % v.entriesPerLong) * v.bitsPerBlock;
        return (v.data[word] >>> offset) & v.valueMask;
    }

    private static void writeIndex(View v, int i, long value) {
        int word = i / v.entriesPerLong;
        int offset = (i % v.entriesPerLong) * v.bitsPerBlock;
        long mask = ~(v.valueMask << offset);
        v.data[word] = (v.data[word] & mask) | ((value & v.valueMask) << offset);
    }

    private static int ceilLog2(int n) {
        if (n <= 1) return 1;
        return 32 - Integer.numberOfLeadingZeros(n - 1);
    }

    // ---- serialization ----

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

    /** One consistent View snapshot for the whole encode — a save can no
     *  longer tear across a concurrent palette resize. */
    byte[] serialize() {
        View v = view;
        int palSize = v.direct ? 0 : v.inverse.length;
        int len = v.data.length;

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
        out[pos++] = (byte) (v.direct ? 1 : 0);
        out[pos++] = (byte) v.bitsPerBlock;

        writeShortLE(out, pos, palSize);
        pos += 2;

        for (int i = 0; i < palSize; i++) {
            long id = v.inverse[i];
            writeLongLE(out, pos, id);
            pos += 8;
        }

        writeIntLE(out, pos, len);
        pos += 4;

        for (int i = 0; i < len; i++) {
            writeLongLE(out, pos, v.data[i]);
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

        long[] invSnap = new long[palSize];
        for (int i = 0; i < palSize; i++) {
            long id = readIntLE(arr, pos) & 0xFFFFFFFFL;
            pos += 4;
            id = (version == 1) ? BlockState.migrateV1((int) id) : BlockState.fromV2((int) id);
            s.palette.put(id, i);
            s.inverse.add(id);
            invSnap[i] = id;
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

        long[] data = new long[dataLen];
        for (int i = 0; i < dataLen; i++) {
            data[i] = readLongLE(arr, pos);
            pos += 8;
        }

        s.view = new View(bits, Math.max(1, 64 / bits),
                (bits == 64) ? ~0L : ((1L << bits) - 1L),
                direct, data, direct ? EMPTY_INVERSE : invSnap);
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

        long[] invSnap = new long[palSize];
        for (int i = 0; i < palSize; i++) {
            long id = readLongLE(arr, pos);
            pos += 8;
            s.palette.put(id, i);
            s.inverse.add(id);
            invSnap[i] = id;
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

        long[] data = new long[dataLen];
        for (int i = 0; i < dataLen; i++) {
            data[i] = readLongLE(arr, pos);
            pos += 8;
        }

        s.view = new View(bits, Math.max(1, 64 / bits),
                (bits == 64) ? ~0L : ((1L << bits) - 1L),
                direct, data, direct ? EMPTY_INVERSE : invSnap);
        return s;
    }

}
