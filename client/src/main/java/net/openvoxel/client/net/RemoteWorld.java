package net.openvoxel.client.net;

import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.ChunkKey;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

/**
 * A World whose chunks come from the network instead of local generation.
 * Missing chunks are created empty (air) and filled when CHUNK packets
 * arrive; the renderer remeshes on each fill via NetClient.
 */
public class RemoteWorld extends World {
    public RemoteWorld() {
        super(0L); // real seed comes from the server in HELLO_ACK
    }

    private long serverSeed = 0L;

    /** Server-authoritative seed (sent in HELLO_ACK). */
    public void setServerSeed(long seed) { this.serverSeed = seed; }

    @Override
    public long getSeed() { return serverSeed; }

    @Override
    public Chunk getChunk(int cx, int cz) {
        final long key = chunkKey(cx, cz);
        return getChunks().computeIfAbsent(key, k -> new Chunk(cx, cz)); // empty air chunk
    }

    /** Read path for light/AO sampling: must NOT create a chunk. The old
     *  auto-create meant every cross-chunk lookup spawned a permanent empty
     *  chunk ("chunks loaded" grew without bound). */
    @Override
    public Chunk getChunkIfLoaded(int cx, int cz) {
        return getChunks().get(chunkKey(cx, cz));
    }

    /** Called by NetClient when a CHUNK packet arrives. Fills the chunk in place. */
    public void applyChunkData(int cx, int cz, long[] states) {
        Chunk chunk = getChunk(cx, cz);
        // Bulk apply: one palette build per section + one version bump per
        // chunk, instead of 131k setState calls (Long boxing + 2 atomic
        // increments per cell) on the render thread. Same codec order as
        // the old loop: (x*16+z)*HEIGHT+y.
        chunk.setAllStates(states);
        chunk.markFilled();
        // The decoded array is transient scratch — return it to the codec pool.
        net.openvoxel.engine.net.ChunkCodec.releaseStates(states);
    }

    /** Called on BLOCK_UPDATE. Returns true when the block actually
     *  changed (remesh needed). */
    public boolean applyBlockUpdate(int x, int y, int z, long state) {
        if (y < 0 || y >= Chunk.HEIGHT) return false;
        int cx = Math.floorDiv(x, Chunk.SIZE), cz = Math.floorDiv(z, Chunk.SIZE);
        Chunk chunk = getChunkIfLoaded(cx, cz);
        if (chunk != null) {
            // Echo of our own prediction: state already matches, so skip the
            // write entirely (avoids a pointless second remesh per edit).
            int lx = Math.floorMod(x, Chunk.SIZE), lz = Math.floorMod(z, Chunk.SIZE);
            long oldState = chunk.getState(lx, y, lz);
            if (oldState == state) return false;
            chunk.setBlock(lx, y, lz, new AbstractBlock(state));
            // Block break feedback: solid -> air bursts debris colored from the
            // broken block's texture. Runs for every break source (us, other
            // players, server events) — one hook covers all. Thread-safe:
            // ParticleEngine queues spawns for the render thread.
            int oldType = BlockState.typeId(oldState);
            int newType = BlockState.typeId(state);
            if (oldType != BlockType.AIR.getId() && newType == BlockType.AIR.getId()) {
                BlockType old = BlockType.fromId(oldType);
                int color = 0x808080;
                if (old != null) {
                    net.openvoxel.engine.rendering.Texture tex = old.getTextureForFace(0);
                    if (tex == null) tex = old.getTextureForFace(2);
                    if (tex != null) color = tex.averageColor();
                }
                net.openvoxel.engine.particles.ParticleEngine.spawn(
                        "block_bits", x + 0.5, y + 0.5, z + 0.5, color);
                net.openvoxel.engine.audio.SoundEngine.play(
                        "block." + old.soundGroup() + ".break",
                        x + 0.5, y + 0.5, z + 0.5);
            } else if (oldType == BlockType.AIR.getId() && newType != BlockType.AIR.getId()) {
                BlockType now = BlockType.fromId(newType);
                if (now != null) {
                    net.openvoxel.engine.audio.SoundEngine.play(
                            "block." + now.soundGroup() + ".place",
                            x + 0.5, y + 0.5, z + 0.5);
                }
            }
            return true;
        }
        return false;
    }

    /** Remote worlds never generate, but they MUST unload — otherwise every
     *  chunk the player walks past stays resident forever. Unloads beyond
     *  renderDistance+1 (no save: the server owns persistence). */
    @Override
    public void tick(Camera camera) {
        if (++tickCount < 100) return; // every 100 world ticks (5s at 20tps)
        tickCount = 0;
        int ccx = (int) Math.floor(camera.getPosition().x) >> 4;
        int ccz = (int) Math.floor(camera.getPosition().z) >> 4;
        int limit = camera.getRenderDistance() + 1;
        for (Chunk c : getChunks().snapshot()) {
            if (Math.abs(c.getChunkX() - ccx) > limit || Math.abs(c.getChunkZ() - ccz) > limit)
                getChunks().remove(net.openvoxel.engine.world.ChunkKey.key(c.getChunkX(), c.getChunkZ()));
        }
    }

    private int tickCount = 0;

    /** Nothing to save locally — the server owns persistence. */
    @Override
    public void save() {}

    private static long chunkKey(int cx, int cz) {
        return ChunkKey.key(cx, cz);
    }
}
