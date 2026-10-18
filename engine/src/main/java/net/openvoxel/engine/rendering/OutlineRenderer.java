package net.openvoxel.engine.rendering;

import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

public final class OutlineRenderer {
    private int vao = 0, vbo = 0;
    private ShaderProgram shader;
    private int uProj, uView, uModel, uColor;

    // Reused draw temporaries: draw() runs every frame, so no per-call memAlloc.
    private FloatBuffer vertBuffer = null; // grown on demand
    private FloatBuffer matBuffer = null;
    private final Matrix4f tmpModel = new Matrix4f();
    private final float[] savedLineWidth = new float[1];

    public void init() {
        // shader: MVP + solid color
        String v = "#version 330 core\n" +
                   "layout(location=0) in vec3 aPos;\n" +
                   "uniform mat4 projection, view, model;\n" +
                   "void main(){ gl_Position = projection * view * model * vec4(aPos,1.0); }";
        String f = "#version 330 core\n" +
                   "out vec4 FragColor;\n" +
                   "uniform vec4 uColor;\n" +
                   "void main(){ FragColor = uColor; }";
        shader = new ShaderProgram(v, f);
        int prog = shader.getProgramId();
        uProj  = GL30.glGetUniformLocation(prog, "projection");
        uView  = GL30.glGetUniformLocation(prog, "view");
        uModel = GL30.glGetUniformLocation(prog, "model");
        uColor = GL30.glGetUniformLocation(prog, "uColor");

        vao = GL30.glGenVertexArrays();
        vbo = GL30.glGenBuffers();

        GL30.glBindVertexArray(vao);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, vbo);
        GL30.glBufferData(GL30.GL_ARRAY_BUFFER, 4 * 3 * Float.BYTES, GL30.GL_DYNAMIC_DRAW);

        GL30.glEnableVertexAttribArray(0);
        GL30.glVertexAttribPointer(0, 3, GL30.GL_FLOAT, false, 3 * Float.BYTES, 0L);

        GL30.glBindVertexArray(0);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
    }

    public void dispose() {
        if (vbo != 0) GL30.glDeleteBuffers(vbo);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        if (shader != null) shader.delete();
        if (vertBuffer != null) MemoryUtil.memFree(vertBuffer);
        if (matBuffer != null) MemoryUtil.memFree(matBuffer);
        vertBuffer = matBuffer = null;
        vbo = vao = 0; shader = null;
    }

    /** Draws raw line vertices (x,y,z per vertex, pairs = line segments). */
    public void draw(float[] lineVerts, int vertexCount, Matrix4f projection, Matrix4f view) {
        if (vao == 0) init();
        if (vertexCount <= 0) return;

        int floatCount = vertexCount * 3;
        if (vertBuffer == null || vertBuffer.capacity() < floatCount) {
            if (vertBuffer != null) MemoryUtil.memFree(vertBuffer);
            vertBuffer = MemoryUtil.memAllocFloat(floatCount);
        }
        FloatBuffer fb = vertBuffer;
        fb.put(lineVerts, 0, floatCount).flip();
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, vbo);
        GL30.glBufferData(GL30.GL_ARRAY_BUFFER, fb, GL30.GL_DYNAMIC_DRAW);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);

        shader.use();

        if (matBuffer == null) matBuffer = MemoryUtil.memAllocFloat(16);
        FloatBuffer mb = matBuffer;
        projection.get(mb.clear()); GL30.glUniformMatrix4fv(uProj, false, mb);
        view.get(mb.clear());       GL30.glUniformMatrix4fv(uView, false, mb);
        tmpModel.identity().get(mb.clear());
        GL30.glUniformMatrix4fv(uModel, false, mb);

        if (uColor >= 0) GL30.glUniform4f(uColor, 0f, 0f, 0f, 1f); // black

        GL30.glEnable(GL30.GL_DEPTH_TEST);
        // Save + restore the line width: callers rely on the GL default.
        GL11.glGetFloatv(GL11.GL_LINE_WIDTH, savedLineWidth);
        GL30.glLineWidth(1.5f);
        try {
            GL30.glBindVertexArray(vao);
            GL30.glDrawArrays(GL30.GL_LINES, 0, vertexCount);
            GL30.glBindVertexArray(0);
        } finally {
            GL30.glLineWidth(savedLineWidth[0]);
        }

        GL30.glUseProgram(0);
    }
}
