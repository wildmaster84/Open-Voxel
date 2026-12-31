package net.openvoxel.engine.rendering;

import net.openvoxel.engine.light.LightEngine;
import net.openvoxel.engine.physics.AABB;
import net.openvoxel.engine.world.block.RenderLayer;
import net.openvoxel.engine.rendering.FaceRenderer.FaceDirection;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockRegistry;
import net.openvoxel.engine.world.block.model.BlockModel;

import java.util.Arrays;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.openvoxel.engine.world.block.Block;

public final class ChunkMesher {
    static final int BYTES_PER_VERTEX = 20;
    /** Upper four bits contain the four geometric edge flags; the layer
     * itself occupies only nine bits. No vertex stride growth. */
    private static final int EDGE_LAYER_SHIFT = 12;
    // Bits 9..11: 0 legacy/custom/cutout, 1..6 cube normals, 7 water.
    private static final int SURFACE_SHIFT = 9;
    private static final int WATER_SURFACE = 7;
    private static final ThreadLocal<OccluderFaces> TL_OCCLUDERS = ThreadLocal.withInitial(OccluderFaces::new);
    private static final boolean COLLECT_OCCLUDERS = !Boolean.getBoolean("openvoxel.disableTerrainOcclusion");
    private static final boolean GREEDY = !Boolean.getBoolean("openvoxel.disableGreedy");
    private static final ThreadLocal<GreedyFaces> TL_GREEDY = ThreadLocal.withInitial(GreedyFaces::new);
    private static final int MAX_BATCH_VERTS = 65535 - 6;
    private static final float[] FACE_SHADE = { 1.0f, 0.5f, 0.6f, 0.6f, 0.8f, 0.8f };
    private static float faceShade(int face) {
        return (face >= 0 && face < 6) ? FACE_SHADE[face] : 1.0f;
    }

    private static int quant16(float t) {
        int q = Math.round(t * 65535f);
        return q < 0 ? 0 : (q > 65535 ? 65535 : q);
    }
	
    private static int quant8(float t) {
        int q = Math.round(t * 255f);
        return q < 0 ? 0 : (q > 255 ? 255 : q);
    }
	
    private static void putU16(byte[] d, int p, int v) {
        d[p] = (byte) v;
        d[p + 1] = (byte) (v >>> 8);
    }

    private static final int[] DEDUP_VERTS = {0, 1, 2, 5};

    public static final class Verts {
        public final byte[] data;
        public final int size;
        public final byte[] idx;
        public final int idxSize;
        public final float minY;
        public final float maxY;
        Verts(byte[] data, int size, byte[] idx, int idxSize, float minY, float maxY) {
            this.data = data; this.size = size; this.idx = idx; this.idxSize = idxSize;
            this.minY = minY; this.maxY = maxY;
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<Integer,
            java.util.concurrent.ConcurrentLinkedQueue<byte[]>> ARRAY_POOL =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final int POOL_PER_LENGTH = 8;
    private static final long POOL_MAX_BYTES = 16L << 20;
    private static final java.util.concurrent.atomic.AtomicLong poolBytes =
            new java.util.concurrent.atomic.AtomicLong();

    private static int bucketFor(int n) {
        int b = 1024;
        while (b < n) b += (b >> 1);
        return b;
    }

    static byte[] takeArray(int n) {
        int cap = bucketFor(n);
        java.util.concurrent.ConcurrentLinkedQueue<byte[]> q = ARRAY_POOL.get(cap);
        if (q != null) {
            byte[] a = q.poll();
            if (a != null) {
                poolBytes.addAndGet(-cap);
                return a;
            }
        }
        return new byte[cap];
    }

    static void releaseArray(byte[] a) {
        if (a == null || a.length == 0) return;
        long bytes = a.length;
        if (poolBytes.addAndGet(bytes) > POOL_MAX_BYTES) {
            poolBytes.addAndGet(-bytes);
            return;
        }
        java.util.concurrent.ConcurrentLinkedQueue<byte[]> q =
                ARRAY_POOL.computeIfAbsent(a.length,
                        k -> new java.util.concurrent.ConcurrentLinkedQueue<>());
        if (q.size() >= POOL_PER_LENGTH) {
            poolBytes.addAndGet(-bytes);
            return;
        }
        q.add(a);
    }

    public static void releaseMeshArrays(Result r) {
        for (Piece p : r.opaque) { releaseArray(p.verts.data); releaseArray(p.verts.idx); }
        for (Piece p : r.translucent) { releaseArray(p.verts.data); releaseArray(p.verts.idx); }
        for (Piece p : r.cutout) { releaseArray(p.verts.data); releaseArray(p.verts.idx); }
    }

    public static final class Piece {
        public final Texture texture;
        public final Verts verts;
        Piece(Texture texture, Verts verts) { this.texture = texture; this.verts = verts; }
    }

    private static final class Batch {
        final Texture texture;
        byte[] data = takeArray(1024);
        int size;
        byte[] idx = takeArray(1024);
        int idxSize;
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        Batch(Texture texture) { this.texture = texture; }
        void ensure(int more) {
            int need = size + more;
            if (need > data.length) {
                byte[] nd = takeArray(Math.max(need, data.length + (data.length >> 1)));
                System.arraycopy(data, 0, nd, 0, size);
                releaseArray(data);
                data = nd;
            }
        }
        void ensureIdx(int more) {
            int need = idxSize + more;
            if (need > idx.length) {
                byte[] nd = takeArray(Math.max(need, idx.length + (idx.length >> 1)));
                System.arraycopy(idx, 0, nd, 0, idxSize);
                releaseArray(idx);
                idx = nd;
            }
        }
        Verts toVerts() {
            Verts v = new Verts(data, size, idx, idxSize, minY, maxY);
            data = null; idx = null;
            return v;
        }
    }

    public static final class Result {
        public final List<Piece> opaque;
        public final List<Piece> translucent;
    public final List<Piece> cutout;
        public final int[] neighborLightVersions = new int[4];
        public final int[] neighborBlockVersions = new int[4];
        public final int[] diagonalBlockVersions = new int[4];
        public final int blockVersionAtBuild;
        public final float minY;
        public final float maxY;
    /** True when every block in the chunk is an opaque non-air block - the
     *  chunk is a solid occluder and nothing behind it can be seen through it. */
    public final boolean solid;
        public final long[] occluders;
    Result(List<Piece> opaque, List<Piece> translucent, List<Piece> cutout,
               int[] neighborLightVersions, int[] neighborBlockVersions, int[] diagonalBlockVersions,
    int blockVersionAtBuild, float minY, float maxY, boolean solid, long[] occluders) {
            this.opaque = opaque;
            this.translucent = translucent;
        this.cutout = cutout;
            System.arraycopy(neighborLightVersions, 0, this.neighborLightVersions, 0, 4);
            System.arraycopy(neighborBlockVersions, 0, this.neighborBlockVersions, 0, 4);
            System.arraycopy(diagonalBlockVersions, 0, this.diagonalBlockVersions, 0, 4);
            this.blockVersionAtBuild = blockVersionAtBuild;
            this.minY = minY;
            this.maxY = maxY;
        this.solid = solid;
            this.occluders = occluders;
        }
    }

    private static final int[][] NB = {{0,-1},{0,1},{-1,0},{1,0}};
    static final int[][] DIAGONALS = {{-1,-1},{-1,1},{1,-1},{1,1}};
    static int edgeNeighborVersion(Chunk chunk) {
        return chunk == null || !chunk.isFilled() ? -1 : chunk.blockVersion();
    }

    private final World world;
    private final LightEngine lightEngine;

    private static final long AIR_STATE = BlockRegistry.AIR_STATE;

    private final class Ctx implements FaceRenderer.StateProbe, Block.Neighbors {
        final int cx, cz, baseX, baseZ;
        final Chunk[] n9 = new Chunk[9];
        int qx, qy, qz;
        Ctx(int cx, int cz, Chunk self) {
            this.cx = cx; this.cz = cz;
            this.baseX = cx * Chunk.SIZE; this.baseZ = cz * Chunk.SIZE;
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++)
                    n9[(dx + 1) * 3 + (dz + 1)] =
                            (dx == 0 && dz == 0) ? self
                                    : world.getChunkIfLoaded(cx + dx, cz + dz);
        }
        private Chunk chunkAt(int wx, int wz) {
            int dx = (wx >> 4) - cx, dz = (wz >> 4) - cz;
            if (dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1)
                return n9[(dx + 1) * 3 + (dz + 1)];
            return world.getChunkIfLoaded(wx >> 4, wz >> 4);
        }
        @Override public long at(int wx, int wy, int wz) {
            if (wy < 0 || wy >= Chunk.HEIGHT) return AIR_STATE;
            Chunk c = chunkAt(wx, wz);
            return c == null ? AIR_STATE : c.getState(wx & 15, wy, wz & 15);
        }
        private long edgeState(int wx, int wy, int wz) {
            if (wy < 0 || wy >= Chunk.HEIGHT) return AIR_STATE;
            Chunk c = chunkAt(wx, wz);
            return c == null || !c.isFilled() ? BlockEdges.UNKNOWN : c.getState(wx & 15, wy, wz & 15);
        }
        final FaceRenderer.StateProbe edgeProbe = this::edgeState;

        long neighbor(int x, int y, int z, int face) {
            int[] dir = FaceDirection.get(face);
            int ny = y + dir[1];
            if (ny < 0 || ny >= Chunk.HEIGHT) return AIR_STATE;
            return at(baseX + x + dir[0], ny, baseZ + z + dir[2]);
        }
        boolean isLiquidAt(int wx, int wy, int wz) {
            return BlockRegistry.byId(BlockState.typeId(at(wx, wy, wz))).isLiquid();
        }

        @Override public long state(int face) {
            return neighbor(qx, qy, qz, face);
        }

        float sky01(int wx, int wy, int wz) {
            if (wy < 0 || wy >= Chunk.HEIGHT) return 0f;
            Chunk c = chunkAt(wx, wz);
            if (c == null) return 0f;
            int level = c.getSkyLight(wx & 15, wy, wz & 15) & 0xFF;
            return level <= 0 ? 0f : level / 15f;
        }
        float block01(int wx, int wy, int wz) {
            if (wy < 0 || wy >= Chunk.HEIGHT) return 0f;
            Chunk c = chunkAt(wx, wz);
            if (c == null) return 0f;
            int level = c.getBlockLight(wx & 15, wy, wz & 15) & 0xFF;
            return level <= 0 ? 0f : level / 15f;
        }
    }

    private static boolean isSolidState(long state) {
        return BlockRegistry.byId(BlockState.typeId(state)).isSolid();
    }

    static int flatQuadFace(float[] q) {
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        float minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < 6; i++) {
            float x = q[i * 5], y = q[i * 5 + 1], z = q[i * 5 + 2];
            if (x < minX) minX = x; if (x > maxX) maxX = x;
            if (y < minY) minY = y; if (y > maxY) maxY = y;
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z;
        }
        final float e = 1e-4f;
        if (maxZ - minZ < e) return (minZ + maxZ) * 0.5f < 0.5f ? 4 : 5; // FRONT / BACK
        if (maxX - minX < e) return (minX + maxX) * 0.5f < 0.5f ? 2 : 3; // LEFT / RIGHT
        if (maxY - minY < e) return (minY + maxY) * 0.5f < 0.5f ? 1 : 0; // BOTTOM / TOP
        return -1;
    }

    private static final ThreadLocal<Map<Texture, Batch>> TL_OPAQUE =
            ThreadLocal.withInitial(() -> new HashMap<>(16));
    private static final ThreadLocal<Map<Texture, Batch>> TL_TRANS =
            ThreadLocal.withInitial(() -> new HashMap<>(8));
    private static final ThreadLocal<Map<Texture, Batch>> TL_CUTOUT =
            ThreadLocal.withInitial(() -> new HashMap<>(8));
    private static final ThreadLocal<List<Batch>> TL_OV_OPAQUE =
            ThreadLocal.withInitial(() -> new ArrayList<>(0));
    private static final ThreadLocal<List<Batch>> TL_OV_TRANS =
            ThreadLocal.withInitial(() -> new ArrayList<>(0));
    private static final ThreadLocal<List<Batch>> TL_OV_CUTOUT =
            ThreadLocal.withInitial(() -> new ArrayList<>(0));

    public ChunkMesher(World world, LightEngine lightEngine) {
        this.world = world;
        this.lightEngine = lightEngine;
    }

    public Result mesh(int cx,int cz,Chunk chunk){
        try{return meshInternal(cx,cz,chunk);}
        finally{
            // A failed/aborted mesh must not leave large arrays pinned in
            // thread-local batch maps for the lifetime of a worker.
            clearScratch(TL_OPAQUE.get().values());TL_OPAQUE.get().clear();
            clearScratch(TL_CUTOUT.get().values());TL_CUTOUT.get().clear();
            clearScratch(TL_TRANS.get().values());TL_TRANS.get().clear();
            clearScratch(TL_OV_OPAQUE.get());TL_OV_OPAQUE.get().clear();
            clearScratch(TL_OV_CUTOUT.get());TL_OV_CUTOUT.get().clear();
            clearScratch(TL_OV_TRANS.get());TL_OV_TRANS.get().clear();
        }
    }
    private static void clearScratch(java.util.Collection<Batch> batches){
        // Successful batches have transferred their arrays and nulled these fields.
        // On failure let remaining arrays become collectible; don't grow the pool.
        for(Batch b:batches){b.data=null;b.idx=null;}
    }
    static void trimArrayPool(){
        for(java.util.concurrent.ConcurrentLinkedQueue<byte[]> q:ARRAY_POOL.values()){
            byte[] a;while((a=q.poll())!=null)poolBytes.addAndGet(-a.length);
        }
    }
    private Result meshInternal(int cx, int cz, Chunk chunk) {
        final int blockVersionAtBuild = chunk.blockVersion();
        final Ctx ctx = new Ctx(cx, cz, chunk);

        int lightVersionAtBuild = chunk.lightVersion();
        for (int i = 0; i < 4; i++) {
            Chunk nb = ctx.n9[(NB[i][0] + 1) * 3 + (NB[i][1] + 1)];
            if (nb != null) lightVersionAtBuild += nb.skylightVersion();
        }
        if (lightVersionAtBuild != chunk.lastBuiltLightInputs()) {
            lightEngine.rebuildSkylightForChunk(world, cx, cz, chunk);
            lightVersionAtBuild = chunk.lightVersion();
            for (int i = 0; i < 4; i++) {
                Chunk nb = ctx.n9[(NB[i][0] + 1) * 3 + (NB[i][1] + 1)];
                if (nb != null) lightVersionAtBuild += nb.skylightVersion();
            }
            chunk.setLastBuiltLightInputs(lightVersionAtBuild);
        }

        int[] neighborLightVersions = new int[4];
        for (int i = 0; i < 4; i++) {
            Chunk nb = ctx.n9[(NB[i][0] + 1) * 3 + (NB[i][1] + 1)];
            neighborLightVersions[i] = (nb != null) ? nb.skylightVersion() : -1;
        }
        int[] neighborBlockVersions = new int[4];
        int missingMask = 0;
        for (int i = 0; i < 4; i++) {
            Chunk nb = ctx.n9[(NB[i][0] + 1) * 3 + (NB[i][1] + 1)];
            neighborBlockVersions[i] = (nb != null) ? nb.blockVersion() : -1;
            if (nb == null) missingMask |= 1 << i;
        }

        // The corner topology samples diagonally adjacent cells too.
        int[] diagonalBlockVersions = new int[4];
        for (int i=0;i<4;i++) {
            int[] d=DIAGONALS[i];
            diagonalBlockVersions[i]=edgeNeighborVersion(ctx.n9[(d[0]+1)*3+d[1]+1]);
        }

        Map<Texture, Batch> opaque = TL_OPAQUE.get(); opaque.clear();
        Map<Texture, Batch> trans  = TL_TRANS.get();  trans.clear();
        Map<Texture, Batch> cutout = TL_CUTOUT.get(); cutout.clear();
        List<Batch> opaqueOverflow = TL_OV_OPAQUE.get(); opaqueOverflow.clear();
        List<Batch> transOverflow = TL_OV_TRANS.get();  transOverflow.clear();
        List<Batch> cutoutOverflow = TL_OV_CUTOUT.get(); cutoutOverflow.clear();

        final int baseX = cx * Chunk.SIZE;
        final int baseZ = cz * Chunk.SIZE;
        int solidCount = 0;
        boolean anyTranslucent = false;
        boolean anyCutout = false;

        GreedyFaces greedy = GREEDY ? TL_GREEDY.get() : null;
        if (greedy != null) greedy.reset();
        OccluderFaces occluders = COLLECT_OCCLUDERS ? TL_OCCLUDERS.get() : null;
        if (occluders != null) occluders.reset();
        for (int sectionY = 0; sectionY < Chunk.HEIGHT; sectionY += 16) {
            if (!chunk.sectionMayContainBlocks(sectionY)) continue;
            for (int y = sectionY; y < Math.min(sectionY + 16, Chunk.HEIGHT); y++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int x = 0; x < Chunk.SIZE; x++) {
                    long state = chunk.getState(x, y, z);
                    int tid = BlockState.typeId(state);
                    if (tid == BlockRegistry.AIR.getId()) continue;
            solidCount++;

                    Block type = BlockRegistry.byId(tid);
                    if (type == BlockRegistry.AIR) continue;

                    final int wx = baseX + x, wy = y, wz = baseZ + z;

                    float topOffset = 0f;
                    if (type.isLiquid() && !ctx.isLiquidAt(wx, y + 1, wz)
                            && !BlockState.waterFalling(state)) {
                        topOffset = BlockState.liquidSurfaceHeight(state) - 1f;
                    }

            // The draw pass comes from the TEXTURE's alpha, not the block type:
            // semi-transparent pixels need blending, holes (alpha 0) need alpha
            // testing, fully opaque needs neither. Nothing is opted in by hand.
            ctx.qx = x; ctx.qy = y; ctx.qz = z;
            BlockModel model = type.model(ctx, state);
                    if (model != null) {
                        boolean fireWallOnly = type == BlockRegistry.FIRE
                                && !isSolidState(ctx.neighbor(x, y, z, 1));
                        for (int q = 0; q < model.quads.length; q++) {
                            Texture tex = model.textures.length > q ? model.textures[q] : null;
                            if (tex == null) continue;
                            if (fireWallOnly) {
                                int side = flatQuadFace(model.quads[q]);
                                if (side < 0 || !isSolidState(ctx.neighbor(x, y, z, side))) continue;
                            }
                            int cullFace = model.noCull ? -1 : model.quadFaces[q];
                            if (cullFace >= 0 && !shouldDrawFace(type, state, cullFace,
                                    ctx.neighbor(x, y, z, cullFace), missingMask)) continue;
                            int pass = passOf(tex);
                            if (pass == 2) anyTranslucent = true;
                            else if (pass == 1) anyCutout = true;
                            Map<Texture, Batch> batchMap = pass == 2 ? trans
                                    : (pass == 1 ? cutout : opaque);
                            List<Batch> overflowList = pass == 2 ? transOverflow
                                    : (pass == 1 ? cutoutOverflow : opaqueOverflow);
                            boolean cubeTile = pass != 2 && model.fullCube && model.quads.length == 6
                                    && cullFace >= 0 && !type.isLiquid()
                                    && tex.batchKey() == BlockTextureArray.ARRAY
                                    && (greedy != null ? greedy.canonical(model.quads[q], cullFace)
                                            : Arrays.equals(model.quads[q], GreedyFaces.template(cullFace)));
                            if (occluders != null && cubeTile && pass == 0 && !type.isFoliage())
                                occluders.put(cullFace,x,y&15,z);
                            int edges = cubeTile && pass == 0
                                    ? BlockEdges.mask(ctx.edgeProbe, wx, wy, wz, cullFace) : 0;
                            if (greedy != null && cubeTile && !(type.isFoliage() && pass == 0)
                                    && queueGreedy(ctx, greedy, x, y, z, wx, wy, wz, cullFace, type, tex, pass, edges))
                                continue;
                            Batch b = roomFor(batchMap, overflowList,
                                    tex, batchMap.get(tex.batchKey()));
                            emitModelQuad(ctx, b, model.quads[q], x, y, z, wx, wy, wz,
                                    cullFace, topOffset, type, state, tex, GreedyFaces.textureEdges(cullFace, edges));
                        }
                    }
                }
            }
            }
            if (occluders != null) occluders.flush(sectionY);
            if (greedy != null) {
                final int sy = sectionY;
                greedy.flush((face, plane, u, v, width, height, key) ->
                        emitGreedy(ctx, (key & (1 << 26)) == 0 ? opaque : cutout,
                                (key & (1 << 26)) == 0 ? opaqueOverflow : cutoutOverflow,
                                sy, face, plane, u, v, width, height, key));
            }
        }

        List<Piece> o = new ArrayList<>(opaque.size() + opaqueOverflow.size());
        for (Map.Entry<Texture, Batch> e : opaque.entrySet())
            o.add(new Piece(e.getKey(), e.getValue().toVerts()));
        for (Batch b : opaqueOverflow) o.add(new Piece(b.texture, b.toVerts()));
        List<Piece> t = new ArrayList<>(trans.size() + transOverflow.size());
        for (Map.Entry<Texture, Batch> e : trans.entrySet())
            t.add(new Piece(e.getKey(), e.getValue().toVerts()));
        for (Batch b : transOverflow) t.add(new Piece(b.texture, b.toVerts()));
        List<Piece> c = new ArrayList<>(cutout.size() + cutoutOverflow.size());
        for (Map.Entry<Texture, Batch> e : cutout.entrySet())
            c.add(new Piece(e.getKey(), e.getValue().toVerts()));
        for (Batch b : cutoutOverflow) c.add(new Piece(b.texture, b.toVerts()));
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (Piece pc : o) {
            if (pc.verts.minY < minY) minY = pc.verts.minY;
            if (pc.verts.maxY > maxY) maxY = pc.verts.maxY;
        }
        for (Piece pc : t) {
            if (pc.verts.minY < minY) minY = pc.verts.minY;
            if (pc.verts.maxY > maxY) maxY = pc.verts.maxY;
        }
        for (Piece pc : c) {
            if (pc.verts.minY < minY) minY = pc.verts.minY;
            if (pc.verts.maxY > maxY) maxY = pc.verts.maxY;
        }
        if (minY > maxY) { minY = 0f; maxY = 0f; } 
        boolean solid = !anyTranslucent && !anyCutout
            && solidCount == Chunk.SIZE * Chunk.HEIGHT * Chunk.SIZE;
        return new Result(o, t, c, neighborLightVersions, neighborBlockVersions, diagonalBlockVersions,
            blockVersionAtBuild, minY, maxY, solid, occluders == null ? OccluderFaces.EMPTY : occluders.finish());
    }

    private static Batch roomFor(Map<Texture, Batch> map, List<Batch> overflow,
                                 Texture tex, Batch b) {
        if (b == null) {
            b = new Batch(tex.batchKey());
            map.put(tex.batchKey(), b);
        } else if (b.size / BYTES_PER_VERTEX > MAX_BATCH_VERTS) {
            overflow.add(b);
            b = new Batch(tex.batchKey());
            map.put(tex.batchKey(), b);
        }
        return b;
    }

    /**
     * Draw pass chosen from the TEXTURE's alpha, not the block type:
     * 2 = translucent (any semi-transparent pixel, needs blending),
     * 1 = cutout (holes only, needs alpha testing),
     * 0 = opaque (fully opaque, no discard so early-z works).
     */
    private static int passOf(Texture tex) {
        if (tex.hasSemiTransparency()) return 2;
        if (tex.hasTransparency()) return 1;
        return 0;
    }

    private static boolean shouldDrawFace(Block type, long state, int face, long nState, int missingMask) {
        if (type.isLiquid() && face >= 2
                && (missingMask & (1 << ((face >= 4) ? face - 4 : face))) != 0) {
            return false;
        }
        Block nT = BlockRegistry.byId(BlockState.typeId(nState));
        if (type.isLiquid() && face > 1 && nT == type) {
            float nh = BlockState.liquidSurfaceHeight(nState);
            if (nh >= BlockState.LIQUID_SOURCE_SURFACE) return false;
            return BlockState.liquidSurfaceHeight(state) > nh;
        }
        return shouldDrawFace(type, state, face, nState);
    }

    private static boolean shouldDrawFace(Block type, long state, int face, long nState) {
        int nTid = BlockState.typeId(nState);
        if (nTid == BlockRegistry.AIR.getId()) return true;

        Block nType = BlockRegistry.byId(nTid);

        if (type.isFoliage()) {
            if (nType.isFoliage()) return face == 0 || face == 3 || face == 5;
            return !(nType.occludes(nState)
                    && nType.renderLayer() != RenderLayer.TRANSLUCENT
                    && !nType.isFoliage());
        }

        if (nType.isFoliage()) return true;

        if (type.renderLayer() == RenderLayer.TRANSLUCENT) {
            if (nType.renderLayer() != RenderLayer.TRANSLUCENT) {
                return !nType.occludes(nState);
            }
            if (type.isLiquid()) {
                return nType != type && nType.isLiquid();
            }
            return nType.isLiquid();
        }

        if (nType.renderLayer() == RenderLayer.TRANSLUCENT) return true;
        return !nType.occludes(nState);
    }

    private boolean queueGreedy(Ctx ctx, GreedyFaces greedy, int x, int y, int z,
                                int wx, int wy, int wz, int face, Block type, Texture tex, int pass, int edges) {
        int[] n = FaceDirection.get(face);
        int gx = wx + n[0], gy = wy + n[1], gz = wz + n[2];
        float[] q = GreedyFaces.template(face);
        boolean useAO = type.renderLayer() != RenderLayer.TRANSLUCENT && !type.isFoliage();
        int ao = -1;
        float shade = faceShade(face);
        for (int i = 0; i < 4; i++) {
            int at = DEDUP_VERTS[i] * 5;
            int a = quant8((useAO ? FaceRenderer.vertexAO(ctx, gx, gy, gz, face,
                    q[at], q[at+1], q[at+2]) : 1f) * shade);
            if (ao < 0) ao = a;
            else if (ao != a) return false;
        }
        int layer = tex.arrayLayerIndex();
        if (layer < 0 || layer >= BlockTextureArray.MAX_LAYERS) return false;
        int sky = Math.round(ctx.sky01(gx, gy, gz) * 15f);
        int block = Math.round(ctx.block01(gx, gy, gz) * 15f);
        return greedy.put(face, x, y & 15, z, GreedyFaces.key(layer, ao, sky, block) | (pass << 26) | (edges << GreedyFaces.EDGE_SHIFT));
    }

    private void emitGreedy(Ctx ctx, Map<Texture, Batch> opaque, List<Batch> overflow,
                            int sy, int face, int plane, int u, int v,
                            int width, int height, int key) {
        Batch b = roomFor(opaque, overflow, BlockTextureArray.ARRAY, opaque.get(BlockTextureArray.ARRAY));
        // The pseudo texture's batchKey() is itself (no array layer).
        int layer = (key & 1023) - 1;
        int ao = (key >>> 10) & 255;
        int sky = ((key >>> 18) & 15) * 17;
        int light = ((key >>> 22) & 15) * 17;
        int x = face < 2 || face >= 4 ? u : plane;
        int y = sy + (face < 2 ? plane : v);
        int z = face < 2 ? v : face < 4 ? u : plane;
        float sx = face < 2 || face >= 4 ? width : 1;
        float syScale = face < 2 ? 1 : height;
        float sz = face < 2 ? height : face < 4 ? width : 1;
        float[] q = GreedyFaces.template(face);
        b.ensure(4 * BYTES_PER_VERTEX);
        b.ensureIdx(12);
        int base = b.size / BYTES_PER_VERTEX;
        int repeats = (width - 1) | ((height - 1) << 4);
        int packedLayer = layer | (((key & (1 << 26)) == 0 ? face + 1 : 0) << SURFACE_SHIFT) | (GreedyFaces.textureEdges(face, GreedyFaces.edges(key)) << EDGE_LAYER_SHIFT);
        for (int i = 0; i < 4; i++) {
            int at = DEDUP_VERTS[i] * 5;
            float py = y + q[at + 1] * syScale;
            b.minY = Math.min(b.minY, py);
            b.maxY = Math.max(b.maxY, py);
            int p = b.size;
            putU16(b.data, p, quant16((x + q[at] * sx) * (1f / 16f)));
            putU16(b.data, p + 2, quant16(py * (1f / 512f)));
            putU16(b.data, p + 4, quant16((z + q[at + 2] * sz) * (1f / 16f)));
            putU16(b.data, p + 6, quant16(q[at + 3]));
            putU16(b.data, p + 8, quant16(q[at + 4]));
            putU16(b.data, p + 10, packedLayer);
            b.data[p + 12] = (byte)ao;
            b.data[p + 13] = (byte)sky;
            b.data[p + 14] = (byte)light;
            b.data[p + 15] = (byte)repeats;
            putU16(b.data, p + 16, ctx.cx + 32768);
            putU16(b.data, p + 18, ctx.cz + 32768);
            b.size += BYTES_PER_VERTEX;
        }
        putU16(b.idx, b.idxSize, base);
        putU16(b.idx, b.idxSize + 2, base + 1);
        putU16(b.idx, b.idxSize + 4, base + 2);
        putU16(b.idx, b.idxSize + 6, base);
        putU16(b.idx, b.idxSize + 8, base + 2);
        putU16(b.idx, b.idxSize + 10, base + 3);
        b.idxSize += 12;
    }

    private void emitModelQuad(Ctx ctx, Batch b, float[] verts, float lx0, float ly0, float lz0,
                               int wx, int wy, int wz,
                               int cullFace, float topOffset, Block type, long state, Texture tex, int edges) {
        int gx = wx, gy = wy, gz = wz;
        if (cullFace >= 0) {
            int[] nrm = FaceDirection.get(cullFace);
            gx += nrm[0]; gy += nrm[1]; gz += nrm[2];
        }
        float skylight = ctx.sky01(gx, gy, gz);
        float blockLight = ctx.block01(gx, gy, gz);

        boolean useAO = cullFace >= 0 && type.renderLayer() != RenderLayer.TRANSLUCENT
                && !type.isFoliage();
        float shade = faceShade(cullFace);
        float layer = layerOf(tex);
        int surface = type == BlockRegistry.WATER ? WATER_SURFACE
                : useAO && passOf(tex) == 0 ? cullFace + 1 : 0;
        // Water uses its otherwise unused AO byte for local water column depth.
        // Bounded to eight blocks; only emitted water surfaces pay for probes.
        float waterDepth = 0f;
        if (surface == WATER_SURFACE) {
            int depth = 1;
            while (depth < 8 && wy - depth >= 0
                    && BlockState.typeId(ctx.at(wx, wy - depth, wz)) == type.getId()) depth++;
            waterDepth = depth / 8f;
        }
        float uvRot = (type.isLiquid() && cullFace == 0)
                ? liquidFlowAngle(ctx, (int) lx0, (int) ly0, (int) lz0, state, type) : 0f;
        final float rotCos = uvRot == 0f ? 1f : (float)Math.cos(uvRot);
        final float rotSin = uvRot == 0f ? 0f : (float)Math.sin(uvRot);

        boolean dedupe = verts[15] == verts[0] && verts[16] == verts[1] && verts[17] == verts[2]
                && verts[18] == verts[3] && verts[19] == verts[4]
                && verts[20] == verts[10] && verts[21] == verts[11] && verts[22] == verts[12]
                && verts[23] == verts[13] && verts[24] == verts[14];
        int vCount = dedupe ? 4 : 6;
        b.ensure(vCount * BYTES_PER_VERTEX);
        b.ensureIdx(12);
        int base = b.size / BYTES_PER_VERTEX;
        for (int i = 0; i < vCount; i++) {
            int v = dedupe ? DEDUP_VERTS[i] : i;
            int src = v * 5;
            float lx = verts[src], ly = verts[src + 1], lz = verts[src + 2];
            float u = verts[src + 3], vv = verts[src + 4];
            if (uvRot != 0f) {
                float du = u - 0.5f, dv = vv - 0.5f;
                u = 0.5f + du * rotCos - dv * rotSin;
                vv = 0.5f + du * rotSin + dv * rotCos;
            }
            if (cullFace > 1 && ly > 0.99f && topOffset != 0f) vv += topOffset;
            float ao = (useAO ? FaceRenderer.vertexAO(ctx, gx, gy, gz, cullFace, lx, ly, lz) : 1f) * shade;
            int p = b.size;
            float py = ly + ly0 + (ly > 0.99f ? topOffset : 0f);
            if (py < b.minY) b.minY = py;
            if (py > b.maxY) b.maxY = py;
            putU16(b.data, p,      quant16((verts[src] + lx0) * (1f / 16f)));
            putU16(b.data, p + 2,  quant16(py * (1f / 512f)));
            putU16(b.data, p + 4,  quant16((verts[src + 2] + lz0) * (1f / 16f)));
            putU16(b.data, p + 6,  quant16(u));
            putU16(b.data, p + 8,  quant16(vv));
            putU16(b.data, p + 10, (int) layer | (surface << SURFACE_SHIFT) | (edges << EDGE_LAYER_SHIFT));
            b.data[p + 12] = (byte) quant8(surface == WATER_SURFACE ? waterDepth : ao);
            b.data[p + 13] = (byte) quant8(skylight);
            b.data[p + 14] = (byte) quant8(blockLight);
            b.data[p + 15] = 0;
        putU16(b.data, p + 16, ctx.cx + 32768);
        putU16(b.data, p + 18, ctx.cz + 32768);
            b.size += BYTES_PER_VERTEX;
        }
        if (dedupe) {
            putU16(b.idx, b.idxSize,      base);
            putU16(b.idx, b.idxSize + 2,  base + 1);
            putU16(b.idx, b.idxSize + 4,  base + 2);
            putU16(b.idx, b.idxSize + 6,  base);
            putU16(b.idx, b.idxSize + 8,  base + 2);
            putU16(b.idx, b.idxSize + 10, base + 3);
        } else {
            for (int i = 0; i < 6; i++) putU16(b.idx, b.idxSize + i * 2, base + i);
        }
        b.idxSize += 12;
    }
	
    private static float liquidFlowAngle(Ctx ctx, int x, int y, int z, long state, Block type) {
        int level = BlockState.waterLevel(state);
        int fx = 0, fz = 0, ox = 0, oz = 0, ux = 0, uz = 0;
        for (int face = 2; face <= 5; face++) {
            long ns = ctx.neighbor(x, y, z, face);
            Block nt = BlockRegistry.byId(BlockState.typeId(ns));
            int[] d = FaceDirection.get(face);
            if (nt == type) {
                int nl = BlockState.waterLevel(ns);
                if (BlockState.waterFalling(ns) || nl > level) {
                    fx += d[0];
                    fz += d[2];
                } else if (nl < level) {
                    ux += d[0];
                    uz += d[2];
                }
            } else if (!nt.isSolid() && !nt.isLiquid()) {
                if (level > 0) {
                    fx += d[0];
                    fz += d[2];
                } else {
                    ox += d[0];
                    oz += d[2];
                }
            }
        }
        if (fx == 0 && fz == 0) { fx = ox; fz = oz; }
        if (fx == 0 && fz == 0) { fx = -ux; fz = -uz; }
        if (fx == 0 && fz == 0) return 0f;
        return (float) Math.atan2(fz, -fx);
    }

    private static float layerOf(Texture tex) {
        int layer = tex.arrayLayerIndex();
        if (layer < 0) {
            System.err.println("[mesher] face texture not in the texture array: " + tex);
            return 0f;
        }
        return layer;
    }

}
