package net.openvoxel.engine.rendering;

/**
 * Primitive long-keyed concurrent hash set for the renderer's BUILDING
 * markers (meshStates) and dirty-again marks.
 *
 * Replaces ConcurrentHashMap&lt;Long, Boolean&gt;: every visible chunk offset
 * probed it per frame, and each boxed-key operation on JDK 11 can allocate
 * (Long.valueOf beyond the small-value cache).
 *
 * Concurrency model is the same as world.ChunkMap: the whole table lives in
 * one immutable snapshot object behind a volatile reference, reads
 * (contains) are lock-free, writes (add / remove / clear) synchronize on
 * this. Writes are rare compared to reads (a couple of chunk builds per
 * frame vs one contains per visible chunk per frame).
 *
 * Visibility note: an in-place write is a plain array store, so a racing
 * lock-free contains() may briefly miss a just-added key. That is benign
 * for every caller: the scan loop and invalidateChunk() both use add()'s
 * ATOMIC return value (not contains) to claim a build, so a stale miss can
 * only ever skip one frame of work for that chunk — never a duplicate.
 *
 * Slot markers: EMPTY and TOMBSTONE decode to chunks (Integer.MIN_VALUE, 0)
 * and (Integer.MIN_VALUE, 1) — far outside any clamped world, so they can
 * never collide with a real key. (A set has no value array, so emptiness
 * must be encoded in the keys themselves — unlike ChunkMap/LongObjectHashMap,
 * key 0 is a real chunk and cannot mark an empty slot.)
 */
public final class LongOpenHashSet {
    private static final long EMPTY = Long.MIN_VALUE;
    /** Never a real key: it decodes to chunk (-2147483648, 1). */
    private static final long TOMBSTONE = Long.MIN_VALUE + 1;

    private static final class Table {
        final long[] keys;
        final int mask;
        Table(int capacityPow2) {
            keys = new long[capacityPow2];
            java.util.Arrays.fill(keys, EMPTY);
            mask = capacityPow2 - 1;
        }
    }

    private volatile Table table = new Table(1024);
    private volatile int size;
    private int used; // live + tombstones, write-side only (guarded)

    public int size() { return size; }

    public boolean contains(long key) {
        final Table t = table;
        final long[] keys = t.keys;
        int i = start(t, key);
        while (true) {
            final long k = keys[i];
            if (k == key) return true;
            if (k == EMPTY) return false;
            i = (i + 1) & t.mask;
        }
    }

    /** Adds key. Returns false if it was already present (the atomic
     *  claim primitive — see class doc). */
    public boolean add(long key) {
        synchronized (this) {
            Table t = table;
            // Membership MUST probe past tombstones (findKey): a key can
            // live beyond a tombstone in its probe chain, and findSlot
            // stops at the first tombstone — using it here would insert a
            // DUPLICATE, and a later remove would take the first copy while
            // the phantom second copy kept claiming the chunk forever.
            if (findKey(t, key) >= 0) return false; // already present
            int i = findSlot(t, key);
            insert(t, i, key);
            return true;
        }
    }

    /** Removes key. Returns true if it was present. */
    public boolean remove(long key) {
        synchronized (this) {
            Table t = table;
            // Probe PAST tombstones to the key or a true EMPTY slot.
            // findSlot stops at the first tombstone, so a key inserted
            // before some other key's removal (i.e. living beyond that
            // tombstone in the probe chain) was NEVER found here — remove
            // returned false and left a permanent phantom entry. For
            // meshStates that meant a BUILDING claim no build owned:
            // every later invalidation parked behind the dead claim and
            // the chunk never rebuilt again (the permanent ghost blocks).
            int i = findKey(t, key);
            if (i < 0) return false;
            t.keys[i] = TOMBSTONE;
            size--;
            maybeShrink(t);
            return true;
        }
    }

    public void clear() {
        synchronized (this) {
            Table t = table;
            java.util.Arrays.fill(t.keys, EMPTY);
            size = 0;
            used = 0;
        }
    }

    // ---- internals (write-side, guarded by synchronized(this)) ----

    private static int start(Table t, long key) {
        int h = (int) (key ^ (key >>> 32));
        h *= 0x9E3779B9;
        return (h ^ (h >>> 16)) & t.mask;
    }

    /** Index of key's slot: occupied, or the first empty/tombstone slot
     *  where it should go. Probes always terminate: the table is kept
     *  >= 25% truly empty by the load-factor grow below. */
    private static int findSlot(Table t, long key) {
        int i = start(t, key);
        while (true) {
            final long k = t.keys[i];
            if (k == key || k == EMPTY || k == TOMBSTONE) return i;
            i = (i + 1) & t.mask;
        }
    }

    /** Index of key's LIVE slot, or -1 if absent. Probes past tombstones
     *  (they don't terminate a chain — only EMPTY does), matching
     *  contains(). This is the only correct membership/removal probe. */
    private static int findKey(Table t, long key) {
        int i = start(t, key);
        while (true) {
            final long k = t.keys[i];
            if (k == key) return i;
            if (k == EMPTY) return -1;
            i = (i + 1) & t.mask;
        }
    }

    private void insert(Table t, int i, long key) {
        if (t.keys[i] == EMPTY) used++;
        t.keys[i] = key;
        size++;
        if (used >= (t.keys.length * 3) >> 2) grow();
    }

    private void grow() {
        rehash(table.keys.length << 1);
    }

    private void rehash(int capacityPow2) {
        Table old = table;
        Table t = new Table(capacityPow2);
        for (int i = 0; i < old.keys.length; i++) {
            long k = old.keys[i];
            if (k == EMPTY || k == TOMBSTONE) continue;
            int j = start(t, k);
            while (t.keys[j] != EMPTY) j = (j + 1) & t.mask;
            t.keys[j] = k;
        }
        used = size;
        table = t;
    }

    private void maybeShrink(Table t) {
        // Clear tombstone bloat when it dominates the table, sizing the
        // fresh table for ~4x the live entries (never below the initial
        // capacity, always pow2, always >= 25% empty so probes terminate).
        if (used >= size * 4 && t.keys.length > 1024) {
            int cap = Math.max(1024, Integer.highestOneBit(Math.max(1, size * 4 - 1)) << 1);
            rehash(cap);
        }
    }
}
