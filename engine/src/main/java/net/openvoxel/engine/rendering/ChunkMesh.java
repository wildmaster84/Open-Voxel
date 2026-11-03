package net.openvoxel.engine.rendering;

import java.util.ArrayList;
import java.util.List;

import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.GfxMesh;
import net.openvoxel.engine.gfx.GfxProgram;

/**
 * GPU-side mesh for one chunk. One interleaved VBO per texture batch:
 * x,y,z, u,v, ao, skylight, blockLight (8 floats per vertex). Day/night is a
 * shader uniform, so meshes never need rebuilding for lighting changes.
 */
public class ChunkMesh {
    private static final int STRIDE = 9 * Float.BYTES;
    /** pos(3) uv(2) layer(1) ao(1) skylight(1) blocklight(1) — matches the
     *  layout the mesher emits and the shader reads. The layer indexes the
     *  shared block texture array (GL_TEXTURE_2D_ARRAY). */
    private static final int[] LAYOUT = {3, 2, 1, 1, 1, 1};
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

    public void setBounds(float minY, float maxY) {
        this.minY = minY;
        this.maxY = maxY;
    }

    public float minY() { return minY; }
    public float maxY() { return maxY; }

    /** True when this chunk has any translucent geometry — lets the
     *  translucent pass skip most chunks before the frustum test. */
    public boolean hasTranslucent() { return !transBatches.isEmpty(); }

    /** Shared staging buffer for uploads. Persistent on purpose: a fresh
     *  direct buffer per upload becomes garbage the moment add() returns,
     *  and some drivers (Intel threaded optimization) read the source
     *  buffer asynchronously AFTER glBufferData returns — GC freeing it
     *  mid-read crashes the driver (EXCEPTION_ACCESS_VIOLATION in
     *  igxehpgicd64.dll). A live static reference can't be freed. */
    // Thread-local: uploads happen on the render thread today, but a
    // second renderer or off-thread upload would race a shared static.
    // Thread-local keeps the persistent-buffer driver workaround (see
    // comment above) while making cross-thread use safe.
    private static final ThreadLocal<java.nio.FloatBuffer> staging =
            // 4 MB: texture-array merging made chunk batches big (one batch
            // per chunk instead of one per texture), so the old 1 MB initial
            // size forced a mid-drain direct-memory malloc on the render
            // thread. 4 MB covers realistic merged chunks without growing.
            ThreadLocal.withInitial(() -> org.lwjgl.BufferUtils.createFloatBuffer(1 << 20));

    /** Grows the shared staging buffer to fit n floats (contents lost). */
    private static java.nio.FloatBuffer stagingFit(int n) {
        java.nio.FloatBuffer buf = staging.get();
        if (buf.capacity() < n) {
            int cap = buf.capacity();
            while (cap < n) cap <<= 1;
            buf = org.lwjgl.BufferUtils.createFloatBuffer(cap);
            staging.set(buf);
        }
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
        int floatCount = vertices.size;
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
        GfxMesh mesh = Gfx.get().createMesh(LAYOUT, false);
        float createMs = (System.nanoTime() - t0) / 1_000_000f;
        RenderStats.drainCreateMs += createMs;
        if (createMs > RenderStats.drainCreateMaxMs) RenderStats.drainCreateMaxMs = createMs;
        t0 = System.nanoTime();
        var buf = stagingFit(floatCount);
        buf.clear();
        buf.put(vertices.data, 0, floatCount).flip();
        float copyMs = (System.nanoTime() - t0) / 1_000_000f;
        RenderStats.drainCopyMs += copyMs;
        if (copyMs > RenderStats.drainCopyMaxMs) RenderStats.drainCopyMaxMs = copyMs;
        long tu0 = System.nanoTime();
        Gfx.get().uploadMeshData(mesh, buf, floatCount);
        float uploadMs = (System.nanoTime() - tu0) / 1_000_000f;
        RenderStats.drainUploadWholeMs += uploadMs;
        if (uploadMs > RenderStats.drainUploadWholeMaxMs) RenderStats.drainUploadWholeMaxMs = uploadMs;
        long tb0 = System.nanoTime();
        batches.add(new Batch(texture, mesh, floatCount / 9));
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
                    + " floats=" + floatCount);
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
