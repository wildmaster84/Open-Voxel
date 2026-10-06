package engine.world;

import java.io.*;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import engine.rendering.Camera;
import engine.entity.Entity;
import engine.world.block.BlockState;
import engine.world.block.BlockType;
import engine.world.saving.SaveManager;


public class World {
    private final Map<Long, Chunk> chunks = new ConcurrentHashMap<>();
    private SaveManager saveManager;

    // ---------- entities ----------
    /** All non-block things in the world: players, mobs, items. */
    private final Map<Integer, Entity> entities = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger nextEntityId = new java.util.concurrent.atomic.AtomicInteger(1);

    /** Registers an entity and assigns it an id (if it doesn't have one). */
    public void addEntity(Entity e) {
        if (e.entityId == 0) e.entityId = nextEntityId.getAndIncrement();
        entities.put(e.entityId, e);
    }

    public void removeEntity(int entityId) { entities.remove(entityId); }

    /** Live player entity matching the identity from HELLO: uuid when the
     *  session has one, case-insensitive username otherwise. */
    public engine.entity.PlayerEntity findPlayer(String uuid, String username) {
        for (Entity e : entities.values()) {
            if (!(e instanceof engine.entity.PlayerEntity)) continue;
            engine.entity.PlayerEntity p = (engine.entity.PlayerEntity) e;
            if (uuid != null && !uuid.isEmpty() && uuid.equals(p.uuid)) return p;
            if ((uuid == null || uuid.isEmpty()) && username != null
                    && username.equalsIgnoreCase(p.username)) return p;
        }
        return null;
    }

    /** All live entities (for persistence). */
    public java.util.Collection<Entity> entities() { return entities.values(); }

    /** Writes entities.dat next to the chunk store. Called by save(); also
     *  fine to call standalone (cheap, player-quit flush). */
    public void saveEntities() {
        java.io.File f = saveManager.entitiesFile();
        f.getParentFile().mkdirs();
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(
                new java.io.FileOutputStream(f))) {
            out.writeInt(engine.entity.EntityIO.MAGIC);
            out.writeInt(engine.entity.EntityIO.VERSION);
            out.writeInt(entities.size());
            for (Entity e : entities.values()) {
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                engine.entity.EntityIO.write(new java.io.DataOutputStream(buf), e);
                out.writeInt(buf.size());
                out.write(buf.toByteArray());
            }
        } catch (IOException e) {
            System.out.println("[world] failed to save entities: " + e.getMessage());
        }
    }

    /** Loads entities.dat if present. Explicit (server calls it at start):
     *  the client-side world must NOT slurp a local server save. Restored
     *  entities keep their ids; new ids continue past the max. */
    public void loadEntities() {
        java.io.File f = saveManager.entitiesFile();
        if (!f.isFile()) return;
        try (java.io.DataInputStream in = new java.io.DataInputStream(
                new java.io.FileInputStream(f))) {
            if (in.readInt() != engine.entity.EntityIO.MAGIC) return;
            if (in.readInt() != engine.entity.EntityIO.VERSION) return;
            int count = in.readInt();
            int maxId = 0;
            for (int i = 0; i < count; i++) {
                int len = in.readInt();
                byte[] rec = new byte[len];
                in.readFully(rec);
                Entity e = engine.entity.EntityIO.read(new java.io.DataInputStream(
                        new java.io.ByteArrayInputStream(rec)));
                if (e == null) continue; // unknown future type
                entities.put(e.entityId, e);
                if (e.entityId > maxId) maxId = e.entityId;
            }
            if (maxId > 0) {
                final int next = maxId + 1;
                nextEntityId.updateAndGet(cur -> Math.max(cur, next));
            }
        } catch (IOException e) {
            System.out.println("[world] ignoring unreadable entities.dat: " + e.getMessage());
        }
    }

    /** One world tick for entities — currently only the client render thread
     *  calls this (the dedicated server does not tick entities yet). */
    public void tickEntities() {
        for (Entity e : entities.values()) e.tick();
    }

    private final long seed;
    private final TerrainGenerator terrain;

    public World(long seed) {
        this.seed = seed;
        this.terrain = new TerrainGenerator(seed);
        saveManager = new SaveManager();
    }

    /** World whose chunks persist under a specific directory
     *  (singleplayer per-world saves). */
    public World(long seed, java.io.File saveDir) {
        this.seed = seed;
        this.terrain = new TerrainGenerator(seed);
        saveManager = new SaveManager(saveDir);
    }

    /** Overridable: RemoteWorld reports the SERVER's seed, not its local 0. */
    public long getSeed() { return seed; }
    
    

    
    
    public Map<Long, Chunk> getChunks() {
    return chunks;
    }


    public Chunk getChunk(int cx, int cz) {
        final long key = getChunkKey(cx, cz);
        Chunk c = chunks.get(key);
        if (c != null) return c;
        // Load/generate OUTSIDE the map: computeIfAbsent held the bin lock
        // through disk IO + full terrain generation, stalling every thread
        // hashing to that bin (mesher pool included). Two threads racing
        // here both generate; putIfAbsent keeps one, the loser is discarded.
        Chunk loaded = saveManager.loadChunk(cx, cz);
        // loadChunk throws on I/O failure — only a never-saved chunk
        // falls through to generation, so disk errors can't silently
        // replace a player's built chunk with virgin terrain.
        if (loaded == null) loaded = generateChunk(cx, cz);
        Chunk winner = chunks.putIfAbsent(key, loaded);
        return (winner != null) ? winner : loaded;
    }

    public Chunk getChunkIfLoaded(int cx, int cz) {
        return chunks.get(getChunkKey(cx, cz));
    }
    
    

    public void ensureChunksAround(int centerCx, int centerCz, int radius) {
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                getChunk(centerCx + dx, centerCz + dz);
            }
        }
    }

    public void unloadFarChunks(int playerChunkX, int playerChunkZ, int renderRadius) {
        unloadChunksBeyondAll(java.util.Collections.singletonList(
                new long[]{playerChunkX, playerChunkZ}), renderRadius);
    }

    /**
     * Unloads chunks that are beyond {@code renderRadius} of EVERY center
     * (one per player), saving them first when dirty. Returns the coords of
     * unloaded chunks (so the caller can fire per-chunk unload events).
     */
    public java.util.List<long[]> unloadChunksBeyondAll(java.util.Collection<long[]> centers, int renderRadius) {
        java.util.List<long[]> unloaded = new java.util.ArrayList<>();
        if (centers.isEmpty()) return unloaded;
        final int limit = renderRadius + 1;
        Iterator<Map.Entry<Long, Chunk>> it = chunks.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Chunk> e = it.next();
            int cx = (int)(e.getKey() >> 32);
            int cz = (int)(e.getKey() & 0xffffffffL);
            boolean nearAny = false;
            for (long[] c : centers) {
                if (Math.abs(cx - c[0]) <= limit && Math.abs(cz - c[1]) <= limit) { nearAny = true; break; }
            }
            if (nearAny) continue;
            if (e.getValue().isDirty()) {
                try {
                    saveManager.saveChunk(e.getValue());
                } catch (IOException ex) {
                    ex.printStackTrace();
                }
            }
            it.remove();
            unloaded.add(new long[]{cx, cz});
        }
        return unloaded;
    }

    public AbstractBlock getBlock(int x, int y, int z) {
        if (y < 0 || y >= Chunk.HEIGHT) return null;
        // SIZE == 16 (power of two): shift/mask == floorDiv/floorMod incl. negatives
        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        int localX = x & 15;
        int localZ = z & 15;
        Chunk chunk = getChunk(chunkX, chunkZ);
        return chunk.getBlock(localX, y, localZ);
    }

    /** Direct state access — no AbstractBlock allocation. Returns AIR state on OOB/missing chunk. */
    public long getState(int x, int y, int z) {
        if (y < 0 || y >= Chunk.HEIGHT) return BlockState.make(BlockType.AIR.getId());
        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        Chunk chunk = chunks.get(getChunkKey(chunkX, chunkZ));
        if (chunk == null) return BlockState.make(BlockType.AIR.getId());
        return chunk.getState(x & 15, y, z & 15);
    }

    public void setBlock(int x, int y, int z, AbstractBlock block) {
        if (y < 0 || y >= Chunk.HEIGHT) return;
        int chunkX = Math.floorDiv(x, Chunk.SIZE);
        int chunkZ = Math.floorDiv(z, Chunk.SIZE);
        int localX = Math.floorMod(x, Chunk.SIZE);
        int localZ = Math.floorMod(z, Chunk.SIZE);
        Chunk chunk = getChunk(chunkX, chunkZ);
        chunk.setBlock(localX, y, localZ, block);
    }

    public Chunk getChunk(int x, int y, int z) {
        int cx = Math.floorDiv(x, Chunk.SIZE);
        int cz = Math.floorDiv(z, Chunk.SIZE);
        return getChunk(cx, cz);
    }

    public void save() {
    	for (Chunk c : chunks.values()) {
    		if (c.isDirty()) {
    			try {
               	saveManager.saveChunk(c);
                   c.markClean();
               } catch (IOException e) {
                   e.printStackTrace();
               }
   		}
           
       }
    	saveEntities();
   }


    private long getChunkKey(int x, int z) {
        return ChunkKey.key(x, z);
    }


    private static final int SEA_LEVEL = TerrainGenerator.SEA_LEVEL;
    private Chunk generateChunk(int cx, int cz) {
        Chunk chunk = new Chunk(cx, cz);
        final int size = Chunk.SIZE;

        // Pass 1: column heights + surface rules (multi-noise generator).
        final int[] heights = new int[size * size];
        chunk.markFilled(); // generated content counts as loaded ground
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                final int wx = cx * size + x;
                final int wz = cz * size + z;
                int h = terrain.height(wx, wz);
                heights[x * size + z] = h;

                // Bedrock floor
                chunk.setState(x, 0, z, BlockType.BEDROCK.getId());

                // Stone body up to the soil line
                final int soilDepth = 4;
                int bodyEnd = h - 1 - soilDepth;
                for (int y = 1; y <= bodyEnd; y++) {
                    chunk.setState(x, y, z, BlockType.STONE.getId());
                }

                // Soil band
                int soilId = terrain.soilBlock(wx, wz, h);
                for (int y = Math.max(1, bodyEnd + 1); y <= h - 2; y++) {
                    chunk.setState(x, y, z, soilId);
                }

                // Surface block
                chunk.setState(x, h - 1, z, terrain.surfaceBlock(wx, wz, h));

                // Water above the surface up to sea level (ocean/lake fill)
                if (h <= SEA_LEVEL) {
                    for (int y = h; y <= SEA_LEVEL; y++) {
                        chunk.setState(x, y, z, BlockType.WATER.getId());
                    }
                }

                // Surface lava pool: dig a shallow bowl, fill with lava.
                int pd = terrain.poolDepth(wx, wz, h);
                if (pd > 0) {
                    for (int y = h - pd; y < h; y++) {
                        chunk.setState(x, y, z, BlockType.LAVA.getId());
                    }
                }

                // Cave carving: spaghetti tunnels through the solid body,
                // stopping short of the surface and the bedrock floor. Deep
                // caves flood with lava. Carved under the ocean too — the
                // water fill above already ran, so cave air below the sea
                // floor stays dry (no breach: carving never touches the
                // floor blocks that hold the water up).
                if (pd <= 0) { // don't carve through lava pools
                    TerrainGenerator.CaveColumn caveCol = terrain.caveColumn(wx, wz, h);
                    for (int y = 6; y < h; y++) {
                        if (terrain.isCave(caveCol, wx, y, wz, h)) {
                            chunk.setState(x, y, z,
                                terrain.isCaveLava(y) ? BlockType.LAVA.getId() : 0);
                        }
                    }
                }
            }
        }

        // Pass 2: trees — chunk-local by construction (canopy radius 2,
        // trunk x/z limited to [2, size-3], so no cross-chunk writes).
        for (int x = 2; x <= size - 3; x++) {
            for (int z = 2; z <= size - 3; z++) {
                final int wx = cx * size + x;
                final int wz = cz * size + z;
                int h = heights[x * size + z];
                if (!terrain.hasTree(wx, wz, h)) continue;
                long surf = chunk.getState(x, h - 1, z);
                if (surf != BlockType.GRASS.getId() && surf != BlockType.SNOWY_GRASS.getId()) continue;
                plantTree(chunk, x, h, z);
            }
        }

        return chunk;
    }

    /** Classic oak: 4-6 trunk, layered canopy. Trunk base at (x, y, z). */
    private void plantTree(Chunk chunk, int x, int y, int z) {
        java.util.Random r = new java.util.Random(((long) x << 44) ^ z ^ seed);
        int trunk = 4 + r.nextInt(3); // 4-6
        int logId = BlockType.OAK_LOG.getId();
        int leafId = BlockType.OAK_LEAVES.getId();
        for (int i = 0; i < trunk; i++) {
            chunk.setState(x, y + i, z, logId);
        }
        int top = y + trunk - 1;
        for (int ly = top - 2; ly <= top; ly++) {
            int rad = (ly >= top - 1) ? 1 : 2;
            for (int dx = -rad; dx <= rad; dx++) {
                for (int dz = -rad; dz <= rad; dz++) {
                    if (dx == 0 && dz == 0 && ly < top) continue; // keep trunk
                    int lx = x + dx, lz = z + dz;
                    if (lx < 0 || lx >= Chunk.SIZE || lz < 0 || lz >= Chunk.SIZE) continue;
                    if (chunk.getState(lx, ly, lz) == BlockType.AIR.getId()) {
                        chunk.setState(lx, ly, lz, leafId);
                    }
                }
            }
        }
    }






	public void tick(Camera camera) {
		final int cameraChunkX = Math.floorDiv((int) camera.getPosition().x, Chunk.SIZE);
        final int cameraChunkZ = Math.floorDiv((int) camera.getPosition().z, Chunk.SIZE);
        final int renderRadius = camera.getRenderDistance();

        // Generation runs on a background thread; skip if the previous batch
        // is still working rather than piling up tasks.
        if (genBusy.compareAndSet(false, true)) {
            genPool.submit(() -> {
                try {
                    unloadFarChunks(cameraChunkX, cameraChunkZ, renderRadius);
                    ensureChunksAround(cameraChunkX, cameraChunkZ, renderRadius);
                } finally {
                    genBusy.set(false);
                }
            });
        }
	}

	private final ExecutorService genPool = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "chunk-gen");
		t.setDaemon(true);
		return t;
	});
	private final AtomicBoolean genBusy = new AtomicBoolean(false);
}
