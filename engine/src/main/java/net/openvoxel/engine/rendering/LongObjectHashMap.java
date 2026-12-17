package net.openvoxel.engine.rendering;

public final class LongObjectHashMap<V> {
    private static final long TOMBSTONE = Long.MIN_VALUE + 1;

    private long[] keys;
    private Object[] vals;
    private int mask;
    private int size;
    private int used;

    public LongObjectHashMap(int initialCapacityPow2) {
        keys = new long[initialCapacityPow2];
        vals = new Object[initialCapacityPow2];
        mask = initialCapacityPow2 - 1;
    }

    public int size() { return size; }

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
                if (keys[i] != TOMBSTONE) return null;
            } else if (keys[i] == key) {
                return (V) v;
            }
            i = (i + 1) & mask;
        }
    }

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

    public void clear() {
        java.util.Arrays.fill(keys, 0L);
        java.util.Arrays.fill(vals, null);
        size = 0;
        used = 0;
    }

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

    private int start(long key) {
        int h = (int) (key ^ (key >>> 32));
        h *= 0x9E3779B9;
        return (h ^ (h >>> 16)) & mask;
    }

    private int findSlot(long key) {
        int i = start(key);
        while (true) {
            Object v = vals[i];
            if (v == null) {
                if (keys[i] != TOMBSTONE) return i;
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
        if (used >= size * 4 && keys.length > 1024) {
            int cap = Math.max(1024, Integer.highestOneBit(Math.max(1, size * 4 - 1)) << 1);
            rehash(cap);
        }
    }
}
