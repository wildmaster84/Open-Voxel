package net.openvoxel.client.net;

import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.ChunkKey;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.Block;

public class RemoteWorld extends World {
    public RemoteWorld() {
        super(0L);
    }

    private long serverSeed = 0L;

    public void setServerSeed(long seed) { this.serverSeed = seed; }

    @Override
    public long getSeed() { return serverSeed; }

    @Override
    public Chunk getChunk(int cx, int cz) {
        final long key = chunkKey(cx, cz);
        return getChunks().computeIfAbsent(key, k -> new Chunk(cx, cz)); // empty air chunk
    }

    @Override
    public Chunk getChunkIfLoaded(int cx, int cz) {
        return getChunks().get(chunkKey(cx, cz));
    }

    public void applyChunkData(int cx, int cz, long[] states) {
        Chunk chunk = getChunk(cx, cz);
        chunk.setAllStates(states);
        chunk.markFilled();
        net.openvoxel.engine.net.ChunkCodec.releaseStates(states);
    }
	
    public boolean applyBlockUpdate(int x, int y, int z, long state) {
        if (y < 0 || y >= Chunk.HEIGHT) return false;
        int cx = Math.floorDiv(x, Chunk.SIZE), cz = Math.floorDiv(z, Chunk.SIZE);
        Chunk chunk = getChunkIfLoaded(cx, cz);
        if (chunk != null) {
            int lx = Math.floorMod(x, Chunk.SIZE), lz = Math.floorMod(z, Chunk.SIZE);
            long oldState = chunk.getState(lx, y, lz);
            if (oldState == state) return false;
            chunk.setBlock(lx, y, lz, new AbstractBlock(state));
            int oldType = BlockState.typeId(oldState);
            int newType = BlockState.typeId(state);
            net.openvoxel.engine.light.LightEngine le =
                    net.openvoxel.engine.VoxelEngine.getLightEngine();
            if (le != null) {
                le.onBlockChanged(this, x, y, z,
                        BlockRegistry.byId(oldType), BlockRegistry.byId(newType));
            }
            if (oldType != BlockRegistry.AIR.getId() && newType == BlockRegistry.AIR.getId()) {
                Block old = BlockRegistry.byId(oldType);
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
            } else if (oldType == BlockRegistry.AIR.getId() && newType != BlockRegistry.AIR.getId()) {
                Block now = BlockRegistry.byId(newType);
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

    @Override
    public void tick(Camera camera) {
        if (++tickCount < 100) return;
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

    @Override
    public void save() {}

    private static long chunkKey(int cx, int cz) {
        return ChunkKey.key(cx, cz);
    }
}
