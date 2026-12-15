package net.openvoxel.engine.world;

import java.io.*;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import net.openvoxel.engine.rendering.Camera;
import net.openvoxel.engine.entity.Entity;
import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.saving.SaveManager;


public class World {
    private final ChunkMap chunks = new ChunkMap();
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
    public net.openvoxel.engine.entity.PlayerEntity findPlayer(String uuid, String username) {
        for (Entity e : entities.values()) {
            if (!(e instanceof net.openvoxel.engine.entity.PlayerEntity)) continue;
            net.openvoxel.engine.entity.PlayerEntity p = (net.openvoxel.engine.entity.PlayerEntity) e;
            if (uuid != null && !uuid.isEmpty() && uuid.equals(p.uuid)) return p;
            if ((uuid == null || uuid.isEmpty()) && username != null
                    && username.equalsIgnoreCase(p.username)) return p;
        }
        return null;
    }

    /** All live entities (for persistence). */
    public java.util.Collection<Entity> entities() { return entities.values(); }

    /** Precipitation form for a column, from the climate that drives the
     *  biome map: snowy biomes snow, dry (desert) columns stay clear,
     *  everything else rains. The weather CYCLE is server state; this only
     *  answers "if it's storming here, what falls". */
    public int precipitationAt(double x, double z) {
        double temp = terrain.temperature(x, z);
        double hum = terrain.humidity(x, z);
        Biome b = BiomeRegistry.select(temp, hum, terrain.height(x, z));
        if (b != null && b.name.startsWith("snowy"))
            return net.openvoxel.engine.net.Protocol.WEATHER_SNOW;
        if (hum <= 0.0)
            return net.openvoxel.engine.net.Protocol.WEATHER_CLEAR; // desert: dry storms
        return temp < -0.25
                ? net.openvoxel.engine.net.Protocol.WEATHER_SNOW
                : net.openvoxel.engine.net.Protocol.WEATHER_RAIN;
    }

    /** Writes entities.dat next to the chunk store. Called by save(); also
     *  fine to call standalone (cheap, player-quit flush). */
    public void saveEntities() {
        java.io.File f = saveManager.entitiesFile();
        f.getParentFile().mkdirs();
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(
                new java.io.FileOutputStream(f))) {
            out.writeInt(net.openvoxel.engine.entity.EntityIO.MAGIC);
            out.writeInt(net.openvoxel.engine.entity.EntityIO.VERSION);
            out.writeInt(entities.size());
            for (Entity e : entities.values()) {
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                net.openvoxel.engine.entity.EntityIO.write(new java.io.DataOutputStream(buf), e);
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
            if (in.readInt() != net.openvoxel.engine.entity.EntityIO.MAGIC) return;
            if (in.readInt() != net.openvoxel.engine.entity.EntityIO.VERSION) return;
            int count = in.readInt();
            int maxId = 0;
            for (int i = 0; i < count; i++) {
                int len = in.readInt();
                byte[] rec = new byte[len];
                in.readFully(rec);
                Entity e = net.openvoxel.engine.entity.EntityIO.read(new java.io.DataInputStream(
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
        final double dt = 1.0 / VoxelEngine.WORLD_TICK_RATE;
        for (Entity e : entities.values()) {
            e.tick();
            e.integrate(this, dt);
        }
    }

    /** True when the cell just under the entity's feet is solid - the landing
     *  rule {@link Entity#integrate} uses. */
    public boolean isSolidBelow(Entity e) {
        final int bx = (int) Math.floor(e.position.x);
        final int by = (int) Math.floor(e.position.y - 1e-3);
        final int bz = (int) Math.floor(e.position.z);
        return BlockType.fromId(BlockState.typeId(getState(bx, by, bz))).isSolid();
    }

    /** Buoyancy for one integration step, for an entity that floats. Finds the
     *  surface of the liquid in the entity's own column - the liquid it is IN
     *  (its feet cell) or ON (the cell just below, once it has settled on the
     *  top) - and hands that to {@link Entity#applyBuoyancy}. Does nothing when
     *  neither cell holds liquid, so a dry cave is never affected by water
     *  further up the column.
     *
     *  <p>Returns {@link Entity#FLOAT_NONE} when there was no liquid, else the
     *  entity's own float state. Public because the
     *  simulations that own their own integration (the server's drop pass, the
     *  client's drop renderer) have to ask the same question the world tick
     *  does. */
    public int applyBuoyancy(Entity e, double dt) {
        final int x = (int) Math.floor(e.position.x);
        final int z = (int) Math.floor(e.position.z);
        int feet = (int) Math.floor(e.position.y);
        if (feet < 0) feet = 0;
        if (feet >= Chunk.HEIGHT) return Entity.FLOAT_NONE;

        int surface = feet;
        if (!isLiquid(x, feet, z)) {
            if (feet == 0 || !isLiquid(x, feet - 1, z)) return Entity.FLOAT_NONE;
            surface = feet - 1;
        }
        while (surface + 1 < Chunk.HEIGHT && isLiquid(x, surface + 1, z)) surface++;
        return e.applyBuoyancy(surface + 1.0, dt);
    }

    private boolean isLiquid(int x, int y, int z) {
        return BlockType.fromId(BlockState.typeId(getState(x, y, z))).isLiquid();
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
    
    

    
    
    public ChunkMap getChunks() {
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
        for (Chunk chunk : chunks.snapshot()) {
            int cx = chunk.getChunkX();
            int cz = chunk.getChunkZ();
            boolean nearAny = false;
            for (long[] c : centers) {
                if (Math.abs(cx - c[0]) <= limit && Math.abs(cz - c[1]) <= limit) { nearAny = true; break; }
            }
            if (nearAny) continue;
            if (chunk.isDirty()) {
                try {
                    saveManager.saveChunk(chunk);
                } catch (IOException ex) {
                    // Do NOT unload on save failure: dropping the chunk here
                    // silently discards its unsaved edits. Keep it in memory
                    // (still dirty) so a later save/unload pass retries.
                    System.out.println("[world] save failed for chunk " + cx + "," + cz
                            + " on unload; keeping it loaded: " + ex);
                    continue;
                }
            }
            chunks.remove(ChunkKey.key(cx, cz));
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
        // Block-entity lifecycle follows the block: the old block's entity
        // (if any) dies with its block; placing a bound type spawns a fresh
        // one (a re-placed container starts empty, MC-style).
        chunk.removeBlockEntity(localX, y, localZ);
        net.openvoxel.engine.world.blockentity.BlockEntityType bet =
                net.openvoxel.engine.world.blockentity.BlockEntityType.forBlockId(
                        net.openvoxel.engine.world.block.BlockState.typeId(block.getState()));
        if (bet != null) chunk.putBlockEntity(bet.create(x, y, z));
    }

    /** The block entity at a world position, or null. */
    public net.openvoxel.engine.world.blockentity.BlockEntity getBlockEntity(int x, int y, int z) {
        if (y < 0 || y >= Chunk.HEIGHT) return null;
        Chunk chunk = getChunk(Math.floorDiv(x, Chunk.SIZE), Math.floorDiv(z, Chunk.SIZE));
        return chunk.getBlockEntity(Math.floorMod(x, Chunk.SIZE), y, Math.floorMod(z, Chunk.SIZE));
    }

    public Chunk getChunk(int x, int y, int z) {
        int cx = Math.floorDiv(x, Chunk.SIZE);
        int cz = Math.floorDiv(z, Chunk.SIZE);
        return getChunk(cx, cz);
    }

    public void save() {
    	for (Chunk c : chunks.snapshot()) {
    		if (c.isDirty()) {
    			try {
               	saveManager.saveChunk(c);
                   c.markClean();
               } catch (IOException e) {
                   // markClean was skipped, so the chunk stays dirty and the
                   // next save() retries it - log WHICH chunk is at risk.
                   System.out.println("[world] failed to save chunk "
                           + c.getChunkX() + "," + c.getChunkZ() + ":");
                   e.printStackTrace();
               }
   		}
           
       }
       // One sidecar rewrite for the whole bulk save instead of per chunk.
       saveManager.flushSidecar();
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

                // Column climate, derived ONCE: soil, surface and pool rules
                // all consult the same temperature/humidity fbm pair, which
                // previously re-ran three times per column.
                double temp = terrain.temperature(wx, wz);
                double hum = terrain.humidity(wx, wz);
                Biome biome = BiomeRegistry.select(temp, hum, h);

                // Bedrock floor
                chunk.setState(x, 0, z, BlockType.BEDROCK.getId());

                // Stone body up to the soil line
                final int soilDepth = 4;
                int bodyEnd = h - 1 - soilDepth;
                for (int y = 1; y <= bodyEnd; y++) {
                    chunk.setState(x, y, z, BlockType.STONE.getId());
                }

                // Soil band
                int soilId = biome.soil.getId();
                for (int y = Math.max(1, bodyEnd + 1); y <= h - 2; y++) {
                    chunk.setState(x, y, z, soilId);
                }

                // Surface block
                chunk.setState(x, h - 1, z, biome.surface.getId());

                // Water above the surface up to sea level (ocean/lake fill)
                if (h <= SEA_LEVEL) {
                    for (int y = h; y <= SEA_LEVEL; y++) {
                        chunk.setState(x, y, z, BlockType.WATER.getId());
                    }
                }

                // Surface lava pool: dig a shallow bowl, fill with lava.
                int pd = terrain.poolDepth(wx, wz, h, temp);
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

        // Pass 1.5: random-walk cave tunnels, carved after the terrain fill
        // so passages cut through everything below the surface. Chambers
        // (carved per-cell above) are the rooms; these are the corridors.
        terrain.carveTunnels(chunk, cx, cz, heights);

        // Pass 1.6: ore veins in the stone body. After tunnel carving so
        // veins only ever replace real stone (cave air is left alone).
        terrain.placeOres(chunk, cx, cz);

        // Pass 2: structures. JSON-defined features embedded in the jar
        // (dev override: a structures/ dir next to the launch dir). Spawn
        // rolls are column-deterministic, so structures may span chunk
        // borders: every chunk asks about anchor columns up to maxRadius
        // away and pastes only the blocks that land inside it. There is no
        // legacy fallback - no structure definitions means no structures.
        StructureRegistry structures = StructureRegistry.get();
        if (!structures.isEmpty()) {
            final int R = structures.maxRadius();
            for (int ax = -R; ax < size + R; ax++) {
                for (int az = -R; az < size + R; az++) {
                    StructureRegistry.Spawn spawn =
                            structures.roll(seed, terrain, cx * size + ax, cz * size + az);
                    if (spawn != null) spawn.paste(chunk, ax, az);
                }
            }
        }

        return chunk;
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

	/** Shuts down the chunk-gen pool. VoxelEngine.exitWorld() calls this:
	 *  without it every world join/exit leaked the daemon thread (and any
	 *  queued task pinning this World). shutdownNow is safe here: the genBusy
	 *  CAS means at most one task is ever in flight, it never checks the
	 *  interrupt flag, and its RandomAccessFile I/O is not interruptible -
	 *  an in-flight save/generation just runs to completion, then the thread
	 *  exits. */
	public void close() {
		genPool.shutdownNow();
		// SaveManager keeps persistent world.dat handles open for its
		// lifetime (one read, one write — see its class docs); release
		// them here so long-lived processes don't leak fds per world.
		if (saveManager != null) saveManager.close();
	}
}
