package net.openvoxel.engine.world;

/** Canonical 64-bit chunk-key packing: high 32 = cx, low 32 = cz unsigned.
 *  Was duplicated in World, SaveManager, ChunkIndexEntry, Renderer and
 *  LightEngine — one bug fix now lands everywhere. */
public final class ChunkKey {
    private ChunkKey() {}

    public static long key(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xffffffffL);
    }
}
