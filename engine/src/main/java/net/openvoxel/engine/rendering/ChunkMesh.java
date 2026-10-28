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
    private static final int STRIDE = 8 * Float.BYTES;
    /** pos(3) uv(2) ao(1) skylight(1) blocklight(1) — matches the layout
     *  the mesher emits and the shader reads. */
    private static final int[] LAYOUT = {3, 2, 1, 1, 1};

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
            // 1 MB: big enough for any realistic chunk batch, so the buffer
            // never grows (a mid-generation realloc = a direct-memory malloc
            // on the render thread, which can block on GC).
            ThreadLocal.withInitial(() -> org.lwjgl.BufferUtils.createFloatBuffer(1 << 18));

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
            lastFrameScale = Float.NaN;
        }
        this.program = program;
    }

    public void addOpaque(Texture texture, float[] vertices) {
        add(opaqueBatches, texture, vertices);
    }

    public void addTranslucent(Texture texture, float[] vertices) {
        add(transBatches, texture, vertices);
    }

    private void add(List<Batch> batches, Texture texture, float[] vertices) {
        if (vertices == null || vertices.length == 0) return;
        int floatCount = vertices.length;
        GfxMesh mesh = Gfx.get().createMesh(LAYOUT, true);
        var buf = stagingFit(floatCount);
        buf.clear();
        buf.put(vertices, 0, floatCount).flip();
        Gfx.get().uploadMeshData(mesh, buf, floatCount);
        batches.add(new Batch(texture, mesh, floatCount / 8));
    }

    private void bindForDraw(Texture tex) {
        tex.bind(); // unit 0
        if (tex instanceof AnimatedTexture) {
            AnimatedTexture animTex = (AnimatedTexture) tex;
            setFrameUniforms(animTex.getFrameOffset(), animTex.getFrameScale());
        } else {
            setFrameUniforms(0f, 1f);
        }
    }

    // Memoized: these two uniforms were set per batch per chunk per frame
    // (thousands of redundant glUniform calls); most batches are static
    // (0/1) so the memo skips nearly all of them.
    private static float lastFrameOffset = Float.NaN;
    private static float lastFrameScale = Float.NaN;

    private void setFrameUniforms(float off, float scl) {
        if (off == lastFrameOffset && scl == lastFrameScale) {
            RenderStats.uniSkipped++;
            return;
        }
        Gfx.get().uniform1f(program, "uFrameOffset", off);
        Gfx.get().uniform1f(program, "uFrameScale", scl);
        RenderStats.uniIssued++;
        lastFrameOffset = off;
        lastFrameScale = scl;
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
