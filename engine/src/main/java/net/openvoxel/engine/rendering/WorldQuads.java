package net.openvoxel.engine.rendering;

import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.GfxMesh;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

/**
 * Batched textured quads in world space — the port of the last
 * fixed-function immediate-mode path (glBegin/glEnd + the GL matrix
 * stack) in the engine: falling blocks, item drops, and remote held
 * items. Callers emit camera-relative vertices (the view matrix carries
 * no translation for f64 world positions) and apply per-entity
 * transforms in Java with JOML; nothing here uses GL directly.
 *
 * Batching: quads accumulate into one dynamic mesh and flush when the
 * batch key (texture, alpha-test) changes or at end(). Entity counts are
 * small, so flushes are rare. Cull stays OFF for the whole pass — the
 * old path drew closed cubes under depth test and explicitly doubled
 * flat icons, so culling buys nothing and winding can't regress.
 */
public final class WorldQuads {
    private static GfxMesh mesh;      // layout {pos3, uv2, color4}
    private static ShaderProgram shader;
    private static FloatBuffer verts; // grown on demand
    private static int floatCount;    // floats accumulated in the pending batch
    private static FloatBuffer matBuffer;

    // Batch key: quads accumulate until one of these changes.
    private static Texture batchTex;
    private static float batchAlphaTest = -1f;

    private static boolean savedCull;

    private WorldQuads() {}

    private static void init() {
        shader = new ShaderProgram(ShaderSources.WORLDQUADS_VERT, ShaderSources.WORLDQUADS_FRAG);
        mesh = Gfx.get().createMesh(new int[]{3, 2, 4}, true);
    }

    /** Starts a world-quad pass with the live camera matrices. */
    public static void begin(Matrix4f projection, Matrix4f view) {
        if (mesh == null) init();
        Gfx gfx = Gfx.get();
        shader.use();
        if (matBuffer == null) matBuffer = MemoryUtil.memAllocFloat(16);
        projection.get(matBuffer.clear()); shader.uniformMatrix4("projection", matBuffer);
        view.get(matBuffer.clear());       shader.uniformMatrix4("view", matBuffer);
        shader.uniform1i("uTex", 0);
        savedCull = gfx.isCullFaceEnabled();
        gfx.setDepthTest(true);
        gfx.setBlend(false);
        gfx.setCullFace(false);
        floatCount = 0;
        batchTex = null;
        batchAlphaTest = -1f;
    }

    /** Flushes the pending batch and restores the cull state. */
    public static void end() {
        flush();
        batchTex = null;
        batchAlphaTest = -1f;
        Gfx gfx = Gfx.get();
        gfx.setCullFace(savedCull);
        gfx.useProgram(null);
    }

    /**
     * Emits one quad. corners12 = 4 corner positions (x,y,z each, in the
     * caller's draw space), uv8 = per-corner UVs in the same vertex order,
     * rgba = tint. alphaCutout = alpha-test the icon edges at 0.5 (the old
     * glAlphaFunc path for flat item icons; false for opaque cube faces).
     * Winding is preserved from the old GL_QUADS order (two triangles
     * 1-2-3, 1-3-4).
     */
    public static void quad(Texture tex, float[] corners12, float[] uv8,
                            float r, float g, float b, float a, boolean alphaCutout) {
        if (tex == null) return;
        float alphaTest = alphaCutout ? 0.5f : 0f;
        if (tex != batchTex || alphaTest != batchAlphaTest) {
            flush();
            batchTex = tex;
            batchAlphaTest = alphaTest;
        }
        int need = floatCount + 6 * 9; // 2 triangles x 9 floats
        if (verts == null || verts.capacity() < need) {
            FloatBuffer nb = MemoryUtil.memAllocFloat(Math.max(need, 4096));
            if (verts != null) {
                verts.flip();
                nb.put(verts);
                MemoryUtil.memFree(verts);
            }
            verts = nb;
        }
        put(corners12, uv8, 0, r, g, b, a);
        put(corners12, uv8, 1, r, g, b, a);
        put(corners12, uv8, 2, r, g, b, a);
        put(corners12, uv8, 0, r, g, b, a);
        put(corners12, uv8, 2, r, g, b, a);
        put(corners12, uv8, 3, r, g, b, a);
    }

    private static void put(float[] c, float[] uv, int i, float r, float g, float b, float a) {
        verts.put(c[i * 3]).put(c[i * 3 + 1]).put(c[i * 3 + 2])
             .put(uv[i * 2]).put(uv[i * 2 + 1])
             .put(r).put(g).put(b).put(a);
        floatCount += 9;
    }

    /** Draws the pending batch. Self-contained: re-establishes program,
     *  texture, and state so interleaved renderers (remote player models)
     *  can't bleed into the draw. */
    private static void flush() {
        if (floatCount == 0 || batchTex == null) return;
        Gfx gfx = Gfx.get();
        shader.use();
        batchTex.bind(); // lazy-uploads + binds on unit 0, keeps Texture.lastBound honest
        shader.uniform1f("uAlphaTest", batchAlphaTest);
        gfx.setDepthTest(true);
        gfx.setBlend(false);
        gfx.setCullFace(false);
        verts.flip();
        gfx.uploadMeshData(mesh, verts, floatCount);
        verts.clear();
        floatCount = 0;
        gfx.drawMesh(mesh, false);
    }

    /** Engine teardown (Renderer.cleanup). */
    public static void dispose() {
        if (mesh != null) { Gfx.get().deleteMesh(mesh); mesh = null; }
        if (shader != null) { shader.delete(); shader = null; }
        if (verts != null) { MemoryUtil.memFree(verts); verts = null; }
        if (matBuffer != null) { MemoryUtil.memFree(matBuffer); matBuffer = null; }
        floatCount = 0;
        batchTex = null;
    }
}
