package net.openvoxel.engine.light;

import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.Block;

public final class LightEngine {
    public static final int MAX_LIGHT = 15;
    private static final int LIGHT_CELLS = Chunk.SIZE * Chunk.HEIGHT * Chunk.SIZE;
    private static final ThreadLocal<byte[]> WORKING = ThreadLocal.withInitial(() -> new byte[LIGHT_CELLS]);
    private static final ThreadLocal<byte[]> BLOCK_WORKING = ThreadLocal.withInitial(() -> new byte[LIGHT_CELLS]);

    private static int idx(int x, int y, int z) {
        return (y * Chunk.SIZE + z) * Chunk.SIZE + x;
    }

    private static int pack(int x, int y, int z) { return (y << 8) | (z << 4) | x; }

    private static final ThreadLocal<IntStack> STACK =
            ThreadLocal.withInitial(IntStack::new);

    private static final class IntStack {
        int[] data = new int[4096];
        int top = 0;
        void push(int v) {
            if (top == data.length) data = java.util.Arrays.copyOf(data, data.length * 2);
            data[top++] = v;
        }
        boolean isEmpty() { return top == 0; }
    }

    public void rebuildSkylightForChunk(World world, int cx, int cz, Chunk chunk) {
        if (chunk == null) return;
        doRebuildSkylight(world, cx, cz, chunk);
    }

    private void doRebuildSkylight(World world, int cx, int cz, Chunk chunk) {

        byte[] data = WORKING.get();
        java.util.Arrays.fill(data, (byte) 0);

        IntStack queue = STACK.get(); queue.top = 0;
        int head = 0;
        int top=Chunk.HEIGHT;
        while(top>0&&!chunk.sectionMayContainBlocks(top-16))top-=16;
        // The empty sky above the highest occupied slab is exactly level 15.
        java.util.Arrays.fill(data,top*256,data.length,(byte)MAX_LIGHT);
        for (int lx = 0; lx < Chunk.SIZE; lx++) {
            for (int lz = 0; lz < Chunk.SIZE; lz++) {
                int level = MAX_LIGHT;
                for (int y = top - 1; y >= 0; y--) {
                    Block t = BlockRegistry.byId(BlockState.typeId(chunk.getState(lx, y, lz)));
                    int opacity = t.lightOpacity();
                    if (opacity >= MAX_LIGHT) break;
                    level = Math.max(0, level - opacity);
                    if (level <= 0) break;
                    data[idx(lx, y, lz)] = (byte) level;
                }
            }
        }

        seedFromNeighbors(world, cx, cz, chunk, data, queue);

        seedFrontier(world, cx, cz, chunk, data, queue);

        java.util.Set<Long> touchedNeighbors = new java.util.HashSet<>(4);
        while (head < queue.top) {
            int cell = queue.data[head++];
            int x = cell & 15, z = (cell >> 4) & 15, y = cell >> 8;
            int here = data[idx(x, y, z)] & 0xFF;
            if (here <= 1) continue;
            int nextLevel = here - 1;
            propagate(world, cx, cz, chunk, x + 1, y, z, nextLevel, data, queue, touchedNeighbors, true);
            propagate(world, cx, cz, chunk, x - 1, y, z, nextLevel, data, queue, touchedNeighbors, true);
            propagate(world, cx, cz, chunk, x, y + 1, z, nextLevel, data, queue, touchedNeighbors, true);
            propagate(world, cx, cz, chunk, x, y - 1, z, nextLevel, data, queue, touchedNeighbors, true);
            propagate(world, cx, cz, chunk, x, y, z + 1, nextLevel, data, queue, touchedNeighbors, true);
            propagate(world, cx, cz, chunk, x, y, z - 1, nextLevel, data, queue, touchedNeighbors, true);
        }

        chunk.publishSkylight(data);
        rebuildBlockLight(world, cx, cz, chunk);

        for (long k : touchedNeighbors) {
            Chunk nb = world.getChunkIfLoaded((int) (k >> 32), (int) (k & 0xffffffffL));
            if (nb != null) nb.bumpSkylightVersion();
        }
    }

    private void rebuildBlockLight(World world, int cx, int cz, Chunk chunk) {
        byte[] data = BLOCK_WORKING.get();
        java.util.Arrays.fill(data, (byte) 0);

        IntStack queue = STACK.get(); queue.top = 0;
        int head = 0;

        for (int sy = 0; sy < Chunk.HEIGHT; sy += Chunk.SIZE) {
            if (!chunk.sectionPossibleEmission(sy)) continue;
            for (int y = sy; y < sy + Chunk.SIZE; y++) {
                for (int z = 0; z < Chunk.SIZE; z++) {
                    for (int x = 0; x < Chunk.SIZE; x++) {
                        Block t = BlockRegistry.byId(BlockState.typeId(chunk.getState(x, y, z)));
                        int emission = t.lightEmission();
                        if (emission <= 0) continue;
                        data[idx(x, y, z)] = (byte) emission;
                        queue.push(pack(x, y, z));
                    }
                }
            }
        }

        seedFromNeighbors(world, cx, cz, chunk, data, queue, false);

        java.util.Set<Long> touched = new java.util.HashSet<>(4);
        while (head < queue.top) {
            int cell = queue.data[head++];
            int x = cell & 15, z = (cell >> 4) & 15, y = cell >> 8;
            int here = data[idx(x, y, z)] & 0xFF;
            if (here <= 1) continue;
            int nextLevel = here - 1;
            propagate(world, cx, cz, chunk, x + 1, y, z, nextLevel, data, queue, touched, false);
            propagate(world, cx, cz, chunk, x - 1, y, z, nextLevel, data, queue, touched, false);
            propagate(world, cx, cz, chunk, x, y + 1, z, nextLevel, data, queue, touched, false);
            propagate(world, cx, cz, chunk, x, y - 1, z, nextLevel, data, queue, touched, false);
            propagate(world, cx, cz, chunk, x, y, z + 1, nextLevel, data, queue, touched, false);
            propagate(world, cx, cz, chunk, x, y, z - 1, nextLevel, data, queue, touched, false);
        }

        chunk.publishBlockLight(data);

        for (long k : touched) {
            Chunk nb = world.getChunkIfLoaded((int) (k >> 32), (int) (k & 0xffffffffL));
            if (nb != null) nb.bumpSkylightVersion();
        }
    }

    private void propagate(World world, int cx, int cz, Chunk chunk, int lx, int y, int lz,
                           int newLevel, byte[] data, IntStack stack, java.util.Set<Long> touched,
                           boolean sky) {
        if (y < 0 || y >= Chunk.HEIGHT) return;
        if (lx < 0 || lx >= Chunk.SIZE || lz < 0 || lz >= Chunk.SIZE) {
            int ncx = cx + (lx < 0 ? -1 : (lx >= Chunk.SIZE ? 1 : 0));
            int ncz = cz + (lz < 0 ? -1 : (lz >= Chunk.SIZE ? 1 : 0));
            Chunk nb = world.getChunkIfLoaded(ncx, ncz);
            if (nb == null) return;
            int nlx = lx & 15;
            int nlz = lz & 15;

            synchronized (nb) {
                int old = sky ? (nb.getSkyLight(nlx, y, nlz) & 0xFF)
                              : (nb.getBlockLight(nlx, y, nlz) & 0xFF);
                if (newLevel - 1 <= old) return;
                Block t = BlockRegistry.byId(BlockState.typeId(nb.getState(nlx, y, nlz)));
                int opacity = t.lightOpacity();
                if (opacity >= MAX_LIGHT) return;
                int level = newLevel - 1 - opacity;
                if (level <= 0 || level <= old) return;
                if (sky) nb.setSkyLight(nlx, y, nlz, level);
                else nb.setBlockLight(nlx, y, nlz, level);
                touched.add(net.openvoxel.engine.world.ChunkKey.key(ncx, ncz));
            }
            return;
        }
        int index = idx(lx, y, lz);
        int old = data[index] & 0xFF;
        if (newLevel <= old) return;
        Block t = BlockRegistry.byId(BlockState.typeId(chunk.getState(lx, y, lz)));
        int opacity = t.lightOpacity();
        if (opacity >= MAX_LIGHT) return;
        newLevel -= opacity;
        if (newLevel <= 0 || newLevel <= old) return;
        data[index] = (byte) newLevel;
        stack.push(pack(lx, y, lz));
    }

    private void seedFrontier(World world, int cx, int cz, Chunk chunk, byte[] data, IntStack queue) {
        // Four lookups instead of one lookup for every boundary cell.
        Chunk west=world.getChunkIfLoaded(cx-1,cz),east=world.getChunkIfLoaded(cx+1,cz);
        Chunk north=world.getChunkIfLoaded(cx,cz-1),south=world.getChunkIfLoaded(cx,cz+1);
        for (int y = 0; y < Chunk.HEIGHT; y++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int x = 0; x < Chunk.SIZE; x++) {
                    int here = data[idx(x, y, z)] & 0xFF;
                    if (here <= 1) continue;
                    int min = here - 1;
                    if (x > 0 && (data[idx(x - 1, y, z)] & 0xFF) < min
                            || x < 15 && (data[idx(x + 1, y, z)] & 0xFF) < min
                            || z > 0 && (data[idx(x, y, z - 1)] & 0xFF) < min
                            || z < 15 && (data[idx(x, y, z + 1)] & 0xFF) < min
                            || y > 0 && (data[idx(x, y - 1, z)] & 0xFF) < min
                            || y < Chunk.HEIGHT - 1 && (data[idx(x, y + 1, z)] & 0xFF) < min) {
                        queue.push(pack(x, y, z));
                        continue;
                    }
                    if (x == 0) {
                        Chunk nb = west;
                        if (nb != null && (nb.getSkyLight(15, y, z) & 0xFF) < min) queue.push(pack(x, y, z));
                    } else if (x == 15) {
                        Chunk nb = east;
                        if (nb != null && (nb.getSkyLight(0, y, z) & 0xFF) < min) queue.push(pack(x, y, z));
                    }
                    if (z == 0) {
                        Chunk nb = north;
                        if (nb != null && (nb.getSkyLight(x, y, 15) & 0xFF) < min) queue.push(pack(x, y, z));
                    } else if (z == 15) {
                        Chunk nb = south;
                        if (nb != null && (nb.getSkyLight(x, y, 0) & 0xFF) < min) queue.push(pack(x, y, z));
                    }
                }
            }
        }
    }

    private void seedFromNeighbors(World world, int cx, int cz, Chunk chunk, byte[] data, IntStack queue) {
        seedFromNeighbors(world, cx, cz, chunk, data, queue, true);
    }

    private void seedFromNeighbors(World world, int cx, int cz, Chunk chunk, byte[] data, IntStack queue,
                                   boolean sky) {
        int[][] NB = {{0,-1},{0,1},{-1,0},{1,0}};
        for (int i = 0; i < 4; i++) {
            Chunk nb = world.getChunkIfLoaded(cx + NB[i][0], cz + NB[i][1]);
            if (nb == null) continue;
            for (int y = 0; y < Chunk.HEIGHT; y++) {
                for (int j = 0; j < Chunk.SIZE; j++) {
                    int lx, lz, nlx, nlz;
                    if (NB[i][1] != 0) {
                        lx = j; lz = (NB[i][1] < 0) ? 0 : Chunk.SIZE - 1;
                        nlx = j; nlz = (NB[i][1] < 0) ? Chunk.SIZE - 1 : 0;
                    } else {
                        lz = j; lx = (NB[i][0] < 0) ? 0 : Chunk.SIZE - 1;
                        nlz = j; nlx = (NB[i][0] < 0) ? Chunk.SIZE - 1 : 0;
                    }
                    int nLevel = sky ? (nb.getSkyLight(nlx, y, nlz) & 0xFF)
                                     : (nb.getBlockLight(nlx, y, nlz) & 0xFF);
                    if (nLevel <= 1) continue;
                    int index = idx(lx, y, lz);
                    if (nLevel - 1 <= (data[index] & 0xFF)) continue;
                    Block t = BlockRegistry.byId(BlockState.typeId(chunk.getState(lx, y, lz)));
                    int opacity = t.lightOpacity();
                    if (opacity >= MAX_LIGHT) continue;
                    int level = nLevel - 1 - opacity;
                    if (level <= 0) continue;
                    if (level > (data[index] & 0xFF)) {
                        data[index] = (byte) level;
                        queue.push(pack(lx, y, lz));
                    }
                }
            }
        }
    }

    public int getSkyLight(World world, int gx, int gy, int gz) {
        if (gy < 0 || gy >= Chunk.HEIGHT) return 0;
        Chunk chunk = world.getChunkIfLoaded(gx >> 4, gz >> 4);
        if (chunk == null) return 0;
        return chunk.getSkyLight(gx & 15, gy, gz & 15) & 0xFF;
    }

    public float sampleSkyLight01(World world, int gx, int gy, int gz, float dayFactor01) {
        int level = getSkyLight(world, gx, gy, gz);
        if (level <= 0) return 0.0f;
        float base = (level / (float) MAX_LIGHT);
        return base * (0.2f + 0.8f * dayFactor01);
    }

    public float sampleBlockLight01(World world, int gx, int gy, int gz) {
        if (gy < 0 || gy >= Chunk.HEIGHT) return 0.0f;
        Chunk chunk = world.getChunkIfLoaded(gx >> 4, gz >> 4);
        if (chunk == null) return 0.0f;
        int level = chunk.getBlockLight(gx & 15, gy, gz & 15) & 0xFF;
        if (level <= 0) return 0.0f;
        return level / (float) MAX_LIGHT;
    }

    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};

    private static int blockLightAt(World world, int x, int y, int z) {
        if (y < 0 || y >= Chunk.HEIGHT) return 0;
        Chunk c = world.getChunkIfLoaded(x >> 4, z >> 4);
        if (c == null) return 0;
        return c.getBlockLight(x & 15, y, z & 15) & 0xFF;
    }

    private static void setBlockLightAt(World world, int x, int y, int z, int level) {
        if (y < 0 || y >= Chunk.HEIGHT) return;
        Chunk c = world.getChunkIfLoaded(x >> 4, z >> 4);
        if (c == null) return;
        c.setBlockLight(x & 15, y, z & 15, level);
        c.bumpSkylightVersion();
        c.bumpLightVersion();
    }

    private static Block blockTypeAt(World world, int x, int y, int z) {
        return BlockRegistry.byId(BlockState.typeId(world.getState(x, y, z)));
    }

    private void propagateBlockLight(World world, int sx, int sy, int sz) {
        java.util.ArrayDeque<int[]> q = new java.util.ArrayDeque<>();
        q.add(new int[]{sx, sy, sz});
        while (!q.isEmpty()) {
            int[] p = q.poll();
            int here = blockLightAt(world, p[0], p[1], p[2]);
            if (here <= 1) continue;
            int next = here - 1;
            for (int i = 0; i < 6; i++) {
                int nx = p[0] + DX[i], ny = p[1] + DY[i], nz = p[2] + DZ[i];
                if (ny < 0 || ny >= Chunk.HEIGHT) continue;
                Block nt = blockTypeAt(world, nx, ny, nz);
                int opacity = nt != null ? nt.lightOpacity() : 0;
                if (opacity >= MAX_LIGHT) continue;
                int level = next - opacity;
                if (level <= 0) continue;
                if (level <= blockLightAt(world, nx, ny, nz)) continue;
                setBlockLightAt(world, nx, ny, nz, level);
                q.add(new int[]{nx, ny, nz});
            }
        }
    }

    public void onBlockChanged(World world, int x, int y, int z,
                               Block oldType, Block newType) {
        if (y < 0 || y >= Chunk.HEIGHT) return;
        int oldEmission = oldType != null ? oldType.lightEmission() : 0;
        int newEmission = newType != null ? newType.lightEmission() : 0;
        int oldOpacity = oldType != null ? oldType.lightOpacity() : 0;
        int newOpacity = newType != null ? newType.lightOpacity() : 0;
        if (oldEmission == newEmission && oldOpacity == newOpacity) return;

        java.util.ArrayDeque<int[]> remove = new java.util.ArrayDeque<>();
        java.util.ArrayList<int[]> reprop = new java.util.ArrayList<>();

        if (oldEmission > 0 || newOpacity > oldOpacity) {
            int cur = blockLightAt(world, x, y, z);
            if (cur > 0) {
                setBlockLightAt(world, x, y, z, 0);
                remove.add(new int[]{x, y, z, cur});
            }
        }
        while (!remove.isEmpty()) {
            int[] e = remove.poll();
            for (int i = 0; i < 6; i++) {
                int nx = e[0] + DX[i], ny = e[1] + DY[i], nz = e[2] + DZ[i];
                if (ny < 0 || ny >= Chunk.HEIGHT) continue;
                int nl = blockLightAt(world, nx, ny, nz);
                if (nl == 0) continue;
                if (nl < e[3]) {
                    setBlockLightAt(world, nx, ny, nz, 0);
                    Block nt = blockTypeAt(world, nx, ny, nz);
                    if (nt != null && nt.lightEmission() > 0) {
                        reprop.add(new int[]{nx, ny, nz});
                    } else {
                        remove.add(new int[]{nx, ny, nz, nl});
                    }
                } else {
                    reprop.add(new int[]{nx, ny, nz});
                }
            }
        }
        if (newOpacity < oldOpacity) {
            for (int i = 0; i < 6; i++) {
                int nx = x + DX[i], ny = y + DY[i], nz = z + DZ[i];
                if (ny < 0 || ny >= Chunk.HEIGHT) continue;
                if (blockLightAt(world, nx, ny, nz) > 0) reprop.add(new int[]{nx, ny, nz});
            }
        }
        for (int[] p : reprop) {
            int lvl = blockLightAt(world, p[0], p[1], p[2]);
            Block t = blockTypeAt(world, p[0], p[1], p[2]);
            if (t != null) lvl = Math.max(lvl, t.lightEmission());
            if (lvl > 0) {
                if (blockLightAt(world, p[0], p[1], p[2]) < lvl) {
                    setBlockLightAt(world, p[0], p[1], p[2], lvl);
                }
                propagateBlockLight(world, p[0], p[1], p[2]);
            }
        }
        if (newEmission > 0) {
            if (blockLightAt(world, x, y, z) < newEmission) {
                setBlockLightAt(world, x, y, z, newEmission);
            }
            propagateBlockLight(world, x, y, z);
        }
    }
}
