package net.openvoxel.engine.world;

import java.util.ArrayList;
import java.util.function.LongFunction;

/**
 * Primitive long-keyed (long → Chunk) hash map for the world's chunk table.
 *
 * Replaces ConcurrentHashMap&lt;Long, Chunk&gt;. That map boxed a Long for every
 * lookup, and on JDK 11 every treeified-bin lookup of a Comparable key runs
 * Class.getGenericInterfaces(), which ALLOCATES. Chunk lookups happen
 * millions of times per second (mesher, light engine, renderer), so the
 * boxing + reflection churn was the dominant driver of the GC sawtooth
 * (heap climbing hundreds of MB between full GCs while idle).
 *
 * Open addressing, linear probing, power-of-two capacity. Reads are
 * lock-free: the whole table lives in one immutable snapshot object whose
 * reference is volatile, so a reader always probes a consistent array pair.
 * Writes (putIfAbsent / computeIfAbsent / remove) synchronize on this —
 * they are rare (chunk load, fill, unload) compared to reads.
 *
 * Visibility note: an in-place write is a plain array store, so a racing
 * lock-free get() may briefly miss a just-inserted chunk. That is benign:
 * chunk fills trigger remesh through the chunk's own version counters
 * (which provide the happens-before edge for contents), and a missed
 * getChunkIfLoaded simply skips a frame of work for that chunk.
 */
public final class ChunkMap {
    /** Slot marker for removed entries. Never a real key: it decodes to
     *  chunk (-2147483648, 1) — far outside any clamped world. */
    private static final long TOMBSTONE = Long.MIN_VALUE + 1;

    private static final class Table {
        final long[] keys;
        final Chunk[] vals;
        final int mask;
        Table(int capacityPow2) {
            keys = new long[capacityPow2];
            vals = new Chunk[capacityPow2];
            mask = capacityPow2 - 1;
        }
    }

    private volatile Table table = new Table(1024);
    private volatile int size;
    private int used; // live + tombstones, write-side only (guarded)

    public int size() { return size; }

    public Chunk get(long key) {
        final Table t = table;
        final long[] keys = t.keys;
        final Chunk[] vals = t.vals;
        int i = start(t, key);
        while (true) {
            final Chunk v = vals[i];
            if (v == null) {
                if (keys[i] != TOMBSTONE) return null; // true empty: miss
            } else if (keys[i] == key) {
                return v;
            }
            i = (i + 1) & t.mask;
        }
    }

    public Chunk putIfAbsent(long key, Chunk c) {
        synchronized (this) {
            Table t = table;
            int i = findSlot(t, key);
            if (vals(t)[i] != null) return vals(t)[i]; // existing
            insert(t, i, key, c);
            return null;
        }
    }

    public Chunk computeIfAbsent(long key, LongFunction<Chunk> fn) {
        synchronized (this) {
            Table t = table;
            int i = findSlot(t, key);
            Chunk existing = vals(t)[i];
            if (existing != null) return existing;
            // Mapping function runs under the lock: it only allocates an
            // empty Chunk, so contention is negligible.
            Chunk created = fn.apply(key);
            insert(t, i, key, created);
            return created;
        }
    }

    public Chunk remove(long key) {
        synchronized (this) {
            Table t = table;
            int i = findSlot(t, key);
            Chunk old = vals(t)[i];
            if (old != null) {
                t.vals[i] = null;
                t.keys[i] = TOMBSTONE;
                size--;
                maybeShrink(t);
            }
            return old;
        }
    }

    /** Copy of all live chunks. Used by save/unload passes, which run
     *  rarely — snapshotting a few hundred entries is nothing. */
    public ArrayList<Chunk> snapshot() {
        synchronized (this) {
            ArrayList<Chunk> out = new ArrayList<>(size);
            Table t = table;
            for (int i = 0; i < t.vals.length; i++)
                if (t.vals[i] != null) out.add(t.vals[i]);
            return out;
        }
    }

    // ---- internals (all write-side, guarded by synchronized(this)) ----

    private static int start(Table t, long key) {
        int h = (int) (key ^ (key >>> 32));
        h *= 0x9E3779B9;
        return (h ^ (h >>> 16)) & t.mask;
    }

    private static Chunk[] vals(Table t) { return t.vals; }

    /** Index of key's slot: occupied (vals != null) or the first
     *  empty/tombstone slot where it should go. */
    private int findSlot(Table t, long key) {
        int i = start(t, key);
        while (true) {
            if (t.vals[i] == null) {
                if (t.keys[i] != TOMBSTONE) return i; // true empty: insert here
            } else if (t.keys[i] == key) {
                return i;
            }
            i = (i + 1) & t.mask;
        }
    }

    private void insert(Table t, int i, long key, Chunk c) {
        if (t.vals[i] == null) used++;
        t.keys[i] = key;
        t.vals[i] = c;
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
            Chunk v = old.vals[i];
            if (v == null) continue;
            int j = start(t, old.keys[i]);
            while (t.vals[j] != null) j = (j + 1) & t.mask;
            t.keys[j] = old.keys[i];
            t.vals[j] = v;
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
