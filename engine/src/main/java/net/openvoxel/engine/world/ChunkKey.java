package net.openvoxel.engine.world;

public final class ChunkKey {
    private ChunkKey() {}

    public static long key(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xffffffffL);
    }
}