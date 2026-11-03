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
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GL;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryUtil;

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

    // ---- persistent static vertex store (GL 4.4 buffer storage) ----
    // Chunk remeshes used to glBufferData-realloc a VBO the GPU might still
    // be reading; when the A750's allocator had to reclaim VRAM from
    // in-flight work, ONE upload blocked 10-20ms (the uncapped-fps spikes).
    // Static meshes now live in one coherent persistent-mapped buffer:
    // uploads are plain memcpys with zero GL calls and zero allocations.
    // Region reuse is guarded by the previous frame's fence.
    private static long PERSIST_BYTES = 128L << 20; // set by ensurePersistStore
    /** Throttle for the PERSIST-SPILL diagnostic line. */
    private static long lastSpillLogNanos;
    private static final int PERSIST_MIN_CLASS = 15; // 2^15 = 32KB
    private static final int PERSIST_MAX_CLASS = 23; // 2^23 = 8MB
    /** Ready-to-reuse regions per size class: {offset} pairs. Fed only by
     *  promotePendings() — every entry here is already GPU-retired, so
     *  allocation is a pure queue poll with zero GL calls. */
    @SuppressWarnings("unchecked")
    private final java.util.ArrayDeque<long[]>[] persistFree =
            new java.util.ArrayDeque[PERSIST_MAX_CLASS - PERSIST_MIN_CLASS + 1];
    { for (int i = 0; i < persistFree.length; i++) persistFree[i] = new java.util.ArrayDeque<>(); }
    /** Regions freed but not yet retired by the GPU, FIFO by frame. Fences
     *  retire in order, so promotion stops at the first unretired head —
     *  never scan the whole list (the old per-entry fence check was the
     *  3-4ms per-upload cost during churn). Entries: {offset, frame, class}. */
    private final java.util.ArrayDeque<long[]> pendingFree = new java.util.ArrayDeque<>();
    private int persistVbo;
    private long bumpOffset;
    private long frameCounter;
    private final long[] fences = new long[512];
    private final long[] fenceFrames = new long[512];
    /** Set by uploadMeshData when the persistent store had no room for a
     *  batch. The renderer requeues the whole mesh and retries next tick —
     *  backpressure instead of blocking. Render-thread only. */
    public static volatile boolean uploadDeferred;
    /** One-shot diagnostics: verify the SubData landed and the draw-side
     *  VAO state points at the store. Each logs exactly one line, ever. */
    private boolean storeVerified, drawVerified;
    private int drawDumps;
    private boolean attribVerified;
    private boolean createVerified;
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
        // Frame fence for the persistent store: regions are recycled only
        // after their frame's fence signals. 512-frame ring — at uncapped
        // fps the CPU runs far ahead of the GPU once uploads stop blocking,
        // and a 64-frame window (32ms at 2000fps) was exceeded during load
        // churn, recycling regions the GPU still read (aliased geometry).
        frameCounter++;
        int slot = (int) (frameCounter & 511L);
        if (fences[slot] != 0L) GL32.glDeleteSync(fences[slot]);
        fences[slot] = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        fenceFrames[slot] = frameCounter;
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
    // Mesh recycling: chunk remeshes (block edits, lighting cascades,
    // generation) replace existing meshes constantly, and each replacement
    // used to pay a full glGenVertexArrays + attrib setup + glGenBuffers on
    // the render thread, plus glDelete* for the old mesh — all inside the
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
        int[] encoded = layout.encoded;
        long key = meshPoolKey(encoded, dynamic);
        java.util.ArrayDeque<OpenGLMesh> pool = meshPool.get(key);
        OpenGLMesh recycled = (pool == null) ? null : pool.poll();
        if (recycled != null) {
            // Exact-layout guard: the pool key is a hash, so verify before
            // trusting a recycled VAO's attrib pointers.
            if (java.util.Arrays.equals(recycled.layout.encoded, encoded)
                    && (dynamic ? recycled.usage == GL15.GL_DYNAMIC_DRAW
                                 : recycled.usage == GL15.GL_STATIC_DRAW)) {
                return recycled;
            }
            // Hash collision (never in practice): destroy and create fresh.
            GL30.glDeleteVertexArrays(recycled.vao);
            if (recycled.vbo != 0) GL30.glDeleteBuffers(recycled.vbo);
        }
        int vao = GL30.glGenVertexArrays();
        bindVao(vao);
        int vbo;
        if (dynamic) {
            vbo = GL30.glGenBuffers();
        } else {
            ensurePersistStore();
            // vertex data lives in the persistent shared store; without
            // GL 4.4, fall back to a private VBO (legacy upload path)
            vbo = (persistVbo == 0) ? GL30.glGenBuffers() : 0;
        }
        if (dynamic) {
            // Dynamic meshes upload via glBufferData into the same VBO every
            // frame and are never re-pointed — they need creation arming.
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, vbo);
            pointAttribs(vao, vbo, layout, 0);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        }
        // Static meshes are NOT armed here: every static upload path
        // (persistent-store and legacy) re-points attribs before the mesh
        // can draw, so creation arming was pure per-create cost — and on
        // Intel GL the attrib-pointer validation is the expensive part of
        // glGenVertexArrays+arm (2-4ms per pool miss during exploration).
        if (!createVerified && !dynamic) {
            createVerified = true;
            bindVao(vao); // still armed from the loop above — verify it took
            int err = GL11.glGetError();
            int ab = GL11.glGetInteger(GL20.GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING);
            int en = GL11.glGetInteger(GL20.GL_VERTEX_ATTRIB_ARRAY_ENABLED);
            net.openvoxel.engine.rendering.RenderStats.log("PERSIST-CREATE vao=" + vao
                    + " attrib0Buf=" + ab + " attrib0Enabled=" + en
                    + " glErr=0x" + Integer.toHexString(err));
            bindVao(0);
        }
        bindVao(0);
        OpenGLMesh m = new OpenGLMesh(vao, vbo,
                dynamic ? GL15.GL_DYNAMIC_DRAW : GL15.GL_STATIC_DRAW, layout);
        return m;
    }

    @Override
    public void uploadMeshData(GfxMesh mesh, java.nio.FloatBuffer data, int floatCount) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        m.count = floatCount * Float.BYTES / m.strideBytes;
        if (m.dynamic) {
            bindVao(m.vao);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, m.vbo);
            GL30.glBufferData(GL30.GL_ARRAY_BUFFER, data, m.usage);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
            bindVao(0);
            return;
        }
        // Static mesh: upload into the persistent store via SubData.
        if (floatCount == 0) return; // empty mesh keeps its (absent) region
        long bytes = (long) floatCount * Float.BYTES;
        if (m.legacy || persistVbo == 0) {
            legacyUpload(m, data);
            return;
        }
        int c = regionClassFor(bytes);
        if (bytes > (1L << c)) { // over 4MB — doesn't fit the store
            m.legacy = true;
            legacyUpload(m, data);
            return;
        }
        // Fresh region every upload; the old one is recycled only after the
        // GPU retires the frame that last used it (signalled-fence check).
        // Region reuse being fence-gated means the GPU is provably NOT
        // reading the target — SubData can never hit a driver implicit-sync
        // stall (the original 8-20ms bug), and the driver stages the copy
        // from our cached buffer and DMAs it asynchronously.
        long tA = System.nanoTime();
        long[] reg = allocRegion(c);
        float aMs = (System.nanoTime() - tA) / 1_000_000f;
        net.openvoxel.engine.rendering.RenderStats.drainAllocMs += aMs;
        if (aMs > net.openvoxel.engine.rendering.RenderStats.drainAllocMaxMs)
            net.openvoxel.engine.rendering.RenderStats.drainAllocMaxMs = aMs;
        if (reg == null) {
            // Store full: spill to a private VBO instead of deferring. The
            // fixed store cannot hold an unbounded world, and deferring
            // wedged the pipeline (gen=48/0/0, permanent holes) because
            // nothing evicts live meshes and allocRegion never blocks.
            // Legacy VBOs are the overflow valve; later uploads return to
            // the store as regions free up (chunk unload / remesh).
            if (System.nanoTime() - lastSpillLogNanos > 1_000_000_000L) {
                lastSpillLogNanos = System.nanoTime();
                net.openvoxel.engine.rendering.RenderStats.log("PERSIST-SPILL cls=" + c
                        + " bytes=" + bytes);
            }
            if (m.regionClass >= 0) {
                freeRegion(m.regionOffset, m.regionClass);
                m.regionOffset = 0;
                m.regionClass = -1;
            }
            legacyUpload(m, data);
            return;
        }
        if (m.regionClass >= 0) freeRegion(m.regionOffset, m.regionClass);
        m.regionOffset = reg[0];
        m.regionClass = (int) reg[1];
        long tB = System.nanoTime();
        pointAttribs(m.vao, persistVbo, m.layout, reg[0]);
        float bMs = (System.nanoTime() - tB) / 1_000_000f;
        net.openvoxel.engine.rendering.RenderStats.drainAttribMs += bMs;
        if (bMs > net.openvoxel.engine.rendering.RenderStats.drainAttribMaxMs)
            net.openvoxel.engine.rendering.RenderStats.drainAttribMaxMs = bMs;
        long tC = System.nanoTime();
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, persistVbo);
        GL30.glBufferSubData(GL30.GL_ARRAY_BUFFER, m.regionOffset, data);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        float cMs = (System.nanoTime() - tC) / 1_000_000f;
        net.openvoxel.engine.rendering.RenderStats.drainSubMs += cMs;
        if (cMs > net.openvoxel.engine.rendering.RenderStats.drainSubMaxMs)
            net.openvoxel.engine.rendering.RenderStats.drainSubMaxMs = cMs;
        if (!storeVerified) {
            storeVerified = true;
            int err1 = GL11.glGetError();
            java.nio.FloatBuffer back = org.lwjgl.BufferUtils.createFloatBuffer(16);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, persistVbo);
            GL30.glGetBufferSubData(GL30.GL_ARRAY_BUFFER, m.regionOffset, back);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
            int err2 = GL11.glGetError();
            StringBuilder sb = new StringBuilder("PERSIST-VERIFY off=").append(m.regionOffset)
                    .append(" cls=").append(m.regionClass).append(" vbo=").append(persistVbo)
                    .append(" subErr=0x").append(Integer.toHexString(err1))
                    .append(" getErr=0x").append(Integer.toHexString(err2)).append(" src=");
            for (int i = 0; i < 4; i++) sb.append(data.get(i)).append(',');
            sb.append(" gpu=");
            for (int i = 0; i < 4; i++) sb.append(back.get(i)).append(',');
            net.openvoxel.engine.rendering.RenderStats.log(sb.toString());
        }
    }

    private void legacyUpload(OpenGLMesh m, java.nio.FloatBuffer data) {
        if (m.vbo == 0) m.vbo = GL30.glGenBuffers();
        // ALWAYS re-point: a recycled mesh may arrive here with vbo != 0 but
        // its VAO still aimed at a freed persistent-store region (store →
        // spill → store → pool → spill). Skipping this made the mesh draw
        // whatever chunk now owns that region — "wrong chunk" geometry and
        // giant screen-filling triangles when standing inside it.
        long tA = System.nanoTime();
        pointAttribs(m.vao, m.vbo, m.layout, 0);
        float aMs = (System.nanoTime() - tA) / 1_000_000f;
        net.openvoxel.engine.rendering.RenderStats.drainAttribMs += aMs;
        if (aMs > net.openvoxel.engine.rendering.RenderStats.drainAttribMaxMs)
            net.openvoxel.engine.rendering.RenderStats.drainAttribMaxMs = aMs;
        long t = System.nanoTime();
        bindVao(m.vao);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, m.vbo);
        long bytes = (long) data.remaining() * Float.BYTES;
        if (bytes <= m.vboBytes) {
            // Fits the existing allocation: glBufferData every upload was the
            // Intel driver slow path (~1-17ms per realloc under load).
            GL30.glBufferSubData(GL30.GL_ARRAY_BUFFER, 0, data);
        } else {
            // Grow with headroom so same-size remeshes don't reallocate.
            long cap = Math.max(bytes + (bytes >> 2), 1L << 20);
            GL30.glBufferData(GL30.GL_ARRAY_BUFFER, cap, m.usage);
            GL30.glBufferSubData(GL30.GL_ARRAY_BUFFER, 0, data);
            m.vboBytes = cap;
        }
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        bindVao(0);
        float ms = (System.nanoTime() - t) / 1_000_000f;
        net.openvoxel.engine.rendering.RenderStats.drainSubMs += ms;
        if (ms > net.openvoxel.engine.rendering.RenderStats.drainSubMaxMs)
            net.openvoxel.engine.rendering.RenderStats.drainSubMaxMs = ms;
    }

    /** Packed-layout upload: byte-identical flow to the FloatBuffer path
     *  (dynamic → glBufferData; static → persistent store SubData, legacy
     *  spill on full/oversize), but for ByteBuffer vertex data. */
    @Override
    public void uploadMeshData(GfxMesh mesh, java.nio.ByteBuffer data, int byteCount) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        m.count = byteCount / m.strideBytes;
        if (m.dynamic) {
            bindVao(m.vao);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, m.vbo);
            GL30.glBufferData(GL30.GL_ARRAY_BUFFER, data, m.usage);
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
            bindVao(0);
            return;
        }
        if (byteCount == 0) return;
        long bytes = byteCount;
        if (m.legacy || persistVbo == 0) {
            legacyUploadBytes(m, data);
            return;
        }
        int c = regionClassFor(bytes);
        if (bytes > (1L << c)) {
            m.legacy = true;
            legacyUploadBytes(m, data);
            return;
        }
        long[] reg = allocRegion(c);
        if (reg == null) {
            if (System.nanoTime() - lastSpillLogNanos > 1_000_000_000L) {
                lastSpillLogNanos = System.nanoTime();
                net.openvoxel.engine.rendering.RenderStats.log("PERSIST-SPILL cls=" + c
                        + " bytes=" + bytes);
            }
            if (m.regionClass >= 0) {
                freeRegion(m.regionOffset, m.regionClass);
                m.regionOffset = 0;
                m.regionClass = -1;
            }
            legacyUploadBytes(m, data);
            return;
        }
        if (m.regionClass >= 0) freeRegion(m.regionOffset, m.regionClass);
        m.regionOffset = reg[0];
        m.regionClass = (int) reg[1];
        pointAttribs(m.vao, persistVbo, m.layout, reg[0]);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, persistVbo);
        GL30.glBufferSubData(GL30.GL_ARRAY_BUFFER, m.regionOffset, data);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
    }

    private void legacyUploadBytes(OpenGLMesh m, java.nio.ByteBuffer data) {
        if (m.vbo == 0) m.vbo = GL30.glGenBuffers();
        // ALWAYS re-point (see legacyUpload): a recycled mesh may arrive
        // with its VAO aimed at a freed persistent-store region.
        pointAttribs(m.vao, m.vbo, m.layout, 0);
        long t = System.nanoTime();
        bindVao(m.vao);
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, m.vbo);
        long bytes = data.remaining();
        if (bytes <= m.vboBytes) {
            GL30.glBufferSubData(GL30.GL_ARRAY_BUFFER, 0, data);
        } else {
            long cap = Math.max(bytes + (bytes >> 2), 1L << 20);
            GL30.glBufferData(GL30.GL_ARRAY_BUFFER, cap, m.usage);
            GL30.glBufferSubData(GL30.GL_ARRAY_BUFFER, 0, data);
            m.vboBytes = cap;
        }
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        bindVao(0);
        float ms = (System.nanoTime() - t) / 1_000_000f;
        net.openvoxel.engine.rendering.RenderStats.drainSubMs += ms;
        if (ms > net.openvoxel.engine.rendering.RenderStats.drainSubMaxMs)
            net.openvoxel.engine.rendering.RenderStats.drainSubMaxMs = ms;
    }

    /** Element buffer for indexed chunk meshes. The EBO binding is VAO
     *  state, so the bind happens with the mesh's VAO current — unbinding
     *  the EBO while a VAO is bound would clear the VAO's binding. */
    @Override
    public void uploadIndexData(GfxMesh mesh, java.nio.ByteBuffer indices, int indexCount) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        bindVao(m.vao);
        if (m.ebo == 0) m.ebo = GL30.glGenBuffers();
        GL30.glBindBuffer(GL30.GL_ELEMENT_ARRAY_BUFFER, m.ebo);
        GL30.glBufferData(GL30.GL_ELEMENT_ARRAY_BUFFER, indices, GL15.GL_STATIC_DRAW);
        bindVao(0); // leaves the VAO's EBO binding intact
        m.indexCount = indexCount;
    }

    private void ensurePersistStore() {
        if (persistVbo != 0) return;
        if (!GL.getCapabilities().OpenGL44) return; // legacy path everywhere
        // Immutable storage, NO CPU mapping. Uploads go through
        // glBufferSubData, which the driver stages from cached memory and
        // DMAs asynchronously. GL_DYNAMIC_STORAGE_BIT is REQUIRED for
        // SubData updates — with flags=0 the buffer is immutable AND
        // un-updatable, and every SubData raises GL_INVALID_OPERATION
        // (0x500) while the world renders as empty geometry.
        // Sizes tried largest-first with a GL error check after each: a
        // failed glBufferStorage leaves a buffer with NO data store, and
        // every later SubData silently no-ops.
        // 256MB was chronically full during exploration (~289 chunks x
        // 0.5-1.3MB merged meshes, plus up to 2x power-of-2 region waste)
        // — remeshes spilled to the legacy path, whose attrib re-point to
        // a DIFFERENT VBO costs 2-4ms on the Intel driver (the 2300->100
        // fps drops). 1GB fits the 8GB A750; falls back down the ladder
        // if the allocation fails.
        long[] sizes = {1L << 30, 512L << 20, 256L << 20, 128L << 20, 64L << 20};
        int vbo = 0;
        for (long size : sizes) {
            int cand = GL30.glGenBuffers();
            GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, cand);
            while (GL11.glGetError() != GL11.GL_NO_ERROR) {} // clear stale
            GL44.glBufferStorage(GL30.GL_ARRAY_BUFFER, size, GL44.GL_DYNAMIC_STORAGE_BIT);
            if (GL11.glGetError() == GL11.GL_NO_ERROR) {
                vbo = cand;
                PERSIST_BYTES = size;
                break;
            }
            GL30.glDeleteBuffers(cand); // failed — try the next size down
        }
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        if (vbo == 0) return; // no size worked — legacy path everywhere
        net.openvoxel.engine.rendering.RenderStats.log("PERSIST-STORE created bytes=" + PERSIST_BYTES);
        persistVbo = vbo;
    }

    private static int regionClassFor(long bytes) {
        int c = 64 - Long.numberOfLeadingZeros(bytes - 1); // ceil log2
        return Math.max(PERSIST_MIN_CLASS, Math.min(PERSIST_MAX_CLASS, c));
    }

    private void freeRegion(long offset, int c) {
        pendingFree.add(new long[]{offset, frameCounter, c});
    }

    /** Moves retired regions to their class's ready list. Stops at the first
     *  unretired head, so the common case is a single fence check. */
    private void promotePendings() {
        while (!pendingFree.isEmpty()) {
            long f = pendingFree.peek()[1];
            // Same-fence re-query throttle: fence status queries cost driver
            // time under GPU load, so don't hammer the same fence every drain
            // tick — but NEVER skip permanently. The head of pendingFree can
            // only change by promoting, and it can only promote by re-querying
            // its fence after it signals. A permanent skip deadlocks the
            // recycler: free lists never refill, the bump allocator eats the
            // whole store, and every upload spills to the slow legacy path
            // (the 2300->100 fps drops). Re-query at most once per 2ms.
            if (f == lastUnsignaledFrame
                    && System.nanoTime() - lastFenceQueryNanos < 2_000_000L) return;
            lastFenceQueryNanos = System.nanoTime();
            if (!fenceSignaled(f)) { lastUnsignaledFrame = f; return; }
            lastUnsignaledFrame = -1;
            // Fences retire in order: fence(f) covers every entry stamped
            // ≤ f — promote them all with no further queries.
            do {
                long[] e = pendingFree.poll();
                persistFree[(int) e[2] - PERSIST_MIN_CLASS].add(new long[]{e[0]});
            } while (!pendingFree.isEmpty() && pendingFree.peek()[1] <= f);
        }
    }
    /** Fence frame found unsignaled on the last query — skip re-querying it
     *  until a different (newer) frame reaches the head of pendingFree. */
    private long lastUnsignaledFrame = -1;
    /** Last fence status query, for the promotePendings re-query throttle. */
    private long lastFenceQueryNanos;

    /** Ready-region alloc — no GL calls on the fast path. Order: poll the
     *  class's ready list, promote pendings on a miss, steal from a larger
     *  class, then bump. Blocks only when the store is completely full.
     *  Returns {offset, actualClass} or null. */
    private long[] allocRegion(int c) {
        long[] e = persistFree[c - PERSIST_MIN_CLASS].poll();
        if (e == null) {
            promotePendings();
            e = persistFree[c - PERSIST_MIN_CLASS].poll();
        }
        if (e != null) return new long[]{e[0], c};
        for (int cc = c + 1; cc <= PERSIST_MAX_CLASS; cc++) { // steal larger
            long[] s = persistFree[cc - PERSIST_MIN_CLASS].poll();
            if (s != null) return new long[]{s[0], cc};
        }
        long size = 1L << c;
        if (bumpOffset + size <= PERSIST_BYTES) {
            long o = bumpOffset;
            bumpOffset += size;
            return new long[]{o, c};
        }
        // Store full: promote whatever retired (one fence query) and take
        // any large-enough region; still nothing → caller defers. NEVER
        // block on a fence here — that was the 13-17ms alloc stall.
        promotePendings();
        for (int cc = c; cc <= PERSIST_MAX_CLASS; cc++) {
            long[] r = persistFree[cc - PERSIST_MIN_CLASS].poll();
            if (r != null) return new long[]{r[0], cc};
        }
        return null;
    }

    /** Re-points a VAO's attribute pointers at (buffer, baseOffset). */
    private void pointAttribs(int vao, int buffer, Gfx.VertexLayout layout, long baseOffset) {
        bindVao(vao);
        if (!attribVerified) {
            attribVerified = true;
            int actual = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            net.openvoxel.engine.rendering.RenderStats.log("PERSIST-ATTRIB asked=" + vao
                    + " actualBound=" + actual + " stVao=" + stVao);
        }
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
            // Enable must live HERE, not only at creation: static meshes skip
            // creation arming entirely (upload arms them), and a disabled
            // attribute reads constant zero — degenerate triangles, blank world.
            GL30.glEnableVertexAttribArray(i);
            off += counts[i] * (long) compBytes;
        }
        GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
        bindVao(0);
    }

    /** Has the GPU retired everything submitted up to `frame`? Non-blocking. */
    private boolean fenceSignaled(long frame) {
        // 512-frame ring: at uncapped fps the CPU can run far ahead of the
        // GPU once uploads stop blocking — a 64-frame window (32ms at
        // 2000fps) got exceeded during load churn and regions were recycled
        // while the GPU still read them (aliased geometry / blank chunks).
        if (frame < 0 || frameCounter - frame >= 512) return true;
        int slot = (int) (frame & 511L);
        // No fence for this frame yet: the entry was freed during the CURRENT
        // frame, and its fence is only created at endFrame. Returning true
        // here recycled regions in the same drain tick they were freed —
        // SubData then overwrote bytes the GPU was still drawing (giant
        // corrupted triangles across the screen).
        if (fenceFrames[slot] != frame || fences[slot] == 0L) return false;
        // Status read, not a wait: glClientWaitSync(0) costs milliseconds on
        // Intel under GPU load; glGetSynci is a cheap status query.
        return GL32.glGetSynci(fences[slot], GL32.GL_SYNC_STATUS, null)
                == GL32.GL_SIGNALED;
    }


    @Override
    public void drawMesh(GfxMesh mesh, boolean asLines) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        if (m.count <= 0) return;
        bindVao(m.vao);
        if (drawDumps < 3 && !m.dynamic) {
            drawDumps++;
            int err = GL11.glGetError();
            int bound = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            int ab = GL11.glGetInteger(GL20.GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING);
            int en = GL11.glGetInteger(GL20.GL_VERTEX_ATTRIB_ARRAY_ENABLED);
            net.openvoxel.engine.rendering.RenderStats.log("PERSIST-DRAW#" + drawDumps
                    + " vao=" + m.vao + " actualBound=" + bound
                    + " count=" + m.count + " attrib0Buf=" + ab
                    + " attrib0Enabled=" + en + " persistVbo=" + persistVbo
                    + " glErr=0x" + Integer.toHexString(err)
                    + " regionOff=" + m.regionOffset + " legacy=" + m.legacy);
        }
        if (m.indexCount > 0) {
            GL11.glDrawElements(asLines ? GL11.GL_LINES : GL11.GL_TRIANGLES,
                    m.indexCount, GL11.GL_UNSIGNED_SHORT, 0L);
        } else {
            GL30.glDrawArrays(asLines ? GL11.GL_LINES : GL11.GL_TRIANGLES, 0, m.count);
        }
    }

    @Override
    public void drawMeshRange(GfxMesh mesh, int firstVertex, int vertexCount, boolean asLines) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        if (vertexCount <= 0) return;
        bindVao(m.vao);
        GL30.glDrawArrays(asLines ? GL11.GL_LINES : GL11.GL_TRIANGLES, firstVertex, vertexCount);
    }

    /**
     * Pre-stocks a mesh-pool bucket so first-time meshes during world load
     * recycle pooled VAOs instead of paying glGenVertexArrays mid-frame
     * (~0.4ms each on Intel GL — thousands of hitches during initial load).
     * Call once at renderer init (loading screen), where the cost is
     * invisible.
     */
    public void warmMeshPool(int[] attribSizes, int count) {
        warmMeshPool(Gfx.VertexLayout.floats(attribSizes), count);
    }

    /** Typed-layout variant (packed chunk meshes). */
    public void warmMeshPool(Gfx.VertexLayout layout, int count) {
        java.util.ArrayList<GfxMesh> made = new java.util.ArrayList<>(count);
        for (int i = 0; i < count; i++) made.add(createMesh(layout, false));
        for (GfxMesh m : made) deleteMesh(m);
        net.openvoxel.engine.rendering.RenderStats.log(
                "MESH-POOL-WARM layout=" + java.util.Arrays.toString(layout.encoded)
                        + " count=" + count);
    }

    @Override
    public void deleteMesh(GfxMesh mesh) {
        OpenGLMesh m = (OpenGLMesh) mesh;
        if (stVao == m.vao) stVao = 0; // GL unbinds a deleted VAO implicitly
        if (!m.dynamic && !m.legacy && m.regionClass >= 0) {
            // Persistent region: return to the free list (no GL call, no
            // storage free — the bytes stay committed to the shared buffer).
            freeRegion(m.regionOffset, m.regionClass);
            m.regionClass = -1;
            m.regionOffset = -1;
        }
        long key = meshPoolKey(m.layout.encoded,
                m.usage == GL15.GL_DYNAMIC_DRAW);
        java.util.ArrayDeque<OpenGLMesh> pool =
                meshPool.computeIfAbsent(key, k -> new java.util.ArrayDeque<>());
        if (pool.size() < MESH_POOL_MAX_PER_KEY) {
            // Keep the VAO+VBO objects, free private vertex storage (if any)
            // — the next uploadMeshData refills it. count=0 means a recycled
            // mesh that somehow gets drawn before upload is a no-op.
            m.count = 0;
            m.indexCount = 0; // EBO object kept; next uploadIndexData refills
            if (m.vbo != 0) {
                GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, m.vbo);
                GL30.glBufferData(GL30.GL_ARRAY_BUFFER, 0L, m.usage);
                GL30.glBindBuffer(GL30.GL_ARRAY_BUFFER, 0);
                m.vboBytes = 0;
            }
            pool.add(m);
            return;
        }
        GL30.glDeleteVertexArrays(m.vao);
        if (m.vbo != 0) GL30.glDeleteBuffers(m.vbo);
        if (m.ebo != 0) GL30.glDeleteBuffers(m.ebo);
    }

    private static final class OpenGLMesh implements GfxMesh {
        final int vao;
        int vbo; // created lazily for legacy (non-persistent) static meshes
        long vboBytes; // driver-side capacity of vbo — SubData while it fits
        final int usage;
        final boolean dynamic;
        int count;
        int ebo;        // element buffer (0 = none); EBO binding lives in the VAO
        int indexCount; // >0 → drawMesh draws indexed (TRIANGLES only)
        final Gfx.VertexLayout layout;
        final int strideBytes;
        boolean legacy;       // persistent store unavailable/exhausted
        long regionOffset = -1;
        int regionClass = -1;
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
