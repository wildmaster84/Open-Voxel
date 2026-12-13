package net.openvoxel.engine.rendering;

import net.openvoxel.engine.light.LightEngine;
import net.openvoxel.engine.physics.PhysicsEngine.AABB;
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

/**
 * Single-pass chunk mesher. Emits vertices (x,y,z,u,v,ao,skylight) per texture
 * batch, driven entirely by BlockType properties — no per-block special cases.
 *
 * Skylight is baked day-INDEPENDENT (0..1); the shader applies the day/night
 * factor as a uniform, so the time of day never forces a remesh.
 */
public final class ChunkMesher {
    /** Packed vertex: pos 3xu16-norm (x,z /16, y /512), uv 2xu16-norm,
     *  layer 1xu16 raw index, ao/sky/block/pad 4xu8-norm = 16 bytes.
     *  The shader (CHUNK_VERT) rescales. 2.25x smaller than the old
     *  9-float layout — less VRAM, faster uploads. */
    static final int BYTES_PER_VERTEX = 16;
    /** ushort indices can address at most 65535 vertices; leave headroom
     *  for one quad's worth when deciding to split a batch. */
    private static final int MAX_BATCH_VERTS = 65535 - 6;

    /** Fixed directional face shading (MC values): baked into the AO channel
     *  so the vertex format and shader stay unchanged. Interior/cross quads
     *  (face == -1) get 1.0 — no directional bias. */
    private static final float[] FACE_SHADE = { 1.0f, 0.5f, 0.6f, 0.6f, 0.8f, 0.8f };
    private static float faceShade(int face) {
        return (face >= 0 && face < 6) ? FACE_SHADE[face] : 1.0f;
    }

    // ---- packed-vertex helpers (little-endian) ----
    /** t in [0,1] -> 0..65535, clamped. */
    private static int quant16(float t) {
        int q = Math.round(t * 65535f);
        return q < 0 ? 0 : (q > 65535 ? 65535 : q);
    }
    /** t in [0,1] -> 0..255, clamped. */
    private static int quant8(float t) {
        int q = Math.round(t * 255f);
        return q < 0 ? 0 : (q > 255 ? 255 : q);
    }
    private static void putU16(byte[] d, int p, int v) {
        d[p] = (byte) v;
        d[p + 1] = (byte) (v >>> 8);
    }
    /** Which of the 6 incoming strip verts are unique, in write order. */
    private static final int[] DEDUP_VERTS = {0, 1, 2, 5};

    /** Vertex batch: a pooled CAPACITY array plus the live float count.
     *  Consumers must read {@code size}, never {@code data.length} — the
     *  array is bucket-rounded and can be up to ~1.5x oversized. */
    public static final class Verts {
        public final byte[] data;
        public final int size;
        /** Packed u16 indices (LE), idxSize bytes; 0 = non-indexed batch. */
        public final byte[] idx;
        public final int idxSize;
        /** Y bounds of the emitted geometry (chunk-local), tracked during
         *  emit — the renderer's frustum test rejects empty vertical spans
         *  (caves, sky) without scanning vertex bytes. */
        public final float minY;
        public final float maxY;
        Verts(byte[] data, int size, byte[] idx, int idxSize, float minY, float maxY) {
            this.data = data; this.size = size; this.idx = idx; this.idxSize = idxSize;
            this.minY = minY; this.maxY = maxY;
        }
    }

    /** Capacity-bucketed byte[] pool. Meshing churns hundreds of MB of
     *  vertex arrays per load storm; all of it became garbage right after
     *  GPU upload and drove multi-ms GC pauses mid-frame (JFR: ~350 MB/s of
     *  float[] churn). The mesher borrows, the renderer's drain returns
     *  arrays after upload. Keyed by bucketed CAPACITY (1024 * 1.5^k), not
     *  exact length — the old exact-length pool never matched twice (final
     *  mesh sizes are unique per chunk), so it was a 64 MB detour to the GC
     *  and every takeArray still allocated. Lengths handed to consumers
     *  travel in {@link Verts#size}. */
    private static final java.util.concurrent.ConcurrentHashMap<Integer,
            java.util.concurrent.ConcurrentLinkedQueue<byte[]>> ARRAY_POOL =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final int POOL_PER_LENGTH = 8;
    private static final long POOL_MAX_BYTES = 64L << 20;
    private static final java.util.concurrent.atomic.AtomicLong poolBytes =
            new java.util.concurrent.atomic.AtomicLong();

    /** Rounds a request up to the pool's geometric bucket grid. All pooled
     *  arrays are born here, so every released length is already a bucket. */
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
            return; // pool full — let GC take it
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

    /** Returns a Result's vertex arrays to the pool. Call after the GPU
     *  upload (or when dropping a stale mesh) — arrays must not be
     *  referenced afterwards. */
    public static void releaseMeshArrays(Result r) {
        for (Piece p : r.opaque) { releaseArray(p.verts.data); releaseArray(p.verts.idx); }
        for (Piece p : r.translucent) { releaseArray(p.verts.data); releaseArray(p.verts.idx); }
    }

    /** One uploaded batch: a texture plus its vertex/index data. A texture
     *  can hold several pieces when a batch split at MAX_BATCH_VERTS. */
    public static final class Piece {
        public final Texture texture;
        public final Verts verts;
        Piece(Texture texture, Verts verts) { this.texture = texture; this.verts = verts; }
    }

    /** One growable vertex buffer per texture. */
    private static final class Batch {
        final Texture texture;
        byte[] data = takeArray(256 * 6 * BYTES_PER_VERTEX);
        int size;
        byte[] idx = takeArray(256 * 12); // 6 u16 indices per quad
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
            // Hand over the capacity array AS-IS: no exact-size copy (that
            // copy was the pool miss generator — every final size unique)
            // and no release; the renderer returns the array after upload.
            Verts v = new Verts(data, size, idx, idxSize, minY, maxY);
            data = null; idx = null; // batch is done — a second toVerts() fails loudly
            return v;
        }
    }

    /** Result of meshing one chunk: opaque + translucent vertex batches per texture. */
    public static final class Result {
        public final List<Piece> opaque;
        public final List<Piece> translucent;
        /** Skylight versions of the 4 neighbor chunks at mesh time (-1 if unloaded). */
        public final int[] neighborLightVersions = new int[4];
        /** Block versions of the 4 neighbor chunks at mesh time (-1 if
         *  unloaded). Face culling reads neighbor BLOCKS, and liquid settles
         *  (flowing -> source) change blocks without touching skylight — a
         *  light-only check leaves stale side faces at chunk borders when a
         *  neighbor re-arrives with same-light but different-block data. */
        public final int[] neighborBlockVersions = new int[4];
        /** Chunk blockVersion at mesh start; renderer drops meshes built from
         *  older block data than what's now in the chunk (stale in-flight meshes). */
        public final int blockVersionAtBuild;
        /** Chunk-local Y bounds of all emitted geometry; lets the renderer's
         *  frustum test reject empty vertical spans (caves, sky) cheaply. */
        public final float minY;
        public final float maxY;
        Result(List<Piece> opaque, List<Piece> translucent,
               int[] neighborLightVersions, int[] neighborBlockVersions,
               int blockVersionAtBuild, float minY, float maxY) {
            this.opaque = opaque;
            this.translucent = translucent;
            System.arraycopy(neighborLightVersions, 0, this.neighborLightVersions, 0, 4);
            System.arraycopy(neighborBlockVersions, 0, this.neighborBlockVersions, 0, 4);
            this.blockVersionAtBuild = blockVersionAtBuild;
            this.minY = minY;
            this.maxY = maxY;
        }
    }

    private static final int[][] NB = {{0,-1},{0,1},{-1,0},{1,0}};

    private final World world;
    private final LightEngine lightEngine;

    private static final long AIR_STATE = BlockState.make(BlockType.AIR.getId());

    /** Per-mesh neighborhood context: the 3x3 chunk grid resolved ONCE,
     *  so hot probe paths (face culling, AO's 3 probes/vertex, light
     *  sampling, stair corners, liquid-above checks) index a chunk
     * directly instead of paying the world's chunk-map hash per probe —
     * tens of thousands of hash lookups per surface chunk otherwise.
     * 3x3, not +: AO corner probes at chunk corners cross into DIAGONAL
     * neighbors. Probes never reach beyond the ring; the fallback keeps
     * the contract total anyway. */
    private final class Ctx implements FaceRenderer.StateProbe {
        final int cx, cz, baseX, baseZ;
        final Chunk[] n9 = new Chunk[9]; // (dx+1)*3 + (dz+1); [4] = self
        Ctx(int cx, int cz, Chunk self) {
            this.cx = cx; this.cz = cz;
            this.baseX = cx * Chunk.SIZE; this.baseZ = cz * Chunk.SIZE;
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++)
                    n9[(dx + 1) * 3 + (dz + 1)] =
                            (dx == 0 && dz == 0) ? self
                                    : world.getChunkIfLoaded(cx + dx, cz + dz);
        }
        /** Chunk for world x/z: ring grid first, world fallback beyond. */
        private Chunk chunkAt(int wx, int wz) {
            int dx = (wx >> 4) - cx, dz = (wz >> 4) - cz;
            if (dx >= -1 && dx <= 1 && dz >= -1 && dz <= 1)
                return n9[(dx + 1) * 3 + (dz + 1)];
            return world.getChunkIfLoaded(wx >> 4, wz >> 4);
        }
        /** State at world coords; AIR outside height/missing chunks. */
        @Override public long at(int wx, int wy, int wz) {
            if (wy < 0 || wy >= Chunk.HEIGHT) return AIR_STATE;
            Chunk c = chunkAt(wx, wz);
            return c == null ? AIR_STATE : c.getState(wx & 15, wy, wz & 15);
        }
        /** Neighbor state from CHUNK-LOCAL coords (may be -1..16). */
        long neighbor(int x, int y, int z, int face) {
            int[] dir = FaceDirection.get(face);
            int ny = y + dir[1];
            if (ny < 0 || ny >= Chunk.HEIGHT) return AIR_STATE;
            return at(baseX + x + dir[0], ny, baseZ + z + dir[2]);
        }
        boolean isLiquidAt(int wx, int wy, int wz) {
            return BlockType.fromId(BlockState.typeId(at(wx, wy, wz))).isLiquid();
        }
        /** Day-independent skylight 0..1 — identical to
         *  LightEngine.sampleSkyLight01(world, ..., 1.0f). */
        float sky01(int wx, int wy, int wz) {
            if (wy < 0 || wy >= Chunk.HEIGHT) return 0f;
            Chunk c = chunkAt(wx, wz);
            if (c == null) return 0f;
            int level = c.getSkyLight(wx & 15, wy, wz & 15) & 0xFF;
            return level <= 0 ? 0f : level / 15f;
        }
        /** 0..1 block light — identical to sampleBlockLight01. */
        float block01(int wx, int wy, int wz) {
            if (wy < 0 || wy >= Chunk.HEIGHT) return 0f;
            Chunk c = chunkAt(wx, wz);
            if (c == null) return 0f;
            int level = c.getBlockLight(wx & 15, wy, wz & 15) & 0xFF;
            return level <= 0 ? 0f : level / 15f;
        }
        /** Stair quad set with MC-style corner resolution (see StairCorners). */
        float[][] cornerStairQuads(int x, int y, int z, long state) {
            return ChunkMesher.cornerStairQuads(face -> neighbor(x, y, z, (int) face), state);
        }
    }

    /** Corner-stair quads via an explicit neighbor probe. */
    static float[][] cornerStairQuads(java.util.function.LongUnaryOperator nbr, long state) {
        int[] ks = StairCorners.resolve(nbr, state);
        List<float[]> quads = FaceRenderer.stairQuadsState(
                BlockState.stairsFacing(state), BlockState.stairsUpside(state), ks[0], ks[1]);
        float[][] out = new float[quads.size()][];
        for (int i = 0; i < quads.size(); i++) out[i] = quads.get(i);
        return out;
    }

    /** Test entry (StairCornerTest): same resolution against a live world. */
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

    /** Reused per mesh thread: the batch maps are cleared at mesh start,
     *  not reallocated (mesh storms churned them at chunk-arrival rate). */
    private static final ThreadLocal<Map<Texture, Batch>> TL_OPAQUE =
            ThreadLocal.withInitial(() -> new HashMap<>(16));
    private static final ThreadLocal<Map<Texture, Batch>> TL_TRANS =
            ThreadLocal.withInitial(() -> new HashMap<>(8));
    private static final ThreadLocal<List<Batch>> TL_OV_OPAQUE =
            ThreadLocal.withInitial(() -> new ArrayList<>(0));
    private static final ThreadLocal<List<Batch>> TL_OV_TRANS =
            ThreadLocal.withInitial(() -> new ArrayList<>(0));

    public ChunkMesher(World world, LightEngine lightEngine) {
        this.world = world;
        this.lightEngine = lightEngine;
    }

    /**
     * Builds the mesh for one chunk. Skips air states fast, so tall
     * mostly-air chunks cost little beyond the state reads.
     */
    public Result mesh(int cx, int cz, Chunk chunk) {
        final int blockVersionAtBuild = chunk.blockVersion();
        final Ctx ctx = new Ctx(cx, cz, chunk);

        // Relight only when light inputs changed since the last build of
        // this chunk: its own blocks, or a neighbor's light spreading in
        // (which bumps the neighbor's skylightVersion). A single block edit
        // still relights once — but re-meshing for unrelated reasons no
        // longer re-runs the 131k-cell column scan + BFS floods.
        int lightVersionAtBuild = chunk.lightVersion();
        for (int i = 0; i < 4; i++) {
            Chunk nb = ctx.n9[(NB[i][0] + 1) * 3 + (NB[i][1] + 1)];
            if (nb != null) lightVersionAtBuild += nb.skylightVersion();
        }
        if (lightVersionAtBuild != chunk.lastBuiltLightInputs()) {
            lightEngine.rebuildSkylightForChunk(world, cx, cz, chunk);
            // The rebuild itself bumps this chunk's lightVersion (and can
            // bump a neighbor's skylightVersion), so the pre-rebuild sum is
            // already stale. Recompute AFTER the rebuild and store THAT, or
            // the next mesh sees a "changed" sum and re-runs a
            // confirm-nothing relight.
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
        int missingMask = 0; // bit i set = cardinal neighbor i not streamed yet
        for (int i = 0; i < 4; i++) {
            Chunk nb = ctx.n9[(NB[i][0] + 1) * 3 + (NB[i][1] + 1)];
            neighborBlockVersions[i] = (nb != null) ? nb.blockVersion() : -1;
            if (nb == null) missingMask |= 1 << i;
        }

        Map<Texture, Batch> opaque = TL_OPAQUE.get(); opaque.clear();
        Map<Texture, Batch> trans  = TL_TRANS.get();  trans.clear();
        // Batches closed early by the ushort-index vertex limit; assembled
        // into the result as extra pieces of the same texture.
        List<Batch> opaqueOverflow = TL_OV_OPAQUE.get(); opaqueOverflow.clear();
        List<Batch> transOverflow = TL_OV_TRANS.get();  transOverflow.clear();

        final int baseX = cx * Chunk.SIZE;
        final int baseZ = cz * Chunk.SIZE;

        for (int y = 0; y < Chunk.HEIGHT; y++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int x = 0; x < Chunk.SIZE; x++) {
                    long state = chunk.getState(x, y, z);
                    int tid = BlockState.typeId(state);
                    if (tid == BlockType.AIR.getId()) continue;

                    BlockType type = BlockType.fromId(tid);
                    if (type == BlockType.AIR) continue;

                    // Vertices are chunk-LOCAL (0..16): the renderer places the
                    // mesh with a per-chunk model matrix computed as
                    // (chunkOrigin - cameraPos) in f64 — camera-relative
                    // rendering, so f32 vertex precision never degrades with
                    // distance from origin. Lighting still samples by world
                    // block coords (ints: exact to ±2^31).
                    final int wx = baseX + x, wy = y, wz = baseZ + z;
                    boolean translucentBlock = type.renderLayer() == RenderLayer.TRANSLUCENT;

                    // Liquid surface: lower the top face when no liquid above.
                    float topOffset = 0f;
                    if (type.isLiquid() && !ctx.isLiquidAt(wx, y + 1, wz)
                            && !BlockState.waterFalling(state)) {
                        // Source sits at 0.96; flowing levels step down to
                        // 0.12 at level 7. Falling columns stay full height.
                        topOffset = BlockState.liquidSurfaceHeight(state) - 1f;
                    }

            BlockModel model = type.getModel(state);
                    if (model != null) {
                        // Custom model: emit every quad with its own texture.
                        // noCull models (cross shapes) always draw all quads.
                        Map<Texture, Batch> batchMap = translucentBlock ? trans : opaque;
                        for (int q = 0; q < model.quads.length; q++) {
                            Texture tex = model.textures.length > q ? model.textures[q] : null;
                            if (tex == null) continue;
                            int cullFace = model.noCull ? -1 : faceForQuad(model, q);
                            if (cullFace >= 0 && !shouldDrawFace(type, state, cullFace,
                                    ctx.neighbor(x, y, z, cullFace), missingMask)) continue;
                            Batch b = roomFor(batchMap,
                                    translucentBlock ? transOverflow : opaqueOverflow,
                                    tex, batchMap.get(tex.batchKey()));
                            emitModelQuad(ctx, b, model.quads[q], x, y, z, wx, wy, wz, cullFace, topOffset, type, tex);
                        }
                    } else {
                        // CUBE: six faces, one quad each, culled against the
                        // neighbor. Multi-quad shapes (slabs, stairs): every
                        // quad of the shape, each culled against the neighbor
                        // in its own outward direction — the old face<6 loop
                        // silently truncated stairs to their base slab.
                        // Stairs resolve their corner shape from the two
                        // neighbors along the facing axis (MC rule, derived
                        // at mesh time so no state bits are needed): a
                        // perpendicular stair behind makes an inner corner,
                        // one in front makes an outer corner.
                        BlockShape shape = type.getShape();
                        float[][] quads;
                        int[] quadFaces; // precomputed face per quad (null → geometric scan)
                        if (shape == BlockShape.STAIRS) {
                            // Corner stairs resolve per-instance (MC corner
                            // rule): dynamic quad list, no precomputed table.
                            quads = ctx.cornerStairQuads(x, y, z, state);
                            quadFaces = null;
                        } else {
                            quads = shape.quads(state);
                            quadFaces = shape.faceIndices(state);
                        }
                        Map<Texture, Batch> batchMap = translucentBlock ? trans : opaque;
                        for (int q = 0; q < quads.length; q++) {
                            // Cull face from GEOMETRY, not quad index: a quad
                            // is only cullable when all its verts lie on the
                            // block boundary plane in that direction. Index-
                            // based culling wrongly dropped interior quads —
                            // a slab's mid-height face (y=0.5) vanished when a
                            // solid block sat a cell above/below, and a door's
                            // interior panel face (at 1-T) vanished next to a
                            // solid pillar. The geometric result is constant
                            // per shape, so static tables carry it precomputed
                            // (BlockShape.faceIndices); only dynamic shapes
                            // (corner stairs, models) still scan here.
                            int face = (quadFaces != null) ? quadFaces[q] : faceForQuad(quads[q]);
                            if (face >= 0) {
                                long nState = ctx.neighbor(x, y, z, face);
                                if (!shouldDrawFace(type, state, face, nState, missingMask)) continue;
                            }
                            Texture tex = type.getTextureForFace(face >= 0 ? face : 0, state);
                            if (tex == null) continue;
                            Batch b = roomFor(batchMap,
                                    translucentBlock ? transOverflow : opaqueOverflow,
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
        // Y bounds: tracked per batch during emit — no post-hoc scan over
        // every vertex byte.
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (Piece pc : o) {
            if (pc.verts.minY < minY) minY = pc.verts.minY;
            if (pc.verts.maxY > maxY) maxY = pc.verts.maxY;
        }
        for (Piece pc : t) {
            if (pc.verts.minY < minY) minY = pc.verts.minY;
            if (pc.verts.maxY > maxY) maxY = pc.verts.maxY;
        }
        if (minY > maxY) { minY = 0f; maxY = 0f; } // fully empty chunk
        return new Result(o, t, neighborLightVersions, neighborBlockVersions, blockVersionAtBuild, minY, maxY);
    }

    /** Returns a batch with room for one more quad, splitting (and stashing
     *  the full batch) when a ushort-indexed batch would exceed 65535
     *  vertices. Pathological only (a full-height single-texture shell),
     *  but a silent wrap would scramble the chunk. */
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

    // ---- face culling (property-driven) ----

    /**
     * Cull direction of a model quad, derived from POSITION, not winding:
     * a quad is only cullable when all its verts lie on one block boundary
     * plane (x=0, x=1, y=0, y=1, z=0, z=1). Interior/diagonal quads return
     * -1 (never culled). Winding-based normals break under vertical flips
     * (mirrored geometry inverts the normal), this doesn't.
     */
    private static int faceForQuad(BlockModel model, int q) {
        float[] v = model.quads[q];
        return faceForQuad(v);
    }

    /** Outward face of a shape quad, or -1 for interior quads (stair steps'
     *  vertical faces). Derived from position, not winding. Geometric
     *  fallback for dynamic shapes without a precomputed face table —
     *  static shapes get theirs from BlockShape.faceIndices instead. */
    private static int faceForQuad(float[] v) {
        return FaceRenderer.faceOfQuad(v);
    }

    /** Face-aware culling shared by cube and model paths. Liquid side faces
     *  against the same liquid draw only when this cell's surface is higher —
     *  that's what renders the level steps when flowing. */
    private static boolean shouldDrawFace(BlockType type, long state, int face, long nState, int missingMask) {
        // Liquid side faces toward a NOT-YET-STREAMED neighbor chunk are
        // never drawn. The old air-fallback rendered full-height walls at
        // the streaming rim (visible for as long as the fixup rebuild lagged
        // behind exploration); culling shows a brief gap at the frontier
        // instead, healed by the border fixup when the neighbor arrives.
        // Opaque blocks keep the air-fallback (rim cross-sections hide the
        // void). Face order: 2=-x,3=+x,4=-z,5=+z → NB index 2,3,0,1.
        if (type.isLiquid() && face >= 2
                && (missingMask & (1 << ((face >= 4) ? face - 4 : face))) != 0) {
            return false;
        }
        BlockType nT = BlockType.fromId(BlockState.typeId(nState));
        if (type.isLiquid() && face > 1 && nT == type) {
            // Exception: never draw against a FULL-HEIGHT neighbor (source or
            // falling — both sit at >= LIQUID_SOURCE_SURFACE). The sim marks
            // any submerged cell falling forever, so falling columns persist
            // inside settled water bodies; drawing falling(1.0) vs source
            // (0.96) renders full-height walls inside oceans (MC culls these).
            // Legit step faces (vs flowing levels) and waterfall-vs-air faces
            // are unaffected.
            float nh = BlockState.liquidSurfaceHeight(nState);
            if (nh >= BlockState.LIQUID_SOURCE_SURFACE) return false;
            return BlockState.liquidSurfaceHeight(state) > nh;
        }
        return shouldDrawFace(type, state, nState);
    }

    private static boolean shouldDrawFace(BlockType type, long state, long nState) {
        int nTid = BlockState.typeId(nState);
        if (nTid == BlockType.AIR.getId()) return true;

        BlockType nType = BlockType.fromId(nTid);

        // Foliage (leaves): cull ONLY against a fully-occluding OPAQUE
        // neighbor (e.g. the dirt a leaf block sits on). Leaf-vs-air,
        // leaf-vs-leaf (fancy leaves) and leaf-vs-translucent
        // (water/glass) faces still draw, and leaves never hide neighbors.
        if (type.isFoliage()) {
            return !(nType.getShape().occludes(nState)
                    && nType.renderLayer() != RenderLayer.TRANSLUCENT
                    && !nType.isFoliage());
        }

        // Opaque face against foliage: draw it (leaves are see-through).
        if (nType.isFoliage()) return true;

        if (type.renderLayer() == RenderLayer.TRANSLUCENT) {
            if (nType.renderLayer() != RenderLayer.TRANSLUCENT) {
                // Against opaque-ish neighbors: draw only if the neighbor doesn't occlude
                // (visible through slabs/stairs, hidden against full cubes).
                return !nType.getShape().occludes(nState);
            }
            // Translucent vs translucent:
            if (type.isLiquid()) {
                // Same liquid: no interior faces (level steps handled above);
                // different liquids (water vs lava) DO draw — visible boundary.
                return nType != type && nType.isLiquid();
            }
            return nType.isLiquid();             // glass draws against water (matches old behavior)
        }

        // Opaque face: translucent neighbors (water/glass) never cull it —
        // only a fully opaque, occluding neighbor does.
        if (nType.renderLayer() == RenderLayer.TRANSLUCENT) return true;
        return !nType.getShape().occludes(nState);
    }

    // ---- vertex emission ----

    /** Emits one 6-vertex quad with per-face lighting and AO. Shared by the
     *  cube path and the multi-quad shape path (slabs, stairs). */
    /** lx0/ly0/lz0: chunk-local vertex offset (0..16). wx/wy/wz: world block
     *  coords, used ONLY for light/AO sampling (ints, exact at any distance). */
    private void emitQuad(Ctx ctx, Batch b, BlockType type, long state, float[] verts, int face,
                          float lx0, float ly0, float lz0, int wx, int wy, int wz, float topOffset,
                          Texture tex) {
        // Interior quads (slab underside at mid-height, stair step riser,
        // door panel edge) arrive with face < 0. Classify their facing from
        // the block's own geometry (see interiorFace): light comes from the
        // cell in FRONT of the face and the face gets normal directional
        // shading. Sampling the block's own cell instead made undersides
        // glow — the cell reads as sky-flooded because partial blocks don't
        // occlude light.
        int lightFace = face >= 0 ? face : interiorFace(verts, type, state);
        if (lightFace < 0) lightFace = 0;

        int[] nrm = FaceDirection.get(lightFace);
        int gx = wx + nrm[0], gy = wy + nrm[1], gz = wz + nrm[2];

        float skylight = ctx.sky01(gx, gy, gz);
        float blockLight = ctx.block01(gx, gy, gz);

        // Face arrays are already 6-vertex tri-strips laid out linearly as
        // (c0,c1,c2, c0,c2,c3). Read them verbatim (src = v*5).
        // AO is position-derived (vertexAO):
        // corner indices assume full-block corners, so stair/slab quads with
        // mid-block verts sampled different cells on the shared half-height
        // edge — the visible seam across the two halves of a stair. Position-
        // derived AO gives identical results on full-cube corners, so plain
        // terrain is unchanged.
        float shade = faceShade(lightFace);
        // Foliage skips AO: leaves don't cast AO (isSolidState excludes
        // them), so their own AO is flat 1.0 anyway — skipping saves
        // vertexAO's 18 world.getState probes per quad on the most
        // numerous see-through blocks. Minor visual change on leaves only.
        boolean useAO = type.renderLayer() != RenderLayer.TRANSLUCENT && !type.isFoliage();
        // Sideways logs (and future axis blocks): rotate the bark texture
        // 90 degrees so its grain follows the log's axis. Default face UVs
        // map V to Y on side faces; for a log lying on X or Z the grain must
        // run along that axis instead. Endgrain faces are skipped (their
        // texture is symmetric). Swapping u/v is exactly the 90-degree turn.
        boolean swapUv = false;
        if (type.hasAxis() && face >= 0) {
            int axis = BlockState.logAxis(state);
            if (axis == BlockState.AXIS_X && (face == 0 || face == 1 || face == 4 || face == 5)) {
                swapUv = true; // bark: top/bottom/front/back, grain must run along X
            } else if (axis == BlockState.AXIS_Z && (face == 0 || face == 1 || face == 2 || face == 3)) {
                swapUv = true; // bark: top/bottom/left/right, grain must run along Z
            }
        }
        float layer = layerOf(tex);

        // Face quads arrive as (c0,c1,c2, c0,c2,c3) — verts 3/4 duplicate
        // 0/2, so 4 unique verts + 6 indices suffice (33% fewer vertex
        // shader invocations, and the GPU's post-transform cache fetches
        // each shared corner once). Custom-model quads aren't guaranteed to
        // follow the pattern: verify by exact compare and fall back to
        // 6 verts + 6 linear indices when it doesn't hold.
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
            float ao = (useAO ? FaceRenderer.vertexAO(ctx, gx, gy, gz, lightFace, lx, y, lz) : 1f) * shade;
            // Lowered liquid tops: drop the top verts' V by the same amount so
            // the texture clips at the surface instead of squashing. Side faces
            // only — V maps to Y there (bottom-anchored, seamless across cells).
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
            putU16(b.data, p + 10, (int) layer); // raw array-layer index
            b.data[p + 12] = (byte) quant8(ao);
            b.data[p + 13] = (byte) quant8(skylight);
            b.data[p + 14] = (byte) quant8(blockLight);
            b.data[p + 15] = 0;
            b.size += BYTES_PER_VERTEX;
        }
        if (dedupe) {
            // (c0,c1,c2) + (c0,c2,c3) — same triangles the 6-vert strip drew.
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

    /** Classifies an interior (non-boundary) quad's facing from the block's
     *  own geometry. The quad lies in an axis-aligned plane; its face points
     *  toward the side of that plane NOT occupied by the shape's collision
     *  boxes (e.g. a top slab's underside points DOWN, into its empty half).
     *  Returns a FaceDirection index 0..5, or -1 if non-planar. */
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
        // Face points toward the empty side.
        boolean towardLo = (loSolid == hiSolid) || !loSolid;
        switch (axis) {
            case 0:  return towardLo ? 2 : 3; // LEFT  / RIGHT
            case 1:  return towardLo ? 1 : 0; // BOTTOM / TOP
            default: return towardLo ? 4 : 5; // FRONT / BACK
        }
    }

    /** Emits one model quad (custom geometry) with flat lighting. */
    /**
     * cullFace >= 0: boundary quad of a cullable model — light is sampled in
     * the neighbor cell outside the face, so opaque full-cube
     * models aren't black. cullFace < 0: no-cull model (crosses), light from
     * the block's own cell.
     */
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

        // Boundary quads of cullable models get real per-vertex AO (position-
        // derived, so rotated/flipped variants shade correctly). Interior and
        // no-cull quads stay flat.
        boolean useAO = cullFace >= 0 && type.renderLayer() != RenderLayer.TRANSLUCENT
                && !type.isFoliage(); // foliage AO is flat 1.0 anyway — skip the probes
        float shade = faceShade(cullFace);
        float layer = layerOf(tex);

        // Same dedupe as emitQuad: (c0,c1,c2, c0,c2,c3) → 4 verts + 6
        // indices; model quads that don't follow the pattern (checked by
        // exact compare) fall back to 6 verts + linear indices.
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

    /** Texture-array layer for a face vertex; animated textures emit their
     *  base layer and the shader adds the current-frame offset. Warns once
     *  per texture if a face texture never joined the array (it would sample
     *  the wrong layer — every block texture is expected to be registered). */
    private static float layerOf(Texture tex) {
        int layer = tex.arrayLayerIndex();
        if (layer < 0) {
            System.err.println("[mesher] face texture not in the texture array: " + tex);
            return 0f;
        }
        return layer;
    }

}
