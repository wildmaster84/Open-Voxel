package net.openvoxel.engine.gfx;

import java.nio.ByteBuffer;
import net.openvoxel.engine.world.block.Block;

public interface Gfx {

    static Gfx get() { return GfxFactory.active(); }

    default void setVsync(boolean on) {}

    String backendName();

    boolean beginFrame();

    void endFrame();

    default void dispose() {}

    default String deviceName() { return ""; }
    void viewport(int x, int y, int w, int h);
    void getViewport(int[] out4);
    void setClearColor(float r, float g, float b, float a);
    void clear(boolean color, boolean depth);

    void setBlend(boolean on);
    void setDepthTest(boolean on);
    void setDepthMask(boolean on);
    void setDepthFuncLessOrEqual(boolean lequal);
    void setCullFace(boolean on);
    boolean isCullFaceEnabled();
    void setPolygonOffset(float units, boolean on);
    void setLineWidth(float width);
    boolean isDepthTestEnabled();
    void setScissor(boolean enabled, int x, int y, int w, int h);
    boolean isScissorEnabled();
    void getScissorBox(int[] out4);

    GfxProgram createProgram(String vertexSource, String fragmentSource);
    void useProgram(GfxProgram program);
    void deleteProgram(GfxProgram program);
    void uniform1f(GfxProgram program, String name, float v);
    void uniform1i(GfxProgram program, String name, int v);
    void uniform3f(GfxProgram program, String name, float x, float y, float z);
    void uniform4f(GfxProgram program, String name, float x, float y, float z, float w);
    void uniformMatrix4(GfxProgram program, String name, float[] columnMajor16);
    void uniformMatrix4(GfxProgram program, String name, java.nio.FloatBuffer columnMajor16);

    long createTextureRGBA(int width, int height, ByteBuffer rgbaPixels, boolean nearestFilter);
    void bindTexture(long handle, int unit);
    void deleteTexture(long handle);

    long createTextureArray(int layers, int width, int height);
    void uploadTextureArrayLayer(long handle, int layer, ByteBuffer rgbaPixels, int width, int height);
    void bindTextureArray(long handle, int unit);

    static final class VertexLayout {
        public static final int T_FLOAT = 0;
        public static final int T_USHORT_NORM = 1;
        public static final int T_UBYTE_NORM = 2;

        public final int[] counts;
        public final int[] types;
        public final int strideBytes;

        public final int[] encoded;

        public VertexLayout(int[] counts, int[] types) {
            if (counts.length != types.length)
                throw new IllegalArgumentException("counts/types length mismatch");
            this.counts = counts.clone();
            this.types = types.clone();
            this.encoded = new int[counts.length];
            int stride = 0;
            for (int i = 0; i < counts.length; i++) {
                int c = counts[i], t = types[i];
                if (c < 1 || c > 4) throw new IllegalArgumentException("attrib count " + c);
                stride += c * componentBytes(t);
                this.encoded[i] = (t << 4) | c;
            }
            this.strideBytes = stride;
        }

        public static int componentBytes(int type) {
            switch (type) {
                case T_FLOAT: return 4;
                case T_USHORT_NORM: return 2;
                case T_UBYTE_NORM: return 1;
                default: throw new IllegalArgumentException("type " + type);
            }
        }

        public static VertexLayout floats(int[] attribSizes) {
            return new VertexLayout(attribSizes, new int[attribSizes.length]);
        }

        public boolean allFloat() {
            for (int t : types) if (t != T_FLOAT) return false;
            return true;
        }

        @Override public int hashCode() { return java.util.Arrays.hashCode(encoded); }
        @Override public boolean equals(Object o) {
            return o instanceof VertexLayout
                    && java.util.Arrays.equals(encoded, ((VertexLayout) o).encoded);
        }
    }

    /** Creates an empty mesh. attribSizes are floats per vertex attribute,
     *  in order (e.g. {3,2,1,1,1} = pos, uv, ao, sky, block); the layout is
     *  fixed for the mesh's lifetime. dynamic = will be re-uploaded. */
    GfxMesh createMesh(int[] attribSizes, boolean dynamic);
    /** Typed-layout variant for packed vertex formats. */
    GfxMesh createMesh(VertexLayout layout, boolean dynamic);
    /** Uploads floatCount floats of interleaved vertex data (render thread). */
    void uploadMeshData(GfxMesh mesh, java.nio.FloatBuffer data, int floatCount);
    /** Uploads byteCount bytes of interleaved vertex data (packed layouts). */
    void uploadMeshData(GfxMesh mesh, java.nio.ByteBuffer data, int byteCount);
    /** Attaches an element buffer to a mesh: indexCount unsigned-short
     *  indices, little-endian, into the mesh's vertices. Once attached,
     *  drawMesh draws indexed (TRIANGLES only). Static meshes only. */
    void uploadIndexData(GfxMesh mesh, java.nio.ByteBuffer indices, int indexCount);
    /** Draws with the currently-bound program. asLines = LINES, else TRIANGLES. */
    void drawMesh(GfxMesh mesh, boolean asLines);
    /** Draws a vertex range of the mesh (per-part draws, e.g. player model). */
    void drawMeshRange(GfxMesh mesh, int firstVertex, int vertexCount, boolean asLines);

    /** True when the backend can collapse many static indexed meshes into one
     *  multi-draw call. Backends that return false keep the per-mesh
     *  drawMesh path (the renderer falls back automatically). */
    default boolean supportsMultiDraw() { return false; }
    /** Opens a multi-draw batch for meshes sharing this vertex layout. */
    default void beginMultiDraw(VertexLayout layout) {}
    /** Queues one static indexed mesh into the open batch. Returns false when
     *  the mesh cannot be batched (private storage, wrong layout, no indices);
     *  the caller must then draw it with drawMesh instead. */
    default boolean addMultiDraw(GfxMesh mesh) { return false; }
    /** Issues everything queued since beginMultiDraw in one call. */
    default void endMultiDraw() {}

    /** Draws an immutable ordered list for the given revision. The caller
     * reuses list identities and increments revision whenever contents change.
     * Backends may cache command buffers for unchanged lists. */
    default void drawMeshBatch(VertexLayout layout, java.util.List<GfxMesh> meshes, long revision) {
        if (meshes.isEmpty()) return;
        if (!supportsMultiDraw()) {
            for (int i = 0; i < meshes.size(); i++) drawMesh(meshes.get(i), false);
            return;
        }
        beginMultiDraw(layout);
        for (int i = 0; i < meshes.size(); i++) {
            GfxMesh m = meshes.get(i);
            if (!addMultiDraw(m)) {
                endMultiDraw();
                drawMesh(m, false);
                beginMultiDraw(layout);
            }
        }
        endMultiDraw();
    }

    /** Release any backend-owned commands associated with a retired list. */
    default void releaseDrawBatch(java.util.List<GfxMesh> meshes) {}

    void deleteMesh(GfxMesh mesh);
}
