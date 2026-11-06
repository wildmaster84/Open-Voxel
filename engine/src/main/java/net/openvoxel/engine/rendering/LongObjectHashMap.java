package net.openvoxel.engine.rendering;

/**
 * Primitive long-keyed (long → V) hash map for the renderer's mesh cache.
 *
 * Replaces HashMap&lt;Long, ChunkMesh&gt;: the scan loop looks up every visible
 * chunk offset every frame, and each boxed-key lookup on JDK 11 can allocate
 * (Long.valueOf beyond the small-value cache) — the render loop was boxing
 * a Long per chunk per frame while exploring.
 *
 * Open addressing, linear probing, power-of-two capacity, tombstones for
 * removal (probes continue past them; maybeShrink compacts when they
 * dominate). NOT thread-safe: the mesh cache is touched only on the render
 * thread (drain / scan / evict / clear). Cross-thread chunk state
 * (meshStates) uses LongOpenHashSet instead, which has the lock-free-read
 * machinery this class omits.
 *
 * Slot emptiness is marked by vals[i] == null (key 0 is a REAL chunk key:
 * chunk (0, 0)), the same convention as world.ChunkMap.
 */
public final class LongObjectHashMap<V> {
    /** Slot marker for removed entries. Never a real key: it decodes to
     *  chunk (-2147483648, 1) — far outside any clamped world. */
    private static final long TOMBSTONE = Long.MIN_VALUE + 1;

    private long[] keys;
    private Object[] vals;
    private int mask;
    private int size;
    private int used; // live + tombstones

    public LongObjectHashMap(int initialCapacityPow2) {
        keys = new long[initialCapacityPow2];
        vals = new Object[initialCapacityPow2];
        mask = initialCapacityPow2 - 1;
    }

    public int size() { return size; }

    /** Live keys, tombstones skipped. Snapshot array; caller iterates and
     *  calls get() per key (render thread only, so no concurrent mutation). */
    public long[] keys() {
        long[] out = new long[size];
        int n = 0;
        for (int i = 0; i < keys.length && n < size; i++) {
            if (vals[i] != null) out[n++] = keys[i];
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public V get(long key) {
        int i = start(key);
        while (true) {
            Object v = vals[i];
            if (v == null) {
                if (keys[i] != TOMBSTONE) return null; // true empty: miss
            } else if (keys[i] == key) {
                return (V) v;
            }
            i = (i + 1) & mask;
        }
    }

    /** Inserts or replaces. Returns the previous value, or null. */
    @SuppressWarnings("unchecked")
    public V put(long key, V value) {
        int i = findSlot(key);
        Object old = vals[i];
        if (old != null) {
            vals[i] = value;
            return (V) old;
        }
        insert(i, key, value);
        return null;
    }

    /** Removes the entry. Returns the removed value, or null. */
    @SuppressWarnings("unchecked")
    public V remove(long key) {
        int i = findSlot(key);
        Object old = vals[i];
        if (old == null) return null;
        vals[i] = null;
        keys[i] = TOMBSTONE;
        size--;
        maybeShrink();
        return (V) old;
    }

    /** Drops every entry without calling back into values (callers delete
     *  GPU resources via removeIf first). */
    public void clear() {
        java.util.Arrays.fill(keys, 0L);
        java.util.Arrays.fill(vals, null);
        size = 0;
        used = 0;
    }

    /** Removes entries accepted by the filter. Iteration order is
     *  unspecified; the filter must not modify this map. */
    public void removeIf(LongObjectPredicate<V> filter) {
        for (int i = 0; i < vals.length; i++) {
            Object v = vals[i];
            if (v == null) continue;
            @SuppressWarnings("unchecked") V value = (V) v;
            if (filter.test(keys[i], value)) {
                vals[i] = null;
                keys[i] = TOMBSTONE;
                size--;
            }
        }
        maybeShrink();
    }

    @FunctionalInterface
    public interface LongObjectPredicate<V> {
        boolean test(long key, V value);
    }

    // ---- internals ----

    private int start(long key) {
        int h = (int) (key ^ (key >>> 32));
        h *= 0x9E3779B9;
        return (h ^ (h >>> 16)) & mask;
    }

    /** Index of key's slot: occupied, or the first empty/tombstone slot
     *  where it should go. Probes always terminate: the table is kept
     *  >= 25% truly empty by the load-factor grow below. */
    private int findSlot(long key) {
        int i = start(key);
        while (true) {
            Object v = vals[i];
            if (v == null) {
                if (keys[i] != TOMBSTONE) return i; // true empty: insert here
            } else if (keys[i] == key) {
                return i;
            }
            i = (i + 1) & mask;
        }
    }

    private void insert(int i, long key, V value) {
        if (vals[i] == null) used++;
        keys[i] = key;
        vals[i] = value;
        size++;
        if (used >= (keys.length * 3) >> 2) grow();
    }

    private void grow() {
        rehash(keys.length << 1);
    }

    private void rehash(int capacityPow2) {
        long[] oldKeys = keys;
        Object[] oldVals = vals;
        keys = new long[capacityPow2];
        vals = new Object[capacityPow2];
        mask = capacityPow2 - 1;
        for (int i = 0; i < oldVals.length; i++) {
            Object v = oldVals[i];
            if (v == null) continue;
            int j = start(oldKeys[i]);
            while (vals[j] != null) j = (j + 1) & mask;
            keys[j] = oldKeys[i];
            vals[j] = v;
        }
        used = size;
    }

    private void maybeShrink() {
        // Compact tombstone bloat when it dominates the table, sizing the
        // fresh table for ~4x the live entries (never below the initial
        // capacity, always pow2, always >= 25% empty so probes terminate).
        if (used >= size * 4 && keys.length > 1024) {
            int cap = Math.max(1024, Integer.highestOneBit(Math.max(1, size * 4 - 1)) << 1);
            rehash(cap);
        }
    }
}
