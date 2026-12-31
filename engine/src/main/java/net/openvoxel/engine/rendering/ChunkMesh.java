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
    int chunkX,chunkZ;
    long residentBytes;
    long[] occluders = OccluderFaces.EMPTY;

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

    public boolean hasGeometry() { return !opaqueBatches.isEmpty() || !cutoutBatches.isEmpty() || !transBatches.isEmpty(); }

    public boolean hasTranslucent() { return !transBatches.isEmpty(); }
    public boolean hasCutout() { return !cutoutBatches.isEmpty(); }

    /** Opaque batches, for the renderer's multi-draw batching. */
    List<Batch> opaqueBatches() { return opaqueBatches; }
    /** Cutout batches (alpha-tested foliage), drawn in their own pass. */
    List<Batch> cutoutBatches() { return cutoutBatches; }
    /** Translucent batches, for the renderer's multi-draw batching. */
    List<Batch> transBatches() { return transBatches; }

    // Both backends consume/copy upload data before returning. One
    // reusable staging buffer is enough; the old 16 x 2MB ring retained
    // tens of MB and grew separately for every slot.
    private static final ThreadLocal<java.nio.ByteBuffer> staging = new ThreadLocal<>();
    private static java.nio.ByteBuffer stagingFit(int n) {
        java.nio.ByteBuffer buf = staging.get();
        if (buf == null || buf.capacity() < n) {
            int cap = 65536;
            while (cap < n) cap <<= 1;
            if (buf != null) org.lwjgl.system.MemoryUtil.memFree(buf);
            buf = org.lwjgl.system.MemoryUtil.memAlloc(cap);
            staging.set(buf);
        }
        return buf;
    }
    static void disposeStaging() {
        java.nio.ByteBuffer buf = staging.get();
        if (buf != null) org.lwjgl.system.MemoryUtil.memFree(buf);
        staging.remove();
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
        Gfx gfx = Gfx.get();
        GfxMesh mesh = gfx.createMesh(PACKED, false);
        boolean success = false;
        try {
            java.nio.ByteBuffer buf = stagingFit(Math.max(byteCount, vertices.idxSize));
            buf.clear();
            buf.put(vertices.data, 0, byteCount).flip();
            gfx.uploadMeshData(mesh, buf, byteCount);
            if (vertices.idxSize > 0) {
                buf.clear();
                buf.put(vertices.idx, 0, vertices.idxSize).flip();
                gfx.uploadIndexData(mesh, buf, vertices.idxSize / 2);
            }
            batches.add(new Batch(texture, mesh, byteCount / STRIDE));
            RenderStats.addCalls++;
            success = true;
        } finally {
            if (!success) gfx.deleteMesh(mesh);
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
