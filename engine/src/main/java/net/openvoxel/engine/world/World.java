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
import net.openvoxel.engine.world.block.LiquidProperties;
import net.openvoxel.engine.world.saving.SaveManager;
import org.joml.Vector3d;


public class World {
    private final ChunkMap chunks = new ChunkMap();
    private SaveManager saveManager;
    private final Map<Integer, Entity> entities = new java.util.concurrent.ConcurrentHashMap<>();
	private final java.util.concurrent.ConcurrentHashMap<Integer, int[][]> offsetOrderCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger nextEntityId = new java.util.concurrent.atomic.AtomicInteger(1);
	private final long seed;
    private final TerrainGenerator terrain;
	private static final int SEA_LEVEL = TerrainGenerator.SEA_LEVEL;
	private final AtomicBoolean genBusy = new AtomicBoolean(false);

    public World(long seed) {
        this.seed = seed;
        this.terrain = new TerrainGenerator(seed);
        saveManager = new SaveManager();
    }

    public World(long seed, java.io.File saveDir) {
        this.seed = seed;
        this.terrain = new TerrainGenerator(seed);
        saveManager = new SaveManager(saveDir);
    }

    public void addEntity(Entity e) {
        if (e.entityId == 0) e.entityId = nextEntityId.getAndIncrement();
        entities.put(e.entityId, e);
    }

    public void removeEntity(int entityId) { entities.remove(entityId); }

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

    public java.util.Collection<Entity> entities() { return entities.values(); }

    public int precipitationAt(double x, double z) {
        double temp = terrain.temperature(x, z);
        double hum = terrain.humidity(x, z);
        Biome b = BiomeRegistry.select(temp, hum, terrain.height(x, z));
        if (b != null && b.name.startsWith("snowy"))
            return net.openvoxel.engine.net.Protocol.WEATHER_SNOW;
        if (hum <= 0.0)
            return net.openvoxel.engine.net.Protocol.WEATHER_CLEAR;
        return temp < -0.25
                ? net.openvoxel.engine.net.Protocol.WEATHER_SNOW
                : net.openvoxel.engine.net.Protocol.WEATHER_RAIN;
    }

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

    public void tickEntities() {
        final double dt = 1.0 / VoxelEngine.WORLD_TICK_RATE;
        for (Entity e : entities.values()) {
            e.tick();
            if (e.autoIntegrate) e.integrate(this, dt);
        }
    }

    public boolean isSolidBelow(Entity e) {
        final int bx = (int) Math.floor(e.position.x);
        final int by = (int) Math.floor(e.position.y - 1e-3);
        final int bz = (int) Math.floor(e.position.z);
        return BlockType.fromId(BlockState.typeId(getState(bx, by, bz))).isSolid();
    }

    public int applyBuoyancy(Entity e, double dt) {
        final int x = (int) Math.floor(e.position.x);
        final int z = (int) Math.floor(e.position.z);
        int feet = (int) Math.floor(e.position.y);
        if (feet < 0) feet = 0;
        if (feet >= Chunk.HEIGHT) return Entity.FLOAT_NONE;

        int cellY = feet;
        if (!isLiquid(x, feet, z)) {
            if (feet == 0 || !isLiquid(x, feet - 1, z)) return Entity.FLOAT_NONE;
            cellY = feet - 1;
        }
        Vector3d flow = new Vector3d();
        liquidFlow(e, flow);
        if (BlockState.waterFalling(getState(x, cellY, z))) {
            e.applyLiquidFlow(flow.x, flow.y, flow.z, dt);
            return Entity.FLOAT_NONE;
        }

        return e.applyBuoyancy(liquidSurfaceY(e.position.x, e.position.y, e.position.z),
                dt, flow.x, flow.y, flow.z);
    }

    public double liquidSurfaceY(double px, double py, double pz) {
        final int x = (int) Math.floor(px);
        final int z = (int) Math.floor(pz);
        int feet = (int) Math.floor(py);
        if (feet < 0) feet = 0;
        if (feet >= Chunk.HEIGHT) return Double.NaN;
        int cellY = feet;
        if (!isLiquid(x, feet, z)) {
            if (feet == 0 || !isLiquid(x, feet - 1, z)) return Double.NaN;
            cellY = feet - 1;
        }
        int surface = cellY;
        while (surface + 1 < Chunk.HEIGHT && isLiquid(x, surface + 1, z)
                && !BlockState.waterFalling(getState(x, surface + 1, z))) surface++;
        return surface + BlockState.liquidSurfaceHeight(getState(x, surface, z));
    }

    private static final int[][] FLOW_DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    public boolean liquidFlow(Entity e, Vector3d out) {
        return liquidFlowAt(e.position.x, e.position.y, e.position.z, out);
    }

    public boolean liquidFlowAt(double px, double py, double pz, Vector3d out) {
        final int x = (int) Math.floor(px);
        final int z = (int) Math.floor(pz);
        int feet = (int) Math.floor(py);
        if (feet < 0 || feet >= Chunk.HEIGHT) return false;
        int cellY = feet;
        if (!isLiquid(x, feet, z)) {
            if (feet == 0 || !isLiquid(x, feet - 1, z)) return false;
            cellY = feet - 1;
        }
        long state = getState(x, cellY, z);
        BlockType self = BlockType.fromId(BlockState.typeId(state));
        final float speed = LiquidProperties.of(self.getId()).flowSpeed;
        final boolean falling = BlockState.waterFalling(state);
        final float own = BlockState.liquidSurfaceHeight(state);

        double fx = 0, fz = 0;
		
        if (!falling || isSolidCell(x, cellY - 1, z)) {
            for (int[] d : FLOW_DIRS) {
                long ns = getState(x + d[0], cellY, z + d[1]);
                BlockType nt = BlockType.fromId(BlockState.typeId(ns));
                if (nt == self) {
                    float diff = own - BlockState.liquidSurfaceHeight(ns);
                    fx += d[0] * diff;
                    fz += d[1] * diff;
                } else if (!nt.isSolid() && !nt.isLiquid()) {
                    fx += d[0] * own;
                    fz += d[1] * own;
                }
            }
        }
        double len = Math.sqrt(fx * fx + fz * fz);
        if (len > 1e-6) {
            fx = fx / len * speed;
            fz = fz / len * speed;
        } else {
            fx = 0;
            fz = 0;
        }

        double fy = 0;
        if (falling) {
            fy = -speed;
        } else if (cellY > 0 && !isSolidCell(x, cellY - 1, z)
                && !isLiquid(x, cellY - 1, z)) {
            fy = -speed;
        }

        out.set(fx, fy, fz);
        return true;
    }

    public boolean isSolidAt(double x, double y, double z) {
        return isSolidCell((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
    }

    private boolean isSolidCell(int x, int y, int z) {
        if (y < 0) return true;
        return BlockType.fromId(BlockState.typeId(getState(x, y, z))).isSolid();
    }

    private boolean isLiquid(int x, int y, int z) {
        return BlockType.fromId(BlockState.typeId(getState(x, y, z))).isLiquid();
    }

    public long getSeed() { return seed; }

    public ChunkMap getChunks() { return chunks; }

    public Chunk getChunk(int cx, int cz) {
        final long key = getChunkKey(cx, cz);
        Chunk c = chunks.get(key);
        if (c != null) return c;
		
        Chunk loaded = saveManager.loadChunk(cx, cz);

        if (loaded == null) loaded = generateChunk(cx, cz);
		
        Chunk winner = chunks.putIfAbsent(key, loaded);
        return (winner != null) ? winner : loaded;
    }

    public Chunk getChunkIfLoaded(int cx, int cz) {
        return chunks.get(getChunkKey(cx, cz));
    }
    
    public void ensureChunksAround(int centerCx, int centerCz, int radius) {
        for (int[] o : distanceOrderedOffsets(radius)) {
            getChunk(centerCx + o[0], centerCz + o[1]);
        }
    }

    private int[][] distanceOrderedOffsets(int radius) {
        int[][] cached = offsetOrderCache.get(radius);
        if (cached != null) return cached;
        int side = 2 * radius + 1;
        int[][] list = new int[side * side][];
        int i = 0;
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                list[i++] = new int[]{dx, dz};
            }
        }
        java.util.Arrays.sort(list, (a, b) -> Integer.compare(
                a[0] * a[0] + a[1] * a[1],
                b[0] * b[0] + b[1] * b[1]));
        offsetOrderCache.put(radius, list);
        return list;
    }

    public void unloadFarChunks(int playerChunkX, int playerChunkZ, int renderRadius) {
        unloadChunksBeyondAll(java.util.Collections.singletonList(
                new long[]{playerChunkX, playerChunkZ}), renderRadius);
    }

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
                    System.out.println("[world] save failed for chunk " + cx + "," + cz + " on unload; keeping it loaded: " + ex);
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

        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        int localX = x & 15;
        int localZ = z & 15;
        Chunk chunk = getChunk(chunkX, chunkZ);
        return chunk.getBlock(localX, y, localZ);
    }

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
        chunk.removeBlockEntity(localX, y, localZ);
        net.openvoxel.engine.world.blockentity.BlockEntityType bet =
                net.openvoxel.engine.world.blockentity.BlockEntityType.forBlockId(
                        net.openvoxel.engine.world.block.BlockState.typeId(block.getState()));
        if (bet != null) chunk.putBlockEntity(bet.create(x, y, z));
    }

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
                   System.out.println("[world] failed to save chunk "
                           + c.getChunkX() + "," + c.getChunkZ() + ":");
                   e.printStackTrace();
               }
   		}
           
       }
       saveManager.flushSidecar();
    	saveEntities();
    }

    private long getChunkKey(int x, int z) {
        return ChunkKey.key(x, z);
    }

    private Chunk generateChunk(int cx, int cz) {
        Chunk chunk = new Chunk(cx, cz);
        final int size = Chunk.SIZE;

        final int[] heights = new int[size * size];
        chunk.markFilled();
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
				final int soilDepth = 4;
                final int wx = cx * size + x;
                final int wz = cz * size + z;
                int h = terrain.height(wx, wz);
                heights[x * size + z] = h;
                double temp = terrain.temperature(wx, wz);
                double hum = terrain.humidity(wx, wz);
                Biome biome = BiomeRegistry.select(temp, hum, h);

                chunk.setState(x, 0, z, BlockType.BEDROCK.getId());

                int bodyEnd = h - 1 - soilDepth;
                for (int y = 1; y <= bodyEnd; y++) {
                    chunk.setState(x, y, z, BlockType.STONE.getId());
                }

                int soilId = biome.soil.getId();
                for (int y = Math.max(1, bodyEnd + 1); y <= h - 2; y++) {
                    chunk.setState(x, y, z, soilId);
                }

                chunk.setState(x, h - 1, z, biome.surface.getId());

                if (h <= SEA_LEVEL) {
                    for (int y = h; y <= SEA_LEVEL; y++) {
                        chunk.setState(x, y, z, BlockType.WATER.getId());
                    }
                }

                int pd = terrain.poolDepth(wx, wz, h, temp);
                if (pd > 0) {
                    for (int y = h - pd; y < h; y++) {
                        chunk.setState(x, y, z, BlockType.LAVA.getId());
                    }
                }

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

        terrain.carveTunnels(chunk, cx, cz, heights);
        terrain.placeOres(chunk, cx, cz);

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
	
	public void close() {
		genPool.shutdownNow();
		if (saveManager != null) saveManager.close();
	}
}
