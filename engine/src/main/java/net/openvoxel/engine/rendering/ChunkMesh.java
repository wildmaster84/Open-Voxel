package net.openvoxel.engine.rendering;

import java.util.ArrayList;
import java.util.List;

import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.GfxMesh;
import net.openvoxel.engine.gfx.GfxProgram;

public class ChunkMesh {
    private static final int STRIDE = ChunkMesher.BYTES_PER_VERTEX;

    static final Gfx.VertexLayout PACKED = new Gfx.VertexLayout(
            new int[]{3, 2, 1, 4, 2},
            new int[]{Gfx.VertexLayout.T_USHORT_NORM, Gfx.VertexLayout.T_USHORT_NORM,
                    Gfx.VertexLayout.T_USHORT_NORM, Gfx.VertexLayout.T_UBYTE_NORM,
                    Gfx.VertexLayout.T_USHORT_NORM});
    private static long lastSlowAddNanos;

    static final class Batch {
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
    private final List<Batch> cutoutBatches = new ArrayList<>(2);
    private final List<Batch> transBatches  = new ArrayList<>(2);

    private float minY = 0f;
    private float maxY = net.openvoxel.engine.world.Chunk.HEIGHT;
    public float sortDistSq;

    public int blockVersionAtBuild = -1;

    public void setBounds(float minY, float maxY) {
        this.minY = minY;
        this.maxY = maxY;
    }

    public float minY() { return minY; }
    public float maxY() { return maxY; }
    private boolean solid;
    public void setSolid(boolean s) { solid = s; }
    /** True when the chunk is completely opaque - an occluder for the flood fill. */
    public boolean isSolid() { return solid; }

    public boolean hasTranslucent() { return !transBatches.isEmpty(); }
    public boolean hasCutout() { return !cutoutBatches.isEmpty(); }

    /** Opaque batches, for the renderer's multi-draw batching. */
    List<Batch> opaqueBatches() { return opaqueBatches; }
    /** Cutout batches (alpha-tested foliage), drawn in their own pass. */
    List<Batch> cutoutBatches() { return cutoutBatches; }
    /** Translucent batches, for the renderer's multi-draw batching. */
    List<Batch> transBatches() { return transBatches; }

    private static final int STAGING_RING = 16;
    private static final ThreadLocal<java.nio.ByteBuffer[]> staging =
            ThreadLocal.withInitial(() -> new java.nio.ByteBuffer[STAGING_RING]);
    private static final ThreadLocal<int[]> stagingSlot =
            ThreadLocal.withInitial(() -> new int[1]);

    private static java.nio.ByteBuffer stagingFit(int n) {
        java.nio.ByteBuffer[] ring = staging.get();
        int[] slot = stagingSlot.get();
        java.nio.ByteBuffer buf = ring[slot[0]];
        if (buf == null) {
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
            lastFrameOffset = Float.NaN;
            lastFrameProgram = null;
        }
        this.program = program;
    }

    public void addOpaque(Texture texture, ChunkMesher.Verts vertices) {
        add(opaqueBatches, texture, vertices);
    }

    public void addTranslucent(Texture texture, ChunkMesher.Verts vertices) {
        add(transBatches, texture, vertices);
    }

    public void addCutout(Texture texture, ChunkMesher.Verts vertices) {
        add(cutoutBatches, texture, vertices);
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
        float innerPost = RenderStats.drainAllocMs + RenderStats.drainAttribMs
                + RenderStats.drainSubMs;
        float whole = (System.nanoTime() - tw0) / 1_000_000f;
        float resid = whole - createMs - copyMs - (innerPost - innerPre);
        RenderStats.addCalls++;
        RenderStats.drainAddWholeMs += whole;
        if (whole > RenderStats.drainAddWholeMaxMs) RenderStats.drainAddWholeMaxMs = whole;
        if (resid > RenderStats.drainAddResidMaxMs) RenderStats.drainAddResidMaxMs = resid;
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
            + " fence=" + String.format("%.2f", RenderStats.drainFenceMs)
                    + " bytes=" + byteCount + " idxBytes=" + vertices.idxSize);
        }
    }

    static void bindForDraw(Texture tex, GfxProgram program) {
        if (tex == BlockTextureArray.ARRAY) {
            BlockTextureArray.ARRAY.bind();
            setFrameUniforms(program, 0f);
        } else if (tex instanceof AnimatedTexture) {
            ((AnimatedTexture) tex).bindArray();
            setFrameUniforms(program, ((AnimatedTexture) tex).getFrameOffset());
        } else {
            tex.bind(); // unit 0
            setFrameUniforms(program, 0f);
        }
    }

    /** Cache keyed by PROGRAM: uFrameOffset is per-program state, and the
     *  opaque/cutout/translucent passes use different programs, so a single
     *  shared cache value would skip the write and leave the other program
     *  with a stale offset (leaves drawn with water's animated layer). */
    private static GfxProgram lastFrameProgram;
    private static float lastFrameOffset = Float.NaN;

    static void setFrameUniforms(GfxProgram program, float off) {
        if (program == lastFrameProgram && off == lastFrameOffset) {
            RenderStats.uniSkipped++;
            return;
        }
        Gfx.get().uniform1f(program, "uFrameOffset", off);
        RenderStats.uniIssued++;
        lastFrameProgram = program;
        lastFrameOffset = off;
    }

    public void drawOpaque() {
        drawBatches(opaqueBatches, false);
    }

    public void drawTranslucent() {
        if (transBatches.isEmpty() || program == null) return;

        drawBatches(transBatches, true);
    }

    private void drawBatches(List<Batch> batches, boolean trans) {
        if (batches.isEmpty() || program == null) return;

        for (Batch b : batches) {
            if (b.vertexCount <= 0) continue;

            if (trans) RenderStats.transDraws++; else RenderStats.drawCalls++;
        bindForDraw(b.texture, program);
            Gfx.get().drawMesh(b.mesh, false);
        }
    }

    public void delete() {
        for (Batch b : opaqueBatches) Gfx.get().deleteMesh(b.mesh);
        for (Batch b : cutoutBatches) Gfx.get().deleteMesh(b.mesh);
        for (Batch b : transBatches)  Gfx.get().deleteMesh(b.mesh);
        opaqueBatches.clear();
        cutoutBatches.clear();
        transBatches.clear();
    }
}
