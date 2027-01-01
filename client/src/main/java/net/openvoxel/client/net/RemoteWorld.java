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
        try {
            chunk.setAllStates(states);
            chunk.markFilled();
        } finally {net.openvoxel.engine.net.ChunkCodec.releaseStates(states);}
    }
	
    /** Game-thread publication of already compacted blocks. Preserve any
     * existing chunk object (including a placeholder used by physics). */
    public void applyPreparedChunk(Chunk prepared) {
        long key = chunkKey(prepared.getChunkX(), prepared.getChunkZ());
        Chunk existing = getChunks().putIfAbsent(key, prepared);
        if (existing != null) existing.installPreparedBlocks(prepared);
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

    public boolean acceptsChunk(int cx,int cz){
        net.openvoxel.engine.VoxelEngine eng=net.openvoxel.engine.VoxelEngine.getEngine();
        if(eng==null||eng.getMemoryViewDistanceCap()==Integer.MAX_VALUE||eng.getCamera()==null)return true;
        Camera cam=eng.getCamera();
        int x=(int)Math.floor(cam.getPosition().x)>>4,z=(int)Math.floor(cam.getPosition().z)>>4;
        int r=cam.getRenderDistance()+1;
        return Math.abs((long)cx-x)<=r&&Math.abs((long)cz-z)<=r;
    }
    static int safeHeapRadius(int current,int loaded,long estimate,long max){
        if(current<=2||loaded<100||estimate<=max*45/100)return current;
        long average=Math.max(1,estimate/loaded);
        int fit=(int)((Math.sqrt((max*.45)/average)-1)/2)-1;
        return Math.max(2,Math.min(current-2,fit));
    }
    private long lastMemorySample;
    private void checkHeap(Camera camera){
        long now=System.nanoTime();
        if(now-lastMemorySample<1_000_000_000L)return;
        lastMemorySample=now;
        Runtime rt=Runtime.getRuntime();
        long used=rt.totalMemory()-rt.freeMemory(),max=rt.maxMemory();
        // Do not react to normal GC fluctuations alone. A genuinely large
        // retained world AND near-exhausted total heap are required.
        if(used<max*85/100||getChunks().size()<100)return;
        long estimate=0;
        java.util.List<Chunk> snapshot=getChunks().snapshot();
        for(Chunk c:snapshot)estimate+=c.blockPayloadBytes()+c.lightPayloadBytes()+1536;
        int cap=safeHeapRadius(camera.getRenderDistance(),snapshot.size(),estimate,max);
        if(cap<camera.getRenderDistance()){
            net.openvoxel.engine.VoxelEngine eng=net.openvoxel.engine.VoxelEngine.getEngine();
            if(eng!=null&&eng.getWorld()==this){
                System.err.println("[client] retained world heap pressure: reducing active radius to "+cap
                        +" (setting unchanged); Java heap "+(used>>20)+"/"+(max>>20)+" MiB");
                eng.setMemoryViewDistanceCap(cap);
            }
        }
    }

    @Override
    public void tick(Camera camera) {
        checkHeap(camera);
        int ccx=(int)Math.floor(camera.getPosition().x)>>4;
        int ccz=(int)Math.floor(camera.getPosition().z)>>4;
        int limit=camera.getRenderDistance()+1;
        // Unload promptly on crossing a chunk boundary or changing distance.
        if(ccx==lastCx&&ccz==lastCz&&limit==lastLimit&&++tickCount<100)return;
        tickCount=0;lastCx=ccx;lastCz=ccz;lastLimit=limit;
        for (Chunk c : getChunks().snapshot()) {
            if (Math.abs(c.getChunkX() - ccx) > limit || Math.abs(c.getChunkZ() - ccz) > limit)
                getChunks().remove(net.openvoxel.engine.world.ChunkKey.key(c.getChunkX(), c.getChunkZ()));
        }
    }

    private int tickCount=0,lastCx=Integer.MIN_VALUE,lastCz,lastLimit=-1;

    @Override
    public void save() {}

    private static long chunkKey(int cx, int cz) {
        return ChunkKey.key(cx, cz);
    }
}
