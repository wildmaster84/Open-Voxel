package net.openvoxel.engine.rendering;

import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.GfxMesh;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

public final class WorldQuads {
    private static GfxMesh mesh;
    private static ShaderProgram shader;
    private static FloatBuffer verts;
    private static int floatCount;
    private static FloatBuffer matBuffer;

    private static Texture batchTex;
    private static float batchAlphaTest = -1f;
    private static boolean savedCull;
    private WorldQuads() {}

    private static void init() {
        shader = new ShaderProgram(ShaderSources.WORLDQUADS_VERT, ShaderSources.WORLDQUADS_FRAG);
        mesh = Gfx.get().createMesh(new int[]{3, 2, 4}, true);
    }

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

    public static void end() {
        flush();
        batchTex = null;
        batchAlphaTest = -1f;
        Gfx gfx = Gfx.get();
        gfx.setCullFace(savedCull);
        gfx.useProgram(null);
    }

    public static void quad(Texture tex, float[] corners12, float[] uv8,
                            float r, float g, float b, float a, boolean alphaCutout) {
        if (tex == null) return;
        float alphaTest = alphaCutout ? 0.5f : 0f;
        if (tex != batchTex || alphaTest != batchAlphaTest) {
            flush();
            batchTex = tex;
            batchAlphaTest = alphaTest;
        }
        int need = floatCount + 6 * 9;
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
	
    private static void flush() {
        if (floatCount == 0 || batchTex == null) return;
        Gfx gfx = Gfx.get();
        shader.use();
        batchTex.bind();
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

    public static void dispose() {
        if (mesh != null) { Gfx.get().deleteMesh(mesh); mesh = null; }
        if (shader != null) { shader.delete(); shader = null; }
        if (verts != null) { MemoryUtil.memFree(verts); verts = null; }
        if (matBuffer != null) { MemoryUtil.memFree(matBuffer); matBuffer = null; }
        floatCount = 0;
        batchTex = null;
    }
}
