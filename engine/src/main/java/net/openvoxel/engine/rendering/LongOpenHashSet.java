package net.openvoxel.engine.rendering;

public final class LongOpenHashSet {
    private static final long EMPTY = Long.MIN_VALUE;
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
    private int used;

    public int size() { return size; }

    public synchronized boolean contains(long key) {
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

    public boolean add(long key) {
        synchronized (this) {
            Table t = table;
            if (findKey(t, key) >= 0) return false;
            int i = findSlot(t, key);
            insert(t, i, key);
            return true;
        }
    }

    public boolean remove(long key) {
        synchronized (this) {
            Table t = table;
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

    private static int start(Table t, long key) {
        return net.openvoxel.engine.world.ChunkKey.hash(key) & t.mask;
    }
	
    private static int findSlot(Table t, long key) {
        int i = start(t, key);
        while (true) {
            final long k = t.keys[i];
            if (k == key || k == EMPTY || k == TOMBSTONE) return i;
            i = (i + 1) & t.mask;
        }
    }
	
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
        rehash(size>=table.keys.length/2?table.keys.length<<1:table.keys.length);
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
        if (used >= size * 4 && used>64) {
            int cap = Math.max(1024, Integer.highestOneBit(Math.max(1, size * 4 - 1)) << 1);
            rehash(cap);
        }
    }
}