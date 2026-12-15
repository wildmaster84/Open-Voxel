package net.openvoxel.engine.rendering;

import net.openvoxel.engine.VoxelEngine;
import net.openvoxel.engine.input.InputHandler;
import net.openvoxel.engine.rendering.FaceRenderer.FaceDirection;
import net.openvoxel.engine.world.Chunk;
import net.openvoxel.engine.world.World;
import net.openvoxel.engine.world.AbstractBlock;
import net.openvoxel.engine.world.block.BlockState;
import net.openvoxel.engine.world.block.BlockType;

import org.joml.Matrix4f;
import org.joml.FrustumIntersection;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class Renderer {
    private final World world;
    private final Camera camera;

    private ShaderProgram shader;
    private ShaderProgram skyShader;
    private ShaderProgram overlayShader;

    private net.openvoxel.engine.gfx.GfxMesh skyMesh;
    private net.openvoxel.engine.gfx.GfxMesh overlayMesh;


    private final FloatBuffer matBuffer = MemoryUtil.memAllocFloat(16);

    // Reused per-frame temporaries — render() must not allocate (GC churn
    // shows up as frame-time spikes on the F3 overlay).
    private final Matrix4f tmpModel = new Matrix4f();

    // Pooled queue of opaque-pass-visible chunks that have translucent
    // geometry: the translucent pass replays these instead of re-sweeping
    // every chunk offset (which duplicated the map lookups, frustum test,
    // and camera math the opaque pass just did).
    private static final class TransItem { ChunkMesh mesh; float relX, relY, relZ; }
    private final java.util.ArrayList<TransItem> transQueue = new java.util.ArrayList<>(64);
    private int transQueueLen;
    private final Matrix4f tmpProjView = new Matrix4f();
    /** Own-player model position in camera space: feet are 1.6 below the eye. */
    private static final org.joml.Vector3f REL_PLAYER_POS =
            new org.joml.Vector3f(0f, (float) -Camera.EYE_OFFSET, 0f);
    private final FrustumIntersection tmpFrustum = new FrustumIntersection();
    private static final int[][] NB = {{0,-1},{0,1},{-1,0},{1,0}};
    private static final int[] OPP = {1, 0, 3, 2};
    /** Hoisted enum snapshot — tick() iterated BlockType.values(), which
     *  clones the backing array on EVERY call (per tick). */
    private static final BlockType[] VALUES = BlockType.values();
    /** Reused per-tick dedup set for animated-texture updates (was a fresh
     *  newSetFromMap(IdentityHashMap) per tick). Render thread only. */
    private final java.util.Set<Texture> seenAnimatedTextures =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** Primitive long-keyed mesh table — render thread only (drain / scan /
     *  evict / clear). The boxed-key HashMap allocated a Long per chunk per
     *  frame in the scan loop. */
    private final LongObjectHashMap<ChunkMesh> meshCache = new LongObjectHashMap<>(2048);
    private final ConcurrentLinkedQueue<PendingMesh> pendingUpdates = new ConcurrentLinkedQueue<>();

    /** Debug-overlay stats (cheap, called at most a few times per second). */
    public int getMeshCount() { return meshCache.size(); }
    public int getPendingMeshCount() { return pendingUpdates.size(); }
    /** Block-edit remeshes — separate lane so player edits aren't starved by chunk generation. */
    private final ConcurrentLinkedQueue<PendingMesh> pendingEditUpdates = new ConcurrentLinkedQueue<>();
    /** BUILDING markers: a build is in flight (submitted, result queued or
     *  meshing) — cleared the moment the result uploads, so "present" means
     *  strictly "in flight". Touched by the render thread (scan / drain /
     *  evict / clear), mesher workers (failure cleanup) and the net thread
     *  (invalidateChunk) — concurrent-safe primitive set. */
    private final LongOpenHashSet meshStates = new LongOpenHashSet();
    /** Chunks invalidated WHILE a build was in flight: invalidateChunk
     *  parks them here instead of submitting a duplicate build; the
     *  post-upload path (and the build-failure path) consumes the mark and
     *  re-invalidates. Two sets to keep the gen/edit lanes separate — an
     *  edit parked behind a gen build must still rebuild on the fast lane.
     *  Cleared for evicted chunks (removeMesh) and on teardown. */
    private final LongOpenHashSet dirtyAgainGen = new LongOpenHashSet();
    private final LongOpenHashSet dirtyAgainEdit = new LongOpenHashSet();
    /** Per uploaded chunk: the neighbor versions its mesh was built against.
     *  int[8]: [0..3] neighbor skylight versions, [4..7] neighbor block
     *  versions (-1 = neighbor unloaded at mesh time). */
    private final Map<Long, int[]> uploadedLightVersions = new HashMap<>();

    private final AtomicInteger mesherThreadSeq = new AtomicInteger();
    private final ExecutorService mesherPool = Executors.newFixedThreadPool(
            Math.max(1, Runtime.getRuntime().availableProcessors() / 2), r -> {
        Thread t = new Thread(r, "chunk-mesher-" + mesherThreadSeq.incrementAndGet());
        t.setDaemon(true);
        return t;
    });
    /** Dedicated single-thread lane for player block edits — never queues behind generation. */
    private final ExecutorService editPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "chunk-edit-mesh");
        t.setDaemon(true);
        return t;
    });
    private final ChunkMesher mesher;

    private static final int MAX_UPLOADS_PER_FRAME = 6;
    /** CPU ms the drain may spend uploading meshes per frame. The count cap
     *  alone let 4 big merged-batch uploads (~1.4ms each) eat 6-8ms EVERY
     *  frame with vsync on: generation outpaces 60fps rendering, so the
     *  queue always has work and each frame pays the full cap — rend hit
     *  ~11ms and most of the 16.6ms vblank budget was gone before tick/ui
     *  ran. The budget defers the rest to the next frame; at uncapped fps
     *  the loop rarely reaches it, so behavior there is unchanged.
     *  Halved to 3ms now that mesh recycling (OpenGLGfx) removed the
     *  VAO create/delete from each upload: an upload is a bare buffer
     *  realloc, so 3ms still moves ~6 chunk meshes/frame. */
    /** Per-tick upload budget. Small budget + frequent ticks spreads the
     *  same throughput over many frames — no single frame eats the whole
     *  upload burst (3ms/8ms ticks left a 4ms hole in every 8th frame at
     *  uncapped fps, halving 2000fps to ~1000). */
    private static final float DRAIN_BUDGET_MS = 1.0f;
    private static final int MAX_BUILDS_PER_FRAME = 2;
    /** Backpressure: stop submitting new generation meshes once this many
     *  results are queued for upload. Every queued Result keeps ~1MB of
     *  vertex arrays ALIVE; at uncapped fps the submission rate (2/frame
     *  x 1000fps) outran the mesher pool and the backlog hit 700+ chunks,
     *  promoting hundreds of MB to old gen — the 7-25ms mixed GCs. The
     *  scan loop re-submits skipped chunks next frame, so nothing is lost;
     *  meshes appear at the rate the pool can actually mesh them. */
    private static final int MAX_PENDING_MESHES = 48;
    /** Deferred generation invalidations. invalidateChunk(priority=false)
     *  during a load storm fires ~5 rebuilds per loaded chunk (self + 4
     *  neighbors) unconditionally — the scan-loop cap never sees them and
     *  the backlog hit 700+ results, pinning hundreds of MB of vertex
     *  arrays and forcing mixed GCs. Over-cap invalidations are deferred
     *  (deduped) and resubmitted by the drain as upload room opens. The
     *  chunk keeps its current mesh until the rebuild lands, so nothing
     *  is visually lost. */
    private final ConcurrentLinkedQueue<Long> deferredInvalidations = new ConcurrentLinkedQueue<>();
    private final Set<Long> deferredInvalidationSet = ConcurrentHashMap.newKeySet();
    /** Bounds generation meshes OUTSTANDING (in-flight builds + queued
     *  results) at MAX_PENDING_MESHES. A queue-size check alone missed
     *  in-flight builds: during a load storm hundreds passed the check
     *  before anything completed, then flooded the queue (gen hit 228
     *  against a 48 cap). Acquired at submit; released when the drain
     *  consumes the result (or the build fails). */
    private final java.util.concurrent.Semaphore genMeshPermits =
            new java.util.concurrent.Semaphore(MAX_PENDING_MESHES);
    /** Wall-clock time of the last generation-mesh drain burst (drain tick). */
    private long lastDrainNanos;
    /** Camera chunk + render radius snapshot for cross-thread readiness
     *  checks (updated once per tick; workers read slightly stale values). */
    private volatile int camChunkX, camChunkZ, renderRadiusCached;
    /** Slow-drain log throttle + GC counter snapshot for the log line. */
    private long lastSlowLogNanos;
    private long lastGcCountSeen;

    private final OutlineRenderer outline = new OutlineRenderer();
    private boolean showChunkBorders = false;
    private int frameCounter = 0;
    private float[] hoverVerts = null; // grown on demand, reused every frame
    private float[] borderVerts = null;

    // Debug player model (F5 third person).
    private final net.openvoxel.engine.character.PlayerRenderer playerRenderer = new net.openvoxel.engine.character.PlayerRenderer();

    /** Third-person player model renderer (own skin/model, later remote players). */
    public net.openvoxel.engine.character.PlayerRenderer getPlayerRenderer() { return playerRenderer; }

    /** Optional per-frame callback for extra world-space rendering
     *  (remote players). Runs after the world, before overlays. */
    public void setExtraRenderHook(java.util.function.BiConsumer<org.joml.Matrix4f, org.joml.Matrix4f> hook) {
        this.extraRenderHook = hook;
    }
    private java.util.function.BiConsumer<org.joml.Matrix4f, org.joml.Matrix4f> extraRenderHook;
    private float walkPhase = 0f, walkAmount = 0f;
    /** Blocks traveled since the last footstep. */
    private float stepDist = 0f;
    /** Blocks per footstep — the walking cadence. */
    private static final float STEP_DIST = 2.2f;
    private double lastWalkPX = 0, lastWalkPZ = 0;
    /** Local player body pose (PlayerRenderer.POSE_*), set per tick by VoxelEngine. */
    private volatile int localPose = net.openvoxel.engine.character.PlayerRenderer.POSE_NORMAL;
    public void setLocalPose(int pose) { this.localPose = pose; }
    private boolean walkInit = false;
    // Head tracks the camera within a margin; the body only catches up when
    // the margin is exceeded or the player is walking (MC-style yaw split).
    private static final float HEAD_YAW_MARGIN = 55f;
    private float playerBodyYaw = 0f, playerHeadYaw = 0f;
    private boolean bodyYawInit = false;

    private static float wrapDeg(float d) {
        return ((d % 360f) + 540f) % 360f - 180f;
    }

    public void toggleChunkBorders() { showChunkBorders = !showChunkBorders; }

    private volatile float currentDayFactor = 1f; // updated each frame for external queries
    // Clouds: drifting quads at CLOUD_Y in a hash grid. The mesh is rebuilt
    // only when the cover bucket or camera anchor cell changes (cheap).
    private net.openvoxel.engine.gfx.GfxMesh cloudMesh;
    private ShaderProgram cloudShader;
    private int cloudCoverBucket = -1, cloudAnchorX, cloudAnchorZ;
    private double cloudDrift;
    private int cloudVertexCount;
    private static final int CLOUD_CELL = 24;      // blocks per cloud cell
    private static final int CLOUD_RADIUS = 14;    // cells in each direction
    private static final float CLOUD_Y = 192f;
    private static final float CLOUD_WIND = 1.2f;  // blocks/s drift (+X)
    /** Worst-case cloud mesh floats: cells x 2 triangles x 3 verts x 7
     *  floats (pos3 + color4). Preallocated once — the old rebuild boxed
     *  ~35k Floats into an ArrayList<Float> and allocated a fresh direct
     *  buffer every time the anchor cell or cover bucket changed. */
    private static final int CLOUD_MAX_FLOATS =
            (2 * CLOUD_RADIUS + 1) * (2 * CLOUD_RADIUS + 1) * 42;
    private final float[] cloudVerts = new float[CLOUD_MAX_FLOATS];
    /** Persistent direct upload buffer (drivers may read it after
     *  glBufferData returns — see the staging comment in ChunkMesh). */
    private java.nio.FloatBuffer cloudUploadBuf;

    private static final class PendingMesh {
        final long key;
        final int cx, cz;
        final ChunkMesher.Result result;
        final boolean genPermit;
        PendingMesh(long key, int cx, int cz, ChunkMesher.Result result, boolean genPermit) {
            this.key = key;
            this.cx = cx;
            this.cz = cz;
            this.result = result;
            this.genPermit = genPermit;
        }
    }

    public Renderer(World world, Camera camera) {
        this.world = world;
        this.camera = camera;
        this.mesher = new ChunkMesher(world, VoxelEngine.getLightEngine());
        // Block face textures outlive renderers (they live on the BlockType
        // enum); re-upload any that cleanup() deleted on a previous world exit.
        net.openvoxel.engine.world.block.BlockType.reloadTextures();

        setupGL();
        setupShaders();
        cacheUniforms();
        setupSkybox();
        setupUnderwaterOverlay();
        outline.init();
        // Pre-stock the chunk-mesh pool: first-time chunk meshes during
        // world load otherwise pay ~0.4ms of glGenVertexArrays each on Intel
        // (thousands during initial load = the load-time hitch storm).
        if (net.openvoxel.engine.gfx.Gfx.get() instanceof net.openvoxel.engine.gfx.OpenGLGfx) {
            ((net.openvoxel.engine.gfx.OpenGLGfx) net.openvoxel.engine.gfx.Gfx.get())
                    .warmMeshPool(ChunkMesh.PACKED, 1536);
        }
    }

    private static float dayAmount(float t) {
        double phase = t - 0.25;
        double c = Math.cos(2.0 * Math.PI * phase);
        return (float)((c + 1.0) * 0.5);
    }

    private void setupGL() {
        net.openvoxel.engine.gfx.Gfx.get().setClearColor(0.6f, 0.6f, 0.6f, 1.0f);
        net.openvoxel.engine.gfx.Gfx.get().setDepthTest(true);
    }

    private void setupShaders() {
        shader = new ShaderProgram(ShaderSources.CHUNK_VERT, ShaderSources.CHUNK_FRAG);
        cloudShader = new ShaderProgram(ShaderSources.CLOUD_VERT, ShaderSources.CLOUD_FRAG);
    }

    private void cacheUniforms() {
        // The opaque pass below relies on this: drawInternal draws with the
        // current program, so nothing may run between here and the opaque
        // loop. Passes that run later establish their own (see drawPass).
        shader.use();
        shader.uniform1i("blockTexture", 0);
        net.openvoxel.engine.gfx.Gfx.get().useProgram(null);
    }

    private void setupSkybox() {
        float[] verts = {
            1,-1,-1,  1,-1, 1,  1, 1, 1,   1,-1,-1,  1, 1, 1,  1, 1,-1,
           -1,-1,-1, -1, 1, 1, -1,-1, 1,  -1,-1,-1, -1, 1,-1, -1, 1, 1,
           -1, 1,-1,  1, 1, 1,  1, 1,-1,  -1, 1,-1, -1, 1, 1,  1, 1, 1,
           -1,-1,-1,  1,-1,-1,  1,-1, 1,  -1,-1,-1,  1,-1, 1, -1,-1, 1,
           -1,-1, 1, -1, 1, 1,  1, 1, 1,  -1,-1, 1,  1, 1, 1,  1,-1, 1,
           -1,-1,-1,  1, 1,-1, -1, 1,-1,  -1,-1,-1,  1,-1,-1,  1, 1,-1
        };

        skyShader = new ShaderProgram(ShaderSources.SKY_VERT, ShaderSources.SKY_FRAG);

        skyMesh = net.openvoxel.engine.gfx.Gfx.get().createMesh(new int[]{3}, false);
        FloatBuffer buf = MemoryUtil.memAllocFloat(verts.length);
        buf.put(verts).flip();
        net.openvoxel.engine.gfx.Gfx.get().uploadMeshData(skyMesh, buf, verts.length);
        MemoryUtil.memFree(buf);
    }

    private void setupUnderwaterOverlay() {
        float[] verts = { -1f, -1f,   3f, -1f,   -1f, 3f };
        overlayMesh = net.openvoxel.engine.gfx.Gfx.get().createMesh(new int[]{2}, false);
        java.nio.FloatBuffer fb = org.lwjgl.BufferUtils.createFloatBuffer(verts.length);
        fb.put(verts).flip();
        net.openvoxel.engine.gfx.Gfx.get().uploadMeshData(overlayMesh, fb, verts.length);

        overlayShader = new ShaderProgram(ShaderSources.OVERLAY_VERT, ShaderSources.OVERLAY_FRAG);
    }

    public void tick(float dt) {
        SkyState.tick(dt);

        // Walk cycle for the player model: phase advances with horizontal
        // speed, amount eases toward 1 while moving and 0 when still.
        {
            org.joml.Vector3d pos = camera.getPosition();
            if (!walkInit) { lastWalkPX = pos.x; lastWalkPZ = pos.z; walkInit = true; }
            double dx = pos.x - lastWalkPX, dz = pos.z - lastWalkPZ;
            lastWalkPX = pos.x; lastWalkPZ = pos.z;
            float speed = (float) (Math.sqrt(dx * dx + dz * dz) / Math.max(dt, 1e-4f));
            walkPhase += speed * dt * 2.2f;
            float target = Math.min(1f, speed / 4.3f);
            walkAmount += (target - walkAmount) * Math.min(1f, dt * 10f);

            // Footsteps: one per STEP_DIST blocks traveled (decoupled from
            // the animation phase, so the cadence feels unhurried and scales
            // with walk vs sprint). The block under the feet picks the
            // material (block.<group>.step from sounds/index.json).
            stepDist += Math.sqrt(dx * dx + dz * dz);
            if (stepDist >= STEP_DIST && walkAmount > 0.3f) {
                stepDist = 0f;
                net.openvoxel.engine.world.AbstractBlock under =
                        world.getBlock((int) Math.floor(pos.x),
                                (int) Math.floor(pos.y - Camera.EYE_OFFSET - 0.01),
                                (int) Math.floor(pos.z));
                if (under != null && under.getType() != null
                        && under.getType() != BlockType.AIR) {
                    net.openvoxel.engine.audio.SoundEngine.play(
                            "block." + under.getType().soundGroup() + ".step",
                            pos.x, pos.y, pos.z);
                }
            }

            // Body/head yaw split.
            float camYaw = -camera.getYaw();
            if (!bodyYawInit) { playerBodyYaw = camYaw; bodyYawInit = true; }
            float diff = wrapDeg(camYaw - playerBodyYaw);
            float follow = Math.min(1f, dt * 8f);
            if (walkAmount > 0.3f) {
                // Walking: body turns to face the travel direction.
                playerBodyYaw += diff * follow;
            } else if (Math.abs(diff) > HEAD_YAW_MARGIN) {
                // Standing: body only catches up past the margin.
                float targetYaw = camYaw - HEAD_YAW_MARGIN * Math.signum(diff);
                playerBodyYaw += wrapDeg(targetYaw - playerBodyYaw) * follow;
            }
            playerHeadYaw = wrapDeg(camYaw - playerBodyYaw);
        }

        // A block may share one AnimatedTexture across all 6 faces — update
        // each unique texture once. (Set + values array hoisted out of the
        // per-tick path: this allocated both every tick.)
        java.util.Set<Texture> seen = seenAnimatedTextures;
        seen.clear();
        for (BlockType type : VALUES) {
            // Faces + model quads; rotated variants share refs (deduped by `seen`).
            type.forEachTexture(tex -> {
                if (tex instanceof AnimatedTexture && seen.add(tex)) {
                    ((AnimatedTexture) tex).update(dt);
                }
            });
        }

        net.openvoxel.engine.particles.ParticleEngine.tick(world, currentDayFactor, dt);
        // Ambient weather column around the camera (server-driven state;
        // see particles.Weather).
        net.openvoxel.engine.particles.Weather.emitAround(camera, world, currentDayFactor, dt);
        // Sound: drain queued plays, move the listener with the camera.
        net.openvoxel.engine.audio.SoundEngine.update(camera, dt);
    }

    public void render(InputHandler input) {
        BlockTextureArray.ensureReady(); // create array + push dirty layers
        RenderStats.beginFrame(); // diagnostic profiler
        long t0 = System.nanoTime();
        // floor (not int-cast) so -0.5 maps to chunk -1, not 0
        int cameraChunkX = (int) Math.floor(camera.getPosition().x) >> 4;
        int cameraChunkZ = (int) Math.floor(camera.getPosition().z) >> 4;
        int renderRadius = camera.getRenderDistance();
        // Cached for cross-thread neighbor-readiness checks (invalidateChunk
        // also runs on mesher workers via consumeDirtyAgain); slightly stale
        // values are fine — the check only decides whether to wait a frame.
        this.camChunkX = cameraChunkX;
        this.camChunkZ = cameraChunkZ;
        this.renderRadiusCached = renderRadius;

        net.openvoxel.engine.gfx.Gfx.get().clear(true, true);

        // Skybox first: it writes no depth, so opaque terrain draws over it
        // and translucent faces blend over it. (Drawing it last made the sky
        // paint over translucent faces at the horizon — both sit at depth 1.)
        drawSkybox();

        shader.use();

        Matrix4f projection = camera.getProjectionMatrix();
        Matrix4f view = camera.getViewMatrix();

        matBuffer.clear(); projection.get(matBuffer);
        shader.uniformMatrix4("projection", matBuffer);

        matBuffer.clear(); view.get(matBuffer);
        shader.uniformMatrix4("view", matBuffer);

        // Frustum culling: skip chunks entirely outside the view. At high
        // render distances the draw-call count (one per texture batch per
        // chunk) is the frame-time killer, not vertex count.
        FrustumIntersection frustum = tmpFrustum;
        frustum.set(projection.mul(view, tmpProjView));

        float day = dayAmount(SkyState.timeOfDay01());
        float overcast = SkyState.cloudCover();
        // Overcast darkens the world (MC-style storm light), on top of the
        // day/night factor. Falling blocks/particles read currentDayFactor.
        float effDay = day * (1f - 0.35f * overcast);
        currentDayFactor = effDay;
        shader.uniform1f("uDayFactor", effDay);
        RenderStats.ms[RenderStats.SKY] = (System.nanoTime() - t0) / 1_000_000f;

        // Upload finished meshes (built on worker threads last frame).
        long tDrain0 = System.nanoTime();
        long tDrain1 = tDrain0;
        // Drain tick: at uncapped fps the render loop runs 1000x/s and the
        // per-frame upload budget repeats EVERY frame — generation meshes
        // churn GL buffers continuously and every frame pays for it (drn
        // was hitting 16ms at 1000fps). Gate generation uploads to one
        // burst per ~3ms of wall time; at 60fps vsync (16.6ms frames) the
        // gate never bites and behavior is unchanged. Player edits bypass
        // the gate — a block you place must appear immediately.
        boolean editsPending = !pendingEditUpdates.isEmpty();
        // Deferred invalidations MUST open the gate too: they are refilled
        // only inside this block, so if pendingUpdates is empty the drain
        // tick stops firing and deferred rebuilds (e.g. a neighbor arrived
        // during a budget-exhausted join burst) are lost forever — the
        // stale mesh stays until F3+L.
        if (editsPending || (!pendingUpdates.isEmpty() || !deferredInvalidations.isEmpty())
                && tDrain0 - lastDrainNanos >= 3_000_000L) {
        lastDrainNanos = tDrain0;
        int invalidated = 0;
        int uploads = 0;
        while (uploads < MAX_UPLOADS_PER_FRAME) {
            // Always process at least one mesh so the queue can never stall;
            // after that, stop when the frame's upload budget is spent.
            if (uploads > 0
                    && (System.nanoTime() - tDrain0) / 1_000_000f >= DRAIN_BUDGET_MS) {
                break;
            }
            // Player edits first — never wait behind generation meshes.
            PendingMesh pm = pendingEditUpdates.poll();
            if (pm == null) pm = pendingUpdates.poll();
            if (pm == null) break;
            uploads++;
            ChunkMesh mesh = null;      // visible to the catch below
            boolean arraysReleased = false, permitReleased = false;
            try {

            // Version moved while this was building (decoration spill,
            // liquid flow, edits at the frontier). Upload it ANYWAY — it is
            // still newer than whatever is on screen. Discarding here let
            // frontier chunks churn forever without ever rendering
            // (gen=48/0/0, holes while exploring). Do NOT re-invalidate for
            // the delta: the edit that bumped the version already invalidated
            // this chunk itself, and a drain-side re-invalidate self-amplifies
            // (stale → rebuild → stale → …), burning permits and starving the
            // natural catch-up builds that close border seams.
            long tUp0 = System.nanoTime();
            net.openvoxel.engine.gfx.OpenGLGfx.uploadDeferred = false;
            // Delete-first ordering: the old mesh's batches go back to the
            // mesh pool BEFORE the new batches create theirs, so creates hit
            // the pool instead of paying glGenVertexArrays per batch on Intel
            // (~0.35ms each, 5-15 batches per chunk). Create-first drained
            // the pool every tick (creates outran the 32-frame eviction
            // sweep) and cost 2-5ms per drain window. Safe because the defer
            // path is dead — the store-full case spills to a legacy VBO now
            // instead of setting uploadDeferred.
            ChunkMesh oldMesh = meshCache.remove(pm.key);
            long tDel0 = System.nanoTime();
            if (oldMesh != null) oldMesh.delete();
            float delMs = (System.nanoTime() - tDel0) / 1_000_000f;
            if (delMs > RenderStats.drainDelMaxMs) RenderStats.drainDelMaxMs = delMs;
            long cpu0 = RenderStats.threadCpuNow();
            float addWholePre = RenderStats.drainAddWholeMs;
            // Per-iteration sub-probes so a slow drain can name the stage
            // instead of just "upload".
            float createPre = RenderStats.drainCreateMs;
            float copyPre = RenderStats.drainCopyMs;
            float upWholePre = RenderStats.drainUploadWholeMs;
            float allocPre = RenderStats.drainAllocMs;
            float attribPre = RenderStats.drainAttribMs;
            float subPre = RenderStats.drainSubMs;
            long tCtor0 = System.nanoTime();
            mesh = new ChunkMesh();
            float ctorMs = (System.nanoTime() - tCtor0) / 1_000_000f;
            RenderStats.drainCtorMs += ctorMs;
            if (ctorMs > RenderStats.drainCtorMaxMs) RenderStats.drainCtorMaxMs = ctorMs;
        for (ChunkMesher.Piece p : pm.result.opaque) {
            mesh.addOpaque(p.texture, p.verts);
        }
        for (ChunkMesher.Piece p : pm.result.translucent) {
            mesh.addTranslucent(p.texture, p.verts);
        }
            long tAddsEnd = System.nanoTime();
            // mid = new ChunkMesh + add loops (cc/aas are inside); tail =
            // setBounds + releaseMeshArrays + permit. If upMs spikes while
            // cc/aas/del are flat, the residual must land in mid or tail.
            float midMs = (tAddsEnd - tDel0) / 1_000_000f - delMs;
            RenderStats.drainMidMs += midMs;
            if (midMs > RenderStats.drainMidMaxMs) RenderStats.drainMidMaxMs = midMs;
            // mid split: ctor + Σ add() whole + iteration glue. If ctor and
            // whole are flat but mid spikes, the residual is the map
            // iteration / entrySet glue between batches.
            float iterResid = midMs - ctorMs - (RenderStats.drainAddWholeMs - addWholePre);
            if (iterResid > RenderStats.drainIterResidMaxMs) RenderStats.drainIterResidMaxMs = iterResid;
            // CPU vs wall for the same window: midcpu << mid means the thread
            // was NOT running (safepoint / deschedule); midcpu ~= mid means it
            // burned real cycles (memory stall / hidden work).
            float midCpuMs = (RenderStats.threadCpuNow() - cpu0) / 1_000_000f;
            RenderStats.drainMidCpuMs += midCpuMs;
            if (midCpuMs > RenderStats.drainMidCpuMaxMs) RenderStats.drainMidCpuMaxMs = midCpuMs;
            if (net.openvoxel.engine.gfx.OpenGLGfx.uploadDeferred) {
                // Persistent store full: the backend deferred a batch. Free
                // the partial mesh's regions, keep the old mesh on screen,
                // and retry next tick — backpressure, never a fence block.
                mesh.delete();
                pendingUpdates.add(pm);
                break;
            }
            mesh.setBounds(pm.result.minY, pm.result.maxY);
            // Vertex data now lives in the GPU — return the CPU arrays to
            // the mesher's pool instead of feeding the GC.
            ChunkMesher.releaseMeshArrays(pm.result);
            arraysReleased = true;
            if (pm.genPermit) genMeshPermits.release();
            permitReleased = true;
            float upMs = (System.nanoTime() - tUp0) / 1_000_000f;
            float tailMs = upMs - midMs - delMs;
            RenderStats.drainTailMs += tailMs;
            if (tailMs > RenderStats.drainTailMaxMs) RenderStats.drainTailMaxMs = tailMs;
            RenderStats.drainUpMs += upMs;
            if (upMs > RenderStats.drainUpMaxMs) RenderStats.drainUpMaxMs = upMs;
            RenderStats.drainUploads++;
            meshCache.put(pm.key, mesh);
            mesh.blockVersionAtBuild = pm.result.blockVersionAtBuild;
            // Build landed: the BUILDING marker now means strictly "in
            // flight" (see invalidateChunk), so clear it — the scan path
            // is gated by mesh != null for completed builds either way.
            meshStates.remove(pm.key);
            // Rebuild once more if the chunk was invalidated while this
            // build was in flight (invalidateChunk parked it instead of
            // submitting a duplicate build).
            consumeDirtyAgain(pm.key, pm.cx, pm.cz);

            // Ground truth for drain stalls: when a single iteration is slow,
            // log the split (delete vs upload) plus the GC count delta — a
            // GC pause inflates whichever half it lands in, but the GC delta
            // names it. Throttled to one line per second.
            if (delMs + upMs > 5f && tDrain0 - lastSlowLogNanos > 1_000_000_000L) {
                lastSlowLogNanos = tDrain0;
                long gcNow = 0;
                for (java.lang.management.GarbageCollectorMXBean b
                        : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
                    long c = b.getCollectionCount();
                    if (c >= 0) gcNow += c;
                }
                System.err.println(String.format(
                        "[renderer] slow drain iter %.1fms: delete=%.1f upload=%.1f"
                        + " [create=%.1f copy=%.1f upW=%.1f alloc=%.1f"
                        + " attrib=%.1f sub=%.1f mid=%.1f tail=%.1f midcpu=%.1f"
                        + " ctor=%.1f glue=%.1f]"
                        + " gcDelta=%d chunk=%d,%d",
                        delMs + upMs, delMs, upMs,
                        RenderStats.drainCreateMs - createPre,
                        RenderStats.drainCopyMs - copyPre,
                        RenderStats.drainUploadWholeMs - upWholePre,
                        RenderStats.drainAllocMs - allocPre,
                        RenderStats.drainAttribMs - attribPre,
                        RenderStats.drainSubMs - subPre,
                        midMs, tailMs, midCpuMs, ctorMs, iterResid,
                        gcNow - lastGcCountSeen, pm.cx, pm.cz));
                lastGcCountSeen = gcNow;
            }

            // Forward: if a neighbor's skylight or blocks changed after this
            // mesh was built, the border baked stale light or stale face
            // culling — remesh once. Block versions matter for liquid
            // settles: flowing -> source changes culling without touching
            // skylight, so a light-only check misses them.
            for (int i = 0; i < 4; i++) {
                Chunk nb = world.getChunkIfLoaded(pm.cx + NB[i][0], pm.cz + NB[i][1]);
                int seen = pm.result.neighborLightVersions[i];
                int seenBlocks = pm.result.neighborBlockVersions[i];
                if ((nb == null && (seen != -1 || seenBlocks != -1))
                        || (nb != null && (nb.skylightVersion() != seen
                                || nb.blockVersion() != seenBlocks))) {
                    invalidateChunk(pm.cx, pm.cz);
                    invalidated++;
                    break;
                }
            }

            // Reverse: neighbors that meshed while THIS chunk was missing or
            // had older light/blocks must remesh now that we've uploaded.
            // Record layout: [0..3] skylight versions, [4..7] block versions.
            int[] selfRec = new int[8];
            System.arraycopy(pm.result.neighborLightVersions, 0, selfRec, 0, 4);
            System.arraycopy(pm.result.neighborBlockVersions, 0, selfRec, 4, 4);
            uploadedLightVersions.put(pm.key, selfRec);
            Chunk self = world.getChunkIfLoaded(pm.cx, pm.cz);
            int selfVersion = (self != null) ? self.skylightVersion() : -1;
            int selfBlockVersion = (self != null) ? self.blockVersion() : -1;
            for (int i = 0; i < 4; i++) {
                long nKey = pack(pm.cx + NB[i][0], pm.cz + NB[i][1]);
                int[] rec = uploadedLightVersions.get(nKey);
                if (rec == null) continue;
                if (rec[OPP[i]] != selfVersion || rec[4 + OPP[i]] != selfBlockVersion) {
                    invalidateChunk(pm.cx + NB[i][0], pm.cz + NB[i][1]);
                    invalidated++;
                }
            }
            } catch (Throwable t) {
                // A single mid-iteration throw (backend upload failure, OOM,
                // anything) used to orphan the chunk FOREVER: the BUILDING
                // claim was never cleared, the result was already polled off
                // the queue, and every later invalidation just parked behind
                // the dead claim — the permanent "gives up" ghost. Recover
                // instead: free the partial mesh, release the permit, clear
                // the claim, and re-queue the chunk so it rebuilds fresh.
                System.err.println("[renderer] drain iteration FAILED for chunk "
                        + pm.cx + "," + pm.cz + " — recovering");
                t.printStackTrace();
                try {
                    // Only free the partial mesh if the cache did not take
                    // it (a throw in the fixup region leaves it live).
                    if (mesh != null && meshCache.get(pm.key) != mesh) mesh.delete();
                } catch (Throwable ignored) { }
                if (pm.genPermit && !permitReleased) {
                    try { genMeshPermits.release(); } catch (Throwable ignored) { }
                }
                if (!arraysReleased) {
                    try { ChunkMesher.releaseMeshArrays(pm.result); } catch (Throwable ignored) { }
                }
                meshStates.remove(pm.key);
                if (deferredInvalidationSet.add(pm.key)) deferredInvalidations.add(pm.key);
            }
        }
        // Refill deferred generation invalidations as upload room opens.
        while (true) {
            Long key = deferredInvalidations.poll();
            if (key == null) break;
            long k = key;
            int dcx = (int) (k >>> 32);
            int dcz = (int) k;
            Chunk dchunk = world.getChunkIfLoaded(dcx, dcz);
            if (dchunk == null) { deferredInvalidationSet.remove(k); continue; }
            if (!neighborsReady(dcx, dcz)) {
                // Neighbor still streaming: keep it deferred; the gate
                // re-opens the drain every tick until it's ready. BREAK,
                // not continue — re-added entries cycle to the tail, so
                // continuing with only not-ready entries polls and re-adds
                // the same keys forever (join freeze).
                deferredInvalidations.add(key);
                break;
            }
            if (!meshStates.add(k)) {
                // A build is already in flight (the scan path raced us to
                // this chunk): park it — the post-upload path re-invalidates,
                // which rebuilds with the post-change state either way.
                dirtyAgainGen.add(k);
                deferredInvalidationSet.remove(k);
                continue;
            }
            if (!submitMeshBuild(dcx, dcz, dchunk, false)) {
                meshStates.remove(k); // budget full: un-claim, re-defer
                deferredInvalidations.add(key);
                break;
            }
            deferredInvalidationSet.remove(k);
        }
        tDrain1 = System.nanoTime();
        RenderStats.ms[RenderStats.DRAIN] = (tDrain1 - tDrain0) / 1_000_000f;
        RenderStats.genInvalidated = invalidated;
        } // drain tick

        int pendingNow = pendingUpdates.size() + pendingEditUpdates.size();
        RenderStats.genQueue = pendingNow;
        int buildsThisFrame = 0;
        int[][] offsets = getOffsetsSortedByDistance(renderRadius);
        long tDrawAccum = 0; // diagnostic: time inside drawMeshIfVisible
        // Per-chunk DRAW timing exists only for the F3 overlay's SCAN/DRAW
        // split — it costs 2x System.nanoTime per chunk per frame otherwise.
        // Gate it on the overlay; while it is closed the loop below is still
        // timed once, so draw time folds into SCAN and the frame totals stay
        // sane.
        boolean profileDrawSplit = net.openvoxel.engine.ui.DebugOverlay.isVisible();
        org.joml.Vector3d camPos = camera.getPosition();
        double camX = camPos.x, camY = camPos.y, camZ = camPos.z;
        transQueueLen = 0; // translucent queue is rebuilt every frame

        for (int i = 0; i < offsets.length; i++) {
            int dx = offsets[i][0], dz = offsets[i][1];
            int cx = cameraChunkX + dx, cz = cameraChunkZ + dz;

            Chunk chunk = world.getChunkIfLoaded(cx, cz);
            if (chunk == null) continue;

            long key = pack(cx, cz);
            ChunkMesh mesh = meshCache.get(key);

            if (mesh == null && !meshStates.contains(key)
                    && buildsThisFrame < MAX_BUILDS_PER_FRAME
                    && neighborsReady(cx, cz)
                    && meshStates.add(key)) { // claim BUILDING before submit:
                // claiming first closes the window where a cross-thread
                // invalidateChunk could double-submit the same build.
                if (submitMeshBuild(cx, cz, chunk, false)) {
                    buildsThisFrame++;
                } else {
                    meshStates.remove(key); // budget full: un-claim
                }
            }

            if (mesh != null) {
                long tD0 = profileDrawSplit ? System.nanoTime() : 0L;
                drawMeshIfVisible(mesh, cx, cz, camX, camY, camZ, frustum,
                        ChunkMesh::drawOpaque);
                if (profileDrawSplit) tDrawAccum += System.nanoTime() - tD0;
            }
        }
        long tScan1 = System.nanoTime();
        RenderStats.ms[RenderStats.SCAN] = (tScan1 - tDrain1 - tDrawAccum) / 1_000_000f;
        RenderStats.ms[RenderStats.DRAW] = tDrawAccum / 1_000_000f;
        RenderStats.genBuilt = buildsThisFrame;
        staleMeshWatchdog();

        // Entity passes (own third-person body, remote players, drops) run
        // HERE, ahead of translucency. They are opaque geometry - WorldQuads
        // is blend-off + alpha-test - and the translucent pass WRITES DEPTH,
        // so anything drawn after it is z-rejected by the nearest water/glass
        // surface. Drawing them first lets water blend OVER them, which is
        // what makes a submerged drop visible through the surface instead of
        // being hidden by it (and the mirror case: standing in water and
        // looking at a drop on land, where the surface is between you).
        if (camera.isThirdPerson()) {
            // F5: render own body in third person (debug player model).
            // Camera-relative: the model sits at the camera origin minus eye
            // height (the view matrix carries no translation anymore).
            org.joml.Vector3d wp = camera.getPosition();
            playerRenderer.render(REL_PLAYER_POS, wp.x, wp.y, wp.z,
                    playerBodyYaw, playerHeadYaw, camera.getPitch(),
                    walkPhase, walkAmount, localPose, projection, view);
        }
        // Remote players + drops (game client hooks this in on world join).
        if (extraRenderHook != null) extraRenderHook.accept(projection, view);

        drawPass(ChunkMesh::drawTranslucent);
        RenderStats.ms[RenderStats.TRANS] = (System.nanoTime() - tScan1) / 1_000_000f;
        long tClouds0 = System.nanoTime();
        net.openvoxel.engine.gfx.Gfx.get().useProgram(null);

        // Clouds: blended over the sky, depth-tested against terrain so
        // mountains occlude them; before particles so rain draws on top.
        drawClouds(projection, view, effDay, overcast);
        RenderStats.ms[RenderStats.CLOUDS] = (System.nanoTime() - tClouds0) / 1_000_000f;
        long tPart0 = System.nanoTime();

        // Particles: blended, depth-tested against the world, one batched draw.
        net.openvoxel.engine.particles.ParticleEngine.render(camera, projection, view);
        RenderStats.ms[RenderStats.PARTICLES] = (System.nanoTime() - tPart0) / 1_000_000f;
        long tMisc0 = System.nanoTime();

        // Mesh eviction: full-cache sweep, no need to run every frame.
        if ((frameCounter++ & 31) == 0) {
            removeMesh(cameraChunkX, cameraChunkZ, renderRadius + 2);
        }
        if (isCameraInLiquid()) {
            net.openvoxel.engine.world.block.BlockType liquid = cameraLiquid();
            net.openvoxel.engine.world.block.LiquidProperties props =
                net.openvoxel.engine.world.block.LiquidProperties.of(liquid.getId());
            float strength = props.tintStrength * underwaterDepthFactor();
            drawUnderwaterOverlay(strength, props.tintR, props.tintG, props.tintB);
        }

        if (input != null) {
            var h = input.getHoverHit();
            if (h != null) drawHoverOutline(h);
        }
        if (showChunkBorders) drawChunkBorders();
        if (!camera.isThirdPerson() && !net.openvoxel.engine.ui.UIManager.get().hasActiveGUIs()) {
            drawCrosshair();
        }
        RenderStats.ms[RenderStats.MISC] = (System.nanoTime() - tMisc0) / 1_000_000f;
        RenderStats.endFrame();
    }

    /** MC-style center crosshair: shows exactly where the block pick ray
     *  lands. Drawn through the fixed-pipeline 2D path after the world pass
     *  so it never fights the 3D depth buffer. */
    // GLFW size scratch + cached window size: this allocated two int[1] and
    // hit glfwGetWindowSize every frame. The size is re-queried only when the
    // camera's viewport revision moves (setAspect runs from the framebuffer
    // size callback, which fires on every window resize).
    private final int[] crosshairSizeW = new int[1];
    private final int[] crosshairSizeH = new int[1];
    private int crosshairW = -1, crosshairH = -1;
    private int crosshairViewportRev = -1;

    private void drawCrosshair() {
        if (crosshairW < 0 || crosshairViewportRev != camera.getViewportRevision()) {
            long window = net.openvoxel.engine.ui.UIManager.get().getWindow();
            org.lwjgl.glfw.GLFW.glfwGetWindowSize(window, crosshairSizeW, crosshairSizeH);
            crosshairW = crosshairSizeW[0];
            crosshairH = crosshairSizeH[0];
            crosshairViewportRev = camera.getViewportRevision();
        }
        float cx = crosshairW * 0.5f, cy = crosshairH * 0.5f;
        final float arm = 5f, thick = 1.5f;

        net.openvoxel.engine.ui.GLUIRenderer.setup2DRendering(crosshairW, crosshairH);
        // MC's crosshair: white with inverted-blend so it stays visible on
        // any background; plain alpha-white is fine here and matches the UI.
        net.openvoxel.engine.ui.GLUIRenderer.drawRect(cx - thick, cy - arm, thick * 2, arm * 2, 1f, 1f, 1f, 0.75f);
        net.openvoxel.engine.ui.GLUIRenderer.drawRect(cx - arm, cy - thick, arm * 2, thick * 2, 1f, 1f, 1f, 0.75f);
        net.openvoxel.engine.ui.GLUIRenderer.restore3DRendering();
    }

    /** Translucent pass: replays the queue of visible translucent chunks
     *  recorded by the opaque pass. Same frame, same frustum — re-sweeping
     *  every offset would recompute the identical result. Draw order is
     *  preserved (the queue was built in distance-sorted offsets order). */
    private void drawPass(java.util.function.Consumer<ChunkMesh> drawer) {
        // Pass-level translucent state: blend for water/glass, depth-write
        // stays ON so the nearest translucent face wins per pixel, and a
        // small negative polygon offset so glass faces coplanar with opaque
        // slab/stair faces don't z-fight.
        net.openvoxel.engine.gfx.Gfx.get().setBlend(true);
        net.openvoxel.engine.gfx.Gfx.get().setPolygonOffset(-1f, true);
        // This pass OWNS its program. drawInternal draws with whatever
        // program is CURRENT, and the chunk shader is only made current by
        // the frame setup just before the opaque pass - so any pass that
        // runs in between (player renderer, WorldQuads) leaves its own
        // program, or null, behind and every draw here silently no-ops.
        // Establish it here, exactly like the cloud/particle/outline/player
        // passes do, instead of inheriting it from the opaque pass.
        shader.use();
        long t0 = System.nanoTime();
        for (int i = 0; i < transQueueLen; i++) {
            TransItem ti = transQueue.get(i);
            uploadChunkOffset(ti.relX, ti.relY, ti.relZ);
            ti.mesh.setProgram(shader.handle());
            drawer.accept(ti.mesh);
        }
        net.openvoxel.engine.gfx.Gfx.get().setPolygonOffset(-1f, false);
        net.openvoxel.engine.gfx.Gfx.get().setBlend(false);
        net.openvoxel.engine.gfx.Gfx.get().useProgram(null);
        RenderStats.transDrawMs = (System.nanoTime() - t0) / 1_000_000f;
    }

    private void drawMeshIfVisible(ChunkMesh mesh, int cx, int cz,
                                   double camX, double camY, double camZ,
                                   org.joml.FrustumIntersection frustum,
                                   java.util.function.Consumer<ChunkMesh> drawer) {
        RenderStats.chunksTested++;
        // Camera-relative: the view matrix carries no translation, so chunk
        // meshes (chunk-local vertices) are placed by a per-chunk offset
        // uniform computed in f64 and cast to f32 — precision never
        // degrades with distance from origin.
        float relX = (float) (cx * (double) Chunk.SIZE - camX);
        float relY = (float) -(camY + Camera.EYE_OFFSET); // origin = eye
        float relZ = (float) (cz * (double) Chunk.SIZE - camZ);
        // Tight Y bounds from the mesher: reject chunks whose geometry spans
        // only part of the column when the frustum misses that span (caves,
        // sky, underground chunks seen from the surface).
        float yLo = relY + mesh.minY();
        float yHi = relY + mesh.maxY();
        if (!frustum.testAab(relX, yLo, relZ,
                relX + Chunk.SIZE, yHi, relZ + Chunk.SIZE)) {
            return;
        }
        RenderStats.chunksDrawn++;
        uploadChunkOffset(relX, relY, relZ);
        mesh.setProgram(shader.handle());
        drawer.accept(mesh);
        // Record translucent chunks for the translucent pass (same frame,
        // same frustum result) so it doesn't re-sweep every offset.
        if (mesh.hasTranslucent()) {
            if (transQueueLen == transQueue.size()) transQueue.add(new TransItem());
            TransItem ti = transQueue.get(transQueueLen++);
            ti.mesh = mesh; ti.relX = relX; ti.relY = relY; ti.relZ = relZ;
        }
    }

    /** Per-chunk placement: a vec3 uniform instead of a mat4 — the old
     *  model matrix was translation-only (identity rotation), so 3 floats
     *  replace 16 per visible chunk per frame. The offsets are f64-computed
     *  then f32-cast by the caller (see drawMeshIfVisible) — precision
     *  never degrades with distance from origin. The chunk shader applies
     *  it as position + uChunkOffset. */
    private void uploadChunkOffset(float relX, float relY, float relZ) {
        shader.uniform3f("uChunkOffset", relX, relY, relZ);
    }

    /** @param priority true for player block edits (fast lane), false for generation. */
    public void invalidateChunk(int cx, int cz, boolean priority) {
        long key = pack(cx, cz);
        if (!meshStates.add(key)) {
            // A build is already in flight for this chunk (submitted, result
            // queued, or meshing). The old code removed the marker and
            // submitted anyway — during streaming waves the same chunk got
            // remeshed several times over, each build discarding the last.
            // Park the invalidation instead: the post-upload path (or the
            // build-failure path) consumes it and rebuilds ONCE with the
            // post-change state.
            (priority ? dirtyAgainEdit : dirtyAgainGen).add(key);
            return;
        }
        Chunk chunk = world.getChunkIfLoaded(cx, cz);
        if (chunk == null) {
            meshStates.remove(key); // allow rebuild (old behavior)
            return;
        }
        // Neighbor gate for EVERY build, not just initial ones: a rebuild
        // fired by a settle/edit while a neighbor is still streaming would
        // bake border faces against air (the water walls) and rely on a
        // fixup later. Defer instead — the drain's refill retries every
        // tick and submits the build the moment the last neighbor arrives,
        // so it meshes once, correctly.
        if (!neighborsReady(cx, cz)) {
            meshStates.remove(key);
            if (deferredInvalidationSet.add(key)) deferredInvalidations.add(key);
            return;
        }
        if (!submitMeshBuild(cx, cz, chunk, priority)) {
            meshStates.remove(key); // budget full: un-claim, defer
            if (deferredInvalidationSet.add(key)) deferredInvalidations.add(key);
        }
    }

    /** Re-invalidate a chunk that changed while a build was in flight (see
     *  invalidateChunk). Edit-lane marks win so player edits keep the fast
     *  lane. Best-effort by design: never throws into the caller (this runs
     *  from the drain loop and from mesher worker threads). */
    private void consumeDirtyAgain(long key, int cx, int cz) {
        try {
            if (dirtyAgainEdit.remove(key)) {
                invalidateChunk(cx, cz, true);
            } else if (dirtyAgainGen.remove(key)) {
                invalidateChunk(cx, cz, false);
            }
        } catch (Throwable ignored) {
            // bookkeeping must never kill the drain or a worker thread
        }
    }

    /** Submits a mesh build. Generation builds acquire a permit first; the
     *  semaphore bounds in-flight + queued results combined. Returns false
     *  when the generation budget is exhausted — caller defers/skips. */
    private boolean submitMeshBuild(int cx, int cz, Chunk chunk, boolean priority) {
        if (!priority && !genMeshPermits.tryAcquire()) return false;
        (priority ? editPool : mesherPool).submit(() -> {
            try {
                ChunkMesher.Result result = mesher.mesh(cx, cz, chunk);
                ConcurrentLinkedQueue<PendingMesh> q = priority ? pendingEditUpdates : pendingUpdates;
                q.add(new PendingMesh(pack(cx, cz), cx, cz, result, !priority));
            } catch (Throwable t) {
                // Without this, a meshing exception leaves the chunk
                // stuck in BUILDING forever — a permanent hole.
                long key = pack(cx, cz);
                meshStates.remove(key);
                if (!priority) genMeshPermits.release();
                // Invalidations that parked as dirty-again during the failed
                // build have no upload to wake them — hand them back now.
                // At most one retry per real invalidation (the retry starts
                // with a clean dirty-again slate), so a persistently failing
                // chunk cannot loop.
                consumeDirtyAgain(key, cx, cz);
                System.err.println("[renderer] mesh failed for " + cx + "," + cz + ":");
                t.printStackTrace();
            }
        });
        return true;
    }

    public void invalidateChunk(int cx, int cz) {
        invalidateChunk(cx, cz, false);
    }

    public void invalidateBlock(int x, int y, int z) {
        int chunkX = Math.floorDiv(x, Chunk.SIZE);
        int chunkZ = Math.floorDiv(z, Chunk.SIZE);

        invalidateChunk(chunkX, chunkZ, true);

        int lx = Math.floorMod(x, Chunk.SIZE);
        int lz = Math.floorMod(z, Chunk.SIZE);

        boolean north = (lz == 0);
        boolean east  = (lx == Chunk.SIZE - 1);
        boolean south = (lz == Chunk.SIZE - 1);
        boolean west  = (lx == 0);

        if (west)  invalidateChunk(chunkX - 1, chunkZ, true);
        if (east)  invalidateChunk(chunkX + 1, chunkZ, true);
        if (north) invalidateChunk(chunkX,     chunkZ - 1, true);
        if (south) invalidateChunk(chunkX,     chunkZ + 1, true);

        if (west  && north) invalidateChunk(chunkX - 1, chunkZ - 1, true);
        if (west  && south) invalidateChunk(chunkX - 1, chunkZ + 1, true);
        if (east  && north) invalidateChunk(chunkX + 1, chunkZ - 1, true);
        if (east  && south) invalidateChunk(chunkX + 1, chunkZ + 1, true);
    }

    public void clearAllMeshes() {
        // Delete GL resources for every mesh; removeIf(true) also empties
        // the table in the same pass.
        meshCache.removeIf((key, m) -> { m.delete(); return true; });
        meshStates.clear();
        dirtyAgainGen.clear();
        dirtyAgainEdit.clear();
        uploadedLightVersions.clear();
        pendingUpdates.clear();
        pendingEditUpdates.clear();
    }

    public void cleanup() {
        // Was never called before — leaked the outline shader/VBO and the
        // UI font texture + glyph buffer across world re-enters.
        outline.dispose();
        WorldQuads.dispose();
        playerRenderer.dispose();
        net.openvoxel.engine.ui.GLUIRenderer.cleanup();

        if (skyShader != null) skyShader.delete();
        if (skyMesh != null) net.openvoxel.engine.gfx.Gfx.get().deleteMesh(skyMesh);
        if (cloudShader != null) cloudShader.delete();
        if (cloudMesh != null) net.openvoxel.engine.gfx.Gfx.get().deleteMesh(cloudMesh);

        if (overlayShader != null) overlayShader.delete();
        if (overlayMesh != null) net.openvoxel.engine.gfx.Gfx.get().deleteMesh(overlayMesh);

        shader.delete();

        for (BlockType block : BlockType.values()) {
            block.forEachTexture(Texture::cleanup);
        }

        clearAllMeshes();
        MemoryUtil.memFree(matBuffer);
        mesherPool.shutdownNow();
        editPool.shutdownNow();
    }

    private void drawSkybox() {
        Matrix4f proj = camera.getProjectionMatrix();
        Matrix4f view = camera.getViewMatrix();

        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        gfx.setDepthTest(true);
        gfx.setDepthMask(false);
        gfx.setDepthFuncLessOrEqual(true);

        skyShader.use();

        matBuffer.clear(); proj.get(matBuffer);
        skyShader.uniformMatrix4("projection", matBuffer);

        matBuffer.clear(); view.get(matBuffer);
        skyShader.uniformMatrix4("view", matBuffer);

        skyShader.uniform1f("uTime", SkyState.timeOfDay01());
        skyShader.uniform1f("uClouds", SkyState.cloudCover());

        double ang = 2.0 * Math.PI * SkyState.timeOfDay01();
        float sy = (float) Math.sin(ang);
        float sz = (float) Math.cos(ang);

        skyShader.uniform3f("uSunDir",  0f, sy, sz);
        skyShader.uniform3f("uMoonDir", 0f, -sy, -sz);

        skyShader.uniform1f("uStars", 5.0f);

        gfx.drawMesh(skyMesh, false);

        gfx.useProgram(null);

        gfx.setDepthFuncLessOrEqual(false);
        gfx.setDepthMask(true);
    }

    /** Stable per-cell hash 0..1 for the cloud pattern. */
    private static float cloudCellHash(int x, int z) {
        float s = (float) Math.sin(x * 127.1 + z * 311.7) * 43758.5453f;
        return s - (float) Math.floor(s);
    }

    /** Rebuild the cloud layer mesh around the anchor cell. Vertices are in
     *  CELL space (i*CELL, j*CELL); the model matrix places the anchor. */
    private void rebuildCloudMesh(int bucket, int ax, int az, double drift) {
        cloudCoverBucket = bucket;
        cloudAnchorX = ax;
        cloudAnchorZ = az;
        cloudDrift = drift;
        float cover = bucket / 16f;
        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        if (cloudMesh == null) cloudMesh = gfx.createMesh(new int[]{3, 4}, false);
        // Reused flat array + persistent direct buffer (see fields) — no
        // per-rebuild boxing or direct-memory malloc.
        float[] out = cloudVerts;
        int n = 0;
        for (int i = -CLOUD_RADIUS; i <= CLOUD_RADIUS; i++) {
            for (int j = -CLOUD_RADIUS; j <= CLOUD_RADIUS; j++) {
                if (cloudCellHash(ax + i, az + j) >= cover) continue;
                // Per-cloud alpha for softness; quads slightly inset.
                float a = 0.55f + 0.30f * cloudCellHash(ax + i + 9173, az + j - 7211);
                float x0 = i * CLOUD_CELL + 1f, z0 = j * CLOUD_CELL + 1f;
                float x1 = (i + 1) * CLOUD_CELL - 1f, z1 = (j + 1) * CLOUD_CELL - 1f;
                // Two triangles: pos(3) + color(4), rgb unused (uTint in shader).
                out[n++] = x0; out[n++] = 0f; out[n++] = z0; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
                out[n++] = x1; out[n++] = 0f; out[n++] = z0; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
                out[n++] = x1; out[n++] = 0f; out[n++] = z1; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
                out[n++] = x0; out[n++] = 0f; out[n++] = z0; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
                out[n++] = x1; out[n++] = 0f; out[n++] = z1; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
                out[n++] = x0; out[n++] = 0f; out[n++] = z1; out[n++] = 1f; out[n++] = 1f; out[n++] = 1f; out[n++] = a;
            }
        }
        cloudVertexCount = n;
        if (cloudUploadBuf == null) {
            cloudUploadBuf = org.lwjgl.BufferUtils.createFloatBuffer(CLOUD_MAX_FLOATS);
        }
        java.nio.FloatBuffer fb = cloudUploadBuf;
        fb.clear();
        fb.put(out, 0, n).flip();
        gfx.uploadMeshData(cloudMesh, fb, n);
    }

    /** Cloud layer: drifting quads at CLOUD_Y, coverage from SkyState. */
    private void drawClouds(Matrix4f projection, Matrix4f view, float effDay, float overcast) {
        float cover = SkyState.cloudCover();
        if (cover <= 0.01f) return;
        // Cloud space drifts with the wind; anchor to the camera's cell so
        // the layer follows the player. Rebuild only on bucket/anchor change.
        double drift = SkyState.ticks() / 20.0 * CLOUD_WIND;
        int ax = (int) Math.floor((camera.getPosition().x - drift) / CLOUD_CELL);
        int az = (int) Math.floor(camera.getPosition().z / CLOUD_CELL);
        int bucket = Math.round(cover * 16f);
        if (bucket != cloudCoverBucket || ax != cloudAnchorX || az != cloudAnchorZ) {
            rebuildCloudMesh(bucket, ax, az, drift);
        }
        if (cloudVertexCount == 0) return;
        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        gfx.setDepthTest(true);
        gfx.setDepthMask(false); // blend over the world, don't occlude particles
        gfx.setBlend(true);
        cloudShader.use();
        matBuffer.clear(); projection.get(matBuffer);
        cloudShader.uniformMatrix4("projection", matBuffer);
        matBuffer.clear(); view.get(matBuffer);
        cloudShader.uniformMatrix4("view", matBuffer);
        // Anchor: the world position of cloud-space cell (ax, az) right now.
        matBuffer.clear(); tmpModel.identity()
                .translate((float) (cloudAnchorX * CLOUD_CELL + cloudDrift), CLOUD_Y,
                           (float) (cloudAnchorZ * CLOUD_CELL))
                .get(matBuffer);
        cloudShader.uniformMatrix4("model", matBuffer);
        org.joml.Vector3d cp = camera.getPosition();
        cloudShader.uniform3f("uCamPos", (float) cp.x, (float) cp.y, (float) cp.z);
        cloudShader.uniform1f("uFogStart", camera.getRenderDistance() * 16f * 1.5f);
        // Tint: white by day, dark blue-gray at night, gray when overcast.
        float r = 0.30f + 0.70f * effDay, g = 0.33f + 0.67f * effDay, b = 0.42f + 0.58f * effDay;
        float gray = 0.75f - 0.20f * overcast;
        cloudShader.uniform3f("uTint", r * gray, g * gray, b * gray);
        gfx.drawMesh(cloudMesh, false);
        gfx.useProgram(null);
        gfx.setDepthMask(true);
        gfx.setBlend(false);
    }

    /** MC-style hover outline: wireframe of the block's actual collision boxes. */
    private void drawHoverOutline(InputHandler.Hit h) {
        long state = world.getState(h.x, h.y, h.z);
        BlockType type = BlockType.fromId(BlockState.typeId(state));
        // Stale hit: block was broken between pick and draw — AIR would
        // outline a phantom full cube.
        if (type == BlockType.AIR) return;
        if (type.getShape() == net.openvoxel.engine.world.block.BlockShape.STAIRS) {
            drawStairOutline(h, state);
            return;
        }
        java.util.List<net.openvoxel.engine.physics.PhysicsEngine.AABB> boxes =
            type.getShape().collisionBoxes(state);
        if (boxes.isEmpty()) return;

        final float EPS = 0.002f;
        int need = boxes.size() * 24 * 3;
        if (hoverVerts == null || hoverVerts.length < need) {
            hoverVerts = new float[Math.max(need, 512)];
        }
        float[] verts = hoverVerts;
        int i = 0;
        // Camera-relative outline (view matrix has no translation; origin = eye).
        org.joml.Vector3d cam = camera.getPosition();
        double crx = cam.x, cry = cam.y + Camera.EYE_OFFSET, crz = cam.z;
        for (net.openvoxel.engine.physics.PhysicsEngine.AABB b : boxes) {
            float x0 = (float) (h.x + b.minX - EPS - crx), y0 = (float) (h.y + b.minY - EPS - cry), z0 = (float) (h.z + b.minZ - EPS - crz);
            float x1 = (float) (h.x + b.maxX + EPS - crx), y1 = (float) (h.y + b.maxY + EPS - cry), z1 = (float) (h.z + b.maxZ + EPS - crz);
            i = edge(verts, i, x0,y0,z0, x1,y0,z0); i = edge(verts, i, x1,y0,z0, x1,y0,z1);
            i = edge(verts, i, x1,y0,z1, x0,y0,z1); i = edge(verts, i, x0,y0,z1, x0,y0,z0);
            i = edge(verts, i, x0,y1,z0, x1,y1,z0); i = edge(verts, i, x1,y1,z0, x1,y1,z1);
            i = edge(verts, i, x1,y1,z1, x0,y1,z1); i = edge(verts, i, x0,y1,z1, x0,y1,z0);
            i = edge(verts, i, x0,y0,z0, x0,y1,z0); i = edge(verts, i, x1,y0,z0, x1,y1,z0);
            i = edge(verts, i, x1,y0,z1, x1,y1,z1); i = edge(verts, i, x0,y0,z1, x0,y1,z1);
        }
        outline.draw(verts, i / 3, camera.getProjectionMatrix(), camera.getViewMatrix());
    }

    /**
     * Stairs: outline the MERGED shape, not each collision box. Every face
     * quad contributes its 4 edges; within a coplanar group, segments covered
     * an even number of times are interior box seams and cancel (interval
     * sweep, so partial overlaps cancel too); identical crease segments from
     * two planes dedupe to one line. Result: a corner stair reads as one
     * continuous shape instead of stacked voxels.
     */
    private void drawStairOutline(InputHandler.Hit h, long state) {
        int[] ks = net.openvoxel.engine.world.block.StairCorners.resolve(world, h.x, h.y, h.z, state);
        java.util.List<float[]> quads = FaceRenderer.stairQuadsState(
            BlockState.stairsFacing(state), BlockState.stairsUpside(state), ks[0], ks[1]);
        java.util.List<net.openvoxel.engine.physics.PhysicsEngine.AABB> boxes =
            net.openvoxel.engine.world.block.StairCorners.collisionBoxes(world, h.x, h.y, h.z, state);

        final float EPS = 0.002f;
        final int[] cornerIdx = {0, 1, 2, 5}; // v0,v1,v2,v3 in the 6-vert quad

        java.util.HashMap<Integer, java.util.ArrayList<int[]>> groups = new java.util.HashMap<>();
        java.util.HashMap<Integer, Integer> groupDir = new java.util.HashMap<>();

        for (float[] q : quads) {
            float[][] p = new float[4][3];
            for (int c = 0; c < 4; c++) {
                int s = cornerIdx[c] * 5;
                p[c][0] = q[s]; p[c][1] = q[s + 1]; p[c][2] = q[s + 2];
            }
            // Quad plane: the axis whose coord is constant across all corners.
            int planeAxis = 0;
            for (int a = 0; a < 3; a++) {
                boolean same = true;
                for (int c = 1; c < 4; c++) if (Math.abs(p[c][a] - p[0][a]) > 1e-4f) { same = false; break; }
                if (same) { planeAxis = a; break; }
            }
            float planeC = p[0][planeAxis];

            // Outward offset direction: away from the solid interior (the
            // collision boxes are the solid oracle for mid-block planes).
            float dir;
            if (planeC < 0.5f - 1e-4f) dir = -1f;
            else if (planeC > 0.5f + 1e-4f) dir = 1f;
            else {
                float cx = (p[0][0] + p[1][0] + p[2][0] + p[3][0]) / 4f;
                float cy = (p[0][1] + p[1][1] + p[2][1] + p[3][1]) / 4f;
                float cz = (p[0][2] + p[1][2] + p[2][2] + p[3][2]) / 4f;
                float d = 4 * EPS;
                if (planeAxis == 0) cx += d; else if (planeAxis == 1) cy += d; else cz += d;
                dir = insideAny(boxes, cx, cy, cz) ? -1f : 1f;
            }

            int planeKey = planeAxis * 1024 + Math.round(planeC * 256f);
            for (int c = 0; c < 4; c++) {
                float[] a = p[c], b = p[(c + 1) & 3];
                int varAxis = -1;
                for (int ax = 0; ax < 3; ax++) {
                    if (ax != planeAxis && Math.abs(a[ax] - b[ax]) > 1e-4f) { varAxis = ax; break; }
                }
                if (varAxis < 0) continue;
                int fixedAxis = 3 - planeAxis - varAxis;
                int qa = Math.round(Math.min(a[varAxis], b[varAxis]) * 256f);
                int qb = Math.round(Math.max(a[varAxis], b[varAxis]) * 256f);
                int qf = Math.round(a[fixedAxis] * 256f);
                int lineKey = planeKey | (varAxis << 16) | (qf << 20);
                groups.computeIfAbsent(lineKey, k2 -> new java.util.ArrayList<>()).add(new int[]{qa, qb});
                groupDir.putIfAbsent(lineKey, dir > 0 ? 1 : -1);
            }
        }

        // Sweep each coplanar line group: keep odd-coverage sub-segments.
        java.util.ArrayList<float[]> lines = new java.util.ArrayList<>(32);
        java.util.HashSet<Long> emitted = new java.util.HashSet<>();
        for (java.util.Map.Entry<Integer, java.util.ArrayList<int[]>> e : groups.entrySet()) {
            int key = e.getKey();
            int planeAxis = (key & 0xFFFF) / 1024;
            float planeC = ((key & 0xFFFF) % 1024) / 256f;
            int varAxis = (key >> 16) & 0xF;
            int fixedAxis = 3 - planeAxis - varAxis;
            float fixedC = ((key >> 20) & 0x1FF) / 256f;
            float dir = groupDir.get(key) * EPS;

            java.util.TreeMap<Integer, Integer> delta = new java.util.TreeMap<>();
            for (int[] iv : e.getValue()) {
                delta.merge(iv[0], 1, Integer::sum);
                delta.merge(iv[1], -1, Integer::sum);
            }
            int active = 0, open = -1;
            for (java.util.Map.Entry<Integer, Integer> ev : delta.entrySet()) {
                int coord = ev.getKey();
                active += ev.getValue();
                if ((active & 1) == 1 && open < 0) open = coord;
                else if ((active & 1) == 0 && open >= 0) {
                    float[] va = new float[3], vb = new float[3];
                    va[planeAxis] = planeC; vb[planeAxis] = planeC;
                    va[fixedAxis] = fixedC; vb[fixedAxis] = fixedC;
                    va[varAxis] = open / 256f; vb[varAxis] = coord / 256f;
                    // Dedupe creases: identical segments appear in two planes.
                    long ka = packLocal(va), kb = packLocal(vb);
                    long canon = ka < kb ? (ka << 27) | kb : (kb << 27) | ka;
                    if (emitted.add(canon)) {
                        va[planeAxis] += dir; vb[planeAxis] += dir;
                        lines.add(new float[]{h.x + va[0], h.y + va[1], h.z + va[2],
                                              h.x + vb[0], h.y + vb[1], h.z + vb[2]});
                    }
                    open = -1;
                }
            }
        }

        int need = lines.size() * 6;
        if (hoverVerts == null || hoverVerts.length < need) {
            hoverVerts = new float[Math.max(need, 512)];
        }
        // Camera-relative (view matrix has no translation; origin = eye).
        org.joml.Vector3d cam = camera.getPosition();
        float crx = (float) cam.x, cry = (float) (cam.y + Camera.EYE_OFFSET), crz = (float) cam.z;
        int i = 0;
        for (float[] l : lines) {
            hoverVerts[i++] = l[0] - crx; hoverVerts[i++] = l[1] - cry; hoverVerts[i++] = l[2] - crz;
            hoverVerts[i++] = l[3] - crx; hoverVerts[i++] = l[4] - cry; hoverVerts[i++] = l[5] - crz;
        }
        outline.draw(hoverVerts, i / 3, camera.getProjectionMatrix(), camera.getViewMatrix());
    }

    private static long packLocal(float[] v) {
        return ((long) Math.round(v[0] * 256f) << 18)
             | ((long) Math.round(v[1] * 256f) << 9)
             | Math.round(v[2] * 256f);
    }

    private static boolean insideAny(java.util.List<net.openvoxel.engine.physics.PhysicsEngine.AABB> boxes,
                                     float x, float y, float z) {
        for (net.openvoxel.engine.physics.PhysicsEngine.AABB b : boxes) {
            if (x >= b.minX - 1e-4f && x <= b.maxX + 1e-4f
                && y >= b.minY - 1e-4f && y <= b.maxY + 1e-4f
                && z >= b.minZ - 1e-4f && z <= b.maxZ + 1e-4f) return true;
        }
        return false;
    }

    private static int edge(float[] v, int i, float ax, float ay, float az, float bx, float by, float bz) {
        v[i++] = ax; v[i++] = ay; v[i++] = az;
        v[i++] = bx; v[i++] = by; v[i++] = bz;
        return i;
    }

    /** F3+B: red wireframe grid on every chunk border within view. Vertical
     *  pillars every block + horizontal rings at y=0/HEIGHT. Rebuilt per
     *  frame from the camera position (lines move with the player). */
    private void drawChunkBorders() {
        int ccx = (int) Math.floor(camera.getPosition().x) >> 4;
        int ccz = (int) Math.floor(camera.getPosition().z) >> 4;
        int r = camera.getRenderDistance();
        // 4 edges x 16 pillars (1 segment each, 2 verts x 3 floats = 6)
        // + 2 rings (y=0, y=HEIGHT) x 4 segments each (6 floats per segment).
        int pillarsPerChunk = 4 * Chunk.SIZE; // 4 edges, one pillar per block
        int vertsPerChunk = pillarsPerChunk * 6 + 2 * 4 * 6;
        int need = (2 * r + 1) * (2 * r + 1) * vertsPerChunk;
        if (borderVerts == null || borderVerts.length < need) {
            borderVerts = new float[need];
        }
        float[] v = borderVerts;
        int i = 0;
        // Camera-relative (view matrix has no translation; origin = eye).
        org.joml.Vector3d cam = camera.getPosition();
        double crx = cam.x, cry = cam.y + Camera.EYE_OFFSET, crz = cam.z;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int cx = ccx + dx, cz = ccz + dz;
                float x0 = (float) (cx * 16.0 - crx), z0 = (float) (cz * 16.0 - crz);
                float x1 = x0 + 16f, z1 = z0 + 16f;
                float y0 = (float) -cry, y1 = (float) (Chunk.HEIGHT - cry);
                // Vertical pillars along all 4 edges.
                for (int k = 0; k < Chunk.SIZE; k++) {
                    i = edge(v, i, x0 + k, y0, z0, x0 + k, y1, z0); // west  (x varies)
                    i = edge(v, i, x1,     y0, z0 + k, x1, y1, z0 + k); // east
                    i = edge(v, i, x0 + k, y0, z1, x0 + k, y1, z1); // south
                    i = edge(v, i, x0,     y0, z0 + k, x0, y1, z0 + k); // north
                }
                // Horizontal rings at y=0 and y=HEIGHT.
                for (float yy : new float[]{y0, y1}) {
                    i = edge(v, i, x0, yy, z0, x1, yy, z0);
                    i = edge(v, i, x1, yy, z0, x1, yy, z1);
                    i = edge(v, i, x1, yy, z1, x0, yy, z1);
                    i = edge(v, i, x0, yy, z1, x0, yy, z0);
                }
            }
        }
        outline.draw(v, i / 3, camera.getProjectionMatrix(), camera.getViewMatrix());
    }

    /** F3+L: force a clean relight of this chunk + its 4 neighbors — clears
     *  stale light so the next rebuild converges across the border (debug
     *  tool for cross-chunk light seams). */
    public void forceRelight(int cx, int cz) {
        Chunk self = world.getChunkIfLoaded(cx, cz);
        if (self == null) return;
        self.clearLight();
        invalidateChunk(cx, cz, false);
        for (int[] d : NB) {
            Chunk nb = world.getChunkIfLoaded(cx + d[0], cz + d[1]);
            if (nb != null) {
                nb.clearLight();
                invalidateChunk(cx + d[0], cz + d[1], false);
            }
        }
    }

    /** F3+K: dump the standing chunk's mesh-vs-data versions and the
     *  neighbor versions its mesh was built against (debug tool for stale
     *  mesh hunts: if meshBuilt < data, the mesh is older than the blocks
     *  it renders). */
    public void debugDumpChunk(int cx, int cz) {
        long key = pack(cx, cz);
        ChunkMesh m = meshCache.get(key);
        Chunk c = world.getChunkIfLoaded(cx, cz);
        StringBuilder sb = new StringBuilder("[debug] chunk " + cx + "," + cz);
        sb.append(" meshBuilt=").append(m != null ? m.blockVersionAtBuild : -1);
        sb.append(" data=").append(c != null ? c.blockVersion() : -1);
        sb.append(" sky=").append(c != null ? c.skylightVersion() : -1);
        int[] rec = uploadedLightVersions.get(key);
        if (rec != null) {
            sb.append(" recSky=[").append(rec[0]).append(',').append(rec[1]).append(',')
                    .append(rec[2]).append(',').append(rec[3]).append(']');
            sb.append(" recBlk=[").append(rec[4]).append(',').append(rec[5]).append(',')
                    .append(rec[6]).append(',').append(rec[7]).append(']');
        } else {
            sb.append(" rec=none");
        }
        for (int i = 0; i < 4; i++) {
            Chunk nb = world.getChunkIfLoaded(cx + NB[i][0], cz + NB[i][1]);
            sb.append(" nb").append(i).append('=').append(nb != null ? nb.blockVersion() : -1);
        }
        System.err.println(sb.toString());
    }

    /** Stale-mesh watchdog: every few seconds, find chunks whose mesh is
     *  older than their block data and log WHICH state the rebuild is stuck
     *  in. Directly names the "gives up after too many updates" mechanism:
     *  BUILDING = a build claim never landed (stuck worker), PARKED =
     *  dirty-again waiting on an in-flight build, DEFERRED = neighbor gate,
     *  LOST = no state at all — an invalidation vanished. */
    private long lastWatchdogNanos;
    /** Escalation: chunks currently stale in BUILDING and when first seen —
     *  any one of them stuck >5s dumps worker stacks (per-chunk, so several
     *  stuck chunks don't reset each other's timers). */
    private final java.util.HashMap<Long, Long> buildingStaleSince = new java.util.HashMap<>();
    private long lastStackDumpNanos;
    private void staleMeshWatchdog() {
        long now = System.nanoTime();
        if (now - lastWatchdogNanos < 2_000_000_000L) return;
        lastWatchdogNanos = now;
        final int LIMIT = 6;
        int found = 0;
        long[] keys = meshCache.keys();
        for (int i = 0; i < keys.length && found < LIMIT; i++) {
            long key = keys[i];
            ChunkMesh m = meshCache.get(key);
            if (m == null) continue;
            int cx = (int) (key >> 32), cz = (int) key;
            Chunk c = world.getChunkIfLoaded(cx, cz);
            if (c == null) continue;
            if (m.blockVersionAtBuild >= c.blockVersion()) continue;
            found++;
            String state;
            if (meshStates.contains(key)) state = "BUILDING";
            else if (dirtyAgainEdit.contains(key)) state = "PARKED-EDIT";
            else if (dirtyAgainGen.contains(key)) state = "PARKED-GEN";
            else if (deferredInvalidationSet.contains(key)) state = "DEFERRED";
            else state = "LOST";
            if (state.equals("BUILDING")) {
                Long since = buildingStaleSince.get(key);
                if (since == null) {
                    buildingStaleSince.put(key, now);
                } else if (now - since > 5_000_000_000L
                        && now - lastStackDumpNanos > 2_000_000_000L) {
                    // The build claim has not landed for 5+ seconds: the
                    // worker is hung (deadlock / infinite loop) or its
                    // result vanished. Dump the mesh workers' stacks — the
                    // top frame names the hang. Rare diagnostic; the
                    // safepoint cost only fires while actually stuck.
                    lastStackDumpNanos = now;
                    System.err.println("[watchdog] chunk " + cx + "," + cz
                            + " stuck BUILDING for " + (now - since) / 1_000_000_000L
                            + "s — worker stacks:");
                    for (java.util.Map.Entry<Thread, StackTraceElement[]> e
                            : Thread.getAllStackTraces().entrySet()) {
                        String tn = e.getKey().getName();
                        if (!tn.startsWith("chunk-mesher-") && !tn.equals("chunk-edit-mesh")) continue;
                        StackTraceElement[] st = e.getValue();
                        System.err.println("  " + tn + " " + e.getKey().getState() + ":");
                        for (int f = 0; f < Math.min(st.length, 12); f++) {
                            System.err.println("    at " + st[f]);
                        }
                    }
                    buildingStaleSince.put(key, now); // re-arm this chunk's timer
                }
            } else {
                buildingStaleSince.remove(key);
            }
            System.err.println("[watchdog] stale chunk " + cx + "," + cz
                    + " meshBuilt=" + m.blockVersionAtBuild + " data=" + c.blockVersion()
                    + " state=" + state
                    + " qGen=" + pendingUpdates.size() + " qEdit=" + pendingEditUpdates.size()
                    + " deferred=" + deferredInvalidations.size());
        }
    }

    /** A chunk is ready to mesh when all 4 neighbors inside the current
     *  render radius have data — meshing before a neighbor arrives bakes
     *  border faces against air (the full-height water walls). Neighbors
     *  beyond the radius won't stream soon, so rim chunks pass and rely on
     *  the border fixups if the player moves and the rim shifts. */
    private boolean neighborsReady(int cx, int cz) {
        for (int i = 0; i < 4; i++) {
            int nx = cx + NB[i][0], nz = cz + NB[i][1];
            if (Math.abs(nx - camChunkX) > renderRadiusCached
                    || Math.abs(nz - camChunkZ) > renderRadiusCached) continue; // rim
            if (world.getChunkIfLoaded(nx, nz) == null) return false;
        }
        return true;
    }

    private void removeMesh(int centerCx, int centerCz, int radius) {
        meshCache.removeIf((key, mesh) -> {
            int cx = (int) (key >> 32);
            int cz = (int) (key & 0xFFFFFFFFL);
            boolean far = Math.abs(cx - centerCx) > radius || Math.abs(cz - centerCz) > radius;
            if (far) {
                mesh.delete();
                meshStates.remove(key);
                // Parked dirty-again marks die with the eviction: the chunk
                // is outside the scan radius, so no rebuild would ever be
                // visible; a later re-entry rebuilds via the scan path.
                dirtyAgainGen.remove(key);
                dirtyAgainEdit.remove(key);
                uploadedLightVersions.remove(key);
            }
            return far;
        });
    }

    private final Map<Integer, int[][]> radiusOffsetCache = new HashMap<>();

    private int[][] getOffsetsSortedByDistance(int radius) {
        int[][] cached = radiusOffsetCache.get(radius);
        if (cached != null) return cached;

        final int size = (radius * 2 + 1) * (radius * 2 + 1);
        int[][] list = new int[size][2];
        int idx = 0;
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                list[idx][0] = dx;
                list[idx][1] = dz;
                idx++;
            }
        }
        Arrays.sort(list, Comparator.comparingInt(a -> a[0]*a[0] + a[1]*a[1]));
        radiusOffsetCache.put(radius, list);
        return list;
    }

    private boolean isCameraInLiquid() {
        return cameraLiquid() != null;
    }

    /** Liquid block type at the camera eye, or null when dry. */
    private net.openvoxel.engine.world.block.BlockType cameraLiquid() {
        int gx = (int)Math.floor(camera.getPosition().x);
        int gy = (int)Math.floor(camera.getPosition().y + 1);
        int gz = (int)Math.floor(camera.getPosition().z);
        AbstractBlock b = world.getBlock(gx, gy, gz);
        return (b != null && b.getType().isLiquid()) ? b.getType() : null;
    }

    private float underwaterDepthFactor() {
        int gx = (int)Math.floor(camera.getPosition().x);
        int gy = (int)Math.floor(camera.getPosition().y);
        int gz = (int)Math.floor(camera.getPosition().z);

        int search = 6;
        int y = gy;
        while (y < gy + search) {
            AbstractBlock b = world.getBlock(gx, y, gz);
            if (b == null || !b.getType().isLiquid()) break;
            y++;
        }
        int topNonWaterY = y;
        float depth = (topNonWaterY - gy);
        return Math.max(0f, Math.min(1f, depth / 3f));
    }

    private void drawUnderwaterOverlay(float strength, float r, float g, float b) {
        if (strength <= 0f) return;

        net.openvoxel.engine.gfx.Gfx gfx = net.openvoxel.engine.gfx.Gfx.get();
        gfx.setDepthTest(false);
        gfx.setBlend(true);

        overlayShader.use();
        overlayShader.uniform3f("uColor", r, g, b);
        overlayShader.uniform1f("uStrength", Math.min(strength, 0.8f));

        gfx.drawMesh(overlayMesh, false);
        gfx.useProgram(null);

        gfx.setBlend(false);
        gfx.setDepthTest(true);
    }

    private static long pack(int cx, int cz) { return net.openvoxel.engine.world.ChunkKey.key(cx, cz); }

    /** Current day-light factor (0..1), for external lighting queries (falling blocks etc). */
    public float getDayFactor() { return currentDayFactor; }
}
