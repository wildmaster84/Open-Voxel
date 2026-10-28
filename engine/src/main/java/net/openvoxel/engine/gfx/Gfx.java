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
    /** Creates an empty mesh. attribSizes are floats per vertex attribute,
     *  in order (e.g. {3,2,1,1,1} = pos, uv, ao, sky, block); the layout is
     *  fixed for the mesh's lifetime. dynamic = will be re-uploaded. */
    GfxMesh createMesh(int[] attribSizes, boolean dynamic);
    /** Uploads floatCount floats of interleaved vertex data (render thread). */
    void uploadMeshData(GfxMesh mesh, java.nio.FloatBuffer data, int floatCount);
    /** Draws with the currently-bound program. asLines = LINES, else TRIANGLES. */
    void drawMesh(GfxMesh mesh, boolean asLines);
    /** Draws a vertex range of the mesh (per-part draws, e.g. player model). */
    void drawMeshRange(GfxMesh mesh, int firstVertex, int vertexCount, boolean asLines);
    void deleteMesh(GfxMesh mesh);
}
