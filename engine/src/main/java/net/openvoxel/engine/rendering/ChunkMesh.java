package net.openvoxel.engine.rendering;

import java.util.ArrayList;
import java.util.List;

import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.GfxMesh;
import net.openvoxel.engine.gfx.GfxProgram;

/**
 * GPU-side mesh for one chunk. One interleaved VBO per texture batch, in the
 * mesher's packed 16-byte format (pos u16-norm, uv u16-norm, layer u16 raw,
 * ao/sky/block/pad u8-norm — see ChunkMesher). Day/night is a shader
 * uniform, so meshes never need rebuilding for lighting changes.
 */
public class ChunkMesh {
    private static final int STRIDE = ChunkMesher.BYTES_PER_VERTEX;
    /** Packed layout matching the mesher's emit and the shader's read:
     *  pos(3, u16-norm) uv(2, u16-norm) layer(1, u16 raw index)
     *  light(4, u8-norm: ao, skylight, blockLight, pad). */
    static final Gfx.VertexLayout PACKED = new Gfx.VertexLayout(
            new int[]{3, 2, 1, 4},
            new int[]{Gfx.VertexLayout.T_USHORT_NORM, Gfx.VertexLayout.T_USHORT_NORM,
                    Gfx.VertexLayout.T_USHORT_NORM, Gfx.VertexLayout.T_UBYTE_NORM});
    private static long lastSlowAddNanos;

    private static final class Batch {
        final Texture texture;
        final GfxMesh mesh;
        final int vertexCount;
        Batch(Texture texture, GfxMesh mesh, int vertexCount) {
            this.texture = texture;
            this.mesh = mesh;
            this.vertexCount = vertexCount;
        }
    }

    private final List<Batch> opaqueBatches = new ArrayList<>(4);
    private final List<Batch> transBatches  = new ArrayList<>(2);

    /** Chunk-local Y bounds of the geometry (set from the mesher's result).
     *  Conservative full-column defaults until set — used to tighten the
     *  renderer's frustum test. */
    private float minY = 0f;
    private float maxY = net.openvoxel.engine.world.Chunk.HEIGHT;

    /** Chunk blockVersion the uploaded mesh was built from (diagnostics:
     *  comparing against the live chunk version spots stale meshes). */
    public int blockVersionAtBuild = -1;

    public void setBounds(float minY, float maxY) {
        this.minY = minY;
        this.maxY = maxY;
    }

    public float minY() { return minY; }
    public float maxY() { return maxY; }

    /** True when this chunk has any translucent geometry — lets the
     *  translucent pass skip most chunks before the frustum test. */
    public boolean hasTranslucent() { return !transBatches.isEmpty(); }

    /** Rotating ring of staging buffers for uploads. Persistent on purpose:
     *  a fresh direct buffer per upload becomes garbage the moment add()
     *  returns, and some drivers (Intel threaded optimization) read the
     *  source buffer asynchronously AFTER glBufferData returns — GC freeing
     *  it mid-read crashes the driver (EXCEPTION_ACCESS_VIOLATION in
     *  igxehpgicd64.dll).
     *
     *  The RING is just as necessary as persistence: the same deferred read
     *  also means the driver may still be COPYING staging when the next
     *  batch overwrites it. That race was invisible when a chunk upload was
     *  one glBufferData of vertices; indexed meshes made it two per batch
     *  (verts + indices), and an EBO clobbered by the next batch's vertex
     *  bytes produces garbage u16 indices — giant stretched triangles,
     *  invisible blocks, broken face culling, water vanishing in random
     *  chunks. With 16 slots a buffer isn't reused until 15 later uploads
     *  (and dozens of intervening GL calls) have given the driver ample
     *  time to finish its copy. */
    // Thread-local: uploads happen on the render thread today, but a
    // second renderer or off-thread upload would race a shared static.
    // Thread-local keeps the persistent-buffer driver workaround (see
    // comment above) while making cross-thread use safe.
    private static final int STAGING_RING = 16;
    private static final ThreadLocal<java.nio.ByteBuffer[]> staging =
            ThreadLocal.withInitial(() -> new java.nio.ByteBuffer[STAGING_RING]);
    private static final ThreadLocal<int[]> stagingSlot =
            ThreadLocal.withInitial(() -> new int[1]);

    /** Returns the next ring buffer, grown to fit n bytes (contents lost). */
    private static java.nio.ByteBuffer stagingFit(int n) {
        java.nio.ByteBuffer[] ring = staging.get();
        int[] slot = stagingSlot.get();
        java.nio.ByteBuffer buf = ring[slot[0]];
        if (buf == null) {
            // 2 MB: packed meshes are 2.25x smaller than the old float
            // format, so 2 MB covers realistic merged chunks (old worst
            // case ~1.3 MB -> ~0.6 MB packed) without a mid-drain malloc.
            buf = org.lwjgl.BufferUtils.createByteBuffer(1 << 21);
            ring[slot[0]] = buf;
        }
        if (buf.capacity() < n) {
            int cap = buf.capacity();
            while (cap < n) cap <<= 1;
            buf = org.lwjgl.BufferUtils.createByteBuffer(cap);
            ring[slot[0]] = buf;
        }
        slot[0] = (slot[0] + 1) & (STAGING_RING - 1);
        return buf;
    }

    private GfxProgram program;

    public void setProgram(GfxProgram program) {
        if (this.program != program) {
            // New GL program: its uniform state is fresh — the frame-offset
            // memo below must not skip the first set.
            lastFrameOffset = Float.NaN;
        }
        this.program = program;
    }

    public void addOpaque(Texture texture, ChunkMesher.Verts vertices) {
        add(opaqueBatches, texture, vertices);
    }

    public void addTranslucent(Texture texture, ChunkMesher.Verts vertices) {
        add(transBatches, texture, vertices);
    }

    private void add(List<Batch> batches, Texture texture, ChunkMesher.Verts vertices) {
        if (vertices == null || vertices.size == 0) return;
        int byteCount = vertices.size;
        long tw0 = System.nanoTime();
        float innerPre = RenderStats.drainAllocMs + RenderStats.drainAttribMs
                + RenderStats.drainSubMs;
        float allocPre = RenderStats.drainAllocMs;
        float attribPre = RenderStats.drainAttribMs;
        float subPre = RenderStats.drainSubMs;
        // Chunk batches are write-once: a remesh builds a whole new ChunkMesh,
        // this buffer is never re-uploaded. STATIC_DRAW lets the driver pick
        // device-local memory; DYNAMIC_DRAW forced big merged batches through
        // a slow allocation path (~1ms+ per upload on Intel GL).
        long t0 = System.nanoTime();
        GfxMesh mesh = Gfx.get().createMesh(PACKED, false);
        float createMs = (System.nanoTime() - t0) / 1_000_000f;
        RenderStats.drainCreateMs += createMs;
        if (createMs > RenderStats.drainCreateMaxMs) RenderStats.drainCreateMaxMs = createMs;
        t0 = System.nanoTime();
        var buf = stagingFit(byteCount);
        buf.clear();
        buf.put(vertices.data, 0, byteCount).flip();
        float copyMs = (System.nanoTime() - t0) / 1_000_000f;
        RenderStats.drainCopyMs += copyMs;
        if (copyMs > RenderStats.drainCopyMaxMs) RenderStats.drainCopyMaxMs = copyMs;
        long tu0 = System.nanoTime();
        Gfx.get().uploadMeshData(mesh, buf, byteCount);
        if (vertices.idxSize > 0) {
            // Indexed batch: attach the u16 element buffer (idxSize bytes
            // = idxSize/2 indices). Same staging buffer — indices are
            // always smaller than the vertex data, so it already fits.
            buf.clear();
            buf.put(vertices.idx, 0, vertices.idxSize).flip();
            Gfx.get().uploadIndexData(mesh, buf, vertices.idxSize / 2);
        }
        float uploadMs = (System.nanoTime() - tu0) / 1_000_000f;
        RenderStats.drainUploadWholeMs += uploadMs;
        if (uploadMs > RenderStats.drainUploadWholeMaxMs) RenderStats.drainUploadWholeMaxMs = uploadMs;
        long tb0 = System.nanoTime();
        batches.add(new Batch(texture, mesh, byteCount / STRIDE));
        float bAddMs = (System.nanoTime() - tb0) / 1_000_000f;
        RenderStats.drainBAddMs += bAddMs;
        if (bAddMs > RenderStats.drainBAddMaxMs) RenderStats.drainBAddMaxMs = bAddMs;
        // Whole-call accounting: whole - (create+copy+alloc+attrib+sub) is
        // the per-batch residual. If it spikes, the time is in the glue code
        // between the probes (map iteration, JNI transitions, driver
        // queue-full blocks landing on unprobed calls).
        float innerPost = RenderStats.drainAllocMs + RenderStats.drainAttribMs
                + RenderStats.drainSubMs;
        float whole = (System.nanoTime() - tw0) / 1_000_000f;
        float resid = whole - createMs - copyMs - (innerPost - innerPre);
        RenderStats.addCalls++;
        RenderStats.drainAddWholeMs += whole;
        if (whole > RenderStats.drainAddWholeMaxMs) RenderStats.drainAddWholeMaxMs = whole;
        if (resid > RenderStats.drainAddResidMaxMs) RenderStats.drainAddResidMaxMs = resid;
        // One slow batch tells the whole story — log its exact split, throttled.
        if (whole > 3f && System.nanoTime() - lastSlowAddNanos > 1_000_000_000L) {
            lastSlowAddNanos = System.nanoTime();
            RenderStats.log("SLOW-ADD whole=" + String.format("%.2f", whole)
                    + " create=" + String.format("%.2f", createMs)
                    + " copy=" + String.format("%.2f", copyMs)
                    + " upload=" + String.format("%.2f", uploadMs)
                    + " (alloc/attrib/sub " + String.format("%.2f/%.2f/%.2f",
                            RenderStats.drainAllocMs, RenderStats.drainAttribMs, RenderStats.drainSubMs)
                    + " deltas " + String.format("%.2f/%.2f/%.2f",
                            RenderStats.drainAllocMs - allocPre, RenderStats.drainAttribMs - attribPre,
                            RenderStats.drainSubMs - subPre)
                    + ") bAdd=" + String.format("%.2f", bAddMs)
                    + " resid=" + String.format("%.2f", resid)
                    + " bytes=" + byteCount + " idxBytes=" + vertices.idxSize);
        }
    }

    private void bindForDraw(Texture tex) {
        if (tex == BlockTextureArray.ARRAY) {
            // Merged static batch: every 16x16 face texture is a layer in
            // the shared array; the per-vertex layer picks the tile.
            BlockTextureArray.ARRAY.bind();
            setFrameUniforms(0f);
        } else if (tex instanceof AnimatedTexture) {
            // Animated batch (liquids): its own native-size array, one layer
            // per frame; the current frame is the offset uniform.
            ((AnimatedTexture) tex).bindArray();
            setFrameUniforms(((AnimatedTexture) tex).getFrameOffset());
        } else {
            // Unlayered fallback (shouldn't happen for block faces).
            tex.bind(); // unit 0
            setFrameUniforms(0f);
        }
    }

    // Memoized: uFrameOffset is ONE uniform slot shared by every batch of
    // the program, so the memo must track the last value ISSUED — not
    // per-texture values. (A per-texture memo skipped re-issuing 0 after
    // an animated batch clobbered the slot, shifting every static face's
    // layer index — ground "cycling" through the atlas.) The 0->N->0
    // thrash on mixed chunks is real state change, not waste.
    private static float lastFrameOffset = Float.NaN;

    private void setFrameUniforms(float off) {
        if (off == lastFrameOffset) {
            RenderStats.uniSkipped++;
            return;
        }
        Gfx.get().uniform1f(program, "uFrameOffset", off);
        RenderStats.uniIssued++;
        lastFrameOffset = off;
    }

    public void drawOpaque() {
        drawBatches(opaqueBatches, false);
    }

    public void drawTranslucent() {
        if (transBatches.isEmpty() || program == null) return;

        // Blend + polygon offset are set ONCE per pass by Renderer.drawPass —
        // toggling them per chunk was 4 real GL state changes per translucent
        // chunk, mid-pass, which thrashed the driver's command batching.
        // Depth-write stays ON for translucent geometry (see drawPass): the
        // nearest translucent face wins per pixel and interior far faces
        // z-reject. Glass faces sit exactly on the block boundary plane —
        // coplanar with a neighboring slab/stair's opaque face, where equal
        // depths z-fight; the pass-level negative polygon offset pulls
        // translucent depth slightly toward the camera so the winner is
        // consistent.
        drawBatches(transBatches, true);
    }

    private void drawBatches(List<Batch> batches, boolean trans) {
        if (batches.isEmpty() || program == null) return;

        for (Batch b : batches) {
            if (b.vertexCount <= 0) continue;

            if (trans) RenderStats.transDraws++; else RenderStats.drawCalls++;
            bindForDraw(b.texture);
            Gfx.get().drawMesh(b.mesh, false);
        }
    }

    public void delete() {
        for (Batch b : opaqueBatches) Gfx.get().deleteMesh(b.mesh);
        for (Batch b : transBatches)  Gfx.get().deleteMesh(b.mesh);
        opaqueBatches.clear();
        transBatches.clear();
    }
}
