/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  org.lwjgl.glfw.GLFW
 *  org.lwjgl.opengl.GL11
 *  org.lwjgl.opengl.GL13
 *  org.lwjgl.opengl.GL20
 *  org.lwjgl.opengl.GL30
 */
package net.openvoxel.engine.gfx;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;
import net.openvoxel.engine.gfx.Gfx;
import net.openvoxel.engine.gfx.GfxMesh;
import net.openvoxel.engine.gfx.GfxProgram;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

public final class OpenGLGfx
implements Gfx {
    private final long window;
    private boolean stBlend;
    private boolean stDepthTest;
    private boolean stCull;
    private boolean stScissor;
    private boolean stPolyOff;
    private boolean stDepthMask = true;
    private boolean stLequal;
    private int stProgram;
    private int stVao;
    private int stActiveUnit;
    private float stLineWidth = 1.0f;
    private float stPolyUnits;
    private final long[] stBoundTex = new long[16];
    private final int[] stViewport = new int[4];
    private final int[] stScissorBox = new int[4];
    private GfxProgram lastUniProg;
    private String lastUniName;
    private int lastUniLoc = -1;
    private final Map<GfxProgram, Map<String, Integer>> uniformCache = new HashMap<GfxProgram, Map<String, Integer>>();

    public OpenGLGfx(long window) {
        this.window = window;
    }

    @Override
    public String backendName() {
        return "OpenGL";
    }

    @Override
    public boolean beginFrame() {
        return true;
    }

    @Override
    public void endFrame() {
        GLFW.glfwSwapBuffers((long)this.window);
    }

    @Override
    public void setVsync(boolean on) {
        GLFW.glfwSwapInterval((int)(on ? 1 : 0));
    }

    @Override
    public void viewport(int x, int y, int w, int h) {
        this.stViewport[0] = x;
        this.stViewport[1] = y;
        this.stViewport[2] = w;
        this.stViewport[3] = h;
        GL30.glViewport((int)x, (int)y, (int)w, (int)h);
    }

    @Override
    public void getViewport(int[] out4) {
        System.arraycopy(this.stViewport, 0, out4, 0, 4);
    }

    @Override
    public void setClearColor(float r, float g, float b, float a) {
        GL30.glClearColor((float)r, (float)g, (float)b, (float)a);
    }

    @Override
    public void clear(boolean color, boolean depth) {
        int bits = 0;
        if (color) {
            bits |= 0x4000;
        }
        if (depth) {
            bits |= 0x100;
        }
        if (bits != 0) {
            GL11.glClear((int)bits);
        }
    }

    @Override
    public void setBlend(boolean on) {
        if (on == this.stBlend) {
            return;
        }
        this.stBlend = on;
        if (on) {
            GL11.glBlendFunc((int)770, (int)771);
            GL11.glEnable((int)3042);
        } else {
            GL11.glDisable((int)3042);
        }
    }

    @Override
    public void setDepthTest(boolean on) {
        if (on == this.stDepthTest) {
            return;
        }
        this.stDepthTest = on;
        if (on) {
            GL11.glEnable((int)2929);
        } else {
            GL11.glDisable((int)2929);
        }
    }

    @Override
    public void setDepthMask(boolean on) {
        if (on == this.stDepthMask) {
            return;
        }
        this.stDepthMask = on;
        GL11.glDepthMask((boolean)on);
    }

    @Override
    public void setDepthFuncLessOrEqual(boolean lequal) {
        if (lequal == this.stLequal) {
            return;
        }
        this.stLequal = lequal;
        GL11.glDepthFunc((int)(lequal ? 515 : 513));
    }

    @Override
    public void setCullFace(boolean on) {
        if (on == this.stCull) {
            return;
        }
        this.stCull = on;
        if (on) {
            GL11.glEnable((int)2884);
        } else {
            GL11.glDisable((int)2884);
        }
    }

    @Override
    public boolean isCullFaceEnabled() {
        return this.stCull;
    }

    @Override
    public void setPolygonOffset(float units, boolean on) {
        if (on) {
            if (!this.stPolyOff || units != this.stPolyUnits) {
                GL11.glPolygonOffset((float)units, (float)units);
            }
            if (!this.stPolyOff) {
                GL11.glEnable((int)32823);
            }
        } else if (this.stPolyOff) {
            GL11.glDisable((int)32823);
        }
        this.stPolyOff = on;
        this.stPolyUnits = units;
    }

    @Override
    public void setLineWidth(float width) {
        if (width == this.stLineWidth) {
            return;
        }
        this.stLineWidth = width;
        GL11.glLineWidth((float)width);
    }

    @Override
    public boolean isDepthTestEnabled() {
        return this.stDepthTest;
    }

    @Override
    public void setScissor(boolean enabled, int x, int y, int w, int h) {
        if (enabled) {
            if (this.stScissorBox[0] != x || this.stScissorBox[1] != y || this.stScissorBox[2] != w || this.stScissorBox[3] != h) {
                this.stScissorBox[0] = x;
                this.stScissorBox[1] = y;
                this.stScissorBox[2] = w;
                this.stScissorBox[3] = h;
                GL11.glScissor((int)x, (int)y, (int)w, (int)h);
            }
            if (!this.stScissor) {
                this.stScissor = true;
                GL11.glEnable((int)3089);
            }
        } else if (this.stScissor) {
            this.stScissor = false;
            GL11.glDisable((int)3089);
        }
    }

    @Override
    public boolean isScissorEnabled() {
        return this.stScissor;
    }

    @Override
    public void getScissorBox(int[] out4) {
        System.arraycopy(this.stScissorBox, 0, out4, 0, 4);
    }

    @Override
    public GfxProgram createProgram(String vertexSource, String fragmentSource) {
        int vs = OpenGLGfx.compileShader(vertexSource, 35633);
        int fs = OpenGLGfx.compileShader(fragmentSource, 35632);
        int program = GL20.glCreateProgram();
        GL20.glAttachShader((int)program, (int)vs);
        GL20.glAttachShader((int)program, (int)fs);
        GL20.glLinkProgram((int)program);
        if (GL20.glGetProgrami((int)program, (int)35714) == 0) {
            String infoLog = GL20.glGetProgramInfoLog((int)program);
            GL20.glDetachShader((int)program, (int)vs);
            GL20.glDetachShader((int)program, (int)fs);
            GL20.glDeleteShader((int)vs);
            GL20.glDeleteShader((int)fs);
            GL20.glDeleteProgram((int)program);
            throw new RuntimeException("Error linking shader code: " + infoLog);
        }
        GL20.glDeleteShader((int)vs);
        GL20.glDeleteShader((int)fs);
        return new OpenGLProgram(program);
    }

    private static int compileShader(String source, int type) {
        int shader = GL20.glCreateShader((int)type);
        if (shader == 0) {
            throw new RuntimeException("glCreateShader returned 0");
        }
        GL20.glShaderSource((int)shader, (CharSequence)source);
        GL20.glCompileShader((int)shader);
        if (GL20.glGetShaderi((int)shader, (int)35713) == 0) {
            String infoLog = GL20.glGetShaderInfoLog((int)shader);
            GL20.glDeleteShader((int)shader);
            throw new RuntimeException("Error compiling shader code: " + infoLog);
        }
        return shader;
    }

    @Override
    public void useProgram(GfxProgram program) {
        int id;
        int n = id = program == null ? 0 : program.nativeId();
        if (id == this.stProgram) {
            return;
        }
        this.stProgram = id;
        this.lastUniProg = null;
        GL20.glUseProgram((int)id);
    }

    @Override
    public void deleteProgram(GfxProgram program) {
        this.uniformCache.remove(program);
        if (this.lastUniProg == program) {
            this.lastUniProg = null;
            this.lastUniName = null;
        }
        GL20.glDeleteProgram((int)program.nativeId());
    }

    private int location(GfxProgram program, String name) {
        if (program == this.lastUniProg && name.equals(this.lastUniName)) {
            return this.lastUniLoc;
        }
        int loc = this.uniformCache.computeIfAbsent(program, p -> new HashMap()).computeIfAbsent(name, n -> GL20.glGetUniformLocation((int)program.nativeId(), (CharSequence)n));
        this.lastUniProg = program;
        this.lastUniName = name;
        this.lastUniLoc = loc;
        return loc;
    }

    @Override
    public void uniform1f(GfxProgram p, String name, float v) {
        GL20.glUniform1f((int)this.location(p, name), (float)v);
    }

    @Override
    public void uniform1i(GfxProgram p, String name, int v) {
        GL20.glUniform1i((int)this.location(p, name), (int)v);
    }

    @Override
    public void uniform3f(GfxProgram p, String name, float x, float y, float z) {
        GL20.glUniform3f((int)this.location(p, name), (float)x, (float)y, (float)z);
    }

    @Override
    public void uniform4f(GfxProgram p, String name, float x, float y, float z, float w) {
        GL20.glUniform4f((int)this.location(p, name), (float)x, (float)y, (float)z, (float)w);
    }

    @Override
    public void uniformMatrix4(GfxProgram p, String name, float[] m) {
        GL20.glUniformMatrix4fv((int)this.location(p, name), (boolean)false, (float[])m);
    }

    @Override
    public void uniformMatrix4(GfxProgram p, String name, FloatBuffer m) {
        GL20.glUniformMatrix4fv((int)this.location(p, name), (boolean)false, (FloatBuffer)m);
    }

    @Override
    public long createTextureRGBA(int width, int height, ByteBuffer rgbaPixels, boolean nearestFilter) {
        int id = GL11.glGenTextures();
        GL11.glBindTexture((int)3553, (int)id);
        this.stBoundTex[this.stActiveUnit] = id;
        GL11.glTexParameteri((int)3553, (int)10241, (int)(nearestFilter ? 9728 : 9729));
        GL11.glTexParameteri((int)3553, (int)10240, (int)(nearestFilter ? 9728 : 9729));
        GL11.glTexImage2D((int)3553, (int)0, (int)6408, (int)width, (int)height, (int)0, (int)6408, (int)5121, (ByteBuffer)rgbaPixels);
        return id;
    }

    @Override
    public void bindTexture(long handle, int unit) {
        if (this.stActiveUnit != unit) {
            this.stActiveUnit = unit;
            GL13.glActiveTexture((int)(33984 + unit));
        }
        if (this.stBoundTex[unit] != handle) {
            this.stBoundTex[unit] = handle;
            GL11.glBindTexture((int)3553, (int)((int)handle));
        }
    }

    private void bindVao(int vao) {
        if (this.stVao != vao) {
            this.stVao = vao;
            GL30.glBindVertexArray((int)vao);
        }
    }

    @Override
    public void deleteTexture(long handle) {
        int i = 0;
        while (i < this.stBoundTex.length) {
            if (this.stBoundTex[i] == handle) {
                this.stBoundTex[i] = 0L;
            }
            ++i;
        }
        GL11.glDeleteTextures((int)((int)handle));
    }

    @Override
    public GfxMesh createMesh(int[] attribSizes, boolean dynamic) {
        int vao = GL30.glGenVertexArrays();
        this.bindVao(vao);
        int vbo = GL30.glGenBuffers();
        GL30.glBindBuffer((int)34962, (int)vbo);
        int stride = 0;
        int[] nArray = attribSizes;
        int n = attribSizes.length;
        int n2 = 0;
        while (n2 < n) {
            int size = nArray[n2];
            stride += size;
            ++n2;
        }
        stride *= 4;
        long offset = 0L;
        int i = 0;
        while (i < attribSizes.length) {
            GL30.glVertexAttribPointer((int)i, (int)attribSizes[i], (int)5126, (boolean)false, (int)stride, (long)offset);
            GL30.glEnableVertexAttribArray((int)i);
            offset += (long)attribSizes[i] * 4L;
            ++i;
        }
        GL30.glBindBuffer((int)34962, (int)0);
        this.bindVao(0);
        int strideFloats = 0;
        int[] nArray2 = attribSizes;
        int n3 = attribSizes.length;
        int n4 = 0;
        while (n4 < n3) {
            int size = nArray2[n4];
            strideFloats += size;
            ++n4;
        }
        return new OpenGLMesh(vao, vbo, dynamic ? 35048 : 35044, strideFloats);
    }

    @Override
    public void uploadMeshData(GfxMesh mesh, FloatBuffer data, int floatCount) {
        OpenGLMesh m = (OpenGLMesh)mesh;
        m.count = floatCount / m.strideFloats;
        this.bindVao(m.vao);
        GL30.glBindBuffer((int)34962, (int)m.vbo);
        GL30.glBufferData((int)34962, (FloatBuffer)data, (int)m.usage);
        GL30.glBindBuffer((int)34962, (int)0);
        this.bindVao(0);
    }

    @Override
    public void drawMesh(GfxMesh mesh, boolean asLines) {
        OpenGLMesh m = (OpenGLMesh)mesh;
        if (m.count <= 0) {
            return;
        }
        this.bindVao(m.vao);
        GL30.glDrawArrays((int)(asLines ? 1 : 4), (int)0, (int)m.count);
    }

    @Override
    public void drawMeshRange(GfxMesh mesh, int firstVertex, int vertexCount, boolean asLines) {
        OpenGLMesh m = (OpenGLMesh)mesh;
        if (vertexCount <= 0) {
            return;
        }
        this.bindVao(m.vao);
        GL30.glDrawArrays((int)(asLines ? 1 : 4), (int)firstVertex, (int)vertexCount);
    }

    @Override
    public void deleteMesh(GfxMesh mesh) {
        OpenGLMesh m = (OpenGLMesh)mesh;
        if (this.stVao == m.vao) {
            this.stVao = 0;
        }
        GL30.glDeleteVertexArrays((int)m.vao);
        GL30.glDeleteBuffers((int)m.vbo);
    }

    private static final class OpenGLMesh
    implements GfxMesh {
        final int vao;
        final int vbo;
        final int usage;
        int count;
        final int strideFloats;

        OpenGLMesh(int vao, int vbo, int usage, int strideFloats) {
            this.vao = vao;
            this.vbo = vbo;
            this.usage = usage;
            this.strideFloats = strideFloats;
        }
    }

    private static final class OpenGLProgram
    implements GfxProgram {
        private final int id;

        OpenGLProgram(int id) {
            this.id = id;
        }

        @Override
        public int nativeId() {
            return this.id;
        }
    }
}
