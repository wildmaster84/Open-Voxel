package net.openvoxel.engine.rendering;

import net.openvoxel.engine.light.LightEngine;
import net.openvoxel.engine.physics.AABB;
import net.openvoxel.engine.world.block.BlockType.RenderLayer;
import net.openvoxel.engine.rendering.FaceRenderer.FaceDirection;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.block.BlockShape;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;
import net.openvoxel.engine.world.block.StairCorners;
import net.openvoxel.engine.world.block.model.BlockModel;

import java.util.Arrays;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class ChunkMesher {
    static final int BYTES_PER_VERTEX = 20;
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
    private static final long POOL_MAX_BYTES = 64L << 20;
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
        byte[] data = takeArray(256 * 6 * BYTES_PER_VERTEX);
        int size;
        byte[] idx = takeArray(256 * 12);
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
        public final int blockVersionAtBuild;
        public final float minY;
        public final float maxY;
    /** True when every block in the chunk is an opaque non-air block - the
     *  chunk is a solid occluder and nothing behind it can be seen through it. */
    public final boolean solid;
    Result(List<Piece> opaque, List<Piece> translucent, List<Piece> cutout,
               int[] neighborLightVersions, int[] neighborBlockVersions,
    int blockVersionAtBuild, float minY, float maxY, boolean solid) {
            this.opaque = opaque;
            this.translucent = translucent;
        this.cutout = cutout;
            System.arraycopy(neighborLightVersions, 0, this.neighborLightVersions, 0, 4);
            System.arraycopy(neighborBlockVersions, 0, this.neighborBlockVersions, 0, 4);
            this.blockVersionAtBuild = blockVersionAtBuild;
            this.minY = minY;
            this.maxY = maxY;
        this.solid = solid;
        }
    }

    private static final int[][] NB = {{0,-1},{0,1},{-1,0},{1,0}};

    private final World world;
    private final LightEngine lightEngine;

    private static final long AIR_STATE = BlockState.make(BlockType.AIR.getId());

    private final class Ctx implements FaceRenderer.StateProbe {
        final int cx, cz, baseX, baseZ;
        final Chunk[] n9 = new Chunk[9];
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
        long neighbor(int x, int y, int z, int face) {
            int[] dir = FaceDirection.get(face);
            int ny = y + dir[1];
            if (ny < 0 || ny >= Chunk.HEIGHT) return AIR_STATE;
            return at(baseX + x + dir[0], ny, baseZ + z + dir[2]);
        }
        boolean isLiquidAt(int wx, int wy, int wz) {
            return BlockType.fromId(BlockState.typeId(at(wx, wy, wz))).isLiquid();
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
        float[][] cornerStairQuads(int x, int y, int z, long state) {
            return ChunkMesher.cornerStairQuads(face -> neighbor(x, y, z, (int) face), state);
        }
    }

    static float[][] cornerStairQuads(java.util.function.LongUnaryOperator nbr, long state) {
        int[] ks = StairCorners.resolve(nbr, state);
        List<float[]> quads = FaceRenderer.stairQuadsState(
                BlockState.stairsFacing(state), BlockState.stairsUpside(state), ks[0], ks[1]);
        float[][] out = new float[quads.size()][];
        for (int i = 0; i < quads.size(); i++) out[i] = quads.get(i);
        return out;
    }

    static float[][] cornerStairQuads(World world, int cx, int cz, Chunk chunk,
                                      int x, int y, int z, long state) {
        int baseX = cx * Chunk.SIZE, baseZ = cz * Chunk.SIZE;
        return cornerStairQuads(face -> {
            int[] dir = FaceDirection.get((int) face);
            int ny = y + dir[1];
            if (ny < 0 || ny >= Chunk.HEIGHT) return AIR_STATE;
            int nx = x + dir[0], nz = z + dir[2];
            if (nx >= 0 && nx < Chunk.SIZE && nz >= 0 && nz < Chunk.SIZE)
                return chunk.getState(nx, ny, nz);
            return world.getState(baseX + nx, ny, baseZ + nz);
        }, state);
    }

    private static boolean isSolidState(long state) {
        return BlockType.fromId(BlockState.typeId(state)).isSolid();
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

    public Result mesh(int cx, int cz, Chunk chunk) {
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

        for (int y = 0; y < Chunk.HEIGHT; y++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int x = 0; x < Chunk.SIZE; x++) {
                    long state = chunk.getState(x, y, z);
                    int tid = BlockState.typeId(state);
                    if (tid == BlockType.AIR.getId()) continue;
            solidCount++;

                    BlockType type = BlockType.fromId(tid);
                    if (type == BlockType.AIR) continue;

                    final int wx = baseX + x, wy = y, wz = baseZ + z;

                    float topOffset = 0f;
                    if (type.isLiquid() && !ctx.isLiquidAt(wx, y + 1, wz)
                            && !BlockState.waterFalling(state)) {
                        topOffset = BlockState.liquidSurfaceHeight(state) - 1f;
                    }

            // The draw pass comes from the TEXTURE's alpha, not the block type:
            // semi-transparent pixels need blending, holes (alpha 0) need alpha
            // testing, fully opaque needs neither. Nothing is opted in by hand.
            BlockModel model = type.getModel(state);
                    if (model != null) {
                        boolean fireWallOnly = type == BlockType.FIRE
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
                            Batch b = roomFor(batchMap, overflowList,
                                    tex, batchMap.get(tex.batchKey()));
                            emitModelQuad(ctx, b, model.quads[q], x, y, z, wx, wy, wz, cullFace, topOffset, type, tex);
                        }
                    } else {

                        BlockShape shape = type.getShape();
                        float[][] quads;
                        int[] quadFaces;
                        if (shape == BlockShape.STAIRS) {
                            quads = ctx.cornerStairQuads(x, y, z, state);
                            quadFaces = null;
                        } else {
                            quads = shape.quads(state);
                            quadFaces = shape.faceIndices(state);
                        }
                        for (int q = 0; q < quads.length; q++) {
                            int face = (quadFaces != null) ? quadFaces[q] : faceForQuad(quads[q]);
                            if (face >= 0) {
                                long nState = ctx.neighbor(x, y, z, face);
                                if (!shouldDrawFace(type, state, face, nState, missingMask)) continue;
                            }
                            Texture tex = type.getTextureForFace(face >= 0 ? face : 0, state);
                            if (tex == null) continue;
                            int pass = passOf(tex);
                            if (pass == 2) anyTranslucent = true;
                            else if (pass == 1) anyCutout = true;
                            Map<Texture, Batch> batchMap = pass == 2 ? trans
                                    : (pass == 1 ? cutout : opaque);
                            List<Batch> overflowList = pass == 2 ? transOverflow
                                    : (pass == 1 ? cutoutOverflow : opaqueOverflow);
                            Batch b = roomFor(batchMap, overflowList,
                                    tex, batchMap.get(tex.batchKey()));
                            emitQuad(ctx, b, type, state, quads[q], face, x, y, z, wx, wy, wz, topOffset, tex);
                        }
                    }
                }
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
        return new Result(o, t, c, neighborLightVersions, neighborBlockVersions,
            blockVersionAtBuild, minY, maxY, solid);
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

    private static int faceForQuad(float[] v) {
        return FaceRenderer.faceOfQuad(v);
    }

    private static boolean shouldDrawFace(BlockType type, long state, int face, long nState, int missingMask) {
        if (type.isLiquid() && face >= 2
                && (missingMask & (1 << ((face >= 4) ? face - 4 : face))) != 0) {
            return false;
        }
        BlockType nT = BlockType.fromId(BlockState.typeId(nState));
        if (type.isLiquid() && face > 1 && nT == type) {
            float nh = BlockState.liquidSurfaceHeight(nState);
            if (nh >= BlockState.LIQUID_SOURCE_SURFACE) return false;
            return BlockState.liquidSurfaceHeight(state) > nh;
        }
        return shouldDrawFace(type, state, face, nState);
    }

    private static boolean shouldDrawFace(BlockType type, long state, int face, long nState) {
        int nTid = BlockState.typeId(nState);
        if (nTid == BlockType.AIR.getId()) return true;

        BlockType nType = BlockType.fromId(nTid);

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

    private void emitQuad(Ctx ctx, Batch b, BlockType type, long state, float[] verts, int face,
                          float lx0, float ly0, float lz0, int wx, int wy, int wz, float topOffset,
                          Texture tex) {
        int lightFace = face >= 0 ? face : interiorFace(verts, type, state);
        if (lightFace < 0) lightFace = 0;

        int[] nrm = FaceDirection.get(lightFace);
        int gx = wx + nrm[0], gy = wy + nrm[1], gz = wz + nrm[2];

        float skylight = ctx.sky01(gx, gy, gz);
        float blockLight = ctx.block01(gx, gy, gz);

        float shade = faceShade(lightFace);
        boolean useAO = type.renderLayer() != RenderLayer.TRANSLUCENT && !type.isFoliage();
        boolean swapUv = false;
        if (type.hasAxis() && face >= 0) {
            int axis = BlockState.logAxis(state);
            if (axis == BlockState.AXIS_X && (face == 0 || face == 1 || face == 4 || face == 5)) {
                swapUv = true;
            } else if (axis == BlockState.AXIS_Z && (face == 0 || face == 1 || face == 2 || face == 3)) {
                swapUv = true;
            }
        }
        float layer = layerOf(tex);
        float uvRot = (type.isLiquid() && face == 0)
                ? liquidFlowAngle(ctx, (int) lx0, (int) ly0, (int) lz0, state, type) : 0f;
        final float rotCos = (float) Math.cos(uvRot), rotSin = (float) Math.sin(uvRot);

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
            float lx = verts[src], lz = verts[src + 2];
            float y = verts[src + 1];
            float u = verts[src + 3];
            float vv = verts[src + 4];
            if (swapUv) { float tmp = u; u = vv; vv = tmp; }
            if (uvRot != 0f) {
                float du = u - 0.5f, dv = vv - 0.5f;
                u = 0.5f + du * rotCos - dv * rotSin;
                vv = 0.5f + du * rotSin + dv * rotCos;
            }
            float ao = (useAO ? FaceRenderer.vertexAO(ctx, gx, gy, gz, lightFace, lx, y, lz) : 1f) * shade;
            if (face > 1 && y > 0.99f && topOffset != 0f) vv += topOffset;
            int p = b.size;
            float py = y + ly0 + (y > 0.99f ? topOffset : 0f);
            if (py < b.minY) b.minY = py;
            if (py > b.maxY) b.maxY = py;
            putU16(b.data, p,      quant16((verts[src] + lx0) * (1f / 16f)));
            putU16(b.data, p + 2,  quant16(py * (1f / 512f)));
            putU16(b.data, p + 4,  quant16((verts[src + 2] + lz0) * (1f / 16f)));
            putU16(b.data, p + 6,  quant16(u));
            putU16(b.data, p + 8,  quant16(vv));
            putU16(b.data, p + 10, (int) layer);
            b.data[p + 12] = (byte) quant8(ao);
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

    private static int interiorFace(float[] verts, BlockType type, long state) {
        float x0 = verts[0], y0 = verts[1], z0 = verts[2];
        boolean constX = true, constY = true, constZ = true;
        float cx = 0f, cy = 0f, cz = 0f;
        for (int v = 0; v < 6; v++) {
            int s = v * 5;
            float x = verts[s], y = verts[s + 1], z = verts[s + 2];
            if (x != x0) constX = false;
            if (y != y0) constY = false;
            if (z != z0) constZ = false;
            cx += x; cy += y; cz += z;
        }
        cx /= 6f; cy /= 6f; cz /= 6f;
        int axis = constX ? 0 : constY ? 1 : constZ ? 2 : -1;
        if (axis < 0) return -1;

        final float EPS = 0.02f;
        float[] lo = { cx, cy, cz }, hi = { cx, cy, cz };
        lo[axis] -= EPS;
        hi[axis] += EPS;
        boolean loSolid = false, hiSolid = false;
        for (AABB box : type.getShape().collisionBoxes(state)) {
            if (box.minX < lo[0] && lo[0] < box.maxX
                    && box.minY < lo[1] && lo[1] < box.maxY
                    && box.minZ < lo[2] && lo[2] < box.maxZ) loSolid = true;
            if (box.minX < hi[0] && hi[0] < box.maxX
                    && box.minY < hi[1] && hi[1] < box.maxY
                    && box.minZ < hi[2] && hi[2] < box.maxZ) hiSolid = true;
        }
        boolean towardLo = (loSolid == hiSolid) || !loSolid;
        switch (axis) {
            case 0:  return towardLo ? 2 : 3; // LEFT  / RIGHT
            case 1:  return towardLo ? 1 : 0; // BOTTOM / TOP
            default: return towardLo ? 4 : 5; // FRONT / BACK
        }
    }

    private void emitModelQuad(Ctx ctx, Batch b, float[] verts, float lx0, float ly0, float lz0,
                               int wx, int wy, int wz,
                               int cullFace, float topOffset, BlockType type, Texture tex) {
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
            float ao = (useAO ? FaceRenderer.vertexAO(ctx, gx, gy, gz, cullFace, lx, ly, lz) : 1f) * shade;
            int p = b.size;
            float py = ly + ly0 + (ly > 0.99f ? topOffset : 0f);
            if (py < b.minY) b.minY = py;
            if (py > b.maxY) b.maxY = py;
            putU16(b.data, p,      quant16((verts[src] + lx0) * (1f / 16f)));
            putU16(b.data, p + 2,  quant16(py * (1f / 512f)));
            putU16(b.data, p + 4,  quant16((verts[src + 2] + lz0) * (1f / 16f)));
            putU16(b.data, p + 6,  quant16(verts[src + 3]));
            putU16(b.data, p + 8,  quant16(verts[src + 4]));
            putU16(b.data, p + 10, (int) layer); // raw array-layer index
            b.data[p + 12] = (byte) quant8(ao);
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
	
    private static float liquidFlowAngle(Ctx ctx, int x, int y, int z, long state, BlockType type) {
        int level = BlockState.waterLevel(state);
        int fx = 0, fz = 0, ox = 0, oz = 0, ux = 0, uz = 0;
        for (int face = 2; face <= 5; face++) {
            long ns = ctx.neighbor(x, y, z, face);
            BlockType nt = BlockType.fromId(BlockState.typeId(ns));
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
