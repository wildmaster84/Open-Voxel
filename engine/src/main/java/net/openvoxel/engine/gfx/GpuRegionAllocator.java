package net.openvoxel.engine.gfx;

import java.util.LinkedHashSet;

/** Render-thread buddy allocator. The caller must retire GPU ranges behind a
 * fence before returning them. Allocation never waits for the GPU. */
final class GpuRegionAllocator {
    static final int MIN_CLASS = 8; // 256 B: distant/simple indexed meshes need little storage
    final int maxClass;
    final long capacity;
    private final LinkedHashSet<Long>[] free;
    long allocatedBytes;

    @SuppressWarnings("unchecked")
    GpuRegionAllocator(long capacity) {
        if (capacity < (1L << MIN_CLASS) || Long.bitCount(capacity) != 1)
            throw new IllegalArgumentException("Power-of-two capacity required");
        this.capacity = capacity;
        maxClass = Long.numberOfTrailingZeros(capacity);
        free = new LinkedHashSet[maxClass - MIN_CLASS + 1];
        for (int i = 0; i < free.length; i++) free[i] = new LinkedHashSet<>();
        free[maxClass - MIN_CLASS].add(0L);
    }

    static int sizeClass(long bytes) {
        if (bytes <= 0) throw new IllegalArgumentException("bytes");
        return Math.max(MIN_CLASS, 64 - Long.numberOfLeadingZeros(bytes - 1));
    }

    long allocate(int cls) {
        if (cls < MIN_CLASS || cls > maxClass) return -1;
        int c = cls;
        while (c <= maxClass && free[c - MIN_CLASS].isEmpty()) c++;
        if (c > maxClass) return -1;
        LinkedHashSet<Long> bucket = free[c - MIN_CLASS];
        java.util.Iterator<Long> it = bucket.iterator();
        long offset = it.next();
        it.remove();
        while (c > cls) {
            --c;
            free[c - MIN_CLASS].add(offset + (1L << c));
        }
        allocatedBytes += 1L << cls;
        return offset;
    }

    void release(long offset, int cls) {
        if (cls < MIN_CLASS || cls > maxClass || offset < 0
                || offset >= capacity || (offset & ((1L << cls) - 1)) != 0)
            throw new IllegalArgumentException("Invalid GPU range");
        allocatedBytes -= 1L << cls;
        while (cls < maxClass) {
            long buddy = offset ^ (1L << cls);
            if (!free[cls - MIN_CLASS].remove(buddy)) break;
            offset = Math.min(offset, buddy);
            cls++;
        }
        if (!free[cls - MIN_CLASS].add(offset)) throw new IllegalStateException("GPU range double free");
    }
}
