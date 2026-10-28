package net.openvoxel.engine.rendering;

import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.GfxMesh;

public final class OutlineRenderer {
    private GfxMesh mesh;
    private ShaderProgram shader;

    // Reused draw temporaries: draw() runs every frame, so no per-call memAlloc.
    private FloatBuffer vertBuffer = null; // grown on demand
    private FloatBuffer matBuffer = null;
    private final Matrix4f tmpModel = new Matrix4f();

    public void init() {
        // shader: MVP + solid color
        shader = new ShaderProgram(ShaderSources.OUTLINE_VERT, ShaderSources.OUTLINE_FRAG);
        mesh = Gfx.get().createMesh(new int[]{3}, true);
    }

    public void dispose() {
        if (mesh != null) Gfx.get().deleteMesh(mesh);
        if (shader != null) shader.delete();
        if (vertBuffer != null) MemoryUtil.memFree(vertBuffer);
        if (matBuffer != null) MemoryUtil.memFree(matBuffer);
        vertBuffer = matBuffer = null;
        mesh = null; shader = null;
    }

    /** Draws raw line vertices (x,y,z per vertex, pairs = line segments). */
    public void draw(float[] lineVerts, int vertexCount, Matrix4f projection, Matrix4f view) {
        if (mesh == null) init();
        if (vertexCount <= 0) return;
        Gfx gfx = Gfx.get();

        int floatCount = vertexCount * 3;
        if (vertBuffer == null || vertBuffer.capacity() < floatCount) {
            if (vertBuffer != null) MemoryUtil.memFree(vertBuffer);
            vertBuffer = MemoryUtil.memAllocFloat(floatCount);
        }
        FloatBuffer fb = vertBuffer;
        // clear() resets the limit to capacity: a previous draw's flip()
        // left the limit at THAT draw's size, so a later draw that fits the
        // capacity but exceeds the stale limit would overflow.
        fb.clear();
        fb.put(lineVerts, 0, floatCount).flip();
        gfx.uploadMeshData(mesh, fb, floatCount);

        shader.use();

        if (matBuffer == null) matBuffer = MemoryUtil.memAllocFloat(16);
        FloatBuffer mb = matBuffer;
        projection.get(mb.clear()); shader.uniformMatrix4("projection", mb);
        view.get(mb.clear());       shader.uniformMatrix4("view", mb);
        tmpModel.identity().get(mb.clear());
        shader.uniformMatrix4("model", mb);

        shader.uniform4f("uColor", 0f, 0f, 0f, 1f); // black

        gfx.setDepthTest(true);
        gfx.setLineWidth(1.5f);
        gfx.drawMesh(mesh, true);
        // Narrowed contract vs the old glGetFloatv save/restore: this is
        // the ONLY setLineWidth caller in the repo, so restoring the
        // constant default is exact (and avoids a per-frame driver sync).
        // If a second line-width user ever appears, switch to save/restore.
        gfx.setLineWidth(1f);

        gfx.useProgram(null);
    }
}
