package net.openvoxel.engine.world;

public final class ChunkKey {
    private ChunkKey() {}
    /** Mix both coordinate halves before truncating; x^z alone collapses
     * square worlds into a few hundred buckets at large view distances. */
    public static int hash(long key) {
        key ^= key >>> 33;
        key *= 0xff51afd7ed558ccdL;
        key ^= key >>> 33;
        key *= 0xc4ceb9fe1a85ec53L;
        key ^= key >>> 33;
        return (int)key;
    }

    public static long key(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xffffffffL);
    }
}