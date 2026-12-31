package net.openvoxel.engine.world;

import java.io.IOException;
import net.openvoxel.engine.world.block.Block;

public class Chunk {
    public static final int SIZE = 16;
    public static final int HEIGHT = 512;
    private final int chunkX, chunkZ;
    private static final int SECTION_COUNT = (HEIGHT + SIZE - 1) / SIZE;
    private volatile byte[] skyLight;
    private volatile byte[] blockLight;
    private static final int LIGHT_ARRAY_SIZE = SIZE * HEIGHT * SIZE / 2;
    private final BlockSectionStorage[] sections = new BlockSectionStorage[SECTION_COUNT];
    private volatile boolean dirty = false;
	private volatile boolean filled = false;
	private volatile int lastBuiltLightInputs = Integer.MIN_VALUE;
	private final java.util.Map<Integer, net.openvoxel.engine.world.blockentity.BlockEntity> blockEntities = new java.util.HashMap<>();
	private final java.util.concurrent.atomic.AtomicInteger blockVersion = new java.util.concurrent.atomic.AtomicInteger();
	private final java.util.concurrent.atomic.AtomicInteger lightVersion = new java.util.concurrent.atomic.AtomicInteger();
	
    public void markDirty() { dirty = true; }
    
    public static int packedLocalPos(int lx, int y, int lz) { return (y << 8) | (lz << 4) | lx; }

    public net.openvoxel.engine.world.blockentity.BlockEntity getBlockEntity(int lx, int y, int lz) {
        return blockEntities.get(packedLocalPos(lx, y, lz));
    }

    public void putBlockEntity(net.openvoxel.engine.world.blockentity.BlockEntity be) {
        be.setDirtyCallback(this::markDirty);
        blockEntities.put(packedLocalPos(be.x - (chunkX << 4), be.y, be.z - (chunkZ << 4)), be);
        markDirty();
    }

    public net.openvoxel.engine.world.blockentity.BlockEntity removeBlockEntity(int lx, int y, int lz) {
        net.openvoxel.engine.world.blockentity.BlockEntity be =
                blockEntities.remove(packedLocalPos(lx, y, lz));
        if (be != null) markDirty();
        return be;
    }

    public java.util.Map<Integer, net.openvoxel.engine.world.blockentity.BlockEntity> blockEntities() {
        return java.util.Collections.unmodifiableMap(blockEntities);
    }

    public boolean isFilled() { return filled; }
    public void markFilled() { filled = true; }

    
    public int blockVersion() { return blockVersion.get(); }
    public void bumpBlockVersion() { blockVersion.incrementAndGet(); }

    public int lightVersion() { return lightVersion.get(); }
    public void bumpLightVersion() { lightVersion.incrementAndGet(); }

    public int lastBuiltLightInputs() { return lastBuiltLightInputs; }
    public void setLastBuiltLightInputs(int v) { lastBuiltLightInputs = v; }

    public Chunk(int chunkX, int chunkZ) {
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
    }

    public boolean isDirty() { return dirty; }

    public void markClean() { dirty = false; }

    private static void checkBounds(int x, int y, int z) {
        if (x < 0 || x >= SIZE || z < 0 || z >= SIZE || y < 0 || y >= HEIGHT) {
            throw new IndexOutOfBoundsException("x,y,z out of range: " + x + "," + y + "," + z);
        }
    }

    private BlockSectionStorage secRead(int y) {
        return sections[y >>> 4];
    }

    private BlockSectionStorage secWrite(int y) {
        int si = y >>> 4;
        BlockSectionStorage s = sections[si];
        if (s == null) {
            synchronized (sections) {
                s = sections[si];
                if (s == null) {
                    s = new BlockSectionStorage();
                    sections[si] = s;
                }
            }
        }
        return s;
    }

    public AbstractBlock getBlock(int x, int y, int z) {
        checkBounds(x, y, z);
        BlockSectionStorage s = secRead(y);
        long state = (s != null) ? s.getId(x, y & 15, z) : 0L;
        return new AbstractBlock(state);
    }

    public void setBlock(int x, int y, int z, AbstractBlock block) {
        checkBounds(x, y, z);
        secWrite(y).setId(x, y & 15, z, block.getState());
        dirty = true;
        blockVersion.incrementAndGet();
        lightVersion.incrementAndGet();
    }

    public long getState(int x, int y, int z) {
        BlockSectionStorage s = secRead(y);
        return (s != null) ? s.getId(x, y & 15, z) : 0L;
    }

    public void setState(int x, int y, int z, long state) {
        secWrite(y).setId(x, y & 15, z, state);
        dirty = true;
        blockVersion.incrementAndGet();
        lightVersion.incrementAndGet();
    }

    private static final ThreadLocal<long[]> SETALL_BUF = ThreadLocal.withInitial(() -> new long[BlockSectionStorage.COUNT]);

    public void setAllStates(long[] states) {
        long[] secBuf = SETALL_BUF.get();
        for (int si = 0; si < SECTION_COUNT; si++) {
            int yBase = si * SIZE;

            boolean any = false;
            int w = 0;
            for (int yl = 0; yl < SIZE; yl++) {
                for (int z = 0; z < SIZE; z++) {
                    for (int x = 0; x < SIZE; x++) {
                        long v = states[(x * SIZE + z) * HEIGHT + yBase + yl];
                        secBuf[w++] = v;
                        if (v != 0L) any = true;
                    }
                }
            }
            BlockSectionStorage s = sections[si];
            if (s == null) {
                if (!any) continue;
                s = secWrite(yBase);
            }
            s.setAll(secBuf);
        }
        dirty = true;
        blockVersion.incrementAndGet();
        lightVersion.incrementAndGet();
    }

    /** Conservative test for the mesher: skip absent/all-air palette sections. */
    public boolean sectionMayContainBlocks(int y) {
        BlockSectionStorage s = sections[y >>> 4];
        return s != null && s.mayContainBlocks();
    }

    public boolean sectionPossibleEmission(int y) {
        BlockSectionStorage s = sections[y >>> 4];
        return s != null && s.possibleEmission();
    }

    private static int lightCellIdx(int x, int y, int z) {
        return (y * SIZE + z) * SIZE + x;
    }

    public byte getSkyLight(int x, int y, int z) {
        int c = lightCellIdx(x, y, z);
        int bi = c >> 1;
        byte[] a = skyLight;
        if (a == null) return 0;
        int b = a[bi] & 0xFF;
        return (byte) (((c & 1) == 0) ? (b >>> 4) : (b & 15));
    }

    public void setSkyLight(int x, int y, int z, int level) {
        int c = lightCellIdx(x, y, z);
        int v = Math.max(0, Math.min(15, level));
        int bi = c >> 1;
        byte[] a = skyLightLight();
        int b = a[bi] & 0xFF;
        a[bi] = (byte) (((c & 1) == 0) ? ((v << 4) | (b & 15)) : ((b & 0xF0) | v));
    }

    public byte getBlockLight(int x, int y, int z) {
        int c = lightCellIdx(x, y, z);
        int bi = c >> 1;
        byte[] a = blockLight;
        if (a == null) return 0;
        int b = a[bi] & 0xFF;
        return (byte) (((c & 1) == 0) ? (b >>> 4) : (b & 15));
    }

    public void setBlockLight(int x, int y, int z, int level) {
        int c = lightCellIdx(x, y, z);
        int v = Math.max(0, Math.min(15, level));
        int bi = c >> 1;
        byte[] a = blockLightLight();
        int b = a[bi] & 0xFF;
        a[bi] = (byte) (((c & 1) == 0) ? ((v << 4) | (b & 15)) : ((b & 0xF0) | v));
    }

    private byte[] skyLightLight() {
        byte[] a = skyLight;
        if (a == null) {
            synchronized (this) {
                if (skyLight == null) skyLight = new byte[LIGHT_ARRAY_SIZE];
                a = skyLight;
            }
        }
        return a;
    }

    private byte[] blockLightLight() {
        byte[] a = blockLight;
        if (a == null) {
            synchronized (this) {
                if (blockLight == null) blockLight = new byte[LIGHT_ARRAY_SIZE];
                a = blockLight;
            }
        }
        return a;
    }

    public void publishBlockLight(byte[] working) {
        synchronized (this) {
            boolean any = false;
            for (int i = 0; i < working.length; i++) {
                if (working[i] != 0) { any = true; break; }
            }
            if (!any && blockLight == null) return;
            boolean changed = false;
            byte[] a = blockLightLight();
            for (int i = 0; i < a.length; i++) {
                int hi = working[i * 2] & 15;
                int lo = working[i * 2 + 1] & 15;
                byte packed = (byte) ((hi << 4) | lo);
                if (a[i] != packed) {
                    a[i] = packed;
                    changed = true;
                }
            }
            if (changed) bumpLightVersion();
        }
    }

    public void publishSkylight(byte[] working) {
        synchronized (this) {
            boolean any = false;
            for (int i = 0; i < working.length; i++) {
                if (working[i] != 0) { any = true; break; }
            }
            if (!any && skyLight == null) return;
            boolean changed = false;
            byte[] a = skyLightLight();
            for (int i = 0; i < a.length; i++) {
                int hi = working[i * 2] & 15;
                int lo = working[i * 2 + 1] & 15;
                byte packed = (byte) ((hi << 4) | lo);
                if (a[i] != packed) {
                    a[i] = packed;
                    changed = true;
                }
            }
            if (changed) skylightVersion++;
            if (changed) bumpLightVersion();
        }
    }

    private volatile int skylightVersion = 0;
    public int skylightVersion() { return skylightVersion; }
    public void bumpSkylightVersion() { skylightVersion++; }

    public void clearLight() {
        skyLight = null;
        blockLight = null;
        skylightVersion++;
        bumpLightVersion();
    }

    public int getChunkX() { return chunkX; }
    public int getChunkZ() { return chunkZ; }

    private static byte[] AIR_SECTION_BYTES;
    private static synchronized byte[] airSectionBytes() {
        if (AIR_SECTION_BYTES == null) {
            AIR_SECTION_BYTES = new BlockSectionStorage().serialize();
        }
        return AIR_SECTION_BYTES;
    }

    static final int FORMAT_VER = 1;

    public void write(java.io.DataOutput out) throws java.io.IOException {
        // Version stamp packed with the section count in one i32: high u16
        // = format version, low u16 = SECTION_COUNT. A legacy blob starts
        // with a bare i32 SECTION_COUNT (= 0x00000010), whose high u16 reads
        // as 0; that is the v0 signature. No peeking needed on read.
        out.writeInt((FORMAT_VER << 16) | SECTION_COUNT);
        for (int i = 0; i < SECTION_COUNT; i++) {
            byte[] secBytes = (sections[i] != null) ? sections[i].serialize() : airSectionBytes();
            out.writeInt(secBytes.length);
            out.write(secBytes);
        }
        // Block entities trail the sections; readers treat EOF here as
        // "saved by an older build, no entities" (see read below).
        out.writeInt(blockEntities.size());
        for (java.util.Map.Entry<Integer, net.openvoxel.engine.world.blockentity.BlockEntity> e
                : blockEntities.entrySet()) {
            out.writeInt(e.getKey());
            e.getValue().save().write(out);
        }
    }

    public void read(java.io.DataInput in) throws java.io.IOException {
        int head = in.readInt();
        int ver = head >>> 16;
        int count = head & 0xFFFF;
        if (ver > FORMAT_VER) {
            throw new IOException("Chunk format version " + ver + " is newer than this build ("
                    + FORMAT_VER + "); update the game");
        }
        if (count != SECTION_COUNT) {
            throw new IOException("Mismatched section count: " + count + " (expected " + SECTION_COUNT + ")");
        }

        boolean needsUpgrade = (ver < FORMAT_VER);
        for (int i = 0; i < SECTION_COUNT; i++) {
            int len = in.readInt();
            byte[] secBytes = new byte[len];
            in.readFully(secBytes);
            if (BlockSectionStorage.peekVersion(secBytes) < BlockSectionStorage.SECTION_VERSION_CURRENT) {
                needsUpgrade = true;
            }
            sections[i] = BlockSectionStorage.deserialize(secBytes);
        }
        try {
            int n = in.readInt();
            if (n < 0 || n > SIZE * HEIGHT * SIZE) throw new IOException("block entity count out of range: " + n);
            for (int i = 0; i < n; i++) {
                int key = in.readInt();
                net.openvoxel.engine.nbt.NbtCompound saved = net.openvoxel.engine.nbt.NbtCompound.read(in);
                net.openvoxel.engine.world.blockentity.BlockEntityType type =
                        net.openvoxel.engine.world.blockentity.BlockEntityType.byId(saved.getInt("type", -1));
                if (type == null) continue;
                int lx = key & 15, lz = (key >> 4) & 15, y = key >> 8;
                net.openvoxel.engine.world.blockentity.BlockEntity be =
                        type.create((chunkX << 4) + lx, y, (chunkZ << 4) + lz);
                be.load(saved);
                putBlockEntity(be);
            }
        } catch (java.io.EOFException oldSave) {
            needsUpgrade = true;
        }
        if (needsUpgrade) markDirty();
    }
}