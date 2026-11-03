package net.openvoxel.engine.gfx;

import java.nio.ByteBuffer;

/**
 * Rendering backend interface. Game code talks to this — never to a
 * graphics API directly — so a second backend (Vulkan) is a new
 * implementation, not a rewrite of the game.
 *
 * The surface is sized to what the game actually uses (see the GL call
 * inventory) and deliberately excludes anything fixed-function/immediate
 * mode: that cannot map to Vulkan, so callers still on glBegin/glEnd
 * (the UI layer) stay on GL until the batched UI rewrite ports them.
 *
 * Mesh/vertex-buffer operations are added when the mesh classes
 * (ChunkMesh, PlayerRenderer, OutlineRenderer) port — designing them
 * blind would guess layouts wrong.
 */
public interface Gfx {

    /** Active backend; set once at boot by GfxFactory, before any render. */
    static Gfx get() { return GfxFactory.active(); }

    /** Toggle vsync at runtime (GL: swap interval; Vulkan: present mode). */
    default void setVsync(boolean on) {}

    String backendName();

    // ---- frame / lifecycle ----
    /** Begins a frame: acquires the backbuffer. Returns false when the
     *  frame must be skipped entirely (surface unavailable — minimized
     *  window or out-of-date swapchain on Vulkan): the caller skips all
     *  rendering AND endFrame(), but keeps game ticks and input polling
     *  so the sim doesn't stall. Always true on OpenGL. */
    boolean beginFrame();
    /** Ends the frame: submits and presents (was glfwSwapBuffers in the
     *  engine loop). Only valid after a beginFrame() that returned true. */
    void endFrame();
    /** Releases backend resources before the window is destroyed.
     *  Default no-op (the GL context dies with the window). */
    default void dispose() {}

    /** GPU/device description for diagnostics (crash reports, F3). */
    default String deviceName() { return ""; }
    void viewport(int x, int y, int w, int h);
    /** Current viewport into out4 = {x, y, w, h} (save/restore, UI previews). */
    void getViewport(int[] out4);
    void setClearColor(float r, float g, float b, float a);
    void clear(boolean color, boolean depth);

    // ---- state ----
    void setBlend(boolean on);
    void setDepthTest(boolean on);
    void setDepthMask(boolean on);
    void setDepthFuncLessOrEqual(boolean lequal);
    void setCullFace(boolean on);
    boolean isCullFaceEnabled();
    void setPolygonOffset(float units, boolean on);
    void setLineWidth(float width);
    boolean isDepthTestEnabled();
    /** Scissor clip (window coords, origin bottom-left like GL). */
    void setScissor(boolean enabled, int x, int y, int w, int h);
    boolean isScissorEnabled();
    /** Current scissor box into out4 = {x, y, w, h} (save/restore). */
    void getScissorBox(int[] out4);

    // ---- shader programs ----
    /** Compiles a program from GLSL 330 core source strings. CONTRACT for
     *  future backends: the interface stays source-based — a Vulkan backend
     *  compiles the GLSL to SPIR-V at init (glslang, disk-cached) and maps
     *  the uniform-by-name API onto SPIR-V reflection (push constants /
     *  descriptor sets), so neither this method nor the uniform setters
     *  change. Vulkan pipelines are immutable, so the backend caches
     *  pipelines keyed by (program, topology, blend, depth, cull) — the
     *  game uses only a handful of combos. */
    GfxProgram createProgram(String vertexSource, String fragmentSource);
    void useProgram(GfxProgram program);
    void deleteProgram(GfxProgram program);
    void uniform1f(GfxProgram program, String name, float v);
    void uniform1i(GfxProgram program, String name, int v);
    void uniform3f(GfxProgram program, String name, float x, float y, float z);
    void uniform4f(GfxProgram program, String name, float x, float y, float z, float w);
    void uniformMatrix4(GfxProgram program, String name, float[] columnMajor16);
    void uniformMatrix4(GfxProgram program, String name, java.nio.FloatBuffer columnMajor16);

    // ---- 2D textures ----
    /** Uploads RGBA8 pixels; returns a backend texture handle. */
    long createTextureRGBA(int width, int height, ByteBuffer rgbaPixels, boolean nearestFilter);
    /** Binds a texture to a sampler unit (0..). */
    void bindTexture(long handle, int unit);
    void deleteTexture(long handle);

    // ---- 2D texture arrays (block batching) ----
    /** Allocates an immutable RGBA8 texture array of `layers` layers, each
     *  width x height. Returns a backend handle. */
    long createTextureArray(int layers, int width, int height);
    /** Uploads width*height RGBA8 pixels (one layer tile) into `layer`.
     *  Pixels must already be in GL row order (bottom-up). */
    void uploadTextureArrayLayer(long handle, int layer, ByteBuffer rgbaPixels, int width, int height);
    /** Binds a texture array to a sampler unit (0..). Independent of the
     *  2D-texture binding on the same unit — GL keeps per-target state. */
    void bindTextureArray(long handle, int unit);

    // ---- meshes ----
    /** Typed vertex layout: per-attribute component count + data type.
     *  Packed formats (normalized shorts/bytes) shrink chunk meshes ~2.25x
     *  versus all-float (36B -> 16B per vertex), cutting both VRAM footprint
     *  and upload bytes. Immutable; equality/hashing over the encoded
     *  per-attribute array so backends can key caches on it. */
    static final class VertexLayout {
        public static final int T_FLOAT = 0;       // 4 bytes per component
        public static final int T_USHORT_NORM = 1; // 2B unsigned short, shader sees 0..1
        public static final int T_UBYTE_NORM = 2;  // 1B unsigned byte,  shader sees 0..1

        public final int[] counts;  // components per attribute (1..4)
        public final int[] types;  // data type per attribute
        public final int strideBytes;
        /** Compact per-attribute encoding: (type << 4) | count. All-float
         *  layouts encode to the SAME values as the legacy attribSizes
         *  (type 0), so existing cache keys are unchanged. */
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

        /** All-float layout from legacy attribSizes (floats per attribute). */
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
    void deleteMesh(GfxMesh mesh);
}
