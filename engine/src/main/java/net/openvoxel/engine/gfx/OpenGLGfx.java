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
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GL;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryUtil;
import net.openvoxel.engine.world.block.Block;

public final class OpenGLGfx implements Gfx {

    private final long window;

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

    private static long lastSpillLogNanos;
    private static final int PERSIST_MAX_CLASS = 23;
    private GpuRegionAllocator allocator;
    private int persistVbo;
    private long persistPtr;
    private boolean storeAttempted;
    // Only retired ranges need fences. One batch per retirement frame,
    // never a per-frame polling ring or an assumed completion after N frames.
    private static final class RetiredBatch {
        final long fence;
        final java.util.ArrayList<long[]> regions;
        RetiredBatch(long fence, java.util.ArrayList<long[]> regions) {
            this.fence = fence; this.regions = regions;
        }
    }
    private java.util.ArrayList<long[]> retiring = new java.util.ArrayList<>();
    private final java.util.ArrayDeque<RetiredBatch> retired = new java.util.ArrayDeque<>();
    private long lastFencePollNs,pendingFreeBytes;
    public static volatile boolean uploadDeferred;
    private int lastUniLoc = -1;

    public OpenGLGfx(long window) {
        this.window = window;
        if (GL11.glGetInteger(GL13.GL_SAMPLES) > 0) GL11.glEnable(GL13.GL_MULTISAMPLE);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, stViewport);
        GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, stScissorBox);
    }

    private final Map<GfxProgram, Map<String, Integer>> uniformCache = new HashMap<>();

    @Override
    public String backendName() { return "OpenGL"; }

    @Override public boolean beginFrame() {
        promotePendings();
        return true;
    }
    @Override public void endFrame() {
        flushPersistPending();
        if (!retiring.isEmpty()) {
            long fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            if (fence == 0L) {
                // Rare driver failure: synchronize rather than overwrite a
                // region still in use. Never occurs on the steady path.
                GL11.glFinish();
                for(long[] r:retiring)releaseRetired(r);
                retiring.clear();
            } else {
                retired.add(new RetiredBatch(fence, retiring));
                retiring = new java.util.ArrayList<>();
            }
        }
        if (window != 0L) GLFW.glfwSwapBuffers(window);
        else GL11.glFlush();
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
        if (on) {
            GL11.glFrontFace(GL11.GL_CCW);
            GL11.glEnable(GL11.GL_CULL_FACE);
        } else {
            GL11.glDisable(GL11.GL_CULL_FACE);
        }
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
     *  bind target from GL_TEXTURE_2D; both can be bound at once). */
    private long stBoundArrayTex = -1;

    @Override
    public long createTextureArray(int layers, int width, int height) {
        int id = GL11.glGenTextures();
        GL11.glBindTexture(GL30.GL_TEXTURE_2D_ARRAY, id);
        int levels = BlockMipmaps.levels(width, height);
        GL42.glTexStorage3D(GL30.GL_TEXTURE_2D_ARRAY, levels, GL11.GL_RGBA8, width, height, layers);
        GL11.glTexParameteri(GL30.GL_TEXTURE_2D_ARRAY, GL11.GL_TEXTURE_MIN_FILTER,
                levels > 1 ? GL11.GL_NEAREST_MIPMAP_LINEAR : GL11.GL_NEAREST);
        GL11.glTexParameteri(GL30.GL_TEXTURE_2D_ARRAY, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        if (levels > 1) {
            GL11.glTexParameterf(GL30.GL_TEXTURE_2D_ARRAY, org.lwjgl.opengl.GL14.GL_TEXTURE_LOD_BIAS, BlockMipmaps.BIAS);
            if (BlockMipmaps.ANISOTROPY > 1 && (GL.getCapabilities().GL_EXT_texture_filter_anisotropic
                    || GL.getCapabilities().GL_ARB_texture_filter_anisotropic)) {
                // EXT and ARB use the same tokens.
                float max = GL11.glGetFloat(0x84FF);
                GL11.glTexParameterf(GL30.GL_TEXTURE_2D_ARRAY, 0x84FE,
                        Math.min(max, BlockMipmaps.ANISOTROPY));
            }
        }
        GL11.glBindTexture(GL30.GL_TEXTURE_2D_ARRAY, 0);
        stBoundArrayTex = 0;
        return id;
    }

    @Override
    public void uploadTextureArrayLayer(long handle, int layer, ByteBuffer rgbaPixels, int width, int height) {
        bindTextureArray(handle, 0);
        int levels = BlockMipmaps.levels(width, height);
        ByteBuffer chain = BlockMipmaps.build(rgbaPixels, width, height, levels);
        try {
            int off = 0;
            for (int mip = 0; mip < levels; mip++) {
                int n = width * height * 4;
                ByteBuffer pixels = chain.duplicate();
                pixels.position(off).limit(off + n);
                GL12.glTexSubImage3D(GL30.GL_TEXTURE_2D_ARRAY, mip, 0, 0, layer,
                        width, height, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
                off += n; width = Math.max(1, width >> 1); height = Math.max(1, height >> 1);
            }
        } finally {
            MemoryUtil.memFree(chain);
            bindTextureArray(0, 0);
        }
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
    // Mesh recycling: chunk remeshes (block edits, lighting cascades,
    // generation) replace existing meshes constantly, and each replacement
    // used to pay a full glGenVertexArrays + attrib setup + glGenBuffers on
    // the render thread, plus glDelete* for the old mesh; all inside the
    // drain budget. All chunk batches share one vertex layout and
    // uploadMeshData reallocates the VBO storage anyway, so a recycled
    // VAO+VBO pair is indistinguishable from a fresh one. Pool is keyed by
    // (layout, dynamic); pooled entries have their storage freed so the
    // pool holds GL objects, not megabytes of stale vertices.
    private final java.util.HashMap<Long, java.util.ArrayDeque<OpenGLMesh>> meshPool =
            new java.util.HashMap<>();
    // One chunk = 5-15 texture batches (one mesh each). Exploration churn
    // swaps dozens of chunks per second; a 64-deep pool drained instantly and
    // every miss cost 2-4ms of glGenVertexArrays+arming on Intel GL.
    // 2048: the 289-chunk cache holds ~900-1500 live meshes, and the warmup
    // at renderer init pre-stocks the pool so first-time chunk meshes during
    // world load don't pay ~0.4ms of glGenVertexArrays each on Intel.
    private static final int MESH_POOL_MAX_PER_KEY = 2048;

    private static long meshPoolKey(int[] attribSizes, boolean dynamic) {
        long h = dynamic ? 1 : 0;
        for (int s : attribSizes) h = h * 31 + s;
        return h;
    }

    @Override
    public GfxMesh createMesh(int[] attribSizes, boolean dynamic) {
        return createMesh(Gfx.VertexLayout.floats(attribSizes), dynamic);
    }

    @Override
    public GfxMesh createMesh(Gfx.VertexLayout layout, boolean dynamic) {
        if (!dynamic) {
            ensurePersistStore();
            // All shared chunk batches use one VAO. A static mesh is just
            // metadata until it actually needs an individual draw.
            return new OpenGLMesh(0, 0, GL15.GL_STATIC_DRAW, layout);
        }
        long key = meshPoolKey(layout.encoded, true);
        java.util.ArrayDeque<OpenGLMesh> pool = meshPool.get(key);
        OpenGLMesh m = pool == null ? null : pool.poll();
        if (m != null) {
            if (m.layout.equals(layout)) return m;
            destroyMeshObjects(m);
        }
        m = new OpenGLMesh(GL30.glGenVertexArrays(), GL30.glGenBuffers(), GL15.GL_DYNAMIC_DRAW, layout);
        pointAttribs(m.vao, m.vbo, layout, 0L);
        return m;
    }

    @Override
    public void uploadMeshData(GfxMesh mesh, java.nio.FloatBuffer data, int floatCount) {
        OpenGLMesh m = (OpenGLMesh)mesh;
        m.count = floatCount * Float.BYTES / m.strideBytes;
        if (m.count == 0) return;
        if (m.dynamic) {
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, m.vbo);
            GL30.glBufferData(GL30.GL_ARRAY_BUFFER, data, m.usage);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
            return;
        }
        long bytes = (long)floatCount * Float.BYTES;
        if (reserveVertices(m, bytes)) persistWrite(m.regionOffset, data);
        else {
            preparePrivateVertices(m);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, m.vbo);
            GL30.glBufferData(GL30.GL_ARRAY_BUFFER, data, m.usage);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
            checkStaticAllocation();
        }
    }

    @Override
    public void uploadMeshData(GfxMesh mesh, java.nio.ByteBuffer data, int byteCount) {
        OpenGLMesh m = (OpenGLMesh)mesh;
        m.count = byteCount / m.strideBytes;
        if (m.count == 0) return;
        if (m.dynamic) {
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, m.vbo);
            GL30.glBufferData(GL30.GL_ARRAY_BUFFER, data, m.usage);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
            return;
        }
        if (reserveVertices(m, byteCount)) persistWrite(m.regionOffset, data);
        else {
            preparePrivateVertices(m);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, m.vbo);
            // Allocate exactly the needed bytes; the old 1 MiB minimum
            // turned thousands of small spill meshes into gigabytes.
            GL30.glBufferData(GL30.GL_ARRAY_BUFFER, data, m.usage);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
            checkStaticAllocation();
        }
    }

    private boolean reserveVertices(OpenGLMesh m, long bytes) {
        if (m.regionClass >= 0) {
            freeRegion(m.regionBase, m.regionClass);
            m.regionClass = -1; m.regionBase = m.regionOffset = -1;
        }
        m.vaoDirty = true;
        if (persistVbo == 0) return false;
        int cls = GpuRegionAllocator.sizeClass(bytes + m.strideBytes - 1);
        long base = cls <= PERSIST_MAX_CLASS ? allocRegion(cls) : -1;
        if (base < 0) {
            logSpill(bytes);
            return false;
        }
        if (m.vbo != 0) { GL30.glDeleteBuffers(m.vbo); m.vbo = 0; }
        m.regionBase = base;
        m.regionClass = cls;
        m.regionOffset = (base + m.strideBytes - 1) / m.strideBytes * m.strideBytes;
        m.legacy = false;
        return true;
    }

    private void preparePrivateVertices(OpenGLMesh m) {
        if (m.vbo == 0) m.vbo = GL30.glGenBuffers();
        m.legacy = true;
    }

    @Override
    public void uploadIndexData(GfxMesh mesh, java.nio.ByteBuffer indices, int indexCount) {
        OpenGLMesh m = (OpenGLMesh)mesh;
        if (m.indexRegionClass >= 0) {
            freeRegion(m.indexRegionBase, m.indexRegionClass);
            m.indexRegionClass = -1; m.indexRegionBase = m.indexRegionOffset = -1;
        }
        m.indexCount = indexCount;
        m.vaoDirty = true;
        if (indexCount <= 0) return;
        long bytes = (long)indexCount * 2;
        int cls = GpuRegionAllocator.sizeClass(bytes);
        long base = m.regionClass >= 0 && cls <= PERSIST_MAX_CLASS ? allocRegion(cls) : -1;
        if (base >= 0) {
            if (m.ebo != 0) { GL30.glDeleteBuffers(m.ebo); m.ebo = 0; }
            m.indexRegionBase = m.indexRegionOffset = base;
            m.indexRegionClass = cls;
            persistWrite(base, indices);
            return;
        }
        if (m.ebo == 0) m.ebo = GL30.glGenBuffers();
        // COPY_WRITE binding does not mutate another VAO's index buffer.
        GL30.glBindBuffer(org.lwjgl.opengl.GL31.GL_COPY_WRITE_BUFFER, m.ebo);
        GL30.glBufferData(org.lwjgl.opengl.GL31.GL_COPY_WRITE_BUFFER, indices, GL15.GL_STATIC_DRAW);
        GL30.glBindBuffer(org.lwjgl.opengl.GL31.GL_COPY_WRITE_BUFFER, 0);
        if(!m.dynamic)checkStaticAllocation();
    }

    private void ensureMeshVao(OpenGLMesh m) {
        if (m.vao == 0) { m.vao = GL30.glGenVertexArrays(); m.vaoDirty = true; }
        if (!m.vaoDirty) return;
        pointAttribs(m.vao, m.regionClass >= 0 ? persistVbo : m.vbo, m.layout,
                m.regionClass >= 0 ? m.regionOffset : 0L);
        bindVao(m.vao);
        GL30.glBindBuffer(GL30.GL_ELEMENT_ARRAY_BUFFER,
                m.indexRegionClass >= 0 ? persistVbo : m.ebo);
        m.vaoDirty = false;
    }

    /** Actual arena capacity after allocation fallback, not requested size. */
    public long terrainArenaCapacity(){
        ensurePersistStore();
        return allocator==null?0:allocator.capacity;
    }
    private void ensurePersistStore() {
        if (storeAttempted) return;
        storeAttempted = true;
        if (!GL.getCapabilities().OpenGL32) return;
        // A hard 6 GiB allocation caused residency/VRAM pressure even on
        // high-end cards. Choose a bounded power-of-two arena (configurable).
        int mb = Math.max(64, Math.min(2048, Integer.getInteger("openvoxel.meshArenaMB", 512)));
        long requested = (long)Integer.highestOneBit(mb) << 20;
        boolean storage = GL.getCapabilities().OpenGL44;
        for (long size = requested; size >= (64L << 20); size >>>= 1) {
            int cand = GL30.glGenBuffers();
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, cand);
            while (GL11.glGetError() != GL11.GL_NO_ERROR) { }
            if (storage) {
                GL44.glBufferStorage(GL30.GL_ARRAY_BUFFER, size,
                        GL44.GL_DYNAMIC_STORAGE_BIT | GL30.GL_MAP_WRITE_BIT
                                | GL44.GL_MAP_PERSISTENT_BIT | GL44.GL_MAP_COHERENT_BIT);
            } else GL30.glBufferData(GL30.GL_ARRAY_BUFFER, size, GL15.GL_STATIC_DRAW);
            if (GL11.glGetError() != GL11.GL_NO_ERROR) {
                GL30.glDeleteBuffers(cand);
                continue;
            }
            persistVbo = cand;
            allocator = new GpuRegionAllocator(size);
            if (storage) {
                long ptr = GL30.nglMapBufferRange(GL30.GL_ARRAY_BUFFER, 0L, size,
                        GL30.GL_MAP_WRITE_BIT | GL44.GL_MAP_PERSISTENT_BIT | GL44.GL_MAP_COHERENT_BIT);
                int err = GL11.glGetError();
                if (ptr != 0 && err == GL11.GL_NO_ERROR) persistPtr = ptr;
            }
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
            net.openvoxel.engine.rendering.RenderStats.log("MESH-ARENA bytes=" + size
                    + " coherent=" + (persistPtr != 0));
            return;
        }
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
    }

    private void persistWrite(long offset, java.nio.ByteBuffer data) {
        int len = data.remaining();
        if (len <= 0) return;
        net.openvoxel.engine.rendering.RenderStats.drainBytes += len;
        if (persistPtr != 0L) {
            org.lwjgl.system.MemoryUtil.memCopy(
                org.lwjgl.system.MemoryUtil.memAddress(data), persistPtr + offset, len);
            return;
        }
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, persistVbo);
        GL30.glBufferSubData(GL30.GL_ARRAY_BUFFER, offset, data);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
    }

    private void persistWrite(long offset, java.nio.FloatBuffer data) {
        int len = data.remaining() * 4;
        if (len <= 0) return;
        if (persistPtr != 0L) {
            org.lwjgl.system.MemoryUtil.memCopy(
                org.lwjgl.system.MemoryUtil.memAddress(data), persistPtr + offset, len);
            return;
        }
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, persistVbo);
        GL30.glBufferSubData(GL30.GL_ARRAY_BUFFER, offset, data);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
    }

    // Coherent writes do not require glFlushMappedBufferRange. SubData
    // already copies before returning. Kept as an API-compatible no-op.
    public static void flushPersistPending() { }

    private void freeRegion(long offset, int cls) {
        retiring.add(new long[]{offset, cls});
        pendingFreeBytes+=1L<<cls;
    }
    private void releaseRetired(long[] r){
        allocator.release(r[0],(int)r[1]);
        pendingFreeBytes-=1L<<(int)r[1];
    }
    /** Do not turn retired in-flight arena storage into a new private-buffer
     * allocation storm. Let GPU fences release it first, without blocking. */
    public boolean terrainUploadBackpressured(){
        if(allocator==null)return false;
        promotePendings();
        return pendingFreeBytes>=Math.max(8L<<20,allocator.capacity/8);
    }
    public static final class MeshMemoryException extends RuntimeException {
        public MeshMemoryException(String message){super(message);}
    }
    private static void checkStaticAllocation(){
        int error=GL11.glGetError();
        if(error==GL11.GL_OUT_OF_MEMORY)throw new MeshMemoryException("OpenGL terrain buffer allocation exhausted");
        if(error!=GL11.GL_NO_ERROR)throw new IllegalStateException("OpenGL static mesh upload error 0x"+Integer.toHexString(error));
    }

    private void promotePendings() {
        if (retired.isEmpty()) return;
        long now = System.nanoTime();
        if (now - lastFencePollNs < 1_000_000L) return;
        lastFencePollNs = now;
        while (!retired.isEmpty()) {
            RetiredBatch b = retired.peek();
            int status = GL32.glClientWaitSync(b.fence, 0, 0L);
            if (status != GL32.GL_ALREADY_SIGNALED && status != GL32.GL_CONDITION_SATISFIED) return;
            retired.remove();
            GL32.glDeleteSync(b.fence);
            for(long[] r:b.regions)releaseRetired(r);
        }
    }

    private long allocRegion(int cls) {
        long p = allocator.allocate(cls);
        if (p >= 0) return p;
        promotePendings();
        return allocator.allocate(cls);
    }

    private void logSpill(long bytes) {
        long now = System.nanoTime();
        if (now - lastSpillLogNanos < 1_000_000_000L) return;
        lastSpillLogNanos = now;
        net.openvoxel.engine.rendering.RenderStats.log("MESH-ARENA-SPILL bytes=" + bytes
                + " resident=" + allocator.allocatedBytes + "/" + allocator.capacity);
    }

    private void pointAttribs(int vao, int buffer, Gfx.VertexLayout layout, long baseOffset) {
        bindVao(vao);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, buffer);
        int stride = layout.strideBytes;
        long off = baseOffset;
        int[] counts = layout.counts, types = layout.types;
        for (int i = 0; i < counts.length; i++) {
            int glType, compBytes;
            boolean normalized;
            switch (types[i]) {
                case Gfx.VertexLayout.T_USHORT_NORM:
                    glType = GL11.GL_UNSIGNED_SHORT; normalized = true; compBytes = 2; break;
                case Gfx.VertexLayout.T_UBYTE_NORM:
                    glType = GL11.GL_UNSIGNED_BYTE; normalized = true; compBytes = 1; break;
                default:
                    glType = GL11.GL_FLOAT; normalized = false; compBytes = 4; break;
            }
            GL30.glVertexAttribPointer(i, counts[i], glType, normalized, stride, off);
            GL30.glEnableVertexAttribArray(i);
            off += counts[i] * (long) compBytes;
        }
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        bindVao(0);
    }

    @Override
    public void drawMesh(GfxMesh mesh, boolean asLines) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        if (m.count <= 0) return;
        ensureMeshVao(m);
        bindVao(m.vao);
        if (m.indexCount > 0) {
            GL11.glDrawElements(asLines ? GL11.GL_LINES : GL11.GL_TRIANGLES,
                    m.indexCount, GL11.GL_UNSIGNED_SHORT,
                    m.indexRegionOffset >= 0 ? m.indexRegionOffset : 0L);
        } else {
            GL30.glDrawArrays(asLines ? GL11.GL_LINES : GL11.GL_TRIANGLES, 0, m.count);
        }
    }

    @Override
    public void drawMeshRange(GfxMesh mesh, int firstVertex, int vertexCount, boolean asLines) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        if (vertexCount <= 0) return;
        ensureMeshVao(m);
        bindVao(m.vao);
        GL30.glDrawArrays(asLines ? GL11.GL_LINES : GL11.GL_TRIANGLES, firstVertex, vertexCount);
    }

    private int sharedVao;
    private Gfx.VertexLayout sharedLayout;
    private java.nio.IntBuffer multiCounts, multiBases;
    private org.lwjgl.PointerBuffer multiOffsets;
    private int multiCount;

    @Override
    public boolean supportsMultiDraw() {
        return persistVbo != 0 && GL.getCapabilities().OpenGL32;
    }

    private void ensureSharedVao(Gfx.VertexLayout layout) {
        if (sharedVao != 0 && layout.equals(sharedLayout)) return;
        if (sharedVao == 0) sharedVao = GL30.glGenVertexArrays();
        pointAttribs(sharedVao, persistVbo, layout, 0L);
        bindVao(sharedVao);
        GL30.glBindBuffer(GL30.GL_ELEMENT_ARRAY_BUFFER, persistVbo);
        sharedLayout = layout;
    }

    @Override public void beginMultiDraw(Gfx.VertexLayout layout) {
        ensureSharedVao(layout);
        bindVao(sharedVao);
        multiCount = 0;
    }

    @Override public boolean addMultiDraw(GfxMesh mesh) {
        OpenGLMesh m = (OpenGLMesh)mesh;
        if (m.dynamic || m.indexCount <= 0 || m.regionClass < 0 || m.indexRegionClass < 0
                || !m.layout.equals(sharedLayout)) return false;
        if (multiCounts == null || multiCount == multiCounts.capacity()) growMultiCmd(multiCount + 1);
        multiCounts.put(multiCount, m.indexCount);
        multiBases.put(multiCount, (int)(m.regionOffset / m.strideBytes));
        multiOffsets.put(multiCount, m.indexRegionOffset);
        multiCount++;
        return true;
    }

    @Override public void endMultiDraw() {
        if (multiCount == 0) return;
        bindVao(sharedVao);
        multiCounts.position(0).limit(multiCount);
        multiBases.position(0).limit(multiCount);
        multiOffsets.position(0).limit(multiCount);
        GL32.glMultiDrawElementsBaseVertex(GL11.GL_TRIANGLES, multiCounts,
                GL11.GL_UNSIGNED_SHORT, multiOffsets, multiBases);
        multiCounts.clear(); multiBases.clear(); multiOffsets.clear();
        net.openvoxel.engine.rendering.RenderStats.multiDrawCalls++;
        multiCount = 0;
    }

    private void growMultiCmd(int need) {
        int cap = multiCounts == null ? 256 : multiCounts.capacity();
        while (cap < need) cap <<= 1;
        java.nio.IntBuffer counts = MemoryUtil.memAllocInt(cap);
        java.nio.IntBuffer bases = MemoryUtil.memAllocInt(cap);
        org.lwjgl.PointerBuffer offsets = MemoryUtil.memAllocPointer(cap);
        if (multiCounts != null) {
            for (int i = 0; i < multiCount; i++) {
                counts.put(i, multiCounts.get(i)); bases.put(i, multiBases.get(i));
                offsets.put(i, multiOffsets.get(i));
            }
            MemoryUtil.memFree(multiCounts); MemoryUtil.memFree(multiBases); MemoryUtil.memFree(multiOffsets);
        }
        multiCounts = counts; multiBases = bases; multiOffsets = offsets;
    }

    private static final boolean DIRECT_MULTI_DRAW = Boolean.getBoolean("openvoxel.directMultiDraw");
    private static final class CachedBatch {
        final int vbo;
        long revision = Long.MIN_VALUE;
        final java.util.ArrayList<DrawSegment> segments = new java.util.ArrayList<>();
        CachedBatch(int vbo) { this.vbo = vbo; }
    }
    private static final class DrawSegment {
        final int first;
        int count;
        final GfxMesh privateMesh;
        DrawSegment(int first,GfxMesh privateMesh) { this.first=first;this.privateMesh=privateMesh; }
    }
    private final java.util.IdentityHashMap<java.util.List<GfxMesh>, CachedBatch> cachedBatches =
            new java.util.IdentityHashMap<>();
    private ByteBuffer commandScratch;

    @Override public void drawMeshBatch(Gfx.VertexLayout layout, java.util.List<GfxMesh> meshes, long revision) {
        if (meshes.isEmpty()) return;
        if (meshes.size() < 4 || DIRECT_MULTI_DRAW || !supportsMultiDraw() || !GL.getCapabilities().OpenGL43) {
            Gfx.super.drawMeshBatch(layout, meshes, revision);
            return;
        }
        CachedBatch batch = cachedBatches.get(meshes);
        if (batch == null) {
            batch = new CachedBatch(GL30.glGenBuffers());
            cachedBatches.put(meshes, batch);
        }
        if (batch.revision != revision) {
            batch.revision = revision;
            batch.segments.clear();
            int bytes = Math.multiplyExact(meshes.size(),20);
            if (commandScratch == null || commandScratch.capacity() < bytes) {
                if (commandScratch != null) MemoryUtil.memFree(commandScratch);
                int cap=5120;
                while(cap<bytes)cap=Math.multiplyExact(cap,2);
                commandScratch=MemoryUtil.memAlloc(cap);
            }
            commandScratch.clear();
            int command=0;
            DrawSegment run=null;
            for (int i=0;i<meshes.size();i++) {
                OpenGLMesh m=(OpenGLMesh)meshes.get(i);
                if (m.dynamic || m.indexCount<=0 || m.regionClass<0 || m.indexRegionClass<0
                        || !m.layout.equals(layout)) {
                    run=null;
                    batch.segments.add(new DrawSegment(0,m));
                    continue;
                }
                if(run==null) {
                    run=new DrawSegment(command,null);
                    batch.segments.add(run);
                }
                run.count++;
                command++;
                commandScratch.putInt(m.indexCount).putInt(1)
                        .putInt((int)(m.indexRegionOffset>>>1))
                        .putInt((int)(m.regionOffset/m.strideBytes)).putInt(0);
            }
            if(command>0) {
                commandScratch.flip();
                GL15.glBindBuffer(GL43.GL_DRAW_INDIRECT_BUFFER,batch.vbo);
                GL30.glBufferData(GL43.GL_DRAW_INDIRECT_BUFFER,commandScratch,GL15.GL_STREAM_DRAW);
                GL15.glBindBuffer(GL43.GL_DRAW_INDIRECT_BUFFER,0);
            }
        }
        // Preserve draw order, even when an arena spill splits a shared run.
        // The shared commands stay on the GPU until the plan revision changes.
        GL15.glBindBuffer(GL43.GL_DRAW_INDIRECT_BUFFER,batch.vbo);
        for(DrawSegment segment:batch.segments) {
            if(segment.privateMesh!=null) {
                drawMesh(segment.privateMesh,false);
            } else {
                ensureSharedVao(layout);
                bindVao(sharedVao);
                GL43.glMultiDrawElementsIndirect(GL11.GL_TRIANGLES,GL11.GL_UNSIGNED_SHORT,
                        segment.first*20L,segment.count,0);
                net.openvoxel.engine.rendering.RenderStats.multiDrawCalls++;
            }
        }
        GL15.glBindBuffer(GL43.GL_DRAW_INDIRECT_BUFFER,0);
    }

    @Override public void releaseDrawBatch(java.util.List<GfxMesh> meshes) {
        CachedBatch batch = cachedBatches.remove(meshes);
        if (batch != null) GL15.glDeleteBuffers(batch.vbo);
    }

    public void warmMeshPool(int[] attribSizes, int count) {
        warmMeshPool(Gfx.VertexLayout.floats(attribSizes), count);
    }

    public void warmMeshPool(Gfx.VertexLayout layout, int count) {
        java.util.ArrayList<GfxMesh> made = new java.util.ArrayList<>(count);
        for (int i = 0; i < count; i++) made.add(createMesh(layout, false));
        for (GfxMesh m : made) deleteMesh(m);
        net.openvoxel.engine.rendering.RenderStats.log(
                "MESH-POOL-WARM layout=" + java.util.Arrays.toString(layout.encoded)
                        + " count=" + count);
    }

    @Override public void deleteMesh(GfxMesh mesh) {
        OpenGLMesh m = (OpenGLMesh)mesh;
        if (m.regionClass >= 0) {
            freeRegion(m.regionBase, m.regionClass);
            m.regionClass = -1; m.regionBase = m.regionOffset = -1;
        }
        if (m.indexRegionClass >= 0) {
            freeRegion(m.indexRegionBase, m.indexRegionClass);
            m.indexRegionClass = -1; m.indexRegionBase = m.indexRegionOffset = -1;
        }
        if (m.dynamic) {
            long key = meshPoolKey(m.layout.encoded, true);
            java.util.ArrayDeque<OpenGLMesh> pool = meshPool.computeIfAbsent(key, k -> new java.util.ArrayDeque<>());
            if (pool.size() < 16) {
                m.count = 0; m.indexCount = 0;
                pool.add(m);
                return;
            }
        }
        destroyMeshObjects(m);
    }

    private void destroyMeshObjects(OpenGLMesh m) {
        if (m.vao != 0) {
            if (stVao == m.vao) { GL30.glBindVertexArray(0); stVao = 0; }
            GL30.glDeleteVertexArrays(m.vao);
        }
        if (m.vbo != 0) GL30.glDeleteBuffers(m.vbo);
        if (m.ebo != 0) GL30.glDeleteBuffers(m.ebo);
    }

    @Override public void dispose() {
        // Context is still current. Drain GPU ownership before destroying the arena.
        GL11.glFinish();
        for (RetiredBatch b : retired) GL32.glDeleteSync(b.fence);
        retired.clear(); retiring.clear();
        for (java.util.ArrayDeque<OpenGLMesh> pool : meshPool.values())
            for (OpenGLMesh m : pool) destroyMeshObjects(m);
        meshPool.clear();
        if (sharedVao != 0) GL30.glDeleteVertexArrays(sharedVao);
        if (persistVbo != 0) {
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, persistVbo);
            if (persistPtr != 0L) GL30.glUnmapBuffer(GL30.GL_ARRAY_BUFFER);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
            GL30.glDeleteBuffers(persistVbo);
        }
        if (multiCounts != null) { MemoryUtil.memFree(multiCounts); MemoryUtil.memFree(multiBases); MemoryUtil.memFree(multiOffsets); }
        for (CachedBatch batch : cachedBatches.values()) GL15.glDeleteBuffers(batch.vbo);
        cachedBatches.clear();
        if (commandScratch != null) MemoryUtil.memFree(commandScratch);
    }

    private static final class OpenGLMesh implements GfxMesh {
        int vao;
        boolean vaoDirty;
        int vbo; // created lazily for legacy (non-persistent) static meshes
        long vboBytes; // driver-side capacity of vbo - SubData while it fits
        final int usage;
        final boolean dynamic;
        int count;
        int ebo;        // element buffer (0 = none); EBO binding lives in the VAO
        int indexCount; // >0 → drawMesh draws indexed (TRIANGLES only)
        final Gfx.VertexLayout layout;
        final int strideBytes;
        boolean legacy;       // persistent store unavailable/exhausted
        long regionBase = -1; // raw region base (what freeRegion takes)
        long regionOffset = -1;
        int regionClass = -1;
        long indexRegionBase = -1;
        long indexRegionOffset = -1;
        int indexRegionClass = -1;
        OpenGLMesh(int vao, int vbo, int usage, Gfx.VertexLayout layout) {
            this.vao = vao; this.vbo = vbo; this.usage = usage;
            this.dynamic = usage == GL15.GL_DYNAMIC_DRAW;
            this.layout = layout;
            this.strideBytes = layout.strideBytes;
        }
    }

    private static final class OpenGLProgram implements GfxProgram {
        private final int id;
        OpenGLProgram(int id) { this.id = id; }
        @Override public int nativeId() { return id; }
    }
}
