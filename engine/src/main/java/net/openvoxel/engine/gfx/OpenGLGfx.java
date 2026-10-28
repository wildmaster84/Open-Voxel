package net.openvoxel.engine.gfx;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL;
import org.lwjgl.glfw.GLFW;

/** OpenGL implementation of {@link Gfx} — the existing behavior, moved
 *  behind the interface. Runs on the engine's GL context; callers not yet
 *  ported (Renderer's direct GL) share the same context, so the seam is
 *  safe mid-migration. */
public final class OpenGLGfx implements Gfx {

    /** GLFW window handle — endFrame presents to it. */
    private final long window;

    // ---- cached GL state ----
    // Drivers charge real CPU for redundant calls, and glGet*/glIsEnabled
    // can stall the pipeline — setters dedup, queries answer from the cache.
    private boolean stBlend, stDepthTest, stCull, stScissor, stPolyOff;
    private boolean stDepthMask = true;                    // GL default
    private boolean stLequal;                              // GL default: LESS
    private int stProgram;
    private int stVao;
    private int stActiveUnit;
    private float stLineWidth = 1f;
    private float stPolyUnits;
    private final long[] stBoundTex = new long[16];
    private final int[] stViewport = new int[4];
    private final int[] stScissorBox = new int[4];
    private GfxProgram lastUniProg;
    private String lastUniName;
    private int lastUniLoc = -1;

    public OpenGLGfx(long window) {
        this.window = window;
        // The cache must start from REAL GL state: the engine sets the
        // viewport only from the framebuffer-resize callback, so before any
        // resize the GL default (full window) is what everything renders
        // with — getViewport must report it, not zeros (PlayerPreview's
        // save/restore would otherwise zero the viewport -> grey screen).
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, stViewport);
        GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, stScissorBox);
    }

    private final Map<GfxProgram, Map<String, Integer>> uniformCache = new HashMap<>();

    @Override
    public String backendName() { return "OpenGL"; }

    // ---- frame ----
    @Override public boolean beginFrame() { // GL always has a backbuffer
        return true;
    }
    @Override public void endFrame() {
        GLFW.glfwSwapBuffers(window);
    }

    @Override public void setVsync(boolean on) { GLFW.glfwSwapInterval(on ? 1 : 0); }
    @Override public void viewport(int x, int y, int w, int h) {
        stViewport[0] = x; stViewport[1] = y; stViewport[2] = w; stViewport[3] = h;
        GL30.glViewport(x, y, w, h);
    }
    @Override public void getViewport(int[] out4) { System.arraycopy(stViewport, 0, out4, 0, 4); }
    @Override public void setClearColor(float r, float g, float b, float a) { GL30.glClearColor(r, g, b, a); }
    @Override
    public void clear(boolean color, boolean depth) {
        int bits = 0;
        if (color) bits |= GL11.GL_COLOR_BUFFER_BIT;
        if (depth) bits |= GL11.GL_DEPTH_BUFFER_BIT;
        if (bits != 0) GL11.glClear(bits);
    }

    // ---- state ----
    @Override
    public void setBlend(boolean on) {
        if (on == stBlend) return;
        stBlend = on;
        if (on) {
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_BLEND);
        } else {
            GL11.glDisable(GL11.GL_BLEND);
        }
    }
    @Override public void setDepthTest(boolean on) {
        if (on == stDepthTest) return;
        stDepthTest = on;
        if (on) GL11.glEnable(GL11.GL_DEPTH_TEST); else GL11.glDisable(GL11.GL_DEPTH_TEST);
    }
    @Override public void setDepthMask(boolean on) {
        if (on == stDepthMask) return;
        stDepthMask = on;
        GL11.glDepthMask(on);
    }
    @Override
    public void setDepthFuncLessOrEqual(boolean lequal) {
        if (lequal == stLequal) return;
        stLequal = lequal;
        GL11.glDepthFunc(lequal ? GL11.GL_LEQUAL : GL11.GL_LESS);
    }
    @Override public void setCullFace(boolean on) {
        if (on == stCull) return;
        stCull = on;
        if (on) GL11.glEnable(GL11.GL_CULL_FACE); else GL11.glDisable(GL11.GL_CULL_FACE);
    }
    @Override public boolean isCullFaceEnabled() { return stCull; }
    @Override
    public void setPolygonOffset(float units, boolean on) {
        if (on) {
            if (!stPolyOff || units != stPolyUnits) GL11.glPolygonOffset(units, units);
            if (!stPolyOff) GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
        } else {
            if (stPolyOff) GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
        }
        stPolyOff = on;
        stPolyUnits = units;
    }
    @Override public void setLineWidth(float width) {
        if (width == stLineWidth) return;
        stLineWidth = width;
        GL11.glLineWidth(width);
    }
    @Override public boolean isDepthTestEnabled() { return stDepthTest; }
    @Override
    public void setScissor(boolean enabled, int x, int y, int w, int h) {
        if (enabled) {
            // Always emit glScissor: skipping on a cached-box hit is only safe if
            // NOTHING else can touch the raw GL scissor box -- one raw
            // glScissor/glDisable anywhere (e.g. an older TreeWidget clip)
            // desynced the cache and silently clipped a ScrollBox's children
            // to the wrong rect. glScissor is cheap; correctness wins.
            stScissorBox[0] = x; stScissorBox[1] = y; stScissorBox[2] = w; stScissorBox[3] = h;
            GL11.glScissor(x, y, w, h);
            if (!stScissor) { stScissor = true; GL11.glEnable(GL11.GL_SCISSOR_TEST); }
        } else {
            if (stScissor) { stScissor = false; GL11.glDisable(GL11.GL_SCISSOR_TEST); }
        }
    }
    @Override public boolean isScissorEnabled() { return stScissor; }
    @Override public void getScissorBox(int[] out4) { System.arraycopy(stScissorBox, 0, out4, 0, 4); }

    // ---- programs ----
    @Override
    public GfxProgram createProgram(String vertexSource, String fragmentSource) {
        int vs = compileShader(vertexSource, GL20.GL_VERTEX_SHADER);
        int fs = compileShader(fragmentSource, GL20.GL_FRAGMENT_SHADER);
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vs);
        GL20.glAttachShader(program, fs);
        GL20.glLinkProgram(program);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == 0) {
            String infoLog = GL20.glGetProgramInfoLog(program);
            GL20.glDetachShader(program, vs);
            GL20.glDetachShader(program, fs);
            GL20.glDeleteShader(vs);
            GL20.glDeleteShader(fs);
            GL20.glDeleteProgram(program);
            throw new RuntimeException("Error linking shader code: " + infoLog);
        }
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        return new OpenGLProgram(program);
    }

    private static int compileShader(String source, int type) {
        int shader = GL20.glCreateShader(type);
        if (shader == 0) throw new RuntimeException("glCreateShader returned 0");
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
            String infoLog = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new RuntimeException("Error compiling shader code: " + infoLog);
        }
        return shader;
    }

    @Override
    public void useProgram(GfxProgram program) {
        int id = program == null ? 0 : program.nativeId();
        if (id == stProgram) return;
        stProgram = id;
        lastUniProg = null; // program switch invalidates the location memo
        GL20.glUseProgram(id);
    }

    @Override
    public void deleteProgram(GfxProgram program) {
        uniformCache.remove(program);
        if (lastUniProg == program) { lastUniProg = null; lastUniName = null; }
        GL20.glDeleteProgram(program.nativeId());
    }

    private int location(GfxProgram program, String name) {
        if (program == lastUniProg && name.equals(lastUniName)) return lastUniLoc;
        int loc = uniformCache
                .computeIfAbsent(program, p -> new HashMap<>())
                .computeIfAbsent(name, n -> GL20.glGetUniformLocation(program.nativeId(), n));
        lastUniProg = program;
        lastUniName = name;
        lastUniLoc = loc;
        return loc;
    }

    @Override public void uniform1f(GfxProgram p, String name, float v) { GL20.glUniform1f(location(p, name), v); }
    @Override public void uniform1i(GfxProgram p, String name, int v) { GL20.glUniform1i(location(p, name), v); }
    @Override
    public void uniform3f(GfxProgram p, String name, float x, float y, float z) {
        GL20.glUniform3f(location(p, name), x, y, z);
    }
    @Override
    public void uniform4f(GfxProgram p, String name, float x, float y, float z, float w) {
        GL20.glUniform4f(location(p, name), x, y, z, w);
    }
    @Override
    public void uniformMatrix4(GfxProgram p, String name, float[] m) {
        GL20.glUniformMatrix4fv(location(p, name), false, m);
    }
    @Override
    public void uniformMatrix4(GfxProgram p, String name, java.nio.FloatBuffer m) {
        GL20.glUniformMatrix4fv(location(p, name), false, m);
    }

    // ---- textures ----
    @Override
    public long createTextureRGBA(int width, int height, ByteBuffer rgbaPixels, boolean nearestFilter) {
        int id = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
        stBoundTex[stActiveUnit] = id; // bind above lands on the active unit
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER,
                nearestFilter ? GL11.GL_NEAREST : GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER,
                nearestFilter ? GL11.GL_NEAREST : GL11.GL_LINEAR);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, width, height, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, rgbaPixels);
        return id;
    }

    @Override
    public void bindTexture(long handle, int unit) {
        if (stActiveUnit != unit) {
            stActiveUnit = unit;
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        }
        if (stBoundTex[unit] != handle) {
            stBoundTex[unit] = handle;
            net.openvoxel.engine.rendering.RenderStats.texBinds++; // diagnostic
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, (int) handle);
        }
    }

    // ---- 2D texture arrays (block batching) ----

    /** Currently-bound GL_TEXTURE_2D_ARRAY on the active unit (separate GL
     *  bind target from GL_TEXTURE_2D — both can be bound at once). */
    private long stBoundArrayTex = -1;

    @Override
    public long createTextureArray(int layers, int width, int height) {
        int id = GL11.glGenTextures();
        GL11.glBindTexture(GL30.GL_TEXTURE_2D_ARRAY, id);
        // Immutable storage: fixed layer count, immutable like the block
        // tiles it holds. NEAREST + no mipmaps (matches block textures);
        // wrap stays GL default REPEAT — liquid tops intentionally sample
        // V slightly below 0 and rely on the wrap, same as standalone tiles.
        GL42.glTexStorage3D(GL30.GL_TEXTURE_2D_ARRAY, 1, GL11.GL_RGBA8, width, height, layers);
        GL11.glTexParameteri(GL30.GL_TEXTURE_2D_ARRAY, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL30.GL_TEXTURE_2D_ARRAY, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glBindTexture(GL30.GL_TEXTURE_2D_ARRAY, 0);
        stBoundArrayTex = 0;
        return id;
    }

    @Override
    public void uploadTextureArrayLayer(long handle, int layer, ByteBuffer rgbaPixels, int width, int height) {
        bindTextureArray(handle, 0);
        GL12.glTexSubImage3D(GL30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, layer,
                width, height, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, rgbaPixels);
        bindTextureArray(0, 0);
    }

    @Override
    public void bindTextureArray(long handle, int unit) {
        if (stActiveUnit != unit) {
            stActiveUnit = unit;
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        }
        if (stBoundArrayTex != handle) {
            stBoundArrayTex = handle;
            net.openvoxel.engine.rendering.RenderStats.arrayBinds++;
            GL11.glBindTexture(GL30.GL_TEXTURE_2D_ARRAY, (int) handle);
        }
    }

    private void bindVao(int vao) {
        if (stVao != vao) {
            stVao = vao;
            GL30.glBindVertexArray(vao);
        }
    }

    @Override
    public void deleteTexture(long handle) {
        for (int i = 0; i < stBoundTex.length; i++) {
            if (stBoundTex[i] == handle) stBoundTex[i] = 0; // ids can be reused
        }
        GL11.glDeleteTextures((int) handle);
    }

    // ---- meshes ----
    @Override
    public GfxMesh createMesh(int[] attribSizes, boolean dynamic) {
        int vao = GL30.glGenVertexArrays();
        bindVao(vao);
        int vbo = GL30.glGenBuffers();
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, vbo);
        int stride = 0;
        for (int size : attribSizes) stride += size;
        stride *= Float.BYTES;
        long offset = 0;
        for (int i = 0; i < attribSizes.length; i++) {
            GL30.glVertexAttribPointer(i, attribSizes[i], GL11.GL_FLOAT, false, stride, offset);
            GL30.glEnableVertexAttribArray(i);
            offset += attribSizes[i] * (long) Float.BYTES;
        }
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        bindVao(0);
        int strideFloats = 0;
        for (int size : attribSizes) strideFloats += size;
        return new OpenGLMesh(vao, vbo,
                dynamic ? GL15.GL_DYNAMIC_DRAW : GL15.GL_STATIC_DRAW, strideFloats);
    }

    @Override
    public void uploadMeshData(GfxMesh mesh, java.nio.FloatBuffer data, int floatCount) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        m.count = floatCount / m.strideFloats;
        bindVao(m.vao);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, m.vbo);
        GL30.glBufferData(GL30.GL_ARRAY_BUFFER, data, m.usage);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        bindVao(0);
    }

    @Override
    public void drawMesh(GfxMesh mesh, boolean asLines) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        if (m.count <= 0) return;
        bindVao(m.vao);
        GL30.glDrawArrays(asLines ? GL11.GL_LINES : GL11.GL_TRIANGLES, 0, m.count);
    }

    @Override
    public void drawMeshRange(GfxMesh mesh, int firstVertex, int vertexCount, boolean asLines) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        if (vertexCount <= 0) return;
        bindVao(m.vao);
        GL30.glDrawArrays(asLines ? GL11.GL_LINES : GL11.GL_TRIANGLES, firstVertex, vertexCount);
    }

    @Override
    public void deleteMesh(GfxMesh mesh) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        if (stVao == m.vao) stVao = 0; // GL unbinds a deleted VAO implicitly
        GL30.glDeleteVertexArrays(m.vao);
        if (m.vbo != 0) GL30.glDeleteBuffers(m.vbo);
    }

    private static final class OpenGLMesh implements GfxMesh {
        final int vao;
        final int vbo;
        final int usage;
        int count;
        final int strideFloats;
        OpenGLMesh(int vao, int vbo, int usage, int strideFloats) {
            this.vao = vao; this.vbo = vbo; this.usage = usage;
            this.strideFloats = strideFloats;
        }
    }

    private static final class OpenGLProgram implements GfxProgram {
        private final int id;
        OpenGLProgram(int id) { this.id = id; }
        @Override public int nativeId() { return id; }
    }
}
